//! Outil de test en ligne de commande (pas livré à ton pote).
//! bdcli analyze | health | games | startup | metrics | history | tips <jeu>
//! bdcli apply <id>... | undo <n> | undo-all | status <tweak> | boost-test <exe> <règle>

use boostdrop_lib::*;

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let cmd = args.first().map(String::as_str).unwrap_or("");
    let rest = &args[args.len().min(1)..];
    let out = match cmd {
        "analyze" => {
            let a = analysis::analyze(&|m, p| eprintln!("[{p:>3}%] {m}"));
            serde_json::to_string_pretty(&a.map(|a| {
                serde_json::json!({ "score": a.score, "ram_pct": a.ram_pct, "items": a.items, "done": a.done, "snapshot": a.snapshot, "warnings": a.warnings, "findings": a.findings, "hardware": a.hardware })
            }))
            .unwrap()
        }
        "health" => {
            let h = hardware::detect();
            match h {
                Ok(h) => serde_json::to_string_pretty(&serde_json::json!({ "hw": h, "findings": hardware::findings(&h, 0.0), "class": h.gpu_class() })).unwrap(),
                Err(e) => e,
            }
        }
        "games" => serde_json::to_string_pretty(
            &games::list().into_iter().map(|mut g| {
                g.icon = g.icon.map(|i| format!("{}…", &i[..30.min(i.len())]));
                g
            }).collect::<Vec<_>>(),
        )
        .unwrap(),
        "startup" => serde_json::to_string_pretty(&startup::list()).unwrap(),
        "metrics" => {
            let _ = sys::live();
            std::thread::sleep(std::time::Duration::from_millis(1000));
            serde_json::to_string_pretty(&serde_json::json!({ "live": sys::live(), "snapshot": sys::snapshot(startup::enabled_count(), sys::last_boot_ms(false)) })).unwrap()
        }
        "history" => serde_json::to_string_pretty(&state::history()).unwrap(),
        "tips" => serde_json::to_string_pretty(&games::tips(&rest.join(" "), "GPU test", "integrated")).unwrap(),
        "status" => rest
            .iter()
            .map(|id| match tweaks::find(id) {
                Some(t) => format!("{id}: applies={} done={}", tweaks::applies(t, sys_build()), tweaks::is_done(t)),
                None => format!("{id}: inconnu"),
            })
            .collect::<Vec<_>>()
            .join("\n"),
        "apply" => {
            let r = analysis::apply(rest, &Default::default(), &|m, p| eprintln!("[{p:>3}%] {m}"));
            serde_json::to_string_pretty(&r).unwrap()
        }
        "undo" => format!("{:?}", analysis::undo_entry(rest[0].parse().unwrap_or(0))),
        "undo-all" => serde_json::to_string_pretty(&analysis::undo_all()).unwrap(),
        "boost-rules" => serde_json::to_string_pretty(&booster::rules()).unwrap(),
        // bdcli boost-test <exe du jeu> <règle> : seule cette règle ferme quelque chose,
        // les réglages du Booster sont remis comme avant à la fin.
        "boost-test" => {
            let exe = rest.first().cloned().unwrap_or_default();
            let only = rest.get(1).cloned().unwrap_or_default();
            let saved = state::get().boost_rules.clone();
            for r in booster::RULES {
                booster::set_rule(r.key, r.key == only);
            }
            let (tx, rx) = std::sync::mpsc::channel::<booster::Status>();
            let tx = std::sync::Mutex::new(tx);
            let emit: std::sync::Arc<dyn Fn(booster::Status) + Send + Sync> = std::sync::Arc::new(move |s| {
                let _ = tx.lock().unwrap().send(s);
            });
            let res = booster::start(games::manual_from_exe(&exe), emit);
            if res.is_ok() {
                let mut last = String::new();
                for s in rx {
                    let line = format!("[{}] {} | fermés : {:?} | {} Mo", s.phase, s.message, s.closed, s.freed_mb);
                    if line != last {
                        eprintln!("{line}");
                        last = line;
                    }
                    if s.phase == "done" || s.phase == "error" {
                        break;
                    }
                }
            }
            state::update(|st| st.boost_rules = saved);
            format!("{res:?}")
        }
        _ => "commandes : analyze health games startup metrics history tips status apply undo undo-all boost-rules".into(),
    };
    println!("{out}");
}
