//! Petits outils partagés : lancer des commandes sans fenêtre, PowerShell,
//! droits administrateur, lancement "en utilisateur normal", fichiers d'état.

use serde::{de::DeserializeOwned, Serialize};
use std::os::windows::process::CommandExt;
use std::path::PathBuf;
use std::process::{Command, Stdio};

pub const CREATE_NO_WINDOW: u32 = 0x0800_0000;

pub fn w(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(std::iter::once(0)).collect()
}

pub fn now() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

pub fn hidden(program: &str) -> Command {
    let mut c = Command::new(program);
    c.creation_flags(CREATE_NO_WINDOW);
    c
}

pub fn system32(exe: &str) -> String {
    let root = std::env::var("SystemRoot").unwrap_or_else(|_| "C:\\Windows".into());
    format!("{root}\\System32\\{exe}")
}

/// Décode la sortie d'un outil console : UTF-16 (sfc), UTF-8, ou page OEM (defrag, sc...).
pub fn decode_console(bytes: &[u8]) -> String {
    if bytes.len() >= 4 {
        let odd_zeros = bytes.iter().skip(1).step_by(2).filter(|b| **b == 0).count();
        if odd_zeros * 2 > bytes.len() / 2 {
            let u: Vec<u16> = bytes
                .chunks_exact(2)
                .map(|c| u16::from_le_bytes([c[0], c[1]]))
                .collect();
            return String::from_utf16_lossy(&u).replace('\u{feff}', "");
        }
    }
    match std::str::from_utf8(bytes) {
        Ok(s) => s.to_string(),
        Err(_) => oem_to_string(bytes),
    }
}

fn oem_to_string(bytes: &[u8]) -> String {
    use windows_sys::Win32::Globalization::{MultiByteToWideChar, CP_OEMCP};
    unsafe {
        let n = MultiByteToWideChar(
            CP_OEMCP,
            0,
            bytes.as_ptr(),
            bytes.len() as i32,
            std::ptr::null_mut(),
            0,
        );
        if n <= 0 {
            return String::from_utf8_lossy(bytes).into_owned();
        }
        let mut buf = vec![0u16; n as usize];
        MultiByteToWideChar(
            CP_OEMCP,
            0,
            bytes.as_ptr(),
            bytes.len() as i32,
            buf.as_mut_ptr(),
            n,
        );
        String::from_utf16_lossy(&buf)
    }
}

/// Lance un programme sans fenêtre et renvoie sa sortie.
pub fn run(program: &str, args: &[&str]) -> Result<String, String> {
    let out = hidden(program)
        .args(args)
        .stdin(Stdio::null())
        .output()
        .map_err(|e| format!("{program} : {e}"))?;
    let so = decode_console(&out.stdout);
    if out.status.success() {
        Ok(so)
    } else {
        let se = decode_console(&out.stderr);
        let msg = format!("{} {}", so.trim(), se.trim()).trim().to_string();
        Err(if msg.is_empty() {
            format!("{program} a échoué (code {:?})", out.status.code())
        } else {
            msg
        })
    }
}

fn base64(data: &[u8]) -> String {
    const T: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut s = String::with_capacity(data.len() * 4 / 3 + 4);
    for c in data.chunks(3) {
        let b = [c[0], *c.get(1).unwrap_or(&0), *c.get(2).unwrap_or(&0)];
        let n = (b[0] as u32) << 16 | (b[1] as u32) << 8 | b[2] as u32;
        s.push(T[(n >> 18) as usize & 63] as char);
        s.push(T[(n >> 12) as usize & 63] as char);
        s.push(if c.len() > 1 { T[(n >> 6) as usize & 63] as char } else { '=' });
        s.push(if c.len() > 2 { T[n as usize & 63] as char } else { '=' });
    }
    s
}

pub fn base64_pub(data: &[u8]) -> String {
    base64(data)
}

fn clean_ps_err(s: &str) -> String {
    if !s.contains("CLIXML") {
        return s.trim().to_string();
    }
    let mut out = String::new();
    for part in s.split("<S S=\"Error\">").skip(1) {
        if let Some(end) = part.find("</S>") {
            out.push_str(&part[..end]);
        }
    }
    out.replace("_x000D_", "")
        .replace("_x000A_", " ")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&apos;", "'")
        .replace("&quot;", "\"")
        .replace("&amp;", "&")
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ")
}

/// Exécute un script PowerShell (sortie UTF-8). Les erreurs stoppent le script.
pub fn ps(script: &str) -> Result<String, String> {
    let full = format!(
        "[Console]::OutputEncoding=[Text.Encoding]::UTF8;$ProgressPreference='SilentlyContinue';$ErrorActionPreference='Stop';\n{script}"
    );
    let utf16: Vec<u8> = full.encode_utf16().flat_map(|u| u.to_le_bytes()).collect();
    let exe = system32("WindowsPowerShell\\v1.0\\powershell.exe");
    let out = hidden(&exe)
        .args([
            "-NoProfile",
            "-NonInteractive",
            "-ExecutionPolicy",
            "Bypass",
            "-EncodedCommand",
            &base64(&utf16),
        ])
        .stdin(Stdio::null())
        .output()
        .map_err(|e| format!("PowerShell : {e}"))?;
    let so = String::from_utf8_lossy(&out.stdout).trim().to_string();
    if out.status.success() {
        Ok(so)
    } else {
        let err = clean_ps_err(&String::from_utf8_lossy(&out.stderr));
        Err(if err.is_empty() { so } else { err })
    }
}

pub fn ps_json(script: &str) -> Result<serde_json::Value, String> {
    let out = ps(script)?;
    let start = out.find(['{', '[']).unwrap_or(0);
    serde_json::from_str(&out[start..]).map_err(|e| format!("Réponse illisible : {e}"))
}

/// Chaîne entre apostrophes pour PowerShell.
pub fn psq(s: &str) -> String {
    format!("'{}'", s.replace('\'', "''"))
}

/// Trouve le premier GUID (8-4-4-4-12) dans un texte.
pub fn find_guid(s: &str) -> Option<String> {
    let b = s.as_bytes();
    if b.len() < 36 {
        return None;
    }
    'outer: for i in 0..=b.len() - 36 {
        for (j, c) in b[i..i + 36].iter().enumerate() {
            let dash = matches!(j, 8 | 13 | 18 | 23);
            if dash {
                if *c != b'-' {
                    continue 'outer;
                }
            } else if !c.is_ascii_hexdigit() {
                continue 'outer;
            }
        }
        return Some(s[i..i + 36].to_lowercase());
    }
    None
}

// ---------------------------------------------------------------- droits

pub fn is_elevated() -> bool {
    use windows_sys::Win32::Foundation::CloseHandle;
    use windows_sys::Win32::Security::{
        GetTokenInformation, TokenElevation, TOKEN_ELEVATION, TOKEN_QUERY,
    };
    use windows_sys::Win32::System::Threading::{GetCurrentProcess, OpenProcessToken};
    unsafe {
        let mut token = std::ptr::null_mut();
        if OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &mut token) == 0 {
            return false;
        }
        let mut elev = TOKEN_ELEVATION { TokenIsElevated: 0 };
        let mut len = 0u32;
        let ok = GetTokenInformation(
            token,
            TokenElevation,
            &mut elev as *mut _ as *mut _,
            std::mem::size_of::<TOKEN_ELEVATION>() as u32,
            &mut len,
        );
        CloseHandle(token);
        ok != 0 && elev.TokenIsElevated != 0
    }
}

/// Relance BoostDrop avec les droits administrateur (fenêtre UAC).
pub fn relaunch_elevated(args: &str) -> bool {
    use windows_sys::Win32::UI::Shell::ShellExecuteW;
    use windows_sys::Win32::UI::WindowsAndMessaging::SW_SHOWNORMAL;
    let Ok(exe) = std::env::current_exe() else { return false };
    let exe = exe.to_string_lossy().to_string();
    let r = unsafe {
        ShellExecuteW(
            std::ptr::null_mut(),
            w("runas").as_ptr(),
            w(&exe).as_ptr(),
            w(args).as_ptr(),
            std::ptr::null(),
            SW_SHOWNORMAL,
        )
    };
    (r as isize) > 32
}

pub fn message_box(text: &str, title: &str) {
    use windows_sys::Win32::UI::WindowsAndMessaging::{MessageBoxW, MB_ICONINFORMATION, MB_OK};
    unsafe {
        MessageBoxW(
            std::ptr::null_mut(),
            w(text).as_ptr(),
            w(title).as_ptr(),
            MB_OK | MB_ICONINFORMATION,
        );
    }
}

/// Lance un programme avec les droits normaux de l'utilisateur (pas en admin),
/// en empruntant le jeton de l'Explorateur Windows.
pub fn run_as_user(app: &str, args: &str, cwd: Option<&str>) -> Result<(), String> {
    if !is_elevated() {
        let mut c = Command::new(app);
        if !args.is_empty() {
            c.raw_arg(args);
        }
        if let Some(d) = cwd {
            c.current_dir(d);
        }
        return c.spawn().map(|_| ()).map_err(|e| e.to_string());
    }
    use windows_sys::Win32::Foundation::CloseHandle;
    use windows_sys::Win32::Security::{
        DuplicateTokenEx, SecurityImpersonation, TokenPrimary, TOKEN_ADJUST_DEFAULT,
        TOKEN_ADJUST_SESSIONID, TOKEN_ASSIGN_PRIMARY, TOKEN_DUPLICATE, TOKEN_QUERY,
    };
    use windows_sys::Win32::System::Threading::{
        CreateProcessWithTokenW, OpenProcess, OpenProcessToken, PROCESS_INFORMATION,
        PROCESS_QUERY_LIMITED_INFORMATION, STARTUPINFOW,
    };
    use windows_sys::Win32::UI::WindowsAndMessaging::{GetShellWindow, GetWindowThreadProcessId};
    unsafe {
        let shell = GetShellWindow();
        if shell.is_null() {
            return Err("Explorateur Windows introuvable".into());
        }
        let mut pid = 0u32;
        GetWindowThreadProcessId(shell, &mut pid);
        let hproc = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, 0, pid);
        if hproc.is_null() {
            return Err("Accès à l'Explorateur refusé".into());
        }
        let mut tok = std::ptr::null_mut();
        let ok = OpenProcessToken(hproc, TOKEN_DUPLICATE, &mut tok);
        CloseHandle(hproc);
        if ok == 0 {
            return Err("Jeton utilisateur inaccessible".into());
        }
        let mut dup = std::ptr::null_mut();
        let ok = DuplicateTokenEx(
            tok,
            TOKEN_QUERY
                | TOKEN_ASSIGN_PRIMARY
                | TOKEN_DUPLICATE
                | TOKEN_ADJUST_DEFAULT
                | TOKEN_ADJUST_SESSIONID,
            std::ptr::null(),
            SecurityImpersonation,
            TokenPrimary,
            &mut dup,
        );
        CloseHandle(tok);
        if ok == 0 {
            return Err("Copie du jeton impossible".into());
        }
        let mut si: STARTUPINFOW = std::mem::zeroed();
        si.cb = std::mem::size_of::<STARTUPINFOW>() as u32;
        let mut pi: PROCESS_INFORMATION = std::mem::zeroed();
        let mut cmdline = w(&format!("\"{app}\" {args}"));
        let cwd_w = cwd.map(w);
        let ok = CreateProcessWithTokenW(
            dup,
            0,
            std::ptr::null(),
            cmdline.as_mut_ptr(),
            0,
            std::ptr::null(),
            cwd_w.as_ref().map(|v| v.as_ptr()).unwrap_or(std::ptr::null()),
            &si,
            &mut pi,
        );
        CloseHandle(dup);
        if ok == 0 {
            return Err(format!(
                "Lancement impossible ({})",
                std::io::Error::last_os_error()
            ));
        }
        CloseHandle(pi.hProcess);
        CloseHandle(pi.hThread);
        Ok(())
    }
}

/// Ouvre une adresse (site, lien steam://, page du Store) comme l'utilisateur.
pub fn open_target(target: &str) -> Result<(), String> {
    let explorer = format!(
        "{}\\explorer.exe",
        std::env::var("SystemRoot").unwrap_or_else(|_| "C:\\Windows".into())
    );
    run_as_user(&explorer, &format!("\"{target}\""), None)
}

// ---------------------------------------------------------------- fichiers d'état

pub fn data_dir() -> PathBuf {
    let base = std::env::var("ProgramData").unwrap_or_else(|_| "C:\\ProgramData".into());
    let d = PathBuf::from(base).join("BoostDrop");
    let _ = std::fs::create_dir_all(&d);
    d
}

pub fn load_json<T: DeserializeOwned + Default>(name: &str) -> T {
    std::fs::read(data_dir().join(name))
        .ok()
        .and_then(|b| serde_json::from_slice(&b).ok())
        .unwrap_or_default()
}

pub fn save_json<T: Serialize>(name: &str, v: &T) -> Result<(), String> {
    let path = data_dir().join(name);
    let tmp = path.with_extension("tmp");
    let data = serde_json::to_vec_pretty(v).map_err(|e| e.to_string())?;
    std::fs::write(&tmp, data).map_err(|e| e.to_string())?;
    std::fs::rename(&tmp, &path).map_err(|e| e.to_string())
}

pub fn env_path(var: &str) -> PathBuf {
    PathBuf::from(std::env::var(var).unwrap_or_default())
}

pub fn fmt_size(bytes: u64) -> String {
    let b = bytes as f64;
    if b >= 1e9 {
        format!("{:.1} Go", b / 1e9).replace('.', ",")
    } else if b >= 1e6 {
        format!("{:.0} Mo", b / 1e6)
    } else {
        format!("{:.0} Ko", (b / 1e3).max(1.0))
    }
}
