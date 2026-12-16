#![windows_subsystem = "windows"] // pas de console noire derrière la fenêtre




use std::path::PathBuf;
use std::sync::Arc;
use std::sync::atomic::Ordering;
use std::time::Duration;

use eframe::egui;
use serde::{Deserialize, Serialize};
use wasapi::Direction;

use micduo::audio::{self, Config, DeviceInfo, Engine, Shared};
use micduo::procs::{self, AudioApp};

#[derive(Serialize, Deserialize, Clone)]
#[serde(default)]
struct Settings {
    mic_id: Option<String>,
    app_exe: Option<String>,
    out_id: Option<String>,
    mic_gain: f32,
    pal_gain: f32,
    autostart: bool,
}

impl Default for Settings {
    fn default() -> Self {
        Self { mic_id: None, app_exe: None, out_id: None, mic_gain: 1.0, pal_gain: 1.0, autostart: false }
    }
}

fn settings_path() -> PathBuf {
    std::env::current_exe()
        .ok()
        .and_then(|p| p.parent().map(|d| d.join("micduo.json")))
        .unwrap_or_else(|| PathBuf::from("micduo.json"))
}

fn load_settings() -> Settings {
    std::fs::read_to_string(settings_path())
        .ok()
        .and_then(|s| serde_json::from_str(&s).ok())
        .unwrap_or_default()
}

struct App {
    settings: Settings,
    mics: Vec<DeviceInfo>,
    outs: Vec<DeviceInfo>,
    apps: Vec<AudioApp>,
    shared: Arc<Shared>,
    engine: Option<Engine>,
    /// niveaux affichés (lissés)
    meters: [f32; 3],
}

impl App {
    fn new() -> Self {
        let settings = load_settings();
        let shared = Arc::new(Shared::default());
        shared.mic_gain.set(settings.mic_gain);
        shared.pal_gain.set(settings.pal_gain);
        let mut app = Self {
            settings,
            mics: Vec::new(),
            outs: Vec::new(),
            apps: Vec::new(),
            shared,
            engine: None,
            meters: [0.0; 3],
        };
        app.refresh();
        if app.settings.autostart && app.settings.out_id.is_some() {
            app.start();
        }
        app
    }

    fn refresh(&mut self) {
        self.mics = audio::list_devices(Direction::Capture).0;
        self.outs = audio::list_devices(Direction::Render).0;
        self.apps = procs::list_audio_apps();

        // Par défaut, on envoie vers le câble virtuel VB-Audio.
        let out_ok = self.settings.out_id.as_ref().is_some_and(|id| self.outs.iter().any(|d| &d.id == id));
        if !out_ok {
            self.settings.out_id = self
                .outs
                .iter()
                .find(|d| d.name.to_lowercase().starts_with("cable input"))
                .or_else(|| self.outs.iter().find(|d| d.name.to_lowercase().contains("cable")))
                .map(|d| d.id.clone());
        }
        // Garder l'appli choisie dans la liste même si elle est fermée.
        if let Some(exe) = &self.settings.app_exe
            && !self.apps.iter().any(|a| a.exe.eq_ignore_ascii_case(exe))
        {
            self.apps.push(AudioApp { exe: exe.clone(), active: false });
        }
    }

    fn save_settings(&self) {
        if let Ok(json) = serde_json::to_string_pretty(&self.settings) {
            let _ = std::fs::write(settings_path(), json);
        }
    }

    fn start(&mut self) {
        let Some(out_id) = self.settings.out_id.clone() else { return };
        self.engine = None; // arrête l'ancien d'abord
        self.engine = Some(Engine::start(
            Config { mic_id: self.settings.mic_id.clone(), app_exe: self.settings.app_exe.clone(), out_id },
            self.shared.clone(),
        ));
    }

    fn stop(&mut self) {
        self.engine = None;
        self.meters = [0.0; 3];
    }

    fn restart_if_running(&mut self) {
        if self.engine.is_some() {
            self.start();
        }
    }
}

/// Crête linéaire -> barre 0..1 sur une échelle de -60 à 0 dB.
fn meter_value(peak: f32) -> f32 {
    if peak <= 0.000_01 { 0.0 } else { (1.0 + 20.0 * peak.log10() / 60.0).clamp(0.0, 1.0) }
}

fn level_bar(ui: &mut egui::Ui, v: f32) {
    let color = if v > 0.95 {
        egui::Color32::from_rgb(220, 70, 60)
    } else if v > 0.8 {
        egui::Color32::from_rgb(230, 170, 50)
    } else {
        egui::Color32::from_rgb(70, 180, 110)
    };
    ui.add(egui::ProgressBar::new(v).desired_height(8.0).fill(color));
}

fn status_line(ui: &mut egui::Ui, text: &str) {
    if text.is_empty() {
        return;
    }
    let color = if text.starts_with("OK") {
        egui::Color32::from_rgb(90, 190, 120)
    } else if text.starts_with("Erreur") {
        egui::Color32::from_rgb(230, 90, 80)
    } else {
        ui.visuals().weak_text_color()
    };
    ui.label(egui::RichText::new(text).small().color(color));
}

fn device_label(list: &[DeviceInfo], id: &Option<String>, none: &str) -> String {
    match id {
        None => none.to_string(),
        Some(id) => list.iter().find(|d| &d.id == id).map(|d| d.name.clone()).unwrap_or_else(|| "(débranché)".into()),
    }
}

impl eframe::App for App {
    fn ui(&mut self, ui: &mut egui::Ui, _frame: &mut eframe::Frame) {
        let running = self.engine.is_some();
        let mut changed_device = false;
        let mut changed_settings = false;

        // Niveaux : on lit la crête accumulée par les threads, puis on la remet à zéro.
        let peaks = [&self.shared.mic_level, &self.shared.pal_level, &self.shared.out_level].map(|l| {
            let p = l.get();
            l.set(0.0);
            p
        });
        for (m, p) in self.meters.iter_mut().zip(peaks) {
            *m = meter_value(p).max(*m - 0.04);
        }

        egui::CentralPanel::default().show(ui, |ui| {
            ui.spacing_mut().item_spacing.y = 6.0;
            ui.heading("MicDuo");
            ui.label(egui::RichText::new("Ton micro + ton pote = un seul micro pour Discord").weak());
            ui.add_space(8.0);

            // --- Ton micro
            ui.group(|ui| {
                ui.set_width(ui.available_width());
                ui.strong("Ton micro");
                let label = device_label(&self.mics, &self.settings.mic_id, "Micro par défaut de Windows");
                egui::ComboBox::from_id_salt("mic").width(ui.available_width()).selected_text(label).show_ui(ui, |ui| {
                    changed_device |= ui.selectable_value(&mut self.settings.mic_id, None, "Micro par défaut de Windows").changed();
                    for d in &self.mics {
                        if d.name.to_lowercase().starts_with("cable output") {
                            continue; // sinon le micro s'écouterait lui-même
                        }
                        changed_device |= ui.selectable_value(&mut self.settings.mic_id, Some(d.id.clone()), &d.name).changed();
                    }
                });
                ui.horizontal(|ui| {
                    let mut muted = self.shared.mic_mute.load(Ordering::Relaxed);
                    if ui.checkbox(&mut muted, "Couper").changed() {
                        self.shared.mic_mute.store(muted, Ordering::Relaxed);
                    }
                    let r = ui.add(egui::Slider::new(&mut self.settings.mic_gain, 0.0..=2.0).text("volume").custom_formatter(|v, _| format!("{:.0} %", v * 100.0)));
                    if r.changed() {
                        self.shared.mic_gain.set(self.settings.mic_gain);
                        changed_settings = true;
                    }
                });
                level_bar(ui, self.meters[0]);
                if running {
                    status_line(ui, &self.shared.mic_status.lock().map(|s| s.clone()).unwrap_or_default());
                }
            });

            // --- L'appli du pote
            ui.group(|ui| {
                ui.set_width(ui.available_width());
                ui.horizontal(|ui| {
                    ui.strong("L'appli vocale de ton pote");
                    ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                        if ui.small_button("Actualiser").on_hover_text("Relister les applis qui font du son").clicked() {
                            self.refresh();
                        }
                    });
                });
                let label = self.settings.app_exe.clone().unwrap_or_else(|| "Choisis l'appli…".into());
                egui::ComboBox::from_id_salt("app").width(ui.available_width()).selected_text(label).show_ui(ui, |ui| {
                    changed_device |= ui.selectable_value(&mut self.settings.app_exe, None, "Aucune").changed();
                    for a in &self.apps {
                        let text = if a.active { format!("{}   (joue du son)", a.exe) } else { a.exe.clone() };
                        changed_device |= ui.selectable_value(&mut self.settings.app_exe, Some(a.exe.clone()), text).changed();
                    }
                });
                ui.horizontal(|ui| {
                    let mut muted = self.shared.pal_mute.load(Ordering::Relaxed);
                    if ui.checkbox(&mut muted, "Couper").changed() {
                        self.shared.pal_mute.store(muted, Ordering::Relaxed);
                    }
                    let r = ui.add(egui::Slider::new(&mut self.settings.pal_gain, 0.0..=2.0).text("volume").custom_formatter(|v, _| format!("{:.0} %", v * 100.0)));
                    if r.changed() {
                        self.shared.pal_gain.set(self.settings.pal_gain);
                        changed_settings = true;
                    }
                });
                level_bar(ui, self.meters[1]);
                if running {
                    status_line(ui, &self.shared.pal_status.lock().map(|s| s.clone()).unwrap_or_default());
                }
            });

            // --- Sortie
            ui.group(|ui| {
                ui.set_width(ui.available_width());
                ui.strong("Envoyer le mélange vers");
                let label = device_label(&self.outs, &self.settings.out_id, "Choisis une sortie…");
                egui::ComboBox::from_id_salt("out").width(ui.available_width()).selected_text(label).show_ui(ui, |ui| {
                    for d in &self.outs {
                        changed_device |= ui.selectable_value(&mut self.settings.out_id, Some(d.id.clone()), &d.name).changed();
                    }
                });
                level_bar(ui, self.meters[2]);
                if running {
                    status_line(ui, &self.shared.out_status.lock().map(|s| s.clone()).unwrap_or_default());
                }
            });

            ui.add_space(6.0);
            let (text, fill) = if running {
                ("Arrêter", egui::Color32::from_rgb(170, 60, 55))
            } else {
                ("Démarrer", egui::Color32::from_rgb(50, 130, 85))
            };
            let button = egui::Button::new(egui::RichText::new(text).size(18.0).color(egui::Color32::WHITE)).fill(fill);
            let can_start = self.settings.out_id.is_some();
            if ui.add_enabled(can_start || running, button.min_size(egui::vec2(ui.available_width(), 38.0))).clicked() {
                if running { self.stop() } else { self.start() }
            }
            changed_settings |= ui.checkbox(&mut self.settings.autostart, "Démarrer tout seul à l'ouverture").changed();

            ui.add_space(4.0);
            ui.separator();
            ui.label(
                egui::RichText::new(
                    "Dans Discord : Paramètres > Voix et vidéo > Périphérique d'entrée = \
                     « CABLE Output (VB-Audio Virtual Cable) ».",
                )
                .small()
                .weak(),
            );
        });

        if changed_device {
            self.restart_if_running();
        }
        if changed_device || changed_settings {
            self.save_settings();
        }
        if self.engine.is_some() {
            ui.ctx().request_repaint_after(Duration::from_millis(33));
        }
    }
}

fn main() -> eframe::Result {
    let options = eframe::NativeOptions {
        viewport: egui::ViewportBuilder::default()
            .with_title("MicDuo")
            .with_inner_size([440.0, 540.0])
            .with_min_inner_size([380.0, 500.0]),
        ..Default::default()
    };
    eframe::run_native("MicDuo", options, Box::new(|_cc| Ok(Box::new(App::new()))))
}
