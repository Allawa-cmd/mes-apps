//! Cœur de l'appli : vidéothèque, connexion avec les potes (iroh, direct PC à PC),
//! téléchargements avec reprise, et lecture avec mpv.
//! Ne dépend pas de Tauri, pour pouvoir être testé seul (voir examples/duotest.rs).

use crate::names;
use crate::state::*;
use anyhow::{anyhow, bail, Context, Result};
use iroh::endpoint::{presets, Connection, RecvStream, SendStream};
use iroh::protocol::{AcceptError, ProtocolHandler, Router};
use iroh::{Endpoint, EndpointId, SecretKey};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::str::FromStr;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tokio::io::{AsyncReadExt, AsyncSeekExt, AsyncWriteExt};
use tokio::sync::Notify;

pub const ALPN: &[u8] = b"cineduo/1";
const CODE_PREFIX: &str = "CD1-";

pub type Emit = Arc<dyn Fn(&str, Value) + Send + Sync>;

pub struct App {
    pub data: Mutex<Data>,
    pub data_file: PathBuf,
    pub data_dir: PathBuf,
    pub mpv: PathBuf,
    emit: Emit,
    router: Mutex<Option<Router>>,
    conns: Mutex<HashMap<String, Connection>>,
    pub catalogs: Mutex<HashMap<String, Vec<Item>>>,
    pub online: Mutex<HashMap<String, bool>>,
    dl_wake: Notify,
    sync_wake: Notify,
    posters_busy: Mutex<bool>,
    rt: std::sync::OnceLock<tokio::runtime::Handle>,
}

// ---------- Protocole ----------

#[derive(Serialize, Deserialize, Debug)]
#[serde(tag = "t", rename_all = "lowercase")]
enum Req {
    Hello { name: String, invite: Option<String> },
    Catalog,
    Poster { id: String },
    File { id: String, index: usize, offset: u64 },
    Changed,
}

#[derive(Serialize, Deserialize, Debug, Default)]
struct Resp {
    ok: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    error: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    name: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    items: Option<Vec<Item>>,
    /// Nombre d'octets qui suivent l'en-tête (affiche/fichier).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    size: Option<u64>,
}

fn err_resp(msg: &str) -> Resp {
    Resp { ok: false, error: Some(msg.into()), ..Default::default() }
}

async fn write_msg<T: Serialize>(s: &mut SendStream, v: &T) -> Result<()> {
    let b = serde_json::to_vec(v)?;
    s.write_all(&(b.len() as u32).to_be_bytes()).await?;
    s.write_all(&b).await?;
    Ok(())
}

async fn read_msg<T: for<'a> Deserialize<'a>>(r: &mut RecvStream) -> Result<T> {
    let mut len = [0u8; 4];
    r.read_exact(&mut len).await?;
    let len = u32::from_be_bytes(len) as usize;
    if len > 64 * 1024 * 1024 {
        bail!("message trop gros");
    }
    let mut b = vec![0u8; len];
    r.read_exact(&mut b).await?;
    Ok(serde_json::from_slice(&b)?)
}

#[derive(Clone)]
struct Handler(Arc<App>);

impl std::fmt::Debug for Handler {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("CineDuoHandler")
    }
}

impl ProtocolHandler for Handler {
    async fn accept(&self, conn: Connection) -> Result<(), AcceptError> {
        let app = self.0.clone();
        let peer = conn.remote_id().to_string();
        loop {
            let (send, recv) = match conn.accept_bi().await {
                Ok(s) => s,
                Err(_) => break,
            };
            let app = app.clone();
            let peer = peer.clone();
            let conn2 = conn.clone();
            tokio::spawn(async move {
                if let Err(e) = app.serve(&peer, conn2, send, recv).await {
                    eprintln!("[cineduo] requête de {peer} : {e:#}");
                }
            });
        }
        Ok(())
    }
}

// ---------- Utilitaires ----------

fn sanitize(name: &str) -> String {
    let s: String = name
        .chars()
        .map(|c| if "<>:\"/\\|?*".contains(c) || c.is_control() { ' ' } else { c })
        .collect();
    let s = s.trim().trim_end_matches(['.', ' ']).to_string();
    if s.is_empty() { "Sans titre".into() } else { s }
}

fn item_id(path: &Path, size: u64) -> String {
    let key = format!("{}|{}", path.to_string_lossy().to_lowercase(), size);
    blake3::hash(key.as_bytes()).to_hex()[..16].to_string()
}

#[cfg(windows)]
fn no_window(cmd: &mut std::process::Command) {
    use std::os::windows::process::CommandExt;
    cmd.creation_flags(0x0800_0000); // CREATE_NO_WINDOW
}
#[cfg(not(windows))]
fn no_window(_: &mut std::process::Command) {}

pub fn encode_code(id: &EndpointId, invite: &str) -> String {
    let mut b = id.as_bytes().to_vec();
    b.extend(data_encoding::HEXLOWER.decode(invite.as_bytes()).unwrap_or_default());
    format!("{CODE_PREFIX}{}", data_encoding::BASE32_NOPAD.encode(&b))
}

pub fn decode_code(code: &str) -> Result<(EndpointId, String)> {
    let c: String = code.trim().chars().filter(|c| !c.is_whitespace()).collect();
    let c = c.to_uppercase();
    let body = c.strip_prefix(CODE_PREFIX).ok_or_else(|| anyhow!("Ce n'est pas un code CinéDuo (il commence par CD1-)."))?;
    let b = data_encoding::BASE32_NOPAD
        .decode(body.as_bytes())
        .map_err(|_| anyhow!("Code incomplet ou mal copié."))?;
    if b.len() != 37 {
        bail!("Code incomplet ou mal copié.");
    }
    let id = EndpointId::from_bytes(b[..32].try_into().unwrap()).map_err(|_| anyhow!("Code invalide."))?;
    Ok((id, data_encoding::HEXLOWER.encode(&b[32..])))
}

impl App {
    pub fn new(data_dir: PathBuf, default_dl: PathBuf, mpv: PathBuf, emit: Emit) -> Arc<App> {
        let data_file = data_dir.join("cineduo.json");
        let data = Data::load_or_new(&data_file, &default_dl);
        let _ = data.save(&data_file);
        Arc::new(App {
            data: Mutex::new(data),
            data_file,
            data_dir,
            mpv,
            emit,
            router: Mutex::new(None),
            conns: Mutex::new(HashMap::new()),
            catalogs: Mutex::new(HashMap::new()),
            online: Mutex::new(HashMap::new()),
            dl_wake: Notify::new(),
            sync_wake: Notify::new(),
            posters_busy: Mutex::new(false),
            rt: std::sync::OnceLock::new(),
        })
    }

    pub fn emit(&self, ev: &str, v: Value) {
        (self.emit)(ev, v)
    }

    pub fn save(&self) {
        let d = self.data.lock().unwrap();
        if let Err(e) = d.save(&self.data_file) {
            eprintln!("[cineduo] sauvegarde impossible : {e}");
        }
    }

    /// Lance une tâche de fond, même depuis un thread hors du moteur asynchrone (commandes de l'interface).
    fn spawn<F: std::future::Future<Output = ()> + Send + 'static>(&self, f: F) {
        match tokio::runtime::Handle::try_current() {
            Ok(h) => drop(h.spawn(f)),
            Err(_) => {
                if let Some(h) = self.rt.get() {
                    drop(h.spawn(f));
                }
            }
        }
    }

    fn changed(&self) {
        self.save();
        self.emit("changed", Value::Null);
    }

    pub fn posters_dir(&self) -> PathBuf {
        self.data_dir.join("posters")
    }

    fn is_friend(&self, id: &str) -> bool {
        self.data.lock().unwrap().friends.iter().any(|f| f.id == id)
    }

    // ---------- Réseau : démarrage ----------

    /// Démarre la connexion P2P puis les boucles de synchro et de téléchargement.
    pub async fn start(self: &Arc<Self>) -> Result<()> {
        let _ = self.rt.set(tokio::runtime::Handle::current());
        let secret = {
            let d = self.data.lock().unwrap();
            SecretKey::from_str(&d.secret).unwrap_or_else(|_| SecretKey::generate())
        };
        let ep = Endpoint::builder(presets::N0)
            .secret_key(secret)
            .alpns(vec![ALPN.to_vec()])
            .bind()
            .await
            .context("démarrage du réseau")?;
        let router = Router::builder(ep.clone()).accept(ALPN, Handler(self.clone())).spawn();
        *self.router.lock().unwrap() = Some(router);
        // Attend d'être joignable (adresse publiée) avant d'annoncer que tout est prêt.
        let _ = tokio::time::timeout(Duration::from_secs(20), ep.online()).await;

        let me = self.clone();
        tokio::spawn(async move { me.sync_loop().await });
        let me = self.clone();
        tokio::spawn(async move { me.download_loop().await });
        let me = self.clone();
        tokio::spawn(async move { me.make_posters().await });
        self.emit("changed", Value::Null);
        Ok(())
    }

    pub async fn shutdown(&self) {
        let r = self.router.lock().unwrap().take();
        if let Some(r) = r {
            let _ = r.shutdown().await;
        }
    }

    fn endpoint(&self) -> Option<Endpoint> {
        self.router.lock().unwrap().as_ref().map(|r| r.endpoint().clone())
    }

    pub fn my_id(&self) -> Option<EndpointId> {
        self.endpoint().map(|e| e.id())
    }

    pub fn my_code(&self) -> Option<String> {
        let id = self.my_id()?;
        let invite = self.data.lock().unwrap().invite.clone();
        Some(encode_code(&id, &invite))
    }

    /// Change le mot de passe d'invitation : l'ancien code ne permet plus d'ajouter quelqu'un.
    pub fn new_code(&self) {
        self.data.lock().unwrap().invite = random_hex(5);
        self.changed();
    }

    async fn conn(&self, friend: &str) -> Result<Connection> {
        if let Some(c) = self.conns.lock().unwrap().get(friend) {
            if c.close_reason().is_none() {
                return Ok(c.clone());
            }
        }
        let ep = self.endpoint().ok_or_else(|| anyhow!("réseau pas encore prêt"))?;
        let id = EndpointId::from_str(friend)?;
        let c = tokio::time::timeout(Duration::from_secs(20), ep.connect(id, ALPN))
            .await
            .map_err(|_| anyhow!("pas de réponse (PC éteint ou appli fermée ?)"))??;
        self.conns.lock().unwrap().insert(friend.to_string(), c.clone());
        Ok(c)
    }

    fn forget_conn(&self, friend: &str) {
        self.conns.lock().unwrap().remove(friend);
    }

    async fn request(&self, friend: &str, req: &Req) -> Result<(Resp, RecvStream)> {
        let c = self.conn(friend).await?;
        let r = async {
            let (mut s, mut r) = c.open_bi().await?;
            write_msg(&mut s, req).await?;
            s.finish()?;
            let resp: Resp = read_msg(&mut r).await?;
            anyhow::Ok((resp, r))
        }
        .await;
        if r.is_err() {
            self.forget_conn(friend);
        }
        r
    }

    // ---------- Réseau : côté serveur (ce que mon pote me demande) ----------

    async fn serve(self: &Arc<Self>, peer: &str, conn: Connection, mut send: SendStream, mut recv: RecvStream) -> Result<()> {
        let req: Req = read_msg(&mut recv).await?;
        let known = self.is_friend(peer);
        match req {
            Req::Hello { name, invite } => {
                let ok_invite = invite.as_deref() == Some(self.data.lock().unwrap().invite.as_str());
                if !known && !ok_invite {
                    write_msg(&mut send, &err_resp("Code d'invitation refusé (il a peut-être été changé).")).await?;
                    send.finish()?;
                    return Ok(());
                }
                let (my_name, renamed) = {
                    let mut d = self.data.lock().unwrap();
                    let name = sanitize(&name).chars().take(40).collect::<String>();
                    let renamed = match d.friends.iter_mut().find(|f| f.id == peer) {
                        Some(f) => {
                            let r = f.name != name;
                            f.name = name;
                            f.last_seen = now();
                            r
                        }
                        None => {
                            d.friends.push(Friend { id: peer.into(), name, last_seen: now() });
                            true
                        }
                    };
                    (d.settings.name.clone(), renamed)
                };
                self.conns.lock().unwrap().insert(peer.to_string(), conn);
                let was_online = self.online.lock().unwrap().insert(peer.to_string(), true) == Some(true);
                write_msg(&mut send, &Resp { ok: true, name: Some(my_name), ..Default::default() }).await?;
                send.finish()?;
                if renamed || !was_online {
                    self.changed();
                    // Il vient d'arriver : on récupère son catalogue tout de suite.
                    // (Seulement à l'arrivée, sinon les deux PC se relanceraient en boucle.)
                    self.sync_wake.notify_one();
                }
            }
            _ if !known => {
                write_msg(&mut send, &err_resp("Tu n'es pas dans ses potes.")).await?;
                send.finish()?;
            }
            Req::Changed => {
                write_msg(&mut send, &Resp { ok: true, ..Default::default() }).await?;
                send.finish()?;
                self.sync_wake.notify_one();
            }
            Req::Catalog => {
                let items: Vec<Item> = {
                    let d = self.data.lock().unwrap();
                    d.items.iter().filter(|i| i.origin.is_none()).map(|i| i.public()).collect()
                };
                write_msg(&mut send, &Resp { ok: true, items: Some(items), ..Default::default() }).await?;
                send.finish()?;
            }
            Req::Poster { id } => {
                let shared = self.data.lock().unwrap().items.iter().any(|i| i.id == id && i.origin.is_none() && i.poster);
                let file = self.posters_dir().join(format!("{id}.jpg"));
                match (shared, tokio::fs::read(&file).await) {
                    (true, Ok(bytes)) => {
                        write_msg(&mut send, &Resp { ok: true, size: Some(bytes.len() as u64), ..Default::default() }).await?;
                        send.write_all(&bytes).await?;
                    }
                    _ => write_msg(&mut send, &err_resp("pas d'affiche")).await?,
                }
                send.finish()?;
            }
            Req::File { id, index, offset } => {
                // Seuls les fichiers de MES vidéos partagées peuvent être lus : jamais un chemin envoyé par le pote.
                let path = {
                    let d = self.data.lock().unwrap();
                    d.items
                        .iter()
                        .find(|i| i.id == id && i.origin.is_none())
                        .and_then(|i| i.files.get(index))
                        .map(|f| PathBuf::from(&f.path))
                };
                let Some(path) = path else {
                    write_msg(&mut send, &err_resp("Cette vidéo n'est plus partagée.")).await?;
                    send.finish()?;
                    return Ok(());
                };
                let mut f = match tokio::fs::File::open(&path).await {
                    Ok(f) => f,
                    Err(_) => {
                        write_msg(&mut send, &err_resp("Fichier introuvable chez ton pote (déplacé ou supprimé ?).")).await?;
                        send.finish()?;
                        return Ok(());
                    }
                };
                let size = f.metadata().await?.len();
                let offset = offset.min(size);
                f.seek(std::io::SeekFrom::Start(offset)).await?;
                write_msg(&mut send, &Resp { ok: true, size: Some(size - offset), ..Default::default() }).await?;
                let mut buf = vec![0u8; 1 << 20];
                loop {
                    let n = f.read(&mut buf).await?;
                    if n == 0 {
                        break;
                    }
                    send.write_all(&buf[..n]).await?;
                }
                send.finish()?;
                // Attend que tout soit parti avant de fermer le flux.
                let _ = send.stopped().await;
            }
        }
        Ok(())
    }

    // ---------- Potes ----------

    pub async fn add_friend(self: &Arc<Self>, code: &str) -> Result<String> {
        let (id, invite) = decode_code(code)?;
        let id_s = id.to_string();
        if Some(id) == self.my_id() {
            bail!("C'est ton propre code : envoie-le à ton pote, et colle ici le sien.");
        }
        let name = self.data.lock().unwrap().settings.name.clone();
        let hello = Req::Hello { name, invite: Some(invite) };
        // Son adresse peut mettre quelques secondes à être publiée s'il vient d'ouvrir l'appli.
        let mut last_err = None;
        let mut got = None;
        for attempt in 0..4 {
            match self.request(&id_s, &hello).await {
                Ok(r) => {
                    got = Some(r);
                    break;
                }
                Err(e) => {
                    last_err = Some(e);
                    if attempt < 3 {
                        tokio::time::sleep(Duration::from_secs(4)).await;
                    }
                }
            }
        }
        let (resp, _) = got.ok_or_else(|| {
            anyhow!(
                "Impossible de joindre ton pote ({}). Il faut que son appli CinéDuo soit ouverte.",
                last_err.map(|e| e.to_string()).unwrap_or_default()
            )
        })?;
        if !resp.ok {
            bail!(resp.error.unwrap_or_else(|| "refusé".into()));
        }
        let fname = sanitize(&resp.name.unwrap_or_else(|| "Pote".into()));
        {
            let mut d = self.data.lock().unwrap();
            match d.friends.iter_mut().find(|f| f.id == id_s) {
                Some(f) => f.name = fname.clone(),
                None => d.friends.push(Friend { id: id_s.clone(), name: fname.clone(), last_seen: now() }),
            }
        }
        self.online.lock().unwrap().insert(id_s.clone(), true);
        self.changed();
        self.sync_wake.notify_one();
        Ok(fname)
    }

    pub fn remove_friend(&self, id: &str) {
        {
            let mut d = self.data.lock().unwrap();
            d.friends.retain(|f| f.id != id);
            d.downloads.retain(|dl| dl.friend != id || dl.state == DlState::Done);
        }
        self.catalogs.lock().unwrap().remove(id);
        if let Some(c) = self.conns.lock().unwrap().remove(id) {
            c.close(0u32.into(), b"bye");
        }
        self.changed();
    }

    /// Prévient les potes connectés que ma vidéothèque a changé.
    fn notify_friends(self: &Arc<Self>) {
        let ids: Vec<String> = self.data.lock().unwrap().friends.iter().map(|f| f.id.clone()).collect();
        for id in ids {
            if self.online.lock().unwrap().get(&id).copied() != Some(true) {
                continue;
            }
            let me = self.clone();
            self.spawn(async move {
                let _ = me.request(&id, &Req::Changed).await;
            });
        }
    }

    pub fn refresh(&self) {
        self.sync_wake.notify_one();
    }

    async fn sync_loop(self: Arc<Self>) {
        loop {
            let friends: Vec<Friend> = self.data.lock().unwrap().friends.clone();
            let name = self.data.lock().unwrap().settings.name.clone();
            let mut tasks = vec![];
            for f in friends {
                let me = self.clone();
                let name = name.clone();
                tasks.push(tokio::spawn(async move { me.sync_friend(&f, name).await }));
            }
            for t in tasks {
                let _ = t.await;
            }
            self.emit("changed", Value::Null);
            self.dl_wake.notify_one();
            let _ = tokio::time::timeout(Duration::from_secs(20), self.sync_wake.notified()).await;
        }
    }

    async fn sync_friend(self: &Arc<Self>, f: &Friend, my_name: String) {
        let res = async {
            let (h, _) = self.request(&f.id, &Req::Hello { name: my_name, invite: None }).await?;
            if !h.ok {
                bail!(h.error.unwrap_or_default());
            }
            if let Some(n) = h.name {
                let mut d = self.data.lock().unwrap();
                if let Some(x) = d.friends.iter_mut().find(|x| x.id == f.id) {
                    x.name = sanitize(&n);
                    x.last_seen = now();
                }
            }
            let (c, _) = self.request(&f.id, &Req::Catalog).await?;
            let items = c.items.unwrap_or_default();
            self.catalogs.lock().unwrap().insert(f.id.clone(), items.clone());
            // Affiches manquantes
            let dir = self.posters_dir();
            let _ = tokio::fs::create_dir_all(&dir).await;
            for it in items.iter().filter(|i| i.poster) {
                let file = dir.join(format!("{}.jpg", it.id));
                if file.exists() {
                    continue;
                }
                if let Ok((r, mut s)) = self.request(&f.id, &Req::Poster { id: it.id.clone() }).await {
                    if r.ok {
                        if let Ok(bytes) = s.read_to_end(4 << 20).await {
                            let _ = tokio::fs::write(&file, bytes).await;
                        }
                    }
                }
            }
            anyhow::Ok(())
        }
        .await;
        let ok = res.is_ok();
        let was = self.online.lock().unwrap().insert(f.id.clone(), ok);
        if was != Some(ok) {
            self.save();
        }
    }

    // ---------- Vidéothèque ----------

    /// Ajoute des fichiers ou des dossiers entiers (recherche des vidéos dedans).
    pub fn add_paths(self: &Arc<Self>, paths: &[String]) -> usize {
        let mut videos = vec![];
        for p in paths {
            collect_videos(Path::new(p), &mut videos, 0);
        }
        let mut added = 0;
        {
            let mut d = self.data.lock().unwrap();
            for v in videos {
                let Ok(meta) = std::fs::metadata(&v) else { continue };
                let size = meta.len();
                let id = item_id(&v, size);
                if d.items.iter().any(|i| i.id == id || i.files.first().map(|f| Path::new(&f.path) == v).unwrap_or(false)) {
                    continue;
                }
                let g = names::guess(&v);
                let mut files = vec![FileEntry {
                    name: v.file_name().unwrap().to_string_lossy().into_owned(),
                    size,
                    path: v.to_string_lossy().into_owned(),
                }];
                files.extend(sidecar_subs(&v));
                d.items.push(Item {
                    id,
                    kind: if g.show.is_some() { "episode".into() } else { "film".into() },
                    title: g.title,
                    year: g.year,
                    show: g.show,
                    season: g.season,
                    episode: g.episode,
                    files,
                    added: now(),
                    origin: None,
                    poster: false,
                });
                added += 1;
            }
        }
        if added > 0 {
            self.changed();
            self.notify_friends();
            let me = self.clone();
            self.spawn(async move { me.make_posters().await });
        }
        added
    }

    pub fn remove_item(self: &Arc<Self>, id: &str) {
        self.data.lock().unwrap().items.retain(|i| i.id != id);
        self.changed();
        self.notify_friends();
    }

    pub fn edit_item(self: &Arc<Self>, id: &str, v: &Value) {
        {
            let mut d = self.data.lock().unwrap();
            let Some(i) = d.items.iter_mut().find(|i| i.id == id) else { return };
            if let Some(t) = v.get("title").and_then(|x| x.as_str()) {
                if !t.trim().is_empty() {
                    i.title = t.trim().into();
                }
            }
            if let Some(k) = v.get("kind").and_then(|x| x.as_str()) {
                if k == "film" || k == "episode" {
                    i.kind = k.into();
                }
            }
            i.year = v.get("year").and_then(|x| x.as_u64()).map(|x| x as u32);
            if i.kind == "episode" {
                i.show = v.get("show").and_then(|x| x.as_str()).map(|s| s.trim().to_string()).filter(|s| !s.is_empty()).or(i.show.clone()).or(Some("Série".into()));
                i.season = v.get("season").and_then(|x| x.as_u64()).map(|x| x as u32).or(Some(1));
                i.episode = v.get("episode").and_then(|x| x.as_u64()).map(|x| x as u32).or(Some(1));
            } else {
                i.show = None;
                i.season = None;
                i.episode = None;
            }
        }
        self.changed();
        self.notify_friends();
    }

    /// Fabrique les affiches manquantes avec mpv (une image prise vers 12 % de la vidéo).
    pub async fn make_posters(self: Arc<Self>) {
        {
            let mut b = self.posters_busy.lock().unwrap();
            if *b {
                return;
            }
            *b = true;
        }
        let dir = self.posters_dir();
        let _ = std::fs::create_dir_all(&dir);
        let mut made = 0;
        loop {
            // Un fichier « .none » marque une vidéo dont on n'a pas pu tirer d'image : on ne réessaie pas.
            let next = {
                let d = self.data.lock().unwrap();
                d.items
                    .iter()
                    .find(|i| !i.poster && !dir.join(format!("{}.none", i.id)).exists())
                    .map(|i| (i.id.clone(), i.files[0].path.clone()))
            };
            let Some((id, path)) = next else { break };
            let ok = if dir.join(format!("{id}.jpg")).exists() {
                true // déjà reçue du pote
            } else {
                let mpv = self.mpv.clone();
                let out = dir.clone();
                let id2 = id.clone();
                tokio::task::spawn_blocking(move || make_poster(&mpv, Path::new(&path), &out, &id2).is_ok())
                    .await
                    .unwrap_or(false)
            };
            if ok {
                if let Some(i) = self.data.lock().unwrap().items.iter_mut().find(|i| i.id == id) {
                    i.poster = true;
                }
                made += 1;
            } else {
                let _ = std::fs::write(dir.join(format!("{id}.none")), b"");
            }
            self.changed();
        }
        *self.posters_busy.lock().unwrap() = false;
        if made > 0 {
            self.notify_friends();
        }
    }

    // ---------- Téléchargements ----------

    pub fn queue_download(self: &Arc<Self>, friend: &str, ids: &[String]) -> usize {
        let cat = self.catalogs.lock().unwrap().get(friend).cloned().unwrap_or_default();
        let mut n = 0;
        {
            let mut d = self.data.lock().unwrap();
            let root = PathBuf::from(&d.settings.download_dir);
            for id in ids {
                if d.items.iter().any(|i| &i.id == id) || d.downloads.iter().any(|x| &x.item.id == id && x.state != DlState::Error) {
                    continue;
                }
                let Some(item) = cat.iter().find(|i| &i.id == id) else { continue };
                let dir = if item.kind == "episode" {
                    root.join("Séries")
                        .join(sanitize(item.show.as_deref().unwrap_or("Série")))
                        .join(format!("Saison {}", item.season.unwrap_or(1)))
                } else {
                    let t = match item.year {
                        Some(y) => format!("{} ({y})", item.title),
                        None => item.title.clone(),
                    };
                    root.join("Films").join(sanitize(&t))
                };
                d.downloads.retain(|x| &x.item.id != id);
                d.downloads.push(Download {
                    friend: friend.into(),
                    total: item.size(),
                    item: item.clone(),
                    state: DlState::Queued,
                    received: 0,
                    error: None,
                    dir: dir.to_string_lossy().into_owned(),
                    speed: 0,
                });
                n += 1;
            }
        }
        self.changed();
        self.dl_wake.notify_one();
        n
    }

    pub fn set_download_state(&self, id: &str, action: &str) {
        let mut remove_parts = None;
        {
            let mut d = self.data.lock().unwrap();
            match action {
                "pause" => {
                    if let Some(x) = d.downloads.iter_mut().find(|x| x.item.id == id && x.state != DlState::Done) {
                        x.state = DlState::Paused;
                        x.speed = 0;
                    }
                }
                "resume" => {
                    if let Some(x) = d.downloads.iter_mut().find(|x| x.item.id == id && x.state != DlState::Done) {
                        x.state = DlState::Queued;
                        x.error = None;
                    }
                }
                "cancel" => {
                    if let Some(pos) = d.downloads.iter().position(|x| x.item.id == id) {
                        let x = d.downloads.remove(pos);
                        if x.state != DlState::Done {
                            remove_parts = Some(x);
                        }
                    }
                }
                _ => {}
            }
        }
        if let Some(x) = remove_parts {
            for f in &x.item.files {
                let _ = std::fs::remove_file(Path::new(&x.dir).join(format!("{}.part", sanitize(&f.name))));
            }
            let _ = std::fs::remove_dir(&x.dir); // seulement s'il est vide
        }
        self.changed();
        self.dl_wake.notify_one();
    }

    fn dl_state(&self, id: &str) -> Option<DlState> {
        self.data.lock().unwrap().downloads.iter().find(|x| x.item.id == id).map(|x| x.state.clone())
    }

    async fn download_loop(self: Arc<Self>) {
        loop {
            // Prochain téléchargement en attente dont le pote est en ligne.
            let next = {
                let d = self.data.lock().unwrap();
                let online = self.online.lock().unwrap();
                d.downloads
                    .iter()
                    .find(|x| x.state == DlState::Queued && online.get(&x.friend).copied() == Some(true))
                    .cloned()
            };
            let Some(dl) = next else {
                let _ = tokio::time::timeout(Duration::from_secs(10), self.dl_wake.notified()).await;
                continue;
            };
            let id = dl.item.id.clone();
            self.update_dl(&id, |x| {
                x.state = DlState::Running;
                x.error = None;
            });
            self.changed();
            let res = self.run_download(&dl).await;
            match res {
                Ok(true) => self.finish_download(&dl),
                Ok(false) => {} // mis en pause ou annulé
                Err(e) => {
                    let msg = format!("{e:#}");
                    let offline = self.conn(&dl.friend).await.is_err();
                    self.update_dl(&id, |x| {
                        x.speed = 0;
                        if offline {
                            // Reprendra tout seul quand le pote revient.
                            x.state = DlState::Queued;
                            x.error = Some("Ton pote est hors ligne : ça reprendra tout seul.".into());
                        } else {
                            x.state = DlState::Error;
                            x.error = Some(msg.clone());
                        }
                    });
                    if offline {
                        self.online.lock().unwrap().insert(dl.friend.clone(), false);
                    }
                    self.changed();
                    tokio::time::sleep(Duration::from_secs(2)).await;
                }
            }
        }
    }

    fn update_dl(&self, id: &str, f: impl FnOnce(&mut Download)) {
        let mut d = self.data.lock().unwrap();
        if let Some(x) = d.downloads.iter_mut().find(|x| x.item.id == id) {
            f(x);
        }
    }

    /// Ok(true) = terminé, Ok(false) = interrompu (pause/annulation).
    async fn run_download(&self, dl: &Download) -> Result<bool> {
        let dir = PathBuf::from(&dl.dir);
        tokio::fs::create_dir_all(&dir).await.context("création du dossier de téléchargement")?;
        let id = &dl.item.id;
        // Octets déjà présents dans les fichiers précédents (terminés ou partiels).
        let mut base = 0u64;
        for (index, f) in dl.item.files.iter().enumerate() {
            let name = sanitize(&f.name);
            let final_path = dir.join(&name);
            let part = dir.join(format!("{name}.part"));
            if tokio::fs::metadata(&final_path).await.map(|m| m.len() == f.size).unwrap_or(false) {
                base += f.size;
                continue;
            }
            let offset = tokio::fs::metadata(&part).await.map(|m| m.len()).unwrap_or(0).min(f.size);
            let (resp, mut stream) = self
                .request(&dl.friend, &Req::File { id: id.clone(), index, offset })
                .await?;
            if !resp.ok {
                bail!(resp.error.unwrap_or_else(|| "refusé".into()));
            }
            let expected = resp.size.unwrap_or(0);
            if offset + expected != f.size {
                bail!("Le fichier a changé chez ton pote : relance le téléchargement.");
            }
            let mut out = tokio::fs::OpenOptions::new().create(true).append(true).open(&part).await?;
            let mut got = 0u64;
            let mut buf = vec![0u8; 1 << 20];
            let mut last = Instant::now();
            let mut last_bytes = 0u64;
            let mut speed = 0u64;
            loop {
                let n = match stream.read(&mut buf).await? {
                    Some(n) => n,
                    None => break,
                };
                out.write_all(&buf[..n]).await?;
                got += n as u64;
                let el = last.elapsed();
                if el >= Duration::from_millis(500) {
                    let inst = ((got - last_bytes) as f64 / el.as_secs_f64()) as u64;
                    speed = if speed == 0 { inst } else { (speed * 3 + inst) / 4 };
                    last = Instant::now();
                    last_bytes = got;
                    let st = self.dl_state(id);
                    if st != Some(DlState::Running) {
                        out.flush().await?;
                        drop(out);
                        stream.stop(0u32.into()).ok();
                        if st.is_none() {
                            // Annulé : le fichier était encore ouvert, on le supprime maintenant.
                            let _ = tokio::fs::remove_file(&part).await;
                            let _ = tokio::fs::remove_dir(&dir).await;
                        }
                        return Ok(false);
                    }
                    let received = base + offset + got;
                    self.update_dl(id, |x| {
                        x.received = received;
                        x.speed = speed;
                    });
                    self.emit("dl", json!({ "id": id, "received": received, "total": dl.total, "speed": speed }));
                }
            }
            out.flush().await?;
            drop(out);
            if offset + got != f.size {
                bail!("Transfert coupé avant la fin.");
            }
            tokio::fs::rename(&part, &final_path).await.context("renommage du fichier")?;
            base += f.size;
        }
        Ok(true)
    }

    fn finish_download(&self, dl: &Download) {
        let dir = PathBuf::from(&dl.dir);
        let mut item = dl.item.clone();
        for f in &mut item.files {
            f.path = dir.join(sanitize(&f.name)).to_string_lossy().into_owned();
        }
        item.origin = Some(dl.friend.clone());
        item.added = now();
        item.poster = self.posters_dir().join(format!("{}.jpg", item.id)).exists();
        {
            let mut d = self.data.lock().unwrap();
            d.items.retain(|i| i.id != item.id);
            d.items.push(item);
            if let Some(x) = d.downloads.iter_mut().find(|x| x.item.id == dl.item.id) {
                x.state = DlState::Done;
                x.received = x.total;
                x.speed = 0;
                x.error = None;
            }
        }
        self.changed();
    }

    // ---------- Lecture ----------

    /// Lance mpv sur la vidéo (et les épisodes suivants pour une série) et suit la progression.
    pub fn play(self: &Arc<Self>, id: &str) -> Result<()> {
        let (list, title) = {
            let d = self.data.lock().unwrap();
            let it = d.items.iter().find(|i| i.id == id).ok_or_else(|| anyhow!("vidéo introuvable"))?.clone();
            let mut list: Vec<Item> = vec![it.clone()];
            if it.kind == "episode" {
                let mut eps: Vec<Item> = d
                    .items
                    .iter()
                    .filter(|i| i.kind == "episode" && i.show == it.show)
                    .filter(|i| (i.season, i.episode) > (it.season, it.episode))
                    .cloned()
                    .collect();
                eps.sort_by_key(|i| (i.season, i.episode));
                list.extend(eps);
            }
            let title = if it.kind == "episode" {
                format!("{} - S{:02}E{:02}", it.show.clone().unwrap_or_default(), it.season.unwrap_or(1), it.episode.unwrap_or(1))
            } else {
                it.title.clone()
            };
            (list, title)
        };
        if !Path::new(&list[0].files[0].path).exists() {
            bail!("Le fichier n'existe plus à cet endroit : {}", list[0].files[0].path);
        }
        let pipe = format!(r"\\.\pipe\cineduo-{}", random_hex(6));
        let wl = self.data_dir.join("watch_later");
        let conf = self.data_dir.join("mpv");
        let _ = std::fs::create_dir_all(&wl);
        let _ = std::fs::create_dir_all(&conf);
        let mut cmd = std::process::Command::new(&self.mpv);
        cmd.arg(format!("--config-dir={}", conf.display()))
            .arg(format!("--input-ipc-server={pipe}"))
            .arg("--save-position-on-quit=yes")
            .arg(format!("--watch-later-dir={}", wl.display()))
            .arg("--force-window=immediate")
            .arg("--fullscreen=yes")
            .arg("--hwdec=auto-safe")
            .arg("--alang=fr,fre,fra,fr-FR,en,eng")
            .arg("--slang=fr,fre,fra,fr-FR")
            .arg("--sub-auto=fuzzy")
            .arg("--osd-font-size=40")
            .arg("--script-opts=osc-seekbarstyle=bar,osc-hidetimeout=1200")
            .arg(format!("--title={title} - CinéDuo"))
            .arg("--terminal=no")
            .arg("--");
        for it in &list {
            cmd.arg(&it.files[0].path);
        }
        no_window(&mut cmd);
        let mut child = cmd.spawn().context("impossible de lancer le lecteur mpv")?;
        let paths: Vec<(String, String)> = list.iter().map(|i| (i.files[0].path.clone(), i.id.clone())).collect();
        let me = self.clone();
        self.spawn(async move {
            let _ = me.track_player(&pipe, &paths).await;
            let _ = tokio::task::spawn_blocking(move || child.wait()).await;
            me.changed();
        });
        Ok(())
    }

    #[cfg(windows)]
    async fn track_player(&self, pipe: &str, paths: &[(String, String)]) -> Result<()> {
        use tokio::io::{AsyncBufReadExt, BufReader};
        use tokio::net::windows::named_pipe::ClientOptions;
        let mut client = None;
        for _ in 0..60 {
            match ClientOptions::new().open(pipe) {
                Ok(c) => {
                    client = Some(c);
                    break;
                }
                Err(_) => tokio::time::sleep(Duration::from_millis(100)).await,
            }
        }
        let client = client.ok_or_else(|| anyhow!("pipe mpv"))?;
        let (r, mut w) = tokio::io::split(client);
        for (i, p) in ["path", "time-pos", "duration"].iter().enumerate() {
            let cmd = json!({"command": ["observe_property", i + 1, p]}).to_string() + "\n";
            w.write_all(cmd.as_bytes()).await?;
        }
        let mut lines = BufReader::new(r).lines();
        let mut cur: Option<String> = None;
        let (mut pos, mut dur) = (0f64, 0f64);
        let mut last_save = Instant::now();
        while let Ok(Some(line)) = lines.next_line().await {
            let Ok(v) = serde_json::from_str::<Value>(&line) else { continue };
            if v.get("event").and_then(|e| e.as_str()) != Some("property-change") {
                continue;
            }
            match v.get("name").and_then(|n| n.as_str()) {
                Some("path") => {
                    if let Some(p) = v.get("data").and_then(|d| d.as_str()) {
                        let np = Path::new(p);
                        let new = paths.iter().find(|(x, _)| Path::new(x) == np).map(|(_, id)| id.clone());
                        if new != cur {
                            if let Some(c) = &cur {
                                self.set_progress(c, pos, dur);
                            }
                            cur = new;
                            pos = 0.0;
                            dur = 0.0;
                        }
                    }
                }
                Some("time-pos") => pos = v.get("data").and_then(|d| d.as_f64()).unwrap_or(pos),
                Some("duration") => dur = v.get("data").and_then(|d| d.as_f64()).unwrap_or(dur),
                _ => {}
            }
            if last_save.elapsed() > Duration::from_secs(10) {
                if let Some(c) = &cur {
                    self.set_progress(c, pos, dur);
                    self.emit("changed", Value::Null);
                }
                last_save = Instant::now();
            }
        }
        if let Some(c) = &cur {
            self.set_progress(c, pos, dur);
        }
        Ok(())
    }

    #[cfg(not(windows))]
    async fn track_player(&self, _pipe: &str, _paths: &[(String, String)]) -> Result<()> {
        Ok(())
    }

    fn set_progress(&self, id: &str, pos: f64, dur: f64) {
        if dur <= 0.0 {
            return;
        }
        let mut d = self.data.lock().unwrap();
        d.progress.insert(id.to_string(), Progress { pos, dur, updated: now() });
        drop(d);
        self.save();
    }

    pub fn mark_watched(&self, id: &str, watched: bool) {
        {
            let mut d = self.data.lock().unwrap();
            if watched {
                d.progress.insert(id.into(), Progress { pos: 1.0, dur: 1.0, updated: now() });
            } else {
                d.progress.remove(id);
            }
        }
        // On repart du début la prochaine fois : on oublie la position enregistrée par mpv.
        self.changed();
    }

    pub fn set_settings(self: &Arc<Self>, name: Option<String>, download_dir: Option<String>) {
        let rename = {
            let mut d = self.data.lock().unwrap();
            let mut r = false;
            if let Some(n) = name {
                let n = sanitize(&n).chars().take(40).collect::<String>();
                r = n != d.settings.name;
                d.settings.name = n;
            }
            if let Some(dir) = download_dir {
                if !dir.trim().is_empty() {
                    d.settings.download_dir = dir;
                }
            }
            r
        };
        self.changed();
        if rename {
            self.sync_wake.notify_one();
        }
    }

    /// Tout l'état pour l'interface.
    pub fn snapshot(&self) -> Value {
        let d = self.data.lock().unwrap();
        let online = self.online.lock().unwrap();
        let cats = self.catalogs.lock().unwrap();
        let friends: Vec<Value> = d
            .friends
            .iter()
            .map(|f| {
                json!({
                    "id": f.id, "name": f.name, "last_seen": f.last_seen,
                    "online": online.get(&f.id).copied().unwrap_or(false),
                    "catalog": cats.get(&f.id).cloned().unwrap_or_default(),
                })
            })
            .collect();
        let items: Vec<Value> = d
            .items
            .iter()
            .map(|i| {
                let mut v = serde_json::to_value(i).unwrap();
                v["exists"] = json!(Path::new(&i.files[0].path).exists());
                v
            })
            .collect();
        drop(online);
        drop(cats);
        json!({
            "settings": d.settings,
            "code": null,
            "friends": friends,
            "items": items,
            "downloads": d.downloads,
            "progress": d.progress,
            "posters": self.posters_dir().to_string_lossy(),
        })
    }
}

fn collect_videos(p: &Path, out: &mut Vec<PathBuf>, depth: u32) {
    if depth > 8 {
        return;
    }
    if p.is_dir() {
        if let Ok(rd) = std::fs::read_dir(p) {
            let mut entries: Vec<PathBuf> = rd.flatten().map(|e| e.path()).collect();
            entries.sort();
            for e in entries {
                collect_videos(&e, out, depth + 1);
            }
        }
    } else if names::is_video(p) {
        // Ignore les échantillons (« sample ») et les fichiers en cours de téléchargement.
        let n = p.file_name().map(|n| n.to_string_lossy().to_lowercase()).unwrap_or_default();
        if n.contains("sample") && std::fs::metadata(p).map(|m| m.len() < 200 << 20).unwrap_or(false) {
            return;
        }
        out.push(p.to_path_buf());
    }
}

/// Sous-titres posés à côté de la vidéo avec le même début de nom (Film.srt, Film.fr.srt…).
fn sidecar_subs(video: &Path) -> Vec<FileEntry> {
    let Some(dir) = video.parent() else { return vec![] };
    let stem = video.file_stem().map(|s| s.to_string_lossy().to_lowercase()).unwrap_or_default();
    let mut out = vec![];
    if let Ok(rd) = std::fs::read_dir(dir) {
        for e in rd.flatten() {
            let p = e.path();
            if !names::is_sub(&p) {
                continue;
            }
            let n = p.file_stem().map(|s| s.to_string_lossy().to_lowercase()).unwrap_or_default();
            if n == stem || n.starts_with(&format!("{stem}.")) {
                if let Ok(m) = e.metadata() {
                    out.push(FileEntry {
                        name: p.file_name().unwrap().to_string_lossy().into_owned(),
                        size: m.len(),
                        path: p.to_string_lossy().into_owned(),
                    });
                }
            }
        }
    }
    out.sort_by(|a, b| a.name.cmp(&b.name));
    out
}

fn make_poster(mpv: &Path, video: &Path, out_dir: &Path, id: &str) -> Result<()> {
    let tmp = out_dir.join(format!("tmp-{id}"));
    let _ = std::fs::remove_dir_all(&tmp);
    std::fs::create_dir_all(&tmp)?;
    let mut cmd = std::process::Command::new(mpv);
    cmd.args([
        "--no-config",
        "--no-audio",
        "--no-sub",
        "--start=12%",
        "--frames=1",
        "--vo=image",
        "--vo-image-format=jpg",
        "--vo-image-jpeg-quality=85",
        "--vf=scale=480:-2",
        "--really-quiet",
        "--terminal=no",
    ])
    .arg(format!("--vo-image-outdir={}", tmp.display()))
    .arg("--")
    .arg(video)
    .stdout(std::process::Stdio::null())
    .stderr(std::process::Stdio::null());
    no_window(&mut cmd);
    let mut child = cmd.spawn()?;
    // Une vidéo abîmée ne doit pas bloquer la file : 30 s maximum.
    let start = Instant::now();
    loop {
        if child.try_wait()?.is_some() {
            break;
        }
        if start.elapsed() > Duration::from_secs(30) {
            let _ = child.kill();
            break;
        }
        std::thread::sleep(Duration::from_millis(50));
    }
    let img = std::fs::read_dir(&tmp)?
        .flatten()
        .map(|e| e.path())
        .find(|p| p.extension().map(|e| e == "jpg").unwrap_or(false));
    let res = match img {
        Some(p) => std::fs::rename(&p, out_dir.join(format!("{id}.jpg"))).map_err(Into::into),
        None => Err(anyhow!("aucune image")),
    };
    let _ = std::fs::remove_dir_all(&tmp);
    res
}
