// Moteur de téléchargement (document offscreen) : analyse des manifestes, téléchargement
// parallèle, déchiffrement AES-128, conversion TS -> MP4 et fusion audio + vidéo.

import { parseM3U8 } from './lib/hls.js';
import { parseMPD } from './lib/dash.js';
import { buildMp4, splitFragments, splitFragmentedBlob } from './lib/mp4.js';
import { isTs, probeTs, sniffPackedAudio, firstBoxType } from './lib/ts.js';
import { DRM_MESSAGE, shortCodec } from './lib/util.js';

const MB = 1024 * 1024;
const NATIVE_BELOW = 8 * MB; // petits fichiers : le gestionnaire de Chrome suffit
const FMP4_BOXES = new Set(['ftyp', 'styp', 'moof', 'moov', 'sidx', 'prft', 'emsg']);

const jobs = new Map();
const blobUrls = new Set();

const toBg = (msg) => chrome.runtime.sendMessage({ target: 'bg', ...msg });

chrome.runtime.onMessage.addListener((msg, _sender, sendResponse) => {
  if (!msg || msg.target !== 'offscreen') return;
  switch (msg.type) {
    case 'ping':
      sendResponse({ ok: true });
      break;
    case 'analyze':
      analyze(msg.item).then(
        (result) => sendResponse({ ok: true, result }),
        (e) => sendResponse({ ok: false, error: e.message || String(e) }),
      );
      return true;
    case 'start':
      runJob(msg.job);
      sendResponse({ ok: true });
      break;
    case 'cancel':
      jobs.get(msg.jobId)?.cancel();
      break;
    case 'stop':
      jobs.get(msg.jobId)?.stop();
      break;
    case 'revoke':
      if (blobUrls.delete(msg.url)) URL.revokeObjectURL(msg.url);
      break;
    case 'status':
      sendResponse({ ok: true, jobs: [...jobs.keys()] });
      break;
  }
});

// ---------------------------------------------------------------------------
// Réseau

const sleep = (ms, signal) =>
  new Promise((resolve, reject) => {
    const t = setTimeout(resolve, ms);
    signal?.addEventListener(
      'abort',
      () => {
        clearTimeout(t);
        reject(new DOMException('Annulé', 'AbortError'));
      },
      { once: true },
    );
  });

function concat(chunks, total) {
  if (chunks.length === 1) return chunks[0];
  const out = new Uint8Array(total);
  let o = 0;
  for (const c of chunks) {
    out.set(c, o);
    o += c.length;
  }
  return out;
}

async function fetchBytes(url, { range = null, signal, onBytes, tries = 6 } = {}) {
  let lastErr;
  for (let attempt = 0; attempt < tries; attempt++) {
    if (signal?.aborted) throw new DOMException('Annulé', 'AbortError');
    let counted = 0;
    try {
      const headers = {};
      if (range) headers.Range = `bytes=${range.offset}-${range.offset + range.length - 1}`;
      const res = await fetch(url, { headers, signal, credentials: 'include', cache: 'no-store' });
      if (!res.ok) {
        const err = new Error(`Erreur HTTP ${res.status}`);
        err.status = res.status;
        if ([401, 403, 404, 410].includes(res.status) && attempt >= 1) err.fatal = true;
        throw err;
      }
      if (range && res.status !== 206) {
        const err = new Error('Le serveur ne gère pas les requêtes partielles');
        err.fatal = true;
        throw err;
      }
      const expected = range ? range.length : +res.headers.get('content-length') || 0;
      const encoded = !!res.headers.get('content-encoding');
      const reader = res.body.getReader();
      const chunks = [];
      let total = 0;
      for (;;) {
        const { done, value } = await reader.read();
        if (done) break;
        chunks.push(value);
        total += value.length;
        counted += value.length;
        onBytes?.(value.length);
      }
      if (expected && !encoded && total < expected) throw new Error('Réponse incomplète');
      return concat(chunks, total);
    } catch (e) {
      if (counted) onBytes?.(-counted);
      if (e.name === 'AbortError' || e.fatal) throw e;
      lastErr = e;
    }
    await sleep(Math.min(10000, 500 * 2 ** attempt), signal);
  }
  throw lastErr;
}

async function fetchText(url, opts) {
  return new TextDecoder().decode(await fetchBytes(url, opts));
}

// Demande au service worker d'ajouter Referer / Origin de la page pour ces domaines.
function headerAllower(owner, item) {
  const domains = new Set();
  return async (urls) => {
    const fresh = [];
    for (const u of urls) {
      try {
        const h = new URL(u).hostname;
        if (h && !domains.has(h)) {
          domains.add(h);
          fresh.push(u);
        }
      } catch {}
    }
    if (fresh.length) {
      await toBg({ type: 'allowHeaders', owner, urls: fresh, referer: item.referer, origin: item.origin });
    }
  };
}

// ---------------------------------------------------------------------------
// Analyse (qualités disponibles, durée, DRM)

async function analyze(item) {
  const allow = headerAllower('a:' + item.id, item);
  await allow([item.url]);
  const signal = AbortSignal.timeout(20000);
  const text = await fetchText(item.url, { signal, tries: 3 });

  if (item.kind === 'hls') {
    const pl = parseM3U8(text, item.url);
    if (pl.type === 'master') {
      const variants = pl.variants.map((v) => ({
        id: v.url,
        label: v.height ? `${v.height}p` : v.bandwidth ? `${Math.round(v.bandwidth / 1000)} kb/s` : 'Auto',
        height: v.height,
        width: v.width,
        bandwidth: v.bandwidth,
        fps: Math.round(v.frameRate) || 0,
        codec: shortCodec(v.codecs),
      }));
      let duration = 0;
      let live = false;
      let drm = pl.drm;
      if (pl.variants[0]) {
        try {
          await allow([pl.variants[0].url]);
          const media = parseM3U8(await fetchText(pl.variants[0].url, { signal, tries: 2 }), pl.variants[0].url);
          if (media.type === 'media') {
            duration = media.totalDuration;
            live = !media.endList;
            drm = drm || media.drm;
          }
        } catch {}
      }
      return {
        status: drm ? 'drm' : 'ready',
        variants,
        duration,
        live,
        separateAudio: pl.audios.some((a) => a.url),
        childUrls: [...pl.variants.map((v) => v.url), ...pl.audios.filter((a) => a.url).map((a) => a.url)],
      };
    }
    return {
      status: pl.drm ? 'drm' : 'ready',
      variants: [],
      duration: pl.totalDuration,
      live: !pl.endList,
    };
  }

  const m = parseMPD(text, item.url);
  const audioOnly = !m.video.length;
  const reps = audioOnly ? m.audio : m.video;
  return {
    status: m.drm ? 'drm' : m.live ? 'unsupported' : m.webmOnly ? 'unsupported' : 'ready',
    reason: m.live ? 'Direct DASH non pris en charge' : m.webmOnly ? 'Format WebM DASH : utilisez yt-dlp' : '',
    variants: reps.map((r) => ({
      id: r.id,
      label: r.height ? `${r.height}p` : `${Math.round(r.bandwidth / 1000)} kb/s`,
      height: r.height,
      width: r.width,
      bandwidth: r.bandwidth + (audioOnly ? 0 : m.audio[0]?.bandwidth || 0),
      fps: Math.round(r.frameRate) || 0,
      codec: shortCodec(r.codecs),
    })),
    duration: m.duration,
    live: m.live,
    audioOnly,
    separateAudio: !audioOnly && m.audio.length > 0,
    // Fichiers des représentations : déjà couverts par ce manifeste, inutile de les lister à part.
    childUrls: [...m.video, ...m.audio].flatMap((r) => [r.file, r.init?.url].filter(Boolean)),
  };
}

// ---------------------------------------------------------------------------
// Tâches

class Job {
  constructor(spec) {
    this.id = spec.id;
    this.item = spec.item;
    this.variantId = spec.variantId;
    this.concurrency = Math.min(16, Math.max(1, spec.concurrency || 8));
    this.controller = new AbortController();
    this.signal = this.controller.signal;
    this.canceled = false;
    this.stopRequested = false;
    this.stopWaiters = [];
    this.bytes = 0;
    this.workTotal = 0;
    this.workDone = 0;
    this.startedAt = performance.now();
    this.samples = [[this.startedAt, 0]];
    this.fields = { state: 'running' };
    this.allow = headerAllower(this.id, this.item);
    this.keys = new Map();
    this.timer = setInterval(() => this.report(), 500);
  }

  cancel() {
    this.canceled = true;
    this.controller.abort();
  }

  stop() {
    this.stopRequested = true;
    this.stopWaiters.splice(0).forEach((fn) => fn());
  }

  waitStopOr(ms) {
    if (this.stopRequested) return Promise.resolve();
    return Promise.race([sleep(ms, this.signal), new Promise((r) => this.stopWaiters.push(r))]);
  }

  set(fields) {
    Object.assign(this.fields, fields);
    this.report();
  }

  addWork(w) {
    this.workTotal += w;
  }

  done(w) {
    this.workDone += w;
  }

  report() {
    const now = performance.now();
    this.samples.push([now, this.bytes]);
    while (this.samples.length > 2 && now - this.samples[0][0] > 4000) this.samples.shift();
    const [t0, b0] = this.samples[0];
    const speed = now > t0 ? ((this.bytes - b0) * 1000) / (now - t0) : 0;
    const progress = this.workTotal ? Math.min(1, this.workDone / this.workTotal) : 0;
    const elapsed = (now - this.startedAt) / 1000;
    const eta = progress > 0.005 && progress < 1 ? (elapsed * (1 - progress)) / progress : null;
    toBg({
      type: 'jobUpdate',
      jobId: this.id,
      patch: { ...this.fields, received: this.bytes, speed, progress, eta, elapsed },
    }).catch(() => {});
  }

  fetchBytes(url, opts = {}) {
    return fetchBytes(url, { ...opts, signal: this.signal, onBytes: (n) => (this.bytes += n) });
  }

  async fetchText(url) {
    await this.allow([url]);
    return new TextDecoder().decode(await this.fetchBytes(url));
  }

  // Pool de connexions parallèles ; la première erreur arrête tout.
  async pool(count, worker, concurrency = this.concurrency) {
    let next = 0;
    let error = null;
    const run = async () => {
      while (!error && next < count) {
        const i = next++;
        try {
          await worker(i);
        } catch (e) {
          if (!error) {
            error = e;
            if (e.name !== 'AbortError') this.controller.abort();
          }
        }
      }
    };
    await Promise.all(Array.from({ length: Math.min(concurrency, count) }, run));
    if (error) throw error;
  }

  async decrypt(bytes, seg) {
    const k = seg.key;
    if (k.method !== 'AES-128') throw new Error(DRM_MESSAGE);
    let keyPromise = this.keys.get(k.uri);
    if (!keyPromise) {
      keyPromise = (async () => {
        await this.allow([k.uri]);
        const raw = await this.fetchBytes(k.uri);
        if (raw.length !== 16) throw new Error(DRM_MESSAGE);
        return crypto.subtle.importKey('raw', raw, 'AES-CBC', false, ['decrypt']);
      })();
      keyPromise.catch(() => this.keys.delete(k.uri));
      this.keys.set(k.uri, keyPromise);
    }
    const key = await keyPromise;
    const iv = new Uint8Array(16);
    if (k.iv) {
      const hex = k.iv.replace(/^0x/i, '').padStart(32, '0');
      for (let i = 0; i < 16; i++) iv[i] = parseInt(hex.substr(i * 2, 2), 16);
    } else {
      new DataView(iv.buffer).setUint32(12, seg.seq >>> 0);
    }
    return new Uint8Array(await crypto.subtle.decrypt({ name: 'AES-CBC', iv }, key, bytes));
  }

  dispose() {
    clearInterval(this.timer);
    jobs.delete(this.id);
  }
}

async function runJob(spec) {
  const job = new Job(spec);
  jobs.set(job.id, job);
  try {
    let result;
    if (spec.item.kind === 'hls') result = await downloadHls(job);
    else if (spec.item.kind === 'dash') result = await downloadDash(job);
    else result = await downloadDirect(job);
    clearInterval(job.timer);

    if (result.native) {
      job.report();
      await toBg({ type: 'native', jobId: job.id, size: result.size || 0 });
      return;
    }
    const files = result.files.map((f) => {
      const url = URL.createObjectURL(f.blob);
      blobUrls.add(url);
      return { url, ext: f.ext, suffix: f.suffix || '', size: f.blob.size };
    });
    job.workDone = job.workTotal;
    job.fields.state = 'saving';
    job.report();
    await toBg({ type: 'save', jobId: job.id, files });
  } catch (e) {
    clearInterval(job.timer);
    const canceled = job.canceled;
    console.error('[engine]', e);
    toBg({
      type: 'jobUpdate',
      jobId: job.id,
      patch: canceled ? { state: 'canceled' } : { state: 'error', error: e.message || String(e) },
    }).catch(() => {});
  } finally {
    job.dispose();
  }
}

// ---------------------------------------------------------------------------
// Fichiers directs : plusieurs connexions en parallèle sur des plages d'octets.

async function probe(job, url) {
  await job.allow([url]);
  const ctrl = new AbortController();
  const onAbort = () => ctrl.abort();
  job.signal.addEventListener('abort', onAbort, { once: true });
  try {
    const res = await fetch(url, { headers: { Range: 'bytes=0-0' }, credentials: 'include', signal: ctrl.signal, cache: 'no-store' });
    const mime = (res.headers.get('content-type') || '').split(';')[0].trim();
    let size = 0;
    let ranges = false;
    if (res.status === 206) {
      const m = /\/(\d+)\s*$/.exec(res.headers.get('content-range') || '');
      if (m) {
        size = +m[1];
        ranges = true;
      }
    } else if (res.ok) {
      size = +res.headers.get('content-length') || 0;
    } else {
      throw new Error(`Erreur HTTP ${res.status}`);
    }
    ctrl.abort();
    return { size, ranges, mime };
  } finally {
    job.signal.removeEventListener('abort', onAbort);
  }
}

async function downloadFile(job, url, { allowNative }) {
  let info;
  try {
    info = await probe(job, url);
  } catch (e) {
    if (job.signal.aborted) throw e;
    if (allowNative) return { native: true };
    throw e;
  }
  if (allowNative && (!info.ranges || info.size < NATIVE_BELOW)) return { native: true, size: info.size };

  if (!info.ranges || !info.size) {
    job.addWork(info.size || 1);
    const bytes = await job.fetchBytes(url);
    job.done(info.size || 1);
    return { blob: new Blob([bytes], { type: info.mime }), mime: info.mime };
  }

  const size = info.size;
  const chunk = Math.min(32 * MB, Math.max(2 * MB, Math.ceil(size / (job.concurrency * 4))));
  const count = Math.ceil(size / chunk);
  const parts = new Array(count);
  job.addWork(size);
  await job.pool(count, async (i) => {
    const offset = i * chunk;
    const length = Math.min(chunk, size - offset);
    const bytes = await job.fetchBytes(url, { range: { offset, length } });
    parts[i] = new Blob([bytes]);
    job.done(length);
  });
  return { blob: new Blob(parts, { type: info.mime }), mime: info.mime };
}

async function downloadDirect(job) {
  const r = await downloadFile(job, job.item.url, { allowNative: true });
  if (r.native) return r;
  return { files: [{ blob: r.blob, ext: job.item.ext || 'mp4' }] };
}

// ---------------------------------------------------------------------------
// Pistes segmentées (HLS / DASH)

// Délivre les segments dans l'ordre, même s'ils arrivent dans le désordre.
class Ordered {
  constructor(handler) {
    this.handler = handler;
    this.next = 0;
    this.buf = new Map();
  }
  put(i, value) {
    this.buf.set(i, value);
    while (this.buf.has(this.next)) {
      const v = this.buf.get(this.next);
      this.buf.delete(this.next);
      this.handler(v, this.next++);
    }
  }
}

class MediaTrack {
  constructor(job, name) {
    this.job = job;
    this.name = name;
    this.mode = null; // 'fmp4' | 'mux' | 'raw'
    this.init = null;
    this.frags = [];
    this.raw = [];
    this.rawExt = 'ts';
    this.mapBytes = null;
    this.duration = 0;
    this.sink = new Ordered((d) => d && this.process(d));
  }

  async prepare(initRef) {
    if (!initRef || this.mapBytes || this.mode) return;
    await this.job.allow([initRef.url]);
    this.mapBytes = await this.job.fetchBytes(initRef.url, { range: initRef.range });
  }

  async fetchSegment(seg, i) {
    while (i - this.sink.next > 64 && !this.job.signal.aborted) await sleep(50);
    let bytes = await this.job.fetchBytes(seg.url, { range: seg.range });
    if (seg.key) bytes = await this.job.decrypt(bytes, seg);
    this.sink.put(i, { bytes, seg });
  }

  process({ bytes, seg }) {
    if (!this.mode) this.detect(bytes);
    this.duration += seg.duration || 0;
    if (this.mode === 'fmp4') this.addFmp4(bytes);
    else if (this.mode === 'mux') this.transmux(bytes, seg);
    else this.raw.push(new Blob([bytes]));
  }

  detect(bytes) {
    if (this.mapBytes) {
      this.mode = 'fmp4';
      this.addFmp4(this.mapBytes);
      this.mapBytes = null;
    } else if (FMP4_BOXES.has(firstBoxType(bytes))) {
      this.mode = 'fmp4';
    } else if (isTs(bytes)) {
      if (probeTs(bytes).supported) this.setupMux();
      else this.mode = 'raw';
    } else {
      const audio = sniffPackedAudio(bytes);
      if (audio === 'aac') this.setupMux();
      else {
        this.mode = 'raw';
        this.rawExt = audio || 'ts';
      }
    }
  }

  addFmp4(bytes) {
    const { init, frags } = splitFragments(bytes);
    if (init && !this.init) this.init = init;
    for (const f of frags) this.frags.push(f);
  }

  setupMux() {
    this.mode = 'mux';
    this.out = [];
    this.tm = new self.muxjs.Transmuxer({ remux: true, keepOriginalTimestamps: true });
    this.tm.on('data', (s) => this.out.push(s));
  }

  transmux(bytes, seg) {
    if (seg.discontinuity && this.frags.length) this.tm.reset();
    this.tm.push(bytes);
    this.tm.flush();
    for (const s of this.out.splice(0)) {
      if (!this.init && s.initSegment?.length) this.addFmp4(s.initSegment);
      this.addFmp4(s.data);
    }
  }

  get isMp4() {
    return this.mode !== 'raw' && !!this.init && this.frags.length > 0;
  }

  get empty() {
    return this.mode === 'raw' ? !this.raw.length : !this.frags.length;
  }

  source() {
    return { init: this.init, fragments: this.frags };
  }
}

async function runSegmentTasks(job, tasks) {
  tasks.sort((a, b) => a.t - b.t);
  for (const t of tasks) job.addWork(t.w);
  await job.allow(tasks.map((t) => t.seg.url));
  await job.pool(tasks.length, async (k) => {
    const task = tasks[k];
    await task.track.fetchSegment(task.seg, task.i);
    job.done(task.w);
  });
}

// Poids d'un segment ≈ sa taille estimée en octets (pour une progression juste).
function trackTasks(track, segments, bandwidth) {
  let t = 0;
  return segments.map((seg, i) => {
    const task = { track, seg, i, t, w: ((bandwidth || 1e6) / 8) * (seg.duration || 1) };
    t += seg.duration || 0;
    return task;
  });
}

function finalize(job, tracks) {
  const filled = tracks.filter((t) => !t.empty);
  if (!filled.length) throw new Error('Aucune donnée vidéo reçue');
  job.set({ state: 'merging' });
  if (filled.every((t) => t.isMp4)) {
    const out = buildMp4(filled.map((t) => t.source()));
    return { files: [{ blob: out.blob, ext: out.hasVideo ? 'mp4' : 'm4a' }] };
  }
  // Codec non convertible dans le navigateur : on garde les flux tels quels.
  return {
    files: filled.map((t, i) => {
      const suffix = i > 0 || (filled.length > 1 && t.name === 'audio') ? ' (audio)' : '';
      if (t.isMp4) {
        const out = buildMp4([t.source()]);
        return { blob: out.blob, ext: out.hasVideo ? 'mp4' : 'm4a', suffix };
      }
      return { blob: new Blob(t.raw, { type: 'video/mp2t' }), ext: t.rawExt, suffix };
    }),
  };
}

// ---------------------------------------------------------------------------
// HLS

async function downloadHls(job) {
  const url = job.item.url;
  const pl = parseM3U8(await job.fetchText(url), url);
  let videoUrl = url;
  let audioUrl = null;
  let videoMedia = null;
  let bandwidth = 0;

  if (pl.type === 'master') {
    if (pl.drm) throw new Error(DRM_MESSAGE);
    if (!pl.variants.length) throw new Error('Aucune qualité trouvée dans la playlist');
    const v = pl.variants.find((x) => x.url === job.variantId) || pl.variants[0];
    videoUrl = v.url;
    bandwidth = v.bandwidth;
    if (v.audioGroup) {
      const group = pl.audios.filter((a) => a.groupId === v.audioGroup);
      const a =
        group.find((x) => x.isDefault && x.url) ||
        group.find((x) => x.url && /^(fr|fre|fra)/i.test(x.language)) ||
        group.find((x) => x.url);
      if (a && a.url !== v.url) audioUrl = a.url;
    }
    job.set({ quality: v.height ? `${v.height}p` : '' });
  } else {
    videoMedia = pl;
  }

  if (!videoMedia) videoMedia = parseM3U8(await job.fetchText(videoUrl), videoUrl);
  const audioMedia = audioUrl ? parseM3U8(await job.fetchText(audioUrl), audioUrl) : null;
  for (const m of [videoMedia, audioMedia]) {
    if (m && m.type !== 'media') throw new Error('Playlist HLS inattendue');
    if (m?.drm) throw new Error(DRM_MESSAGE);
  }

  const video = new MediaTrack(job, 'video');
  const audio = audioMedia ? new MediaTrack(job, 'audio') : null;

  if (!videoMedia.endList) {
    await recordLive(job, [
      { url: videoUrl, track: video },
      ...(audio ? [{ url: audioUrl, track: audio }] : []),
    ]);
    return finalize(job, [video, audio].filter(Boolean));
  }

  await video.prepare(videoMedia.segments[0]?.map);
  if (audio) await audio.prepare(audioMedia.segments[0]?.map);
  await runSegmentTasks(job, [
    ...trackTasks(video, videoMedia.segments, bandwidth),
    ...(audio ? trackTasks(audio, audioMedia.segments, 128000) : []),
  ]);
  return finalize(job, [video, audio].filter(Boolean));
}

// Direct : relit la playlist régulièrement jusqu'à ce que l'utilisateur arrête.
async function recordLive(job, inputs) {
  job.set({ live: true });
  const states = inputs.map((x) => ({ ...x, lastSeq: -1, index: 0, prepared: false }));
  const inflight = new Set();
  let active = 0;
  const queue = [];
  const limit = Math.min(job.concurrency, 4);
  const pump = () => {
    while (active < limit && queue.length) {
      const fn = queue.shift();
      active++;
      const p = fn().finally(() => {
        active--;
        inflight.delete(p);
        pump();
      });
      inflight.add(p);
    }
  };
  let recorded = 0;
  let ended = false;

  while (!job.stopRequested && !ended) {
    let target = 4;
    for (const s of states) {
      let pl;
      try {
        pl = parseM3U8(await job.fetchText(s.url), s.url);
      } catch (e) {
        if (job.signal.aborted) throw e;
        continue;
      }
      if (pl.type !== 'media') continue;
      if (pl.drm) throw new Error(DRM_MESSAGE);
      target = pl.targetDuration || target;
      if (pl.endList) ended = true;
      if (!s.prepared && pl.segments.length) {
        await s.track.prepare(pl.segments[0].map);
        s.prepared = true;
      }
      const fresh = pl.segments.filter((seg) => seg.seq > s.lastSeq);
      if (!fresh.length) continue;
      await job.allow(fresh.map((seg) => seg.url));
      for (const seg of fresh) {
        s.lastSeq = seg.seq;
        const i = s.index++;
        if (s === states[0]) recorded += seg.duration;
        queue.push(() =>
          s.track.fetchSegment(seg, i).catch((e) => {
            if (job.signal.aborted) throw e;
            s.track.sink.put(i, null); // segment perdu : on continue
          }),
        );
      }
      pump();
    }
    job.set({ liveDuration: recorded });
    if (!ended) await job.waitStopOr(Math.max(1000, target * 500));
  }
  job.set({ state: 'merging' });
  while (inflight.size) await Promise.allSettled([...inflight]);
  if (job.signal.aborted) throw new DOMException('Annulé', 'AbortError');
}

// ---------------------------------------------------------------------------
// DASH

async function downloadDash(job) {
  const url = job.item.url;
  const m = parseMPD(await job.fetchText(url), url);
  if (m.live) throw new Error('Les directs DASH ne sont pas pris en charge.');
  if (m.drm) throw new Error(DRM_MESSAGE);
  if (m.webmOnly) throw new Error('Format WebM DASH non pris en charge : utilisez le bouton yt-dlp.');

  const video = m.video.find((r) => r.id === job.variantId) || m.video[0] || null;
  const audio = (video && m.audio[0]) || (!video && (m.audio.find((r) => r.id === job.variantId) || m.audio[0])) || null;
  const reps = [video, audio].filter(Boolean);
  if (!reps.length) throw new Error('Aucun flux trouvé dans le manifeste');
  if (video?.height) job.set({ quality: `${video.height}p` });

  const tracks = [];
  const tasks = [];
  const files = [];
  for (const rep of reps) {
    const track = new MediaTrack(job, rep === audio && video ? 'audio' : 'video');
    tracks.push(track);
    if (rep.file) files.push({ rep, track });
    else {
      await track.prepare(rep.init);
      tasks.push(...trackTasks(track, rep.media, rep.bandwidth));
    }
  }

  // Représentations « fichier unique » (SegmentBase) : téléchargement par plages.
  for (const { rep, track } of files) {
    const r = await downloadFile(job, rep.file, { allowNative: false });
    const { init, frags } = await splitFragmentedBlob(r.blob);
    if (init && frags.length) {
      track.mode = 'fmp4';
      track.init = init;
      track.frags = frags;
    } else {
      track.mode = 'raw';
      track.raw = [r.blob];
      track.rawExt = /audio/.test(rep.mime) ? 'm4a' : 'mp4';
    }
  }
  if (tasks.length) await runSegmentTasks(job, tasks);
  return finalize(job, tracks);
}
