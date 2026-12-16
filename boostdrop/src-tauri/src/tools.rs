//! Outils : point de restauration, tâches planifiées (mesure après redémarrage,
//! entretien hebdomadaire), réparation de Windows, optimisation du disque.

use crate::util;
use serde::Serialize;
use std::io::Read;
use std::process::Stdio;

const TASK_PATH: &str = "\\BoostDrop\\";
const TASK_AFTER: &str = "Mesure apres redemarrage";
const TASK_MAINT: &str = "Entretien hebdomadaire";

fn exe() -> String {
    std::env::current_exe().map(|p| p.to_string_lossy().to_string()).unwrap_or_default()
}

// ---------------------------------------------------------------- point de restauration

pub fn restore_point() -> Result<(), String> {
    util::ps(
        r#"
$k = 'HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion\SystemRestore'
$old = (Get-ItemProperty $k -Name SystemRestorePointCreationFrequency -ErrorAction SilentlyContinue).SystemRestorePointCreationFrequency
Set-ItemProperty $k -Name SystemRestorePointCreationFrequency -Value 0 -Type DWord
try {
  Enable-ComputerRestore -Drive "$env:SystemDrive\"
  Checkpoint-Computer -Description 'BoostDrop - avant optimisation' -RestorePointType MODIFY_SETTINGS
} finally {
  if ($null -eq $old) { Remove-ItemProperty $k -Name SystemRestorePointCreationFrequency -ErrorAction SilentlyContinue }
  else { Set-ItemProperty $k -Name SystemRestorePointCreationFrequency -Value $old -Type DWord }
}
'OK'
"#,
    )
    .map(|_| ())
}

pub fn open_restore_ui() -> Result<(), String> {
    util::hidden(&util::system32("rstrui.exe")).spawn().map(|_| ()).map_err(|e| e.to_string())
}

// ---------------------------------------------------------------- tâches planifiées

fn register_task(name: &str, args: &str, trigger: &str) -> Result<(), String> {
    let script = format!(
        r#"
$user = "$env:USERDOMAIN\$env:USERNAME"
$a = New-ScheduledTaskAction -Execute {exe} -Argument {args}
$t = {trigger}
$p = New-ScheduledTaskPrincipal -UserId $user -LogonType Interactive -RunLevel Highest
$s = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -StartWhenAvailable -ExecutionTimeLimit (New-TimeSpan -Minutes 30)
Register-ScheduledTask -TaskPath {path} -TaskName {name} -Action $a -Trigger $t -Principal $p -Settings $s -Force | Out-Null
'OK'
"#,
        exe = util::psq(&exe()),
        args = util::psq(args),
        path = util::psq(TASK_PATH),
        name = util::psq(name),
    );
    util::ps(&script).map(|_| ())
}

fn remove_task(name: &str) {
    let _ = util::ps(&format!(
        "Unregister-ScheduledTask -TaskPath {} -TaskName {} -Confirm:$false -ErrorAction SilentlyContinue",
        util::psq(TASK_PATH),
        util::psq(name)
    ));
}

fn task_exists(name: &str) -> bool {
    util::ps(&format!(
        "if (Get-ScheduledTask -TaskPath {} -TaskName {} -ErrorAction SilentlyContinue) {{ 'oui' }} else {{ 'non' }}",
        util::psq(TASK_PATH),
        util::psq(name)
    ))
    .map(|s| s.trim() == "oui")
    .unwrap_or(false)
}

/// Après le prochain redémarrage, BoostDrop se rouvre une fois pour montrer l'avant/après.
pub fn schedule_after_reboot() -> Result<(), String> {
    register_task(
        TASK_AFTER,
        "--after-reboot",
        "New-ScheduledTaskTrigger -AtLogOn -User $user; $t.Delay = 'PT20S'",
    )
}

pub fn cancel_after_reboot() {
    remove_task(TASK_AFTER);
}

pub fn restart_now() -> Result<(), String> {
    util::run(
        &util::system32("shutdown.exe"),
        &["/r", "/t", "5", "/c", "BoostDrop redémarre le PC pour finir l'optimisation."],
    )
    .map(|_| ())
}

#[derive(Serialize)]
pub struct Maintenance {
    pub on: bool,
    pub last_at: Option<u64>,
    pub last_freed: Option<u64>,
}

pub fn maintenance_status() -> Maintenance {
    let s = crate::state::get();
    Maintenance { on: task_exists(TASK_MAINT), last_at: s.last_maintenance.map(|x| x.0), last_freed: s.last_maintenance.map(|x| x.1) }
}

pub fn maintenance_set(on: bool) -> Result<Maintenance, String> {
    if on {
        register_task(TASK_MAINT, "--maintenance", "New-ScheduledTaskTrigger -Weekly -DaysOfWeek Sunday -At 13:00")?;
    } else {
        remove_task(TASK_MAINT);
    }
    crate::state::update(|s| s.maintenance_on = on);
    Ok(maintenance_status())
}

/// Entretien lancé par la tâche hebdomadaire : nettoyage seulement, sans fenêtre.
pub fn run_maintenance() {
    let mut freed = 0;
    for t in crate::cleanup::targets() {
        if matches!(t.id, "clean_temp" | "clean_dumps" | "clean_browsers" | "clean_do") {
            freed += crate::cleanup::clean(&t).0;
        }
    }
    crate::state::update(|s| s.last_maintenance = Some((util::now(), freed)));
}

// ---------------------------------------------------------------- commandes longues avec progression

/// Lance une commande et appelle `on_line` pour chaque ligne (ou mise à jour \r).
fn stream(program: &str, args: &[&str], mut on_line: impl FnMut(&str)) -> Result<(bool, String), String> {
    let mut child = util::hidden(program)
        .args(args)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|e| format!("{program} : {e}"))?;
    let mut out = child.stdout.take().unwrap();
    let mut raw: Vec<u8> = vec![];
    let mut buf = [0u8; 4096];
    let mut utf16: Option<bool> = None;
    let mut consumed = 0usize;
    let mut text = String::new();
    loop {
        let n = out.read(&mut buf).unwrap_or(0);
        if n == 0 {
            break;
        }
        raw.extend_from_slice(&buf[..n]);
        if utf16.is_none() && raw.len() >= 8 {
            let zeros = raw.iter().skip(1).step_by(2).filter(|b| **b == 0).count();
            utf16 = Some(zeros * 2 > raw.len() / 2);
        }
        let end = if utf16 == Some(true) { raw.len() & !1 } else { raw.len() };
        let chunk = if utf16 == Some(true) {
            let u: Vec<u16> = raw[consumed..end].chunks_exact(2).map(|c| u16::from_le_bytes([c[0], c[1]])).collect();
            String::from_utf16_lossy(&u)
        } else {
            util::decode_console(&raw[consumed..end])
        };
        consumed = end;
        for part in chunk.split(['\r', '\n']) {
            let p = part.trim_matches(|c: char| c.is_whitespace() || c == '\u{feff}' || c == '\0');
            if !p.is_empty() {
                on_line(p);
            }
        }
        text.push_str(&chunk);
    }
    let ok = child.wait().map(|s| s.success()).unwrap_or(false);
    Ok((ok, text))
}

fn percent(line: &str) -> Option<f64> {
    let i = line.rfind('%')?;
    let head = line[..i].trim_end();
    let start = head.rfind(|c: char| !(c.is_ascii_digit() || c == '.' || c == ',')).map(|x| x + 1).unwrap_or(0);
    head[start..].replace(',', ".").parse().ok()
}

#[derive(Serialize)]
pub struct ToolReport {
    /// "ok" | "repaired" | "problem" | "error"
    pub status: &'static str,
    pub title: String,
    pub detail: String,
}

pub type ToolProgress<'a> = &'a dyn Fn(&str, f64, &str);

/// DISM (répare l'image de Windows) puis SFC (répare les fichiers système).
pub fn repair(progress: ToolProgress) -> ToolReport {
    progress("Étape 1 sur 2 : réparation de l'image de Windows (DISM)", 0.0, "");
    let dism = stream(&util::system32("Dism.exe"), &["/Online", "/Cleanup-Image", "/RestoreHealth"], |l| {
        if let Some(p) = percent(l) {
            progress("Étape 1 sur 2 : réparation de l'image de Windows (DISM)", p * 0.5, l);
        }
    });
    let dism_ok = matches!(dism, Ok((true, _)));
    progress("Étape 2 sur 2 : vérification des fichiers système (SFC)", 50.0, "");
    let sfc = stream(&util::system32("sfc.exe"), &["/scannow"], |l| {
        if let Some(p) = percent(l) {
            progress("Étape 2 sur 2 : vérification des fichiers système (SFC)", 50.0 + p * 0.5, l);
        }
    });
    let text = match &sfc {
        Ok((_, t)) => t.to_lowercase(),
        Err(e) => return ToolReport { status: "error", title: "La vérification n'a pas pu se lancer".into(), detail: e.clone() },
    };
    let dism_note = if dism_ok { "" } else { " (La réparation de l'image n'a pas abouti, souvent faute de connexion Internet.)" };
    if text.contains("aucune violation") || text.contains("did not find any integrity") {
        ToolReport { status: "ok", title: "Windows est en bon état".into(), detail: format!("Aucun fichier système abîmé.{dism_note}") }
    } else if text.contains("les a réparés") || text.contains("successfully repaired") {
        ToolReport { status: "repaired", title: "Des fichiers abîmés ont été réparés".into(), detail: format!("Redémarre le PC pour finir.{dism_note}") }
    } else if text.contains("pas pu") || text.contains("unable to fix") || text.contains("impossible") {
        ToolReport { status: "problem", title: "Certains fichiers n'ont pas pu être réparés".into(), detail: format!("Redémarre et relance la réparation une fois. Si ça persiste, une réinstallation de Windows (en gardant ses fichiers) réglera le souci.{dism_note}") }
    } else {
        ToolReport { status: "ok", title: "Vérification terminée".into(), detail: format!("Redémarre le PC si des réparations ont eu lieu.{dism_note}") }
    }
}

/// Défragmente un disque dur ou entretient un SSD (Windows choisit selon le type).
pub fn optimize_disk(progress: ToolProgress) -> ToolReport {
    let drive = crate::sys::system_drive();
    progress(&format!("Optimisation du disque {drive}"), 0.0, "");
    let r = stream(&util::system32("defrag.exe"), &[drive.as_str(), "/O", "/U", "/V"], |l| {
        if let Some(p) = percent(l) {
            progress(&format!("Optimisation du disque {drive}"), p, l);
        }
    });
    match r {
        Ok((true, _)) => ToolReport { status: "ok", title: format!("Disque {drive} optimisé"), detail: "Windows a appliqué le bon traitement : défragmentation pour un disque dur, entretien (TRIM) pour un SSD.".into() },
        Ok((false, t)) => ToolReport { status: "error", title: "L'optimisation n'a pas abouti".into(), detail: t.lines().rev().find(|l| !l.trim().is_empty()).unwrap_or("").trim().to_string() },
        Err(e) => ToolReport { status: "error", title: "L'optimisation n'a pas pu se lancer".into(), detail: e },
    }
}
