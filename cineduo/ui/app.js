'use strict';
const T = window.__TAURI__;
const invoke = (cmd, args) => T.core.invoke(cmd, args);

let S = null;                       // état complet venu du Rust
let view = { name: 'library', filter: 'all', q: '' };
const $ = (s, el = document) => el.querySelector(s);

/* ---------- icônes ---------- */
const I = {
  lib: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><rect x="3" y="5" width="18" height="14" rx="2"/><path d="M10 9.5v5l4.5-2.5z" fill="currentColor"/></svg>',
  dl: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round"><path d="M12 4v11m0 0 4.5-4.5M12 15l-4.5-4.5M5 19h14"/></svg>',
  people: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><circle cx="9" cy="9" r="3.2"/><path d="M3.5 19c.8-3 3-4.5 5.5-4.5s4.7 1.5 5.5 4.5"/><circle cx="17" cy="8" r="2.5"/><path d="M16 13.2c2.4 0 4 1.4 4.6 3.8"/></svg>',
  gear: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><circle cx="12" cy="12" r="3"/><path d="M12 3v2.5M12 18.5V21M3 12h2.5M18.5 12H21M5.6 5.6l1.8 1.8M16.6 16.6l1.8 1.8M5.6 18.4l1.8-1.8M16.6 7.4l1.8-1.8"/></svg>',
  play: '<svg viewBox="0 0 24 24"><path d="M7 4.5v15l12.5-7.5z" fill="currentColor"/></svg>',
  plus: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><path d="M12 5v14M5 12h14"/></svg>',
  folder: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><path d="M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z"/></svg>',
  dots: '<svg viewBox="0 0 24 24"><circle cx="5" cy="12" r="1.7" fill="currentColor"/><circle cx="12" cy="12" r="1.7" fill="currentColor"/><circle cx="19" cy="12" r="1.7" fill="currentColor"/></svg>',
  back: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><path d="M15 5l-7 7 7 7"/></svg>',
  pause: '<svg viewBox="0 0 24 24"><rect x="6.5" y="5" width="3.5" height="14" rx="1" fill="currentColor"/><rect x="14" y="5" width="3.5" height="14" rx="1" fill="currentColor"/></svg>',
  x: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><path d="M6 6l12 12M18 6L6 18"/></svg>',
  refresh: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round"><path d="M20 11a8 8 0 1 0-2.3 5.7M20 5v6h-6"/></svg>',
  copy: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><rect x="8" y="8" width="12" height="12" rx="2"/><path d="M16 8V6a2 2 0 0 0-2-2H6a2 2 0 0 0-2 2v8a2 2 0 0 0 2 2h2"/></svg>',
};

/* ---------- formats ---------- */
const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
function size(b) {
  if (b >= 1e9) return (b / 1e9).toFixed(b >= 1e10 ? 0 : 1).replace('.', ',') + ' Go';
  if (b >= 1e6) return Math.round(b / 1e6) + ' Mo';
  return Math.max(1, Math.round(b / 1e3)) + ' Ko';
}
const speed = (b) => size(b) + '/s';
function eta(sec) {
  if (!isFinite(sec) || sec <= 0) return '';
  if (sec < 60) return 'moins d\'une minute';
  const m = Math.round(sec / 60);
  if (m < 60) return m + ' min';
  return Math.floor(m / 60) + ' h ' + String(m % 60).padStart(2, '0');
}
function ago(ts) {
  if (!ts) return 'jamais vu';
  const s = Date.now() / 1000 - ts;
  if (s < 90) return 'à l\'instant';
  if (s < 3600) return 'il y a ' + Math.round(s / 60) + ' min';
  if (s < 86400) return 'il y a ' + Math.round(s / 3600) + ' h';
  return 'il y a ' + Math.round(s / 86400) + ' j';
}
const epCode = (i) => `S${String(i.season ?? 1).padStart(2, '0')}E${String(i.episode ?? 1).padStart(2, '0')}`;
const posterUrl = (id) => T.core.convertFileSrc(S.posters + '\\' + id + '.jpg');
const friendName = (id) => (S.friends.find((f) => f.id === id) || {}).name || 'ton pote';

function prog(id) {
  const p = S.progress[id];
  if (!p || !p.dur) return null;
  return Math.min(1, p.pos / p.dur);
}
const seen = (id) => (prog(id) ?? 0) >= 0.92;

/* ---------- regroupements ---------- */
function group(items) {
  const films = [], shows = new Map();
  for (const it of items) {
    if (it.kind === 'episode') {
      const k = it.show || 'Série';
      if (!shows.has(k)) shows.set(k, []);
      shows.get(k).push(it);
    } else films.push(it);
  }
  for (const eps of shows.values()) eps.sort((a, b) => (a.season - b.season) || (a.episode - b.episode));
  films.sort((a, b) => b.added - a.added);
  const series = [...shows.entries()].map(([show, eps]) => ({ show, eps, added: Math.max(...eps.map((e) => e.added)) }))
    .sort((a, b) => b.added - a.added);
  return { films, series };
}
function matches(text) {
  const q = view.q.trim().toLowerCase();
  return !q || text.toLowerCase().includes(q);
}

/* ---------- rendu ---------- */
function thumb(item, { label, play = true, bar = null, tags = '' } = {}) {
  const img = item && item.poster ? `<img src="${posterUrl(item.id)}" alt="" loading="lazy" onerror="this.remove()">` : '';
  return `<div class="thumb"><div class="ph">${esc(label ?? item?.title ?? '')}</div>${img}${tags}
    ${play ? `<div class="play"><span>${I.play}</span></div>` : ''}
    ${bar != null && bar > 0.01 ? `<div class="bar"><i style="width:${(bar * 100).toFixed(1)}%"></i></div>` : ''}</div>`;
}

function renderNav() {
  const active = S.downloads.filter((d) => d.state !== 'done').length;
  const it = (key, icon, label, extra = '') =>
    `<button class="nav-item ${view.name === key || view.nav === key ? 'on' : ''}" data-go="${key}">${icon}<span class="grow">${esc(label)}</span>${extra}</button>`;
  let h = it('library', I.lib, 'Ma vidéothèque');
  h += it('downloads', I.dl, 'Téléchargements', active ? `<span class="count">${active}</span>` : '');
  if (S.friends.length) {
    h += `<div class="nav-label">Chez mes potes</div>`;
    for (const f of S.friends) {
      const key = 'friend:' + f.id;
      h += `<button class="nav-item ${view.nav === key ? 'on' : ''}" data-go="${key}"><span class="dot ${f.online ? 'on' : ''}"></span><span class="grow">${esc(f.name)}</span></button>`;
    }
  }
  h += `<div class="nav-label">Réglages</div>`;
  h += it('friends', I.people, 'Potes et code');
  h += it('settings', I.gear, 'Réglages');
  $('#nav').innerHTML = h;
  const on = S.friends.filter((f) => f.online).length;
  $('#sideFoot').textContent = S.code
    ? (S.friends.length ? `${on} pote${on > 1 ? 's' : ''} en ligne sur ${S.friends.length}` : 'Prêt à partager')
    : 'Connexion au réseau…';
}

function render() {
  if (!S) return;
  renderNav();
  const main = $('#main');
  const top = main.scrollTop;
  const v = view.name;
  let h = '';
  if (v === 'library') h = viewLibrary();
  else if (v === 'series') h = viewSeries();
  else if (v === 'friend') h = viewFriend();
  else if (v === 'downloads') h = viewDownloads();
  else if (v === 'friends') h = viewFriends();
  else if (v === 'settings') h = viewSettings();
  main.innerHTML = h;
  main.scrollTop = top;
  const s = $('.search', main);
  if (s && view.focusSearch) { s.focus(); s.setSelectionRange(s.value.length, s.value.length); }
}

function toolbar() {
  return `<div class="toolbar">
    <div class="seg">${[['all', 'Tout'], ['film', 'Films'], ['series', 'Séries']].map(([k, l]) =>
      `<button data-filter="${k}" class="${view.filter === k ? 'on' : ''}">${l}</button>`).join('')}</div>
    <input class="search" placeholder="Chercher un titre" value="${esc(view.q)}" data-search>
  </div>`;
}

function filmCard(it, mode, friendId) {
  const p = prog(it.id);
  const tags = (mode === 'mine' && it.origin ? `<span class="tag">de ${esc(friendName(it.origin))}</span>` : '')
    + (mode === 'mine' && seen(it.id) ? `<span class="tag seen">Vu</span>` : '');
  const info = [it.year, size(it.files.reduce((a, f) => a + f.size, 0))].filter(Boolean).join(' · ');
  if (mode === 'mine') {
    return `<div class="card" data-play="${it.id}">${thumb(it, { bar: p, tags })}
      <div class="meta"><div class="t"><div class="name">${esc(it.title)}</div>
      <div class="info ${it.exists === false ? 'missing' : ''}">${it.exists === false ? 'Fichier introuvable' : esc(info)}</div></div>
      <button class="icon-btn" data-menu="${it.id}" aria-label="Options">${I.dots}</button></div></div>`;
  }
  return `<div class="card" data-fitem="${it.id}">${thumb(it, { play: false })}
    <div class="meta"><div class="t"><div class="name">${esc(it.title)}</div><div class="info">${esc(info)}</div></div></div>
    ${remoteAction([it], friendId)}</div>`;
}

function seriesCard(s, mode, friendId) {
  const first = s.eps.find((e) => e.poster) || s.eps[0];
  const seasons = new Set(s.eps.map((e) => e.season)).size;
  const info = `${seasons > 1 ? seasons + ' saisons · ' : ''}${s.eps.length} épisode${s.eps.length > 1 ? 's' : ''}`;
  const unseen = mode === 'mine' ? s.eps.filter((e) => !seen(e.id)).length : 0;
  const tags = mode === 'mine' && s.eps.length && !unseen ? `<span class="tag seen">Vu</span>` : '';
  return `<div class="card" data-series="${esc(s.show)}">${thumb(first, { label: s.show, play: false, tags })}
    <div class="meta"><div class="t"><div class="name">${esc(s.show)}</div><div class="info">${info}</div></div></div>
    ${mode === 'remote' ? remoteAction(s.eps, friendId, 'Tout télécharger') : ''}</div>`;
}

/** Bouton d'action pour des vidéos chez un pote, selon ce qu'on a déjà. */
function remoteAction(items, friendId, label = 'Télécharger') {
  const mine = new Set(S.items.map((i) => i.id));
  const dls = new Map(S.downloads.map((d) => [d.item.id, d]));
  const missing = items.filter((i) => !mine.has(i.id) && !(dls.has(i.id) && dls.get(i.id).state !== 'error'));
  if (items.length === 1) {
    const it = items[0];
    if (mine.has(it.id)) return `<button class="btn small action" data-play="${it.id}">${I.play} Regarder</button>`;
    const d = dls.get(it.id);
    if (d && d.state !== 'error') {
      const pct = d.total ? Math.floor(d.received / d.total * 100) : 0;
      const txt = d.state === 'running' ? `${pct} %` : d.state === 'paused' ? `En pause · ${pct} %` : 'En attente';
      return `<button class="btn small action" data-go="downloads"><span data-progtxt="${it.id}">${txt}</span></button>`;
    }
  }
  if (!missing.length) return `<button class="btn small action" disabled>Déjà chez toi</button>`;
  const bytes = missing.reduce((a, i) => a + i.files.reduce((x, f) => x + f.size, 0), 0);
  return `<button class="btn small primary action" data-get="${missing.map((i) => i.id).join(',')}" data-friend="${friendId}">${I.dl} ${label} · ${size(bytes)}</button>`;
}

function viewLibrary() {
  const { films, series } = group(S.items);
  const head = `<div class="head"><div><h1>Ma vidéothèque</h1>
    <div class="sub">Ce que tu ajoutes ici, tes potes le voient et peuvent le télécharger.</div></div>
    <div class="spacer"></div>
    <button class="btn" data-act="add-folder">${I.folder} Ajouter un dossier</button>
    <button class="btn primary" data-act="add-files">${I.plus} Ajouter des vidéos</button></div>`;
  if (!S.items.length) {
    return head + `<div class="empty"><h3>Aucune vidéo pour l'instant</h3>
      <p>Glisse des films ou des dossiers de séries dans cette fenêtre, ou utilise les boutons au-dessus.</p>
      <div class="steps">
        <div><b>1</b><span>Ajoute tes films et séries. Les noms comme <em>Film.2019.1080p.mkv</em> ou <em>Serie.S01E03.mkv</em> sont rangés tout seuls.</span></div>
        <div><b>2</b><span>Dans <a href="#" data-go="friends">Potes et code</a>, envoie ton code à ton pote, ou colle le sien.</span></div>
        <div><b>3</b><span>Il voit ta vidéothèque, télécharge ce qu'il veut, et regarde. Ton PC doit rester allumé avec l'appli ouverte pendant le téléchargement.</span></div>
      </div></div>`;
  }
  let h = head + toolbar();
  // Reprendre
  if (view.filter === 'all' && !view.q) {
    const resume = S.items.filter((i) => { const p = prog(i.id); return p != null && p > 0.02 && p < 0.92; })
      .sort((a, b) => S.progress[b.id].updated - S.progress[a.id].updated).slice(0, 6);
    if (resume.length) {
      h += `<h2>Reprendre</h2><div class="grid">${resume.map((it) => {
        const label = it.kind === 'episode' ? `${it.show} · ${epCode(it)}` : it.title;
        return `<div class="card" data-play="${it.id}">${thumb(it, { bar: prog(it.id) })}
          <div class="meta"><div class="t"><div class="name">${esc(label)}</div><div class="info">${esc(it.kind === 'episode' ? it.title : 'Film')}</div></div></div></div>`;
      }).join('')}</div>`;
    }
  }
  const f = films.filter((x) => matches(x.title));
  const s = series.filter((x) => matches(x.show) || x.eps.some((e) => matches(e.title)));
  if (view.filter !== 'series' && f.length) h += `<h2>Films <small>${f.length}</small></h2><div class="grid">${f.map((x) => filmCard(x, 'mine')).join('')}</div>`;
  if (view.filter !== 'film' && s.length) h += `<h2>Séries <small>${s.length}</small></h2><div class="grid">${s.map((x) => seriesCard(x, 'mine')).join('')}</div>`;
  if ((view.filter === 'series' || !f.length) && (view.filter === 'film' || !s.length)) h += `<p class="sub" style="color:var(--muted);margin-top:24px">Rien ne correspond.</p>`;
  return h;
}

function viewSeries() {
  const remote = !!view.friend;
  const src = remote ? (S.friends.find((f) => f.id === view.friend)?.catalog || []) : S.items;
  const eps = src.filter((i) => i.kind === 'episode' && (i.show || 'Série') === view.show)
    .sort((a, b) => (a.season - b.season) || (a.episode - b.episode));
  const back = `<button class="back" data-go="${remote ? 'friend:' + view.friend : 'library'}">${I.back} ${remote ? 'Chez ' + esc(friendName(view.friend)) : 'Ma vidéothèque'}</button>`;
  if (!eps.length) return back + `<div class="empty"><h3>Cette série n'est plus là</h3></div>`;
  const seasons = [...new Set(eps.map((e) => e.season))];
  const first = eps.find((e) => e.poster) || eps[0];
  const next = !remote && (eps.find((e) => { const p = prog(e.id); return p != null && p > 0.02 && p < 0.92; }) || eps.find((e) => !seen(e.id)));
  let h = back + `<div class="series-hero">${thumb(first, { label: view.show, play: false })}
    <div><h1 style="font:600 30px/1.1 var(--display);margin:0 0 8px">${esc(view.show)}</h1>
    <div class="sub" style="color:var(--muted);margin-bottom:16px">${seasons.length} saison${seasons.length > 1 ? 's' : ''} · ${eps.length} épisode${eps.length > 1 ? 's' : ''}${remote ? ' chez ' + esc(friendName(view.friend)) : ''}</div>
    ${remote ? remoteAction(eps, view.friend, 'Tout télécharger') : next ? `<button class="btn primary" data-play="${next.id}">${I.play} ${prog(next.id) ? 'Reprendre' : 'Regarder'} ${epCode(next)}</button>` : ''}
    </div></div>`;
  for (const s of seasons) {
    const list = eps.filter((e) => e.season === s);
    h += `<h2>Saison ${s} <small>${list.length} épisode${list.length > 1 ? 's' : ''}</small>
      ${remote && seasons.length > 1 ? `<span style="margin-left:auto">${remoteAction(list, view.friend, 'Télécharger la saison')}</span>` : ''}</h2><div class="eps">`;
    for (const e of list) {
      const info = `Épisode ${e.episode} · ${size(e.files.reduce((a, f) => a + f.size, 0))}`;
      if (remote) {
        h += `<div class="ep">${thumb(e, { play: false, label: epCode(e) })}<div><div class="n">${esc(info)}</div><div class="name">${esc(e.title)}</div></div>
          <div>${remoteAction([e], view.friend)}</div></div>`;
      } else {
        h += `<div class="ep" data-play="${e.id}">${thumb(e, { bar: prog(e.id), label: epCode(e), tags: seen(e.id) ? '<span class="tag seen">Vu</span>' : '' })}
          <div><div class="n">${esc(info)}</div><div class="name">${esc(e.title)}</div>${e.exists === false ? '<div class="missing">Fichier introuvable</div>' : ''}</div>
          <button class="icon-btn" data-menu="${e.id}" aria-label="Options">${I.dots}</button></div>`;
      }
    }
    h += `</div>`;
  }
  return h;
}

function viewFriend() {
  const f = S.friends.find((x) => x.id === view.friend);
  if (!f) { view = { name: 'library', filter: 'all', q: '' }; return viewLibrary(); }
  const status = f.online ? 'En ligne' : `Hors ligne · vu ${ago(f.last_seen)}`;
  let h = `<div class="head"><div><h1>Chez ${esc(f.name)}</h1>
    <div class="sub"><span class="dot ${f.online ? 'on' : ''}" style="display:inline-block;margin-right:6px"></span>${status}</div></div>
    <div class="spacer"></div><button class="btn" data-act="refresh">${I.refresh} Actualiser</button></div>`;
  if (!f.catalog.length) {
    return h + `<div class="empty"><h3>${f.online ? 'Sa vidéothèque est vide' : 'Pas encore de liste'}</h3>
      <p>${f.online ? `${esc(f.name)} n'a encore rien ajouté.` : `Sa liste s'affichera quand ${esc(f.name)} aura ouvert CinéDuo.`}</p></div>`;
  }
  const { films, series } = group(f.catalog);
  h += toolbar();
  const fl = films.filter((x) => matches(x.title));
  const sl = series.filter((x) => matches(x.show) || x.eps.some((e) => matches(e.title)));
  if (view.filter !== 'series' && fl.length) h += `<h2>Films <small>${fl.length}</small></h2><div class="grid">${fl.map((x) => filmCard(x, 'remote', f.id)).join('')}</div>`;
  if (view.filter !== 'film' && sl.length) h += `<h2>Séries <small>${sl.length}</small></h2><div class="grid">${sl.map((x) => seriesCard(x, 'remote', f.id)).join('')}</div>`;
  if (!f.online) h += `<p style="color:var(--muted);margin-top:28px">${esc(f.name)} est hors ligne : tu peux quand même choisir, ça téléchargera dès qu'il ouvre CinéDuo.</p>`;
  return h;
}

function dlRow(d) {
  const pct = d.total ? d.received / d.total : 0;
  const label = d.item.kind === 'episode' ? `${d.item.show} · ${epCode(d.item)}` : d.item.title;
  let info, acts = '';
  if (d.state === 'done') {
    info = `Terminé · ${size(d.total)} · de ${esc(friendName(d.friend))}`;
    acts = `<button class="btn small" data-play="${d.item.id}">${I.play} Regarder</button>
      <button class="icon-btn" data-open="${esc(d.dir)}" title="Ouvrir le dossier">${I.folder}</button>
      <button class="icon-btn" data-dl="${d.item.id}" data-a="cancel" title="Retirer de la liste">${I.x}</button>`;
  } else {
    const left = d.speed ? eta((d.total - d.received) / d.speed) : '';
    info = d.state === 'running'
      ? `<span data-progtxt="${d.item.id}">${size(d.received)} sur ${size(d.total)} · ${speed(d.speed)}${left ? ' · encore ' + left : ''}</span>`
      : d.state === 'paused' ? `En pause · ${size(d.received)} sur ${size(d.total)}`
      : d.state === 'error' ? `Échec · ${size(d.received)} sur ${size(d.total)}`
      : `En attente · ${size(d.total)} · de ${esc(friendName(d.friend))}`;
    acts = (d.state === 'running' || d.state === 'queued'
      ? `<button class="icon-btn" data-dl="${d.item.id}" data-a="pause" title="Pause">${I.pause}</button>`
      : `<button class="icon-btn" data-dl="${d.item.id}" data-a="resume" title="Reprendre">${I.play}</button>`)
      + `<button class="icon-btn" data-dl="${d.item.id}" data-a="cancel" title="Annuler">${I.x}</button>`;
  }
  const note = d.error ? `<div class="${d.state === 'error' ? 'err' : 'note'}">${esc(d.error)}</div>` : '';
  return `<div class="dl ${d.state}">${thumb(d.item, { play: false, label: label })}
    <div><div class="name">${esc(label)}</div><div class="info">${info}</div>${note}
    <div class="track"><i data-prog="${d.item.id}" style="width:${(pct * 100).toFixed(1)}%"></i></div></div>
    <div class="acts">${acts}</div></div>`;
}

function viewDownloads() {
  const order = { running: 0, queued: 1, paused: 2, error: 3, done: 4 };
  const list = [...S.downloads].sort((a, b) => order[a.state] - order[b.state]);
  const done = list.filter((d) => d.state === 'done').length;
  let h = `<div class="head"><div><h1>Téléchargements</h1>
    <div class="sub">Rangés dans ${esc(S.settings.download_dir)}</div></div><div class="spacer"></div>
    ${done ? `<button class="btn ghost" data-act="clear-done">Vider les terminés</button>` : ''}
    <button class="btn" data-open="${esc(S.settings.download_dir)}">${I.folder} Ouvrir le dossier</button></div>`;
  if (!list.length) {
    return h + `<div class="empty"><h3>Rien en cours</h3><p>Va chez un pote dans la colonne de gauche et choisis ce que tu veux regarder.</p></div>`;
  }
  return h + `<div class="dl-list">${list.map(dlRow).join('')}</div>`;
}

function viewFriends() {
  let h = `<div class="head"><div><h1>Potes et code</h1>
    <div class="sub">Vous vous ajoutez une seule fois, ensuite ça se reconnecte tout seul.</div></div></div>`;
  h += `<div class="panel"><h3>Ton code</h3>
    <p>Envoie-le à ton pote (Discord, SMS…). Il le colle dans son CinéDuo et vous êtes connectés.</p>
    ${S.code ? `<div class="code">${esc(S.code)}</div>
      <div class="row top"><button class="btn primary" data-act="copy-code">${I.copy} Copier le code</button>
      <button class="btn ghost" data-act="new-code">Changer de code</button></div>`
      : `<div class="code" style="color:var(--muted)">Connexion au réseau…</div>`}</div>`;
  h += `<div class="panel"><h3>Ajouter un pote</h3>
    <p>Colle ici le code qu'il t'a envoyé. Son appli doit être ouverte.</p>
    <div class="row"><input class="field" id="friendCode" placeholder="CD1-…" spellcheck="false" autocomplete="off">
    <button class="btn primary" data-act="add-friend">Ajouter</button></div></div>`;
  if (S.friends.length) {
    h += `<div class="panel"><h3>Mes potes</h3>${S.friends.map((f) => `<div class="friend-row">
      <span class="dot ${f.online ? 'on' : ''}"></span><div class="grow"><div>${esc(f.name)}</div>
      <div class="info">${f.online ? 'En ligne' : 'Hors ligne · vu ' + ago(f.last_seen)} · ${f.catalog.length} vidéo${f.catalog.length > 1 ? 's' : ''}</div></div>
      <button class="btn small" data-go="friend:${f.id}">Voir</button>
      <button class="btn small ghost danger" data-rmfriend="${f.id}">Retirer</button></div>`).join('')}</div>`;
  }
  return h;
}

function viewSettings() {
  return `<div class="head"><div><h1>Réglages</h1></div></div>
    <div class="panel"><label class="lbl" for="sName">Ton pseudo</label>
    <p style="margin-bottom:8px">C'est le nom que tes potes voient.</p>
    <div class="row"><input class="field" id="sName" maxlength="40" value="${esc(S.settings.name)}">
    <button class="btn" data-act="save-name">Enregistrer</button></div></div>
    <div class="panel"><label class="lbl">Dossier des téléchargements</label>
    <p style="margin-bottom:8px">Les films vont dans <em>Films</em>, les séries dans <em>Séries</em>, rangées par saison.</p>
    <div class="code" style="color:var(--text)">${esc(S.settings.download_dir)}</div>
    <div class="row top"><button class="btn" data-act="pick-dl">${I.folder} Changer de dossier</button>
    <button class="btn ghost" data-open="${esc(S.settings.download_dir)}">Ouvrir</button></div></div>
    <div class="panel"><h3>Lecture</h3><p style="margin:0">Pendant un film : <b>Espace</b> pause, <b>F</b> plein écran, <b>flèches</b> avancer et reculer,
    <b>#</b> changer de langue (VF/VO), <b>J</b> sous-titres, <b>Échap</b> quitter le plein écran, <b>Q</b> fermer en gardant la position.</p></div>`;
}

/* ---------- interactions ---------- */
function go(key) {
  closeMenu();
  if (key.startsWith('friend:')) view = { name: 'friend', friend: key.slice(7), nav: key, filter: 'all', q: '' };
  else view = { name: key, filter: 'all', q: '' };
  $('#main').scrollTop = 0;
  render();
}

function toast(msg, err = false) {
  const t = document.createElement('div');
  t.className = 'toast' + (err ? ' err' : '');
  t.textContent = msg;
  $('#toasts').append(t);
  setTimeout(() => t.remove(), err ? 7000 : 3500);
}

async function call(cmd, args) {
  try { return await invoke(cmd, args); } catch (e) { toast(String(e), true); throw e; }
}

function closeMenu() { document.querySelectorAll('.menu').forEach((m) => m.remove()); }
function openMenu(btn, id) {
  closeMenu();
  const it = S.items.find((i) => i.id === id);
  if (!it) return;
  const m = document.createElement('div');
  m.className = 'menu';
  m.innerHTML = `<button data-m="play">Regarder</button>
    <button data-m="seen">${seen(id) ? 'Marquer comme pas vu' : 'Marquer comme vu'}</button>
    <button data-m="edit">Modifier le titre…</button>
    <button data-m="reveal">Afficher dans l'explorateur</button><hr>
    <button data-m="remove" class="danger">Retirer de la vidéothèque</button>`;
  document.body.append(m);
  const r = btn.getBoundingClientRect();
  const w = m.offsetWidth, hgt = m.offsetHeight;
  m.style.left = Math.min(r.right - w, innerWidth - w - 8) + 'px';
  m.style.top = (r.bottom + 4 + hgt > innerHeight ? r.top - hgt - 4 : r.bottom + 4) + 'px';
  m.addEventListener('click', async (e) => {
    const a = e.target.closest('[data-m]')?.dataset.m;
    closeMenu();
    if (a === 'play') play(id);
    if (a === 'seen') call('mark_watched', { id, watched: !seen(id) });
    if (a === 'edit') editModal(it);
    if (a === 'reveal') call('show_in_folder', { path: it.files[0].path });
    if (a === 'remove') confirmModal(`Retirer « ${it.kind === 'episode' ? it.show + ' ' + epCode(it) : it.title} » ?`,
      it.origin ? 'Le fichier reste sur ton disque, il disparaît juste de CinéDuo.'
        : 'Le fichier reste sur ton disque. Tes potes ne le verront plus.',
      'Retirer', () => call('remove_item', { id }));
  });
}

function modal(html, onReady) {
  const root = $('#modal');
  root.innerHTML = `<div class="overlay"><div class="modal" role="dialog" aria-modal="true">${html}</div></div>`;
  const close = () => { root.innerHTML = ''; };
  root.querySelector('.overlay').addEventListener('mousedown', (e) => { if (e.target.classList.contains('overlay')) close(); });
  root.querySelectorAll('[data-close]').forEach((b) => b.addEventListener('click', close));
  onReady?.(root, close);
}

function confirmModal(title, text, okLabel, onOk) {
  modal(`<h3>${esc(title)}</h3><p style="color:var(--muted);margin:0">${esc(text)}</p>
    <div class="foot"><button class="btn ghost" data-close>Annuler</button><button class="btn primary" data-ok>${esc(okLabel)}</button></div>`,
  (root, close) => {
    const ok = root.querySelector('[data-ok]');
    ok.focus();
    ok.addEventListener('click', () => { close(); onOk(); });
  });
}

function editModal(it) {
  const isEp = it.kind === 'episode';
  modal(`<h3>Modifier</h3>
    <label class="lbl">Type</label>
    <div class="seg" id="eKind"><button data-k="film" class="${!isEp ? 'on' : ''}">Film</button><button data-k="episode" class="${isEp ? 'on' : ''}">Épisode de série</button></div>
    <div id="eShowBox" ${isEp ? '' : 'hidden'}>
      <label class="lbl" for="eShow">Série</label><input class="field" id="eShow" value="${esc(it.show || '')}">
      <div class="grid2"><div><label class="lbl" for="eSeason">Saison</label><input class="field" id="eSeason" type="number" min="0" value="${it.season ?? 1}"></div>
      <div><label class="lbl" for="eEp">Épisode</label><input class="field" id="eEp" type="number" min="0" value="${it.episode ?? 1}"></div></div>
    </div>
    <label class="lbl" for="eTitle">Titre</label><input class="field" id="eTitle" value="${esc(it.title)}">
    <div id="eYearBox" ${isEp ? 'hidden' : ''}><label class="lbl" for="eYear">Année</label><input class="field" id="eYear" type="number" min="1890" max="2100" value="${it.year ?? ''}"></div>
    <p style="color:var(--faint);font-size:12px;margin:14px 0 0">${esc(it.files[0].name)}</p>
    <div class="foot"><button class="btn ghost" data-close>Annuler</button><button class="btn primary" data-ok>Enregistrer</button></div>`,
  (root, close) => {
    let kind = it.kind;
    root.querySelectorAll('#eKind button').forEach((b) => b.addEventListener('click', () => {
      kind = b.dataset.k;
      root.querySelectorAll('#eKind button').forEach((x) => x.classList.toggle('on', x === b));
      $('#eShowBox', root).hidden = kind !== 'episode';
      $('#eYearBox', root).hidden = kind === 'episode';
    }));
    const num = (id) => { const v = parseInt($(id, root).value, 10); return Number.isFinite(v) ? v : null; };
    root.querySelector('[data-ok]').addEventListener('click', () => {
      const fields = { kind, title: $('#eTitle', root).value, year: kind === 'film' ? num('#eYear') : null,
        show: $('#eShow', root).value, season: num('#eSeason'), episode: num('#eEp') };
      close();
      call('edit_item', { id: it.id, fields });
    });
  });
}

async function play(id) {
  const it = S.items.find((i) => i.id === id);
  if (it && it.exists === false) return toast('Le fichier a été déplacé ou supprimé : retire-le puis ajoute-le de nouveau.', true);
  try { await invoke('play', { id }); } catch (e) { toast(String(e), true); }
}

async function addPaths(paths) {
  if (!paths || !paths.length) return;
  const n = await call('add_paths', { paths });
  toast(n ? `${n} vidéo${n > 1 ? 's' : ''} ajoutée${n > 1 ? 's' : ''}. Tes potes la voient déjà.` : 'Aucune nouvelle vidéo trouvée (déjà ajoutées, ou pas de fichier vidéo).');
  if (view.name !== 'library') go('library');
}

document.addEventListener('click', async (e) => {
  const t = e.target;
  if (!t.closest('.menu') && !t.closest('[data-menu]')) closeMenu();
  const el = (sel) => t.closest(sel);
  let x;
  if ((x = el('[data-menu]'))) { e.stopPropagation(); return openMenu(x, x.dataset.menu); }
  if ((x = el('[data-get]'))) {
    const ids = x.dataset.get.split(',');
    const n = await call('download', { friend: x.dataset.friend, ids });
    if (n) toast(`${n} téléchargement${n > 1 ? 's' : ''} ajouté${n > 1 ? 's' : ''}.`);
    return;
  }
  if ((x = el('[data-dl]'))) return call('download_action', { id: x.dataset.dl, action: x.dataset.a });
  if ((x = el('[data-open]'))) return call('open_folder', { path: x.dataset.open });
  if ((x = el('[data-play]'))) return play(x.dataset.play);
  if ((x = el('[data-go]'))) { e.preventDefault(); return go(x.dataset.go); }
  if ((x = el('[data-series]'))) {
    const remote = view.name === 'friend' ? view.friend : null;
    view = { name: 'series', show: x.dataset.series, friend: remote, nav: remote ? 'friend:' + remote : 'library', filter: 'all', q: '' };
    $('#main').scrollTop = 0;
    return render();
  }
  if ((x = el('[data-filter]'))) { view.filter = x.dataset.filter; return render(); }
  if ((x = el('[data-rmfriend]'))) {
    const id = x.dataset.rmfriend;
    return confirmModal(`Retirer ${friendName(id)} ?`, 'Vous ne verrez plus vos vidéos l\'un de l\'autre. Ce qui est déjà téléchargé reste chez toi.', 'Retirer', () => call('remove_friend', { id }));
  }
  if ((x = el('[data-act]'))) {
    const a = x.dataset.act;
    if (a === 'add-files') addPaths(await call('pick', { files: true }));
    if (a === 'add-folder') addPaths(await call('pick', { files: false }));
    if (a === 'refresh') { call('refresh'); toast('Actualisation…'); }
    if (a === 'copy-code') { await navigator.clipboard.writeText(S.code); toast('Code copié. Colle-le à ton pote.'); }
    if (a === 'new-code') confirmModal('Changer de code ?', 'L\'ancien code ne marchera plus pour ajouter quelqu\'un. Les potes déjà ajoutés restent connectés.', 'Changer', () => call('new_code'));
    if (a === 'add-friend') addFriend(x);
    if (a === 'save-name') { await call('set_settings', { name: $('#sName').value }); toast('Pseudo enregistré.'); }
    if (a === 'pick-dl') {
      const p = await call('pick', { files: false });
      if (p && p[0]) { await call('set_settings', { downloadDir: p[0] }); toast('Dossier changé. Les prochains téléchargements iront là.'); }
    }
    if (a === 'clear-done') for (const d of S.downloads.filter((d) => d.state === 'done')) await call('download_action', { id: d.item.id, action: 'cancel' });
  }
});

async function addFriend(btn) {
  const input = $('#friendCode');
  const code = input.value.trim();
  if (!code) return input.focus();
  btn.disabled = true;
  btn.textContent = 'Connexion…';
  try {
    const name = await invoke('add_friend', { code });
    toast(`Connecté à ${name} !`);
    go('friend:' + (S.friends.find((f) => f.name === name)?.id || ''));
  } catch (e) {
    toast(String(e), true);
    btn.disabled = false;
    btn.textContent = 'Ajouter';
  }
}

document.addEventListener('input', (e) => {
  if (e.target.matches('[data-search]')) { view.q = e.target.value; view.focusSearch = true; render(); view.focusSearch = false; }
});
document.addEventListener('keydown', (e) => {
  if (e.key === 'Escape') { closeMenu(); $('#modal').innerHTML = ''; }
  if (e.key === 'Enter' && e.target.id === 'friendCode') addFriend($('[data-act="add-friend"]'));
  if (e.key === 'Enter' && e.target.id === 'sName') $('[data-act="save-name"]').click();
});

/* ---------- état et événements ---------- */
let pending = null;
async function refreshState() {
  if (pending) return;
  pending = setTimeout(async () => {
    pending = null;
    S = await invoke('snapshot');
    if ($('.menu') || $('#modal').innerHTML || document.activeElement?.matches('input.field')) { renderNav(); return; }
    render();
  }, 120);
}

async function boot() {
  S = await invoke('snapshot');
  render();
  await T.event.listen('changed', refreshState);
  await T.event.listen('net-error', (e) => toast('Réseau indisponible : ' + e.payload, true));
  await T.event.listen('dl', (e) => {
    const p = e.payload;
    const d = S.downloads.find((x) => x.item.id === p.id);
    if (!d) return;
    Object.assign(d, { received: p.received, speed: p.speed, state: 'running' });
    const bar = document.querySelector(`[data-prog="${p.id}"]`);
    if (bar) bar.style.width = (p.received / p.total * 100).toFixed(1) + '%';
    document.querySelectorAll(`[data-progtxt="${p.id}"]`).forEach((n) => {
      if (n.closest('.dl')) {
        const left = p.speed ? eta((p.total - p.received) / p.speed) : '';
        n.textContent = `${size(p.received)} sur ${size(p.total)} · ${speed(p.speed)}${left ? ' · encore ' + left : ''}`;
      } else n.textContent = Math.floor(p.received / p.total * 100) + ' %';
    });
  });
  const wv = T.webview?.getCurrentWebview?.();
  if (wv?.onDragDropEvent) {
    await wv.onDragDropEvent((e) => {
      const p = e.payload;
      if (p.type === 'enter' || p.type === 'over') $('#drop').hidden = false;
      else if (p.type === 'leave') $('#drop').hidden = true;
      else if (p.type === 'drop') { $('#drop').hidden = true; addPaths(p.paths); }
    });
  }
}
boot();
