//! Programmes qui se lancent au démarrage de Windows.
//! On les désactive comme le Gestionnaire des tâches (clé « StartupApproved ») :
//! rien n'est supprimé, et on peut les réactiver à l'identique.

use crate::reg::{self, Hive, RawVal};
use crate::util;
use serde::Serialize;

const APPROVED: &str = r"Software\Microsoft\Windows\CurrentVersion\Explorer\StartupApproved";

#[derive(Serialize, Clone, Debug)]
pub struct Entry {
    pub id: String,
    pub name: String,
    pub label: String,
    pub command: String,
    pub location: &'static str,
    pub enabled: bool,
    /// "inutile" (coché d'office) | "choix" (décoché) | "systeme" (jamais proposé)
    pub category: &'static str,
    #[serde(skip)]
    pub approved_hive: Hive,
    #[serde(skip)]
    pub approved_path: String,
}

struct Known {
    pat: &'static [&'static str],
    label: &'static str,
    cat: &'static str,
}

const KNOWN: &[Known] = &[
    // Système, pilotes, antivirus : on n'y touche jamais.
    Known { pat: &["securityhealth", "windowsdefender", "msmpeng"], label: "Sécurité Windows", cat: "systeme" },
    Known { pat: &["rtkaud", "rthdvcpl", "realtek", "nahimic", "waves", "maxxaudio", "dolby", "conexant", "smartaudio", "sound blaster", "a-volute"], label: "", cat: "systeme" },
    Known { pat: &["igfx", "hotkeyscmd", "persistence", "intel", "nvidia", "nvbackend", "amd", "radeon", "ati "], label: "", cat: "systeme" },
    Known { pat: &["synaptics", "syntp", "elantech", "etdctrl", "asus", "lenovo", "hp ", "hpsupport", "dell", "acer", "msi ", "bluetooth", "btvstack", "ctfmon", "touchpad", "wacom"], label: "", cat: "systeme" },
    Known { pat: &["avast", "avg", "norton", "mcafee", "kaspersky", "bitdefender", "eset", "malwarebytes", "avira", "sophos", "totalav", "panda"], label: "", cat: "systeme" },
    // Inutiles au démarrage : on les ouvre quand on en a besoin.
    Known { pat: &["onedrive"], label: "OneDrive", cat: "inutile" },
    Known { pat: &["microsoftedgeautolaunch", "msedge"], label: "Microsoft Edge", cat: "inutile" },
    Known { pat: &["googlechromeautolaunch", "chrome.exe"], label: "Google Chrome", cat: "inutile" },
    Known { pat: &["opera", "browser assistant"], label: "Opera", cat: "inutile" },
    Known { pat: &["brave"], label: "Brave", cat: "inutile" },
    Known { pat: &["teams"], label: "Microsoft Teams", cat: "inutile" },
    Known { pat: &["skype"], label: "Skype", cat: "inutile" },
    Known { pat: &["spotify"], label: "Spotify", cat: "inutile" },
    Known { pat: &["epicgameslauncher", "epic games"], label: "Epic Games Launcher", cat: "inutile" },
    Known { pat: &["eadm", "eadesktop", "ea desktop", "origin"], label: "EA app", cat: "inutile" },
    Known { pat: &["ubisoft", "upc.exe", "uplay"], label: "Ubisoft Connect", cat: "inutile" },
    Known { pat: &["galaxyclient", "gog galaxy"], label: "GOG Galaxy", cat: "inutile" },
    Known { pat: &["battle.net"], label: "Battle.net", cat: "inutile" },
    Known { pat: &["riotclient", "riot client"], label: "Riot Client", cat: "inutile" },
    Known { pat: &["overwolf"], label: "Overwolf", cat: "inutile" },
    Known { pat: &["adobe", "ccxprocess", "acrobat", "creative cloud"], label: "Adobe", cat: "inutile" },
    Known { pat: &["cortana"], label: "Cortana", cat: "inutile" },
    Known { pat: &["ituneshelper", "itunes"], label: "iTunes", cat: "inutile" },
    Known { pat: &["ccleaner"], label: "CCleaner", cat: "inutile" },
    Known { pat: &["utorrent", "bittorrent", "qbittorrent"], label: "Torrent", cat: "inutile" },
    Known { pat: &["cisco webex", "zoom"], label: "", cat: "inutile" },
    // À lui de choisir.
    Known { pat: &["discord"], label: "Discord", cat: "choix" },
    Known { pat: &["steam"], label: "Steam", cat: "choix" },
    Known { pat: &["razer", "synapse", "icue", "corsair", "logi", "steelseries", "armoury", "hyperx", "roccat", "rgb"], label: "", cat: "choix" },
    Known { pat: &["googledrive", "dropbox", "icloud", "mega"], label: "", cat: "choix" },
];

fn classify(name: &str, cmd: &str) -> (&'static str, String) {
    let hay = format!("{} {}", name.to_lowercase(), cmd.to_lowercase());
    for k in KNOWN {
        if k.pat.iter().any(|p| hay.contains(p)) {
            let label = if k.label.is_empty() { name.to_string() } else { k.label.to_string() };
            return (k.cat, label);
        }
    }
    ("choix", name.to_string())
}

fn is_enabled(v: &Option<RawVal>) -> bool {
    match v {
        Some(r) if !r.bytes.is_empty() => r.bytes[0] & 1 == 0,
        _ => true,
    }
}

pub fn list() -> Vec<Entry> {
    let mut out = vec![];
    let run = r"Software\Microsoft\Windows\CurrentVersion\Run";
    let sources: [(Hive, &str, bool, &str, &'static str, &str); 3] = [
        (Hive::HKCU, run, false, "Run", "Registre (utilisateur)", "hkcu"),
        (Hive::HKLM, run, false, "Run", "Registre (tous les comptes)", "hklm"),
        (Hive::HKLM, r"Software\WOW6432Node\Microsoft\Windows\CurrentVersion\Run", false, "Run32", "Registre (tous les comptes)", "hklm32"),
    ];
    for (hive, path, wow, appr, loc, code) in sources {
        for (name, cmd) in reg::values(hive, path, wow) {
            if name.is_empty() || cmd.trim().is_empty() {
                continue;
            }
            let ap = format!("{APPROVED}\\{appr}");
            let enabled = is_enabled(&reg::read(hive, &ap, &name));
            let (category, label) = classify(&name, &cmd);
            out.push(Entry {
                id: format!("{code}|{name}"),
                name,
                label,
                command: cmd,
                location: loc,
                enabled,
                category,
                approved_hive: hive,
                approved_path: ap,
            });
        }
    }
    let folders = [
        (Hive::HKCU, util::env_path("APPDATA").join(r"Microsoft\Windows\Start Menu\Programs\Startup"), "Dossier Démarrage", "fu"),
        (Hive::HKLM, util::env_path("ProgramData").join(r"Microsoft\Windows\Start Menu\Programs\StartUp"), "Dossier Démarrage (tous)", "fa"),
    ];
    for (hive, dir, loc, code) in folders {
        let Ok(rd) = std::fs::read_dir(&dir) else { continue };
        for e in rd.flatten() {
            let file = e.file_name().to_string_lossy().to_string();
            if file.eq_ignore_ascii_case("desktop.ini") {
                continue;
            }
            let ap = format!("{APPROVED}\\StartupFolder");
            let enabled = is_enabled(&reg::read(hive, &ap, &file));
            let stem = file.rsplit_once('.').map(|(a, _)| a.to_string()).unwrap_or(file.clone());
            let (category, label) = classify(&stem, &file);
            out.push(Entry {
                id: format!("{code}|{file}"),
                name: file,
                label,
                command: e.path().to_string_lossy().to_string(),
                location: loc,
                enabled,
                category,
                approved_hive: hive,
                approved_path: ap,
            });
        }
    }
    out
}

pub fn enabled_count() -> u32 {
    list().iter().filter(|e| e.enabled).count() as u32
}

pub fn find(id: &str) -> Option<Entry> {
    list().into_iter().find(|e| e.id == id)
}

/// Désactive un programme au démarrage. Renvoie la sauvegarde pour l'annuler.
pub fn disable(e: &Entry) -> Result<crate::tweaks::Backup, String> {
    let prev = reg::read(e.approved_hive, &e.approved_path, &e.name);
    let mut bytes = vec![3u8, 0, 0, 0];
    let ft = (util::now() + 11_644_473_600) * 10_000_000;
    bytes.extend_from_slice(&ft.to_le_bytes());
    reg::write(e.approved_hive, &e.approved_path, &e.name, &RawVal { vtype: 3, bytes })?;
    Ok(crate::tweaks::Backup::Reg { hive: e.approved_hive, path: e.approved_path.clone(), name: e.name.clone(), prev })
}
