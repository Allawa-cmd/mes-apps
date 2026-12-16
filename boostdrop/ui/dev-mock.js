// Données factices pour prévisualiser l'interface dans un navigateur.
// Inactif dans l'appli : Tauri définit window.__TAURI__ avant ce script.
(function () {
  if (window.__TAURI__) return;
  const q = new URLSearchParams(location.search);
  const listeners = {};
  const emit = (ev, payload) => (listeners[ev] || []).forEach((cb) => cb({ payload }));
  const wait = (ms) => new Promise((r) => setTimeout(r, ms));
  const now = () => Math.floor(Date.now() / 1000);
  async function steps(ev, list, total = 1800) {
    for (let i = 0; i < list.length; i++) {
      emit(ev, [list[i], Math.round(((i + 1) / list.length) * 95)]);
      await wait(total / list.length);
    }
  }

  const snapBefore = { at: now() - 86400, uptime_s: 900, ram_total_mb: 8192, ram_used_mb: 5600, ram_bg_mb: 3420, processes: 168, bg_processes: 142, services: 118, startup: 11, c_free_mb: 21500, boot_ms: 68400 };
  const snapAfter = { at: now() - 60, uptime_s: 180, ram_total_mb: 8192, ram_used_mb: 3900, ram_bg_mb: 2310, processes: 121, bg_processes: 98, services: 104, startup: 4, c_free_mb: 27900, boot_ms: 41200 };
  let optimized = q.has('after') ? now() - 300 : null;
  let history = [];
  let nextId = 1;

  const items = [
    ['tw:power_plan', 'jeu', 'Mode d\'alimentation Performances', 'Le processeur reste à pleine vitesse sur secteur. Sur batterie, rien ne change.', true, false, 'reversible'],
    ['tw:game_mode', 'jeu', 'Mode Jeu de Windows activé', 'Windows donne la priorité au jeu et repousse les mises à jour pendant la partie.', true, false, 'reversible'],
    ['tw:game_dvr', 'jeu', 'Enregistrement Xbox en arrière-plan coupé', 'L\'enregistrement permanent des 30 dernières secondes coûte des FPS.', true, false, 'reversible'],
    ['tw:mouse_accel', 'jeu', 'Accélération de la souris désactivée', 'Le viseur bouge toujours de la même distance : plus précis en jeu.', true, false, 'reversible'],
    ['tw:visual_effects', 'jeu', 'Animations de Windows allégées', 'Fenêtres et menus sans animation. Le texte reste lissé et lisible.', true, false, 'reversible'],
    ['st:HKCU|Spotify', 'fond', 'Spotify au démarrage', 'Se lance à chaque allumage. Tu peux toujours l\'ouvrir à la main.', true, true, 'reversible', 'Inutile au démarrage'],
    ['st:HKCU|Discord', 'fond', 'Discord au démarrage', 'Laissé coché si tu veux qu\'il démarre tout seul.', false, true, 'reversible', 'À toi de voir'],
    ['st:HKCU|OneDrive', 'fond', 'OneDrive au démarrage', 'OneDrive reste installé, il ne se lance plus tout seul.', true, true, 'reversible', 'Inutile au démarrage'],
    ['ax:Microsoft.BingNews', 'fond', 'Désinstaller Actualités', 'Appli préinstallée qui tourne en fond.', true, false, 'store'],
    ['ax:king.com.CandyCrushSaga', 'fond', 'Désinstaller Candy Crush', 'Jeu installé d\'office par Windows.', true, false, 'store'],
    ['tw:background_apps', 'fond', 'Applis du Store en arrière-plan coupées', 'Elles ne tournent plus quand elles sont fermées.', true, true, 'reversible'],
    ['tw:svc_sysmain', 'fond', 'SysMain (préchargement) désactivé', 'Utile sur un disque dur lent, inutile sur un SSD.', false, true, 'reversible', 'Peu utile sur un SSD'],
    ['cl:clean_temp', 'nettoyage', 'Fichiers temporaires', 'Fichiers jetables de plus de 24 h.', true, false, 'definitif', null, 2.4e9],
    ['cl:clean_wu', 'nettoyage', 'Restes de mises à jour Windows', 'Fichiers téléchargés déjà installés.', true, false, 'definitif', null, 1.1e9],
    ['cl:recycle', 'nettoyage', 'Vider la corbeille', '312 fichiers.', false, false, 'definitif', null, 6.8e8],
    ['tw:telemetry', 'pistage', 'Télémétrie réduite au minimum', 'Moins de données envoyées à Microsoft, un service en moins.', true, true, 'reversible'],
    ['tw:ads_id', 'pistage', 'Identifiant publicitaire coupé', 'Plus de pubs ciblées dans les applis.', true, false, 'reversible'],
    ['tw:web_search', 'pistage', 'Recherche Bing retirée du menu Démarrer', 'La recherche ne cherche plus que sur le PC : plus rapide.', true, true, 'reversible'],
    ['tw:delivery_opt', 'reseau', 'Partage des mises à jour entre PC coupé', 'Windows n\'envoie plus de mises à jour à d\'autres PC par Internet.', true, false, 'reversible'],
  ].map(([id, family, title, detail, checked, reboot, kind, tag = null, size = null]) => ({ id, family, title, detail, checked, reboot, kind, tag, size }));

  const hardware = {
    manufacturer: 'HP', model: 'Pavilion Gaming 15', os: 'Windows 10 Famille 22H2', build: 19045,
    cpu: 'Intel(R) Core(TM) i5-8300H CPU @ 2.30GHz', cores: 4, threads: 8, cpu_mhz: 2300,
    ram_gb: 8, ram_type: 'DDR4', ram_speed: 2666, ram_modules: [8], ram_slots: 2, ram_laptop: true, ram_soldered: false,
    gpus: [
      { name: 'Intel(R) UHD Graphics 630', vendor: 'Intel', vram_gb: 1, driver_version: '27.20', driver_date: '2021-03-10', driver_age_days: 1700, integrated: true, basic: false },
      { name: 'NVIDIA GeForce GTX 1050', vendor: 'NVIDIA', vram_gb: 4, driver_version: '31.0.15.3667', driver_date: '2023-07-14', driver_age_days: 1240, integrated: false, basic: false },
    ],
    disks: [{ name: 'TOSHIBA MQ04ABF100', media: 'HDD', bus: 'SATA', size_gb: 1000, health: 'Healthy', temp: 41, wear: null, system: true }],
    c_free_gb: 21, c_total_gb: 930, laptop: true, cpu_temp: null, gpu_temp: 52, uptime_h: 77,
  };
  const findings = [
    { level: 'bad', area: 'Disque', title: 'Windows est installé sur un disque dur (HDD)', detail: 'C\'est la cause n°1 de lenteur : démarrage long, jeux qui chargent lentement, PC qui gèle par moments. Passer à un SSD change complètement le PC.', buy: 'SSD SATA 2,5" de 500 Go à 1 To (Crucial BX500, Samsung 870 EVO…) + clonage du disque', price: 'environ 55 à 90 €', link: null },
    { level: 'warn', area: 'Mémoire', title: '8 Go de RAM, utilisés à 71 % au repos', detail: 'Les jeux récents en demandent 16. Un emplacement est libre : il suffit d\'ajouter une barrette identique.', buy: 'Barrette DDR4 SO-DIMM 8 Go 2666 MHz', price: 'environ 35 à 50 €', link: null },
    { level: 'warn', area: 'Carte graphique', title: 'Pilote NVIDIA de plus de 3 ans', detail: 'Les pilotes récents corrigent des bugs et gagnent des FPS dans les jeux sortis depuis.', buy: null, price: null, link: ['Télécharger le pilote NVIDIA', 'https://www.nvidia.com/fr-fr/drivers/'] },
    { level: 'ok', area: 'Processeur', title: 'Processeur correct pour du jeu léger', detail: '4 cœurs / 8 threads : suffisant pour Fortnite, Valorant ou Minecraft en réglages moyens.', buy: null, price: null, link: null },
  ];
  let games = [
    { id: 'riot:valorant', name: 'VALORANT', launcher: 'Riot Games', procs: [], launch: '', args: '', keep: [], browser_launch: false, icon: null },
    { id: 'roblox', name: 'Roblox', launcher: 'Roblox', procs: [], launch: '', args: '', keep: [], browser_launch: true, icon: null },
    { id: 'minecraft', name: 'Minecraft', launcher: 'Minecraft Launcher', procs: [], launch: '', args: '', keep: [], browser_launch: false, icon: null },
    { id: 'epic:fortnite', name: 'Fortnite', launcher: 'Epic Games', procs: [], launch: '', args: '', keep: [], browser_launch: false, icon: null },
  ];
  const rules = [
    ['onedrive', 'OneDrive', 'En arrière-plan', true, true], ['teams', 'Microsoft Teams', 'En arrière-plan', true, false], ['updaters', 'Outils de mise à jour (Adobe, Google…)', 'En arrière-plan', true, true],
    ['chrome', 'Google Chrome', 'Navigateurs', true, true], ['edge', 'Microsoft Edge', 'Navigateurs', true, false], ['firefox', 'Firefox', 'Navigateurs', true, false],
    ['steam', 'Steam (s\'il ne sert pas au jeu)', 'Launchers de jeux', true, true], ['epic', 'Epic Games Launcher', 'Launchers de jeux', true, false],
    ['discord', 'Discord', 'Gardés pendant la partie', false, true], ['obs', 'OBS Studio', 'Gardés pendant la partie', false, false], ['spotify', 'Spotify', 'Gardés pendant la partie', false, true],
  ].map(([key, label, group, close, running]) => ({ key, label, group, close, running }));
  let boost = null;
  let maint = { on: false, last_at: null, last_freed: null };

  const H = {
    app_info: () => ({ version: '1.0.0', elevated: !q.has('limited'), after_reboot: q.has('after'), build: 19045, on_ac: true, has_battery: true, last_score: q.has('fresh') ? null : 54, last_analysis: q.has('fresh') ? null : now() - 7200, awaiting_reboot: !!optimized && !q.has('after') && !q.has('measured'), optimized_at: optimized }),
    live: () => ({ cpu: 8 + Math.random() * 25, ram: 68 + Math.random() * 6, ram_used_gb: 5.5 + Math.random() * 0.4, ram_total_gb: 7.9, disk: Math.random() * (hardware.disks[0].media === 'HDD' ? 90 : 20), c_free_gb: 21.4, c_total_gb: 930 }),
    startup_news: () => (q.has('news') ? ['Spotify', 'Epic Games Launcher'] : []),
    analyze: async () => {
      await steps('analyze-progress', ['Mesure de la RAM et des programmes…', 'Lecture du matériel…', 'Programmes au démarrage…', 'Applis préinstallées…', 'Calcul de la place à libérer…', 'Réglages de Windows…'], 2200);
      return { at: now(), hardware, findings, price_note: '', items: JSON.parse(JSON.stringify(items)), done: { jeu: 1, demarrage: 3, pistage: 2 }, score: 54, snapshot: snapBefore, ram_pct: 71, warnings: q.has('warn') ? ['La télémétrie est gérée par ton organisation : ce réglage est ignoré.'] : [] };
    },
    restore_point: async () => { await wait(900); if (q.has('rpfail')) throw 'La protection du système est désactivée sur C:'; },
    apply: async ({ ids, titles }) => {
      await steps('apply-progress', ids.map((id) => titles[id] || id), 2600);
      const results = ids.map((id) => ({ id, title: titles[id], ok: id !== 'tw:telemetry' || !q.has('fail'), error: id === 'tw:telemetry' && q.has('fail') ? 'Accès refusé par une stratégie de groupe.' : null, note: null }));
      results.forEach((r) => { if (!r.ok) return; const it = items.find((x) => x.id === r.id); history.unshift({ id: nextId++, item: r.id, family: it.family, title: r.title, at: now(), status: 'applied', kind: it.kind, backups: [], store: it.kind === 'store' ? 'Microsoft.BingNews_8wekyb3d8bbwe' : null, note: null }); });
      optimized = now();
      return { results, freed: 3.5e9, reboot: true, applied: results.filter((r) => r.ok).length, failed: results.filter((r) => !r.ok).length, before: snapBefore, now: { ...snapBefore, startup: 5, services: 112, c_free_mb: 25100 } };
    },
    restart_now: () => alert('(aperçu) Le PC redémarrerait dans 5 secondes.'),
    comparison: () => ({ before: optimized ? snapBefore : null, after: q.has('measured') ? snapAfter : null, awaiting_reboot: !!optimized && !q.has('measured'), optimized_at: optimized }),
    measure_after_reboot: async () => {
      for (let s = 0; s <= 10; s++) { emit('measure-progress', [s < 10 ? `Windows finit de démarrer… encore ${10 - s} s` : 'Mesure…', s * 9]); await wait(250); }
      return { before: snapBefore, after: snapAfter, awaiting_reboot: false, optimized_at: optimized };
    },
    history: () => (history.length || q.has('nohist') ? history : (history = [
      { id: 3, item: 'tw:game_mode', family: 'jeu', title: 'Mode Jeu de Windows activé', at: now() - 3600, status: 'applied', kind: 'reversible', backups: [], store: null, note: null },
      { id: 2, item: 'ax:king.com.CandyCrushSaga', family: 'fond', title: 'Désinstaller Candy Crush', at: now() - 3600, status: 'applied', kind: 'store', backups: [], store: 'king.com.CandyCrushSaga_kgqvnymyfvs32', note: null },
      { id: 1, item: 'cl:clean_temp', family: 'nettoyage', title: 'Fichiers temporaires', at: now() - 90000, status: 'applied', kind: 'definitif', backups: [], store: null, note: '2,4 Go libérés' },
    ], nextId = 4, history)),
    undo: async ({ id }) => { await wait(400); const e = history.find((x) => x.id === id); if (e) e.status = 'undone'; },
    undo_all: async () => { await wait(1200); let n = 0; history.forEach((e) => { if (e.status === 'applied' && e.kind === 'reversible') { e.status = 'undone'; n++; } }); return { undone: n, errors: [], store: [] }; },
    health: async () => { await wait(1500); return { hardware, findings, price_note: 'Prix indicatifs relevés fin 2026 : la RAM et les SSD sont chers en ce moment.', ram_pct: 71 }; },
    open_url: ({ url }) => window.open(url, '_blank'),
    open_restore: () => alert('(aperçu) Ouvrirait la Restauration du système.'),
    games: async () => { await wait(700); return games; },
    add_game: async () => { const g = { id: `manual:${Date.now()}`, name: 'Mon jeu', launcher: 'Ajouté à la main', procs: [], launch: '', args: '', keep: [], browser_launch: false, icon: null }; games = [...games, g]; return g; },
    hide_game: ({ id }) => { games = games.filter((g) => g.id !== id); },
    boost_rules: () => rules,
    set_boost_rule: ({ key, close }) => { rules.find((r) => r.key === key).close = close; },
    boost_status: () => boost,
    boost_start: async ({ game }) => {
      const send = (o) => { boost = { game_id: game.id, game: game.name, closed: [], freed_mb: 0, started_at: now(), minutes: 0, ...boost, ...o }; emit('boost', boost); };
      boost = null;
      send({ phase: 'closing', message: 'Fermeture des applis inutiles…' });
      setTimeout(() => send({ phase: 'launching', message: `Lancement de ${game.name}…`, closed: ['Google Chrome', 'OneDrive', 'Steam'], freed_mb: 820 }), 1200);
      setTimeout(() => send({ phase: 'playing', message: 'Bonne partie ! Le jeu est en priorité haute. Tout reviendra quand tu le fermeras.', minutes: 12 }), 2600);
    },
    boost_stop: () => { if (!boost) return; boost = { ...boost, phase: 'restoring', message: 'Réouverture de ce qui a été fermé…' }; emit('boost', boost); setTimeout(() => { boost = { ...boost, phase: 'done', message: 'Partie terminée : tout est revenu comme avant.' }; emit('boost', boost); }, 1200); },
    game_tips: ({ name }) => ({ game: name, specific: name !== 'Mon jeu', gpu: 'NVIDIA GeForce GTX 1050', gpu_class: 'entry', intro: `Avec une GTX 1050, vise 60 images par seconde stables plutôt que de beaux graphismes.`, first: ['Mode d\'affichage : Plein écran (pas fenêtré).', 'Limite d\'images : 2 à 3 de plus que la fréquence de l\'écran.', 'Qualité des ombres : Basse.'], for_gpu: ['Échelle de rendu 85 % : gros gain pour une petite perte de netteté.'], extra: ['Ferme le replay en jeu si tu ne t\'en sers pas.'], general: ['Branche le PC portable sur secteur.', 'Mets à jour le pilote graphique.'] }),
    tool_repair: async () => { for (let p = 0; p <= 100; p += 5) { emit('tool-progress', [p < 50 ? 'Étape 1/2 : réparation de l\'image Windows (DISM)' : 'Étape 2/2 : vérification des fichiers (SFC)', p, p < 50 ? `[==== ${p * 2}% ====]` : `Vérification ${(p - 50) * 2} % terminée.`]); await wait(150); } return { status: 'repaired', title: 'Windows a été réparé', detail: 'Des fichiers système abîmés ont été trouvés et remplacés. Redémarre le PC.' }; },
    tool_disk: async () => { for (let p = 0; p <= 100; p += 10) { emit('tool-progress', ['Optimisation de C:', p, `Passe ${p / 10} : défragmentation…`]); await wait(200); } return { status: 'ok', title: 'Disque optimisé', detail: 'Fragmentation passée de 14 % à 0 %.' }; },
    maintenance_status: () => maint,
    maintenance_set: async ({ on }) => { await wait(500); maint = { ...maint, on }; return maint; },
  };

  window.__TAURI__ = {
    core: {
      invoke: async (cmd, args = {}) => {
        if (!H[cmd]) throw `commande inconnue : ${cmd}`;
        await wait(60);
        return JSON.parse(JSON.stringify((await H[cmd](args)) ?? null));
      },
    },
    event: {
      listen: async (ev, cb) => {
        (listeners[ev] = listeners[ev] || []).push(cb);
        return () => { listeners[ev] = listeners[ev].filter((x) => x !== cb); };
      },
    },
    window: { getCurrentWindow: () => ({ minimize: () => {}, close: () => {} }) },
  };
})();
