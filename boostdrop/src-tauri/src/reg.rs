//! Lecture / écriture du registre avec sauvegarde de la valeur d'avant.

use serde::{Deserialize, Serialize};
use winreg::enums::*;
use winreg::{RegKey, RegValue};

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq)]
pub enum Hive {
    HKCU,
    HKLM,
}

impl Hive {
    fn root(self) -> RegKey {
        RegKey::predef(match self {
            Hive::HKCU => HKEY_CURRENT_USER,
            Hive::HKLM => HKEY_LOCAL_MACHINE,
        })
    }
}

/// Valeur brute (type + octets), pour pouvoir tout remettre à l'identique.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct RawVal {
    pub vtype: u32,
    pub bytes: Vec<u8>,
}

#[derive(Clone, Copy, Debug)]
pub enum Want {
    Dword(u32),
    Sz(&'static str),
}

impl Want {
    pub fn raw(&self) -> RawVal {
        match self {
            Want::Dword(v) => RawVal { vtype: 4, bytes: v.to_le_bytes().to_vec() },
            Want::Sz(s) => RawVal { vtype: 1, bytes: sz_bytes(s) },
        }
    }
    pub fn matches(&self, cur: &Option<RawVal>) -> bool {
        let Some(c) = cur else { return false };
        match self {
            Want::Dword(v) => c.bytes.len() >= 4 && u32::from_le_bytes([c.bytes[0], c.bytes[1], c.bytes[2], c.bytes[3]]) == *v,
            Want::Sz(s) => raw_to_string(c).as_deref() == Some(*s),
        }
    }
}

pub fn sz_bytes(s: &str) -> Vec<u8> {
    s.encode_utf16().chain(std::iter::once(0)).flat_map(|u| u.to_le_bytes()).collect()
}

pub fn raw_to_string(r: &RawVal) -> Option<String> {
    if r.vtype != 1 && r.vtype != 2 {
        return None;
    }
    let u: Vec<u16> = r.bytes.chunks_exact(2).map(|c| u16::from_le_bytes([c[0], c[1]])).collect();
    Some(String::from_utf16_lossy(&u).trim_end_matches('\0').to_string())
}

pub fn raw_to_u32(r: &RawVal) -> Option<u32> {
    if r.bytes.len() >= 4 && (r.vtype == 4 || r.vtype == 3) {
        Some(u32::from_le_bytes([r.bytes[0], r.bytes[1], r.bytes[2], r.bytes[3]]))
    } else {
        raw_to_string(r).and_then(|s| s.trim().parse().ok())
    }
}

fn to_regtype(v: u32) -> RegType {
    match v {
        1 => REG_SZ,
        2 => REG_EXPAND_SZ,
        3 => REG_BINARY,
        4 => REG_DWORD,
        5 => REG_DWORD_BIG_ENDIAN,
        6 => REG_LINK,
        7 => REG_MULTI_SZ,
        11 => REG_QWORD,
        _ => REG_NONE,
    }
}

pub fn read(h: Hive, path: &str, name: &str) -> Option<RawVal> {
    let k = h.root().open_subkey_with_flags(path, KEY_READ | KEY_WOW64_64KEY).ok()?;
    let v = k.get_raw_value(name).ok()?;
    Some(RawVal { vtype: v.vtype.clone() as u32, bytes: v.bytes.to_vec() })
}

pub fn read_u32(h: Hive, path: &str, name: &str) -> Option<u32> {
    read(h, path, name).as_ref().and_then(raw_to_u32)
}

pub fn read_string(h: Hive, path: &str, name: &str) -> Option<String> {
    read(h, path, name).as_ref().and_then(raw_to_string)
}

pub fn write(h: Hive, path: &str, name: &str, v: &RawVal) -> Result<(), String> {
    let (k, _) = h
        .root()
        .create_subkey_with_flags(path, KEY_ALL_ACCESS | KEY_WOW64_64KEY)
        .map_err(|e| format!("Registre {path} : {}", nice_err(&e)))?;
    let val = RegValue { bytes: v.bytes.clone().into(), vtype: to_regtype(v.vtype) };
    k.set_raw_value(name, &val)
        .map_err(|e| format!("Registre {path}\\{name} : {}", nice_err(&e)))
}

pub fn delete(h: Hive, path: &str, name: &str) -> Result<(), String> {
    let Ok(k) = h.root().open_subkey_with_flags(path, KEY_ALL_ACCESS | KEY_WOW64_64KEY) else {
        return Ok(());
    };
    match k.delete_value(name) {
        Ok(_) => Ok(()),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(()),
        Err(e) => Err(format!("Registre {path}\\{name} : {}", nice_err(&e))),
    }
}

/// Remet une valeur telle qu'elle était (ou la supprime si elle n'existait pas).
pub fn restore(h: Hive, path: &str, name: &str, prev: &Option<RawVal>) -> Result<(), String> {
    match prev {
        Some(v) => write(h, path, name, v),
        None => delete(h, path, name),
    }
}

/// Liste les valeurs (nom, texte) d'une clé.
pub fn values(h: Hive, path: &str, wow32: bool) -> Vec<(String, String)> {
    let flag = if wow32 { KEY_WOW64_32KEY } else { KEY_WOW64_64KEY };
    let Ok(k) = h.root().open_subkey_with_flags(path, KEY_READ | flag) else { return vec![] };
    k.enum_values()
        .filter_map(|r| r.ok())
        .map(|(n, v)| {
            let raw = RawVal { vtype: v.vtype.clone() as u32, bytes: v.bytes.to_vec() };
            (n, raw_to_string(&raw).unwrap_or_default())
        })
        .collect()
}

pub fn subkeys(h: Hive, path: &str) -> Vec<String> {
    let Ok(k) = h.root().open_subkey_with_flags(path, KEY_READ | KEY_WOW64_64KEY) else { return vec![] };
    k.enum_keys().filter_map(|r| r.ok()).collect()
}

fn nice_err(e: &std::io::Error) -> String {
    if e.kind() == std::io::ErrorKind::PermissionDenied {
        "accès refusé (droits administrateur nécessaires)".into()
    } else {
        e.to_string()
    }
}
