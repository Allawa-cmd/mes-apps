pub mod analysis;
pub mod booster;
pub mod cleanup;
pub mod games;
pub mod hardware;
pub mod reg;
pub mod startup;
pub mod state;
pub mod sys;
pub mod tools;
pub mod tweaks;
pub mod util;

use serde::Serialize;
use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use tauri::{AppHandle, Emitter};

/// Numéro de build de Windows (19045 = Windows 10 22H2, 22000+ = Windows 11).
pub fn sys_build() -> u32 {
    reg::read_string(reg::Hive::HKLM, r"SOFTWARE\Microsoft\Windows NT\CurrentVersion", "CurrentBuildNumber")
        .and_then(|s| s.trim().parse().ok())
        .unwrap_or(0)
}

static HW: Mutex<Option<hardware::Hardware>> = Mutex::new(None);

fn hardware_cached() -> Option<hardware::Hardware> {
    if let Some(h) = HW.lock().unwrap().clone() {
        return Some(h);
    }
    let h = hardware::detect().ok()?;
    *HW.lock().unwrap() = Some(h.clone());
    Some(h)
}

struct Flags {
    after_reboot: bool,
}

async fn blocking<T: Send + 'static>(f: impl FnOnce() -> T + Send + 'static) -> T {
    tauri::async_runtime::spawn_blocking(f).await.expect("tâche interrompue")
}

// ---------------------------------------------------------------- commandes

#[derive(Serialize)]
struct AppInfo {
    version: &'static str,
    elevated: bool,
    after_reboot: bool,
    build: u32,
    on_ac: bool,
    has_battery: bool,
    last_score: Option<u32>,
    last_analysis: Option<u64>,
    awaiting_reboot: bool,
    optimized_at: Option<u64>,
}

#[tauri::command]
fn app_info(flags: tauri::State<Flags>) -> AppInfo {
    let s = state::get();
    let (on_ac, has_battery) = sys::power_status();
    AppInfo {
        version: env!("CARGO_PKG_VERSION"),
        elevated: util::is_elevated(),
        after_reboot: flags.after_reboot,
        build: sys_build(),
        on_ac,
        has_battery,
        last_score: s.last_score,
        last_analysis: s.last_analysis,
        awaiting_reboot: s.awaiting_reboot,
        optimized_at: s.optimized_at,
    }
}

#[tauri::command]
async fn live() -> sys::Live {
    blocking(sys::live).await
}

#[tauri::command]
async fn analyze(app: AppHandle) -> Result<analysis::Analysis, String> {
    blocking(move || {
        let a = analysis::analyze(&|msg, pct| {
            let _ = app.emit("analyze-progress", (msg, pct));
        })?;
        *HW.lock().unwrap() = Some(a.hardware.clone());
        Ok(a)
    })
    .await
}

#[tauri::command]
async fn restore_point() -> Result<(), String> {
    blocking(tools::restore_point).await
}

#[tauri::command]
async fn apply(app: AppHandle, ids: Vec<String>, titles: HashMap<String, String>) -> analysis::ApplyReport {
    blocking(move || {
        analysis::apply(&ids, &titles, &|msg, pct| {
            let _ = app.emit("apply-progress", (msg, pct));
        })
    })
    .await
}

#[tauri::command]
fn restart_now() -> Result<(), String> {
    tools::restart_now()
}

#[tauri::command]
fn comparison() -> analysis::Comparison {
    analysis::comparison()
}

#[tauri::command]
async fn measure_after_reboot(app: AppHandle) -> analysis::Comparison {
    blocking(move || {
        analysis::measure_after_reboot(&|msg, pct| {
            let _ = app.emit("measure-progress", (msg, pct));
        })
    })
    .await
}

#[tauri::command]
fn history() -> Vec<state::Entry> {
    let mut h = state::history();
    h.sort_by(|a, b| b.id.cmp(&a.id));
    h
}

#[tauri::command]
async fn undo(id: u64) -> Result<(), String> {
    blocking(move || analysis::undo_entry(id)).await
}

#[tauri::command]
async fn undo_all() -> analysis::UndoReport {
    blocking(analysis::undo_all).await
}

#[derive(Serialize)]
struct Health {
    hardware: hardware::Hardware,
    findings: Vec<hardware::Finding>,
    price_note: &'static str,
    ram_pct: f64,
}

#[tauri::command]
async fn health() -> Result<Health, String> {
    blocking(|| {
        let h = hardware::detect()?;
        *HW.lock().unwrap() = Some(h.clone());
        let m = sys::memory();
        let ram_pct = if m.total > 0 { (m.total - m.avail) as f64 * 100.0 / m.total as f64 } else { 0.0 };
        Ok(Health { findings: hardware::findings(&h, ram_pct), hardware: h, price_note: hardware::PRICE_NOTE, ram_pct })
    })
    .await
}

#[tauri::command]
fn open_url(url: String) -> Result<(), String> {
    let ok = url.starts_with("https://") || url.starts_with("ms-windows-store://");
    if !ok {
        return Err("Adresse refusée".into());
    }
    util::open_target(&url)
}

#[tauri::command]
fn open_restore() -> Result<(), String> {
    tools::open_restore_ui()
}

#[tauri::command]
async fn games() -> Vec<games::Game> {
    blocking(games::list).await
}

#[tauri::command]
async fn add_game(app: AppHandle) -> Result<Option<games::Game>, String> {
    use tauri_plugin_dialog::DialogExt;
    let picked = blocking(move || app.dialog().file().set_title("Choisis le programme du jeu (.exe)").add_filter("Jeu", &["exe"]).blocking_pick_file()).await;
    let Some(p) = picked else { return Ok(None) };
    let path = p.into_path().map_err(|e| e.to_string())?.to_string_lossy().to_string();
    let g = games::manual_from_exe(&path);
    let g2 = g.clone();
    state::update(|s| {
        s.hidden_games.retain(|x| x != &g2.id);
        if !s.manual_games.iter().any(|x| x.id == g2.id) {
            s.manual_games.push(g2);
        }
    });
    Ok(Some(g))
}

#[tauri::command]
fn hide_game(id: String) {
    state::update(|s| {
        s.manual_games.retain(|g| g.id != id);
        if !s.hidden_games.contains(&id) {
            s.hidden_games.push(id);
        }
    });
}

#[tauri::command]
async fn boost_rules() -> Vec<booster::RuleView> {
    blocking(booster::rules).await
}

#[tauri::command]
fn set_boost_rule(key: String, close: bool) {
    booster::set_rule(&key, close)
}

#[tauri::command]
fn boost_start(app: AppHandle, game: games::Game) -> Result<(), String> {
    let emit: Arc<dyn Fn(booster::Status) + Send + Sync> = Arc::new(move |s| {
        let _ = app.emit("boost", s);
    });
    booster::start(game, emit)
}

#[tauri::command]
fn boost_stop() {
    booster::stop()
}

#[tauri::command]
fn boost_status() -> Option<booster::Status> {
    booster::status()
}

#[tauri::command]
async fn game_tips(name: String) -> games::Tips {
    blocking(move || {
        let hw = hardware_cached().unwrap_or_default();
        let gpu = hw.main_gpu().map(|g| g.name.clone()).unwrap_or_default();
        games::tips(&name, &gpu, hw.gpu_class())
    })
    .await
}

#[tauri::command]
async fn tool_repair(app: AppHandle) -> tools::ToolReport {
    blocking(move || {
        tools::repair(&|step, pct, line| {
            let _ = app.emit("tool-progress", (step, pct, line));
        })
    })
    .await
}

#[tauri::command]
async fn tool_disk(app: AppHandle) -> tools::ToolReport {
    blocking(move || {
        tools::optimize_disk(&|step, pct, line| {
            let _ = app.emit("tool-progress", (step, pct, line));
        })
    })
    .await
}

#[tauri::command]
async fn maintenance_status() -> tools::Maintenance {
    blocking(tools::maintenance_status).await
}

#[tauri::command]
async fn maintenance_set(on: bool) -> Result<tools::Maintenance, String> {
    blocking(move || tools::maintenance_set(on)).await
}

#[tauri::command]
async fn startup_news() -> Vec<String> {
    blocking(analysis::startup_news).await
}

// ---------------------------------------------------------------- démarrage de l'app

const MUTEX_NAME: &str = "Local\\BoostDrop-fr.boostdrop.app";

/// Si BoostDrop est déjà ouvert, on ramène sa fenêtre devant au lieu d'en ouvrir une 2e.
fn already_running() -> bool {
    use windows_sys::Win32::Foundation::{GetLastError, ERROR_ACCESS_DENIED};
    use windows_sys::Win32::System::Threading::{OpenMutexW, SYNCHRONIZATION_SYNCHRONIZE};
    let h = unsafe { OpenMutexW(SYNCHRONIZATION_SYNCHRONIZE, 0, util::w(MUTEX_NAME).as_ptr()) };
    let exists = !h.is_null() || unsafe { GetLastError() } == ERROR_ACCESS_DENIED;
    if exists {
        focus_existing();
    }
    exists
}

fn focus_existing() {
    use windows_sys::Win32::Foundation::{HWND, LPARAM};
    use windows_sys::Win32::UI::WindowsAndMessaging::{EnumWindows, GetWindowThreadProcessId, IsWindowVisible, SetForegroundWindow, ShowWindow, SW_RESTORE};
    let me = std::process::id();
    let pids: std::collections::HashSet<u32> = sys::processes(false)
        .into_iter()
        .filter(|p| p.pid != me && p.name.eq_ignore_ascii_case("boostdrop.exe"))
        .map(|p| p.pid)
        .collect();
    unsafe extern "system" fn cb(hwnd: HWND, lp: LPARAM) -> i32 {
        let set = &*(lp as *const std::collections::HashSet<u32>);
        let mut pid = 0u32;
        GetWindowThreadProcessId(hwnd, &mut pid);
        if set.contains(&pid) && IsWindowVisible(hwnd) != 0 {
            ShowWindow(hwnd, SW_RESTORE);
            SetForegroundWindow(hwnd);
            return 0;
        }
        1
    }
    unsafe {
        EnumWindows(Some(cb), &pids as *const _ as LPARAM);
    }
}

pub fn run() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let has = |a: &str| args.iter().any(|x| x == a);

    // Entretien hebdomadaire lancé par la tâche planifiée : pas de fenêtre.
    if has("--maintenance") {
        tools::run_maintenance();
        return;
    }

    if !has("--no-elevate") && !util::is_elevated() {
        if already_running() {
            return;
        }
        let pass = args.iter().map(|a| format!("\"{a}\"")).collect::<Vec<_>>().join(" ");
        if !util::relaunch_elevated(&pass) {
            util::message_box(
                "BoostDrop a besoin des droits administrateur pour optimiser le PC.\n\nRelance-le et clique sur « Oui » quand Windows te le demande.",
                "BoostDrop",
            );
        }
        return;
    }

    // Une seule fenêtre à la fois.
    use windows_sys::Win32::Foundation::{GetLastError, ERROR_ALREADY_EXISTS};
    use windows_sys::Win32::System::Threading::CreateMutexW;
    let _mutex = unsafe { CreateMutexW(std::ptr::null(), 0, util::w(MUTEX_NAME).as_ptr()) };
    if unsafe { GetLastError() } == ERROR_ALREADY_EXISTS {
        focus_existing();
        return;
    }

    tauri::Builder::default()
        .plugin(tauri_plugin_dialog::init())
        .manage(Flags { after_reboot: has("--after-reboot") })
        .invoke_handler(tauri::generate_handler![
            app_info,
            live,
            analyze,
            restore_point,
            apply,
            restart_now,
            comparison,
            measure_after_reboot,
            history,
            undo,
            undo_all,
            health,
            open_url,
            open_restore,
            games,
            add_game,
            hide_game,
            boost_rules,
            set_boost_rule,
            boost_start,
            boost_stop,
            boost_status,
            game_tips,
            tool_repair,
            tool_disk,
            maintenance_status,
            maintenance_set,
            startup_news,
        ])
        .run(tauri::generate_context!())
        .expect("BoostDrop n'a pas pu démarrer");
}
