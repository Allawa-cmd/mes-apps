// Popup : liste des vidéos détectées dans l'onglet, choix de la qualité, suivi des téléchargements.

const $ = (s) => document.querySelector(s);
const send = (msg) => chrome.runtime.sendMessage({ target: 'bg', ...msg });

const params = new URLSearchParams(location.search);
let tabId = null;
let tab = null;
let itemsSig = '';
const selected = {};
const jobEls = new Map();

const nf1 = new Intl.NumberFormat('fr-FR', { maximumFractionDigits: 1 });

function fmtBytes(n) {
  if (!n || n < 0) return '0 o';
  const units = ['o', 'Ko', 'Mo', 'Go', 'To'];
  let i = 0;
  while (n >= 1024 && i < units.length - 1) {
    n /= 1024;
    i++;
  }
  return `${i >= 2 ? nf1.format(n) : Math.round(n)} ${units[i]}`;
}

function fmtDuration(s) {
  if (s == null || !isFinite(s)) return '';
  s = Math.round(s);
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const sec = s % 60;
  return h ? `${h}:${String(m).padStart(2, '0')}:${String(sec).padStart(2, '0')}` : `${m}:${String(sec).padStart(2, '0')}`;
}

function fmtEta(s) {
  if (s == null || !isFinite(s)) return '';
  if (s < 60) return `${Math.max(1, Math.round(s))} s restantes`;
  if (s < 3600) return `${Math.round(s / 60)} min restantes`;
  return `${Math.floor(s / 3600)} h ${Math.round((s % 3600) / 60)} min restantes`;
}

function el(tag, attrs = {}, ...children) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs)) {
    if (v == null || v === false) continue;
    if (k === 'class') e.className = v;
    else if (k.startsWith('on')) e.addEventListener(k.slice(2), v);
    else e.setAttribute(k, v === true ? '' : v);
  }
  for (const c of children.flat()) if (c != null && c !== false) e.append(c.nodeType ? c : String(c));
  return e;
}

function fileNameOf(url) {
  try {
    const u = new URL(url);
    const last = decodeURIComponent(u.pathname.split('/').filter(Boolean).pop() || u.hostname);
    return last.length > 60 ? last.slice(0, 57) + '…' : last;
  } catch {
    return url;
  }
}

const hostOf = (url) => {
  try {
    return new URL(url).hostname.replace(/^www\./, '');
  } catch {
    return '';
  }
};

// ---------------------------------------------------------------------------
// Vidéos détectées

function variantText(v, duration) {
  const parts = [v.label];
  if (v.fps > 30) parts[0] += v.fps;
  if (v.codec) parts.push(v.codec);
  if (v.bandwidth && duration) parts.push(`~${fmtBytes((v.bandwidth / 8) * duration)}`);
  else if (v.bandwidth) parts.push(`${nf1.format(v.bandwidth / 1e6)} Mb/s`);
  return parts.join(' · ');
}

function renderItems(items) {
  const sig = JSON.stringify(items.map((i) => [i.id, i.status, i.variants?.length, i.size, i.duration, i.error, i.live]));
  if (sig === itemsSig) return;
  itemsSig = sig;

  const box = $('#items');
  box.replaceChildren();
  $('#empty').hidden = items.length > 0;
  $('#count').textContent = items.length ? items.length : '';

  for (const item of items) {
    const kindBadge =
      item.kind === 'hls'
        ? el('span', { class: 'badge hls' }, 'HLS')
        : item.kind === 'dash'
          ? el('span', { class: 'badge dash' }, 'DASH')
          : el('span', { class: 'badge mp4' }, (item.ext || 'mp4').toUpperCase());

    const best = item.variants?.[0];
    const name =
      item.kind === 'direct'
        ? fileNameOf(item.url)
        : best
          ? `Flux ${item.kind.toUpperCase()} · jusqu’à ${best.label}`
          : `Flux ${item.kind.toUpperCase()}`;

    const meta = [hostOf(item.url)];
    if (item.duration) meta.push(fmtDuration(item.duration));
    if (item.size) meta.push(fmtBytes(item.size));
    if (item.media === 'audio') meta.push('audio');
    if (item.separateAudio) meta.push('audio séparé fusionné');

    const actions = el('div', { class: 'item-actions' });
    let note = null;

    if (item.status === 'analyzing') {
      actions.append(el('span', { class: 'muted' }, el('span', { class: 'spinner' }), '  Analyse des qualités…'));
    } else {
      const blocked = item.status === 'drm' || item.status === 'unsupported';
      if (item.variants?.length > 1) {
        if (!selected[item.id]) selected[item.id] = item.variants[0].id;
        const sel = el(
          'select',
          { onchange: (e) => (selected[item.id] = e.target.value), disabled: blocked },
          item.variants.map((v, i) =>
            el('option', { value: v.id, selected: selected[item.id] === v.id }, (i === 0 ? '★ ' : '') + variantText(v, item.duration)),
          ),
        );
        actions.append(sel);
      } else if (best) {
        actions.append(el('span', { class: 'muted', style: 'flex:1;align-self:center' }, variantText(best, item.duration)));
      } else {
        actions.append(el('span', { style: 'flex:1' }));
      }
      actions.append(
        el(
          'button',
          {
            class: 'btn primary',
            disabled: blocked,
            onclick: (e) => download(item, e.currentTarget),
          },
          item.live ? 'Enregistrer' : 'Télécharger',
        ),
      );
      if (item.status === 'drm') note = el('div', { class: 'note err' }, 'Protégée par DRM : impossible à télécharger.');
      else if (item.status === 'unsupported') note = el('div', { class: 'note warn' }, item.reason || 'Format non pris en charge');
      else if (item.status === 'error') note = el('div', { class: 'note warn' }, `Analyse impossible (${item.error}) — essai quand même possible.`);
    }

    box.append(
      el(
        'div',
        { class: 'card' },
        el('div', { class: 'item-head' }, kindBadge, item.live ? el('span', { class: 'badge live' }, '● DIRECT') : null, el('span', { class: 'item-name', title: item.url }, name)),
        el('div', { class: 'item-meta' }, meta.filter(Boolean).join(' · ')),
        actions,
        note,
      ),
    );
  }
}

async function download(item, button) {
  button.disabled = true;
  button.textContent = 'Démarrage…';
  const r = await send({ type: 'download', tabId, itemId: item.id, variantId: selected[item.id] });
  if (!r?.ok) alert(r?.error || 'Erreur');
  setTimeout(() => {
    button.disabled = false;
    button.textContent = item.live ? 'Enregistrer' : 'Télécharger';
  }, 1200);
  refresh();
}

// ---------------------------------------------------------------------------
// Téléchargements en cours

function jobStatus(job) {
  switch (job.state) {
    case 'starting':
      return 'Démarrage…';
    case 'running': {
      if (job.live) return `● Enregistrement en direct · ${fmtDuration(job.liveDuration || job.elapsed)} · ${fmtBytes(job.received)}`;
      const parts = [];
      if (job.progress) parts.push(`${Math.floor(job.progress * 100)} %`);
      if (job.stage === 'audio') parts.push('audio');
      parts.push(fmtBytes(job.received));
      if (job.speed) parts.push(`${fmtBytes(job.speed)}/s`);
      if (job.eta) parts.push(fmtEta(job.eta));
      return parts.join(' · ');
    }
    case 'native': {
      const p = job.progress ? `${Math.floor(job.progress * 100)} % · ` : '';
      return `${p}${fmtBytes(job.received)}${job.speed ? ` · ${fmtBytes(job.speed)}/s` : ''}${job.eta ? ` · ${fmtEta(job.eta)}` : ''}`;
    }
    case 'merging':
      return job.kind === 'ytdlp' ? 'Finalisation avec ffmpeg…' : 'Assemblage du fichier MP4…';
    case 'saving':
      return 'Enregistrement sur le disque…';
    case 'done':
      return `Terminé${job.size || job.received ? ` · ${fmtBytes(job.size || job.received)}` : ''}`;
    case 'canceled':
      return 'Annulé';
    case 'error':
      return job.error || 'Erreur';
  }
  return job.state;
}

function jobActions(job) {
  const box = el('div', { class: 'actions' });
  const running = ['starting', 'running', 'native', 'merging'].includes(job.state);
  if (running && job.live && job.state === 'running') {
    box.append(el('button', { class: 'btn small primary', onclick: () => send({ type: 'stop', jobId: job.id }) }, 'Arrêter et enregistrer'));
  }
  if (running) box.append(el('button', { class: 'btn small', onclick: () => send({ type: 'cancel', jobId: job.id }).then(refresh) }, 'Annuler'));
  if (job.state === 'done') box.append(el('button', { class: 'btn small', onclick: () => send({ type: 'show', jobId: job.id }) }, 'Afficher'));
  return box;
}

function renderJobs(jobs) {
  $('#jobs-section').hidden = jobs.length === 0;
  const box = $('#jobs');
  const ids = new Set(jobs.map((j) => j.id));
  for (const [id, node] of jobEls) {
    if (!ids.has(id)) {
      node.root.remove();
      jobEls.delete(id);
    }
  }
  jobs.forEach((job, index) => {
    let node = jobEls.get(job.id);
    if (!node) {
      node = {
        title: el('span', { class: 'item-name' }),
        badge: el('span', { class: 'badge' }),
        bar: el('div'),
        status: el('span'),
        actionsHolder: el('div'),
        actionsKey: '',
      };
      node.progress = el('div', { class: 'progress' }, node.bar);
      node.root = el(
        'div',
        { class: 'card' },
        el('div', { class: 'item-head' }, node.badge, node.title),
        node.progress,
        el('div', { class: 'job-line' }, node.status, node.actionsHolder),
      );
      jobEls.set(job.id, node);
    }
    if (box.children[index] !== node.root) box.insertBefore(node.root, box.children[index] || null);

    node.title.textContent = job.title || 'Vidéo';
    node.title.title = job.title || '';
    node.badge.textContent = job.kind === 'ytdlp' ? `yt-dlp · ${job.quality}` : job.quality || (job.kind === 'direct' ? 'MP4' : job.kind.toUpperCase());
    node.badge.className = job.kind === 'ytdlp' ? 'badge accent' : 'badge';
    const indeterminate = (job.live && job.state === 'running') || job.state === 'starting' || job.state === 'merging' || job.state === 'saving' || (job.state === 'running' && !job.progress);
    node.progress.className = `progress${indeterminate ? ' indeterminate' : ''}${job.state === 'done' ? ' done' : ''}${job.state === 'error' ? ' error' : ''}`;
    node.bar.style.width = `${job.state === 'done' || job.state === 'error' ? 100 : Math.round((job.progress || 0) * 100)}%`;
    node.status.textContent = jobStatus(job);
    node.status.className = job.state === 'done' ? 'state-done' : job.state === 'error' ? 'state-error' : '';
    const key = `${job.state}|${job.live}`;
    if (key !== node.actionsKey) {
      node.actionsKey = key;
      node.actionsHolder.replaceChildren(jobActions(job));
    }
  });
}

// ---------------------------------------------------------------------------
// Réglages, yt-dlp, rafraîchissement

function renderSettings(s) {
  if (document.activeElement?.type === 'range') return;
  $('#concurrency').value = s.concurrency;
  $('#conc-value').textContent = s.concurrency;
  $('#saveAs').checked = !!s.saveAs;
  $('#minSize').value = s.minSizeKB;
  $('#min-value').textContent = s.minSizeKB;
}

function renderCompanion(info) {
  const web = /^https?:/.test(tab?.url || '');
  $('#ytdlp').hidden = !info || !web;
  $('#ytdlp-missing').hidden = !!info || !web || !/youtube\.com|youtu\.be/.test(tab?.url || '');
}

async function refresh() {
  const r = await send({ type: 'getState', tabId }).catch(() => null);
  if (!r?.ok) return;
  renderItems(r.items);
  renderJobs(r.jobs);
  renderSettings(r.settings);
}

async function init() {
  if (params.get('tabId')) tabId = +params.get('tabId');
  else {
    const [t] = await chrome.tabs.query({ active: true, currentWindow: true });
    tabId = t?.id ?? null;
  }
  tab = tabId != null ? await chrome.tabs.get(tabId).catch(() => null) : null;
  $('#page').textContent = tab?.title || '';

  $('#toggle-settings').addEventListener('click', (e) => {
    $('#settings').hidden = !$('#settings').hidden;
    e.currentTarget.classList.toggle('on', !$('#settings').hidden);
  });
  $('#concurrency').addEventListener('input', (e) => ($('#conc-value').textContent = e.target.value));
  $('#concurrency').addEventListener('change', (e) => send({ type: 'setSettings', settings: { concurrency: +e.target.value } }));
  $('#minSize').addEventListener('input', (e) => ($('#min-value').textContent = e.target.value));
  $('#minSize').addEventListener('change', (e) => send({ type: 'setSettings', settings: { minSizeKB: +e.target.value } }));
  $('#saveAs').addEventListener('change', (e) => send({ type: 'setSettings', settings: { saveAs: e.target.checked } }));
  $('#clear').addEventListener('click', () => send({ type: 'clear' }).then(refresh));
  for (const b of document.querySelectorAll('#ytdlp [data-mode]')) {
    b.addEventListener('click', async () => {
      b.disabled = true;
      const r = await send({ type: 'ytdlp', tabId, mode: b.dataset.mode });
      if (!r?.ok) alert(r?.error || 'Erreur');
      setTimeout(() => (b.disabled = false), 1500);
      refresh();
    });
  }

  await refresh();
  setInterval(refresh, 500);
  const c = await send({ type: 'checkCompanion' }).catch(() => null);
  renderCompanion(c?.companion);
}

init();
