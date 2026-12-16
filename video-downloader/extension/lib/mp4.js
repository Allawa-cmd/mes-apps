// Outils ISO-BMFF (MP4) : découpe des segments fragmentés et assemblage d'un seul MP4
// à partir d'une ou plusieurs pistes (ex. vidéo et audio téléchargés séparément).
// Les données lourdes (mdat) restent des Blob : seules les petites boîtes sont lues en mémoire.

const CONTAINERS = new Set(['moov', 'trak', 'mdia', 'minf', 'stbl', 'mvex', 'edts', 'dinf', 'moof', 'traf']);

const fourcc = (u8, o) => String.fromCharCode(u8[o], u8[o + 1], u8[o + 2], u8[o + 3]);
const typeBytes = (t) => [t.charCodeAt(0), t.charCodeAt(1), t.charCodeAt(2), t.charCodeAt(3)];

export function scanBoxes(u8, start = 0, end = u8.length) {
  const boxes = [];
  const dv = new DataView(u8.buffer, u8.byteOffset, u8.byteLength);
  let o = start;
  while (o + 8 <= end) {
    let size = dv.getUint32(o);
    const type = fourcc(u8, o + 4);
    let header = 8;
    if (size === 1) {
      if (o + 16 > end) break;
      size = Number(dv.getBigUint64(o + 8));
      header = 16;
    } else if (size === 0) {
      size = end - o;
    }
    if (size < header || o + size > end) break;
    boxes.push({ type, start: o, size, header });
    o += size;
  }
  return boxes;
}

function parseNode(u8, box) {
  if (CONTAINERS.has(box.type)) {
    return {
      type: box.type,
      children: scanBoxes(u8, box.start + box.header, box.start + box.size).map((b) => parseNode(u8, b)),
    };
  }
  return { type: box.type, data: u8.subarray(box.start, box.start + box.size) };
}

function serialize(node) {
  if (node.data) return node.data;
  const parts = node.children.map(serialize);
  const size = 8 + parts.reduce((s, p) => s + p.length, 0);
  const out = new Uint8Array(size);
  new DataView(out.buffer).setUint32(0, size);
  out.set(typeBytes(node.type), 4);
  let o = 8;
  for (const p of parts) {
    out.set(p, o);
    o += p.length;
  }
  return out;
}

const child = (n, type) => (n && n.children ? n.children.find((c) => c.type === type) : undefined);
const kids = (n, type) => (n && n.children ? n.children.filter((c) => c.type === type) : []);

// Accès au contenu d'une boîte feuille ; `writable` la copie avant toute modification.
function leaf(node, writable = false) {
  if (writable && !node.copied) {
    node.data = node.data.slice();
    node.copied = true;
  }
  const d = node.data;
  const dv = new DataView(d.buffer, d.byteOffset, d.byteLength);
  const p = dv.getUint32(0) === 1 ? 16 : 8;
  return { dv, p, version: d[p] };
}

function readUint(dv, o, wide) {
  return wide ? Number(dv.getBigUint64(o)) : dv.getUint32(o);
}

function writeUint(dv, o, wide, value) {
  const v = Math.max(0, Math.round(value));
  if (wide) dv.setBigUint64(o, BigInt(v));
  else dv.setUint32(o, Math.min(v, 0xffffffff));
}

function fullBox(type, version, payload) {
  const out = new Uint8Array(12 + payload.length);
  const dv = new DataView(out.buffer);
  dv.setUint32(0, out.length);
  out.set(typeBytes(type), 4);
  out[8] = version;
  out.set(payload, 12);
  return out;
}

function makeFtyp() {
  const brands = ['isom', 'iso6', 'iso2', 'avc1', 'mp41'];
  const out = new Uint8Array(16 + brands.length * 4);
  const dv = new DataView(out.buffer);
  dv.setUint32(0, out.length);
  out.set(typeBytes('ftyp'), 4);
  out.set(typeBytes('isom'), 8);
  dv.setUint32(12, 0x200);
  brands.forEach((b, i) => out.set(typeBytes(b), 16 + i * 4));
  return out;
}

function makeMehd(duration) {
  const wide = duration > 0xffffffff;
  const payload = new Uint8Array(wide ? 8 : 4);
  writeUint(new DataView(payload.buffer), 0, wide, duration);
  return { type: 'mehd', data: fullBox('mehd', wide ? 1 : 0, payload) };
}

function makeTrex(trackId) {
  const payload = new Uint8Array(20);
  const dv = new DataView(payload.buffer);
  dv.setUint32(0, trackId);
  dv.setUint32(4, 1);
  return { type: 'trex', data: fullBox('trex', 0, payload) };
}

function trunDuration(trun, defaultDuration) {
  const { dv, p } = leaf(trun);
  const flags = dv.getUint32(p) & 0xffffff;
  const count = dv.getUint32(p + 4);
  if (!(flags & 0x100)) return count * defaultDuration;
  let o = p + 8;
  if (flags & 0x1) o += 4;
  if (flags & 0x4) o += 4;
  const stride = 4 * [0x100, 0x200, 0x400, 0x800].filter((b) => flags & b).length;
  let sum = 0;
  for (let i = 0; i < count && o + 4 <= dv.byteLength; i++, o += stride) sum += dv.getUint32(o);
  return sum;
}

// Le edit list est exprimé dans l'échelle de temps du film : à recalculer si on change de moov.
function rescaleElst(trak, factor) {
  for (const elst of kids(child(trak, 'edts'), 'elst')) {
    const { dv, p, version } = leaf(elst, true);
    const count = dv.getUint32(p + 4);
    const wide = version === 1;
    const entry = wide ? 20 : 12;
    for (let i = 0, o = p + 8; i < count && o + entry <= dv.byteLength; i++, o += entry) {
      writeUint(dv, o, wide, readUint(dv, o, wide) * factor);
    }
  }
}

/**
 * Découpe un tampon MP4 fragmenté (segment HLS/DASH ou sortie de mux.js).
 * Retourne le moov éventuel et les paires moof + mdat (mdat stocké en Blob).
 */
export function splitFragments(u8) {
  let init = null;
  const frags = [];
  let pending = null;
  for (const b of scanBoxes(u8)) {
    if (b.type === 'moov') init = u8.slice(b.start, b.start + b.size);
    else if (b.type === 'moof') pending = { moof: u8.slice(b.start, b.start + b.size), srcPos: b.start };
    else if (b.type === 'mdat' && pending) {
      frags.push({ ...pending, mdat: new Blob([u8.subarray(b.start, b.start + b.size)]) });
      pending = null;
    }
  }
  return { init, frags };
}

/** Même chose pour un fichier complet stocké en Blob, sans le charger en mémoire. */
export async function splitFragmentedBlob(blob) {
  let init = null;
  const frags = [];
  let pending = null;
  let o = 0;
  while (o + 8 <= blob.size) {
    const h = new Uint8Array(await blob.slice(o, o + 16).arrayBuffer());
    const dv = new DataView(h.buffer);
    let size = dv.getUint32(0);
    const type = fourcc(h, 4);
    if (size === 1) size = Number(dv.getBigUint64(8));
    else if (size === 0) size = blob.size - o;
    if (size < 8 || o + size > blob.size) break;
    if (type === 'moov') init = new Uint8Array(await blob.slice(o, o + size).arrayBuffer());
    else if (type === 'moof') pending = { moof: new Uint8Array(await blob.slice(o, o + size).arrayBuffer()), srcPos: o };
    else if (type === 'mdat' && pending) {
      frags.push({ ...pending, mdat: blob.slice(o, o + size) });
      pending = null;
    }
    o += size;
  }
  return { init, frags };
}

/**
 * Assemble un MP4 fragmenté lisible partout à partir de plusieurs sources.
 * sources: [{ init: Uint8Array (moov), fragments: [{ moof: Uint8Array, mdat: Blob, srcPos }] }]
 * - renumérote les pistes (vidéo 1, audio 2...)
 * - répare les sauts de timeline (discontinuités HLS) et remet le début à 0
 * - entrelace les fragments par temps, renseigne la durée totale.
 */
export function buildMp4(sources) {
  const tracks = new Map();
  const traks = [];
  const trexes = [];
  const idMaps = [];
  let baseMoov = null;
  let movieTimescale = 1000;
  let nextId = 1;

  for (const src of sources) {
    if (!src.init) throw new Error('Segment d’initialisation MP4 manquant');
    const moovBox = scanBoxes(src.init).find((b) => b.type === 'moov');
    if (!moovBox) throw new Error('Segment d’initialisation MP4 invalide');
    const moov = parseNode(src.init, moovBox);
    const mvhd = child(moov, 'mvhd');
    const m = leaf(mvhd);
    const srcTimescale = m.dv.getUint32(m.p + (m.version === 1 ? 20 : 12)) || 1000;
    if (!baseMoov) {
      baseMoov = moov;
      movieTimescale = srcTimescale;
    }
    const trexById = new Map();
    for (const t of kids(child(moov, 'mvex'), 'trex')) {
      const { dv, p } = leaf(t);
      trexById.set(dv.getUint32(p + 4), t);
    }
    const map = new Map();
    for (const trak of kids(moov, 'trak')) {
      const tkhd = child(trak, 'tkhd');
      const T = leaf(tkhd, true);
      const idPos = T.p + (T.version === 1 ? 20 : 12);
      const oldId = T.dv.getUint32(idPos);
      const newId = nextId++;
      T.dv.setUint32(idPos, newId);
      map.set(oldId, newId);

      const mdia = child(trak, 'mdia');
      const md = leaf(child(mdia, 'mdhd'));
      const timescale = md.dv.getUint32(md.p + (md.version === 1 ? 20 : 12)) || 90000;
      const hd = leaf(child(mdia, 'hdlr'));
      const handler = fourcc(new Uint8Array(hd.dv.buffer, hd.dv.byteOffset, hd.dv.byteLength), hd.p + 8);
      if (srcTimescale !== movieTimescale) rescaleElst(trak, movieTimescale / srcTimescale);

      const trex = trexById.get(oldId) || makeTrex(oldId);
      const X = leaf(trex, true);
      X.dv.setUint32(X.p + 4, newId);
      tracks.set(newId, {
        timescale,
        handler,
        tkhd,
        defaultDuration: X.dv.getUint32(X.p + 12),
        first: null,
        end: null,
        offset: 0,
        shift: 0,
      });
      traks.push(trak);
      trexes.push(trex);
    }
    idMaps.push(map);
  }
  if (!baseMoov || !tracks.size) throw new Error('Aucune piste trouvée');

  // Lecture des fragments.
  const frags = [];
  sources.forEach((src, si) => {
    const map = idMaps[si];
    const fallbackId = map.values().next().value;
    src.fragments.forEach((f, fi) => {
      const box = scanBoxes(f.moof)[0];
      if (!box) return;
      const moof = parseNode(f.moof, box);
      const trafs = [];
      for (const traf of kids(moof, 'traf')) {
        const tfhd = child(traf, 'tfhd');
        if (!tfhd) continue;
        const H = leaf(tfhd, true);
        const flags = H.dv.getUint32(H.p) & 0xffffff;
        const id = map.get(H.dv.getUint32(H.p + 4)) ?? fallbackId;
        H.dv.setUint32(H.p + 4, id);
        const tr = tracks.get(id);
        let o = H.p + 8;
        let baseOffsetPos = null;
        if (flags & 0x1) {
          baseOffsetPos = o;
          o += 8;
        }
        if (flags & 0x2) o += 4;
        const defaultDuration = flags & 0x8 ? H.dv.getUint32(o) : tr.defaultDuration;
        const tfdt = child(traf, 'tfdt');
        let base = null;
        if (tfdt) {
          const D = leaf(tfdt);
          base = readUint(D.dv, D.p + 4, D.version === 1);
        }
        let dur = 0;
        for (const trun of kids(traf, 'trun')) dur += trunDuration(trun, defaultDuration);
        trafs.push({ id, tfhd, tfdt, baseOffsetPos, base, dur, start: 0 });
      }
      if (trafs.length) frags.push({ si, fi, moof, mdat: f.mdat, srcPos: f.srcPos || 0, trafs, key: 0 });
    });
  });
  if (!frags.length) throw new Error('Aucune donnée média reçue');

  // Timeline continue par piste (corrige les retours en arrière / grands sauts).
  for (const f of frags) {
    for (const t of f.trafs) {
      const tr = tracks.get(t.id);
      let start;
      if (t.base == null) start = tr.end ?? 0;
      else {
        start = t.base + tr.offset;
        if (tr.end != null && (start < tr.end - tr.timescale * 0.5 || start > tr.end + tr.timescale * 10)) {
          tr.offset += tr.end - start;
          start = tr.end;
        }
      }
      t.start = start;
      if (tr.first == null) tr.first = start;
      tr.end = start + t.dur;
    }
  }

  // Début du fichier à 0 en conservant l'écart audio / vidéo.
  let minSec = Infinity;
  for (const tr of tracks.values()) if (tr.first != null) minSec = Math.min(minSec, tr.first / tr.timescale);
  for (const tr of tracks.values()) tr.shift = Math.round(minSec * tr.timescale);
  for (const f of frags) {
    let key = Infinity;
    for (const t of f.trafs) {
      const tr = tracks.get(t.id);
      const v = Math.max(0, t.start - tr.shift);
      if (t.tfdt) {
        const D = leaf(t.tfdt, true);
        writeUint(D.dv, D.p + 4, D.version === 1, v);
      }
      key = Math.min(key, v / tr.timescale);
    }
    f.key = key;
  }
  frags.sort((a, b) => a.key - b.key || a.si - b.si || a.fi - b.fi);

  // moov final.
  let maxDur = 0;
  for (const tr of tracks.values()) {
    const d = tr.end != null ? (tr.end - tr.shift) / tr.timescale : 0;
    maxDur = Math.max(maxDur, d);
    const T = leaf(tr.tkhd, true);
    writeUint(T.dv, T.p + (T.version === 1 ? 28 : 20), T.version === 1, d * movieTimescale);
  }
  const movieDuration = Math.round(maxDur * movieTimescale);
  const mvhd = child(baseMoov, 'mvhd');
  const M = leaf(mvhd, true);
  writeUint(M.dv, M.p + (M.version === 1 ? 24 : 16), M.version === 1, movieDuration);
  M.dv.setUint32(M.dv.byteLength - 4, nextId);

  const others = baseMoov.children.filter((c) => !['mvhd', 'trak', 'mvex', 'iods', 'pssh'].includes(c.type));
  const moov = {
    type: 'moov',
    children: [mvhd, ...others, ...traks, { type: 'mvex', children: [makeMehd(movieDuration), ...trexes] }],
  };

  const ftyp = makeFtyp();
  const moovBytes = serialize(moov);
  const parts = [ftyp, moovBytes];
  let pos = ftyp.length + moovBytes.length;
  frags.forEach((f, i) => {
    const mfhd = child(f.moof, 'mfhd');
    if (mfhd) {
      const F = leaf(mfhd, true);
      F.dv.setUint32(F.p + 4, i + 1);
    }
    for (const t of f.trafs) {
      if (t.baseOffsetPos == null) continue;
      const H = leaf(t.tfhd, true);
      const old = Number(H.dv.getBigUint64(t.baseOffsetPos));
      H.dv.setBigUint64(t.baseOffsetPos, BigInt(Math.max(0, pos + (old - f.srcPos))));
    }
    const mb = serialize(f.moof);
    parts.push(mb, f.mdat);
    pos += mb.length + (f.mdat.size ?? f.mdat.byteLength);
  });

  const hasVideo = [...tracks.values()].some((t) => t.handler === 'vide');
  return {
    blob: new Blob(parts, { type: hasVideo ? 'video/mp4' : 'audio/mp4' }),
    hasVideo,
    duration: maxDur,
  };
}
