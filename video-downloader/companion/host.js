// Compagnon natif de l'extension Video Downloader.
// Reçoit les ordres de l'extension (protocole Native Messaging de Chrome) et lance yt-dlp + ffmpeg.

const { spawn, execFile } = require('child_process');
const fs = require('fs');
const path = require('path');

const VERSION = '1.0.0';
const LOG = path.join(__dirname, 'host.log');

// stdout est réservé au protocole : tout le reste part dans le journal.
console.log = console.error = (...a) => {
  try {
    fs.appendFileSync(LOG, `[${new Date().toISOString()}] ${a.join(' ')}\n`);
  } catch {}
};

let config = {};
try {
  config = JSON.parse(fs.readFileSync(path.join(__dirname, 'config.json'), 'utf8').replace(/^﻿/, ''));
} catch (e) {
  console.log('config.json illisible :', e.message);
}
const YTDLP = config.ytdlp || 'yt-dlp';
const OUT_DIR = config.outDir || path.join(require('os').homedir(), 'Downloads');

function send(obj) {
  const body = Buffer.from(JSON.stringify(obj), 'utf8');
  const head = Buffer.alloc(4);
  head.writeUInt32LE(body.length, 0);
  process.stdout.write(Buffer.concat([head, body]));
}

let input = Buffer.alloc(0);
process.stdin.on('data', (chunk) => {
  input = Buffer.concat([input, chunk]);
  while (input.length >= 4) {
    const len = input.readUInt32LE(0);
    if (input.length < 4 + len) break;
    const raw = input.subarray(4, 4 + len).toString('utf8');
    input = input.subarray(4 + len);
    try {
      handle(JSON.parse(raw));
    } catch (e) {
      console.log('message invalide :', e.message);
    }
  }
});
process.stdin.on('end', () => {
  for (const child of running.values()) killTree(child);
  process.exit(0);
});

const running = new Map();
let ytdlpVersion = null;

function getYtdlpVersion() {
  return new Promise((resolve) => {
    if (ytdlpVersion) return resolve(ytdlpVersion);
    execFile(YTDLP, ['--version'], { windowsHide: true, timeout: 15000 }, (err, stdout) => {
      ytdlpVersion = err ? null : stdout.trim();
      resolve(ytdlpVersion);
    });
  });
}

function killTree(child) {
  if (!child || child.exitCode != null) return;
  if (process.platform === 'win32') execFile('taskkill', ['/pid', String(child.pid), '/T', '/F'], { windowsHide: true }, () => {});
  else child.kill('SIGTERM');
}

async function handle(msg) {
  switch (msg.type) {
    case 'ping':
      send({ type: 'pong', version: VERSION, ytdlp: await getYtdlpVersion(), ffmpeg: !!config.ffmpeg, outDir: OUT_DIR });
      break;
    case 'download':
      download(msg);
      break;
    case 'cancel': {
      const child = running.get(msg.id);
      if (child) {
        child.canceled = true;
        killTree(child);
      }
      break;
    }
    case 'reveal':
      if (msg.path && fs.existsSync(msg.path)) {
        if (process.platform === 'win32') {
          spawn('explorer.exe', [`/select,"${msg.path}"`], { windowsVerbatimArguments: true, detached: true, stdio: 'ignore' }).unref();
        } else {
          spawn(process.platform === 'darwin' ? 'open' : 'xdg-open', [path.dirname(msg.path)], { detached: true, stdio: 'ignore' }).unref();
        }
      }
      break;
  }
}

const num = (v) => (v == null || v === 'NA' || v === 'None' || v === '' ? null : Number(v));

function buildArgs(url, mode) {
  const args = [
    '--newline',
    '--progress',
    '--no-playlist',
    '--no-colors',
    '--no-mtime',
    '--encoding', 'utf-8',
    '-N', '8',
    '--progress-template',
    'download:VDPROG|%(progress.status)s|%(progress.downloaded_bytes)s|%(progress.total_bytes)s|%(progress.total_bytes_estimate)s|%(progress.speed)s|%(progress.eta)s|%(info.vcodec)s|%(progress.tmpfilename)s',
    '--print', 'before_dl:VDTITLE|%(title)s',
    '--print', 'after_move:VDFILE|%(filepath)s',
    '-o', path.join(OUT_DIR, '%(title).150B.%(ext)s'),
  ];
  if (config.ffmpeg) args.push('--ffmpeg-location', config.ffmpeg);
  // YouTube a besoin d'un moteur JavaScript : Node fait l'affaire.
  if (config.node) args.push('--js-runtimes', `node:${config.node}`);
  if (mode === 'audio') {
    args.push('-f', 'ba/b', '-x', '--audio-format', 'mp3', '--audio-quality', '0');
  } else if (mode === 'compat') {
    args.push('-f', 'bv*[vcodec^=avc1]+ba[acodec^=mp4a]/b[ext=mp4]/bv*+ba/b', '-S', 'vcodec:h264,acodec:aac', '--merge-output-format', 'mp4');
  } else {
    args.push('-f', 'bv*+ba/b', '--merge-output-format', 'mp4/mkv');
  }
  args.push('--', url);
  return args;
}

function download({ id, url, mode }) {
  const child = spawn(YTDLP, buildArgs(url, mode), {
    windowsHide: true,
    env: { ...process.env, PYTHONIOENCODING: 'utf-8', PYTHONUTF8: '1' },
  });
  running.set(id, child);
  let title = '';
  let file = null;
  let lastError = '';
  let lastSent = 0;
  let stage = 'video';
  const partials = new Set();

  const onLine = (line) => {
    line = line.trim();
    if (!line) return;
    if (line.startsWith('VDPROG|')) {
      const [, status, done, total, estimate, speed, eta, vcodec, tmp] = line.split('|');
      if (tmp && tmp !== 'NA') partials.add(tmp);
      stage = status === 'finished' ? 'merge' : vcodec === 'none' ? 'audio' : 'video';
      const t = num(total) || num(estimate);
      const now = Date.now();
      if (now - lastSent < 300 && status !== 'finished') return;
      lastSent = now;
      send({
        type: 'progress',
        id,
        stage,
        downloaded: num(done),
        total: t,
        progress: t ? Math.min(1, num(done) / t) : null,
        speed: num(speed),
        eta: num(eta),
        title,
      });
    } else if (line.startsWith('VDTITLE|')) {
      title = line.slice(8);
      send({ type: 'progress', id, stage, title });
    } else if (line.startsWith('VDFILE|')) {
      file = line.slice(7);
    } else if (line.startsWith('ERROR:')) {
      lastError = line.slice(6).trim();
    }
  };

  for (const stream of [child.stdout, child.stderr]) {
    let buf = '';
    stream.setEncoding('utf8');
    stream.on('data', (d) => {
      buf += d;
      const lines = buf.split(/\r?\n|\r/);
      buf = lines.pop();
      lines.forEach(onLine);
    });
    stream.on('end', () => buf && onLine(buf));
  }

  child.on('error', (e) => {
    running.delete(id);
    send({ type: 'error', id, message: `Impossible de lancer yt-dlp (${e.message})` });
  });
  child.on('close', (code) => {
    running.delete(id);
    if (child.canceled) {
      // Supprime les morceaux laissés par le téléchargement annulé.
      for (const p of partials) {
        for (const f of [p, `${p}.ytdl`]) fs.rm(f, { force: true }, () => {});
      }
      send({ type: 'error', id, message: 'Annulé' });
    }
    else if (code === 0) send({ type: 'done', id, file });
    else send({ type: 'error', id, message: lastError || `yt-dlp a échoué (code ${code})` });
  });
}
