'use strict';

const T = window.__TAURI__;
const invoke = (cmd, args) => T.core.invoke(cmd, args);
const listen = (ev, cb) => T.event.listen(ev, (e) => cb(e.payload));
const win = () => T.window.getCurrentWindow();

const S = {
  page: 'home',
  info: null,
  live: null,
  news: [],
  analysis: null,
  selected: new Set(),
  open: new Set(['jeu']),
  work: null,
  report: null,
  compare: null,
  games: null,
  rules: null,
  boost: null,
  health: null,
  healthErr: null,
  history: null,
  maint: null,
  tools: {},
};

const FAM = {
  jeu: { t: 'Réglages jeu', d: 'Plus de FPS, moins de latence', ic: 'i-pad' },
  fond: { t: 'Démarrage et arrière-plan', d: 'Ce qui se lance et tourne pour rien', ic: 'i-layers' },
  nettoyage: { t: 'Nettoyage du disque', d: 'De la place en plus', ic: 'i-broom' },
  pistage: { t: 'Pistage et pubs Windows', d: 'Moins de trucs en fond, plus de pubs', ic: 'i-eye' },
  reseau: { t: 'Réseau', d: 'Moins de pics de lag en ligne', ic: 'i-wifi' },
};
const FAM_ORDER = ['jeu', 'fond', 'nettoyage', 'pistage', 'reseau'];

// ---------------------------------------------------------------- helpers

const $ = (sel, root = document) => root.querySelector(sel);
const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
const icon = (id, cls = '') => `<svg class="ic ${cls}"><use href="#${id}"/></svg>`;
const nf = (n, d = 0) => Number(n).toLocaleString('fr-FR', { minimumFractionDigits: d, maximumFractionDigits: d });

function fmtBytes(b) {
  if (b == null) return '—';
  if (b >= 1e9) return `${nf(b / 1e9, 1)} Go`;
  if (b >= 1e6) return `${nf(b / 1e6)} Mo`;
  return `${nf(Math.max(1, b / 1e3))} Ko`;
}
const fmtMB = (mb) => (mb == null ? '—' : mb >= 1024 ? `${nf(mb / 1024, 1)} Go` : `${nf(mb)} Mo`);
const fmtMs = (ms) => (ms == null ? '—' : ms >= 60000 ? `${Math.floor(ms / 60000)} min ${Math.round((ms % 60000) / 1000)} s` : `${nf(ms / 1000, ms < 10000 ? 1 : 0)} s`);
function fmtAgo(ts) {
  if (!ts) return '';
  const s = Date.now() / 1000 - ts;
  if (s < 60) return "à l'instant";
  if (s < 3600) return `il y a ${Math.round(s / 60)} min`;
  if (s < 86400) return `il y a ${Math.round(s / 3600)} h`;
  const d = Math.round(s / 86400);
  return `il y a ${d} jour${d > 1 ? 's' : ''}`;
}
const fmtDate = (ts) => new Date(ts * 1000).toLocaleDateString('fr-FR', { weekday: 'long', day: 'numeric', month: 'long' });
const fmtTime = (ts) => new Date(ts * 1000).toLocaleTimeString('fr-FR', { hour: '2-digit', minute: '2-digit' });
const plural = (n, one, many) => `${nf(n)} ${n > 1 ? many : one}`;

function toast(msg, kind = 'ok') {
  const el = document.createElement('div');
  el.className = `toast ${kind}`;
  el.textContent = msg;
  $('#toasts').appendChild(el);
  setTimeout(() => el.remove(), kind === 'error' ? 7000 : 4000);
}

function modal({ title, sub = '', body = '', actions = [{ label: 'OK', kind: 'primary', value: true }], wide = false }) {
  return new Promise((resolve) => {
    const root = $('#modal-root');
    root.innerHTML = `<div class="overlay"><div class="modal ${wide ? 'wide' : ''}" role="dialog" aria-modal="true">
      <div class="modal-head"><h2>${esc(title)}</h2>${sub ? `<p>${sub}</p>` : ''}</div>
      ${body ? `<div class="modal-body">${body}</div>` : ''}
      <div class="modal-foot">${actions.map((a, i) => `<button class="btn ${a.kind || ''}" data-i="${i}">${esc(a.label)}</button>`).join('')}</div>
    </div></div>`;
    const close = (v) => { root.innerHTML = ''; document.removeEventListener('keydown', onKey); resolve(v); };
    const onKey = (e) => { if (e.key === 'Escape') close(null); };
    document.addEventListener('keydown', onKey);
    root.querySelectorAll('.modal-foot .btn').forEach((b) => b.addEventListener('click', () => close(actions[+b.dataset.i].value)));
    root.querySelector('.overlay').addEventListener('mousedown', (e) => { if (e.target.classList.contains('overlay')) close(null); });
    const primary = root.querySelector('.btn.primary') || root.querySelector('.modal-foot .btn');
    primary && primary.focus();
  });
}

// ---------------------------------------------------------------- navigation

function go(page) {
  S.page = page;
  render();
  $('#view').scrollTop = 0;
  if (page === 'booster') loadBooster();
  if (page === 'health' && !S.health) loadHealth();
  if (page === 'history') loadHistory();
  if (page === 'tools' && !S.maint) loadMaint();
}

function render() {
  const busy = S.page === 'working';
  document.querySelectorAll('.nav-item').forEach((n) => {
    n.classList.toggle('active', n.dataset.page === S.page || (S.page === 'result' && n.dataset.page === 'optimize') || (S.page === 'after' && n.dataset.page === 'home'));
    n.style.pointerEvents = busy ? 'none' : '';
    n.style.opacity = busy ? '0.5' : '';
  });
  const pages = { home: pageHome, optimize: pageOptimize, working: pageWorking, result: pageResult, after: pageAfter, booster: pageBooster, health: pageHealth, tools: pageTools, history: pageHistory };
  $('#view').innerHTML = (pages[S.page] || pageHome)();
  if (S.page === 'home') paintLive();
  renderFoot();
}

function renderFoot() {
  const i = S.info;
  if (!i) return;
  $('#side-foot').innerHTML = `
    <div class="row ${i.elevated ? 'ok' : 'warn'}">${icon(i.elevated ? 'i-shield' : 'i-alert', 'sm')}${i.elevated ? 'Droits administrateur' : 'Mode limité (sans droits admin)'}</div>
    <div class="row">BoostDrop ${esc(i.version)}</div>`;
  $('#boost-dot').hidden = !(S.boost && !['done', 'error'].includes(S.boost.phase));
}

// ---------------------------------------------------------------- accueil

function scoreWord(s) {
  if (s >= 80) return ['good', 'PC en forme'];
  if (s >= 55) return ['', 'Peut mieux faire'];
  return ['bad', 'À optimiser'];
}

function pageHome() {
  const i = S.info || {};
  const score = S.analysis?.score ?? i.last_score;
  const [cls, word] = score != null ? scoreWord(score) : ['', ''];
  const C = 2 * Math.PI * 74;
  const off = score != null ? C * (1 - score / 100) : C;
  const notices = [];
  if (i.awaiting_reboot) {
    notices.push(`<div class="notice">${icon('i-power')}<div class="grow"><b>Redémarre le PC pour finir l'optimisation.</b> <span class="muted">BoostDrop se rouvrira tout seul pour montrer l'avant/après.</span></div><button class="btn sm primary" data-act="restart">Redémarrer</button></div>`);
  }
  if (S.news.length) {
    notices.push(`<div class="notice">${icon('i-alert')}<div class="grow"><b>${plural(S.news.length, 'nouveau programme se lance', 'nouveaux programmes se lancent')} au démarrage</b> <span class="muted">depuis la dernière optimisation : ${esc(S.news.slice(0, 4).join(', '))}${S.news.length > 4 ? '…' : ''}</span></div><button class="btn sm" data-act="analyze">Analyser</button></div>`);
  }
  if (!i.elevated && S.info) {
    notices.push(`<div class="notice danger">${icon('i-alert')}<div class="grow">BoostDrop tourne sans les droits administrateur : beaucoup de réglages ne pourront pas s'appliquer. Ferme-le et relance-le en cliquant « Oui » quand Windows demande.</div></div>`);
  }
  const lastTxt = score != null
    ? `Dernière analyse ${fmtAgo(S.analysis?.at || i.last_analysis)}`
    : "Lance une analyse pour obtenir le score";
  return `<div class="page">
    <div class="page-head"><div><h1>Accueil</h1><p class="sub">L'état du PC en direct. Une analyse ne change rien : elle montre d'abord ce qui peut être amélioré.</p></div></div>
    ${notices.join('')}
    <div class="home-top">
      <div class="card score-card">
        <div class="ring ${cls}"><svg viewBox="0 0 168 168"><circle class="track" cx="84" cy="84" r="74"/><circle class="val" cx="84" cy="84" r="74" stroke-dasharray="${C}" stroke-dashoffset="${off}"/></svg>
          <div class="lbl"><b class="num">${score ?? '—'}</b><span>sur 100</span></div></div>
        <div><div class="verdict">${esc(word || 'Pas encore analysé')}</div><div class="faint small">${esc(lastTxt)}</div></div>
      </div>
      <div class="card gauges" id="gauges">
        ${gauge('cpu', 'Processeur')}${gauge('ram', 'Mémoire (RAM)')}${gauge('disk', 'Activité du disque')}${gauge('free', 'Espace libre')}
      </div>
    </div>
    <div class="card home-cta">
      <div class="grow"><h2>Analyser le PC</h2><p class="desc">Environ 20 secondes. Tu verras la liste de tout ce que BoostDrop propose de changer, avant que quoi que ce soit ne bouge.</p></div>
      <button class="btn primary xl" data-act="analyze">${icon('i-bolt')}Analyser</button>
    </div>
    <div class="tiles">
      <div class="tile" data-act="go" data-page="booster"><div class="ti">${icon('i-pad')}</div><div><b>Booster de jeu</b><span>Lance un jeu avec tout le superflu fermé.</span></div></div>
      <div class="tile" data-act="go" data-page="health"><div class="ti">${icon('i-pulse')}</div><div><b>Santé du PC</b><span>Ce qui freine vraiment, et quoi acheter si besoin.</span></div></div>
      <div class="tile" data-act="go" data-page="${i.optimized_at ? 'after' : 'history'}"><div class="ti">${icon(i.optimized_at ? 'i-gauge' : 'i-undo')}</div><div><b>${i.optimized_at ? 'Avant / après' : 'Historique'}</b><span>${i.optimized_at ? `Optimisé ${fmtAgo(i.optimized_at)}.` : 'Tout ce qui a été changé, annulable.'}</span></div></div>
    </div>
  </div>`;
}

function gauge(id, label) {
  return `<div class="gauge" id="g-${id}"><div class="top"><span>${label}</span><b class="num">—</b></div><div class="bar"><i></i></div><div class="foot">&nbsp;</div></div>`;
}

function setGauge(id, pct, big, small, foot, invert = false) {
  const el = $(`#g-${id}`);
  if (!el) return;
  el.querySelector('b').innerHTML = `${big}${small ? `<small>${small}</small>` : ''}`;
  const bar = el.querySelector('.bar i');
  bar.style.width = `${Math.max(2, Math.min(100, pct))}%`;
  const level = invert ? 100 - pct : pct;
  bar.className = level >= 85 ? 'high' : level >= 65 ? 'mid' : '';
  el.querySelector('.foot').textContent = foot;
}

function paintLive() {
  const l = S.live;
  if (!l) return;
  setGauge('cpu', l.cpu, nf(l.cpu), '%', l.cpu > 85 ? 'Très chargé' : 'Utilisation actuelle');
  setGauge('ram', l.ram, nf(l.ram), '%', `${nf(l.ram_used_gb, 1)} Go utilisés sur ${nf(l.ram_total_gb, 0)} Go`);
  setGauge('disk', l.disk, nf(l.disk), '%', l.disk > 90 ? 'Disque saturé : ça peut ramer' : 'Lecture et écriture en cours');
  const freePct = l.c_total_gb ? (l.c_free_gb / l.c_total_gb) * 100 : 0;
  setGauge('free', 100 - freePct, nf(l.c_free_gb), 'Go', `libres sur ${nf(l.c_total_gb)} Go`, false);
}

async function tickLive() {
  if (S.page !== 'home' || document.hidden) return;
  try {
    S.live = await invoke('live');
    paintLive();
  } catch (_) { /* rien */ }
}

// ---------------------------------------------------------------- analyse

async function runAnalysis() {
  S.work = { title: 'Analyse du PC', msg: 'Démarrage…', pct: 2, hint: "Rien n'est modifié pendant l'analyse." };
  S.page = 'working';
  render();
  const un = await listen('analyze-progress', ([msg, pct]) => { S.work.msg = msg; S.work.pct = pct; paintWork(); });
  try {
    const a = await invoke('analyze');
    S.analysis = a;
    S.selected = new Set(a.items.filter((x) => x.checked).map((x) => x.id));
    S.open = new Set(['jeu']);
    S.news = [];
    S.info = await invoke('app_info');
    S.page = 'optimize';
  } catch (e) {
    toast(`L'analyse a échoué : ${e}`, 'error');
    S.page = 'home';
  } finally {
    un();
  }
  render();
}

function pageWorking() {
  const w = S.work || {};
  return `<div class="page"><div class="working">
    <h1>${esc(w.title)}</h1>
    <div class="progress"><i id="w-bar" style="width:${w.pct || 0}%"></i></div>
    <div class="msg" id="w-msg">${esc(w.msg)}</div>
    ${w.hint ? `<div class="hint">${esc(w.hint)}</div>` : ''}
  </div></div>`;
}

function paintWork() {
  const b = $('#w-bar');
  const m = $('#w-msg');
  if (b) b.style.width = `${S.work.pct}%`;
  if (m) m.textContent = S.work.msg;
}

// ---------------------------------------------------------------- optimiser

function kindBadge(k) {
  if (k === 'reversible') return '<span class="badge">Annulable</span>';
  if (k === 'store') return '<span class="badge">Réinstallable</span>';
  return '<span class="badge accent">Définitif</span>';
}

function pageOptimize() {
  const a = S.analysis;
  if (!a) {
    return `<div class="page"><div class="page-head"><div><h1>Optimiser</h1><p class="sub">Commence par une analyse : BoostDrop te montre tout ce qu'il propose avant de toucher à quoi que ce soit.</p></div></div>
      <div class="card home-cta"><div class="grow"><h2>Analyser le PC</h2><p class="desc">Environ 20 secondes, aucun changement.</p></div><button class="btn primary xl" data-act="analyze">${icon('i-bolt')}Analyser</button></div></div>`;
  }
  const items = a.items;
  const done = { ...a.done };
  done.fond = (done.fond || 0) + (done.demarrage || 0);
  const totalDone = FAM_ORDER.reduce((n, f) => n + (done[f] || 0), 0);
  if (!items.length) {
    return `<div class="page"><div class="page-head"><div><h1>Tout est déjà optimisé</h1><p class="sub">BoostDrop n'a rien trouvé à améliorer côté réglages. ${totalDone} réglages sont déjà en place.</p></div><button class="btn" data-act="analyze">${icon('i-refresh')}Relancer l'analyse</button></div>
      <div class="tiles"><div class="tile" data-act="go" data-page="health"><div class="ti">${icon('i-pulse')}</div><div><b>Santé du PC</b><span>Voir si c'est le matériel qui freine.</span></div></div>
      <div class="tile" data-act="go" data-page="booster"><div class="ti">${icon('i-pad')}</div><div><b>Booster de jeu</b><span>Jouer avec tout le superflu fermé.</span></div></div></div></div>`;
  }
  const sel = items.filter((x) => S.selected.has(x.id));
  const reboot = sel.some((x) => x.reboot);
  const freed = sel.reduce((n, x) => n + (x.size || 0), 0);
  const fams = FAM_ORDER.map((f) => {
    const list = items.filter((x) => x.family === f);
    if (!list.length) return '';
    const n = list.filter((x) => S.selected.has(x.id)).length;
    const open = S.open.has(f);
    return `<div class="fam ${open ? 'open' : ''}">
      <div class="fam-head" data-act="toggle-fam" data-fam="${f}">
        <div class="fi">${icon(FAM[f].ic)}</div>
        <div class="grow"><h3>${FAM[f].t}</h3><span>${FAM[f].d}${done[f] ? ` · ${plural(done[f], 'réglage déjà en place', 'réglages déjà en place')}` : ''}</span></div>
        <div class="count num">${n} / ${list.length} coché${n > 1 ? 's' : ''}</div>
        ${icon('i-chev', 'chev')}
      </div>
      <div class="fam-body">
        ${list.length > 3 ? `<div class="fam-tools"><button class="btn sm ghost" data-act="fam-all" data-fam="${f}">Tout cocher</button><button class="btn sm ghost" data-act="fam-none" data-fam="${f}">Tout décocher</button></div>` : ''}
        ${list.map((x) => `<label class="row ${S.selected.has(x.id) ? '' : 'off'}">
          <input type="checkbox" data-item="${esc(x.id)}" ${S.selected.has(x.id) ? 'checked' : ''}>
          <div><div class="t">${esc(x.title)}</div><div class="d">${esc(x.detail)}</div></div>
          <div class="tags">${x.tag ? `<span class="badge ${x.checked ? 'ok' : ''}">${esc(x.tag)}</span>` : ''}${kindBadge(x.kind)}</div>
        </label>`).join('')}
      </div>
    </div>`;
  }).join('');
  const warn = a.warnings?.length ? `<div class="notice">${icon('i-info')}<div class="grow small">${a.warnings.map(esc).join('<br>')}</div></div>` : '';
  return `<div class="page">
    <div class="page-head"><div><h1>${plural(items.length, 'changement proposé', 'changements proposés')}</h1>
      <p class="sub">Décoche ce que tu ne veux pas. Un point de restauration Windows est créé avant, et tout s'annule depuis l'Historique, sauf le nettoyage.</p></div>
      <button class="btn ghost" data-act="analyze">${icon('i-refresh')}Relancer</button></div>
    ${warn}
    ${fams}
    <div class="opt-foot">
      <div class="grow"><b>${plural(sel.length, 'changement sélectionné', 'changements sélectionnés')}</b>${freed ? ` · environ ${fmtBytes(freed)} libérés` : ''}${reboot ? ' · redémarrage conseillé à la fin' : ''}</div>
      <button class="btn primary lg" data-act="optimize" ${sel.length ? '' : 'disabled'}>${icon('i-bolt')}Optimiser</button>
    </div>
  </div>`;
}

async function runOptimize() {
  const items = S.analysis.items.filter((x) => S.selected.has(x.id));
  if (!items.length) return;
  const ids = items.map((x) => x.id);
  const titles = Object.fromEntries(items.map((x) => [x.id, x.title]));
  S.work = { title: 'Optimisation', msg: "Création d'un point de restauration Windows…", pct: 1, hint: 'Ne ferme pas BoostDrop. Ça prend en général 1 à 3 minutes.' };
  S.page = 'working';
  render();
  try {
    await invoke('restore_point');
  } catch (e) {
    const ok = await modal({
      title: 'Point de restauration impossible',
      sub: `Windows n'a pas pu en créer un : ${esc(e)}`,
      body: "Tu peux continuer : chaque changement reste annulable depuis l'Historique de BoostDrop (sauf le nettoyage des fichiers).",
      actions: [{ label: 'Arrêter', value: false }, { label: 'Continuer quand même', kind: 'primary', value: true }],
    });
    if (!ok) { S.page = 'optimize'; render(); return; }
  }
  S.work.msg = 'Démarrage…';
  paintWork();
  const un = await listen('apply-progress', ([msg, pct]) => { S.work.msg = msg; S.work.pct = Math.max(3, pct); paintWork(); });
  try {
    S.report = await invoke('apply', { ids, titles });
  } catch (e) {
    toast(`Erreur : ${e}`, 'error');
  } finally {
    un();
  }
  S.analysis = null;
  S.info = await invoke('app_info');
  S.page = S.report ? 'result' : 'home';
  render();
}

// ---------------------------------------------------------------- résultat

function cmpRows(before, after, opts = {}) {
  if (!before || !after) return '';
  const rows = [
    ['Temps de démarrage de Windows', 'boot_ms', fmtMs, -1],
    ['RAM utilisée en arrière-plan', 'ram_bg_mb', fmtMB, -1],
    ['Programmes qui tournent en fond', 'bg_processes', (v) => nf(v), -1],
    ['Services Windows actifs', 'services', (v) => nf(v), -1],
    ['Programmes au démarrage', 'startup', (v) => nf(v), -1],
    ['Espace libre sur le disque', 'c_free_mb', fmtMB, 1],
  ].filter(([, k]) => !(opts.skip || []).includes(k) && before[k] != null && after[k] != null);
  return `<table class="cmp"><thead><tr><th></th><th class="r">Avant</th><th class="r">Après</th><th class="r">Gain</th></tr></thead><tbody>
    ${rows.map(([label, k, f, dir]) => {
      const d = (after[k] - before[k]) * dir;
      const cls = d > 0 ? 'better' : d < 0 ? 'worse' : 'same';
      const delta = Math.abs(after[k] - before[k]);
      const pct = before[k] ? Math.round((delta / before[k]) * 100) : 0;
      const txt = d === 0 ? '=' : `${d > 0 ? (dir < 0 ? '−' : '+') : (dir < 0 ? '+' : '−')}${f(delta)}${pct >= 3 && k !== 'c_free_mb' ? ` (${pct} %)` : ''}`;
      return `<tr><td>${label}</td><td class="r v">${f(before[k])}</td><td class="r a">${f(after[k])}</td><td class="r g ${cls}">${txt}</td></tr>`;
    }).join('')}
  </tbody></table>`;
}

function pageResult() {
  const r = S.report;
  if (!r) return pageHome();
  const failed = r.results.filter((x) => !x.ok);
  const notes = r.results.filter((x) => x.ok && x.note && /ignoré|laissé/.test(x.note));
  return `<div class="page">
    <div class="big-done"><div class="ci">${icon('i-check')}</div><div><h1>C'est fait</h1>
      <p class="sub">${plural(r.applied, 'changement appliqué', 'changements appliqués')}${r.freed ? ` · ${fmtBytes(r.freed)} libérés sur le disque` : ''}${r.failed ? ` · ${r.failed} n'a pas pu s'appliquer` : ''}.</p></div></div>
    ${r.reboot ? `<div class="card reboot-card"><div class="grow"><h2>Redémarre pour finir</h2><p class="desc">Plusieurs réglages ne prennent effet qu'au redémarrage. Ensuite BoostDrop se rouvrira tout seul pour mesurer l'avant / après complet.</p></div>
      <button class="btn" data-act="go" data-page="home">Plus tard</button><button class="btn primary lg" data-act="restart">${icon('i-power')}Redémarrer maintenant</button></div>` : ''}
    <div class="card"><h2>Déjà mesurable</h2><p class="desc" style="margin-bottom:12px">Le reste (RAM, programmes en fond, temps de démarrage) se mesure après le redémarrage.</p>
      ${cmpRows(r.before, r.now, { skip: ['boot_ms', 'ram_bg_mb', 'bg_processes'] }) || '<p class="muted">Pas de mesure « avant » disponible.</p>'}</div>
    ${failed.length ? `<div class="card"><h2>Ce qui n'a pas marché</h2><ul class="errs">${failed.map((x) => `<li><b>${esc(x.title)}</b> — ${esc(x.error)}</li>`).join('')}</ul></div>` : ''}
    ${notes.length ? `<div class="card"><h2>À savoir</h2><ul class="errs">${notes.map((x) => `<li><b>${esc(x.title)}</b> — ${esc(x.note)}</li>`).join('')}</ul></div>` : ''}
    <p class="done-line">Tout est listé dans l'Historique, avec un bouton pour annuler chaque changement. <a class="link" data-act="go" data-page="history">Ouvrir l'Historique</a></p>
  </div>`;
}

// ---------------------------------------------------------------- avant / après

function pageAfter() {
  const c = S.compare;
  if (S.work && S.work.measuring) {
    return pageWorking();
  }
  if (!c || !c.before) {
    return `<div class="page"><div class="page-head"><div><h1>Avant / après</h1><p class="sub">Pas encore de mesure : lance une optimisation depuis l'onglet Optimiser.</p></div></div></div>`;
  }
  if (!c.after) {
    return `<div class="page"><div class="page-head"><div><h1>Avant / après</h1><p class="sub">Optimisé ${fmtAgo(c.optimized_at)}. La mesure « après » se fait au prochain redémarrage.</p></div></div>
      <div class="card reboot-card"><div class="grow"><h2>Redémarre le PC</h2><p class="desc">BoostDrop se rouvrira tout seul après le redémarrage pour mesurer les gains.</p></div><button class="btn primary lg" data-act="restart">${icon('i-power')}Redémarrer maintenant</button></div></div>`;
  }
  return `<div class="page">
    <div class="big-done"><div class="ci">${icon('i-gauge')}</div><div><h1>Avant / après</h1><p class="sub">Les vraies mesures de ce PC, avant l'optimisation et après le redémarrage.</p></div></div>
    <div class="card">${cmpRows(c.before, c.after)}
      <p class="faint small" style="margin:14px 0 0">« Après » est mesuré 2 minutes après le démarrage. La RAM des fenêtres ouvertes n'est pas comptée, pour comparer seulement ce qui tourne en fond. Le temps de démarrage vient de Windows lui-même.</p></div>
    <div class="tiles">
      <div class="tile" data-act="go" data-page="booster"><div class="ti">${icon('i-pad')}</div><div><b>Booster de jeu</b><span>Pour gagner encore pendant les parties.</span></div></div>
      <div class="tile" data-act="go" data-page="health"><div class="ti">${icon('i-pulse')}</div><div><b>Santé du PC</b><span>Ce que les réglages ne peuvent pas régler.</span></div></div>
      <div class="tile" data-act="go" data-page="history"><div class="ti">${icon('i-undo')}</div><div><b>Historique</b><span>Annuler un changement si besoin.</span></div></div>
    </div>
  </div>`;
}

async function runAfterReboot() {
  S.work = { title: 'Mesure des gains', msg: 'On laisse Windows finir de démarrer…', pct: 2, hint: "BoostDrop attend 2 minutes après l'allumage pour mesurer un PC « au repos ». Tu peux ouvrir tes programmes après.", measuring: true };
  S.page = 'after';
  render();
  const un = await listen('measure-progress', ([msg, pct]) => { S.work.msg = msg; S.work.pct = Math.max(2, pct); paintWork(); });
  try {
    S.compare = await invoke('measure_after_reboot');
  } catch (e) {
    toast(`Mesure impossible : ${e}`, 'error');
  } finally {
    un();
  }
  S.work = null;
  S.info = await invoke('app_info');
  render();
}

// ---------------------------------------------------------------- booster

async function loadBooster() {
  const [games, rules, st] = await Promise.all([
    S.games ? Promise.resolve(S.games) : invoke('games'),
    invoke('boost_rules'),
    invoke('boost_status'),
  ]);
  S.games = games;
  S.rules = rules;
  if (st) S.boost = st;
  if (S.page === 'booster') render();
}

function gameIcon(g) {
  return `<div class="gicon">${g.icon ? `<img src="${esc(g.icon)}" alt="">` : esc((g.name || '?').trim()[0]?.toUpperCase())}</div>`;
}

const PHASE = { closing: 'Préparation', launching: 'Lancement', waiting: 'En attente du jeu', playing: 'En jeu', restoring: 'Remise en place', done: 'Terminé', error: 'Problème' };

function boostCard() {
  const b = S.boost;
  if (!b) return '';
  const active = !['done', 'error'].includes(b.phase);
  const g = (S.games || []).find((x) => x.id === b.game_id);
  return `<div class="card boost-live ${active ? '' : 'done'}" style="margin-bottom:var(--s5)">
    <div class="bi">${g?.icon ? `<img src="${esc(g.icon)}" alt="">` : icon('i-rocket', 'lg')}</div>
    <div><div class="faint small">${esc(PHASE[b.phase] || b.phase)}${b.phase === 'playing' && b.minutes ? ` · ${b.minutes} min` : ''}</div>
      <h2>${esc(b.game)}</h2><div class="muted small" style="margin-top:2px">${esc(b.message)}</div>
      ${active && b.closed?.length ? `<div class="chips">${b.closed.map((c) => `<span class="chip">${esc(c)} fermé</span>`).join('')}${b.freed_mb > 50 ? `<span class="chip">${fmtMB(b.freed_mb)} de RAM libérés</span>` : ''}</div>` : ''}
    </div>
    ${active ? `<button class="btn" data-act="boost-stop">${icon('i-stop', 'sm')}Arrêter le Booster</button>` : `<button class="btn ghost" data-act="boost-clear">${icon('i-x', 'sm')}</button>`}
  </div>`;
}

function pageBooster() {
  const games = S.games;
  const rules = S.rules || [];
  const busy = S.boost && !['done', 'error'].includes(S.boost.phase);
  const groups = [...new Set(rules.map((r) => r.group))];
  return `<div class="page">
    <div class="page-head"><div><h1>Booster de jeu</h1><p class="sub">« Jouer boosté » ferme ce qui ne sert à rien, lance le jeu, le passe en priorité haute, puis remet tout comme avant quand tu quittes le jeu.</p></div>
      <button class="btn ghost" data-act="games-refresh">${icon('i-refresh')}Actualiser</button></div>
    ${boostCard()}
    ${games == null ? '<div class="card"><div class="progress indet"><i></i></div><p class="muted small" style="margin:10px 0 0">Recherche des jeux installés…</p></div>' : `
    <div class="games">
      ${games.map((g) => `<div class="game">
        <div class="gtop">${gameIcon(g)}<div class="gname"><b title="${esc(g.name)}">${esc(g.name)}</b><span>${esc(g.launcher)}</span></div>
          <button class="icon-btn" data-act="game-hide" data-id="${esc(g.id)}" title="Retirer de la liste">${icon('i-x', 'sm')}</button></div>
        <div class="gbtns"><button class="btn primary" data-act="boost" data-id="${esc(g.id)}" ${busy ? 'disabled' : ''}>${icon('i-play', 'sm')}Jouer boosté</button>
          <button class="btn" data-act="tips" data-id="${esc(g.id)}">${icon('i-bulb', 'sm')}Conseils</button></div>
      </div>`).join('')}
      <div class="add-game" data-act="add-game">${icon('i-plus')}Ajouter un jeu</div>
    </div>
    ${games.length ? '' : '<p class="muted small" style="margin-top:12px">Aucun jeu trouvé automatiquement (Steam, Epic, Riot, Roblox, Minecraft, Ubisoft, GOG). Ajoute-le avec son fichier .exe.</p>'}`}
    <div class="card" style="margin-top:var(--s6)">
      <h2>Ce que le Booster ferme pendant une partie</h2>
      <p class="desc" style="margin-bottom:16px">Tout revient à la fin. Le launcher du jeu lancé n'est jamais fermé. Un point vert = ouvert en ce moment.</p>
      <div class="rules">${groups.map((gr) => `<div class="rule-group"><h3>${esc(gr)}</h3>
        ${rules.filter((r) => r.group === gr).map((r) => `<div class="rule"><div class="grow">${esc(r.label)}${r.running ? '<span class="run">●</span>' : ''}</div>
          <label class="switch" title="${r.close ? 'Sera fermé' : 'Reste ouvert'}"><input type="checkbox" data-rule="${esc(r.key)}" ${r.close ? 'checked' : ''}><i></i></label></div>`).join('')}
      </div>`).join('')}</div>
    </div>
  </div>`;
}

async function startBoost(id) {
  const g = S.games.find((x) => x.id === id);
  if (!g) return;
  if (g.browser_launch) {
    const ok = await modal({
      title: `Jouer à ${g.name} boosté`,
      sub: 'Roblox se lance depuis le navigateur.',
      body: "Le site Roblox va s'ouvrir : choisis ton jeu comme d'habitude. Dès que Roblox s'ouvre, BoostDrop ferme le navigateur et le reste, puis remet tout à la fin.",
      actions: [{ label: 'Annuler', value: false }, { label: 'Ouvrir Roblox', kind: 'primary', value: true }],
    });
    if (!ok) return;
  }
  try {
    S.boost = { game_id: g.id, game: g.name, phase: 'closing', message: 'Fermeture des applis inutiles…', closed: [] };
    render();
    await invoke('boost_start', { game: g });
  } catch (e) {
    S.boost = null;
    toast(String(e), 'error');
    render();
  }
}

async function showTips(id) {
  const g = S.games.find((x) => x.id === id);
  if (!g) return;
  const t = await invoke('game_tips', { name: g.name });
  const list = (arr) => `<ol>${arr.map((x) => `<li>${esc(x)}</li>`).join('')}</ol>`;
  const ul = (arr) => `<ul>${arr.map((x) => `<li>${esc(x)}</li>`).join('')}</ul>`;
  await modal({
    wide: true,
    title: `Conseils pour ${t.game}`,
    sub: t.gpu ? `Adaptés à ta carte graphique : ${esc(t.gpu)}` : '',
    body: `<div class="tips"><div class="intro">${esc(t.intro)}</div>
      <h3>${t.specific ? 'À régler en premier' : 'Les réglages qui coûtent le plus (valables dans presque tous les jeux)'}</h3>${list(t.first)}
      ${t.for_gpu.length ? `<h3>Pour ta carte graphique</h3>${ul(t.for_gpu)}` : ''}
      ${t.extra.length ? `<h3>Bon à savoir</h3>${ul(t.extra)}` : ''}
      <h3>Dans tous les jeux</h3>${ul(t.general)}</div>`,
    actions: [{ label: 'Fermer', kind: 'primary', value: true }],
  });
}

// ---------------------------------------------------------------- santé

async function loadHealth() {
  S.health = null;
  S.healthErr = null;
  render();
  try {
    S.health = await invoke('health');
  } catch (e) {
    S.healthErr = String(e);
  }
  if (S.page === 'health') render();
}

function pageHealth() {
  const h = S.health;
  const head = `<div class="page-head"><div><h1>Santé du PC</h1><p class="sub">Ce qui freine vraiment ce PC. Quand c'est le matériel, aucun réglage ne fera de miracle : BoostDrop te dit quoi acheter.</p></div>
    <button class="btn ghost" data-act="health-refresh" ${h ? '' : 'disabled'}>${icon('i-refresh')}Actualiser</button></div>`;
  if (S.healthErr) return `<div class="page">${head}<div class="notice danger">${icon('i-alert')}<div class="grow">Le bilan n'a pas pu se faire : ${esc(S.healthErr)}</div></div></div>`;
  if (!h) return `<div class="page">${head}<div class="card"><div class="progress indet"><i></i></div><p class="muted small" style="margin:10px 0 0">Examen du matériel…</p></div></div>`;
  const hw = h.hardware;
  const gpu = hw.gpus.filter((g) => !g.basic).sort((a, b) => (a.integrated - b.integrated) || (b.vram_gb - a.vram_gb))[0];
  const disk = hw.disks.find((d) => d.system) || hw.disks[0];
  const order = { bad: 0, warn: 1, ok: 2 };
  const fs = [...h.findings].sort((a, b) => order[a.level] - order[b.level]);
  return `<div class="page">${head}
    <div class="hw-grid">
      <div class="hw"><span>Processeur</span><b title="${esc(hw.cpu)}">${esc(hw.cpu || '—')}</b><small>${hw.cores} cœurs / ${hw.threads} threads</small></div>
      <div class="hw"><span>Mémoire</span><b>${nf(Math.round(hw.ram_gb))} Go ${esc(hw.ram_type)}</b><small>${hw.ram_modules.length ? `${hw.ram_modules.map((m) => `${nf(m)} Go`).join(' + ')}` : ''}${hw.ram_slots ? ` · ${hw.ram_modules.length}/${hw.ram_slots} emplacements` : ''}${hw.ram_speed ? ` · ${hw.ram_speed} MHz` : ''}</small></div>
      <div class="hw"><span>Carte graphique</span><b title="${esc(gpu?.name || '')}">${esc(gpu?.name || 'Aucun pilote')}</b><small>${gpu ? `${gpu.integrated ? 'Intégrée au processeur' : `${nf(gpu.vram_gb, gpu.vram_gb % 1 ? 1 : 0)} Go de mémoire`}${hw.gpu_temp ? ` · ${nf(hw.gpu_temp)} °C` : ''}` : ''}</small></div>
      <div class="hw"><span>Disque de Windows</span><b title="${esc(disk?.name || '')}">${disk ? `${esc(disk.media === '?' ? 'Disque' : disk.media)} ${nf(disk.size_gb)} Go` : '—'}</b><small>${nf(hw.c_free_gb)} Go libres${disk?.name ? ` · ${esc(disk.name)}` : ''}</small></div>
      <div class="hw"><span>Ordinateur</span><b title="${esc(hw.manufacturer)} ${esc(hw.model)}">${esc(hw.laptop ? 'PC portable' : 'PC fixe')}</b><small>${esc(`${hw.manufacturer} ${hw.model}`.trim())}</small></div>
      <div class="hw"><span>Windows</span><b>${esc(hw.os)}</b><small>Allumé depuis ${hw.uptime_h >= 48 ? `${nf(hw.uptime_h / 24)} jours` : `${nf(hw.uptime_h)} h`}</small></div>
    </div>
    ${fs.map((f) => `<div class="finding ${f.level}"><div class="lv"></div><div>
      <div class="area">${esc(f.area)}</div><div class="ft">${esc(f.title)}</div><div class="fd">${esc(f.detail)}</div>
      ${f.buy ? `<div class="buy"><b>À acheter</b> · ${esc(f.buy)}${f.price ? `<div class="price">Prix : ${esc(f.price)}</div>` : ''}</div>` : ''}
      ${f.link ? `<div class="fl"><button class="btn sm" data-act="url" data-url="${esc(f.link[1])}">${icon('i-external', 'sm')}${esc(f.link[0])}</button></div>` : ''}
    </div></div>`).join('')}
    ${fs.some((f) => f.price) ? `<p class="faint small">${esc(h.price_note)}</p>` : ''}
  </div>`;
}

// ---------------------------------------------------------------- outils

async function loadMaint() {
  try {
    S.maint = await invoke('maintenance_status');
  } catch (_) { S.maint = { on: false }; }
  if (S.page === 'tools') render();
}

function toolBlock(key) {
  const t = S.tools[key];
  if (!t) return '';
  if (t.running) {
    return `<div class="tool-run"><div class="step"><span>${esc(t.step || 'Démarrage…')}</span><span class="num">${nf(t.pct || 0)} %</span></div>
      <div class="progress"><i style="width:${t.pct || 0}%"></i></div>${t.line ? `<div class="line">${esc(t.line)}</div>` : ''}</div>`;
  }
  if (t.report) {
    const r = t.report;
    const cls = r.status === 'ok' || r.status === 'repaired' ? 'ok' : r.status === 'problem' ? '' : 'danger';
    return `<div class="tool-res"><div class="notice ${cls}" style="margin:0">${icon(cls === 'ok' ? 'i-check' : 'i-alert')}<div class="grow"><b>${esc(r.title)}</b><div class="small muted">${esc(r.detail)}</div></div></div></div>`;
  }
  return '';
}

function pageTools() {
  const m = S.maint;
  const anyRunning = Object.values(S.tools).some((t) => t.running);
  return `<div class="page">
    <div class="page-head"><div><h1>Outils</h1><p class="sub">Réparation et entretien de Windows. Ces outils sont ceux de Windows lui-même : BoostDrop les lance et t'affiche le résultat clairement.</p></div></div>
    <div class="card tool"><div class="ti">${icon('i-shield')}</div><div><h2>Réparer Windows</h2><p class="desc">Vérifie et répare les fichiers système abîmés (lenteurs bizarres, plantages, menus qui ne s'ouvrent plus). Prend 10 à 30 minutes. Une connexion Internet aide.</p></div>
      <button class="btn" data-act="tool" data-tool="repair" ${anyRunning ? 'disabled' : ''}>Lancer la réparation</button>${toolBlock('repair')}</div>
    <div class="card tool"><div class="ti">${icon('i-disk')}</div><div><h2>Optimiser le disque</h2><p class="desc">Défragmente un disque dur, ou entretient un SSD (TRIM). Windows choisit le bon traitement tout seul. Quelques minutes sur un SSD, jusqu'à une heure sur un gros disque dur.</p></div>
      <button class="btn" data-act="tool" data-tool="disk" ${anyRunning ? 'disabled' : ''}>Optimiser</button>${toolBlock('disk')}</div>
    <div class="card tool"><div class="ti">${icon('i-clock')}</div><div><h2>Nettoyage automatique chaque semaine</h2><p class="desc">Le dimanche (ou au prochain allumage), Windows vide les fichiers temporaires, les rapports de plantage et le cache des navigateurs fermés. Sans ouvrir BoostDrop, et rien ne tourne en fond le reste du temps.${m?.last_at ? ` Dernier passage ${fmtAgo(m.last_at)} : ${fmtBytes(m.last_freed)} libérés.` : ''}</p></div>
      ${m ? `<label class="switch" style="margin-top:6px"><input type="checkbox" data-act-change="maint" ${m.on ? 'checked' : ''}><i></i></label>` : '<span class="faint small">…</span>'}</div>
    <div class="card tool"><div class="ti">${icon('i-undo')}</div><div><h2>Restauration du système</h2><p class="desc">En cas de gros souci, Windows peut revenir au point de restauration créé par BoostDrop juste avant l'optimisation. À utiliser seulement si l'Historique ne suffit pas.</p></div>
      <button class="btn" data-act="restore-ui">Ouvrir</button></div>
  </div>`;
}

async function runTool(key) {
  const cmd = key === 'repair' ? 'tool_repair' : 'tool_disk';
  if (key === 'repair') {
    const ok = await modal({ title: 'Réparer Windows', sub: 'Ça prend 10 à 30 minutes.', body: "Tu peux continuer à utiliser le PC pendant ce temps, mais évite de jouer. Ne l'éteins pas avant la fin.", actions: [{ label: 'Annuler', value: false }, { label: 'Lancer', kind: 'primary', value: true }] });
    if (!ok) return;
  }
  S.tools[key] = { running: true, pct: 0 };
  render();
  const un = await listen('tool-progress', ([step, pct, line]) => {
    Object.assign(S.tools[key], { step, pct, line });
    if (S.page === 'tools') render();
  });
  try {
    const report = await invoke(cmd);
    S.tools[key] = { report };
  } catch (e) {
    S.tools[key] = { report: { status: 'error', title: "L'outil n'a pas pu se lancer", detail: String(e) } };
  } finally {
    un();
  }
  if (S.page === 'tools') render();
  else toast(S.tools[key].report.title);
}

// ---------------------------------------------------------------- historique

async function loadHistory() {
  S.history = await invoke('history');
  if (S.page === 'history') render();
}

const KIND_TXT = { reversible: 'Annulable', store: 'Appli à réinstaller depuis le Store', definitif: 'Nettoyage (définitif)' };

function pageHistory() {
  const h = S.history;
  const applied = (h || []).filter((e) => e.status === 'applied' && e.kind === 'reversible').length;
  const head = `<div class="page-head"><div><h1>Historique</h1><p class="sub">Tout ce que BoostDrop a changé sur ce PC. Si un truc bug, annule la ligne en cause, ou tout d'un coup.</p></div>
    <button class="btn danger" data-act="undo-all" ${applied ? '' : 'disabled'}>${icon('i-undo')}Tout remettre comme avant</button></div>`;
  if (!h) return `<div class="page">${head}</div>`;
  if (!h.length) return `<div class="page">${head}<div class="empty">${icon('i-clock', 'lg')}<div>Rien n'a encore été changé.</div></div></div>`;
  let lastDay = '';
  const rows = h.map((e) => {
    const day = fmtDate(e.at);
    const sep = day !== lastDay ? `<div class="hday">${esc(day.charAt(0).toUpperCase() + day.slice(1))}</div>` : '';
    lastDay = day;
    let btn = '';
    if (e.status === 'applied' && e.kind === 'reversible') btn = `<button class="btn sm" data-act="undo" data-id="${e.id}">${icon('i-undo', 'sm')}Annuler</button>`;
    else if (e.kind === 'store' && e.store) btn = `<button class="btn sm" data-act="url" data-url="ms-windows-store://pdp/?PFN=${esc(e.store)}">${icon('i-external', 'sm')}Réinstaller</button>`;
    const status = e.status === 'undone' ? '<span class="badge">Annulé</span>' : e.kind === 'definitif' ? '' : '<span class="badge ok">Appliqué</span>';
    return `${sep}<div class="hrow ${e.status === 'undone' ? 'undone' : ''}"><div><div class="t">${esc(e.title)}</div>
      <div class="m">${fmtTime(e.at)} · ${esc(FAM[e.family]?.t || e.family)} · ${esc(KIND_TXT[e.kind] || '')}${e.note ? ` · ${esc(e.note)}` : ''}</div></div>${status}<div>${btn}</div></div>`;
  }).join('');
  return `<div class="page">${head}<div class="hist">${rows}</div></div>`;
}

async function undoOne(id) {
  try {
    await invoke('undo', { id: +id });
    toast('Changement annulé.');
  } catch (e) {
    toast(String(e), 'error');
  }
  S.info = await invoke('app_info');
  loadHistory();
}

async function undoAll() {
  const h = S.history || [];
  const n = h.filter((e) => e.status === 'applied' && e.kind === 'reversible').length;
  const store = h.filter((e) => e.status === 'applied' && e.kind === 'store');
  const ok = await modal({
    title: 'Tout remettre comme avant ?',
    sub: `${plural(n, 'réglage sera annulé', 'réglages seront annulés')}.`,
    body: `<ul><li>Les réglages de Windows, les programmes au démarrage et le mode d'alimentation reviennent comme avant BoostDrop.</li>
      ${store.length ? `<li>${plural(store.length, 'appli désinstallée', 'applis désinstallées')} : un bouton « Réinstaller » restera dans l'Historique pour chacune.</li>` : ''}
      <li>Les fichiers nettoyés ne reviennent pas (c'étaient des fichiers jetables).</li>
      <li>Un redémarrage finira de tout remettre en place.</li></ul>`,
    actions: [{ label: 'Annuler', value: false }, { label: 'Tout remettre', kind: 'primary', value: true }],
  });
  if (!ok) return;
  const r = await invoke('undo_all');
  S.info = await invoke('app_info');
  await loadHistory();
  await modal({
    title: 'C\'est remis comme avant',
    sub: `${plural(r.undone, 'réglage annulé', 'réglages annulés')}. Redémarre le PC pour finir.`,
    body: r.errors.length ? `Quelques valeurs n'ont pas pu être remises :<ul>${r.errors.map((e) => `<li>${esc(e)}</li>`).join('')}</ul>Le point de restauration Windows (onglet Outils) peut finir le travail.` : '',
    actions: [{ label: 'Plus tard', value: false }, { label: 'Redémarrer', kind: 'primary', value: 'restart' }],
  }).then((v) => v === 'restart' && restart());
}

// ---------------------------------------------------------------- actions

async function restart() {
  const ok = await modal({ title: 'Redémarrer maintenant ?', sub: 'Enregistre ce qui est ouvert avant. Le PC redémarre dans 5 secondes.', actions: [{ label: 'Annuler', value: false }, { label: 'Redémarrer', kind: 'primary', value: true }] });
  if (!ok) return;
  try { await invoke('restart_now'); } catch (e) { toast(String(e), 'error'); }
}

const ACTIONS = {
  'win-min': () => win().minimize(),
  'win-close': () => win().close(),
  go: (d) => go(d.page),
  analyze: () => runAnalysis(),
  optimize: () => runOptimize(),
  restart: () => restart(),
  'toggle-fam': (d) => { S.open.has(d.fam) ? S.open.delete(d.fam) : S.open.add(d.fam); render(); },
  'fam-all': (d) => { S.analysis.items.filter((x) => x.family === d.fam).forEach((x) => S.selected.add(x.id)); render(); },
  'fam-none': (d) => { S.analysis.items.filter((x) => x.family === d.fam).forEach((x) => S.selected.delete(x.id)); render(); },
  boost: (d) => startBoost(d.id),
  'boost-stop': () => invoke('boost_stop'),
  'boost-clear': () => { S.boost = null; render(); },
  tips: (d) => showTips(d.id),
  'games-refresh': async () => { S.games = null; render(); S.games = await invoke('games'); render(); },
  'add-game': async () => {
    try {
      const g = await invoke('add_game');
      if (g) { S.games = await invoke('games'); render(); toast(`${g.name} ajouté.`); }
    } catch (e) { toast(String(e), 'error'); }
  },
  'game-hide': async (d) => {
    const g = S.games.find((x) => x.id === d.id);
    const ok = await modal({ title: `Retirer ${g?.name} de la liste ?`, sub: 'Le jeu n\'est pas désinstallé, il disparaît juste du Booster.', actions: [{ label: 'Annuler', value: false }, { label: 'Retirer', kind: 'primary', value: true }] });
    if (!ok) return;
    await invoke('hide_game', { id: d.id });
    S.games = S.games.filter((x) => x.id !== d.id);
    render();
  },
  'health-refresh': () => loadHealth(),
  url: (d) => invoke('open_url', { url: d.url }).catch((e) => toast(String(e), 'error')),
  tool: (d) => runTool(d.tool),
  'restore-ui': () => invoke('open_restore').catch((e) => toast(String(e), 'error')),
  undo: (d) => undoOne(d.id),
  'undo-all': () => undoAll(),
};

document.addEventListener('click', (e) => {
  const nav = e.target.closest('.nav-item');
  if (nav) { go(nav.dataset.page); return; }
  const el = e.target.closest('[data-act]');
  if (el && ACTIONS[el.dataset.act]) {
    e.preventDefault();
    ACTIONS[el.dataset.act](el.dataset, el, e);
  }
});

document.addEventListener('change', async (e) => {
  const t = e.target;
  if (t.dataset.item) {
    t.checked ? S.selected.add(t.dataset.item) : S.selected.delete(t.dataset.item);
    const y = $('#view').scrollTop;
    render();
    $('#view').scrollTop = y;
  } else if (t.dataset.rule) {
    await invoke('set_boost_rule', { key: t.dataset.rule, close: t.checked });
    const r = S.rules.find((x) => x.key === t.dataset.rule);
    if (r) r.close = t.checked;
  } else if (t.dataset.actChange === 'maint') {
    t.disabled = true;
    try {
      S.maint = await invoke('maintenance_set', { on: t.checked });
      toast(S.maint.on ? 'Nettoyage automatique activé.' : 'Nettoyage automatique désactivé.');
    } catch (err) {
      toast(String(err), 'error');
      t.checked = !t.checked;
    }
    t.disabled = false;
  }
});

// ---------------------------------------------------------------- démarrage

(async function init() {
  S.info = await invoke('app_info');
  listen('boost', (s) => {
    S.boost = s;
    if (S.page === 'booster') render();
    else renderFoot();
    if (s.phase === 'done' && S.page !== 'booster') toast(s.message);
  });
  if (S.info.after_reboot) {
    S.compare = await invoke('comparison');
    runAfterReboot();
  } else {
    render();
    S.news = await invoke('startup_news').catch(() => []);
    S.compare = await invoke('comparison').catch(() => null);
    if (S.page === 'home') render();
  }
  tickLive();
  setInterval(tickLive, 1500);
})();
