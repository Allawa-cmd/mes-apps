import glob, json, os, queue, re, shutil, subprocess, threading
import tkinter as tk
from tkinter import filedialog
import customtkinter as ctk

HERE = os.path.dirname(os.path.abspath(__file__))
CFG = os.path.join(HERE, "settings.json")
YTDLP = shutil.which("yt-dlp") or os.path.join(HERE, "yt-dlp.exe")
QUALITIES = {"Meilleure": None, "1080p": 1080, "720p": 720}
PCT = re.compile(r"([\d.]+)%")
ERR_PREFIX = re.compile(r"^\[[^\]]+\] [^:]+: ")
NOWIN = subprocess.CREATE_NO_WINDOW
RED, RED_HOVER, GREEN, GREY, CARD = "#FF3B3B", "#D92F2F", "#2ECC71", "#8A8A8A", "#2A2A2A"

try:
    cfg = json.load(open(CFG, encoding="utf-8"))
except (OSError, ValueError):
    cfg = {}

ctk.set_appearance_mode("dark")
root = ctk.CTk()
root.title("YT Downloader")
root.geometry("620x480")
root.minsize(480, 360)
F = lambda size, w="normal": ctk.CTkFont(size=size, weight=w)

mode = tk.StringVar(value=cfg.get("mode", "Vidéo"))
qual = tk.StringVar(value=cfg.get("qual", "Meilleure"))
out = tk.StringVar(value=cfg.get("out", os.path.join(os.path.expanduser("~"), "Downloads")))
playlist = tk.BooleanVar()
jobs = queue.Queue()
rows = []

def ui(fn, *a):
    root.after(0, fn, *a)

def save(*_):
    json.dump({"mode": mode.get(), "qual": qual.get(), "out": out.get()}, open(CFG, "w", encoding="utf-8"))

class Row(ctk.CTkFrame):
    def __init__(self, link, args):
        super().__init__(lst, fg_color=CARD, corner_radius=10)
        self.args, self.link, self.state, self.proc, self.part, self.file, self.res = args, link, "wait", None, None, None, ""
        self.columnconfigure(0, weight=1)
        self.title = ctk.CTkLabel(self, text=link, font=F(13, "bold"), anchor="w")
        self.title.grid(row=0, column=0, sticky="we", padx=12, pady=(8, 0))
        self.sub = ctk.CTkLabel(self, text="En attente", font=F(11), text_color=GREY, anchor="w")
        self.sub.grid(row=1, column=0, sticky="we", padx=12)
        self.bar = ctk.CTkProgressBar(self, height=6, progress_color=RED)
        self.bar.set(0)
        self.bar.grid(row=2, column=0, sticky="we", padx=12, pady=(2, 10))
        self.btn = ctk.CTkButton(self, text="✕", width=32, height=32, fg_color="transparent",
                                 hover_color="#3A3A3A", font=F(14), command=self.action)
        self.btn.grid(row=0, column=1, rowspan=3, padx=(0, 8))
        self.pack(fill="x", pady=4, padx=2)
        rows.append(self)

    def action(self):
        if self.state == "done":
            os.startfile(self.file)
            return
        if self.state == "run" and self.proc:
            self.state = "cancel"
            subprocess.run(["taskkill", "/T", "/F", "/PID", str(self.proc.pid)], capture_output=True, creationflags=NOWIN)
            return
        self.state = "cancel"
        self.remove()

    def remove(self):
        rows.remove(self)
        self.destroy()
        refresh()

    def progress(self, pct):
        self.bar.set(pct / 100)
        self.sub.configure(text=f"{pct:.0f} %")

    def finish(self, ok, err):
        if self.state == "cancel":
            for f in glob.glob(glob.escape(os.path.splitext(self.part or "")[0]) + "*.part"):
                os.remove(f)
            return self.remove()
        self.state = "done" if ok else "error"
        if ok:
            self.bar.configure(progress_color=GREEN)
            self.bar.set(1)
            self.sub.configure(text="✔ Terminé" + (f" · {self.res}" if self.res else ""), text_color=GREEN)
            self.btn.configure(text="Ouvrir", width=70, fg_color=GREEN, hover_color="#27AE60", text_color="#111")
        else:
            self.bar.configure(progress_color=RED)
            self.bar.set(1)
            self.sub.configure(text="✗ " + (ERR_PREFIX.sub("", err) or "Échec"), text_color=RED)
        refresh()

def run(row):
    cmd = [YTDLP, *row.args, "--encoding", "utf-8", "--newline", "--color", "never", "--no-simulate", "--progress",
           "--print", "before_dl:§T%(title)s", "--print", "before_dl:§F%(filename)s",
           "--print", "before_dl:§R%(height&{}p|audio)s",
           "--print", "after_move:§P%(filepath)s", "--progress-template", "%(progress._percent_str)s",
           "-o", "%(title)s.%(ext)s", row.link]
    row.proc = p = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
                                    encoding="utf-8", errors="replace", creationflags=NOWIN)
    err = ""
    for line in p.stdout:
        line = line.strip()
        if line.startswith("§T"):
            ui(lambda t=line[2:]: row.title.configure(text=t))
        elif line.startswith("§R"):
            row.res = line[2:]
        elif line.startswith("§F"):
            row.part = line[2:]
        elif line.startswith("§P"):
            row.file = line[2:]
        elif m := PCT.fullmatch(line):
            ui(row.progress, float(m[1]))
        elif line.startswith("ERROR"):
            err = line[7:]
    ui(row.finish, p.wait() == 0, err)

def worker():
    while True:
        row = jobs.get()
        if row.state == "wait":
            row.state = "run"
            run(row)

def add(_=None):
    link = entry.get().strip()
    if not link:
        return
    if mode.get() == "Vidéo":  # résolution d'abord, H.264 seulement à résolution égale
        args = ["--merge-output-format", "mp4", "--remux-video", "mp4", "-S", "res,fps,vcodec:h264,acodec:aac"]
    else:
        args = ["-t", "mp3"]
    args += ["-P", out.get()]
    h = QUALITIES[qual.get()]
    if h and mode.get() == "Vidéo":
        args += ["-f", f"bv*[height<={h}]+ba/b[height<={h}]/b"]
    if not playlist.get():
        args.append("--no-playlist")
    jobs.put(Row(link, args))
    entry.delete(0, "end")
    refresh()

def refresh():
    empty.place(relx=0.5, rely=0.5, anchor="center") if not rows else empty.place_forget()
    clear.grid() if any(r.state in ("done", "error") for r in rows) else clear.grid_remove()

def clear_done():
    for r in [r for r in rows if r.state in ("done", "error")]:
        r.remove()

def on_mode(*_):
    qmenu.grid() if mode.get() == "Vidéo" else qmenu.grid_remove()

def show_folder(*_):
    d = out.get()
    folder.configure(text="📁  " + (d if len(d) < 45 else "…" + d[-42:]))

def pick():
    d = filedialog.askdirectory(initialdir=out.get())
    if d:
        out.set(d)

def update():
    status.configure(text="Mise à jour de yt-dlp…")
    def go():
        r = subprocess.run([YTDLP, "-U"], capture_output=True, text=True, creationflags=NOWIN)
        msg = (r.stdout + r.stderr).strip().splitlines()[-1][:70]
        ui(lambda: status.configure(text=msg))
    threading.Thread(target=go, daemon=True).start()

root.columnconfigure(0, weight=1)
root.rowconfigure(2, weight=1)

top = ctk.CTkFrame(root, fg_color="transparent")
top.grid(row=0, column=0, sticky="we", padx=16, pady=(16, 8))
top.columnconfigure(0, weight=1)
entry = ctk.CTkEntry(top, placeholder_text="Colle un lien…", height=46, font=F(15), corner_radius=12, border_width=0)
entry.grid(row=0, column=0, sticky="we")
entry.bind("<Return>", add)
ctk.CTkButton(top, text="↓", width=56, height=46, corner_radius=12, font=F(20, "bold"),
              fg_color=RED, hover_color=RED_HOVER, command=add).grid(row=0, column=1, padx=(8, 0))

opts = ctk.CTkFrame(root, fg_color="transparent")
opts.grid(row=1, column=0, sticky="we", padx=16)
opts.columnconfigure(2, weight=1)
ctk.CTkSegmentedButton(opts, values=["Vidéo", "Audio"], variable=mode, font=F(13), selected_color=RED,
                       selected_hover_color=RED_HOVER).grid(row=0, column=0)
qmenu = ctk.CTkOptionMenu(opts, values=list(QUALITIES), variable=qual, width=110, font=F(13),
                          fg_color=CARD, button_color=CARD, button_hover_color="#3A3A3A")
qmenu.grid(row=0, column=1, padx=8)
gear = tk.Menu(root, tearoff=0, bg=CARD, fg="white", activebackground=RED, font=("Segoe UI", 10))
gear.add_checkbutton(label="Playlist entière", variable=playlist)
gear.add_command(label="Mettre à jour yt-dlp", command=update)
gb = ctk.CTkButton(opts, text="⚙", width=36, height=32, font=F(16), fg_color="transparent", hover_color=CARD)
gb.configure(command=lambda: gear.tk_popup(gb.winfo_rootx(), gb.winfo_rooty() + gb.winfo_height()))
gb.grid(row=0, column=3)

lst = ctk.CTkScrollableFrame(root, fg_color="transparent")
lst.grid(row=2, column=0, sticky="nsew", padx=14, pady=8)
empty = ctk.CTkLabel(root, text="↓\nColle un lien YouTube et appuie sur Entrée", font=F(14), text_color="#5A5A5A")

bot = ctk.CTkFrame(root, fg_color="transparent")
bot.grid(row=3, column=0, sticky="we", padx=16, pady=(0, 12))
bot.columnconfigure(1, weight=1)
folder = ctk.CTkButton(bot, command=pick, fg_color="transparent", hover_color=CARD, anchor="w",
                       font=F(12), text_color=GREY)
folder.grid(row=0, column=0, sticky="w")
status = ctk.CTkLabel(bot, text="", font=F(11), text_color=GREY)
status.grid(row=0, column=1, sticky="e", padx=8)
clear = ctk.CTkButton(bot, text="Vider les terminés", command=clear_done, width=10, fg_color="transparent",
                      hover_color=CARD, font=F(12, "bold"), text_color=RED)
clear.grid(row=0, column=2, sticky="e")

for v in (mode, qual, out):
    v.trace_add("write", save)
mode.trace_add("write", on_mode)
out.trace_add("write", show_folder)
on_mode()
refresh()
show_folder()
try:
    clip = root.clipboard_get().strip()
    if clip.startswith("http"):
        entry.insert(0, clip)
except tk.TclError:
    pass
entry.focus()

threading.Thread(target=worker, daemon=True).start()
root.mainloop()
