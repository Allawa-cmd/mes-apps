//! Liste des processus Windows et des applis qui jouent du son.

use std::collections::{HashMap, HashSet};

use wasapi::{DeviceEnumerator, Direction, SessionState, initialize_mta};
use windows_sys::Win32::Foundation::{CloseHandle, INVALID_HANDLE_VALUE};
use windows_sys::Win32::System::Diagnostics::ToolHelp::{
    CreateToolhelp32Snapshot, PROCESSENTRY32W, Process32FirstW, Process32NextW, TH32CS_SNAPPROCESS,
};
use windows_sys::Win32::System::Threading::{
    GetExitCodeProcess, OpenProcess, PROCESS_QUERY_LIMITED_INFORMATION,
};

#[derive(Clone)]
struct ProcInfo {
    parent: u32,
    exe: String,
}

/// Une appli qui a (ou a eu) une session audio de lecture.
#[derive(Clone, Debug, PartialEq)]
pub struct AudioApp {
    /// Nom de l'exécutable, ex. "TeamSpeak.exe"
    pub exe: String,
    /// En train de jouer du son en ce moment
    pub active: bool,
}

fn snapshot() -> HashMap<u32, ProcInfo> {
    let mut map = HashMap::new();
    unsafe {
        let snap = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
        if snap == INVALID_HANDLE_VALUE {
            return map;
        }
        let mut entry: PROCESSENTRY32W = std::mem::zeroed();
        entry.dwSize = std::mem::size_of::<PROCESSENTRY32W>() as u32;
        if Process32FirstW(snap, &mut entry) != 0 {
            loop {
                let len = entry.szExeFile.iter().position(|&c| c == 0).unwrap_or(entry.szExeFile.len());
                let exe = String::from_utf16_lossy(&entry.szExeFile[..len]);
                map.insert(
                    entry.th32ProcessID,
                    ProcInfo { parent: entry.th32ParentProcessID, exe },
                );
                if Process32NextW(snap, &mut entry) == 0 {
                    break;
                }
            }
        }
        CloseHandle(snap);
    }
    map
}

/// Remonte les parents tant qu'ils ont le même exécutable (ex. Discord.exe -> Discord.exe),
/// pour pouvoir capturer tout l'arbre de processus de l'appli.
fn root_of(pid: u32, procs: &HashMap<u32, ProcInfo>) -> u32 {
    let mut cur = pid;
    for _ in 0..32 {
        let Some(info) = procs.get(&cur) else { break };
        match procs.get(&info.parent) {
            Some(parent) if parent.exe.eq_ignore_ascii_case(&info.exe) && info.parent != cur => {
                cur = info.parent
            }
            _ => break,
        }
    }
    cur
}

/// PID + état des sessions audio de lecture, tous périphériques confondus.
fn session_pids() -> Vec<(u32, bool)> {
    // COM doit être initialisé en MTA : on le fait dans un thread à part
    // (le thread de la fenêtre est déjà en STA).
    std::thread::spawn(|| {
        let mut out = Vec::new();
        if initialize_mta().is_err() {
            return out;
        }
        let Ok(enumerator) = DeviceEnumerator::new() else { return out };
        let Ok(devices) = enumerator.get_device_collection(Direction::Render) else { return out };
        for dev in devices.into_iter().flatten() {
            let Ok(manager) = dev.get_iaudiosessionmanager() else { continue };
            let Ok(sessions) = manager.get_audiosessionenumerator() else { continue };
            for ctrl in sessions.into_iter().flatten() {
                let Ok(pid) = ctrl.get_process_id() else { continue };
                if pid == 0 {
                    continue;
                }
                let state = ctrl.get_state().unwrap_or(SessionState::Inactive);
                if state == SessionState::Expired {
                    continue;
                }
                out.push((pid, state == SessionState::Active));
            }
        }
        out
    })
    .join()
    .unwrap_or_default()
}

/// Les applis qui ont une session audio (celles qui jouent du son en premier).
pub fn list_audio_apps() -> Vec<AudioApp> {
    let procs = snapshot();
    let me = std::process::id();
    let mut by_name: HashMap<String, AudioApp> = HashMap::new();
    for (pid, active) in session_pids() {
        if pid == me {
            continue;
        }
        let Some(info) = procs.get(&pid) else { continue };
        let entry = by_name
            .entry(info.exe.to_lowercase())
            .or_insert_with(|| AudioApp { exe: info.exe.clone(), active: false });
        entry.active |= active;
    }
    let mut apps: Vec<AudioApp> = by_name.into_values().collect();
    apps.sort_by(|a, b| b.active.cmp(&a.active).then(a.exe.to_lowercase().cmp(&b.exe.to_lowercase())));
    apps
}

/// Trouve le PID racine de l'appli `exe` (de préférence celle qui a une session audio).
pub fn resolve_pid(exe: &str) -> Option<u32> {
    let procs = snapshot();
    let matching: HashSet<u32> = procs
        .iter()
        .filter(|(_, p)| p.exe.eq_ignore_ascii_case(exe))
        .map(|(pid, _)| *pid)
        .collect();
    if matching.is_empty() {
        return None;
    }
    for (pid, _) in session_pids() {
        if matching.contains(&pid) {
            return Some(root_of(pid, &procs));
        }
    }
    let any = *matching.iter().next()?;
    Some(root_of(any, &procs))
}

/// Le processus tourne-t-il encore ?
pub fn is_alive(pid: u32) -> bool {
    const STILL_ACTIVE: u32 = 259;
    unsafe {
        let h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, 0, pid);
        if h.is_null() {
            return false;
        }
        let mut code = 0u32;
        let ok = GetExitCodeProcess(h, &mut code) != 0;
        CloseHandle(h);
        ok && code == STILL_ACTIVE
    }
}
