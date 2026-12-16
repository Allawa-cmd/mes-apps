// Parseur de playlists HLS (.m3u8) : playlists maîtres (qualités) et playlists média (segments).

export function parseAttributes(str) {
  const attrs = {};
  const re = /([A-Z0-9-]+)=("[^"]*"|[^,]*)/g;
  let m;
  while ((m = re.exec(str))) {
    let v = m[2];
    if (v.startsWith('"')) v = v.slice(1, -1);
    attrs[m[1]] = v;
  }
  return attrs;
}

function resolve(uri, base) {
  try {
    return new URL(uri, base).href;
  } catch {
    return uri;
  }
}

function parseByterange(str) {
  const m = /^(\d+)(?:@(\d+))?$/.exec(String(str).trim());
  if (!m) return null;
  return { length: +m[1], offset: m[2] != null ? +m[2] : undefined };
}

// Une clé est une DRM dès qu'elle n'est pas du simple AES-128 « identity ».
export function isDrmKey(a) {
  const method = (a.METHOD || '').toUpperCase();
  if (!method || method === 'NONE') return false;
  if (method !== 'AES-128') return true;
  const fmt = (a.KEYFORMAT || 'identity').toLowerCase();
  return fmt !== 'identity' || /^skd:/i.test(a.URI || '');
}

export function parseM3U8(text, baseUrl) {
  const lines = String(text)
    .replace(/^﻿/, '')
    .split(/\r?\n/)
    .map((l) => l.trim())
    .filter(Boolean);
  if (!lines.length || !lines[0].startsWith('#EXTM3U')) throw new Error('Playlist HLS invalide');
  const isMaster = lines.some((l) => l.startsWith('#EXT-X-STREAM-INF'));
  return isMaster ? parseMaster(lines, baseUrl) : parseMedia(lines, baseUrl);
}

function parseMaster(lines, baseUrl) {
  const variants = [];
  const audios = [];
  let drm = false;
  const seen = new Set();
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i];
    if (line.startsWith('#EXT-X-STREAM-INF:')) {
      const a = parseAttributes(line.slice(18));
      let j = i + 1;
      while (j < lines.length && lines[j].startsWith('#')) j++;
      if (j >= lines.length) break;
      const url = resolve(lines[j], baseUrl);
      i = j;
      if (seen.has(url)) continue;
      seen.add(url);
      const res = /(\d+)x(\d+)/.exec(a.RESOLUTION || '');
      variants.push({
        url,
        bandwidth: +a['AVERAGE-BANDWIDTH'] || +a.BANDWIDTH || 0,
        peakBandwidth: +a.BANDWIDTH || 0,
        width: res ? +res[1] : 0,
        height: res ? +res[2] : 0,
        codecs: a.CODECS || '',
        frameRate: +a['FRAME-RATE'] || 0,
        audioGroup: a.AUDIO || null,
      });
    } else if (line.startsWith('#EXT-X-MEDIA:')) {
      const a = parseAttributes(line.slice(13));
      if (a.TYPE === 'AUDIO') {
        audios.push({
          groupId: a['GROUP-ID'] || '',
          name: a.NAME || '',
          language: a.LANGUAGE || '',
          isDefault: a.DEFAULT === 'YES',
          url: a.URI ? resolve(a.URI, baseUrl) : null,
          channels: parseInt(a.CHANNELS, 10) || 0,
        });
      }
    } else if (line.startsWith('#EXT-X-SESSION-KEY:')) {
      if (isDrmKey(parseAttributes(line.slice(19)))) drm = true;
    }
  }
  const isAudioOnly = (v) => !v.height && v.codecs && !/avc|hvc|hev|av01|vp0?9|vp8/i.test(v.codecs);
  variants.sort(
    (a, b) =>
      isAudioOnly(a) - isAudioOnly(b) ||
      b.height - a.height ||
      b.frameRate - a.frameRate ||
      b.bandwidth - a.bandwidth,
  );
  return { type: 'master', variants, audios, drm };
}

function parseMedia(lines, baseUrl) {
  const segments = [];
  let mediaSequence = 0;
  let targetDuration = 0;
  let endList = false;
  let playlistType = '';
  let duration = 0;
  let range = null;
  let key = null;
  let map = null;
  let discontinuity = false;
  let drm = false;
  const lastEnd = new Map();

  for (const line of lines) {
    if (!line.startsWith('#')) {
      const url = resolve(line, baseUrl);
      let r = null;
      if (range) {
        const offset = range.offset != null ? range.offset : lastEnd.get(url) || 0;
        r = { offset, length: range.length };
        lastEnd.set(url, offset + range.length);
      }
      segments.push({
        url,
        duration,
        seq: mediaSequence + segments.length,
        key,
        map,
        range: r,
        discontinuity,
      });
      duration = 0;
      range = null;
      discontinuity = false;
    } else if (line.startsWith('#EXTINF:')) {
      duration = parseFloat(line.slice(8)) || 0;
    } else if (line.startsWith('#EXT-X-MEDIA-SEQUENCE:')) {
      mediaSequence = parseInt(line.slice(22), 10) || 0;
    } else if (line.startsWith('#EXT-X-TARGETDURATION:')) {
      targetDuration = parseFloat(line.slice(22)) || 0;
    } else if (line.startsWith('#EXT-X-ENDLIST')) {
      endList = true;
    } else if (line.startsWith('#EXT-X-PLAYLIST-TYPE:')) {
      playlistType = line.slice(21).trim().toUpperCase();
    } else if (line.startsWith('#EXT-X-BYTERANGE:')) {
      range = parseByterange(line.slice(17));
    } else if (line.startsWith('#EXT-X-DISCONTINUITY') && !line.startsWith('#EXT-X-DISCONTINUITY-SEQUENCE')) {
      discontinuity = true;
    } else if (line.startsWith('#EXT-X-KEY:')) {
      const a = parseAttributes(line.slice(11));
      const method = (a.METHOD || 'NONE').toUpperCase();
      if (method === 'NONE') key = null;
      else {
        if (isDrmKey(a)) drm = true;
        key = { method, uri: a.URI ? resolve(a.URI, baseUrl) : '', iv: a.IV || null };
      }
    } else if (line.startsWith('#EXT-X-MAP:')) {
      const a = parseAttributes(line.slice(11));
      let r = null;
      if (a.BYTERANGE) {
        const br = parseByterange(a.BYTERANGE);
        if (br) r = { offset: br.offset || 0, length: br.length };
      }
      map = { url: resolve(a.URI, baseUrl), range: r };
    }
  }
  const totalDuration = segments.reduce((s, x) => s + x.duration, 0);
  return {
    type: 'media',
    segments,
    targetDuration,
    mediaSequence,
    endList: endList || playlistType === 'VOD',
    totalDuration,
    drm,
    encrypted: segments.some((s) => s.key),
  };
}
