//! État de BoostDrop gardé sur le disque (C:\ProgramData\BoostDrop) :
//! réglages de l'app, mesures avant/après, historique des changements.

use crate::sys::Snapshot;
use crate::tweaks::Backup;
use crate::util;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::sync::Mutex;

static LOCK: Mutex<()> = Mutex::new(());

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(default)]
pub struct State {
    pub power_guid: Option<String>,
    /// Mesure prise à l'analyse, juste avant d'optimiser.
    pub before: Option<Snapshot>,
    /// Mesure prise après l'optimisation (après le redémarrage si demandé).
    pub after: Option<Snapshot>,
    /// Dernière mesure prise par l'analyse (devient « avant » quand on optimise).
    pub candidate: Option<Snapshot>,
    pub awaiting_reboot: bool,
    pub optimized_at: Option<u64>,
    pub last_score: Option<u32>,
    pub last_analysis: Option<u64>,
    /// Programmes au démarrage connus après la dernière optimisation.
    pub startup_baseline: Option<Vec<String>>,
    pub last_maintenance: Option<(u64, u64)>,
    pub maintenance_on: bool,
    /// Choix de ton pote pour le Booster : nom du processus -> fermer ou non.
    pub boost_rules: HashMap<String, bool>,
    pub manual_games: Vec<crate::games::Game>,
    pub hidden_games: Vec<String>,
}

pub fn get() -> State {
    let _g = LOCK.lock().unwrap_or_else(|e| e.into_inner());
    util::load_json("etat.json")
}

pub fn update<F: FnOnce(&mut State)>(f: F) {
    let _g = LOCK.lock().unwrap_or_else(|e| e.into_inner());
    let mut s: State = util::load_json("etat.json");
    f(&mut s);
    let _ = util::save_json("etat.json", &s);
}

// ---------------------------------------------------------------- historique

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct Entry {
    pub id: u64,
    pub item: String,
    pub family: String,
    pub title: String,
    pub at: u64,
    /// "applied" | "undone"
    pub status: String,
    /// "reversible" | "store" | "definitif"
    pub kind: String,
    pub backups: Vec<Backup>,
    #[serde(default)]
    pub store: Option<String>,
    #[serde(default)]
    pub note: Option<String>,
}

static HLOCK: Mutex<()> = Mutex::new(());

pub fn history() -> Vec<Entry> {
    let _g = HLOCK.lock().unwrap_or_else(|e| e.into_inner());
    util::load_json("historique.json")
}

pub fn history_update<R, F: FnOnce(&mut Vec<Entry>) -> R>(f: F) -> R {
    let _g = HLOCK.lock().unwrap_or_else(|e| e.into_inner());
    let mut h: Vec<Entry> = util::load_json("historique.json");
    let r = f(&mut h);
    let _ = util::save_json("historique.json", &h);
    r
}

pub fn add_entry(mut e: Entry) -> u64 {
    history_update(|h| {
        let id = h.iter().map(|x| x.id).max().unwrap_or(0) + 1;
        e.id = id;
        h.push(e);
        id
    })
}

/// Vrai si un changement de ce type est actuellement appliqué (et pas annulé).
pub fn is_applied(item: &str) -> bool {
    history().iter().any(|e| e.item == item && e.status == "applied")
}
