//! Booster de jeu : ferme ce qui ne sert à rien pendant la partie, lance le jeu,
//! lui donne la priorité, puis remet tout comme avant quand le jeu se ferme.

use crate::games::Game;
use crate::sys;
use crate::util;
use serde::Serialize;
use std::collections::HashSet;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

pub struct Rule {
    pub key: &'static str,
    pub label: &'static str,
    pub group: &'static str,
    pub procs: &'static [&'static str],
    pub close: bool,
    /// Arguments pour le relancer discrètement après la partie (None = ne pas relancer).
    pub relaunch: Option<&'static str>,
}

pub const RULES: &[Rule] = &[
    Rule { key: "onedrive", label: "OneDrive", group: "En arrière-plan", procs: &["onedrive.exe"], close: true, relaunch: Some("/background") },
    Rule { key: "teams", label: "Microsoft Teams", group: "En arrière-plan", procs: &["ms-teams.exe", "teams.exe"], close: true, relaunch: Some("") },
    Rule { key: "skype", label: "Skype", group: "En arrière-plan", procs: &["skype.exe"], close: true, relaunch: Some("") },
    Rule { key: "phone", label: "Mobile connecté", group: "En arrière-plan", procs: &["phoneexperiencehost.exe", "yourphone.exe"], close: true, relaunch: None },
    Rule { key: "widgets", label: "Widgets / Actualités", group: "En arrière-plan", procs: &["widgets.exe"], close: true, relaunch: None },
    Rule { key: "adobe", label: "Adobe (mises à jour)", group: "En arrière-plan", procs: &["adobearm.exe", "ccxprocess.exe", "creative cloud.exe", "adobecollabsync.exe", "adobe desktop service.exe", "coresync.exe"], close: true, relaunch: None },
    Rule { key: "gdrive", label: "Google Drive", group: "En arrière-plan", procs: &["googledrivefs.exe"], close: true, relaunch: Some("") },
    Rule { key: "dropbox", label: "Dropbox", group: "En arrière-plan", procs: &["dropbox.exe"], close: true, relaunch: Some("/home") },
    Rule { key: "updaters", label: "Mises à jour de Chrome et Edge", group: "En arrière-plan", procs: &["googleupdate.exe", "microsoftedgeupdate.exe"], close: true, relaunch: None },
    Rule { key: "torrent", label: "Logiciels de torrent", group: "En arrière-plan", procs: &["utorrent.exe", "bittorrent.exe", "qbittorrent.exe"], close: true, relaunch: Some("") },
    Rule { key: "edge", label: "Microsoft Edge", group: "Navigateurs", procs: &["msedge.exe"], close: true, relaunch: Some("") },
    Rule { key: "chrome", label: "Google Chrome", group: "Navigateurs", procs: &["chrome.exe"], close: true, relaunch: Some("") },
    Rule { key: "firefox", label: "Firefox", group: "Navigateurs", procs: &["firefox.exe"], close: true, relaunch: Some("") },
    Rule { key: "opera", label: "Opera / Opera GX", group: "Navigateurs", procs: &["opera.exe"], close: true, relaunch: Some("") },
    Rule { key: "brave", label: "Brave", group: "Navigateurs", procs: &["brave.exe"], close: true, relaunch: Some("") },
    Rule { key: "steam", label: "Steam", group: "Launchers de jeux", procs: &["steam.exe", "steamwebhelper.exe"], close: true, relaunch: Some("-silent") },
    Rule { key: "epic", label: "Epic Games", group: "Launchers de jeux", procs: &["epicgameslauncher.exe", "epicwebhelper.exe"], close: true, relaunch: Some("-silent") },
    Rule { key: "ea", label: "EA app", group: "Launchers de jeux", procs: &["eadesktop.exe"], close: true, relaunch: None },
    Rule { key: "ubisoft", label: "Ubisoft Connect", group: "Launchers de jeux", procs: &["upc.exe", "uplaywebcore.exe"], close: true, relaunch: None },
    Rule { key: "battlenet", label: "Battle.net", group: "Launchers de jeux", procs: &["battle.net.exe"], close: true, relaunch: None },
    Rule { key: "gog", label: "GOG Galaxy", group: "Launchers de jeux", procs: &["galaxyclient.exe"], close: true, relaunch: None },
    Rule { key: "riot", label: "Riot Client", group: "Launchers de jeux", procs: &["riotclientservices.exe", "riotclientux.exe", "riot client.exe"], close: true, relaunch: None },
    Rule { key: "overwolf", label: "Overwolf", group: "Launchers de jeux", procs: &["overwolf.exe"], close: true, relaunch: None },
    Rule { key: "discord", label: "Discord", group: "Gardés pendant la partie", procs: &["discord.exe"], close: false, relaunch: Some("") },
    Rule { key: "obs", label: "OBS", group: "Gardés pendant la partie", procs: &["obs64.exe", "obs32.exe"], close: false, relaunch: Some("") },
    Rule { key: "spotify", label: "Spotify", group: "Gardés pendant la partie", procs: &["spotify.exe"], close: false, relaunch: Some("") },
    Rule { key: "teamspeak", label: "TeamSpeak", group: "Gardés pendant la partie", procs: &["ts3client_win64.exe", "teamspeak.exe"], close: false, relaunch: Some("") },
    Rule { key: "medal", label: "Medal", group: "Gardés pendant la partie", procs: &["medal.exe"], close: false, relaunch: Some("") },
];

const BROWSER_GROUP: &str = "Navigateurs";

#[derive(Serialize)]
pub struct RuleView {
    pub key: &'static str,
    pub label: &'static str,
    pub group: &'static str,
    pub close: bool,
    pub running: bool,
}

pub fn rules() -> Vec<RuleView> {
    let st = crate::state::get();
    let running: HashSet<String> = sys::processes(false).into_iter().map(|p| p.name.to_lowercase()).collect();
    RULES
        .iter()
        .map(|r| RuleView {
            key: r.key,
            label: r.label,
            group: r.group,
            close: *st.boost_rules.get(r.key).unwrap_or(&r.close),
            running: r.procs.iter().any(|p| running.contains(*p)),
        })
        .collect()
}

pub fn set_rule(key: &str, close: bool) {
    let k = key.to_string();
    crate::state::update(|s| {
        s.boost_rules.insert(k, close);
    });
}

// ---------------------------------------------------------------- session de jeu

#[derive(Serialize, Clone, Debug, Default)]
pub struct Status {
    pub game_id: String,
    pub game: String,
    /// "closing" | "launching" | "waiting" | "playing" | "restoring" | "done" | "error"
    pub phase: String,
    pub message: String,
    pub closed: Vec<String>,
    pub freed_mb: i64,
    pub started_at: u64,
    pub minutes: u64,
}

struct Closed {
    label: String,
    path: Option<String>,
    args: Option<&'static str>,
}

struct Session {
    status: Status,
    stop: Arc<AtomicBool>,
}

static SESSION: Mutex<Option<Session>> = Mutex::new(None);

pub fn status() -> Option<Status> {
    SESSION.lock().unwrap().as_ref().map(|s| s.status.clone())
}

pub fn stop() {
    if let Some(s) = SESSION.lock().unwrap().as_ref() {
        s.stop.store(true, Ordering::SeqCst);
    }
}

fn set(update: impl FnOnce(&mut Status), emit: &(dyn Fn(Status) + Send + Sync)) {
    let st = {
        let mut g = SESSION.lock().unwrap();
        let Some(s) = g.as_mut() else { return };
        update(&mut s.status);
        s.status.clone()
    };
    emit(st);
}

/// Ferme les programmes de ces règles. Renvoie ce qui a été fermé.
fn close_rules(rules: &[&Rule], protect_dir: Option<&str>) -> Vec<Closed> {
    let procs = sys::processes(true);
    let me = std::process::id();
    let mut out = vec![];
    let mut all_pids: HashSet<u32> = HashSet::new();
    for r in rules {
        let matched: Vec<&sys::Proc> = procs
            .iter()
            .filter(|p| p.pid != me && r.procs.contains(&p.name.to_lowercase().as_str()))
            .filter(|p| match (protect_dir, &p.path) {
                (Some(d), Some(path)) => !path.to_lowercase().starts_with(d),
                _ => true,
            })
            .collect();
        if matched.is_empty() {
            continue;
        }
        let main = r.procs[0];
        let path = matched.iter().find(|p| p.name.eq_ignore_ascii_case(main)).or(matched.first()).and_then(|p| p.path.clone());
        all_pids.extend(matched.iter().map(|p| p.pid));
        out.push(Closed { label: r.label.into(), path, args: r.relaunch });
    }
    if all_pids.is_empty() {
        return out;
    }
    // D'abord poliment (comme cliquer sur la croix), puis de force pour ce qui reste.
    sys::close_windows_of(&all_pids);
    let deadline = Instant::now() + Duration::from_secs(4);
    while Instant::now() < deadline {
        std::thread::sleep(Duration::from_millis(400));
        let alive: HashSet<u32> = sys::processes(false).into_iter().map(|p| p.pid).collect();
        if all_pids.iter().all(|p| !alive.contains(p)) {
            break;
        }
    }
    let alive: HashSet<u32> = sys::processes(false).into_iter().map(|p| p.pid).collect();
    for p in all_pids.iter().filter(|p| alive.contains(p)) {
        sys::kill(*p);
    }
    out
}

fn game_pids(g: &Game) -> Vec<sys::Proc> {
    let dir = g.dir.as_ref().map(|d| d.to_lowercase().trim_end_matches('\\').to_string() + "\\");
    let names: Vec<String> = g.procs.iter().map(|p| p.to_lowercase()).collect();
    sys::processes(true)
        .into_iter()
        .filter(|p| {
            let n = p.name.to_lowercase();
            if n.contains("crashhandler") || n.contains("crashreport") || n.starts_with("easyanticheat") || n.contains("battleye") {
                return false;
            }
            names.contains(&n)
                || match (&dir, &p.path) {
                    (Some(d), Some(path)) => path.to_lowercase().starts_with(d.as_str()),
                    _ => false,
                }
        })
        .collect()
}

fn launch(g: &Game) -> Result<(), String> {
    let l = g.launch.to_lowercase();
    if l.contains("://") || l.starts_with("shell:") {
        util::open_target(&g.launch)
    } else {
        let cwd = std::path::Path::new(&g.launch).parent().map(|p| p.to_string_lossy().to_string());
        util::run_as_user(&g.launch, &g.args, cwd.as_deref())
    }
}

/// Relance ce qui a été fermé. Renvoie le nombre d'applis relancées.
fn restore(closed: &[Closed]) -> usize {
    let mut seen = HashSet::new();
    let mut n = 0;
    for c in closed {
        let (Some(path), Some(args)) = (&c.path, c.args) else { continue };
        if !seen.insert(path.to_lowercase()) {
            continue;
        }
        let cwd = std::path::Path::new(path).parent().map(|p| p.to_string_lossy().to_string());
        if util::run_as_user(path, args, cwd.as_deref()).is_ok() {
            n += 1;
        }
        std::thread::sleep(Duration::from_millis(300));
    }
    n
}

pub fn start(game: Game, emit: Arc<dyn Fn(Status) + Send + Sync>) -> Result<(), String> {
    {
        let mut g = SESSION.lock().unwrap();
        if let Some(s) = g.as_ref() {
            if !matches!(s.status.phase.as_str(), "done" | "error") {
                return Err(format!("Le Booster tourne déjà pour {}", s.status.game));
            }
        }
        *g = Some(Session {
            status: Status { game_id: game.id.clone(), game: game.name.clone(), phase: "closing".into(), message: "Fermeture des applis inutiles…".into(), started_at: util::now(), ..Default::default() },
            stop: Arc::new(AtomicBool::new(false)),
        });
    }
    let stop_flag = SESSION.lock().unwrap().as_ref().unwrap().stop.clone();
    std::thread::spawn(move || run(game, emit, stop_flag));
    Ok(())
}

fn run(game: Game, emit: Arc<dyn Fn(Status) + Send + Sync>, stop: Arc<AtomicBool>) {
    let emit = emit.as_ref();
    let st = crate::state::get();
    let wanted = |r: &Rule| *st.boost_rules.get(r.key).unwrap_or(&r.close) && !game.keep.iter().any(|k| k == r.key);
    let protect = game.dir.as_ref().map(|d| d.to_lowercase());
    let now_rules: Vec<&Rule> = RULES.iter().filter(|r| wanted(r) && !(game.browser_launch && r.group == BROWSER_GROUP)).collect();
    let later_rules: Vec<&Rule> = RULES.iter().filter(|r| wanted(r) && game.browser_launch && r.group == BROWSER_GROUP).collect();

    set(|s| s.message = "Fermeture des applis inutiles…".into(), emit);
    let before = sys::memory().avail as i64;
    let mut closed = close_rules(&now_rules, protect.as_deref());
    std::thread::sleep(Duration::from_millis(800));
    let freed = (sys::memory().avail as i64 - before) / 1048576;
    let labels: Vec<String> = closed.iter().map(|c| c.label.clone()).collect();
    set(|s| {
        s.closed = labels;
        s.freed_mb = freed.max(0);
        s.phase = "launching".into();
        s.message = format!("Lancement de {}…", game.name);
    }, emit);

    if let Err(e) = launch(&game) {
        let _ = restore(&closed);
        set(|s| {
            s.phase = "error".into();
            s.message = format!("Impossible de lancer le jeu : {e}. Les applis fermées ont été relancées.");
        }, emit);
        return;
    }

    set(|s| {
        s.phase = "waiting".into();
        s.message = if game.browser_launch { format!("Choisis ton jeu dans le navigateur : BoostDrop attend que {} s'ouvre.", game.name) } else { format!("En attente de l'ouverture de {}…", game.name) };
    }, emit);
    let wait_until = Instant::now() + Duration::from_secs(if game.browser_launch { 600 } else { 300 });
    let mut detected = false;
    while Instant::now() < wait_until && !stop.load(Ordering::SeqCst) {
        if !game_pids(&game).is_empty() {
            detected = true;
            break;
        }
        std::thread::sleep(Duration::from_secs(2));
    }

    if detected {
        std::thread::sleep(Duration::from_secs(3));
        if !later_rules.is_empty() {
            let more = close_rules(&later_rules, protect.as_deref());
            closed.extend(more);
        }
        let labels: Vec<String> = closed.iter().map(|c| c.label.clone()).collect();
        let freed = ((sys::memory().avail as i64 - before) / 1048576).max(freed);
        set(|s| {
            s.closed = labels;
            s.freed_mb = freed.max(0);
            s.phase = "playing".into();
            s.message = format!("{} tourne en priorité haute. Bon jeu !", game.name);
        }, emit);
        let mut boosted: HashSet<u32> = HashSet::new();
        let mut last_seen = Instant::now();
        let started = Instant::now();
        loop {
            if stop.load(Ordering::SeqCst) {
                break;
            }
            let pids = game_pids(&game);
            if pids.is_empty() {
                if last_seen.elapsed() > Duration::from_secs(15) {
                    break;
                }
            } else {
                last_seen = Instant::now();
                // Le programme principal du jeu = celui qui utilise le plus de mémoire.
                if let Some(main) = pids.iter().max_by_key(|p| p.ws) {
                    if boosted.insert(main.pid) {
                        sys::set_high_priority(main.pid);
                    }
                }
            }
            let mins = started.elapsed().as_secs() / 60;
            set(|s| s.minutes = mins, emit);
            std::thread::sleep(Duration::from_secs(3));
        }
    }

    set(|s| {
        s.phase = "restoring".into();
        s.message = "Partie terminée : on remet tes applis…".into();
    }, emit);
    let relaunched = restore(&closed);
    let stopped = stop.load(Ordering::SeqCst);
    set(|s| {
        s.phase = "done".into();
        s.message = if detected {
            if relaunched >= closed.len() {
                "Partie terminée : tout est revenu comme avant.".into()
            } else {
                format!(
                    "Partie terminée : {relaunched} appli{} relancée{}. Les autres (mises à jour, Widgets…) repartent toutes seules quand Windows en a besoin.",
                    if relaunched > 1 { "s" } else { "" },
                    if relaunched > 1 { "s" } else { "" }
                )
            }
        } else if stopped {
            "Booster arrêté, tout est remis comme avant.".into()
        } else {
            format!("{} ne s'est pas ouvert à temps : les applis fermées ont été relancées.", game.name)
        };
    }, emit);
}
