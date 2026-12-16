pub mod core;
pub mod names;
pub mod state;

use crate::core::App;
use serde_json::Value;
use std::sync::Arc;
use tauri::{Emitter, Manager, State};

type AppState<'a> = State<'a, Arc<App>>;

fn err(e: impl std::fmt::Display) -> String {
    e.to_string()
}

#[tauri::command]
fn snapshot(app: AppState) -> Value {
    let mut v = app.snapshot();
    v["code"] = app.my_code().map(Value::String).unwrap_or(Value::Null);
    v
}

#[tauri::command]
async fn add_paths(app: AppState<'_>, paths: Vec<String>) -> Result<usize, String> {
    Ok(app.add_paths(&paths))
}

#[tauri::command]
async fn remove_item(app: AppState<'_>, id: String) -> Result<(), String> {
    app.remove_item(&id);
    Ok(())
}

#[tauri::command]
async fn edit_item(app: AppState<'_>, id: String, fields: Value) -> Result<(), String> {
    app.edit_item(&id, &fields);
    Ok(())
}

#[tauri::command]
async fn add_friend(app: AppState<'_>, code: String) -> Result<String, String> {
    let app = app.inner().clone();
    app.add_friend(&code).await.map_err(err)
}

#[tauri::command]
fn remove_friend(app: AppState, id: String) {
    app.remove_friend(&id)
}

#[tauri::command]
fn new_code(app: AppState) {
    app.new_code()
}

#[tauri::command]
fn refresh(app: AppState) {
    app.refresh()
}

#[tauri::command]
fn download(app: AppState, friend: String, ids: Vec<String>) -> usize {
    app.queue_download(&friend, &ids)
}

#[tauri::command]
fn download_action(app: AppState, id: String, action: String) {
    app.set_download_state(&id, &action)
}

#[tauri::command]
async fn play(app: AppState<'_>, id: String) -> Result<(), String> {
    app.play(&id).map_err(err)
}

#[tauri::command]
fn mark_watched(app: AppState, id: String, watched: bool) {
    app.mark_watched(&id, watched)
}

#[tauri::command]
async fn set_settings(app: AppState<'_>, name: Option<String>, download_dir: Option<String>) -> Result<(), String> {
    app.set_settings(name, download_dir);
    Ok(())
}

/// Fenêtre Windows pour choisir des vidéos (files = true) ou un dossier.
#[tauri::command]
async fn pick(window: tauri::Window, files: bool) -> Vec<String> {
    use tauri_plugin_dialog::DialogExt;
    let d = window.dialog().file().set_parent(&window);
    let res = tauri::async_runtime::spawn_blocking(move || {
        if files {
            d.add_filter("Vidéos", names::VIDEO_EXT)
                .set_title("Choisis tes vidéos")
                .blocking_pick_files()
                .unwrap_or_default()
        } else {
            d.set_title("Choisis un dossier").blocking_pick_folder().into_iter().collect()
        }
    })
    .await
    .unwrap_or_default();
    res.into_iter()
        .filter_map(|p| p.into_path().ok())
        .map(|p| p.to_string_lossy().into_owned())
        .collect()
}

#[tauri::command]
fn show_in_folder(path: String) {
    let mut cmd = std::process::Command::new("explorer");
    cmd.arg(format!("/select,{path}"));
    let _ = cmd.spawn();
}

#[tauri::command]
fn open_folder(path: String) {
    let _ = std::fs::create_dir_all(&path);
    let _ = std::process::Command::new("explorer").arg(&path).spawn();
}

pub fn run() {
    tauri::Builder::default()
        .plugin(tauri_plugin_dialog::init())
        .setup(|tapp| {
            let handle = tapp.handle().clone();
            let data_dir = tapp.path().app_data_dir()?;
            std::fs::create_dir_all(&data_dir)?;
            let videos = tapp
                .path()
                .video_dir()
                .unwrap_or_else(|_| data_dir.clone())
                .join("CinéDuo");
            let mpv = tapp
                .path()
                .resource_dir()
                .map(|d| d.join("mpv").join("mpv.exe"))
                .ok()
                .filter(|p| p.exists())
                .unwrap_or_else(|| std::path::PathBuf::from(concat!(env!("CARGO_MANIFEST_DIR"), "/mpv/mpv.exe")));
            let emit_handle = handle.clone();
            let app = App::new(
                data_dir,
                videos,
                mpv,
                Arc::new(move |ev: &str, v: Value| {
                    let _ = emit_handle.emit(ev, v);
                }),
            );
            tapp.manage(app.clone());
            tauri::async_runtime::spawn(async move {
                if let Err(e) = app.start().await {
                    app.emit("net-error", Value::String(format!("{e:#}")));
                }
            });
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            snapshot,
            add_paths,
            remove_item,
            edit_item,
            add_friend,
            remove_friend,
            new_code,
            refresh,
            download,
            download_action,
            play,
            mark_watched,
            set_settings,
            pick,
            show_in_folder,
            open_folder
        ])
        .run(tauri::generate_context!())
        .expect("erreur au lancement de CinéDuo");
}
