//! Analyse du PC, application des changements, historique et annulation.

use crate::cleanup;
use crate::hardware::{self, Finding, Hardware};
use crate::state::{self, Entry};
use crate::startup;
use crate::sys::{self, Snapshot};
use crate::tweaks::{self, On, FAM_FOND, FAM_NET};
use crate::util;
use serde::Serialize;
use std::collections::HashMap;

#[derive(Serialize, Clone, Debug)]
pub struct Item {
    pub id: String,
    pub family: &'static str,
    pub title: String,
    pub detail: String,
    pub checked: bool,
    pub reboot: bool,
    /// "reversible" | "store" | "definitif"
    pub kind: &'static str,
    pub size: Option<u64>,
    pub tag: Option<String>,
}

#[derive(Serialize)]
pub struct Analysis {
    pub at: u64,
    pub hardware: Hardware,
    pub findings: Vec<Finding>,
    pub price_note: &'static str,
    pub items: Vec<Item>,
    pub done: HashMap<&'static str, u32>,
    pub score: u32,
    pub snapshot: Snapshot,
    pub ram_pct: f64,
    pub warnings: Vec<String>,
}

pub type Progress<'a> = &'a dyn Fn(&str, u32);

pub fn analyze(progress: Progress) -> Result<Analysis, String> {
    progress("Détection du matériel…", 5);
    let hw_thread = std::thread::spawn(hardware::detect);
    let appx_thread = std::thread::spawn(|| util::ps_json(cleanup::APPX_SCRIPT));
    let boot_thread = std::thread::spawn(|| sys::last_boot_ms(false));

    let mut items: Vec<Item> = vec![];
    let mut done: HashMap<&'static str, u32> = HashMap::new();
    let mut warnings = vec![];

    // Réglages du catalogue
    progress("Vérification des réglages de Windows…", 20);
    let build = crate::sys_build();
    let mut if_hdd: Vec<usize> = vec![];
    for t in tweaks::CATALOG {
        if !tweaks::applies(t, build) {
            continue;
        }
        if tweaks::is_done(t) {
            *done.entry(t.family).or_default() += 1;
            continue;
        }
        if t.on == On::IfHdd {
            if_hdd.push(items.len());
        }
        items.push(Item {
            id: format!("tw:{}", t.id),
            family: t.family,
            title: t.title.into(),
            detail: t.detail.into(),
            checked: t.on == On::Yes,
            reboot: t.reboot,
            kind: "reversible",
            size: None,
            tag: None,
        });
    }

    // Programmes au démarrage
    progress("Programmes au démarrage…", 35);
    let entries = startup::list();
    let startup_on = entries.iter().filter(|e| e.enabled).count() as u32;
    for e in &entries {
        if !e.enabled || e.category == "systeme" {
            continue;
        }
        let inutile = e.category == "inutile";
        items.push(Item {
            id: format!("st:{}", e.id),
            family: FAM_FOND,
            title: format!("Ne plus lancer « {} » au démarrage", e.label),
            detail: if inutile {
                "Se lance à chaque allumage pour rien. Il s'ouvrira toujours quand ton pote cliquera dessus.".into()
            } else {
                "À toi de voir : s'il est décoché, il continue de se lancer tout seul à l'allumage.".into()
            },
            checked: inutile,
            reboot: true,
            kind: "reversible",
            size: None,
            tag: Some(if inutile { "Inutile au démarrage".into() } else { "Au choix".into() }),
        });
    }
    *done.entry("demarrage").or_default() += entries.iter().filter(|e| !e.enabled).count() as u32;

    // Nettoyage
    progress("Calcul de la place à libérer…", 50);
    for t in cleanup::targets() {
        let size = cleanup::size_of(&t);
        if size < 20 * 1024 * 1024 {
            continue;
        }
        items.push(Item {
            id: format!("cl:{}", t.id),
            family: FAM_NET,
            title: format!("{} — {}", t.title, util::fmt_size(size)),
            detail: t.detail.into(),
            checked: t.on,
            reboot: false,
            kind: "definitif",
            size: Some(size),
            tag: None,
        });
    }
    let rb = cleanup::recycle_bin_size();
    if rb > 20 * 1024 * 1024 {
        items.push(Item {
            id: "cl:recycle".into(),
            family: FAM_NET,
            title: format!("Vider la corbeille — {}", util::fmt_size(rb)),
            detail: "Les fichiers de la corbeille sont supprimés pour de bon. Vérifie qu'il n'y a rien dedans à récupérer.".into(),
            checked: true,
            reboot: false,
            kind: "definitif",
            size: Some(rb),
            tag: None,
        });
    }

    // Applis préinstallées
    progress("Applis préinstallées…", 65);
    match appx_thread.join().unwrap_or_else(|_| Err("analyse interrompue".into())) {
        Ok(v) => {
            for a in cleanup::installed_bloat(&v) {
                items.push(Item {
                    id: format!("ax:{}", a.name),
                    family: FAM_FOND,
                    title: format!("Désinstaller « {} »", a.label),
                    detail: if a.on {
                        "Appli préinstallée par Windows ou le fabricant, souvent avec des pubs. Elle se réinstalle depuis le Microsoft Store si besoin.".into()
                    } else {
                        "Utile pour certains : décochée par défaut. Elle se réinstalle depuis le Microsoft Store si besoin.".into()
                    },
                    checked: a.on,
                    reboot: false,
                    kind: "store",
                    size: None,
                    tag: Some("Appli préinstallée".into()),
                });
            }
        }
        Err(e) => warnings.push(format!("Liste des applis préinstallées indisponible : {e}")),
    }

    progress("Bilan de santé…", 80);
    let hw = match hw_thread.join().unwrap_or_else(|_| Err("analyse interrompue".into())) {
        Ok(h) => h,
        Err(e) => {
            warnings.push(format!("Détection du matériel incomplète : {e}"));
            Hardware::default()
        }
    };
    let on_hdd = hw.system_on_hdd();
    for i in if_hdd {
        items[i].checked = on_hdd;
        items[i].tag = Some(if on_hdd { "Conseillé : Windows est sur un disque dur".into() } else { "Peu utile sur un SSD".into() });
    }

    progress("Mesure de l'état actuel…", 90);
    let boot = boot_thread.join().ok().flatten();
    let snapshot = sys::snapshot(startup_on, boot);
    let ram_pct = if snapshot.ram_total_mb > 0 { snapshot.ram_used_mb as f64 * 100.0 / snapshot.ram_total_mb as f64 } else { 0.0 };
    let findings = hardware::findings(&hw, ram_pct);
    let pending = items.iter().filter(|i| i.checked && i.family != FAM_NET).count() as u32;
    let score = hardware::score(&hw, ram_pct, pending, startup_on);

    let snap = snapshot.clone();
    state::update(|s| {
        s.last_score = Some(score);
        s.last_analysis = Some(util::now());
        if !s.awaiting_reboot {
            s.candidate = Some(snap);
        }
    });
    progress("Terminé", 100);
    Ok(Analysis { at: util::now(), hardware: hw, findings, price_note: hardware::PRICE_NOTE, items, done, score, snapshot, ram_pct, warnings })
}

// ---------------------------------------------------------------- application

#[derive(Serialize, Clone, Debug)]
pub struct ItemResult {
    pub id: String,
    pub title: String,
    pub ok: bool,
    pub error: Option<String>,
    pub note: Option<String>,
}

#[derive(Serialize, Debug)]
pub struct ApplyReport {
    pub results: Vec<ItemResult>,
    pub freed: u64,
    pub reboot: bool,
    pub applied: u32,
    pub failed: u32,
    pub before: Option<Snapshot>,
    pub now: Snapshot,
}

fn entry(item: &str, family: &str, title: &str, kind: &str, backups: Vec<tweaks::Backup>) -> Entry {
    Entry {
        id: 0,
        item: item.into(),
        family: family.into(),
        title: title.into(),
        at: util::now(),
        status: "applied".into(),
        kind: kind.into(),
        backups,
        store: None,
        note: None,
    }
}

pub fn apply(ids: &[String], titles: &HashMap<String, String>, progress: Progress) -> ApplyReport {
    let mut results = vec![];
    let mut freed = 0u64;
    let mut reboot = false;
    let n = ids.len().max(1);
    let targets = cleanup::targets();
    for (i, id) in ids.iter().enumerate() {
        let title = titles.get(id).cloned().unwrap_or_else(|| {
            id.strip_prefix("tw:").and_then(tweaks::find).map(|t| t.title.to_string()).unwrap_or_else(|| id.clone())
        });
        progress(&title, ((i * 100) / n) as u32);
        let (kind, rest) = id.split_once(':').unwrap_or(("", id));
        let mut note = None;
        let res: Result<(), String> = match kind {
            "tw" => match tweaks::find(rest) {
                Some(t) => tweaks::apply(t).map(|b| {
                    if t.reboot {
                        reboot = true;
                    }
                    if !b.is_empty() {
                        state::add_entry(entry(id, t.family, t.title, "reversible", b));
                    }
                }),
                None => Err("Réglage inconnu".into()),
            },
            "st" => match startup::find(rest) {
                Some(e) => startup::disable(&e).map(|b| {
                    reboot = true;
                    state::add_entry(entry(id, FAM_FOND, &format!("« {} » ne se lance plus au démarrage", e.label), "reversible", vec![b]));
                }),
                None => Err("Ce programme n'est plus dans la liste du démarrage".into()),
            },
            "ax" => cleanup::remove_app(rest).map(|pfn| {
                let mut e = entry(id, FAM_FOND, &title.replace("Désinstaller", "Désinstallé :"), "store", vec![]);
                e.store = Some(pfn);
                state::add_entry(e);
            }),
            "cl" => {
                let (f, nt) = if rest == "recycle" {
                    (cleanup::empty_recycle_bin(), None)
                } else if let Some(t) = targets.iter().find(|t| t.id == rest) {
                    cleanup::clean(t)
                } else {
                    (0, Some("Rien à nettoyer".to_string()))
                };
                freed += f;
                note = Some(match nt {
                    Some(x) => format!("{} libérés. {x}", util::fmt_size(f)),
                    None => format!("{} libérés", util::fmt_size(f)),
                });
                let mut e = entry(id, FAM_NET, title.split(" — ").next().unwrap_or(&title), "definitif", vec![]);
                e.note = note.clone();
                state::add_entry(e);
                Ok(())
            }
            _ => Err("Changement inconnu".into()),
        };
        results.push(ItemResult { id: id.clone(), title, ok: res.is_ok(), error: res.err(), note });
    }
    progress("Vidage du cache DNS…", 99);
    let _ = util::run(&util::system32("ipconfig.exe"), &["/flushdns"]);

    let applied = results.iter().filter(|r| r.ok).count() as u32;
    let failed = results.len() as u32 - applied;
    let baseline: Vec<String> = startup::list().into_iter().filter(|e| e.enabled).map(|e| e.id).collect();
    let now = sys::snapshot(baseline.len() as u32, None);
    let mut before = None;
    state::update(|s| {
        if !s.awaiting_reboot || s.before.is_none() {
            s.before = s.candidate.clone();
        }
        before = s.before.clone();
        s.after = None;
        s.awaiting_reboot = applied > 0;
        s.optimized_at = Some(util::now());
        s.startup_baseline = Some(baseline);
    });
    if applied > 0 {
        let _ = crate::tools::schedule_after_reboot();
    }
    progress("Terminé", 100);
    ApplyReport { results, freed, reboot, applied, failed, before, now }
}

// ---------------------------------------------------------------- annulation

#[derive(Serialize)]
pub struct UndoReport {
    pub undone: u32,
    pub errors: Vec<String>,
    pub store: Vec<(String, String)>,
}

pub fn undo_entry(id: u64) -> Result<(), String> {
    let e = state::history().into_iter().find(|e| e.id == id).ok_or("Changement introuvable")?;
    if e.status != "applied" {
        return Err("Déjà annulé".into());
    }
    match e.kind.as_str() {
        "reversible" => {
            let r = tweaks::undo(&e.backups);
            state::history_update(|h| {
                if let Some(x) = h.iter_mut().find(|x| x.id == id) {
                    x.status = "undone".into();
                    if let Err(err) = &r {
                        x.note = Some(format!("Annulé en partie : {err}"));
                    }
                }
            });
            if e.item.starts_with("st:") {
                let baseline: Vec<String> = startup::list().into_iter().filter(|e| e.enabled).map(|e| e.id).collect();
                state::update(|s| s.startup_baseline = Some(baseline));
            }
            r
        }
        "store" => {
            if let Some(pfn) = &e.store {
                util::open_target(&format!("ms-windows-store://pdp/?PFN={pfn}"))?;
            }
            Ok(())
        }
        _ => Err("Ce nettoyage ne peut pas être annulé (fichiers supprimés).".into()),
    }
}

/// Remet tout comme avant (sauf les fichiers supprimés et les applis à réinstaller).
pub fn undo_all() -> UndoReport {
    let mut rep = UndoReport { undone: 0, errors: vec![], store: vec![] };
    let mut list = state::history();
    list.sort_by(|a, b| b.id.cmp(&a.id));
    for e in list.into_iter().filter(|e| e.status == "applied") {
        match e.kind.as_str() {
            "reversible" => match undo_entry(e.id) {
                Ok(()) => rep.undone += 1,
                Err(err) => rep.errors.push(format!("{} : {err}", e.title)),
            },
            "store" => rep.store.push((e.title.clone(), e.store.clone().unwrap_or_default())),
            _ => {}
        }
    }
    state::update(|s| {
        s.awaiting_reboot = false;
        s.optimized_at = None;
        s.before = None;
        s.after = None;
    });
    crate::tools::cancel_after_reboot();
    rep
}

// ---------------------------------------------------------------- avant / après

#[derive(Serialize)]
pub struct Comparison {
    pub before: Option<Snapshot>,
    pub after: Option<Snapshot>,
    pub awaiting_reboot: bool,
    pub optimized_at: Option<u64>,
}

pub fn comparison() -> Comparison {
    let s = state::get();
    Comparison { before: s.before, after: s.after, awaiting_reboot: s.awaiting_reboot, optimized_at: s.optimized_at }
}

/// Après le redémarrage : on laisse Windows finir de démarrer, puis on mesure.
pub fn measure_after_reboot(progress: Progress) -> Comparison {
    crate::tools::cancel_after_reboot();
    let target = 150u64;
    loop {
        let up = sys::uptime_secs();
        if up >= target {
            break;
        }
        progress("On laisse Windows finir de démarrer…", ((up * 100) / target) as u32);
        std::thread::sleep(std::time::Duration::from_secs(2));
    }
    progress("Mesure…", 100);
    let boot = sys::last_boot_ms(true);
    let snap = sys::snapshot(startup::enabled_count(), boot);
    state::update(|s| {
        s.after = Some(snap);
        s.awaiting_reboot = false;
    });
    comparison()
}

/// Nouveaux programmes ajoutés au démarrage depuis la dernière optimisation.
pub fn startup_news() -> Vec<String> {
    let Some(base) = state::get().startup_baseline else { return vec![] };
    startup::list()
        .into_iter()
        .filter(|e| e.enabled && e.category != "systeme" && !base.contains(&e.id))
        .map(|e| e.label)
        .collect()
}
