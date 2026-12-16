"""Génère toutes les textures de Copie Conforme (pixel art procédural, aucune ressource Mojang copiée).

Usage : python tools/make_textures.py
"""
import os
import shutil

from pixels import Canvas, box_regions, hexc, jitter, mix, new_rng

HERE = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(HERE, '..', 'src', 'main', 'resources')
TEX = os.path.join(RES, 'assets', 'copieconforme', 'textures')

BLACK = hexc('#0b0a0a')


def out(*parts):
    path = os.path.join(TEX, *parts)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    return path


def crack(c, rng, x, y, w, h, col, length=4):
    cx, cy = x + rng.randrange(w), y + rng.randrange(h)
    for _ in range(length):
        c.set(cx, cy, jitter(col, 5, rng))
        cx += rng.choice((-1, 0, 1))
        cy += rng.choice((0, 1))
        if not (x <= cx < x + w and y <= cy < y + h):
            break


def blob(c, rng, cx, cy, r, col, bounds):
    bx, by, bw, bh = bounds
    for y in range(cy - r, cy + r + 1):
        for x in range(cx - r, cx + r + 1):
            if (x - cx) ** 2 + (y - cy) ** 2 <= r * r + rng.randint(-1, 1) and bx <= x < bx + bw and by <= y < by + bh:
                c.set(x, y, jitter(col, 8, rng))


# ---------------------------------------------------------------- vraie forme
def limb(c, rng, u, v, skin, shade, deep, kind):
    regions = box_regions(u, v, 4, 12, 4)
    for name, (x, y, w, h) in regions.items():
        c.noisy_rect(x, y, w, h, skin, 10, rng)
        if name in ('top', 'bottom'):
            continue
        for dx in range(w):
            c.set(x + dx, y + 5, jitter(shade, 6, rng))
            c.set(x + dx, y + 6, jitter(mix(shade, deep, 0.35), 6, rng))
        for dy in (10, 11):
            for dx in range(w):
                col = BLACK if (kind == 'arm' and dy == 11) else deep
                c.set(x + dx, y + dy, jitter(col, 5, rng))
        if rng.random() < 0.8:
            vx = x + rng.randrange(w)
            for dy in range(1, 5):
                c.set(vx, y + dy, jitter(shade, 6, rng))
    x, y, w, h = regions['bottom']
    c.rect(x, y, w, h, BLACK if kind == 'arm' else deep)


def imitator_true():
    """Vraie forme par défaut, au format d'une skin de joueur 64x64 (le modèle étire ces zones)."""
    rng = new_rng(7)
    c = Canvas(64, 64)
    skin, shade, deep = hexc('#c4bcb0'), hexc('#8e867b'), hexc('#4a433c')
    crack_col, blood, eye = hexc('#5e5148'), hexc('#4a1c1c'), hexc('#f2efe6')

    head = box_regions(0, 0, 8, 8, 8)
    for name, (x, y, w, h) in head.items():
        c.noisy_rect(x, y, w, h, shade if name == 'bottom' else skin, 9, rng)
        if name in ('right', 'left', 'back', 'top'):
            crack(c, rng, x, y, w, h, crack_col, 5)
    fx, fy = head['front'][:2]
    paint_face(c, rng, fx, fy, skin, shade, deep, eye, blood, opaque=True)

    body = box_regions(16, 16, 8, 12, 4)
    for name, (x, y, w, h) in body.items():
        c.noisy_rect(x, y, w, h, mix(skin, shade, 0.35) if name in ('right', 'left') else skin, 9, rng)
    x, y = body['front'][:2]
    for r in (1, 3, 5, 7):
        for dx in (1, 2, 5, 6):
            c.set(x + dx, y + r, jitter(shade, 6, rng))
        c.set(x + 1, y + r + 1, jitter(deep, 6, rng))
        c.set(x + 6, y + r + 1, jitter(deep, 6, rng))
    for dy in range(0, 8):
        c.set(x + 3, y + dy, jitter(shade, 4, rng))
        c.set(x + 4, y + dy, jitter(shade, 4, rng))
    for dy in range(8, 12):
        for dx in range(8):
            c.set(x + dx, y + dy, jitter(mix(skin, shade, 0.3 + 0.12 * (dy - 8)), 6, rng))
    x, y = body['back'][:2]
    for dy in range(0, 12, 2):
        c.set(x + 3, y + dy, deep)
        c.set(x + 4, y + dy + 1, deep)

    for u, v in ((40, 16), (32, 48)):
        limb(c, rng, u, v, skin, shade, deep, 'arm')
    for u, v in ((0, 16), (16, 48)):
        limb(c, rng, u, v, skin, shade, deep, 'leg')
    paint_mouth_teeth_claws(c, rng)
    c.save(out('entity', 'imitator.png'))


FACE = [
    # rangées 0-4 sur le crâne, 5-7 sur la mâchoire. S ombre, B orbite noire, W pupille, n trou du nez,
    # t/T rictus de dents serrées, d larme noire, . peau (ou transparent sur la couche de corruption)
    "...c....",
    ".SS..SS.",
    "SBBSSBBS",
    "SBWSSWBS",
    ".dSnnSd.",
    "TtTtTtTt",
    ".d....d.",
    "..S..S..",
]


def paint_face(c, rng, fx, fy, skin, shade, deep, eye, blood, opaque):
    """Visage creux façon crâne. opaque=False : seulement les détails (couche posée sur une skin)."""
    for y, row in enumerate(FACE):
        for x, ch in enumerate(row):
            px, py = fx + x, fy + y
            if ch == '.':
                if opaque:
                    c.set(px, py, jitter(skin, 9, rng))
            elif ch == 'c':
                c.set(px, py, jitter(deep, 5, rng) if opaque else (30, 20, 18, 150))
            elif ch == 'S':
                c.set(px, py, jitter(shade, 6, rng) if opaque else (25, 15, 15, 150))
            elif ch == 'B':
                c.set(px, py, BLACK)
            elif ch == 'W':
                c.set(px, py, eye if opaque else BLACK)
            elif ch == 'n':
                c.set(px, py, BLACK)
            elif ch == 'T':
                c.set(px, py, jitter(hexc('#d9cfb4'), 6, rng))
            elif ch == 't':
                c.set(px, py, jitter(hexc('#1c0c0a'), 4, rng))
            elif ch == 'd':
                c.set(px, py, jitter(blood, 4, rng) if opaque else (14, 4, 6, 200))


def paint_mouth_teeth_claws(c, rng):
    """Zones libres de la skin utilisées par la gueule : palais, joues, gorge, langue, dents, bave, griffes.
    De la chair humide en dégradé (plus clair près des dents, presque noir au fond) au lieu d'une boîte noire."""
    flesh_light, flesh, flesh_dark, void = hexc('#8a3138'), hexc('#5e1d24'), hexc('#3a0d13'), hexc('#0c0306')
    # Palais (56,16) : bourrelets de chair qui s'assombrissent vers le fond.
    for y in range(16, 24):
        depth = (y - 16) / 7
        for x in range(56, 64):
            ridge = (y % 2 == 0) and 57 <= x <= 62
            col = mix(flesh_light if ridge else flesh, flesh_dark, depth * 0.8)
            if x in (59, 60):
                col = mix(col, void, 0.35)
            c.set(x, y, jitter(col, 6, rng))
    # Gorge (56,32) : un trou sombre qui s'enfonce, bords rouges.
    for y in range(32, 40):
        for x in range(56, 64):
            d = ((x - 59.5) ** 2 + (y - 36.5) ** 2) ** 0.5 / 4.6
            col = mix(void, flesh_dark, min(1.0, d)) if d < 1.0 else mix(flesh_dark, flesh, min(1.0, d - 1.0))
            c.set(x, y, jitter(col, 4, rng))
    # Joues vues de l'intérieur (56,40) : chair veinée.
    for y in range(40, 48):
        for x in range(56, 64):
            c.set(x, y, jitter(mix(flesh, flesh_dark, (x - 56) / 9), 7, rng))
    for _ in range(4):
        crack(c, rng, 56, 40, 8, 8, hexc('#9a3a44'), 4)
    # Langue / plancher (24,0) : langue au milieu, gencives sur les bords, sillon central.
    for y in range(0, 8):
        for x in range(24, 32):
            edge = x in (24, 31)
            col = flesh_dark if edge else mix(hexc('#6e262c'), flesh_dark, (y / 7) * 0.7)
            if x in (27, 28) and not edge:
                col = mix(col, flesh_dark, 0.5)
            c.set(x, y, jitter(col, 6, rng))
    # Dents de devant (56,24) : longues, jaunies, inégales, des trous entre elles.
    for row in (24, 26):
        for x in range(56, 64):
            gap = (x + row) % 3 == 0
            stained = rng.random() < 0.25
            tooth = hexc('#9c8a60') if stained else hexc('#dcd0b0')
            c.set(x, row, jitter(hexc('#240a0c') if gap else tooth, 5, rng))
            c.set(x, row + 1, jitter(hexc('#3a1214') if gap else mix(tooth, hexc('#6a5236'), 0.35), 5, rng))
    # Deuxième rangée (32,0) : plus petite, plus sombre, au fond.
    for row in (0, 1):
        for x in range(32, 40):
            c.set(x, row, jitter(hexc('#1a0608') if x % 2 else hexc('#b3a27a'), 5, rng))
    # Bave (32,2) : filets pâles et luisants.
    for y in range(2, 8):
        for x in range(32, 34):
            c.set(x, y, jitter(hexc('#d9dfd4') if y < 6 else hexc('#b9c4b8'), 5, rng))
    # Griffes (56,28).
    for y in range(28, 32):
        for x in range(56, 60):
            c.set(x, y, jitter(hexc('#141010') if y < 30 else hexc('#2b2420'), 4, rng))


def static_noise():
    """Grain de télé analogique (gris aléatoire + traînées horizontales) pour le grésillement VHS."""
    rng = new_rng(99)
    c = Canvas(256, 256)
    for y in range(256):
        streak = rng.random() < 0.06
        base = rng.randint(90, 200) if streak else None
        for x in range(256):
            v = base + rng.randint(-25, 25) if streak else rng.randint(0, 255)
            v = max(0, min(255, v))
            c.set(x, y, (v, v, v, 255))
    c.save(out('gui', 'static.png'))


def imitator_corruption():
    """Couche posée PAR-DESSUS n'importe quelle skin : orbites noires, larmes noires, veines, mains pourries,
    gueule, dents et griffes. Même disposition qu'une skin 64x64 ; transparent ailleurs."""
    rng = new_rng(13)
    c = Canvas(64, 64)
    black = hexc('#050404')
    vein = (20, 8, 10, 170)
    dark = (10, 6, 6, 215)
    fx, fy = box_regions(0, 0, 8, 8, 8)['front'][:2]
    paint_face(c, rng, fx, fy, None, None, None, None, hexc('#4a1c1c'), opaque=False)
    for _ in range(3):
        crack(c, rng, fx, fy, 8, 1, (30, 20, 18, 150), 3)
    head = box_regions(0, 0, 8, 8, 8)
    for name in ('right', 'left', 'back', 'top'):
        x, y, w, h = head[name]
        for _ in range(3):
            crack(c, rng, x, y, w, h, vein, 5)
    for name, (x, y, w, h) in box_regions(16, 16, 8, 12, 4).items():
        if name in ('top', 'bottom'):
            continue
        for _ in range(4 if name in ('front', 'back') else 2):
            crack(c, rng, x, y, w, h, vein, 6)
    for u, v in ((40, 16), (32, 48)):
        for name, (x, y, w, h) in box_regions(u, v, 4, 12, 4).items():
            if name in ('top', 'bottom'):
                c.rect(x, y, w, h, dark) if name == 'bottom' else None
                continue
            for dy in range(8, 12):
                for dx in range(w):
                    c.set(x + dx, y + dy, (8, 5, 5, 120 + (dy - 8) * 45))
            crack(c, rng, x, y, w, 8, vein, 4)
    for u, v in ((0, 16), (16, 48)):
        for name, (x, y, w, h) in box_regions(u, v, 4, 12, 4).items():
            if name in ('top', 'bottom'):
                continue
            for dy in range(9, 12):
                for dx in range(w):
                    c.set(x + dx, y + dy, (10, 6, 6, 90 + (dy - 9) * 50))
    paint_mouth_teeth_claws(c, rng)
    c.save(out('entity', 'imitator_corruption.png'))


# ---------------------------------------------------------------- copies ratées
def failed_cow():
    rng = new_rng(11)
    c = Canvas(64, 32)
    hide, patch, muzzle, white = hexc('#d9d6cf'), hexc('#5d6b57'), hexc('#c9a39a'), hexc('#f4f2ec')
    head = box_regions(0, 0, 8, 8, 6)
    body = box_regions(18, 4, 12, 18, 10)
    legs = box_regions(0, 16, 4, 12, 4)
    for region in (head, body, legs):
        for (x, y, w, h) in region.values():
            c.noisy_rect(x, y, w, h, hide, 8, rng)
    for (x, y, w, h) in box_regions(22, 0, 1, 3, 1).values():
        c.noisy_rect(x, y, w, h, hexc('#b8ad8a'), 6, rng)
    for (x, y, w, h) in box_regions(52, 0, 4, 6, 1).values():
        c.noisy_rect(x, y, w, h, muzzle, 6, rng)
    patchable = list(body.values()) + list(legs.values())
    for _ in range(16):
        bounds = rng.choice(patchable)
        bx, by, bw, bh = bounds
        blob(c, rng, bx + rng.randrange(bw), by + rng.randrange(bh), rng.randint(1, 3), patch, bounds)
    fx, fy = head['front'][:2]
    c.noisy_rect(fx, fy, 8, 8, hide, 6, rng)
    c.noisy_rect(fx + 1, fy + 5, 6, 3, muzzle, 6, rng)
    # Des yeux humains, trop bas et trop rapprochés, et un sourire.
    for ex in (1, 5):
        c.set(fx + ex, fy + 3, white)
        c.set(fx + ex + 1, fy + 3, white)
    c.set(fx + 2, fy + 3, BLACK)
    c.set(fx + 5, fy + 3, BLACK)
    for dx in range(2, 6):
        c.set(fx + dx, fy + 7, BLACK)
    c.set(fx + 1, fy + 6, BLACK)
    c.set(fx + 6, fy + 6, BLACK)
    c.save(out('entity', 'failed_cow.png'))


def failed_pig():
    rng = new_rng(23)
    c = Canvas(64, 64)
    base = mix(hexc('#d8a5a0'), hexc('#c9b8b2'), 0.55)
    teeth, gum = hexc('#efe8d8'), hexc('#6e2a2a')
    head = box_regions(0, 0, 8, 8, 8)
    snout = box_regions(16, 16, 4, 3, 1)
    body = box_regions(28, 8, 10, 16, 8)
    legs = box_regions(0, 16, 4, 6, 4)
    for region in (head, snout, body, legs):
        for (x, y, w, h) in region.values():
            c.noisy_rect(x, y, w, h, base, 9, rng)
    fx, fy = head['front'][:2]
    # Pas d'yeux : juste deux creux à peine visibles.
    c.set(fx + 1, fy + 2, jitter(mix(base, BLACK, 0.18), 3, rng))
    c.set(fx + 6, fy + 2, jitter(mix(base, BLACK, 0.18), 3, rng))
    sx, sy = snout['front'][:2]
    c.rect(sx, sy, 4, 3, gum)
    for dx in range(4):
        c.set(sx + dx, sy, teeth if dx % 2 == 0 else hexc('#d9cfb9'))
        c.set(sx + dx, sy + 1, BLACK)
        c.set(sx + dx, sy + 2, teeth if dx % 2 == 1 else hexc('#d9cfb9'))
    for (x, y, w, h) in legs.values():
        c.rect(x, y + h - 1, w, 1, hexc('#4f3c38'))
    c.save(out('entity', 'failed_pig.png'))


def failed_villager():
    rng = new_rng(31)
    c = Canvas(64, 64)
    robe, robe_dark = hexc('#5a5048'), hexc('#3c352f')
    pale, skin, hair = hexc('#cbbcae'), hexc('#bfa48f'), hexc('#2a241f')
    teeth = hexc('#e8e0cc')
    head = box_regions(0, 0, 8, 10, 8)
    for name, (x, y, w, h) in head.items():
        c.noisy_rect(x, y, w, h, hair if name == 'top' else pale, 7, rng)
    for (x, y, w, h) in box_regions(24, 0, 2, 4, 2).values():
        c.noisy_rect(x, y, w, h, mix(pale, skin, 0.6), 6, rng)
    for region in (box_regions(16, 20, 8, 12, 6), box_regions(0, 38, 8, 20, 6), box_regions(44, 22, 4, 8, 4)):
        for (x, y, w, h) in region.values():
            c.noisy_rect(x, y, w, h, robe, 7, rng)
    jacket = box_regions(0, 38, 8, 20, 6)
    for name in ('front', 'back', 'right', 'left'):
        x, y, w, h = jacket[name]
        c.noisy_rect(x, y + h - 3, w, 3, robe_dark, 5, rng)
    mid = box_regions(40, 38, 8, 4, 4)
    for name, (x, y, w, h) in mid.items():
        c.noisy_rect(x, y, w, h, skin if name == 'front' else robe, 6, rng)
    for (x, y, w, h) in box_regions(0, 22, 4, 12, 4).values():
        c.noisy_rect(x, y, w, h, robe_dark, 6, rng)
    fx, fy = head['front'][:2]
    # Yeux : deux trous noirs. Bouche : un sourire trop large avec des dents.
    c.rect(fx + 1, fy + 3, 2, 2, BLACK)
    c.rect(fx + 5, fy + 3, 2, 2, BLACK)
    for dx in range(1, 7):
        c.set(fx + dx, fy + 8, BLACK)
    for dx in (2, 4, 6):
        c.set(fx + dx - 1, fy + 8, teeth)
    c.set(fx, fy + 7, BLACK)
    c.set(fx + 7, fy + 7, BLACK)
    c.save(out('entity', 'failed_villager.png'))


# ---------------------------------------------------------------- lanterne
LANTERN = [
    "................",
    ".......KK.......",
    "......K..K......",
    ".......KK.......",
    ".....KKKKKK.....",
    ".....KhkkkK.....",
    "....KKKKKKKK....",
    "....KggggggK....",
    "....KgGGGGgK....",
    "....KgGwwGgK....",
    "....KgGwwGgK....",
    "....KgGGGGgK....",
    "....KggggggK....",
    "....KKKKKKKK....",
    ".....KkkkkK.....",
    ".....KKKKKK.....",
]


def lantern(lit):
    pal = {
        '.': (0, 0, 0, 0), 'K': hexc('#24242c'), 'k': hexc('#3d3d48'), 'h': hexc('#6a6a78'),
        'g': hexc('#7b52b0') if lit else hexc('#3a2a52'),
        'G': hexc('#d4b6ff') if lit else hexc('#5b437d'),
        'w': hexc('#fffaff') if lit else hexc('#8a76a8'),
    }
    c = Canvas(16, 16)
    for y, row in enumerate(LANTERN):
        for x, ch in enumerate(row):
            c.set(x, y, pal[ch])
    c.save(out('item', 'truth_lantern_lit.png' if lit else 'truth_lantern.png'))


# ---------------------------------------------------------------- visage (jumpscare, logo)
def face():
    rng = new_rng(66)
    c = Canvas(32, 32, (6, 5, 5, 255))
    skin, shade = hexc('#cfc7bb'), hexc('#8f877c')
    eye, blood, teeth = hexc('#fffbe8'), hexc('#5a1414'), hexc('#e9e1cf')
    for y in range(32):
        for x in range(32):
            dx, dy = (x - 15.5) / 9.5, (y - 15.0) / 17.0
            r = dx * dx + dy * dy
            if r < 1.0:
                t = min(1.0, max(0.0, (r - 0.5) / 0.5))
                c.set(x, y, jitter(mix(skin, shade, t), 7, rng))
    for (x0, y0) in ((9, 9), (18, 10)):
        for y in range(y0, y0 + 5):
            for x in range(x0, x0 + 5):
                ex, ey = (x - (x0 + 2)) / 2.6, (y - (y0 + 2)) / 2.6
                if ex * ex + ey * ey < 1.0:
                    c.set(x, y, BLACK)
        c.set(x0 + 2, y0 + 2, eye)
    for y in range(17, 31):
        half = 3.4 * (1 - abs(y - 24) / 8.0) + 0.6
        for x in range(32):
            if abs(x - 15.5) < half:
                c.set(x, y, BLACK)
            elif abs(x - 15.5) < half + 1:
                c.set(x, y, blood)
        if y % 2 == 0 and half > 1.5:
            c.set(int(15.5 - half + 1), y, teeth)
            c.set(int(15.5 + half - 1), y, teeth)
    for _ in range(9):
        crack(c, rng, 8, 2, 16, 28, hexc('#6b5f55'), 4)
    return c


def imitator_eyes():
    """Masque lumineux : deux pupilles (rendu « eyes », visible dans le noir)."""
    c = Canvas(64, 64)
    fx, fy = box_regions(0, 0, 8, 8, 8)['front'][:2]
    for ex in (2, 5):
        c.set(fx + ex, fy + 3, hexc('#fff3c4'))
    c.save(out('entity', 'imitator_eyes.png'))


# ---------------------------------------------------------------- Empreintes et autel (étape 2)
IMPRINT_FACE = [
    ".wwwwww.",
    "wwwwwwww",
    "wKKwwKKw",
    "wKRwwKRw",
    "wwwwwwww",
    "wwwwwwww",
    "wwKKKKww",
    "wwKKKKww",
    ".wKKKKw.",
    "..wwww..",
]

IMPRINT_RIMS = {
    'cabin': ('#6b4a2b', '#a07a4c', '#3a2715'),
    'village': ('#b8901f', '#f3d461', '#6a4e0e'),
    'mine': ('#74747c', '#b9b9c2', '#3a3a41'),
}


def imprint(kind):
    """Un disque de pierre sombre, cerclé de bois, d'or ou de fer, avec le visage étiré de l'Imitateur pressé dedans."""
    rng = new_rng({'cabin': 101, 'village': 202, 'mine': 303}[kind])
    base, hi, lo = (hexc(c) for c in IMPRINT_RIMS[kind])
    c = Canvas(16, 16)
    for y in range(16):
        for x in range(16):
            dx, dy = x - 7.5, y - 7.5
            d = (dx * dx + dy * dy) ** 0.5
            if d > 7.2:
                continue
            if d > 5.9:
                light = -(dx + dy) / 10.0
                col = mix(base, hi, light) if light > 0 else mix(base, lo, -light)
                c.set(x, y, jitter(col, 6, rng))
            else:
                c.set(x, y, jitter(hexc('#231a2e'), 6, rng))
    # Lueur violette autour du visage
    fx, fy = 4, 3
    for y in range(-1, len(IMPRINT_FACE) + 1):
        for x in range(-1, 9):
            px, py = fx + x, fy + y
            inside = 0 <= y < len(IMPRINT_FACE) and 0 <= x < 8 and IMPRINT_FACE[y][x] != '.'
            if not inside and ((px - 7.5) ** 2 + (py - 7.5) ** 2) ** 0.5 < 5.9:
                c.set(px, py, jitter(hexc('#4d3270'), 5, rng))
    for y, row in enumerate(IMPRINT_FACE):
        for x, ch in enumerate(row):
            if ch == 'w':
                col = hexc('#ece4d6') if x < 5 else hexc('#cfc4b2')
                c.set(fx + x, fy + y, jitter(col, 5, rng))
            elif ch == 'K':
                c.set(fx + x, fy + y, hexc('#0a0608'))
            elif ch == 'R':
                c.set(fx + x, fy + y, hexc('#8e1414'))
    c.set(3, 3, hi)
    c.set(4, 2, hi)
    c.save(out('item', f'imprint_{kind}.png'))


def altar_textures():
    rng = new_rng(31337)
    # Côtés : rebord en haut (lignes 0-3), colonne gravée (4-11), socle (12-15)
    side = Canvas(16, 16)
    for y in range(16):
        for x in range(16):
            if y < 4:
                col = hexc('#45444d') if y < 3 else hexc('#1d1c22')
            elif y < 12:
                col = hexc('#2c2b33')
            else:
                col = hexc('#3a3941') if y > 12 else hexc('#4c4b54')
            side.set(x, y, jitter(col, 5, rng))
    runes = [(4, 5), (4, 6), (4, 7), (5, 7), (7, 5), (8, 5), (8, 6), (7, 7), (8, 8), (11, 5), (11, 6), (10, 7), (11, 8),
             (11, 9), (5, 9), (6, 10), (4, 10), (8, 10)]
    for x, y in runes:
        side.set(x, y, hexc('#121116'))
    for i, (x, y) in enumerate([(3, 11), (4, 10), (6, 9), (7, 8), (9, 7), (10, 6), (12, 5)]):
        side.set(x, y, hexc('#5b3a86') if i % 2 == 0 else hexc('#432a63'))
    side.save(out('block', 'altar_side.png'))

    top = Canvas(16, 16)
    for y in range(16):
        for x in range(16):
            edge = x in (1, 14) or y in (1, 14)
            top.set(x, y, jitter(hexc('#1f1e24') if edge else hexc('#2b2a31'), 4, rng))
    # Le triangle de runes qui relie les trois encoches
    for t in range(9):
        top.set(round(8 - t * 3.5 / 8), round(5 + t * 5 / 8), hexc('#3d2a57'))
        top.set(round(8 + t * 3.5 / 8), round(5 + t * 5 / 8), hexc('#3d2a57'))
        top.set(5 + t * 6 // 8, 12, hexc('#3d2a57'))
    for sx, sy in ((7, 3), (3, 10), (10, 10)):
        for y in range(sy - 1, sy + 4):
            for x in range(sx - 1, sx + 4):
                top.set(x, y, hexc('#5a3a80'))
        for y in range(sy, sy + 3):
            for x in range(sx, sx + 3):
                top.set(x, y, hexc('#0b0910'))
    top.save(out('block', 'altar_top.png'))

    bottom = Canvas(16, 16)
    bottom.noisy_rect(0, 0, 16, 16, hexc('#24232a'), 4, rng)
    bottom.save(out('block', 'altar_bottom.png'))

    gem = Canvas(16, 16)
    stops = [hexc('#ffffff'), hexc('#e6d0ff'), hexc('#b47fff'), hexc('#7337cc')]
    for y in range(16):
        for x in range(16):
            d = min(1.0, (((x - 7.5) / 7.5) ** 2 + ((y - 7.5) / 7.5) ** 2) ** 0.5)
            seg = min(2, int(d * 3))
            gem.set(x, y, mix(stops[seg], stops[seg + 1], d * 3 - seg))
    gem.save(out('block', 'altar_gem.png'))


def copy_portal():
    """Le passage vers la Copie : une neige VHS violette qui tourne lentement (16 images animées)."""
    import json
    import math
    frames = 16
    c = Canvas(16, 16 * frames)
    for f in range(frames):
        rng = new_rng(900 + f)
        for y in range(16):
            for x in range(16):
                dx, dy = x - 7.5, y - 7.5
                ang = math.atan2(dy, dx) + f * (2 * math.pi / frames)
                r = (dx * dx + dy * dy) ** 0.5
                v = 0.5 + 0.5 * math.sin(ang * 3 + r * 0.9)
                col = mix(hexc('#120a1c'), hexc('#5b2e8f'), v * 0.85)
                n = rng.random()
                if n < 0.06:
                    col = hexc('#efe6ff')
                elif n < 0.15:
                    col = hexc('#9e7fd9')
                if (y + f) % 4 == 0:
                    col = mix(col, hexc('#000000'), 0.35)
                c.set(x, f * 16 + y, (col[0], col[1], col[2], 190 + int(50 * v)))
    c.save(out('block', 'copy_portal.png'))
    with open(out('block', 'copy_portal.png.mcmeta'), 'w', encoding='utf-8') as fh:
        json.dump({'animation': {'frametime': 2}}, fh)


# ---------------------------------------------------------------- les 12 frayeurs
def paint_box(c, u, v, w, h, d, color_fn):
    """Peint les six faces d'une boîte en UV « box » (même convention que make_tall.faces)."""
    regions = {
        'north': (u + d, v + d, w, h), 'east': (u, v + d, d, h), 'south': (u + d + w + d, v + d, w, h),
        'west': (u + d + w, v + d, d, h), 'up': (u + d, v, w, d), 'down': (u + d + w, v, w, d),
    }
    for face, (x0, y0, ww, hh) in regions.items():
        for y in range(hh):
            for x in range(ww):
                c.set(x0 + x, y0 + y, color_fn(face, x, y, ww, hh))


def tall():
    """Le Grand Mince : noir presque uni, visage pâle sans bouche, doigts trop longs."""
    rng = new_rng(6060)
    c = Canvas(64, 128)
    suit = hexc('#111114')

    def dark(face, x, y, w, h):
        col = jitter(suit, 4, rng)
        if face == 'north' and x == w // 2 and y > 2:
            col = mix(col, hexc('#25252b'), 0.6)
        return col

    def pale(face, x, y, w, h):
        col = jitter(hexc('#cdc8be'), 6, rng)
        if face == 'north':
            if y in (3, 4) and x in (1, 4):
                col = hexc('#060606')
            if y == 6 and 2 <= x <= 3:
                col = mix(col, hexc('#8d867b'), 0.5)
        return col

    def finger(face, x, y, w, h):
        return jitter(hexc('#b5afa4') if y > 1 else hexc('#1a1a1e'), 5, rng)

    paint_box(c, 0, 0, 6, 30, 3, dark)
    paint_box(c, 20, 0, 6, 8, 6, pale)
    paint_box(c, 46, 0, 2, 4, 2, lambda f, x, y, w, h: jitter(hexc('#9d978c'), 5, rng))
    for u, v in [(0, 34), (8, 34), (16, 34), (24, 34), (0, 62), (8, 62), (16, 62), (24, 62)]:
        paint_box(c, u, v, 2, 23, 2, dark)
    paint_box(c, 32, 34, 1, 8, 1, finger)
    c.save(out('entity', 'tall.png'))
    # Masque lumineux (GeckoLib) : le visage luit à peine, pour qu'on le devine la nuit au bord du brouillard.
    glow = Canvas(64, 128)
    for y in range(6, 14):
        for x in range(26, 32):
            r, g, b, a = c.get(x, y)
            if a and r + g + b > 200:
                glow.set(x, y, (int(r * 0.42), int(g * 0.42), int(b * 0.45), 255))
    glow.save(out('entity', 'tall_glowmask.png'))


def tree_face():
    """Le visage de l'Arbre qui sourit : orbites creusées, sourire immense, dents de bois ; yeux lumineux à part."""
    rng = new_rng(4242)
    hole = hexc('#140b06')
    tooth = hexc('#cdb88e')
    for name, mouth_h in (('tree_grin', 7), ('tree_grin_open', 15)):
        c = Canvas(32, 32)
        # orbites
        for cx in (9, 22):
            for y in range(8, 15):
                for x in range(cx - 4, cx + 4):
                    if ((x - cx + 0.5) / 3.6) ** 2 + ((y - 11) / 3.2) ** 2 <= 1:
                        c.set(x, y, jitter(hole, 3, rng))
        # sourire : un croissant d'un bord à l'autre, plus haut sur les côtés
        top = 18
        for x in range(2, 30):
            curve = int(round(((x - 15.5) / 13.5) ** 2 * 5))
            y0 = top - curve
            y1 = y0 + mouth_h - (curve // 2 if mouth_h < 10 else 0)
            for y in range(y0, min(31, y1)):
                deep = (y - y0) / max(1, y1 - y0)
                col = mix(hole, hexc('#4a0d08'), 0.6 * (1 - abs(deep - 0.5) * 2)) if mouth_h > 10 else hole
                c.set(x, y, jitter(col, 3, rng))
            # dents en scie en haut et en bas
            if x % 2 == 0:
                c.set(x, y0, tooth)
                if mouth_h > 10:
                    c.set(x, y0 + 1, mix(tooth, hole, 0.3))
            if x % 2 == 1 and y1 - 1 < 31:
                c.set(x, y1 - 1, tooth)
                if mouth_h > 10:
                    c.set(x, y1 - 2, mix(tooth, hole, 0.3))
        c.save(out('entity', f'{name}.png'))
    eyes = Canvas(32, 32)
    for cx in (9, 22):
        for (dx, dy, a) in ((0, 0, 255), (1, 0, 255), (0, 1, 255), (1, 1, 255), (-1, 0, 110), (2, 0, 110), (0, -1, 110), (1, 2, 110)):
            eyes.set(cx - 1 + dx, 10 + dy, (255, 246, 214, a))
    eyes.save(out('entity', 'tree_eyes.png'))


def slot_eye():
    """Un œil injecté de sang, pour les cases de l'inventaire vivant."""
    c = Canvas(16, 16)
    rng = new_rng(777)
    for y in range(16):
        for x in range(16):
            d = ((x - 7.5) / 7.2) ** 2 + ((y - 7.5) / 5.2) ** 2
            if d <= 1:
                col = jitter(hexc('#efe7dc'), 5, rng)
                if d > 0.55 and rng.random() < 0.18:
                    col = hexc('#b3241c')
                c.set(x, y, col)
    for y in range(16):
        for x in range(16):
            r = ((x - 8.0) ** 2 + (y - 7.5) ** 2) ** 0.5
            if r <= 3.6:
                c.set(x, y, mix(hexc('#3d0a06'), hexc('#8b1a10'), r / 3.6))
            if r <= 1.6:
                c.set(x, y, hexc('#050303'))
    c.set(7, 6, hexc('#ffffff'))
    c.save(out('gui', 'slot_eye.png'))


def old_tv():
    """Une vieille télé à tube : bois sombre, cadre de plastique, écran éteint."""
    rng = new_rng(1984)
    side = Canvas(16, 16)
    for y in range(16):
        for x in range(16):
            grain = (x * 3 + (y // 3)) % 7 == 0
            side.set(x, y, jitter(hexc('#3b2516') if not grain else hexc('#2c1a0f'), 5, rng))
    side.save(out('block', 'old_tv_side.png'))
    top = Canvas(16, 16)
    for y in range(16):
        for x in range(16):
            vent = 4 <= y <= 11 and x % 2 == 0 and 3 <= x <= 12
            top.set(x, y, jitter(hexc('#141416') if vent else hexc('#26262b'), 4, rng))
    top.save(out('block', 'old_tv_top.png'))
    front = Canvas(16, 16)
    for y in range(16):
        for x in range(16):
            frame = x < 2 or x > 13 or y < 2 or y > 11
            knobs = y >= 12 and x in (11, 13) and y in (13, 14)
            col = hexc('#2d2d33') if frame else mix(hexc('#1b2620'), hexc('#2f3d35'), ((x - 7.5) ** 2 + (y - 6.5) ** 2) / 60)
            if knobs:
                col = hexc('#9a9aa2')
            front.set(x, y, jitter(col, 3, rng))
    front.save(out('block', 'old_tv_front.png'))


def main():
    for kind in IMPRINT_RIMS:
        imprint(kind)
    altar_textures()
    copy_portal()
    tall()
    tree_face()
    slot_eye()
    old_tv()
    imitator_true()
    imitator_eyes()
    imitator_corruption()
    static_noise()
    failed_cow()
    failed_pig()
    failed_villager()
    lantern(False)
    lantern(True)
    # Le jumpscare et le logo viennent maintenant de l'image d'horreur (tools/art/jumpscare_source.png).
    vignette = Canvas(128, 128)
    for y in range(128):
        for x in range(128):
            dx, dy = (x - 63.5) / 63.5, (y - 63.5) / 63.5
            d = min(1.0, (dx * dx + dy * dy) ** 0.5)
            a = max(0.0, (d - 0.35) / 0.65) ** 1.6
            vignette.set(x, y, (0, 0, 0, int(255 * a)))
    vignette.save(out('gui', 'dread_vignette.png'))
    print('textures OK')


if __name__ == '__main__':
    main()
