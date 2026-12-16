//! Données de l'appli (vidéothèque, potes, téléchargements, progression) et leur sauvegarde.

use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::path::{Path, PathBuf};

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct FileEntry {
    pub name: String,
    pub size: u64,
    /// Chemin local (jamais envoyé au pote).
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub path: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct Item {
    pub id: String,
    /// "film" ou "episode"
    pub kind: String,
    pub title: String,
    #[serde(default)]
    pub year: Option<u32>,
    #[serde(default)]
    pub show: Option<String>,
    #[serde(default)]
    pub season: Option<u32>,
    #[serde(default)]
    pub episode: Option<u32>,
    /// Le premier fichier est la vidéo, les suivants les sous-titres.
    pub files: Vec<FileEntry>,
    pub added: u64,
    /// Id du pote chez qui on l'a téléchargé ; None = ajouté par moi (donc partagé).
    #[serde(default)]
    pub origin: Option<String>,
    #[serde(default)]
    pub poster: bool,
}

impl Item {
    pub fn size(&self) -> u64 {
        self.files.iter().map(|f| f.size).sum()
    }
    /// Version envoyée au pote : sans les chemins locaux.
    pub fn public(&self) -> Item {
        let mut i = self.clone();
        for f in &mut i.files {
            f.path.clear();
        }
        i.origin = None;
        i
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Friend {
    pub id: String,
    pub name: String,
    #[serde(default)]
    pub last_seen: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "lowercase")]
pub enum DlState {
    Queued,
    Running,
    Paused,
    Done,
    Error,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Download {
    pub friend: String,
    pub item: Item,
    pub state: DlState,
    pub received: u64,
    pub total: u64,
    #[serde(default)]
    pub error: Option<String>,
    /// Dossier où l'élément est rangé.
    pub dir: String,
    #[serde(default)]
    pub speed: u64,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct Progress {
    pub pos: f64,
    pub dur: f64,
    pub updated: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Settings {
    pub name: String,
    pub download_dir: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Data {
    pub settings: Settings,
    /// Clé secrète iroh (hex) : donne un identifiant stable d'un lancement à l'autre.
    pub secret: String,
    /// Mot de passe d'invitation inclus dans le code donné au pote.
    pub invite: String,
    #[serde(default)]
    pub friends: Vec<Friend>,
    #[serde(default)]
    pub items: Vec<Item>,
    #[serde(default)]
    pub downloads: Vec<Download>,
    #[serde(default)]
    pub progress: HashMap<String, Progress>,
}

pub fn now() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

pub fn random_hex(bytes: usize) -> String {
    use rand::RngCore;
    let mut b = vec![0u8; bytes];
    rand::rng().fill_bytes(&mut b);
    data_encoding::HEXLOWER.encode(&b)
}

impl Data {
    pub fn load_or_new(file: &Path, default_dl: &Path) -> Data {
        if let Ok(txt) = std::fs::read_to_string(file) {
            if let Ok(mut d) = serde_json::from_str::<Data>(&txt) {
                // Un téléchargement « en cours » au moment de la fermeture reprend en file d'attente.
                for dl in &mut d.downloads {
                    if dl.state == DlState::Running {
                        dl.state = DlState::Queued;
                    }
                    dl.speed = 0;
                }
                return d;
            }
            // Fichier abîmé : on le garde de côté plutôt que de l'écraser.
            let _ = std::fs::copy(file, file.with_extension("json.bak"));
        }
        let user = std::env::var("USERNAME").unwrap_or_else(|_| "Moi".into());
        Data {
            settings: Settings {
                name: user,
                download_dir: default_dl.to_string_lossy().into_owned(),
            },
            secret: random_hex(32),
            invite: random_hex(5),
            friends: vec![],
            items: vec![],
            downloads: vec![],
            progress: HashMap::new(),
        }
    }

    /// Écrit d'abord dans un fichier temporaire puis le renomme, pour ne jamais laisser un JSON à moitié écrit.
    pub fn save(&self, file: &Path) -> std::io::Result<()> {
        if let Some(dir) = file.parent() {
            std::fs::create_dir_all(dir)?;
        }
        let tmp: PathBuf = file.with_extension("json.tmp");
        std::fs::write(&tmp, serde_json::to_vec_pretty(self)?)?;
        std::fs::rename(&tmp, file)
    }
}
