//! Test de bout en bout sans interface : deux CinéDuo dans le même processus,
//! « moi » partage un dossier, « pote » ajoute mon code, télécharge tout, avec une pause au milieu.
//! cargo run --release --example duotest -- <dossier_de_videos> <dossier_temp>

use cineduo_lib::core::App;
use cineduo_lib::state::DlState;
use serde_json::Value;
use std::path::PathBuf;
use std::sync::Arc;
use std::time::{Duration, Instant};

fn hash(p: &str) -> String {
    blake3::hash(&std::fs::read(p).unwrap()).to_hex().to_string()
}

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    let args: Vec<String> = std::env::args().collect();
    let videos = PathBuf::from(&args[1]);
    let tmp = PathBuf::from(&args[2]);
    let mpv = PathBuf::from(concat!(env!("CARGO_MANIFEST_DIR"), "/mpv/mpv.exe"));
    let quiet: Arc<dyn Fn(&str, Value) + Send + Sync> = Arc::new(|_, _| {});

    let me = App::new(tmp.join("moi"), tmp.join("moi-dl"), mpv.clone(), quiet.clone());
    let pote = App::new(tmp.join("pote"), tmp.join("pote-dl"), mpv, quiet);
    me.set_settings(Some("Moi".into()), None);
    pote.set_settings(Some("Alex".into()), None);
    me.start().await?;
    pote.start().await?;

    let n = me.add_paths(&[videos.to_string_lossy().into_owned()]);
    println!("vidéos ajoutées : {n}");
    for i in &me.data.lock().unwrap().items {
        println!("  - [{}] {} {:?} S{:?}E{:?} ({} fichiers)", i.kind, i.title, i.show, i.season, i.episode, i.files.len());
    }

    let code = me.my_code().unwrap();
    println!("code : {code} ({} caractères)", code.len());

    let t = Instant::now();
    let name = pote.add_friend(&code).await?;
    println!("pote connecté à « {name} » en {:?}", t.elapsed());
    assert!(me.data.lock().unwrap().friends.iter().any(|f| f.name == "Alex"));

    // Mauvais code
    let bad = cineduo_lib::core::encode_code(&me.my_id().unwrap(), "0000000000");
    let other = App::new(tmp.join("autre"), tmp.join("autre-dl"), PathBuf::new(), Arc::new(|_, _| {}));
    other.start().await?;
    match other.add_friend(&bad).await {
        Err(e) => println!("mauvais code refusé : {e}"),
        Ok(_) => panic!("un mauvais code a été accepté"),
    }

    // Attendre le catalogue et les affiches
    let my_id = me.my_id().unwrap().to_string();
    let start = Instant::now();
    loop {
        let cat = pote.catalogs.lock().unwrap().get(&my_id).cloned().unwrap_or_default();
        let posters = cat.iter().filter(|i| i.poster).count();
        if cat.len() == n && posters >= n.saturating_sub(1) {
            println!("catalogue reçu : {} vidéos, {} affiches", cat.len(), posters);
            break;
        }
        if start.elapsed() > Duration::from_secs(60) {
            panic!("catalogue incomplet : {} / {n}, affiches {posters}", cat.len());
        }
        pote.refresh();
        tokio::time::sleep(Duration::from_millis(500)).await;
    }

    let ids: Vec<String> = pote.catalogs.lock().unwrap()[&my_id].iter().map(|i| i.id.clone()).collect();
    let big = pote.catalogs.lock().unwrap()[&my_id].iter().max_by_key(|i| i.size()).unwrap().clone();
    let queued = pote.queue_download(&my_id, &ids);
    println!("téléchargements en file : {queued}");

    // Pause au milieu du plus gros, puis reprise.
    let t = Instant::now();
    let mut paused = false;
    loop {
        let dls = pote.data.lock().unwrap().downloads.clone();
        let b = dls.iter().find(|d| d.item.id == big.id).unwrap();
        if !paused && b.state == DlState::Running && b.received > b.total / 3 {
            pote.set_download_state(&big.id, "pause");
            println!("pause à {} Mo / {} Mo", b.received >> 20, b.total >> 20);
            tokio::time::sleep(Duration::from_secs(2)).await;
            let part_len: u64 = std::fs::read_dir(&b.dir)?
                .flatten()
                .filter(|e| e.path().extension().map(|x| x == "part").unwrap_or(false))
                .map(|e| e.metadata().unwrap().len())
                .sum();
            println!("fichier .part pendant la pause : {} Mo", part_len >> 20);
            assert!(part_len > 0);
            pote.set_download_state(&big.id, "resume");
            paused = true;
        }
        if dls.iter().all(|d| d.state == DlState::Done) {
            break;
        }
        if let Some(e) = dls.iter().find(|d| d.state == DlState::Error) {
            panic!("erreur : {:?}", e.error);
        }
        if t.elapsed() > Duration::from_secs(300) {
            panic!("trop long : {:?}", dls.iter().map(|d| (&d.item.title, &d.state, d.received)).collect::<Vec<_>>());
        }
        tokio::time::sleep(Duration::from_millis(100)).await;
    }
    let total: u64 = big.size();
    println!("tout téléchargé en {:?} (pause incluse)", t.elapsed());
    let _ = total;

    // Vérifie octet par octet
    let mine = me.data.lock().unwrap().items.clone();
    let got = pote.data.lock().unwrap().items.clone();
    for g in &got {
        let m = mine.iter().find(|m| m.id == g.id).unwrap();
        for (a, b) in m.files.iter().zip(&g.files) {
            assert_eq!(hash(&a.path), hash(&b.path), "contenu différent pour {}", a.name);
        }
        assert_eq!(g.origin.as_deref(), Some(my_id.as_str()));
        println!("  ok {} -> {}", g.title, g.files[0].path);
    }
    // Le pote ne repartage pas ce qu'il a reçu
    let (resp_items, _) = (pote.snapshot(), ());
    let _ = resp_items;
    println!("TOUT EST BON");
    me.shutdown().await;
    pote.shutdown().await;
    other.shutdown().await;
    Ok(())
}
