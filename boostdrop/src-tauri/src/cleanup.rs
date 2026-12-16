//! Applis préinstallées inutiles et nettoyage du disque.

use crate::util;
use serde::Serialize;
use std::os::windows::fs::MetadataExt;
use std::path::{Path, PathBuf};

// ---------------------------------------------------------------- applis préinstallées

pub struct Bloat {
    pub pat: &'static str,
    pub label: &'static str,
    pub on: bool,
}

/// `*` = n'importe quelle suite. On garde Xbox, le Store, la Calculatrice, Photos.
pub const BLOAT: &[Bloat] = &[
    Bloat { pat: "king.com.*", label: "Jeux King (Candy Crush…)", on: true },
    Bloat { pat: "Microsoft.BingNews", label: "Actualités", on: true },
    Bloat { pat: "Microsoft.BingWeather", label: "Météo", on: true },
    Bloat { pat: "Microsoft.BingFinance", label: "Finance", on: true },
    Bloat { pat: "Microsoft.BingSports", label: "Sports", on: true },
    Bloat { pat: "Microsoft.GetHelp", label: "Obtenir de l'aide", on: true },
    Bloat { pat: "Microsoft.Getstarted", label: "Astuces", on: true },
    Bloat { pat: "Microsoft.MicrosoftOfficeHub", label: "Office (raccourci pub)", on: true },
    Bloat { pat: "Microsoft.MicrosoftSolitaireCollection", label: "Solitaire (avec pubs)", on: true },
    Bloat { pat: "Microsoft.People", label: "Contacts", on: true },
    Bloat { pat: "Microsoft.SkypeApp", label: "Skype", on: true },
    Bloat { pat: "Microsoft.WindowsFeedbackHub", label: "Hub de commentaires", on: true },
    Bloat { pat: "Microsoft.WindowsMaps", label: "Cartes", on: true },
    Bloat { pat: "Microsoft.ZuneVideo", label: "Films et TV", on: true },
    Bloat { pat: "Microsoft.MixedReality.Portal", label: "Portail de réalité mixte", on: true },
    Bloat { pat: "Microsoft.Microsoft3DViewer", label: "Visionneuse 3D", on: true },
    Bloat { pat: "Microsoft.Print3D", label: "Print 3D", on: true },
    Bloat { pat: "Microsoft.3DBuilder", label: "3D Builder", on: true },
    Bloat { pat: "Microsoft.549981C3F5F10", label: "Cortana", on: true },
    Bloat { pat: "Microsoft.OneConnect", label: "Forfaits mobiles", on: true },
    Bloat { pat: "Microsoft.Messaging", label: "Messages", on: true },
    Bloat { pat: "Microsoft.Wallet", label: "Portefeuille", on: true },
    Bloat { pat: "Microsoft.PowerAutomateDesktop", label: "Power Automate", on: true },
    Bloat { pat: "Microsoft.Windows.DevHome", label: "Dev Home", on: true },
    Bloat { pat: "Clipchamp.Clipchamp", label: "Clipchamp", on: true },
    Bloat { pat: "MicrosoftTeams", label: "Teams (perso)", on: true },
    Bloat { pat: "BytedancePte.Ltd.TikTok", label: "TikTok", on: true },
    Bloat { pat: "*Facebook*", label: "Facebook", on: true },
    Bloat { pat: "*Instagram*", label: "Instagram", on: true },
    Bloat { pat: "*Twitter*", label: "Twitter / X", on: true },
    Bloat { pat: "AmazonVideo.PrimeVideo", label: "Prime Video", on: true },
    Bloat { pat: "*Disney*", label: "Disney", on: true },
    Bloat { pat: "7EE7776C.LinkedInforWindows", label: "LinkedIn", on: true },
    Bloat { pat: "*Duolingo*", label: "Duolingo", on: true },
    Bloat { pat: "*Asphalt*", label: "Asphalt (jeu pub)", on: true },
    Bloat { pat: "*MarchofEmpires*", label: "March of Empires (jeu pub)", on: true },
    Bloat { pat: "*HiddenCity*", label: "Hidden City (jeu pub)", on: true },
    Bloat { pat: "*BubbleWitch*", label: "Bubble Witch (jeu pub)", on: true },
    // Utiles pour certains : proposées mais décochées.
    Bloat { pat: "Microsoft.YourPhone", label: "Mobile connecté", on: false },
    Bloat { pat: "Microsoft.OutlookForWindows", label: "Outlook (nouveau)", on: false },
    Bloat { pat: "Microsoft.windowscommunicationsapps", label: "Courrier et Calendrier", on: false },
    Bloat { pat: "Microsoft.Todos", label: "Microsoft To Do", on: false },
    Bloat { pat: "Microsoft.Copilot", label: "Copilot (appli)", on: false },
];

fn wild(pat: &str, s: &str) -> bool {
    let p = pat.to_lowercase();
    let s = s.to_lowercase();
    match (p.starts_with('*'), p.ends_with('*')) {
        (true, true) => s.contains(p.trim_matches('*')),
        (true, false) => s.ends_with(p.trim_start_matches('*')),
        (false, true) => s.starts_with(p.trim_end_matches('*')),
        _ => s == p,
    }
}

#[derive(Serialize, Clone, Debug)]
pub struct App {
    pub name: String,
    pub family: String,
    pub label: String,
    pub on: bool,
}

/// Les applis inutiles installées sur ce PC.
pub fn installed_bloat(appx_json: &serde_json::Value) -> Vec<App> {
    let list = match appx_json {
        serde_json::Value::Array(a) => a.clone(),
        serde_json::Value::Null => vec![],
        o => vec![o.clone()],
    };
    let mut out: Vec<App> = vec![];
    for a in list {
        let name = a["Name"].as_str().unwrap_or("").to_string();
        let fam = a["PackageFamilyName"].as_str().unwrap_or("").to_string();
        if name.is_empty() || a["NonRemovable"].as_bool() == Some(true) || a["IsFramework"].as_bool() == Some(true) {
            continue;
        }
        if let Some(b) = BLOAT.iter().find(|b| wild(b.pat, &name)) {
            if !out.iter().any(|x| x.name == name) {
                let label = if b.pat.contains('*') && b.label.starts_with("Jeux King") {
                    name.trim_start_matches("king.com.").to_string()
                } else {
                    b.label.to_string()
                };
                out.push(App { name, family: fam, label, on: b.on });
            }
        }
    }
    out
}

pub const APPX_SCRIPT: &str = "Get-AppxPackage | Select-Object Name, PackageFamilyName, NonRemovable, IsFramework | ConvertTo-Json -Compress";

pub fn remove_app(name: &str) -> Result<String, String> {
    let n = util::psq(name);
    util::ps(&format!(
        "$ErrorActionPreference='Continue'
$p = @(Get-AppxPackage -AllUsers -Name {n} -ErrorAction SilentlyContinue)
if ($p.Count -eq 0) {{ $p = @(Get-AppxPackage -Name {n}) }}
if ($p.Count -gt 0) {{ Write-Output $p[0].PackageFamilyName }}
foreach ($x in $p) {{ try {{ Remove-AppxPackage -Package $x.PackageFullName -AllUsers -ErrorAction Stop }} catch {{ Remove-AppxPackage -Package $x.PackageFullName -ErrorAction SilentlyContinue }} }}
Get-AppxProvisionedPackage -Online -ErrorAction SilentlyContinue | Where-Object {{ $_.DisplayName -eq {n} }} | ForEach-Object {{ Remove-AppxProvisionedPackage -Online -PackageName $_.PackageName -ErrorAction SilentlyContinue | Out-Null }}
if (@(Get-AppxPackage -Name {n}).Count -gt 0) {{ throw 'Windows refuse de la désinstaller' }}"
    ))
    .map(|o| o.lines().next().unwrap_or("").trim().to_string())
}

// ---------------------------------------------------------------- nettoyage du disque

#[derive(Clone, Debug)]
pub struct Target {
    pub id: &'static str,
    pub title: &'static str,
    pub detail: &'static str,
    pub paths: Vec<PathBuf>,
    pub min_age_h: u64,
    pub on: bool,
}

fn browser_caches() -> Vec<PathBuf> {
    let local = util::env_path("LOCALAPPDATA");
    let mut out = vec![];
    for base in [
        local.join(r"Google\Chrome\User Data"),
        local.join(r"Microsoft\Edge\User Data"),
        local.join(r"BraveSoftware\Brave-Browser\User Data"),
    ] {
        let Ok(rd) = std::fs::read_dir(&base) else { continue };
        for e in rd.flatten() {
            let n = e.file_name().to_string_lossy().to_string();
            if n == "Default" || n.starts_with("Profile ") {
                for sub in [r"Cache\Cache_Data", "Code Cache", "GPUCache"] {
                    out.push(e.path().join(sub));
                }
            }
        }
    }
    for base in [
        util::env_path("APPDATA").join(r"Opera Software\Opera Stable"),
        util::env_path("APPDATA").join(r"Opera Software\Opera GX Stable"),
        local.join(r"Opera Software\Opera Stable"),
        local.join(r"Opera Software\Opera GX Stable"),
    ] {
        out.push(base.join(r"Cache\Cache_Data"));
    }
    if let Ok(rd) = std::fs::read_dir(local.join(r"Mozilla\Firefox\Profiles")) {
        for e in rd.flatten() {
            out.push(e.path().join("cache2"));
        }
    }
    out.into_iter().filter(|p| p.exists()).collect()
}

pub const BROWSERS: &[&str] = &["chrome.exe", "msedge.exe", "brave.exe", "opera.exe", "firefox.exe"];

pub fn targets() -> Vec<Target> {
    let win = util::env_path("SystemRoot");
    let local = util::env_path("LOCALAPPDATA");
    let pd = util::env_path("ProgramData");
    vec![
        Target {
            id: "clean_temp",
            title: "Fichiers temporaires",
            detail: "Les fichiers que les programmes et Windows laissent traîner après usage.",
            paths: vec![local.join("Temp"), win.join("Temp")],
            min_age_h: 24,
            on: true,
        },
        Target {
            id: "clean_wu",
            title: "Restes des mises à jour Windows",
            detail: "Les fichiers de mises à jour déjà installées. Windows les retélécharge si besoin.",
            paths: vec![win.join(r"SoftwareDistribution\Download")],
            min_age_h: 0,
            on: true,
        },
        Target {
            id: "clean_do",
            title: "Cache de partage des mises à jour",
            detail: "Les morceaux de mises à jour gardés pour les envoyer à d'autres PC.",
            paths: vec![win.join(r"ServiceProfiles\NetworkService\AppData\Local\Microsoft\Windows\DeliveryOptimization\Cache")],
            min_age_h: 0,
            on: true,
        },
        Target {
            id: "clean_dumps",
            title: "Rapports de plantage",
            detail: "Les fichiers que Windows écrit quand un programme plante. Inutiles une fois le problème passé.",
            paths: vec![
                win.join("Minidump"),
                win.join("MEMORY.DMP"),
                win.join("LiveKernelReports"),
                local.join("CrashDumps"),
                pd.join(r"Microsoft\Windows\WER\ReportArchive"),
                pd.join(r"Microsoft\Windows\WER\ReportQueue"),
            ],
            min_age_h: 0,
            on: true,
        },
        Target {
            id: "clean_browsers",
            title: "Cache des navigateurs",
            detail: "Les images et pages gardées en mémoire par Chrome, Edge, Firefox, Opera, Brave. Les mots de passe, l'historique et les sessions ne sont pas touchés. Un navigateur ouvert est ignoré.",
            paths: browser_caches(),
            min_age_h: 0,
            on: true,
        },
        Target {
            id: "clean_thumbs",
            title: "Cache des miniatures",
            detail: "Les aperçus d'images de l'Explorateur. Windows les recrée tout seul.",
            paths: vec![local.join(r"Microsoft\Windows\Explorer")],
            min_age_h: 0,
            on: false,
        },
    ]
}

fn is_reparse(m: &std::fs::Metadata) -> bool {
    m.file_attributes() & 0x400 != 0
}

fn walk_size(p: &Path, depth: u32, min_age: std::time::Duration) -> u64 {
    let Ok(m) = std::fs::symlink_metadata(p) else { return 0 };
    if is_reparse(&m) {
        return 0;
    }
    if m.is_file() {
        let old = min_age.is_zero()
            || m.modified().ok().and_then(|t| t.elapsed().ok()).map(|e| e >= min_age).unwrap_or(false);
        return if old { m.len() } else { 0 };
    }
    if depth > 24 {
        return 0;
    }
    let Ok(rd) = std::fs::read_dir(p) else { return 0 };
    rd.flatten().map(|e| walk_size(&e.path(), depth + 1, min_age)).sum()
}

fn thumb_files(dir: &Path) -> Vec<PathBuf> {
    std::fs::read_dir(dir)
        .map(|rd| {
            rd.flatten()
                .map(|e| e.path())
                .filter(|p| p.file_name().map(|n| n.to_string_lossy().starts_with("thumbcache_")).unwrap_or(false))
                .collect()
        })
        .unwrap_or_default()
}

pub fn size_of(t: &Target) -> u64 {
    let age = std::time::Duration::from_secs(t.min_age_h * 3600);
    if t.id == "clean_thumbs" {
        return t.paths.iter().flat_map(|d| thumb_files(d)).map(|p| walk_size(&p, 0, age)).sum();
    }
    let mut seen = std::collections::HashSet::new();
    t.paths
        .iter()
        .filter(|p| seen.insert(p.to_string_lossy().to_lowercase()))
        .map(|p| walk_size(p, 0, age))
        .sum()
}

fn delete_tree(p: &Path, min_age: std::time::Duration, depth: u32, is_root: bool) -> u64 {
    let Ok(m) = std::fs::symlink_metadata(p) else { return 0 };
    if is_reparse(&m) {
        return 0;
    }
    let old_enough = |m: &std::fs::Metadata| {
        min_age.is_zero()
            || m.modified().ok().and_then(|t| t.elapsed().ok()).map(|e| e >= min_age).unwrap_or(false)
    };
    if m.is_file() {
        if !old_enough(&m) {
            return 0;
        }
        let len = m.len();
        if std::fs::remove_file(p).is_ok() {
            return len;
        }
        // fichier en lecture seule ?
        let mut perm = m.permissions();
        #[allow(clippy::permissions_set_readonly_false)]
        perm.set_readonly(false);
        let _ = std::fs::set_permissions(p, perm);
        return if std::fs::remove_file(p).is_ok() { len } else { 0 };
    }
    if depth > 24 {
        return 0;
    }
    let mut freed = 0;
    if let Ok(rd) = std::fs::read_dir(p) {
        for e in rd.flatten() {
            freed += delete_tree(&e.path(), min_age, depth + 1, false);
        }
    }
    if !is_root {
        let _ = std::fs::remove_dir(p); // seulement s'il est vide
    }
    freed
}

/// Nettoie une cible. Renvoie (octets libérés, remarque éventuelle).
pub fn clean(t: &Target) -> (u64, Option<String>) {
    let min_age = std::time::Duration::from_secs(t.min_age_h * 3600);
    match t.id {
        "clean_wu" => {
            let _ = util::run(&util::system32("net.exe"), &["stop", "wuauserv", "/y"]);
            let freed: u64 = t.paths.iter().map(|p| delete_tree(p, min_age, 0, true)).sum();
            let _ = util::run(&util::system32("net.exe"), &["start", "wuauserv"]);
            (freed, None)
        }
        "clean_do" => {
            let before = size_of(t);
            let _ = util::ps("Delete-DeliveryOptimizationCache -Force -ErrorAction SilentlyContinue");
            let after = size_of(t);
            (before.saturating_sub(after), None)
        }
        "clean_browsers" => {
            let running: Vec<String> = crate::sys::processes(false).into_iter().map(|p| p.name.to_lowercase()).collect();
            let skip = |p: &Path| {
                let s = p.to_string_lossy().to_lowercase();
                (s.contains(r"\google\chrome\") && running.contains(&"chrome.exe".to_string()))
                    || (s.contains(r"\microsoft\edge\") && running.contains(&"msedge.exe".to_string()))
                    || (s.contains("brave") && running.contains(&"brave.exe".to_string()))
                    || (s.contains("opera") && running.contains(&"opera.exe".to_string()))
                    || (s.contains("firefox") && running.contains(&"firefox.exe".to_string()))
            };
            let mut skipped = false;
            let mut freed = 0;
            for p in &t.paths {
                if skip(p) {
                    skipped = true;
                } else {
                    freed += delete_tree(p, min_age, 0, true);
                }
            }
            (freed, skipped.then(|| "Un navigateur était ouvert : son cache a été laissé.".to_string()))
        }
        "clean_thumbs" => {
            let freed = t.paths.iter().flat_map(|d| thumb_files(d)).map(|f| delete_tree(&f, min_age, 0, false)).sum();
            (freed, None)
        }
        _ => {
            let mut seen = std::collections::HashSet::new();
            let freed = t
                .paths
                .iter()
                .filter(|p| seen.insert(p.to_string_lossy().to_lowercase()))
                .map(|p| delete_tree(p, min_age, 0, p.is_dir()))
                .sum();
            (freed, None)
        }
    }
}

// ---------------------------------------------------------------- corbeille

pub fn recycle_bin_size() -> u64 {
    use windows_sys::Win32::UI::Shell::{SHQueryRecycleBinW, SHQUERYRBINFO};
    unsafe {
        let mut i: SHQUERYRBINFO = std::mem::zeroed();
        i.cbSize = std::mem::size_of::<SHQUERYRBINFO>() as u32;
        if SHQueryRecycleBinW(std::ptr::null(), &mut i) == 0 {
            i.i64Size as u64
        } else {
            0
        }
    }
}

pub fn empty_recycle_bin() -> u64 {
    use windows_sys::Win32::UI::Shell::{SHEmptyRecycleBinW, SHERB_NOCONFIRMATION, SHERB_NOPROGRESSUI, SHERB_NOSOUND};
    let size = recycle_bin_size();
    unsafe {
        SHEmptyRecycleBinW(std::ptr::null_mut(), std::ptr::null(), SHERB_NOCONFIRMATION | SHERB_NOPROGRESSUI | SHERB_NOSOUND);
    }
    size.saturating_sub(recycle_bin_size())
}
