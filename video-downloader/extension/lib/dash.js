// Parseur de manifestes DASH (.mpd). Utilise DOMParser : à exécuter dans le document offscreen.

const children = (el, name) => (el ? [...el.children].filter((c) => c.localName === name) : []);
const child = (el, name) => children(el, name)[0] || null;

export function parseDuration(s) {
  if (!s) return 0;
  const m =
    /^P(?:(\d+(?:\.\d+)?)Y)?(?:(\d+(?:\.\d+)?)M)?(?:(\d+(?:\.\d+)?)D)?(?:T(?:(\d+(?:\.\d+)?)H)?(?:(\d+(?:\.\d+)?)M)?(?:(\d+(?:\.\d+)?)S)?)?$/.exec(
      s.trim(),
    );
  if (!m) return 0;
  const [y, mo, d, h, mi, sec] = m.slice(1).map((x) => +x || 0);
  return y * 31536000 + mo * 2592000 + d * 86400 + h * 3600 + mi * 60 + sec;
}

function resolveBase(base, el) {
  const b = child(el, 'BaseURL');
  if (!b || !b.textContent.trim()) return base;
  try {
    return new URL(b.textContent.trim(), base).href;
  } catch {
    return base;
  }
}

const resolve = (u, base) => new URL(u, base).href;

function parseRange(str) {
  const m = /^(\d+)-(\d+)$/.exec(String(str || '').trim());
  return m ? { offset: +m[1], length: +m[2] - +m[1] + 1 } : null;
}

function fillTemplate(tpl, vars) {
  return tpl.replace(/\$(RepresentationID|Number|Bandwidth|Time)(?:%0(\d+)d)?\$|\$\$/g, (all, name, width) => {
    if (all === '$$') return '$';
    let v = String(vars[name] ?? '');
    if (width) v = v.padStart(+width, '0');
    return v;
  });
}

// Fusionne les SegmentTemplate de Period > AdaptationSet > Representation.
function mergedTemplate(levels) {
  let attrs = null;
  let timeline = null;
  for (const el of levels) {
    const st = child(el, 'SegmentTemplate');
    if (!st) continue;
    attrs = attrs || {};
    for (const a of st.attributes) attrs[a.name] = a.value;
    const tl = child(st, 'SegmentTimeline');
    if (tl) timeline = tl;
  }
  return attrs ? { attrs, timeline } : null;
}

function deepest(levels, name) {
  let found = null;
  for (const el of levels) found = child(el, name) || found;
  return found;
}

function buildSegments(levels, rep, base, periodDuration) {
  const tpl = mergedTemplate(levels);
  if (tpl && tpl.attrs.media) {
    const a = tpl.attrs;
    const timescale = +a.timescale || 1;
    const startNumber = a.startNumber != null ? +a.startNumber : 1;
    const pto = +a.presentationTimeOffset || 0;
    const vars = { RepresentationID: rep.id, Bandwidth: rep.bandwidth };
    const init = a.initialization ? { url: resolve(fillTemplate(a.initialization, vars), base), range: null } : null;
    const media = [];
    if (tpl.timeline) {
      const S = children(tpl.timeline, 'S');
      let t = 0;
      let number = startNumber;
      for (let i = 0; i < S.length; i++) {
        const s = S[i];
        if (s.hasAttribute('t')) t = +s.getAttribute('t');
        const d = +s.getAttribute('d');
        if (!d) continue;
        let r = +(s.getAttribute('r') || 0);
        if (r < 0) {
          const next = S[i + 1];
          const end = next && next.hasAttribute('t') ? +next.getAttribute('t') : pto + periodDuration * timescale;
          r = Math.max(0, Math.ceil((end - t) / d - 1e-6) - 1);
        }
        for (let k = 0; k <= r; k++) {
          media.push({
            url: resolve(fillTemplate(a.media, { ...vars, Number: number, Time: t }), base),
            range: null,
            duration: d / timescale,
          });
          t += d;
          number++;
        }
      }
    } else if (+a.duration) {
      const d = +a.duration;
      if (!periodDuration) throw new Error('Durée du manifeste DASH inconnue');
      const count = Math.max(1, Math.ceil((periodDuration * timescale) / d - 1e-3));
      for (let k = 0; k < count; k++) {
        media.push({
          url: resolve(fillTemplate(a.media, { ...vars, Number: startNumber + k, Time: pto + k * d }), base),
          range: null,
          duration: Math.min(d / timescale, periodDuration - (k * d) / timescale),
        });
      }
    }
    return { init, media };
  }

  const list = deepest(levels, 'SegmentList');
  if (list) {
    const timescale = +list.getAttribute('timescale') || 1;
    const d = +list.getAttribute('duration') || 0;
    const initEl = child(list, 'Initialization');
    const init = initEl
      ? {
          url: initEl.getAttribute('sourceURL') ? resolve(initEl.getAttribute('sourceURL'), base) : base,
          range: parseRange(initEl.getAttribute('range')),
        }
      : null;
    const media = children(list, 'SegmentURL').map((s) => ({
      url: s.getAttribute('media') ? resolve(s.getAttribute('media'), base) : base,
      range: parseRange(s.getAttribute('mediaRange')),
      duration: d / timescale,
    }));
    return { init, media };
  }

  // SegmentBase ou simple BaseURL : un seul fichier MP4 fragmenté par représentation.
  return { file: base };
}

export function parseMPD(text, manifestUrl) {
  const doc = new DOMParser().parseFromString(text, 'application/xml');
  const mpd = doc.documentElement;
  if (!mpd || mpd.localName !== 'MPD') throw new Error('Manifeste DASH invalide');
  const live = mpd.getAttribute('type') === 'dynamic';
  const mpdDuration = parseDuration(mpd.getAttribute('mediaPresentationDuration'));
  const mpdBase = resolveBase(manifestUrl, mpd);

  const periods = children(mpd, 'Period');
  const timed = periods.map((p, i) => {
    let dur = parseDuration(p.getAttribute('duration'));
    const start = parseDuration(p.getAttribute('start'));
    if (!dur) {
      const next = periods[i + 1];
      if (next && next.getAttribute('start')) dur = parseDuration(next.getAttribute('start')) - start;
      else if (mpdDuration) dur = mpdDuration - start;
    }
    return { el: p, duration: dur };
  });
  // Plusieurs périodes = souvent des pubs : on garde la plus longue.
  const period = timed.sort((a, b) => b.duration - a.duration)[0];
  if (!period) throw new Error('Manifeste DASH vide');

  const periodBase = resolveBase(mpdBase, period.el);
  let drm = false;
  const video = [];
  const audio = [];

  for (const as of children(period.el, 'AdaptationSet')) {
    const asBase = resolveBase(periodBase, as);
    const asProtected = children(as, 'ContentProtection').length > 0;
    for (const repEl of children(as, 'Representation')) {
      const mime = repEl.getAttribute('mimeType') || as.getAttribute('mimeType') || '';
      const codecs = repEl.getAttribute('codecs') || as.getAttribute('codecs') || '';
      const contentType = as.getAttribute('contentType') || mime.split('/')[0];
      const kind = contentType === 'video' ? 'video' : contentType === 'audio' ? 'audio' : null;
      if (!kind || /stpp|wvtt|ttml/.test(codecs)) continue;
      const isProtected = asProtected || children(repEl, 'ContentProtection').length > 0;
      if (isProtected) drm = true;
      const rep = {
        id: repEl.getAttribute('id') || String(video.length + audio.length),
        bandwidth: +repEl.getAttribute('bandwidth') || 0,
        width: +(repEl.getAttribute('width') || as.getAttribute('width') || 0),
        height: +(repEl.getAttribute('height') || as.getAttribute('height') || 0),
        frameRate: parseFrameRate(repEl.getAttribute('frameRate') || as.getAttribute('frameRate')),
        codecs,
        mime,
        lang: as.getAttribute('lang') || '',
        protected: isProtected,
      };
      const base = resolveBase(asBase, repEl);
      Object.assign(rep, buildSegments([period.el, as, repEl], rep, base, period.duration));
      (kind === 'video' ? video : audio).push(rep);
    }
  }

  const preferMp4 = (list) => (list.some((r) => !/webm/.test(r.mime)) ? list.filter((r) => !/webm/.test(r.mime)) : list);
  const v = preferMp4(video).sort(
    (a, b) => b.height - a.height || b.frameRate - a.frameRate || b.bandwidth - a.bandwidth,
  );
  const a = preferMp4(audio).sort((x, y) => y.bandwidth - x.bandwidth);
  return {
    live,
    duration: period.duration || mpdDuration,
    drm,
    webmOnly: v.length > 0 && v.every((r) => /webm/.test(r.mime)),
    video: v,
    audio: a,
  };
}

function parseFrameRate(s) {
  if (!s) return 0;
  const [n, d] = String(s).split('/').map(Number);
  return d ? n / d : n || 0;
}
