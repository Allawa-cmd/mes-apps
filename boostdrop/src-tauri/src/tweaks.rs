//! Catalogue des réglages : ce que BoostDrop peut changer, comment le vérifier,
//! l'appliquer en gardant la valeur d'avant, et l'annuler.

use crate::reg::{self, Hive, RawVal, Want};
use crate::util;
use serde::{Deserialize, Serialize};

pub const FAM_JEU: &str = "jeu";
pub const FAM_FOND: &str = "fond";
pub const FAM_NET: &str = "nettoyage";
pub const FAM_PRIV: &str = "pistage";
pub const FAM_RESEAU: &str = "reseau";

pub struct RegSet {
    pub hive: Hive,
    pub path: &'static str,
    pub name: &'static str,
    pub want: Want,
}

pub struct SvcSet {
    pub name: &'static str,
    pub start: u32,
}

#[derive(Clone, Copy)]
pub struct Spi {
    pub get: u32,
    pub set: u32,
    pub want: bool,
    pub anim: bool,
}

#[derive(Clone, Copy, PartialEq)]
pub enum Special {
    None,
    PowerPlan,
    Mouse,
    Broadcast,
    NetPower,
}

#[derive(Clone, Copy, PartialEq)]
pub enum On {
    Yes,
    No,
    IfHdd,
}

pub struct Tweak {
    pub id: &'static str,
    pub family: &'static str,
    pub title: &'static str,
    pub detail: &'static str,
    pub on: On,
    pub reboot: bool,
    pub regs: &'static [RegSet],
    pub svcs: &'static [SvcSet],
    pub spis: &'static [Spi],
    pub special: Special,
    pub min_build: u32,
}

macro_rules! r {
    (HKCU, $p:expr, $n:expr, $v:expr) => {
        RegSet { hive: Hive::HKCU, path: $p, name: $n, want: $v }
    };
    (HKLM, $p:expr, $n:expr, $v:expr) => {
        RegSet { hive: Hive::HKLM, path: $p, name: $n, want: $v }
    };
}
use Want::{Dword as D, Sz as S};

const CDM: &str = r"Software\Microsoft\Windows\CurrentVersion\ContentDeliveryManager";
const ADV: &str = r"Software\Microsoft\Windows\CurrentVersion\Explorer\Advanced";
const GAMES: &str = r"SOFTWARE\Microsoft\Windows NT\CurrentVersion\Multimedia\SystemProfile\Tasks\Games";

// Constantes SystemParametersInfo
const SPI_GETANIMATION: u32 = 0x0048;
const SPI_SETANIMATION: u32 = 0x0049;
const SPI_SETMOUSE: u32 = 0x0004;

const fn spi(get: u32, want: bool) -> Spi {
    Spi { get, set: get + 1, want, anim: false }
}

pub static CATALOG: &[Tweak] = &[
    // ------------------------------------------------------------ Jeu
    Tweak {
        id: "power_plan",
        family: FAM_JEU,
        title: "Mode d'alimentation « BoostDrop Performances »",
        detail: "Le processeur reste à pleine puissance au lieu de ralentir pour économiser. Sur un portable : pleine puissance quand il est branché, mode normal sur batterie.",
        on: On::Yes, reboot: false, regs: &[], svcs: &[], spis: &[], special: Special::PowerPlan, min_build: 0,
    },
    Tweak {
        id: "game_mode",
        family: FAM_JEU,
        title: "Activer le Mode Jeu de Windows",
        detail: "Windows donne la priorité au jeu ouvert et évite de lancer des mises à jour pendant la partie.",
        on: On::Yes, reboot: false,
        regs: &[
            r!(HKCU, r"Software\Microsoft\GameBar", "AutoGameModeEnabled", D(1)),
            r!(HKCU, r"Software\Microsoft\GameBar", "AllowAutoGameMode", D(1)),
        ],
        svcs: &[], spis: &[], special: Special::None, min_build: 0,
    },
    Tweak {
        id: "game_dvr",
        family: FAM_JEU,
        title: "Couper l'enregistrement Xbox en arrière-plan",
        detail: "La Xbox Game Bar filme en permanence les dernières minutes de jeu au cas où. Ça coûte des FPS pour rien si on ne s'en sert pas.",
        on: On::Yes, reboot: true,
        regs: &[
            r!(HKCU, r"System\GameConfigStore", "GameDVR_Enabled", D(0)),
            r!(HKCU, r"Software\Microsoft\Windows\CurrentVersion\GameDVR", "AppCaptureEnabled", D(0)),
            r!(HKLM, r"SOFTWARE\Policies\Microsoft\Windows\GameDVR", "AllowGameDVR", D(0)),
        ],
        svcs: &[], spis: &[], special: Special::None, min_build: 0,
    },
    Tweak {
        id: "games_priority",
        family: FAM_JEU,
        title: "Donner la priorité aux jeux",
        detail: "Windows réserve moins de puissance aux tâches de fond et passe le jeu devant pour le processeur, la carte graphique et le disque.",
        on: On::Yes, reboot: true,
        regs: &[
            r!(HKLM, r"SOFTWARE\Microsoft\Windows NT\CurrentVersion\Multimedia\SystemProfile", "SystemResponsiveness", D(10)),
            r!(HKLM, GAMES, "GPU Priority", D(8)),
            r!(HKLM, GAMES, "Priority", D(6)),
            r!(HKLM, GAMES, "Scheduling Category", S("High")),
            r!(HKLM, GAMES, "SFIO Priority", S("High")),
        ],
        svcs: &[], spis: &[], special: Special::None, min_build: 0,
    },
    Tweak {
        id: "mouse_accel",
        family: FAM_JEU,
        title: "Souris sans accélération",
        detail: "Coupe la « précision du pointeur améliorée » : le viseur bouge toujours de la même distance pour le même geste. Indispensable dans les jeux de tir.",
        on: On::Yes, reboot: false,
        regs: &[
            r!(HKCU, r"Control Panel\Mouse", "MouseSpeed", S("0")),
            r!(HKCU, r"Control Panel\Mouse", "MouseThreshold1", S("0")),
            r!(HKCU, r"Control Panel\Mouse", "MouseThreshold2", S("0")),
        ],
        svcs: &[], spis: &[], special: Special::Mouse, min_build: 0,
    },
    Tweak {
        id: "visual_effects",
        family: FAM_JEU,
        title: "Alléger les effets visuels de Windows",
        detail: "Coupe les animations, la transparence et les ombres. On garde le lissage des polices et les miniatures des images : Windows reste propre, juste moins animé.",
        on: On::Yes, reboot: true,
        regs: &[
            r!(HKCU, r"Software\Microsoft\Windows\CurrentVersion\Explorer\VisualEffects", "VisualFXSetting", D(3)),
            r!(HKCU, ADV, "TaskbarAnimations", D(0)),
            r!(HKCU, ADV, "ListviewShadow", D(0)),
            r!(HKCU, r"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize", "EnableTransparency", D(0)),
            r!(HKCU, r"Software\Microsoft\Windows\DWM", "EnableAeroPeek", D(0)),
            r!(HKCU, r"Control Panel\Desktop", "MenuShowDelay", S("100")),
        ],
        svcs: &[],
        spis: &[
            Spi { get: SPI_GETANIMATION, set: SPI_SETANIMATION, want: false, anim: true },
            spi(0x1002, false), // animations des menus
            spi(0x1004, false), // listes déroulantes
            spi(0x1006, false), // défilement doux des listes
            spi(0x1012, false), // fondu des menus
            spi(0x1014, false), // fondu de sélection
            spi(0x1016, false), // animation des info-bulles
            spi(0x101A, false), // ombre du curseur
            spi(0x1024, false), // ombre des fenêtres
            spi(0x1042, false), // animations dans les fenêtres
        ],
        special: Special::Broadcast, min_build: 0,
    },
    Tweak {
        id: "background_apps",
        family: FAM_JEU,
        title: "Empêcher les applis du Store de tourner en fond",
        detail: "Météo, Actualités, Photos et les autres applis du Microsoft Store ne tournent plus en cachette. Les notifications de ces applis-là peuvent ne plus arriver.",
        on: On::Yes, reboot: false,
        regs: &[
            r!(HKCU, r"Software\Microsoft\Windows\CurrentVersion\BackgroundAccessApplications", "GlobalUserDisabled", D(1)),
            r!(HKCU, r"Software\Microsoft\Windows\CurrentVersion\Search", "BackgroundAppGlobalToggle", D(0)),
        ],
        svcs: &[], spis: &[], special: Special::None, min_build: 0,
    },
    // ------------------------------------------------------------ Démarrage et arrière-plan
    Tweak {
        id: "svc_useless",
        family: FAM_FOND,
        title: "Arrêter les services inutiles",
        detail: "Cartes hors connexion, Fax et Mode démo pour magasin : des services Windows qui tournent pour rien sur un PC de joueur.",
        on: On::Yes, reboot: false,
        regs: &[],
        svcs: &[SvcSet { name: "MapsBroker", start: 4 }, SvcSet { name: "Fax", start: 4 }, SvcSet { name: "RetailDemo", start: 4 }],
        spis: &[], special: Special::None, min_build: 0,
    },
    Tweak {
        id: "svc_sysmain",
        family: FAM_FOND,
        title: "Couper le préchargement des applis (SysMain)",
        detail: "SysMain précharge les applis en mémoire. Sur un disque dur, il fait souvent monter le disque à 100 % et provoque des ralentissements. Sur un SSD il ne sert presque à rien.",
        on: On::IfHdd, reboot: false,
        regs: &[], svcs: &[SvcSet { name: "SysMain", start: 4 }], spis: &[], special: Special::None, min_build: 0,
    },
    Tweak {
        id: "svc_search",
        family: FAM_FOND,
        title: "Couper l'indexation des fichiers (Windows Search)",
        detail: "Windows lit tout le disque en fond pour accélérer la recherche de fichiers. Sur un disque dur, ça le ralentit beaucoup. La recherche des applis dans le menu Démarrer marche toujours.",
        on: On::IfHdd, reboot: false,
        regs: &[], svcs: &[SvcSet { name: "WSearch", start: 4 }], spis: &[], special: Special::None, min_build: 0,
    },
    Tweak {
        id: "widgets",
        family: FAM_FOND,
        title: "Retirer les actus et la météo de la barre des tâches",
        detail: "Le module Actualités / Widgets tourne en permanence et utilise de la mémoire et Internet.",
        on: On::Yes, reboot: true,
        regs: &[
            r!(HKLM, r"SOFTWARE\Policies\Microsoft\Windows\Windows Feeds", "EnableFeeds", D(0)),
            r!(HKLM, r"SOFTWARE\Policies\Microsoft\Dsh", "AllowNewsAndInterests", D(0)),
        ],
        svcs: &[], spis: &[], special: Special::None, min_build: 0,
    },
    // ------------------------------------------------------------ Pistage et pubs
    Tweak {
        id: "telemetry",
        family: FAM_PRIV,
        title: "Réduire le pistage de Microsoft (télémétrie)",
        detail: "Windows envoie moins de données d'utilisation à Microsoft, et le service qui les collecte en fond est arrêté.",
        on: On::Yes, reboot: false,
        regs: &[r!(HKLM, r"SOFTWARE\Policies\Microsoft\Windows\DataCollection", "AllowTelemetry", D(0))],
        svcs: &[SvcSet { name: "DiagTrack", start: 4 }],
        spis: &[], special: Special::None, min_build: 0,
    },
    Tweak {
        id: "ads_id",
        family: FAM_PRIV,
        title: "Couper l'identifiant publicitaire",
        detail: "Les applis ne peuvent plus suivre ton pote pour lui montrer des pubs ciblées.",
        on: On::Yes, reboot: false,
        regs: &[
            r!(HKCU, r"Software\Microsoft\Windows\CurrentVersion\AdvertisingInfo", "Enabled", D(0)),
            r!(HKCU, r"Software\Microsoft\Windows\CurrentVersion\Privacy", "TailoredExperiencesWithDiagnosticDataEnabled", D(0)),
        ],
        svcs: &[], spis: &[], special: Special::None, min_build: 0,
    },
    Tweak {
        id: "suggestions",
        family: FAM_PRIV,
        title: "Couper les pubs et suggestions de Windows",
        detail: "Plus de pubs dans le menu Démarrer, plus d'astuces, et Windows arrête d'installer tout seul des jeux comme Candy Crush.",
        on: On::Yes, reboot: false,
        regs: &[
            r!(HKCU, CDM, "SystemPaneSuggestionsEnabled", D(0)),
            r!(HKCU, CDM, "SubscribedContent-338388Enabled", D(0)),
            r!(HKCU, CDM, "SubscribedContent-338389Enabled", D(0)),
            r!(HKCU, CDM, "SubscribedContent-353694Enabled", D(0)),
            r!(HKCU, CDM, "SubscribedContent-353696Enabled", D(0)),
            r!(HKCU, CDM, "SubscribedContent-310093Enabled", D(0)),
            r!(HKCU, CDM, "SoftLandingEnabled", D(0)),
            r!(HKCU, CDM, "SilentInstalledAppsEnabled", D(0)),
            r!(HKCU, CDM, "PreInstalledAppsEnabled", D(0)),
            r!(HKCU, CDM, "OemPreInstalledAppsEnabled", D(0)),
            r!(HKCU, ADV, "ShowSyncProviderNotifications", D(0)),
        ],
        svcs: &[], spis: &[], special: Special::None, min_build: 0,
    },
    Tweak {
        id: "web_search",
        family: FAM_PRIV,
        title: "Recherche du menu Démarrer sans Bing",
        detail: "Taper dans le menu Démarrer cherche seulement sur le PC, plus sur Internet : c'est plus rapide et ça n'envoie plus ce que tu tapes à Microsoft.",
        on: On::Yes, reboot: true,
        regs: &[
            r!(HKCU, r"Software\Policies\Microsoft\Windows\Explorer", "DisableSearchBoxSuggestions", D(1)),
            r!(HKCU, r"Software\Microsoft\Windows\CurrentVersion\Search", "BingSearchEnabled", D(0)),
        ],
        svcs: &[], spis: &[], special: Special::None, min_build: 0,
    },
    Tweak {
        id: "activity",
        family: FAM_PRIV,
        title: "Couper l'historique d'activité",
        detail: "Windows arrête d'enregistrer la liste des applis et fichiers ouverts pour l'envoyer à Microsoft.",
        on: On::Yes, reboot: false,
        regs: &[
            r!(HKLM, r"SOFTWARE\Policies\Microsoft\Windows\System", "PublishUserActivities", D(0)),
            r!(HKLM, r"SOFTWARE\Policies\Microsoft\Windows\System", "UploadUserActivities", D(0)),
        ],
        svcs: &[], spis: &[], special: Special::None, min_build: 0,
    },
    Tweak {
        id: "copilot",
        family: FAM_PRIV,
        title: "Désactiver Copilot",
        detail: "L'assistant de Microsoft ne se lance plus et disparaît de la barre des tâches.",
        on: On::Yes, reboot: true,
        regs: &[r!(HKCU, r"Software\Policies\Microsoft\Windows\WindowsCopilot", "TurnOffWindowsCopilot", D(1))],
        svcs: &[], spis: &[], special: Special::None, min_build: 22000,
    },
    // ------------------------------------------------------------ Réseau
    Tweak {
        id: "delivery_opt",
        family: FAM_RESEAU,
        title: "Couper le partage des mises à jour avec d'autres PC",
        detail: "Par défaut Windows envoie des morceaux de mises à jour à d'autres PC via ta connexion. Ça peut faire des pics de lag en ligne.",
        on: On::Yes, reboot: false,
        regs: &[r!(HKLM, r"SOFTWARE\Policies\Microsoft\Windows\DeliveryOptimization", "DODownloadMode", D(0))],
        svcs: &[], spis: &[], special: Special::None, min_build: 0,
    },
    Tweak {
        id: "net_power",
        family: FAM_RESEAU,
        title: "Empêcher Windows d'endormir la carte réseau",
        detail: "Windows peut couper la carte Wi-Fi / Ethernet pour économiser l'énergie, ce qui donne des micro-coupures. Le réglage prend effet au prochain redémarrage.",
        on: On::Yes, reboot: true, regs: &[], svcs: &[], spis: &[], special: Special::NetPower, min_build: 0,
    },
];

pub fn find(id: &str) -> Option<&'static Tweak> {
    CATALOG.iter().find(|t| t.id == id)
}

// ---------------------------------------------------------------- sauvegardes

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(tag = "t")]
pub enum Backup {
    Reg { hive: Hive, path: String, name: String, prev: Option<RawVal> },
    Service { name: String, prev_start: u32, prev_delayed: bool, was_running: bool },
    Spi { get: u32, set: u32, anim: bool, prev: u32 },
    Mouse,
    Broadcast,
    Power { prev: String, created: Option<String> },
    NetPower { adapters: Vec<String> },
}

// ---------------------------------------------------------------- services

const SVC_KEY: &str = r"SYSTEM\CurrentControlSet\Services";

pub fn svc_start(name: &str) -> Option<(u32, bool)> {
    let p = format!("{SVC_KEY}\\{name}");
    let start = reg::read_u32(Hive::HKLM, &p, "Start")?;
    let delayed = reg::read_u32(Hive::HKLM, &p, "DelayedAutostart").unwrap_or(0) == 1;
    Some((start, delayed))
}

fn svc_running(name: &str) -> bool {
    util::run(&util::system32("sc.exe"), &["query", name])
        .map(|o| o.contains("RUNNING") || o.contains(" 4 "))
        .unwrap_or(false)
}

fn svc_config(name: &str, start: u32, delayed: bool) -> Result<(), String> {
    let t = match (start, delayed) {
        (2, true) => "delayed-auto",
        (2, false) => "auto",
        (3, _) => "demand",
        (4, _) => "disabled",
        (0, _) => "boot",
        (1, _) => "system",
        _ => "demand",
    };
    util::run(&util::system32("sc.exe"), &["config", name, "start=", t]).map(|_| ())
}

// ---------------------------------------------------------------- SystemParametersInfo

#[repr(C)]
struct AnimationInfo {
    cb_size: u32,
    min_animate: i32,
}

fn spi_get(s: &Spi) -> Option<u32> {
    use windows_sys::Win32::UI::WindowsAndMessaging::SystemParametersInfoW;
    unsafe {
        if s.anim {
            let mut a = AnimationInfo { cb_size: 8, min_animate: 0 };
            (SystemParametersInfoW(s.get, 8, &mut a as *mut _ as *mut _, 0) != 0).then_some(a.min_animate as u32)
        } else {
            let mut v: i32 = 0;
            (SystemParametersInfoW(s.get, 0, &mut v as *mut _ as *mut _, 0) != 0).then_some((v != 0) as u32)
        }
    }
}

fn spi_set(set: u32, anim: bool, value: u32) -> bool {
    use windows_sys::Win32::UI::WindowsAndMessaging::{SystemParametersInfoW, SPIF_SENDCHANGE, SPIF_UPDATEINIFILE};
    unsafe {
        if anim {
            let mut a = AnimationInfo { cb_size: 8, min_animate: value as i32 };
            SystemParametersInfoW(set, 8, &mut a as *mut _ as *mut _, SPIF_UPDATEINIFILE | SPIF_SENDCHANGE) != 0
        } else {
            SystemParametersInfoW(set, 0, value as usize as *mut _, SPIF_UPDATEINIFILE | SPIF_SENDCHANGE) != 0
        }
    }
}

fn mouse_refresh() {
    use windows_sys::Win32::UI::WindowsAndMessaging::{SystemParametersInfoW, SPIF_SENDCHANGE};
    let rd = |n: &str| reg::read_string(Hive::HKCU, r"Control Panel\Mouse", n).and_then(|s| s.trim().parse::<i32>().ok()).unwrap_or(0);
    let mut v = [rd("MouseThreshold1"), rd("MouseThreshold2"), rd("MouseSpeed")];
    unsafe {
        SystemParametersInfoW(SPI_SETMOUSE, 0, v.as_mut_ptr() as *mut _, SPIF_SENDCHANGE);
    }
}

fn broadcast() {
    use windows_sys::Win32::UI::WindowsAndMessaging::{SendMessageTimeoutW, HWND_BROADCAST, SMTO_ABORTIFHUNG, WM_SETTINGCHANGE};
    for area in ["ImmersiveColorSet", "WindowMetrics", "Policy"] {
        let a = util::w(area);
        let mut res = 0usize;
        unsafe {
            SendMessageTimeoutW(HWND_BROADCAST, WM_SETTINGCHANGE, 0, a.as_ptr() as isize, SMTO_ABORTIFHUNG, 1500, &mut res);
        }
    }
}

// ---------------------------------------------------------------- mode d'alimentation

const BALANCED: &str = "381b4222-f694-41f0-9685-ff5bb260df2e";
const AC_SETTINGS: &[(&str, &str, &str)] = &[
    ("SUB_PROCESSOR", "PROCTHROTTLEMIN", "100"),
    ("SUB_PROCESSOR", "PROCTHROTTLEMAX", "100"),
    ("SUB_PROCESSOR", "PERFBOOSTMODE", "2"),
    ("SUB_PROCESSOR", "CPMINCORES", "100"),
    ("SUB_PCIEXPRESS", "ASPM", "0"),
    ("SUB_DISK", "DISKIDLE", "0"),
    // mise en veille sélective USB
    ("2a737441-1930-4402-8d77-b2bebba308a3", "48e6b7a6-50f5-4782-a5d4-53bb8f07e226", "0"),
    // économie d'énergie de la carte Wi-Fi
    ("19cac1b8-e3d5-475a-8b3d-c9da9b2f3e5b", "12bbebe6-58d6-4636-95bb-3217ef867c1a", "0"),
];

fn powercfg(args: &[&str]) -> Result<String, String> {
    util::run(&util::system32("powercfg.exe"), args)
}

pub fn active_scheme() -> Option<String> {
    util::find_guid(&powercfg(&["/getactivescheme"]).ok()?)
}

fn scheme_exists(g: &str) -> bool {
    powercfg(&["/list"]).map(|s| s.to_lowercase().contains(&g.to_lowercase())).unwrap_or(false)
}

fn apply_power() -> Result<Backup, String> {
    let prev = active_scheme().ok_or("Mode d'alimentation actuel introuvable")?;
    let saved = crate::state::get().power_guid;
    let mut created = None;
    let g = match saved.filter(|g| scheme_exists(g)) {
        Some(g) => g,
        None => {
            let out = powercfg(&["/duplicatescheme", BALANCED])?;
            let g = util::find_guid(&out).ok_or("Création du mode d'alimentation impossible")?;
            let _ = powercfg(&["/changename", &g, "BoostDrop Performances", "Pleine puissance sur secteur, normal sur batterie (créé par BoostDrop)"]);
            created = Some(g.clone());
            g
        }
    };
    for (sub, set, val) in AC_SETTINGS {
        let _ = powercfg(&["/setacvalueindex", &g, sub, set, val]);
    }
    powercfg(&["/setactive", &g])?;
    let gg = g.clone();
    crate::state::update(|s| s.power_guid = Some(gg));
    Ok(Backup::Power { prev, created })
}

pub fn power_done() -> bool {
    match (crate::state::get().power_guid, active_scheme()) {
        (Some(g), Some(a)) => g.eq_ignore_ascii_case(&a),
        _ => false,
    }
}

// ---------------------------------------------------------------- carte réseau

// Même réglage que la case « Autoriser l'ordinateur à éteindre ce périphérique » du
// Gestionnaire de périphériques (classe WMI MSPower_DeviceEnable, une instance par périphérique).
const NETPOWER_SCAN: &str = "$pm = @(Get-CimInstance -Namespace root/wmi -ClassName MSPower_DeviceEnable -ErrorAction SilentlyContinue); $hits = @(); Get-NetAdapter -Physical -ErrorAction SilentlyContinue | Where-Object { $_.Status -ne 'Disabled' -and $_.PnPDeviceID } | ForEach-Object { $id = [string]$_.PnPDeviceID; foreach ($p in $pm) { if ($p.Enable -and ([string]$p.InstanceName).StartsWith($id, [StringComparison]::OrdinalIgnoreCase)) { $hits += $p } } }; ";

pub fn netpower_pending() -> Option<u32> {
    let out = util::ps(&format!("{NETPOWER_SCAN}$hits.Count")).ok()?;
    out.trim().parse().ok()
}

fn apply_netpower() -> Result<Backup, String> {
    let out = util::ps(&format!(
        "{NETPOWER_SCAN}$r = @(); foreach ($p in $hits) {{ try {{ Set-CimInstance -InputObject $p -Property @{{Enable=$false}} -ErrorAction Stop; $r += $p.InstanceName }} catch {{}} }}; $r -join \"`n\""
    ))?;
    let adapters: Vec<String> = out.lines().map(|l| l.trim().to_string()).filter(|l| !l.is_empty()).collect();
    if adapters.is_empty() {
        return Err("Windows a refusé de changer le réglage d'économie d'énergie de la carte réseau.".into());
    }
    Ok(Backup::NetPower { adapters })
}

// ---------------------------------------------------------------- état, application, annulation

pub fn applies(t: &Tweak, build: u32) -> bool {
    if t.min_build > 0 && build < t.min_build {
        return false;
    }
    if !t.svcs.is_empty() && t.regs.is_empty() && t.svcs.iter().all(|s| svc_start(s.name).is_none()) {
        return false;
    }
    true
}

/// Vrai si le réglage est déjà en place (rien à faire).
pub fn is_done(t: &Tweak) -> bool {
    let regs_ok = t.regs.iter().all(|r| r.want.matches(&reg::read(r.hive, r.path, r.name)));
    let svcs_ok = t.svcs.iter().all(|s| svc_start(s.name).map(|(st, _)| st == s.start).unwrap_or(true));
    let spis_ok = t.spis.iter().all(|s| spi_get(s).map(|v| (v != 0) == s.want).unwrap_or(true));
    let special_ok = match t.special {
        Special::PowerPlan => power_done(),
        Special::NetPower => netpower_pending().map(|n| n == 0).unwrap_or(true),
        _ => true,
    };
    regs_ok && svcs_ok && spis_ok && special_ok
}

pub fn apply(t: &Tweak) -> Result<Vec<Backup>, String> {
    let mut done: Vec<Backup> = vec![];
    let res = (|| -> Result<(), String> {
        for r in t.regs {
            let prev = reg::read(r.hive, r.path, r.name);
            if r.want.matches(&prev) {
                continue;
            }
            reg::write(r.hive, r.path, r.name, &r.want.raw())?;
            done.push(Backup::Reg { hive: r.hive, path: r.path.into(), name: r.name.into(), prev });
        }
        for s in t.svcs {
            let Some((prev_start, prev_delayed)) = svc_start(s.name) else { continue };
            if prev_start == s.start {
                continue;
            }
            let was_running = svc_running(s.name);
            svc_config(s.name, s.start, false)?;
            done.push(Backup::Service { name: s.name.into(), prev_start, prev_delayed, was_running });
            if s.start == 4 && was_running {
                let _ = util::run(&util::system32("sc.exe"), &["stop", s.name]);
            }
        }
        for s in t.spis {
            let Some(prev) = spi_get(s) else { continue };
            if (prev != 0) == s.want {
                continue;
            }
            if spi_set(s.set, s.anim, s.want as u32) {
                done.push(Backup::Spi { get: s.get, set: s.set, anim: s.anim, prev });
            }
        }
        match t.special {
            Special::PowerPlan => done.push(apply_power()?),
            Special::NetPower => done.push(apply_netpower()?),
            Special::Mouse => {
                mouse_refresh();
                done.push(Backup::Mouse);
            }
            Special::Broadcast => {
                broadcast();
                done.push(Backup::Broadcast);
            }
            Special::None => {}
        }
        Ok(())
    })();
    match res {
        Ok(()) => Ok(done),
        Err(e) => {
            let _ = undo(&done);
            Err(e)
        }
    }
}

/// Remet tout comme avant, dans l'ordre inverse. Renvoie les erreurs éventuelles.
pub fn undo(backups: &[Backup]) -> Result<(), String> {
    let mut errors = vec![];
    for b in backups.iter().rev() {
        let r = match b {
            Backup::Reg { hive, path, name, prev } => reg::restore(*hive, path, name, prev),
            Backup::Service { name, prev_start, prev_delayed, was_running } => {
                let r = svc_config(name, *prev_start, *prev_delayed);
                if r.is_ok() && *was_running {
                    let _ = util::run(&util::system32("sc.exe"), &["start", name]);
                }
                r
            }
            Backup::Spi { set, anim, prev, .. } => {
                spi_set(*set, *anim, *prev);
                Ok(())
            }
            Backup::Mouse => {
                mouse_refresh();
                Ok(())
            }
            Backup::Broadcast => {
                broadcast();
                Ok(())
            }
            Backup::Power { prev, created } => {
                let r = powercfg(&["/setactive", prev]).map(|_| ());
                if r.is_ok() {
                    if let Some(g) = created {
                        let _ = powercfg(&["/delete", g]);
                        crate::state::update(|s| s.power_guid = None);
                    }
                }
                r
            }
            Backup::NetPower { adapters } => {
                let names = adapters.iter().map(|a| util::psq(a)).collect::<Vec<_>>().join(",");
                util::ps(&format!(
                    "$names = @({names}); Get-CimInstance -Namespace root/wmi -ClassName MSPower_DeviceEnable -ErrorAction Stop | Where-Object {{ $names -contains $_.InstanceName }} | ForEach-Object {{ Set-CimInstance -InputObject $_ -Property @{{Enable=$true}} -ErrorAction Stop }}"
                ))
                .map(|_| ())
            }
        };
        if let Err(e) = r {
            errors.push(e);
        }
    }
    if errors.is_empty() {
        Ok(())
    } else {
        Err(errors.join(" · "))
    }
}
