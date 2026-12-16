// Données factices pour regarder l'interface dans un navigateur, hors de l'appli.
// Ne fait rien dans CinéDuo (window.__TAURI__ existe déjà).
if (!window.__TAURI__) {
  const now = Date.now() / 1000;
  const f = (name, size) => [{ name, size }];
  const film = (id, title, year, size, extra = {}) => ({ id, kind: 'film', title, year, files: f(title + '.mkv', size), added: now - Math.random() * 1e5, poster: false, exists: true, ...extra });
  const ep = (id, show, s, e, title) => ({ id, kind: 'episode', title: title || `Épisode ${e}`, show, season: s, episode: e, files: f(`${show}.S0${s}E0${e}.mkv`, 9e8), added: now - 5000, poster: false, exists: true });
  const S = {
    settings: { name: 'Moi', download_dir: 'C:\\Users\\moi\\Videos\\CinéDuo' },
    code: 'CD1-J3EHYGBIUSAT4IAG6Q6DZ54JB6CJJQJ723DWHMHVA7JW62XTH3SWQ5FARFWA',
    posters: 'C:\\x',
    items: [
      film('a1', 'Le Grand Voyage', 2019, 4.2e9),
      film('a2', 'Nuit Blanche', 2011, 1.8e9),
      film('a3', 'Les Dents de la Ville', 2023, 2.7e9, { origin: 'k1' }),
      ep('b1', 'La Brigade', 1, 1, 'Le départ'), ep('b2', 'La Brigade', 1, 2, 'Sous la pluie'), ep('b3', 'La Brigade', 1, 3), ep('b4', 'La Brigade', 2, 1),
      ep('c1', 'Marée Basse', 1, 1), ep('c2', 'Marée Basse', 1, 2),
    ],
    progress: { a2: { pos: 2400, dur: 6000, updated: now - 100 }, b1: { pos: 1, dur: 1, updated: now - 500 }, b2: { pos: 600, dur: 2500, updated: now - 50 } },
    friends: [
      { id: 'k1', name: 'Alex', online: true, last_seen: now, catalog: [
        film('k-1', 'Horizon Perdu', 2021, 3.1e9), film('a3', 'Les Dents de la Ville', 2023, 2.7e9), film('k-3', 'Sept Jours', 2015, 1.4e9),
        ep('k-4', 'Les Veilleurs', 1, 1), ep('k-5', 'Les Veilleurs', 1, 2), ep('k-6', 'Les Veilleurs', 1, 3),
      ] },
      { id: 'y1', name: 'Sam', online: false, last_seen: now - 7200, catalog: [] },
    ],
    downloads: [],
  };
  S.downloads = [
    { friend: 'k1', item: S.friends[0].catalog[0], state: 'running', received: 1.2e9, total: 3.1e9, speed: 11.5e6, dir: 'C:\\x' },
    { friend: 'k1', item: S.friends[0].catalog[4], state: 'queued', received: 0, total: 9e8, speed: 0, dir: 'C:\\x' },
    { friend: 'k1', item: S.friends[0].catalog[1], state: 'done', received: 2.7e9, total: 2.7e9, speed: 0, dir: 'C:\\x' },
  ];
  window.__TAURI__ = {
    core: {
      invoke: async (cmd) => { console.log('invoke', cmd); return cmd === 'snapshot' ? JSON.parse(JSON.stringify(S)) : null; },
      convertFileSrc: () => 'data:,',
    },
    event: { listen: async () => () => {} },
  };
}
