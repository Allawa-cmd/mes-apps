// Détection rapide du contenu d'un segment : MPEG-TS (codecs via la PAT/PMT), audio brut ou MP4 fragmenté.

// Types de flux que mux.js sait convertir en MP4 : H.264 et AAC (ADTS).
const SUPPORTED = new Set([0x1b, 0x0f]);
// Flux de données sans image ni son (ID3, SCTE-35, privé...).
const IGNORED = new Set([0x05, 0x06, 0x0d, 0x15, 0x86, 0xfc]);

export function isTs(u8) {
  return u8.length >= 188 && u8[0] === 0x47 && (u8.length < 376 || u8[188] === 0x47);
}

export function probeTs(u8) {
  let start = -1;
  for (let o = 0; o < Math.min(188, u8.length - 188); o++) {
    if (u8[o] === 0x47 && u8[o + 188] === 0x47) {
      start = o;
      break;
    }
  }
  const types = [];
  if (start >= 0) {
    let pmtPid = -1;
    for (let p = start; p + 188 <= u8.length && !types.length; p += 188) {
      if (u8[p] !== 0x47) continue;
      const pusi = u8[p + 1] & 0x40;
      const pid = ((u8[p + 1] & 0x1f) << 8) | u8[p + 2];
      const afc = (u8[p + 3] >> 4) & 3;
      if (!pusi || afc === 0 || afc === 2 || (pid !== 0 && pid !== pmtPid)) continue;
      let off = p + 4;
      if (afc === 3) off += 1 + u8[off];
      off += 1 + u8[off]; // pointer_field
      if (off + 12 > p + 188) continue;
      const tableId = u8[off];
      const sectionLength = ((u8[off + 1] & 0x0f) << 8) | u8[off + 2];
      const end = Math.min(off + 3 + sectionLength - 4, p + 188);
      if (pid === 0 && tableId === 0) {
        for (let i = off + 8; i + 4 <= end; i += 4) {
          const program = (u8[i] << 8) | u8[i + 1];
          if (program !== 0) {
            pmtPid = ((u8[i + 2] & 0x1f) << 8) | u8[i + 3];
            break;
          }
        }
      } else if (pid === pmtPid && tableId === 2) {
        const infoLen = ((u8[off + 10] & 0x0f) << 8) | u8[off + 11];
        for (let i = off + 12 + infoLen; i + 5 <= end; ) {
          types.push(u8[i]);
          i += 5 + (((u8[i + 3] & 0x0f) << 8) | u8[i + 4]);
        }
      }
    }
  }
  const media = types.filter((t) => !IGNORED.has(t));
  const supported = media.length ? media.every((t) => SUPPORTED.has(t)) : true;
  return { types, supported };
}

// Audio « packed » des HLS audio-only : AAC (ADTS), MP3, AC-3...
export function sniffPackedAudio(u8) {
  let o = 0;
  if (u8[0] === 0x49 && u8[1] === 0x44 && u8[2] === 0x33 && u8.length > 10) {
    o = 10 + ((u8[6] & 0x7f) << 21) + ((u8[7] & 0x7f) << 14) + ((u8[8] & 0x7f) << 7) + (u8[9] & 0x7f);
  }
  if (o + 2 > u8.length) return null;
  if (u8[o] === 0xff && (u8[o + 1] & 0xf6) === 0xf0) return 'aac';
  if (u8[o] === 0xff && (u8[o + 1] & 0xe0) === 0xe0) return 'mp3';
  if (u8[o] === 0x0b && u8[o + 1] === 0x77) return 'ac3';
  return null;
}

export function firstBoxType(u8) {
  if (u8.length < 8) return '';
  return String.fromCharCode(u8[4], u8[5], u8[6], u8[7]);
}
