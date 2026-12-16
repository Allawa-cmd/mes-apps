// Repère les vidéos présentes dans la page (<video>, <audio>, og:video) même avant leur lecture.
(() => {
  const seen = new Set();

  function scan() {
    const media = [];
    const add = (url, kind) => {
      if (!url || !/^https?:/i.test(url) || seen.has(url)) return;
      seen.add(url);
      media.push({ url, media: kind });
    };
    for (const el of document.querySelectorAll('video, audio')) {
      const kind = el.localName === 'audio' ? 'audio' : 'video';
      add(el.currentSrc || el.src, kind);
      for (const s of el.querySelectorAll('source')) add(s.src, kind);
    }
    for (const m of document.querySelectorAll(
      'meta[property="og:video"], meta[property="og:video:url"], meta[property="og:video:secure_url"]',
    )) {
      add(m.content, 'video');
    }
    if (media.length) chrome.runtime.sendMessage({ target: 'bg', type: 'domMedia', media }).catch(() => {});
  }

  let timer = null;
  const later = () => {
    clearTimeout(timer);
    timer = setTimeout(scan, 800);
  };

  scan();
  document.addEventListener('loadstart', later, true);
  new MutationObserver((records) => {
    for (const r of records) {
      for (const n of r.addedNodes) {
        if (n.nodeType === 1 && (/^(video|audio|source)$/i.test(n.nodeName) || n.querySelector?.('video, audio'))) {
          later();
          return;
        }
      }
    }
  }).observe(document.documentElement, { childList: true, subtree: true });
})();
