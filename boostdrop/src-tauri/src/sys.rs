//! Mesures du système : processus, fenêtres, services, jauges en direct, état "avant/après".

use crate::util::w;
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use std::sync::Mutex;
use windows_sys::Win32::Foundation::{CloseHandle, HWND, LPARAM};

// ---------------------------------------------------------------- processus

#[derive(Clone, Debug, Serialize)]
pub struct Proc {
    pub pid: u32,
    pub name: String,
    pub path: Option<String>,
    pub ws: u64,
}

pub fn processes(with_details: bool) -> Vec<Proc> {
    use windows_sys::Win32::System::Diagnostics::ToolHelp::{
        CreateToolhelp32Snapshot, Process32FirstW, Process32NextW, PROCESSENTRY32W, TH32CS_SNAPPROCESS,
    };
    let mut out = Vec::new();
    unsafe {
        let snap = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
        if snap.is_null() || snap as isize == -1 {
            return out;
        }
        let mut e: PROCESSENTRY32W = std::mem::zeroed();
        e.dwSize = std::mem::size_of::<PROCESSENTRY32W>() as u32;
        let mut ok = Process32FirstW(snap, &mut e);
        while ok != 0 {
            let len = e.szExeFile.iter().position(|c| *c == 0).unwrap_or(e.szExeFile.len());
            let name = String::from_utf16_lossy(&e.szExeFile[..len]);
            let pid = e.th32ProcessID;
            let (path, ws) = if with_details && pid > 4 { details(pid) } else { (None, 0) };
            out.push(Proc { pid, name, path, ws });
            ok = Process32NextW(snap, &mut e);
        }
        CloseHandle(snap);
    }
    out
}

fn details(pid: u32) -> (Option<String>, u64) {
    use windows_sys::Win32::System::ProcessStatus::{K32GetProcessMemoryInfo, PROCESS_MEMORY_COUNTERS};
    use windows_sys::Win32::System::Threading::{
        OpenProcess, QueryFullProcessImageNameW, PROCESS_QUERY_LIMITED_INFORMATION,
    };
    unsafe {
        let h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, 0, pid);
        if h.is_null() {
            return (None, 0);
        }
        let mut buf = [0u16; 1024];
        let mut len = buf.len() as u32;
        let path = if QueryFullProcessImageNameW(h, 0, buf.as_mut_ptr(), &mut len) != 0 {
            Some(String::from_utf16_lossy(&buf[..len as usize]))
        } else {
            None
        };
        let mut pmc: PROCESS_MEMORY_COUNTERS = std::mem::zeroed();
        pmc.cb = std::mem::size_of::<PROCESS_MEMORY_COUNTERS>() as u32;
        let ws = if K32GetProcessMemoryInfo(h, &mut pmc, pmc.cb) != 0 { pmc.WorkingSetSize as u64 } else { 0 };
        CloseHandle(h);
        (path, ws)
    }
}

/// PID des programmes qui ont une vraie fenêtre ouverte à l'écran.
pub fn windowed_pids() -> HashSet<u32> {
    use windows_sys::Win32::UI::WindowsAndMessaging::{
        EnumWindows, GetWindow, GetWindowTextLengthW, GetWindowThreadProcessId, IsWindowVisible, GW_OWNER,
    };
    unsafe extern "system" fn cb(hwnd: HWND, lp: LPARAM) -> i32 {
        let set = &mut *(lp as *mut HashSet<u32>);
        if IsWindowVisible(hwnd) != 0 && GetWindowTextLengthW(hwnd) > 0 && GetWindow(hwnd, GW_OWNER).is_null() {
            let mut pid = 0u32;
            GetWindowThreadProcessId(hwnd, &mut pid);
            set.insert(pid);
        }
        1
    }
    let mut set: HashSet<u32> = HashSet::new();
    unsafe {
        EnumWindows(Some(cb), &mut set as *mut _ as LPARAM);
    }
    set
}

/// Demande poliment à un programme de se fermer (comme cliquer sur la croix).
pub fn close_windows_of(pids: &HashSet<u32>) {
    use windows_sys::Win32::UI::WindowsAndMessaging::{EnumWindows, GetWindowThreadProcessId, PostMessageW, WM_CLOSE};
    unsafe extern "system" fn cb(hwnd: HWND, lp: LPARAM) -> i32 {
        let set = &*(lp as *const HashSet<u32>);
        let mut pid = 0u32;
        GetWindowThreadProcessId(hwnd, &mut pid);
        if set.contains(&pid) {
            PostMessageW(hwnd, WM_CLOSE, 0, 0);
        }
        1
    }
    unsafe {
        EnumWindows(Some(cb), pids as *const _ as LPARAM);
    }
}

pub fn kill(pid: u32) -> bool {
    use windows_sys::Win32::System::Threading::{OpenProcess, TerminateProcess, PROCESS_TERMINATE};
    unsafe {
        let h = OpenProcess(PROCESS_TERMINATE, 0, pid);
        if h.is_null() {
            return false;
        }
        let ok = TerminateProcess(h, 0) != 0;
        CloseHandle(h);
        ok
    }
}

pub fn set_high_priority(pid: u32) -> bool {
    use windows_sys::Win32::System::Threading::{
        OpenProcess, SetPriorityClass, HIGH_PRIORITY_CLASS, PROCESS_SET_INFORMATION,
    };
    unsafe {
        let h = OpenProcess(PROCESS_SET_INFORMATION, 0, pid);
        if h.is_null() {
            return false;
        }
        let ok = SetPriorityClass(h, HIGH_PRIORITY_CLASS) != 0;
        CloseHandle(h);
        ok
    }
}

pub fn running_services() -> u32 {
    use windows_sys::Win32::System::Services::{
        CloseServiceHandle, EnumServicesStatusExW, OpenSCManagerW, SC_ENUM_PROCESS_INFO,
        SC_MANAGER_ENUMERATE_SERVICE, SERVICE_ACTIVE, SERVICE_WIN32,
    };
    unsafe {
        let scm = OpenSCManagerW(std::ptr::null(), std::ptr::null(), SC_MANAGER_ENUMERATE_SERVICE);
        if scm.is_null() {
            return 0;
        }
        let mut needed = 0u32;
        let mut count = 0u32;
        let mut resume = 0u32;
        EnumServicesStatusExW(
            scm, SC_ENUM_PROCESS_INFO, SERVICE_WIN32, SERVICE_ACTIVE,
            std::ptr::null_mut(), 0, &mut needed, &mut count, &mut resume, std::ptr::null(),
        );
        let mut buf = vec![0u8; needed as usize + 1024];
        resume = 0;
        let ok = EnumServicesStatusExW(
            scm, SC_ENUM_PROCESS_INFO, SERVICE_WIN32, SERVICE_ACTIVE,
            buf.as_mut_ptr(), buf.len() as u32, &mut needed, &mut count, &mut resume, std::ptr::null(),
        );
        CloseServiceHandle(scm);
        if ok != 0 { count } else { 0 }
    }
}

// ---------------------------------------------------------------- mémoire, disque, alimentation

pub struct Mem {
    pub total: u64,
    pub avail: u64,
}

pub fn memory() -> Mem {
    use windows_sys::Win32::System::SystemInformation::{GlobalMemoryStatusEx, MEMORYSTATUSEX};
    unsafe {
        let mut m: MEMORYSTATUSEX = std::mem::zeroed();
        m.dwLength = std::mem::size_of::<MEMORYSTATUSEX>() as u32;
        GlobalMemoryStatusEx(&mut m);
        Mem { total: m.ullTotalPhys, avail: m.ullAvailPhys }
    }
}

pub fn system_drive() -> String {
    std::env::var("SystemDrive").unwrap_or_else(|_| "C:".into())
}

/// (libre, total) en octets pour le disque de Windows.
pub fn disk_space() -> (u64, u64) {
    use windows_sys::Win32::Storage::FileSystem::GetDiskFreeSpaceExW;
    let root = w(&format!("{}\\", system_drive()));
    let (mut free, mut total, mut tfree) = (0u64, 0u64, 0u64);
    unsafe {
        GetDiskFreeSpaceExW(root.as_ptr(), &mut free, &mut total, &mut tfree);
    }
    (tfree, total)
}

pub fn uptime_secs() -> u64 {
    unsafe { windows_sys::Win32::System::SystemInformation::GetTickCount64() / 1000 }
}

/// (sur secteur, a une batterie)
pub fn power_status() -> (bool, bool) {
    use windows_sys::Win32::System::Power::{GetSystemPowerStatus, SYSTEM_POWER_STATUS};
    unsafe {
        let mut s: SYSTEM_POWER_STATUS = std::mem::zeroed();
        if GetSystemPowerStatus(&mut s) == 0 {
            return (true, false);
        }
        let has_battery = s.BatteryFlag != 128 && s.BatteryFlag != 255;
        (s.ACLineStatus != 0, has_battery)
    }
}

// ---------------------------------------------------------------- jauges en direct

struct Pdh {
    q: *mut core::ffi::c_void,
    cpu: *mut core::ffi::c_void,
    disk: *mut core::ffi::c_void,
}
unsafe impl Send for Pdh {}

static PDH: Mutex<Option<Pdh>> = Mutex::new(None);

fn pdh_init() -> Option<Pdh> {
    use windows_sys::Win32::System::Performance::{PdhAddEnglishCounterW, PdhCollectQueryData, PdhOpenQueryW};
    unsafe {
        let mut q = std::ptr::null_mut();
        if PdhOpenQueryW(std::ptr::null(), 0, &mut q) != 0 {
            return None;
        }
        let mut cpu = std::ptr::null_mut();
        if PdhAddEnglishCounterW(q, w("\\Processor Information(_Total)\\% Processor Utility").as_ptr(), 0, &mut cpu) != 0 {
            PdhAddEnglishCounterW(q, w("\\Processor(_Total)\\% Processor Time").as_ptr(), 0, &mut cpu);
        }
        let mut disk = std::ptr::null_mut();
        PdhAddEnglishCounterW(q, w("\\PhysicalDisk(_Total)\\% Idle Time").as_ptr(), 0, &mut disk);
        PdhCollectQueryData(q);
        Some(Pdh { q, cpu, disk })
    }
}

fn pdh_value(c: *mut core::ffi::c_void) -> Option<f64> {
    use windows_sys::Win32::System::Performance::{
        PdhGetFormattedCounterValue, PDH_FMT_COUNTERVALUE, PDH_FMT_DOUBLE,
    };
    if c.is_null() {
        return None;
    }
    unsafe {
        let mut v: PDH_FMT_COUNTERVALUE = std::mem::zeroed();
        if PdhGetFormattedCounterValue(c, PDH_FMT_DOUBLE | 0x0000_8000, std::ptr::null_mut(), &mut v) == 0 {
            Some(v.Anonymous.doubleValue)
        } else {
            None
        }
    }
}

#[derive(Serialize)]
pub struct Live {
    pub cpu: f64,
    pub ram: f64,
    pub ram_used_gb: f64,
    pub ram_total_gb: f64,
    pub disk: f64,
    pub c_free_gb: f64,
    pub c_total_gb: f64,
}

pub fn live() -> Live {
    use windows_sys::Win32::System::Performance::PdhCollectQueryData;
    let mut g = PDH.lock().unwrap();
    if g.is_none() {
        *g = pdh_init();
        std::thread::sleep(std::time::Duration::from_millis(250));
    }
    let (mut cpu, mut disk) = (0.0, 0.0);
    if let Some(p) = g.as_ref() {
        unsafe { PdhCollectQueryData(p.q) };
        cpu = pdh_value(p.cpu).unwrap_or(0.0).clamp(0.0, 100.0);
        disk = pdh_value(p.disk).map(|idle| 100.0 - idle.clamp(0.0, 100.0)).unwrap_or(0.0);
    }
    let m = memory();
    let (free, total) = disk_space();
    let used = m.total.saturating_sub(m.avail);
    Live {
        cpu,
        ram: if m.total > 0 { used as f64 * 100.0 / m.total as f64 } else { 0.0 },
        ram_used_gb: used as f64 / 1073741824.0,
        ram_total_gb: m.total as f64 / 1073741824.0,
        disk,
        c_free_gb: free as f64 / 1e9,
        c_total_gb: total as f64 / 1e9,
    }
}

// ---------------------------------------------------------------- état "avant / après"

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
pub struct Snapshot {
    pub at: u64,
    pub uptime_s: u64,
    pub ram_total_mb: u64,
    pub ram_used_mb: u64,
    /// RAM prise par tout ce qui tourne en fond (sans les programmes ouverts à l'écran)
    pub ram_bg_mb: u64,
    pub processes: u32,
    pub bg_processes: u32,
    pub services: u32,
    pub startup: u32,
    pub c_free_mb: u64,
    pub boot_ms: Option<u64>,
}

pub fn snapshot(startup_count: u32, boot_ms: Option<u64>) -> Snapshot {
    let procs = processes(true);
    let windowed = windowed_pids();
    // Un programme "à l'écran" compte avec tous ses processus (ex. les onglets de Chrome).
    let fg_names: HashSet<String> = procs
        .iter()
        .filter(|p| windowed.contains(&p.pid))
        .map(|p| p.name.to_lowercase())
        .filter(|n| n != "explorer.exe" && n != "applicationframehost.exe" && n != "textinputhost.exe")
        .collect();
    let mut fg_ws = 0u64;
    let mut fg_count = 0u32;
    let mut per_name: HashMap<String, u32> = HashMap::new();
    for p in &procs {
        let n = p.name.to_lowercase();
        *per_name.entry(n.clone()).or_default() += 1;
        if fg_names.contains(&n) {
            fg_ws += p.ws;
            fg_count += 1;
        }
    }
    let m = memory();
    let used = m.total.saturating_sub(m.avail);
    let (free, _) = disk_space();
    Snapshot {
        at: crate::util::now(),
        uptime_s: uptime_secs(),
        ram_total_mb: m.total / 1048576,
        ram_used_mb: used / 1048576,
        ram_bg_mb: used.saturating_sub(fg_ws) / 1048576,
        processes: procs.len() as u32,
        bg_processes: (procs.len() as u32).saturating_sub(fg_count),
        services: running_services(),
        startup: startup_count,
        c_free_mb: free / 1048576,
        boot_ms,
    }
}

/// Durée du dernier démarrage de Windows (journal "Diagnostics-Performance").
pub fn last_boot_ms(current_only: bool) -> Option<u64> {
    let script = r#"
$e = Get-WinEvent -FilterHashtable @{LogName='Microsoft-Windows-Diagnostics-Performance/Operational'; Id=100} -MaxEvents 1
$x = [xml]$e.ToXml()
$v = ($x.Event.EventData.Data | Where-Object { $_.Name -eq 'BootTime' }).'#text'
"$v|$(([DateTimeOffset]$e.TimeCreated).ToUnixTimeSeconds())"
"#;
    let out = crate::util::ps(script).ok()?;
    let (ms, at) = out.trim().split_once('|')?;
    let ms: u64 = ms.trim().parse().ok()?;
    let at: f64 = at.trim().replace(',', ".").parse().ok()?;
    // Le démarrage mesuré doit être celui de cette session Windows.
    let boot_at = crate::util::now().saturating_sub(uptime_secs());
    if current_only && (at as u64) + 600 < boot_at {
        return None;
    }
    Some(ms)
}
