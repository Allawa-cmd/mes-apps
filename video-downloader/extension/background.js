// Service worker : détecte les vidéos des onglets, gère les téléchargements et le compagnon yt-dlp.

import { sanitizeFilename, mediaKey, hostOf, COMPANION_HOST } from './lib/util.js';

const DEFAULT_SETTINGS = { concurrency: 8, saveAs: false, minSizeKB: 300 };
const SNIFF_TYPES = ['media', 'xmlhttprequest', 'other', 'object'];
const TERMINAL = new Set(['done', 'error', 'canceled']);
// Sites dont les flux sont découpés / chiffrés côté serveur : on passe par yt-dlp.
const SKIP_HOSTS = /(^|\.)(googlevideo\.com|youtube\.com|ytimg\.com)$/i;

const MEDIA_EXT = {
  mp4: 'video', m4v: 'video', webm: 'video', mkv: 'video', mov: 'video', flv: 'video',
  avi: 'video', ogv: 'video', '3gp': 'video', wmv: 'video',
  mp3: 'audio', m4a: 'audio', ogg: 'audio', oga: 'audio', opus: 'audio', wav: 'audio', flac: 'audio',
};
const MIME_EXT = {
  'video/mp4': 'mp4', 'video/webm': 'webm', 'video/x-matroska': 'mkv', 'video/quicktime': 'mov',
  'video/x-flv': 'flv', 'video/ogg': 'ogv', 'video/3gpp': '3gp', 'video/x-msvideo': 'avi',
  'audio/mpeg': 'mp3', 'audio/mp4': 'm4a', 'audio/x-m4a': 'm4a', 'audio/ogg': 'ogg', 'audio/opus': 'opus',
  'audio/wav': 'wav', 'audio/x-wav': 'wav', 'audio/flac': 'flac', 'audio/webm': 'webm',
};
const SEGMENT_EXT = new Set(['ts', 'm4s', 'm4f', 'cmfv', 'cmfa', 'aac', 'vtt', 'webvtt', 'key']);
const SEGMENT_MIME = new Set(['video/mp2t', 'video/iso.segment', 'audio/iso.segment', 'audio/aac', 'audio/x-aac']);

const state = { tabs: {}, jobs: {}, rules: {}, downloads: {}, ruleSeq: 1, settings: { ...DEFAULT_SETTINGS } };

const ready = (async () => {
  const s = await chrome.storage.session.get(['tabs', 'jobs', 'rules', 'downloads', 'ruleSeq']);
  Object.assign(state, {
    tabs: s.tabs || {},
    jobs: s.jobs || {},
    rules: s.rules || {},
    downloads: s.downloads || {},
    ruleSeq: s.ruleSeq || 1,
  });
  const l = await chrome.storage.local.get('settings');
  state.settings = { ...DEFAULT_SETTINGS, ...(l.settings || {}) };
})();

let persistTimer = null;
function persist() {
  clearTimeout(persistTimer);
  persistTimer = setTimeout(() => {
    const { tabs, jobs, rules, downloads, ruleSeq } = state;
    chrome.storage.session.set({ tabs, jobs, rules, downloads, ruleSeq }).catch(() => {});
  }, 250);
}

chrome.runtime.onInstalled.addListener(clearStaleRules);
chrome.runtime.onStartup.addListener(clearStaleRules);
async function clearStaleRules() {
  const rules = await chrome.declarativeNetRequest.getSessionRules();
  if (rules.length) await chrome.declarativeNetRequest.updateSessionRules({ removeRuleIds: rules.map((r) => r.id) });
  chrome.action.setBadgeBackgroundColor({ color: '#6d5dfc' });
  if (chrome.action.setBadgeTextColor) chrome.action.setBadgeTextColor({ color: '#ffffff' });
}

// ---------------------------------------------------------------------------
// Onglets et vidéos détectées

function getTab(tabId) {
  if (!state.tabs[tabId]) state.tabs[tabId] = { items: {}, childKeys: [] };
  return state.tabs[tabId];
}

function visibleItems(tabId) {
  const tab = state.tabs[tabId];
  if (!tab) return [];
  return Object.values(tab.items)
    .filter((i) => !i.hidden)
    .sort((a, b) => b.detectedAt - a.detectedAt);
}

function updateBadge(tabId) {
  const n = visibleItems(tabId).length;
  chrome.action.setBadgeText({ tabId: +tabId, text: n ? String(n) : '' }).catch(() => {});
}

function resetTab(tabId) {
  const tab = state.tabs[tabId];
  if (tab) for (const item of Object.values(tab.items)) removeHeaderRule('a:' + item.id);
  delete state.tabs[tabId];
  persist();
  updateBadge(tabId);
}

chrome.tabs.onRemoved.addListener(async (tabId) => {
  await ready;
  resetTab(tabId);
});

chrome.webRequest.onBeforeRequest.addListener(
  (d) => {
    if (d.tabId >= 0) ready.then(() => resetTab(d.tabId));
  },
  { urls: ['<all_urls>'], types: ['main_frame'] },
);

// Referer / Origin de la requête d'origine, réutilisés pour le téléchargement.
const requestHeaders = new Map();
chrome.webRequest.onSendHeaders.addListener(
  (d) => {
    if (d.tabId < 0) return;
    let referer = null;
    let origin = null;
    for (const h of d.requestHeaders || []) {
      const n = h.name.toLowerCase();
      if (n === 'referer') referer = h.value;
      else if (n === 'origin') origin = h.value;
    }
    if (!referer && !origin) return;
    requestHeaders.set(d.requestId, { referer, origin });
    if (requestHeaders.size > 3000) requestHeaders.delete(requestHeaders.keys().next().value);
  },
  { urls: ['<all_urls>'], types: SNIFF_TYPES },
  ['requestHeaders', 'extraHeaders'],
);

chrome.webRequest.onHeadersReceived.addListener(
  (d) => {
    const hdr = requestHeaders.get(d.requestId);
    requestHeaders.delete(d.requestId);
    if (d.tabId < 0 || d.statusCode < 200 || d.statusCode >= 300) return;
    const info = classify(d);
    if (!info) return;
    ready.then(() =>
      addItem(d.tabId, { ...info, referer: hdr?.referer || null, origin: hdr?.origin || null, source: 'network' }),
    );
  },
  { urls: ['<all_urls>'], types: SNIFF_TYPES },
  ['responseHeaders'],
);

function classify(d) {
  let u;
  try {
    u = new URL(d.url);
  } catch {
    return null;
  }
  if (!/^https?:$/.test(u.protocol) || SKIP_HOSTS.test(u.hostname)) return null;
  const headers = {};
  for (const h of d.responseHeaders || []) headers[h.name.toLowerCase()] = h.value || '';
  const mime = (headers['content-type'] || '').split(';')[0].trim().toLowerCase();
  const ext = (/\.([a-z0-9]{2,5})$/.exec(u.pathname.toLowerCase()) || [])[1] || '';

  if (/mpegurl/.test(mime) || ext === 'm3u8') return { kind: 'hls', url: d.url, ext: 'mp4', media: 'video' };
  if (/dash\+xml/.test(mime) || ext === 'mpd') return { kind: 'dash', url: d.url, ext: 'mp4', media: 'video' };
  if (SEGMENT_EXT.has(ext) || SEGMENT_MIME.has(mime)) return null;
  if (u.searchParams.has('range') || /\/range\/\d/.test(u.pathname)) return null;

  let media = null;
  if (mime.startsWith('video/')) media = 'video';
  else if (mime.startsWith('audio/')) media = 'audio';
  else if ((!mime || /octet-stream/.test(mime)) && MEDIA_EXT[ext]) media = MEDIA_EXT[ext];
  if (!media) return null;

  let size = 0;
  const cr = /\/(\d+)\s*$/.exec(headers['content-range'] || '');
  if (cr) size = +cr[1];
  else if (d.statusCode === 200) size = +headers['content-length'] || 0;

  // Facebook / Instagram : morceaux d'un fichier complet, on retire les bornes.
  let url = d.url;
  if (u.searchParams.has('bytestart') || u.searchParams.has('byteend')) {
    u.searchParams.delete('bytestart');
    u.searchParams.delete('byteend');
    url = u.href;
    size = 0;
  }
  if (size && size < state.settings.minSizeKB * 1024) return null;
  return {
    kind: 'direct',
    url,
    media,
    mime,
    size,
    ext: MIME_EXT[mime] || (MEDIA_EXT[ext] ? ext : media === 'audio' ? 'mp3' : 'mp4'),
  };
}

function addItem(tabId, info) {
  const tab = getTab(tabId);
  const key = mediaKey(info.url);
  if (tab.childKeys.includes(key)) return;
  const existing = Object.values(tab.items).find((i) => i.key === key);
  if (existing) {
    existing.url = info.url; // URL la plus récente (jetons frais)
    if (info.size && !existing.size) existing.size = info.size;
    if (info.referer && !existing.referer) existing.referer = info.referer;
    if (info.origin && !existing.origin) existing.origin = info.origin;
    persist();
    return;
  }
  const item = {
    id: Math.random().toString(36).slice(2, 10),
    key,
    url: info.url,
    kind: info.kind,
    media: info.media || 'video',
    ext: info.ext || 'mp4',
    mime: info.mime || '',
    size: info.size || 0,
    referer: info.referer || null,
    origin: info.origin || null,
    detectedAt: Date.now(),
    status: info.kind === 'direct' ? 'ready' : 'analyzing',
    variants: [],
  };
  tab.items[item.id] = item;
  persist();
  updateBadge(tabId);
  if (item.kind !== 'direct') analyzeItem(tabId, item);
}

async function analyzeItem(tabId, item) {
  try {
    await ensureOffscreen();
    const res = await chrome.runtime.sendMessage({ target: 'offscreen', type: 'analyze', item });
    if (!res?.ok) throw new Error(res?.error || 'Analyse impossible');
    Object.assign(item, res.result);
    const tab = state.tabs[tabId];
    if (tab && res.result.childUrls?.length) {
      for (const u of res.result.childUrls) {
        const k = mediaKey(u);
        if (k !== item.key && !tab.childKeys.includes(k)) tab.childKeys.push(k);
      }
      for (const other of Object.values(tab.items)) {
        if (other !== item && tab.childKeys.includes(other.key)) other.hidden = true;
      }
    }
  } catch (e) {
    item.status = 'error';
    item.error = e.message;
  } finally {
    removeHeaderRule('a:' + item.id);
    persist();
    updateBadge(tabId);
  }
}

// ---------------------------------------------------------------------------
// Referer / Origin pour les requêtes de l'extension (règles declarativeNetRequest)

async function setHeaderRule(owner, urls, referer, origin) {
  const rule = state.rules[owner] || { id: state.ruleSeq++, domains: [] };
  const domains = new Set(rule.domains);
  for (const u of urls) {
    const h = hostOf(u);
    if (h) domains.add(h);
  }
  const requestHeaders = [];
  if (referer) requestHeaders.push({ header: 'referer', operation: 'set', value: referer });
  if (origin) requestHeaders.push({ header: 'origin', operation: 'set', value: origin });
  const changed = domains.size !== rule.domains.length || !state.rules[owner];
  rule.domains = [...domains];
  state.rules[owner] = rule;
  persist();
  if (!changed || !requestHeaders.length || !rule.domains.length) return;
  await chrome.declarativeNetRequest.updateSessionRules({
    removeRuleIds: [rule.id],
    addRules: [
      {
        id: rule.id,
        priority: 1,
        action: { type: 'modifyHeaders', requestHeaders },
        condition: {
          requestDomains: rule.domains,
          tabIds: [chrome.tabs.TAB_ID_NONE],
          resourceTypes: ['xmlhttprequest', 'media', 'other'],
        },
      },
    ],
  });
}

function removeHeaderRule(owner) {
  const rule = state.rules[owner];
  if (!rule) return;
  delete state.rules[owner];
  persist();
  chrome.declarativeNetRequest.updateSessionRules({ removeRuleIds: [rule.id] }).catch(() => {});
}

// ---------------------------------------------------------------------------
// Document offscreen (moteur)

let creating = null;
async function hasOffscreen() {
  const ctx = await chrome.runtime.getContexts({ contextTypes: ['OFFSCREEN_DOCUMENT'] });
  return ctx.length > 0;
}

async function ensureOffscreen() {
  if (await hasOffscreen()) return;
  if (!creating) {
    creating = chrome.offscreen
      .createDocument({
        url: 'offscreen.html',
        reasons: ['BLOBS'],
        justification: 'Téléchargement parallèle et assemblage des vidéos',
      })
      .catch((e) => {
        if (!/single offscreen/i.test(e.message)) throw e;
      })
      .finally(() => (creating = null));
  }
  await creating;
  for (let i = 0; i < 20; i++) {
    try {
      const r = await chrome.runtime.sendMessage({ target: 'offscreen', type: 'ping' });
      if (r?.ok) return;
    } catch {}
    await new Promise((r) => setTimeout(r, 50));
  }
}

const toOffscreen = (msg) => chrome.runtime.sendMessage({ target: 'offscreen', ...msg });

// ---------------------------------------------------------------------------
// Téléchargements

function filenameFor(job, suffix = '', ext = 'mp4') {
  const base = sanitizeFilename(job.title || 'video');
  const quality = job.quality ? ` [${job.quality}]` : '';
  return `${base}${quality}${suffix}.${ext}`;
}

async function startDownload({ tabId, itemId, variantId }) {
  const item = state.tabs[tabId]?.items[itemId];
  if (!item) throw new Error('Vidéo introuvable, rechargez la page.');
  const tab = await chrome.tabs.get(+tabId).catch(() => null);
  const variant = item.variants?.find((v) => v.id === variantId) || item.variants?.[0];
  const job = {
    id: 'j' + Date.now().toString(36) + Math.random().toString(36).slice(2, 6),
    kind: item.kind,
    tabId,
    title: tab?.title || hostOf(item.url) || 'video',
    pageUrl: tab?.url || '',
    quality: variant?.label && /p$/.test(variant.label) ? variant.label : '',
    state: 'starting',
    progress: 0,
    received: 0,
    speed: 0,
    eta: null,
    live: !!item.live,
    createdAt: Date.now(),
    downloadIds: [],
    pendingFiles: 0,
    itemSnapshot: { url: item.url, ext: item.ext },
  };
  state.jobs[job.id] = job;
  persist();
  const spec = {
    id: job.id,
    item: { ...item, referer: item.referer || tab?.url || null },
    variantId: variant?.id,
    concurrency: state.settings.concurrency,
  };
  try {
    await ensureOffscreen();
    await toOffscreen({ type: 'start', job: spec });
  } catch (e) {
    Object.assign(job, { state: 'error', error: e.message });
    persist();
  }
  return job.id;
}

async function saveFiles(job, files) {
  job.state = 'saving';
  job.pendingFiles = files.length;
  for (const f of files) {
    let id;
    const opts = { url: f.url, saveAs: state.settings.saveAs, conflictAction: 'uniquify' };
    try {
      id = await chrome.downloads.download({ ...opts, filename: filenameFor(job, f.suffix, f.ext) });
    } catch {
      id = await chrome.downloads.download({ ...opts, filename: `video${f.suffix || ''}.${f.ext}` });
    }
    state.downloads[id] = { jobId: job.id, blobUrl: f.url };
    job.downloadIds.push(id);
    job.size = (job.size || 0) + (f.size || 0);
  }
  persist();
}

async function saveNative(job, size) {
  const item = job.itemSnapshot;
  job.state = 'native';
  job.pendingFiles = 1;
  job.total = size || 0;
  const opts = { url: item?.url, saveAs: state.settings.saveAs, conflictAction: 'uniquify' };
  let id;
  try {
    id = await chrome.downloads.download({ ...opts, filename: filenameFor(job, '', item?.ext || 'mp4') });
  } catch {
    id = await chrome.downloads.download(opts);
  }
  state.downloads[id] = { jobId: job.id };
  job.downloadIds.push(id);
  persist();
}

chrome.downloads.onChanged.addListener(async (delta) => {
  await ready;
  const rec = state.downloads[delta.id];
  if (!rec) return;
  const now = delta.state?.current;
  if (now !== 'complete' && now !== 'interrupted') return;
  delete state.downloads[delta.id];
  if (rec.blobUrl) toOffscreen({ type: 'revoke', url: rec.blobUrl }).catch(() => {});
  const job = state.jobs[rec.jobId];
  if (job && !TERMINAL.has(job.state)) {
    if (now === 'complete') {
      job.pendingFiles = Math.max(0, (job.pendingFiles || 1) - 1);
      if (!job.pendingFiles) {
        Object.assign(job, { state: 'done', progress: 1, speed: 0, eta: null, finishedAt: Date.now() });
        removeHeaderRule(job.id);
      }
    } else {
      const err = delta.error?.current || '';
      Object.assign(job, {
        state: err === 'USER_CANCELED' ? 'canceled' : 'error',
        error: err === 'USER_CANCELED' ? '' : `Échec de l’enregistrement (${err || 'inconnu'})`,
      });
      removeHeaderRule(job.id);
    }
  }
  persist();
});

// Progression des téléchargements gérés directement par Chrome.
async function refreshNativeJobs() {
  for (const job of Object.values(state.jobs)) {
    if (job.state !== 'native' || !job.downloadIds.length) continue;
    const [d] = await chrome.downloads.search({ id: job.downloadIds[0] });
    if (!d) continue;
    const now = Date.now();
    if (job._t && now > job._t) job.speed = ((d.bytesReceived - job._b) * 1000) / (now - job._t);
    job._t = now;
    job._b = d.bytesReceived;
    job.received = d.bytesReceived;
    job.total = d.totalBytes > 0 ? d.totalBytes : job.total;
    job.progress = job.total ? d.bytesReceived / job.total : 0;
    job.eta = d.estimatedEndTime ? Math.max(0, (Date.parse(d.estimatedEndTime) - now) / 1000) : null;
  }
}

// Si le moteur a disparu (navigateur fermé, plantage), les tâches en cours sont perdues.
async function checkOrphanJobs() {
  const running = Object.values(state.jobs).filter((j) => ['starting', 'running', 'merging'].includes(j.state) && j.kind !== 'ytdlp');
  if (!running.length) return;
  let alive = [];
  if (await hasOffscreen()) {
    try {
      alive = (await toOffscreen({ type: 'status' }))?.jobs || [];
    } catch {}
  }
  for (const job of running) {
    if (!alive.includes(job.id) && Date.now() - job.createdAt > 5000) {
      Object.assign(job, { state: 'error', error: 'Téléchargement interrompu' });
    }
  }
}

// ---------------------------------------------------------------------------
// Compagnon yt-dlp (Native Messaging)

const companion = { port: null, info: null, checked: false, waiters: [], error: '' };

function companionPort() {
  if (companion.port) return companion.port;
  let port;
  try {
    port = chrome.runtime.connectNative(COMPANION_HOST);
  } catch (e) {
    companion.error = e.message;
    return null;
  }
  companion.port = port;
  port.onMessage.addListener(onCompanionMessage);
  port.onDisconnect.addListener(() => {
    companion.error = chrome.runtime.lastError?.message || 'Compagnon déconnecté';
    companion.port = null;
    companion.info = null;
    companion.waiters.splice(0).forEach((fn) => fn(null));
    for (const job of Object.values(state.jobs)) {
      if (job.kind === 'ytdlp' && !TERMINAL.has(job.state)) Object.assign(job, { state: 'error', error: companion.error });
    }
    persist();
  });
  return port;
}

async function checkCompanion(force = false) {
  if (companion.checked && !force) return companion.info;
  const port = companionPort();
  if (!port) {
    companion.checked = true;
    return null;
  }
  const info = await new Promise((resolve) => {
    companion.waiters.push(resolve);
    port.postMessage({ type: 'ping' });
    setTimeout(() => resolve(null), 4000);
  });
  companion.checked = true;
  companion.info = info;
  if (!info) companion.port?.disconnect();
  scheduleCompanionIdle();
  return info;
}

let idleTimer = null;
function scheduleCompanionIdle() {
  clearTimeout(idleTimer);
  idleTimer = setTimeout(() => {
    const busy = Object.values(state.jobs).some((j) => j.kind === 'ytdlp' && !TERMINAL.has(j.state));
    if (!busy && companion.port) {
      companion.port.disconnect();
      companion.port = null;
    }
  }, 30000);
}

function onCompanionMessage(msg) {
  if (msg.type === 'pong') {
    companion.info = msg;
    companion.waiters.splice(0).forEach((fn) => fn(msg));
    return;
  }
  const job = state.jobs[msg.id];
  // Après une annulation, yt-dlp peut encore envoyer quelques lignes : on les ignore.
  if (!job || TERMINAL.has(job.state)) return;
  if (msg.type === 'progress') {
    Object.assign(job, {
      state: msg.stage === 'merge' ? 'merging' : 'running',
      progress: msg.progress ?? job.progress,
      received: msg.downloaded ?? job.received,
      total: msg.total ?? job.total,
      speed: msg.speed ?? 0,
      eta: msg.eta ?? null,
      stage: msg.stage,
      title: msg.title || job.title,
    });
  } else if (msg.type === 'done') {
    Object.assign(job, { state: 'done', progress: 1, speed: 0, eta: null, file: msg.file, finishedAt: Date.now() });
    scheduleCompanionIdle();
  } else if (msg.type === 'error') {
    Object.assign(job, { state: 'error', error: msg.message });
    scheduleCompanionIdle();
  }
  persist();
}

async function startYtdlp({ tabId, mode }) {
  const tab = await chrome.tabs.get(+tabId);
  const port = companionPort();
  if (!port) throw new Error('Compagnon yt-dlp non installé');
  const job = {
    id: 'y' + Date.now().toString(36) + Math.random().toString(36).slice(2, 6),
    kind: 'ytdlp',
    mode,
    tabId,
    title: tab.title || tab.url,
    pageUrl: tab.url,
    quality: mode === 'audio' ? 'MP3' : mode === 'compat' ? 'MP4 H.264' : 'Meilleure',
    state: 'starting',
    progress: 0,
    received: 0,
    speed: 0,
    eta: null,
    createdAt: Date.now(),
    downloadIds: [],
  };
  state.jobs[job.id] = job;
  persist();
  port.postMessage({ type: 'download', id: job.id, url: tab.url, mode });
  return job.id;
}

// ---------------------------------------------------------------------------
// Messages (popup, moteur, script de contenu)

chrome.runtime.onMessage.addListener((msg, sender, sendResponse) => {
  if (!msg || msg.target !== 'bg') return;
  handle(msg, sender).then(
    (r) => sendResponse({ ok: true, ...r }),
    (e) => sendResponse({ ok: false, error: e.message || String(e) }),
  );
  return true;
});

async function handle(msg, sender) {
  await ready;
  switch (msg.type) {
    // --- moteur
    case 'allowHeaders':
      await setHeaderRule(msg.owner, msg.urls, msg.referer, msg.origin);
      return {};
    case 'jobUpdate': {
      const job = state.jobs[msg.jobId];
      if (!job || TERMINAL.has(job.state) || job.state === 'native' || (job.state === 'saving' && msg.patch.state !== 'error')) return {};
      Object.assign(job, msg.patch);
      if (TERMINAL.has(job.state)) removeHeaderRule(job.id);
      persist();
      return {};
    }
    case 'save': {
      const job = state.jobs[msg.jobId];
      if (job && !TERMINAL.has(job.state)) await saveFiles(job, msg.files);
      return {};
    }
    case 'native': {
      const job = state.jobs[msg.jobId];
      if (job && !TERMINAL.has(job.state)) await saveNative(job, msg.size);
      return {};
    }

    // --- script de contenu
    case 'domMedia': {
      const tabId = sender.tab?.id;
      if (tabId == null || tabId < 0) return {};
      for (const m of msg.media || []) {
        let u;
        try {
          u = new URL(m.url);
        } catch {
          continue;
        }
        if (!/^https?:$/.test(u.protocol) || SKIP_HOSTS.test(u.hostname)) continue;
        const ext = (/\.([a-z0-9]{2,5})$/.exec(u.pathname.toLowerCase()) || [])[1] || '';
        const kind = ext === 'm3u8' ? 'hls' : ext === 'mpd' ? 'dash' : 'direct';
        if (kind === 'direct' && SEGMENT_EXT.has(ext)) continue;
        addItem(tabId, {
          kind,
          url: m.url,
          media: m.media,
          ext: kind === 'direct' ? (MEDIA_EXT[ext] ? ext : m.media === 'audio' ? 'mp3' : 'mp4') : 'mp4',
          referer: sender.url || null,
          source: 'dom',
        });
      }
      return {};
    }

    // --- popup
    case 'getState': {
      await refreshNativeJobs();
      await checkOrphanJobs();
      const jobs = Object.values(state.jobs).sort((a, b) => b.createdAt - a.createdAt);
      return {
        items: visibleItems(msg.tabId),
        jobs: jobs.slice(0, 25),
        settings: state.settings,
        companion: companion.info,
      };
    }
    case 'checkCompanion':
      return { companion: await checkCompanion(msg.force) };
    case 'download':
      return { jobId: await startDownload(msg) };
    case 'ytdlp':
      return { jobId: await startYtdlp(msg) };
    case 'cancel': {
      const job = state.jobs[msg.jobId];
      if (!job || TERMINAL.has(job.state)) return {};
      if (job.kind === 'ytdlp') companion.port?.postMessage({ type: 'cancel', id: job.id });
      else toOffscreen({ type: 'cancel', jobId: job.id }).catch(() => {});
      for (const id of job.downloadIds) chrome.downloads.cancel(id).catch(() => {});
      Object.assign(job, { state: 'canceled', speed: 0 });
      removeHeaderRule(job.id);
      persist();
      return {};
    }
    case 'stop':
      toOffscreen({ type: 'stop', jobId: msg.jobId }).catch(() => {});
      return {};
    case 'show': {
      const job = state.jobs[msg.jobId];
      if (job?.file) {
        companionPort()?.postMessage({ type: 'reveal', path: job.file });
        scheduleCompanionIdle();
      } else if (job?.downloadIds.length) chrome.downloads.show(job.downloadIds[0]);
      return {};
    }
    case 'clear':
      for (const [id, job] of Object.entries(state.jobs)) if (TERMINAL.has(job.state)) delete state.jobs[id];
      persist();
      return {};
    case 'setSettings': {
      state.settings = { ...state.settings, ...msg.settings };
      await chrome.storage.local.set({ settings: state.settings });
      return { settings: state.settings };
    }
  }
  throw new Error('Message inconnu : ' + msg.type);
}
