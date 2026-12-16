//! Détection du matériel, bilan de santé, conseils d'achat et score du PC.

use crate::util;
use serde::{Deserialize, Serialize};
use serde_json::Value;

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
pub struct Gpu {
    pub name: String,
    pub vendor: String,
    pub vram_gb: f64,
    pub driver_version: String,
    pub driver_date: String,
    pub driver_age_days: Option<u64>,
    pub integrated: bool,
    pub basic: bool,
}

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
pub struct Disk {
    pub name: String,
    pub media: String,
    pub bus: String,
    pub size_gb: f64,
    pub health: String,
    pub temp: Option<f64>,
    pub wear: Option<f64>,
    pub system: bool,
}

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
pub struct Hardware {
    pub manufacturer: String,
    pub model: String,
    pub os: String,
    pub build: u32,
    pub cpu: String,
    pub cores: u32,
    pub threads: u32,
    pub cpu_mhz: u32,
    pub ram_gb: f64,
    pub ram_type: String,
    pub ram_speed: u32,
    pub ram_modules: Vec<f64>,
    pub ram_slots: u32,
    pub ram_laptop: bool,
    pub ram_soldered: bool,
    pub gpus: Vec<Gpu>,
    pub disks: Vec<Disk>,
    pub c_free_gb: f64,
    pub c_total_gb: f64,
    pub laptop: bool,
    pub cpu_temp: Option<f64>,
    pub gpu_temp: Option<f64>,
    pub uptime_h: f64,
}

impl Hardware {
    pub fn system_disk(&self) -> Option<&Disk> {
        self.disks.iter().find(|d| d.system)
    }
    pub fn system_on_hdd(&self) -> bool {
        self.system_disk().map(|d| d.media == "HDD").unwrap_or(false)
    }
    pub fn main_gpu(&self) -> Option<&Gpu> {
        self.gpus
            .iter()
            .filter(|g| !g.basic)
            .max_by_key(|g| (!g.integrated as u8, (g.vram_gb * 10.0) as u64))
            .or_else(|| self.gpus.first())
    }
    /// Classe de la carte graphique pour les conseils par jeu.
    pub fn gpu_class(&self) -> &'static str {
        let Some(g) = self.main_gpu() else { return "integrated" };
        if g.integrated || g.basic {
            return "integrated";
        }
        let n = g.name.to_lowercase();
        let entry = [
            "gt 7", "gt 1030", "gtx 7", "gtx 9", "gtx 1050", "gtx 1650", "mx", "rx 5", "rx 4",
            "rx 6400", "rx 6500", "r7 ", "r9 ", "hd 7", "arc a3",
        ];
        if entry.iter().any(|e| n.contains(e)) || g.vram_gb < 3.5 {
            "entry"
        } else {
            "mid"
        }
    }
}

const HW_SCRIPT: &str = r#"
$ErrorActionPreference = 'SilentlyContinue'
$cs = Get-CimInstance Win32_ComputerSystem
$os = Get-CimInstance Win32_OperatingSystem
$cpu = Get-CimInstance Win32_Processor | Select-Object -First 1
$mem = @(Get-CimInstance Win32_PhysicalMemory | ForEach-Object { [pscustomobject]@{ size=[double]$_.Capacity; smbios=[int]$_.SMBIOSMemoryType; type=[int]$_.MemoryType; form=[int]$_.FormFactor; speed=[int]$_.Speed; cspeed=[int]$_.ConfiguredClockSpeed } })
$slots = (@(Get-CimInstance Win32_PhysicalMemoryArray | Where-Object { $_.Use -eq 3 }) | Measure-Object -Property MemoryDevices -Sum).Sum
$vram = @{}
Get-ChildItem 'HKLM:\SYSTEM\CurrentControlSet\Control\Class\{4d36e968-e325-11ce-bfc1-08002be10318}' | ForEach-Object {
  $p = Get-ItemProperty $_.PSPath
  if ($p.DriverDesc) {
    $q = $p.'HardwareInformation.qwMemorySize'
    if (-not $q) { $m = $p.'HardwareInformation.MemorySize'; if ($m -is [byte[]]) { $q = [BitConverter]::ToUInt32($m,0) } elseif ($m) { $q = [int64]$m } }
    if ($q) { $vram[$p.DriverDesc] = [double]$q }
  }
}
$gpus = @(Get-CimInstance Win32_VideoController | ForEach-Object {
  $d = ''; if ($_.DriverDate) { $d = $_.DriverDate.ToString('yyyy-MM-dd') }
  $v = $vram[$_.Name]; if (-not $v) { $v = [double]$_.AdapterRAM }
  [pscustomobject]@{ name=[string]$_.Name; vram=$v; ver=[string]$_.DriverVersion; date=$d; pnp=[string]$_.PNPDeviceID }
})
$sysNum = -1
try { $sysNum = (Get-Partition -DriveLetter ($env:SystemDrive.Substring(0,1)) | Get-Disk).Number } catch {}
$disks = @(Get-PhysicalDisk | ForEach-Object {
  $r = $null; try { $r = $_ | Get-StorageReliabilityCounter } catch {}
  [pscustomobject]@{ id=[string]$_.DeviceId; name=[string]$_.FriendlyName; media=[string]$_.MediaType; bus=[string]$_.BusType; spindle=[double]$_.SpindleSpeed; size=[double]$_.Size; health=[string]$_.HealthStatus; temp=$r.Temperature; wear=$r.Wear }
})
$enc = @((Get-CimInstance Win32_SystemEnclosure).ChassisTypes)
$bat = @(Get-CimInstance Win32_Battery).Count
$tz = @(Get-CimInstance -Namespace root/wmi MSAcpi_ThermalZoneTemperature | ForEach-Object { [math]::Round($_.CurrentTemperature/10 - 273.15,1) } | Where-Object { $_ -gt 5 -and $_ -lt 120 })
$gt = $null
$smi = "$env:ProgramFiles\NVIDIA Corporation\NVSMI\nvidia-smi.exe"
if (-not (Test-Path $smi)) { $smi = (Get-Command nvidia-smi.exe).Source }
if ($smi) { $gt = (& $smi --query-gpu=temperature.gpu --format=csv,noheader,nounits | Select-Object -First 1) }
[pscustomobject]@{
  maker=[string]$cs.Manufacturer; model=[string]$cs.Model
  os=[string]$os.Caption; build=[int]$os.BuildNumber
  cpu=[string]$cpu.Name; cores=[int]$cpu.NumberOfCores; threads=[int]$cpu.NumberOfLogicalProcessors; mhz=[int]$cpu.MaxClockSpeed
  mem=$mem; slots=[int]$slots; gpus=$gpus; sysdisk=[string]$sysNum; disks=$disks
  chassis=$enc; battery=$bat; tz=$tz; gputemp=[string]$gt
} | ConvertTo-Json -Depth 5 -Compress
"#;

fn arr(v: &Value) -> Vec<Value> {
    match v {
        Value::Array(a) => a.clone(),
        Value::Null => vec![],
        other => vec![other.clone()],
    }
}
fn s(v: &Value) -> String {
    match v {
        Value::String(x) => x.trim().to_string(),
        Value::Null => String::new(),
        other => other.to_string(),
    }
}
fn f(v: &Value) -> f64 {
    v.as_f64().or_else(|| v.as_str().and_then(|x| x.trim().replace(',', ".").parse().ok())).unwrap_or(0.0)
}

fn days_since(date: &str) -> Option<u64> {
    let p: Vec<i64> = date.split('-').filter_map(|x| x.parse().ok()).collect();
    if p.len() != 3 {
        return None;
    }
    // jours depuis 1970 (algorithme civil)
    let (y, m, d) = (p[0], p[1], p[2]);
    let y2 = if m <= 2 { y - 1 } else { y };
    let era = y2.div_euclid(400);
    let yoe = y2 - era * 400;
    let mp = (m + 9) % 12;
    let doy = (153 * mp + 2) / 5 + d - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    let days = era * 146097 + doe - 719468;
    let today = (util::now() / 86400) as i64;
    (today >= days).then(|| (today - days) as u64)
}

pub fn detect() -> Result<Hardware, String> {
    let v = util::ps_json(HW_SCRIPT)?;
    let mut h = Hardware {
        manufacturer: s(&v["maker"]),
        model: s(&v["model"]),
        os: s(&v["os"]).replace("Microsoft ", ""),
        build: f(&v["build"]) as u32,
        cpu: s(&v["cpu"]).split_whitespace().collect::<Vec<_>>().join(" "),
        cores: f(&v["cores"]) as u32,
        threads: f(&v["threads"]) as u32,
        cpu_mhz: f(&v["mhz"]) as u32,
        ram_slots: f(&v["slots"]) as u32,
        uptime_h: crate::sys::uptime_secs() as f64 / 3600.0,
        ..Default::default()
    };

    // RAM
    let mem = arr(&v["mem"]);
    let mut kinds = vec![];
    for m in &mem {
        let gb = f(&m["size"]) / 1073741824.0;
        h.ram_modules.push((gb * 10.0).round() / 10.0);
        let t = match f(&m["smbios"]) as i64 {
            24 => "DDR3",
            26 => "DDR4",
            34 => "DDR5",
            29 => "LPDDR3",
            30 => "LPDDR4",
            35 => "LPDDR5",
            21 => "DDR2",
            _ => match f(&m["type"]) as i64 {
                24 => "DDR3",
                26 => "DDR4",
                _ => "",
            },
        };
        if !t.is_empty() {
            kinds.push(t);
        }
        if f(&m["form"]) as i64 == 12 {
            h.ram_laptop = true;
        }
        let sp = f(&m["cspeed"]).max(f(&m["speed"])) as u32;
        h.ram_speed = h.ram_speed.max(sp);
    }
    h.ram_type = kinds.first().copied().unwrap_or("").to_string();
    h.ram_soldered = h.ram_type.starts_with("LP");
    h.ram_gb = crate::sys::memory().total as f64 / 1073741824.0;

    // Cartes graphiques
    for g in arr(&v["gpus"]) {
        let name = s(&g["name"]);
        let n = name.to_lowercase();
        let pnp = s(&g["pnp"]).to_uppercase();
        let vendor = if n.contains("nvidia") || pnp.contains("VEN_10DE") {
            "nvidia"
        } else if n.contains("amd") || n.contains("radeon") || pnp.contains("VEN_1002") {
            "amd"
        } else if n.contains("intel") || pnp.contains("VEN_8086") {
            "intel"
        } else {
            "other"
        };
        let basic = n.contains("basic display") || n.contains("de base") || n.contains("remote display") || n.contains("parsec") || n.contains("virtual");
        let integrated = vendor == "intel" && !n.contains("arc a") && !n.contains("arc b")
            || (vendor == "amd" && (n.ends_with("radeon(tm) graphics") || n.contains("vega") && !n.contains("rx vega") || n.contains("radeon graphics") || n.contains("r5 graphics") || n.contains("r7 graphics")));
        let date = s(&g["date"]);
        h.gpus.push(Gpu {
            vendor: vendor.into(),
            vram_gb: (f(&g["vram"]) / 1073741824.0 * 10.0).round() / 10.0,
            driver_version: s(&g["ver"]),
            driver_age_days: days_since(&date),
            driver_date: date,
            integrated,
            basic,
            name,
        });
    }

    // Disques
    let sys_id = s(&v["sysdisk"]);
    for d in arr(&v["disks"]) {
        let bus = s(&d["bus"]);
        let mut media = s(&d["media"]);
        let spindle = f(&d["spindle"]);
        if media != "SSD" && media != "HDD" {
            media = if bus.eq_ignore_ascii_case("NVMe") || spindle == 0.0 {
                "SSD".into()
            } else if spindle > 0.0 && spindle < 30000.0 {
                "HDD".into()
            } else {
                "?".into()
            };
        }
        let temp = f(&d["temp"]);
        let wear = f(&d["wear"]);
        h.disks.push(Disk {
            name: s(&d["name"]),
            media,
            bus,
            size_gb: (f(&d["size"]) / 1e9).round(),
            health: s(&d["health"]),
            temp: (temp > 0.0).then_some(temp),
            wear: (wear > 0.0).then_some(wear),
            system: s(&d["id"]) == sys_id,
        });
    }
    if !h.disks.iter().any(|d| d.system) && h.disks.len() == 1 {
        h.disks[0].system = true;
    }
    let (free, total) = crate::sys::disk_space();
    h.c_free_gb = free as f64 / 1e9;
    h.c_total_gb = total as f64 / 1e9;

    // Portable ?
    let chassis: Vec<i64> = arr(&v["chassis"]).iter().map(|c| f(c) as i64).collect();
    let laptop_types = [8, 9, 10, 11, 12, 14, 18, 21, 30, 31, 32];
    h.laptop = chassis.iter().any(|c| laptop_types.contains(c)) || f(&v["battery"]) > 0.0 || h.ram_laptop;

    // Températures (quand Windows les donne)
    let tz: Vec<f64> = arr(&v["tz"]).iter().map(f).filter(|t| *t > 5.0).collect();
    h.cpu_temp = tz.iter().cloned().fold(None, |a: Option<f64>, t| Some(a.map_or(t, |x| x.max(t))));
    let gt = f(&v["gputemp"]);
    h.gpu_temp = (gt > 0.0).then_some(gt);
    Ok(h)
}

// ---------------------------------------------------------------- bilan de santé

#[derive(Serialize, Clone, Debug)]
pub struct Finding {
    /// "bad" | "warn" | "ok"
    pub level: &'static str,
    pub area: &'static str,
    pub title: String,
    pub detail: String,
    pub buy: Option<String>,
    pub price: Option<String>,
    pub link: Option<(String, String)>,
}

fn finding(level: &'static str, area: &'static str, title: impl Into<String>, detail: impl Into<String>) -> Finding {
    Finding { level, area, title: title.into(), detail: detail.into(), buy: None, price: None, link: None }
}

/// Prix indicatifs relevés fin 2026 (la RAM et les SSD sont chers en ce moment).
pub const PRICE_NOTE: &str = "Prix indicatifs relevés fin 2026 : la RAM et les SSD coûtent cher en ce moment. Compare sur un site comme Ledenicheur ou Idealo avant d'acheter.";

fn ram_price(kind: &str, gb: u32) -> String {
    let k = if kind.is_empty() { "DDR4" } else { kind };
    match (k, gb) {
        ("DDR3", 8) => "environ 25 à 45 € (souvent d'occasion)".into(),
        ("DDR3", _) => "environ 15 à 30 € (souvent d'occasion)".into(),
        ("DDR5", 8) => "environ 80 à 130 €".into(),
        ("DDR5", _) => "environ 150 à 250 €".into(),
        (_, 8) => "environ 55 à 100 €".into(),
        (_, 16) => "environ 100 à 180 €".into(),
        _ => "environ 30 à 60 €".into(),
    }
}

pub fn findings(h: &Hardware, ram_used_pct: f64) -> Vec<Finding> {
    let mut out = vec![];

    // Disque système
    if let Some(d) = h.system_disk() {
        if d.media == "HDD" {
            let mut f = finding(
                "bad",
                "Disque",
                "Windows est sur un disque dur mécanique",
                "C'est la cause n°1 de lenteur : démarrage, chargements des jeux, freezes quand le disque est à 100 %. Passer Windows sur un SSD rend le PC 3 à 5 fois plus réactif, bien plus que n'importe quel réglage.",
            );
            f.buy = Some(if h.laptop {
                "Un SSD SATA 2,5 pouces de 500 Go (il remplace le disque dur dans le portable), avec un câble de clonage USB-SATA (environ 10 €) pour copier Windows dessus.".into()
            } else {
                "Un SSD SATA 2,5 pouces de 500 Go ou 1 To. Il se branche sur un port SATA libre de la carte mère, puis on y clone Windows.".into()
            });
            f.price = Some("500 Go : environ 95 à 135 € · 1 To : environ 160 à 220 €".into());
            out.push(f);
        } else if d.media == "SSD" {
            out.push(finding("ok", "Disque", format!("Windows est sur un SSD ({})", d.name), "Parfait pour la rapidité de démarrage et de chargement."));
        }
        if !d.health.is_empty() && !d.health.eq_ignore_ascii_case("Healthy") {
            out.push(finding(
                "bad",
                "Disque",
                format!("Le disque « {} » signale un problème de santé ({})", d.name, d.health),
                "Il peut lâcher. Sauvegarde tout de suite les fichiers importants (photos, sauvegardes de jeux) sur une clé ou un cloud.",
            ));
        }
        if let Some(wr) = d.wear {
            if wr >= 80.0 {
                out.push(finding("warn", "Disque", format!("Le SSD est usé à {wr:.0} %"), "Il fonctionne encore, mais pense à le remplacer bientôt et garde tes fichiers en double."));
            }
        }
        if let Some(t) = d.temp {
            if t >= 60.0 {
                out.push(finding("warn", "Disque", format!("Le disque chauffe ({t:.0} °C)"), "Vérifie que l'air circule bien dans le PC."));
            }
        }
    }

    // Espace libre
    let pct_free = if h.c_total_gb > 0.0 { h.c_free_gb * 100.0 / h.c_total_gb } else { 100.0 };
    if pct_free < 10.0 || h.c_free_gb < 15.0 {
        out.push(finding(
            "bad",
            "Disque",
            format!("Plus que {:.0} Go de libre sur {}", h.c_free_gb, crate::sys::system_drive()),
            "Windows ralentit quand le disque est presque plein, et les jeux peuvent planter. Le nettoyage de BoostDrop aide ; désinstaller les jeux auxquels il ne joue plus aide encore plus.",
        ));
    } else if pct_free < 20.0 {
        out.push(finding("warn", "Disque", format!("{:.0} Go de libre sur {}", h.c_free_gb, crate::sys::system_drive()), "Ça va encore, mais garde au moins 15 à 20 % de libre."));
    }

    // RAM
    let gb = h.ram_gb.round() as u32;
    let used_slots = h.ram_modules.len() as u32;
    let free_slots = h.ram_slots.saturating_sub(used_slots);
    let kind = if h.ram_type.is_empty() { "DDR4".to_string() } else { h.ram_type.clone() };
    let format = if h.ram_laptop || h.laptop { "SO-DIMM (format portable)" } else { "DIMM (format PC fixe)" };
    if gb <= 4 || (gb <= 8 && ram_used_pct > 80.0) {
        let level = if gb <= 4 { "bad" } else { "warn" };
        let mut f = finding(
            level,
            "Mémoire",
            format!("Seulement {gb} Go de RAM{}", if ram_used_pct > 0.0 { format!(", remplie à {ram_used_pct:.0} %") } else { String::new() }),
            "Quand la RAM est pleine, Windows écrit sur le disque à la place : ça fait des freezes et des chutes de FPS. 16 Go est le confort pour jouer aujourd'hui, 8 Go le minimum.",
        );
        if h.ram_soldered {
            f.detail.push_str(" Ici la RAM est soudée à la carte mère (" );
            f.detail.push_str(&kind);
            f.detail.push_str(") : impossible d'en ajouter. Ferme le plus d'applis possible avant de jouer (le Booster le fait).");
        } else if free_slots > 0 {
            let add = if gb <= 4 { 8 } else { gb.max(8) };
            f.buy = Some(format!(
                "Ajoute une barrette de {add} Go {kind} {format}{}. Il reste {free_slots} emplacement{} libre{}.",
                if h.ram_speed > 0 { format!(" à {} MHz", h.ram_speed) } else { String::new() },
                if free_slots > 1 { "s" } else { "" },
                if free_slots > 1 { "s" } else { "" }
            ));
            f.price = Some(ram_price(&kind, add));
        } else {
            let target = if gb <= 4 { 8 } else { 16 };
            f.buy = Some(format!(
                "Tous les emplacements sont pris : remplace par {} de {} Go {kind} {format}.",
                if h.ram_slots >= 2 { "2 barrettes" } else { "1 barrette" },
                if h.ram_slots >= 2 { target / 2 } else { target }
            ));
            f.price = Some(format!("{} pour {target} Go", ram_price(&kind, target).replace("environ", "environ")));
        }
        out.push(f);
    } else {
        out.push(finding("ok", "Mémoire", format!("{gb} Go de RAM {}", h.ram_type), if gb >= 16 { "Largement assez pour jouer." } else { "Suffisant pour la plupart des jeux si on ferme ce qui tourne en fond." }));
    }

    // Carte graphique et pilote
    let real: Vec<&Gpu> = h.gpus.iter().filter(|g| !g.basic).collect();
    if real.is_empty() {
        let mut f = finding(
            "bad",
            "Graphismes",
            "Aucun pilote graphique installé",
            "Windows utilise un pilote de secours : les jeux tournent très mal ou pas du tout. Installer le bon pilote peut multiplier les FPS.",
        );
        f.link = Some(("Trouver le pilote".into(), "https://www.intel.fr/content/www/fr/fr/support/detect.html".into()));
        out.push(f);
    }
    if let Some(g) = h.main_gpu().filter(|g| !g.basic) {
        let link = match g.vendor.as_str() {
            "nvidia" => Some(("Site NVIDIA".to_string(), "https://www.nvidia.com/fr-fr/drivers/".to_string())),
            "amd" => Some(("Site AMD".to_string(), "https://www.amd.com/fr/support/download/drivers.html".to_string())),
            "intel" => Some(("Site Intel".to_string(), "https://www.intel.fr/content/www/fr/fr/support/detect.html".to_string())),
            _ => None,
        };
        let age = g.driver_age_days.unwrap_or(0);
        if age > 365 {
            let years = age as f64 / 365.0;
            let mut f = finding(
                if age > 730 { "bad" } else { "warn" },
                "Graphismes",
                format!("Pilote graphique vieux de {} (version {})", if years >= 2.0 { format!("{years:.0} ans") } else { "plus d'un an".into() }, g.driver_version),
                "Les nouveaux pilotes corrigent des bugs et font souvent gagner des FPS dans les jeux récents. Télécharge-le uniquement sur le site officiel du fabricant.",
            );
            f.link = link;
            out.push(f);
        } else {
            let mut f = finding("ok", "Graphismes", format!("{} — pilote à jour", g.name), format!("Version {} du {}.", g.driver_version, g.driver_date));
            f.link = link;
            out.push(f);
        }
        if g.integrated {
            let mut f = finding(
                "warn",
                "Graphismes",
                format!("Les jeux tournent sur la puce graphique du processeur ({})", g.name),
                "C'est le plus gros frein pour jouer. Baisse la résolution et les réglages dans les jeux (les fiches Conseils du Booster disent quoi baisser).",
            );
            if !h.laptop {
                f.buy = Some("Sur un PC fixe, une carte graphique d'entrée de gamme change tout. Vérifie d'abord que l'alimentation du PC la supporte.".into());
                f.price = Some("à partir d'environ 150 à 250 €".into());
            }
            out.push(f);
        }
    }

    // Températures
    if let Some(t) = h.cpu_temp {
        if t >= 85.0 {
            out.push(finding("bad", "Chaleur", format!("Le PC chauffe beaucoup ({t:.0} °C)"), "Quand il chauffe trop, le processeur ralentit tout seul. Dépoussière les ventilateurs et les grilles (bombe d'air sec, PC éteint)."));
        } else if t >= 75.0 {
            out.push(finding("warn", "Chaleur", format!("Le PC est chaud au repos ({t:.0} °C)"), "Un coup de dépoussiérage des ventilateurs peut aider."));
        }
    }
    if let Some(t) = h.gpu_temp {
        if t >= 85.0 {
            out.push(finding("bad", "Chaleur", format!("La carte graphique chauffe ({t:.0} °C)"), "Nettoie la poussière de la carte graphique et vérifie que l'air sort bien du boîtier."));
        }
    }

    // Processeur
    if h.threads > 0 && h.threads <= 4 {
        out.push(finding("warn", "Processeur", format!("{} ({} cœurs / {} threads)", h.cpu, h.cores, h.threads), "Processeur modeste : fermer ce qui tourne en fond pendant les parties compte beaucoup (le Booster s'en occupe)."));
    } else if !h.cpu.is_empty() {
        out.push(finding("ok", "Processeur", h.cpu.clone(), format!("{} cœurs / {} threads.", h.cores, h.threads)));
    }

    // Redémarrage
    if h.uptime_h > 24.0 * 7.0 {
        out.push(finding("warn", "Windows", format!("Le PC n'a pas redémarré depuis {:.0} jours", h.uptime_h / 24.0), "« Arrêter » ne vide pas tout avec le démarrage rapide de Windows. Un vrai redémarrage de temps en temps libère la mémoire."));
    }
    out
}

/// Score sur 100 : matériel (ce que les réglages ne peuvent pas changer) + logiciel.
pub fn score(h: &Hardware, ram_used_pct: f64, pending: u32, startup_on: u32) -> u32 {
    let mut s: i32 = 100;
    if h.system_on_hdd() {
        s -= 20;
    }
    let gb = h.ram_gb.round() as i32;
    if gb <= 4 {
        s -= 18;
    } else if gb <= 8 {
        s -= 7;
    }
    if ram_used_pct > 85.0 {
        s -= 8;
    } else if ram_used_pct > 70.0 {
        s -= 4;
    }
    let pct_free = if h.c_total_gb > 0.0 { h.c_free_gb * 100.0 / h.c_total_gb } else { 100.0 };
    if pct_free < 10.0 {
        s -= 10;
    } else if pct_free < 20.0 {
        s -= 4;
    }
    if !h.gpus.iter().any(|g| !g.basic) {
        s -= 15;
    } else if let Some(age) = h.main_gpu().and_then(|g| g.driver_age_days) {
        if age > 730 {
            s -= 6;
        } else if age > 365 {
            s -= 3;
        }
    }
    if h.disks.iter().any(|d| !d.health.is_empty() && !d.health.eq_ignore_ascii_case("Healthy")) {
        s -= 12;
    }
    if h.uptime_h > 24.0 * 7.0 {
        s -= 3;
    }
    s -= (pending as i32).min(22);
    if startup_on > 8 {
        s -= ((startup_on as i32 - 8) * 2).min(8);
    }
    s.clamp(5, 100) as u32
}
