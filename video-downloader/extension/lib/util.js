// Petites fonctions partagées entre le service worker, le moteur et la popup.

export const DRM_MESSAGE =
  'Vidéo protégée par DRM (Widevine / PlayReady / FairPlay) : le téléchargement est impossible.';

export const COMPANION_HOST = 'com.videodownloader.companion';

// Nom de fichier valide sous Windows / macOS / Linux.
export function sanitizeFilename(name, max = 120) {
  let s = String(name || '')
    .replace(/[\u0000-\u001f\u007f]/g, ' ')
    .replace(/[\\/:*?"<>|~]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim()
    .replace(/^[.\s]+|[.\s]+$/g, '');
  if (s.length > max) s = s.slice(0, max).trim();
  if (!s || /^(con|prn|aux|nul|com\d|lpt\d)$/i.test(s)) s = 'video';
  return s;
}

// Clé de déduplication : même fichier même si les jetons d'URL changent.
export function mediaKey(url) {
  try {
    const u = new URL(url);
    return u.origin + u.pathname;
  } catch {
    return url;
  }
}

export function hostOf(url) {
  try {
    return new URL(url).hostname;
  } catch {
    return '';
  }
}

export function shortCodec(codecs = '') {
  const c = codecs.toLowerCase();
  const video = /avc1|avc3/.test(c)
    ? 'H.264'
    : /hvc1|hev1/.test(c)
      ? 'HEVC'
      : /av01/.test(c)
        ? 'AV1'
        : /vp09|vp9/.test(c)
          ? 'VP9'
          : /vp8/.test(c)
            ? 'VP8'
            : '';
  return video;
}
