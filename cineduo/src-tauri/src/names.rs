//! Devine le titre, la série, la saison et l'épisode à partir du nom du fichier
//! (et des dossiers parents quand le nom seul ne suffit pas).

use regex::Regex;
use std::path::Path;
use std::sync::OnceLock;

#[derive(Debug, Clone, PartialEq)]
pub struct Guess {
    pub title: String,
    pub year: Option<u32>,
    pub show: Option<String>,
    pub season: Option<u32>,
    pub episode: Option<u32>,
}

pub const VIDEO_EXT: &[&str] = &[
    "mkv", "mp4", "m4v", "avi", "mov", "webm", "wmv", "ts", "m2ts", "mpg", "mpeg", "flv", "ogv",
];
pub const SUB_EXT: &[&str] = &["srt", "ass", "ssa", "vtt", "sub", "idx"];

pub fn is_video(p: &Path) -> bool {
    ext_in(p, VIDEO_EXT)
}
pub fn is_sub(p: &Path) -> bool {
    ext_in(p, SUB_EXT)
}
fn ext_in(p: &Path, list: &[&str]) -> bool {
    p.extension()
        .and_then(|e| e.to_str())
        .map(|e| list.contains(&e.to_ascii_lowercase().as_str()))
        .unwrap_or(false)
}

struct Res {
    sxe: Regex,
    nxn: Regex,
    fr: Regex,
    ep_only: Regex,
    season_dir: Regex,
    year: Regex,
    tags: Regex,
    spaces: Regex,
}

fn res() -> &'static Res {
    static R: OnceLock<Res> = OnceLock::new();
    R.get_or_init(|| Res {
        sxe: Regex::new(r"(?i)\bS(\d{1,2})[ ._-]?E(\d{1,3})").unwrap(),
        nxn: Regex::new(r"(?i)\b(\d{1,2})x(\d{2,3})\b").unwrap(),
        fr: Regex::new(r"(?i)\bsaison[ ._-]*(\d{1,2})[ ._-]*(?:-[ ._-]*)?[ée]pisode[ ._-]*(\d{1,3})").unwrap(),
        ep_only: Regex::new(r"(?i)^(?:e|ep|[ée]pisode)[ ._-]*(\d{1,3})\b").unwrap(),
        season_dir: Regex::new(r"(?i)^(?:saison|season|s)[ ._-]*(\d{1,2})$").unwrap(),
        year: Regex::new(r"[\(\[ ._-]((?:19|20)\d\d)(?:[\)\] ._-]|$)").unwrap(),
        tags: Regex::new(
            r"(?i)[ ._\[\(-](?:2160p|1080p|720p|576p|480p|4k|uhd|hdr10?\+?|hdr|dv|sdr|bluray|blu-ray|bdrip|brrip|webrip|web-dl|webdl|web|hdtv|dvdrip|hdlight|remux|x264|x265|h264|h265|hevc|avc|av1|10bit|aac|ac3|eac3|dts|truehd|atmos|ddp?5\.?1|multi|vff|vfq|vfi|vf2|vf|vost(?:fr)?|vo|truefrench|french|subfrench|english|vostfr|proper|repack|extended|unrated|internal|imax)(?:[ ._\]\)-]|$)",
        )
        .unwrap(),
        spaces: Regex::new(r"\s+").unwrap(),
    })
}

/// Nettoie un morceau de nom : points/underscores en espaces, crochets vides, espaces multiples.
pub fn clean(s: &str) -> String {
    let r = res();
    let mut t = s.replace(['.', '_'], " ");
    t = t.replace("[]", "").replace("()", "");
    let t = r.spaces.replace_all(&t, " ");
    t.trim_matches(|c: char| c == ' ' || c == '-' || c == '[' || c == '(' || c == ',')
        .to_string()
}

/// Coupe le nom au premier tag technique (1080p, x264, MULTI…).
fn cut_tags(s: &str) -> &str {
    match res().tags.find(s) {
        Some(m) => &s[..m.start()],
        None => s,
    }
}

fn title_case_if_lower(s: String) -> String {
    if s.chars().any(|c| c.is_uppercase()) {
        return s;
    }
    s.split(' ')
        .map(|w| {
            let mut c = w.chars();
            match c.next() {
                Some(f) => f.to_uppercase().collect::<String>() + c.as_str(),
                None => String::new(),
            }
        })
        .collect::<Vec<_>>()
        .join(" ")
}

pub fn guess(path: &Path) -> Guess {
    let r = res();
    let stem = path
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or("Vidéo")
        .to_string();

    // Dossiers parents, du plus proche au plus lointain.
    let parents: Vec<String> = path
        .ancestors()
        .skip(1)
        .take(3)
        .filter_map(|p| p.file_name().and_then(|n| n.to_str()).map(String::from))
        .collect();

    let mut ep: Option<(usize, u32, u32)> = None; // (position de début, saison, épisode)
    for re in [&r.sxe, &r.nxn, &r.fr] {
        if let Some(c) = re.captures(&stem) {
            let m = c.get(0).unwrap();
            ep = Some((m.start(), c[1].parse().unwrap_or(1), c[2].parse().unwrap_or(1)));
            break;
        }
    }
    // « E05.mkv » ou « Episode 5.mkv » rangé dans « Ma Série/Saison 2 »
    if ep.is_none() {
        if let Some(c) = r.ep_only.captures(&stem) {
            let season = parents
                .first()
                .and_then(|p| r.season_dir.captures(p.trim()))
                .and_then(|c| c[1].parse().ok())
                .unwrap_or(1);
            ep = Some((0, season, c[1].parse().unwrap_or(1)));
        }
    }

    if let Some((start, season, episode)) = ep {
        let mut show = clean(cut_tags(&stem[..start]));
        // Retire une année collée au nom de la série (« Show 2019 S01E01 »).
        if let Some(c) = r.year.captures(&format!(" {show} ")) {
            let y = c.get(1).unwrap();
            if show.ends_with(y.as_str()) {
                show = clean(&show[..show.len() - 4]);
            }
        }
        if show.is_empty() {
            // Nom de série pris dans les dossiers (en sautant « Saison 1 »).
            show = parents
                .iter()
                .find(|p| !r.season_dir.is_match(p.trim()))
                .map(|p| clean(cut_tags(p)))
                .unwrap_or_else(|| "Série".into());
        }
        let show = title_case_if_lower(show);
        // Titre d'épisode éventuel après SxxEyy (« S01E02 - Le retour »)
        let after = &stem[start..];
        let after = r
            .sxe
            .replace(after, "")
            .to_string();
        let ep_title = clean(cut_tags(&after));
        let title = if ep_title.is_empty() || ep_title.len() < 2 {
            format!("Épisode {episode}")
        } else {
            ep_title
        };
        return Guess {
            title,
            year: None,
            show: Some(show),
            season: Some(season),
            episode: Some(episode),
        };
    }

    // Film : titre jusqu'à l'année ou au premier tag.
    let padded = format!("{stem} ");
    let mut year = None;
    let mut end = cut_tags(&padded).len();
    for c in r.year.captures_iter(&padded) {
        let m = c.get(1).unwrap();
        // L'année ne doit pas être le titre entier (« 1917 », « 2012 »).
        if m.start() > 1 && m.start() <= end {
            year = m.as_str().parse().ok();
            end = c.get(0).unwrap().start();
        }
    }
    let mut title = clean(&padded[..end.min(padded.len())]);
    if title.is_empty() {
        title = clean(&stem);
    }
    Guess {
        title: title_case_if_lower(title),
        year,
        show: None,
        season: None,
        episode: None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::PathBuf;

    fn g(p: &str) -> Guess {
        guess(&PathBuf::from(p))
    }

    #[test]
    fn films() {
        let a = g(r"D:\Films\Le.Grand.Film.2019.MULTI.1080p.BluRay.x264.mkv");
        assert_eq!(a.title, "Le Grand Film");
        assert_eq!(a.year, Some(2019));
        assert_eq!(a.show, None);

        let b = g(r"D:\Films\Inception (2010) [1080p].mp4");
        assert_eq!(b.title, "Inception");
        assert_eq!(b.year, Some(2010));

        let c = g(r"D:\1917.2019.FRENCH.720p.mkv");
        assert_eq!(c.title, "1917");
        assert_eq!(c.year, Some(2019));

        let d = g(r"D:\mon_film_de_vacances.avi");
        assert_eq!(d.title, "Mon Film De Vacances");
    }

    #[test]
    fn series() {
        let a = g(r"D:\Séries\Une.Serie.S01E03.FRENCH.720p.mp4");
        assert_eq!(a.show.as_deref(), Some("Une Serie"));
        assert_eq!((a.season, a.episode), (Some(1), Some(3)));
        assert_eq!(a.title, "Épisode 3");

        let b = g(r"D:\The Office 2x05.mkv");
        assert_eq!(b.show.as_deref(), Some("The Office"));
        assert_eq!((b.season, b.episode), (Some(2), Some(5)));

        let c = g(r"D:\Séries\Lupin\Saison 2\E04.mkv");
        assert_eq!(c.show.as_deref(), Some("Lupin"));
        assert_eq!((c.season, c.episode), (Some(2), Some(4)));

        let d = g(r"D:\Dark.2017.S03E08.MULTI.1080p.mkv");
        assert_eq!(d.show.as_deref(), Some("Dark"));

        let e = g(r"D:\Show - S01E02 - Le Retour.mkv");
        assert_eq!(e.show.as_deref(), Some("Show"));
        assert_eq!(e.title, "Le Retour");
    }
}
