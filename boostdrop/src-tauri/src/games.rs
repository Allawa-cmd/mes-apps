//! Trouve les jeux installés (Steam, Epic, Riot, Roblox, Minecraft, Ubisoft, GOG, ajout manuel)
//! et donne les conseils de réglages graphiques par jeu.

use crate::reg::{self, Hive};
use crate::util;
use serde::{Deserialize, Serialize};
use std::path::{Path, PathBuf};

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(default)]
pub struct Game {
    pub id: String,
    pub name: String,
    pub launcher: String,
    /// Dossier du jeu : tout programme lancé depuis ce dossier compte comme « le jeu ».
    pub dir: Option<String>,
    /// Noms de programmes du jeu (en minuscules) quand le dossier ne suffit pas.
    pub procs: Vec<String>,
    /// Adresse (steam://…, https://…) ou chemin d'un .exe.
    pub launch: String,
    pub args: String,
    /// Clé des règles du Booster à ne pas fermer pour ce jeu (ex. "steam").
    pub keep: Vec<String>,
    /// Le jeu se lance depuis le navigateur (Roblox) : on ferme le navigateur seulement une fois le jeu ouvert.
    pub browser_launch: bool,
    pub icon: Option<String>,
    #[serde(skip_deserializing)]
    pub exe_for_icon: Option<String>,
}

fn data_url(path: &Path) -> Option<String> {
    let bytes = std::fs::read(path).ok()?;
    if bytes.len() > 400_000 {
        return None;
    }
    let mime = if path.extension().map(|e| e.eq_ignore_ascii_case("png")).unwrap_or(false) { "image/png" } else { "image/jpeg" };
    Some(format!("data:{mime};base64,{}", util::base64_pub(&bytes)))
}

// ---------------------------------------------------------------- Steam

fn vdf_values(text: &str, key: &str) -> Vec<String> {
    let needle = format!("\"{key}\"");
    text.lines()
        .filter_map(|l| {
            let l = l.trim();
            let rest = l.strip_prefix(&needle)?.trim();
            let v = rest.trim_matches('"');
            Some(v.replace("\\\\", "\\"))
        })
        .collect()
}

fn steam() -> Vec<Game> {
    let Some(root) = reg::read_string(Hive::HKCU, r"Software\Valve\Steam", "SteamPath") else { return vec![] };
    let root = PathBuf::from(root.replace('/', "\\"));
    let mut libs = vec![root.clone()];
    if let Ok(t) = std::fs::read_to_string(root.join(r"steamapps\libraryfolders.vdf")) {
        for p in vdf_values(&t, "path") {
            let p = PathBuf::from(p);
            if !libs.iter().any(|x| x.to_string_lossy().eq_ignore_ascii_case(&p.to_string_lossy())) {
                libs.push(p);
            }
        }
    }
    let skip = ["redistributable", "proton", "runtime", "dedicated server", "sdk", "steamworks", "steamvr", "wallpaper engine", "benchmark", "soundtrack"];
    let mut out = vec![];
    for lib in libs {
        let apps = lib.join("steamapps");
        let Ok(rd) = std::fs::read_dir(&apps) else { continue };
        for e in rd.flatten() {
            let f = e.file_name().to_string_lossy().to_string();
            if !f.starts_with("appmanifest_") {
                continue;
            }
            let Ok(t) = std::fs::read_to_string(e.path()) else { continue };
            let (Some(appid), Some(name), Some(dir)) = (
                vdf_values(&t, "appid").into_iter().next(),
                vdf_values(&t, "name").into_iter().next(),
                vdf_values(&t, "installdir").into_iter().next(),
            ) else {
                continue;
            };
            if appid == "228980" || skip.iter().any(|s| name.to_lowercase().contains(s)) {
                continue;
            }
            let icon = steam_icon(&root, &appid);
            out.push(Game {
                id: format!("steam:{appid}"),
                name,
                launcher: "Steam".into(),
                dir: Some(apps.join("common").join(dir).to_string_lossy().to_string()),
                launch: format!("steam://rungameid/{appid}"),
                keep: vec!["steam".into()],
                icon,
                ..Default::default()
            });
        }
    }
    out
}

fn steam_icon(root: &Path, appid: &str) -> Option<String> {
    let cache = root.join(r"appcache\librarycache");
    let d = cache.join(appid);
    if let Ok(rd) = std::fs::read_dir(&d) {
        for e in rd.flatten() {
            let p = e.path();
            let stem = p.file_stem().map(|s| s.to_string_lossy().to_string()).unwrap_or_default();
            if stem.len() == 40 && stem.chars().all(|c| c.is_ascii_hexdigit()) {
                if let Some(u) = data_url(&p) {
                    return Some(u);
                }
            }
        }
    }
    data_url(&cache.join(format!("{appid}_icon.jpg")))
}

// ---------------------------------------------------------------- Epic

fn epic() -> Vec<Game> {
    let dir = util::env_path("ProgramData").join(r"Epic\EpicGamesLauncher\Data\Manifests");
    let Ok(rd) = std::fs::read_dir(dir) else { return vec![] };
    let mut out = vec![];
    for e in rd.flatten() {
        if !e.file_name().to_string_lossy().ends_with(".item") {
            continue;
        }
        let Ok(t) = std::fs::read_to_string(e.path()) else { continue };
        let Ok(v) = serde_json::from_str::<serde_json::Value>(&t) else { continue };
        let cats = v["AppCategories"].as_array().cloned().unwrap_or_default();
        if !cats.iter().any(|c| c.as_str() == Some("games")) {
            continue;
        }
        let s = |k: &str| v[k].as_str().unwrap_or("").to_string();
        let (ns, item, app) = (s("CatalogNamespace"), s("CatalogItemId"), s("AppName"));
        let loc = s("InstallLocation");
        let exe = Path::new(&loc).join(s("LaunchExecutable"));
        out.push(Game {
            id: format!("epic:{app}"),
            name: s("DisplayName"),
            launcher: "Epic Games".into(),
            dir: Some(loc),
            launch: format!("com.epicgames.launcher://apps/{ns}%3A{item}%3A{app}?action=launch&silent=true"),
            keep: vec!["epic".into()],
            exe_for_icon: exe.exists().then(|| exe.to_string_lossy().to_string()),
            ..Default::default()
        });
    }
    out
}

// ---------------------------------------------------------------- Riot

fn riot() -> Vec<Game> {
    let base = util::env_path("ProgramData").join("Riot Games");
    let rcs = std::fs::read_to_string(base.join("RiotClientInstalls.json"))
        .ok()
        .and_then(|t| serde_json::from_str::<serde_json::Value>(&t).ok())
        .and_then(|v| v["rc_default"].as_str().map(|s| s.replace('/', "\\")));
    let Some(rcs) = rcs.filter(|p| Path::new(p).exists()) else { return vec![] };
    let Ok(rd) = std::fs::read_dir(base.join("Metadata")) else { return vec![] };
    let mut out = vec![];
    for e in rd.flatten() {
        let folder = e.file_name().to_string_lossy().to_string();
        let Some((product, patch)) = folder.split_once('.') else { continue };
        let (name, procs): (&str, Vec<&str>) = match product {
            "valorant" => ("VALORANT", vec!["valorant-win64-shipping.exe", "valorant.exe"]),
            "league_of_legends" => ("League of Legends", vec!["league of legends.exe"]),
            "bacon" => ("Legends of Runeterra", vec!["lor.exe"]),
            "lion" => ("2XKO", vec![]),
            _ => continue,
        };
        let yaml = std::fs::read_to_string(e.path().join(format!("{folder}.product_settings.yaml"))).unwrap_or_default();
        let dir = yaml
            .lines()
            .find_map(|l| l.trim().strip_prefix("product_install_full_path:"))
            .map(|v| v.trim().trim_matches('"').replace('/', "\\"));
        if dir.as_ref().map(|d| !Path::new(d).exists()).unwrap_or(true) {
            continue;
        }
        out.push(Game {
            id: format!("riot:{product}"),
            name: name.into(),
            launcher: "Riot".into(),
            dir,
            procs: procs.into_iter().map(String::from).collect(),
            launch: rcs.clone(),
            args: format!("--launch-product={product} --launch-patchline={patch}"),
            keep: vec!["riot".into()],
            exe_for_icon: Some(rcs.clone()),
            ..Default::default()
        });
    }
    out
}

// ---------------------------------------------------------------- Roblox, Minecraft

fn roblox() -> Vec<Game> {
    let local = util::env_path("LOCALAPPDATA");
    let mut exe = None;
    for base in [local.join(r"Roblox\Versions"), local.join(r"Bloxstrap\Versions"), local.join(r"Fishstrap\Versions")] {
        if let Ok(rd) = std::fs::read_dir(&base) {
            for e in rd.flatten() {
                let p = e.path().join("RobloxPlayerBeta.exe");
                if p.exists() {
                    exe = Some(p);
                }
            }
        }
    }
    let Some(exe) = exe else { return vec![] };
    vec![Game {
        id: "roblox".into(),
        name: "Roblox".into(),
        launcher: "Roblox".into(),
        procs: vec!["robloxplayerbeta.exe".into()],
        launch: "https://www.roblox.com/home".into(),
        browser_launch: true,
        exe_for_icon: Some(exe.to_string_lossy().to_string()),
        ..Default::default()
    }]
}

fn minecraft() -> Vec<Game> {
    let pf86 = util::env_path("ProgramFiles(x86)");
    let mut out = vec![];
    let launcher = [pf86.join(r"Minecraft Launcher\MinecraftLauncher.exe"), PathBuf::from(r"C:\XboxGames\Minecraft Launcher\Content\Minecraft.exe")]
        .into_iter()
        .find(|p| p.exists());
    let java_dir = util::env_path("APPDATA").join(".minecraft");
    if launcher.is_some() || java_dir.exists() {
        // La version Microsoft Store / Xbox du launcher se lance par son identifiant d'appli.
        let store = r"shell:AppsFolder\Microsoft.4297127D64EC6_8wekyb3d8bbwe!Minecraft".to_string();
        let (launch, icon_exe) = match &launcher {
            Some(p) if !p.to_string_lossy().to_lowercase().contains("xboxgames") => (p.to_string_lossy().to_string(), Some(p.to_string_lossy().to_string())),
            Some(p) => (store, Some(p.to_string_lossy().to_string())),
            None => (store, None),
        };
        out.push(Game {
            id: "minecraft:java".into(),
            name: "Minecraft".into(),
            launcher: "Minecraft".into(),
            procs: vec!["javaw.exe".into(), "minecraft.windows.exe".into()],
            launch,
            keep: vec![],
            exe_for_icon: icon_exe,
            ..Default::default()
        });
    }
    out
}

// ---------------------------------------------------------------- Ubisoft, GOG

fn ubisoft() -> Vec<Game> {
    let base = r"SOFTWARE\WOW6432Node\Ubisoft\Launcher\Installs";
    reg::subkeys(Hive::HKLM, base)
        .into_iter()
        .filter_map(|id| {
            let dir = reg::read_string(Hive::HKLM, &format!("{base}\\{id}"), "InstallDir")?.replace('/', "\\");
            let dir = dir.trim_end_matches('\\').to_string();
            if !Path::new(&dir).exists() {
                return None;
            }
            let name = Path::new(&dir).file_name()?.to_string_lossy().to_string();
            Some(Game {
                id: format!("ubisoft:{id}"),
                name,
                launcher: "Ubisoft Connect".into(),
                dir: Some(dir),
                launch: format!("uplay://launch/{id}/0"),
                keep: vec!["ubisoft".into()],
                ..Default::default()
            })
        })
        .collect()
}

fn gog() -> Vec<Game> {
    let base = r"SOFTWARE\WOW6432Node\GOG.com\Games";
    reg::subkeys(Hive::HKLM, base)
        .into_iter()
        .filter_map(|id| {
            let k = format!("{base}\\{id}");
            let name = reg::read_string(Hive::HKLM, &k, "gameName")?;
            let exe = reg::read_string(Hive::HKLM, &k, "exe")?;
            let dir = reg::read_string(Hive::HKLM, &k, "path")?;
            if !Path::new(&exe).exists() {
                return None;
            }
            Some(Game {
                id: format!("gog:{id}"),
                name,
                launcher: "GOG".into(),
                dir: Some(dir),
                launch: exe.clone(),
                exe_for_icon: Some(exe),
                ..Default::default()
            })
        })
        .collect()
}

// ---------------------------------------------------------------- liste complète

pub fn manual_from_exe(path: &str) -> Game {
    let p = Path::new(path);
    let name = p.file_stem().map(|s| s.to_string_lossy().to_string()).unwrap_or_else(|| "Jeu".into());
    let dir = p.parent().map(|d| d.to_string_lossy().to_string());
    let mut h: u64 = 1469598103934665603;
    for b in path.to_lowercase().bytes() {
        h = (h ^ b as u64).wrapping_mul(1099511628211);
    }
    Game {
        id: format!("manual:{h:x}"),
        name,
        launcher: "Ajouté à la main".into(),
        dir,
        launch: path.into(),
        exe_for_icon: Some(path.into()),
        ..Default::default()
    }
}

fn exe_icons(games: &mut [Game]) {
    let paths: Vec<String> = games.iter().filter(|g| g.icon.is_none()).filter_map(|g| g.exe_for_icon.clone()).collect();
    if paths.is_empty() {
        return;
    }
    let list = paths.iter().map(|p| util::psq(p)).collect::<Vec<_>>().join(",");
    let script = format!(
        "$ErrorActionPreference='SilentlyContinue'; Add-Type -AssemblyName System.Drawing
$r=@{{}}
foreach ($p in @({list})) {{ $i=[System.Drawing.Icon]::ExtractAssociatedIcon($p); if ($i) {{ $b=$i.ToBitmap(); $m=New-Object IO.MemoryStream; $b.Save($m,[System.Drawing.Imaging.ImageFormat]::Png); $r[$p]=[Convert]::ToBase64String($m.ToArray()) }} }}
$r | ConvertTo-Json -Compress"
    );
    let Ok(v) = util::ps_json(&script) else { return };
    for g in games.iter_mut().filter(|g| g.icon.is_none()) {
        if let Some(b) = g.exe_for_icon.as_ref().and_then(|p| v[p].as_str()) {
            g.icon = Some(format!("data:image/png;base64,{b}"));
        }
    }
}

pub fn list() -> Vec<Game> {
    let st = crate::state::get();
    let mut games: Vec<Game> = vec![];
    for g in steam().into_iter().chain(epic()).chain(riot()).chain(roblox()).chain(minecraft()).chain(ubisoft()).chain(gog()).chain(st.manual_games.clone()) {
        if st.hidden_games.contains(&g.id) || games.iter().any(|x| x.id == g.id) {
            continue;
        }
        games.push(g);
    }
    exe_icons(&mut games);
    games.sort_by_key(|g| g.name.to_lowercase());
    games
}

// ---------------------------------------------------------------- conseils par jeu

#[derive(Deserialize, Serialize, Clone)]
pub struct TipSheet {
    #[serde(rename = "match")]
    pub matches: Vec<String>,
    pub name: String,
    pub first: Vec<String>,
    #[serde(default)]
    pub integrated: Vec<String>,
    #[serde(default)]
    pub entry: Vec<String>,
    #[serde(default)]
    pub mid: Vec<String>,
    #[serde(default)]
    pub extra: Vec<String>,
}

#[derive(Serialize)]
pub struct Tips {
    pub game: String,
    pub specific: bool,
    pub gpu: String,
    pub gpu_class: String,
    pub intro: String,
    pub first: Vec<String>,
    pub for_gpu: Vec<String>,
    pub extra: Vec<String>,
    pub general: Vec<String>,
}

const TIPS: &str = include_str!("tips.json");

pub fn tips(game_name: &str, gpu_name: &str, gpu_class: &str) -> Tips {
    let sheets: Vec<TipSheet> = serde_json::from_str(TIPS).unwrap_or_default();
    let n = game_name.to_lowercase();
    let sheet = sheets.iter().find(|s| s.matches.iter().any(|m| n.contains(m.as_str())));
    let intro = match gpu_class {
        "integrated" => "Les jeux tournent sur la puce graphique du processeur : vise 60 images/seconde en réglages bas, et baisse la résolution de rendu (70 à 80 %) avant tout le reste.",
        "entry" => "Carte graphique d'entrée de gamme : réglages bas à moyens. Les ombres, les reflets et l'anticrénelage sont ce qui coûte le plus.",
        _ => "Ta carte graphique tient la route : garde des textures correctes et coupe surtout les ombres et les effets lourds si ça rame.",
    };
    let general = vec![
        "Mets le jeu en « Plein écran » (pas « Fenêtré sans bordure ») : Windows lui laisse plus de place.".to_string(),
        "Coupe la synchronisation verticale (V-Sync) et limite plutôt les FPS à la fréquence de l'écran (60, 144…).".to_string(),
        "Désactive les overlays inutiles : celui de Discord, de Steam ou de GeForce Experience mangent des FPS.".to_string(),
        "Les textures dépendent surtout de la mémoire de la carte graphique : en dessous de 4 Go, reste en textures basses ou moyennes.".to_string(),
    ];
    match sheet {
        Some(s) => Tips {
            game: s.name.clone(),
            specific: true,
            gpu: gpu_name.into(),
            gpu_class: gpu_class.into(),
            intro: intro.into(),
            first: s.first.clone(),
            for_gpu: match gpu_class {
                "integrated" => s.integrated.clone(),
                "entry" => s.entry.clone(),
                _ => s.mid.clone(),
            },
            extra: s.extra.clone(),
            general,
        },
        None => Tips {
            game: game_name.into(),
            specific: false,
            gpu: gpu_name.into(),
            gpu_class: gpu_class.into(),
            intro: intro.into(),
            first: vec![
                "Échelle / résolution de rendu : 75 à 90 % (gros gain, l'interface reste nette).".into(),
                "Ombres : bas ou désactivées.".into(),
                "Occlusion ambiante, reflets, brouillard volumétrique : désactivés.".into(),
                "Anticrénelage : désactivé ou FXAA (le plus léger).".into(),
                "Flou de mouvement et profondeur de champ : désactivés.".into(),
                "Si le jeu propose FSR, DLSS ou XeSS : mode « Qualité » ou « Équilibré ».".into(),
            ],
            for_gpu: vec![],
            extra: vec![],
            general,
        },
    }
}
