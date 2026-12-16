"""Génère le Creux : modèle GeckoLib, animations et textures (128x128 + masque lumineux).

Ce que voit le traître à la place de ses amis : une masse trapue, deux fois plus large qu'un joueur pour à peu près
sa hauteur, voûtée vers l'avant. Épaules énormes, bras courts (les mains aux doigts boudinés pendent à la taille),
jambes courtes et épaisses. Peau grise froissée comme du papier mâché (facettes, plis et cassures peints, ombres
marquées), veines noires, vêtements sombres en lambeaux. Grosse tête ronde et cabossée, sans visage : une cavité
ronde et profonde (vraie cavité en 3D, en entonnoir) bordée de trois anneaux de dents qui s'enfoncent vers le fond,
où couve une lueur rouge (creux_glow.png). Quelques cheveux collés.

Os : root, body, head, teeth_outer, teeth_inner, eyes (repère vide au centre du trou), right_arm, right_hand,
left_arm, left_hand, right_leg, left_leg. Aucune rotation de repos sur les os (tout est dans les cubes).

Sorties (assets/copieconforme/) :
  geo/entity/creux.geo.json, animations/entity/creux.animation.json,
  textures/entity/creux.png et textures/entity/creux_glow.png (même taille, transparent sauf la braise)

Usage : python tools/make_creux.py
Aperçu : python tools/geo_preview.py creux --anim animation.creux.walk --times 0,0.25,0.5,0.75

Faces est/ouest : dans GeckoLib, la face JSON « east » est rendue du côté -X du modèle (la droite de la créature)
et « west » du côté +X ; tools/geo_preview.py les dessine inversées. Ici rien n'en dépend : les côtés est/ouest
sont peints pareil, et les pièces dont l'intérieur et l'extérieur diffèrent (murs de la cavité, biseaux) sont
tournées autour de Z pour que leur face intérieure soit « up » et l'extérieure « down ».
"""
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from geo_kit import bone, box_regions, faces, geometry, kf, texture_path, write  # noqa: E402
from pixels import Canvas, hexc, jitter, mix, new_rng  # noqa: E402

TEX = 128
NAME = 'creux'


# ================================================================== petite géométrie
def rot_point(p, pivot, rot):
    """Position du point p (pixels du modèle) après la rotation rot (degrés, convention GeckoLib/Blockbench :
    X positif = pencher vers l'avant) autour de pivot. Même calcul que GeckoLib : X miroir, Z puis Y puis X."""
    rx, ry, rz = rot
    x, y, z = -(p[0] - pivot[0]), p[1] - pivot[1], p[2] - pivot[2]
    a = math.radians(-rx)
    y, z = y * math.cos(a) - z * math.sin(a), y * math.sin(a) + z * math.cos(a)
    a = math.radians(-ry)
    x, z = x * math.cos(a) + z * math.sin(a), -x * math.sin(a) + z * math.cos(a)
    a = math.radians(rz)
    x, y = x * math.cos(a) - y * math.sin(a), x * math.sin(a) + y * math.cos(a)
    return (pivot[0] - x, pivot[1] + y, pivot[2] + z)


PARTS = []      # cubes : os, origine, taille, rotation, pivot, gonflement, peintre
BONES = []      # (nom, parent, pivot)


def new_bone(name, parent, pivot):
    BONES.append((name, parent, tuple(round(v, 3) for v in pivot)))


def part(bone_name, origin, size, paint, rot=None, pivot=None, inflate=None):
    if any(abs(s - round(s)) > 1e-6 for s in size):
        raise SystemExit(f'taille non entière {size} (1 texel par pixel)')
    PARTS.append({'bone': bone_name, 'origin': [round(v, 3) for v in origin], 'size': [int(round(s)) for s in size],
                  'paint': paint, 'rot': rot, 'pivot': pivot, 'inflate': inflate})


def centered(bone_name, center, size, paint, rot=None, inflate=None):
    """Cube placé par son centre (et tourné autour de son centre)."""
    origin = [center[i] - size[i] / 2 for i in range(3)]
    part(bone_name, origin, size, paint, rot=rot, pivot=tuple(center) if rot else None, inflate=inflate)


def side_wall(bone_name, x0, x1, y0, y1, z0, z1, inner_plus_x, paint):
    """Mur latéral : cube tourné de ±90° autour de Z, face intérieure (vers l'axe X=0) = « up », extérieure = « down »."""
    center = ((x0 + x1) / 2, (y0 + y1) / 2, (z0 + z1) / 2)
    size = (y1 - y0, x1 - x0, z1 - z0)       # x local = hauteur, y local = épaisseur
    centered(bone_name, center, size, paint, rot=(0, 0, 90 if inner_plus_x else -90))


# ================================================================== boîte à peinture
def clamp(v):
    return max(0, min(255, int(round(v))))


def vnoise(x, y, seed=0, s=3.0):
    """Bruit de valeur lissé (taches douces, pas du bruit pixel par pixel)."""
    gx, gy = x / s, y / s
    x0, y0 = math.floor(gx), math.floor(gy)
    fx, fy = gx - x0, gy - y0

    def h(ix, iy):
        n = (ix * 374761393 + iy * 668265263 + seed * 982451653) & 0xFFFFFFFF
        n = ((n ^ (n >> 13)) * 1274126177) & 0xFFFFFFFF
        return ((n ^ (n >> 16)) & 0xFFFF) / 65535.0
    sx, sy = fx * fx * (3 - 2 * fx), fy * fy * (3 - 2 * fy)
    a, b, c, d = h(x0, y0), h(x0 + 1, y0), h(x0, y0 + 1), h(x0 + 1, y0 + 1)
    return a + (b - a) * sx + (c - a) * sy + (a - b - c + d) * sx * sy


# palette : peau de papier mâché gris pâle un peu jauni, ombres froides ; tissus presque noirs
SKIN_HI = hexc('#b4afa2')
SKIN_SH = hexc('#878279')
SKIN_DARK = hexc('#38333d')      # teinte des ombres et des plis
SKIN_LIGHT = hexc('#ece6d6')     # teinte des arêtes éclairées
BRUISE = hexc('#756f86')
SALLOW = hexc('#b8ad86')
RIM = hexc('#6a3b3c')            # lèvre enflammée autour du trou
VEIN = hexc('#0b080a')
VEIN_HALO = hexc('#4a4150')
CLOTH = hexc('#2a2b32')
CLOTH_HI = hexc('#41434d')
CLOTH_SH = hexc('#17181c')
CLOTH_DARK = hexc('#08080c')
CLOTH_LIGHT = hexc('#575a67')
FRAY = hexc('#5b5d67')
DIRT = hexc('#3a342c')
PANTS = hexc('#1f1f23')
PANTS_HI = hexc('#32333a')
PANTS_SH = hexc('#101013')
FLESH = hexc('#2c1517')
FLESH_DEEP = hexc('#120707')
VOID = hexc('#040203')
EMBER = hexc('#560a06')
TOOTH = hexc('#ddd5c1')
TOOTH_MID = hexc('#b3a890')
TOOTH_BASE = hexc('#7c6f5e')
GUM = hexc('#4a1417')
HAIR = hexc('#110f11')
HAIR_HI = hexc('#2f2823')
NAIL = hexc('#2a2023')
CLEAR = (0, 0, 0, 0)
SIDES = ('north', 'south', 'east', 'west')


def tint(col, f, dark, light):
    """f < 1 : assombrit vers une teinte d'ombre ; f > 1 : éclaircit vers une teinte de lumière."""
    if f < 1:
        return mix(col, dark, min(1.0, (1 - f) * 1.3))
    return mix(col, light, min(1.0, (f - 1) * 1.6))


def face_light(face, x, y, w, h, top=0.08, bottom=0.3, edge=0.08):
    """Lumière peinte : dessus clair, dessous sombre, dégradé vertical marqué, arêtes latérales assombries."""
    if face == 'up':
        return 1.08
    if face == 'down':
        return 0.58
    f = 1 + top - (top + bottom) * (y + 0.5) / h
    if w >= 3 and (x == 0 or x == w - 1):
        f -= edge
    return f


def skin_tone(gx, gy, seed):
    n = vnoise(gx, gy, seed, 3.5)
    col = mix(SKIN_HI, SKIN_SH, 0.3 + 0.25 * n)
    m = vnoise(gx + 40, gy + 17, seed + 5, 5.0)
    if m > 0.7:
        col = mix(col, BRUISE, min(0.3, (m - 0.7) * 1.6))
    elif m < 0.24:
        col = mix(col, SALLOW, min(0.3, (0.24 - m) * 1.4))
    return col


def cloth_px(gx, gy, seed, face, x, y, w, h, base=CLOTH, hi=CLOTH_HI, sh=CLOTH_SH, top=0.12, bottom=0.22):
    n = vnoise(gx, gy, seed, 2.2)
    col = mix(mix(hi, sh, 0.3 + 0.5 * n), base, 0.55)
    return tint(col, face_light(face, x, y, w, h, top, bottom, 0.1), CLOTH_DARK, CLOTH_LIGHT)


def each(region):
    x0, y0, w, h = region
    for y in range(h):
        for x in range(w):
            yield x0 + x, y0 + y, x, y, w, h


def put(c, region, x, y, col, k=1.0):
    """Mélange une couleur dans un texel d'une face (coordonnées locales à la face), si dans les bornes et opaque."""
    x0, y0, w, h = region
    if 0 <= x < w and 0 <= y < h:
        old = c.get(x0 + x, y0 + y)
        if old[3]:
            c.set(x0 + x, y0 + y, mix(old, col, k))


def fill(c, regs, fn, rng, amount=2):
    for face, region in regs.items():
        for gx, gy, x, y, w, h in each(region):
            col = fn(face, gx, gy, x, y, w, h)
            if col is not None:
                c.set(gx, gy, jitter(col, amount, rng) if col[3] else col)


def line(c, region, p0, p1, col, k=1.0, light=None):
    """Segment (Bresenham) dans une face ; light = couleur d'un liseré clair juste au-dessus (pli de tissu)."""
    (xa, ya), (xb, yb) = p0, p1
    dx, dy = abs(xb - xa), -abs(yb - ya)
    sx, sy = (1 if xa < xb else -1), (1 if ya < yb else -1)
    err = dx + dy
    while True:
        put(c, region, xa, ya, col, k)
        if light is not None:
            put(c, region, xa, ya - 1, light, 0.5)
        if xa == xb and ya == yb:
            break
        e2 = 2 * err
        if e2 >= dy:
            err += dy
            xa += sx
        if e2 <= dx:
            err += dx
            ya += sy


def draw_veins(c, rng, region, count, reach=0.8, direction='up'):
    """Veines noires continues : partent d'un bord (le bas par défaut), serpentent par petits pas, se ramifient
    une fois ou deux et s'éclaircissent vers le bout (pas de points isolés)."""
    x0, y0, w, h = region
    if w < 3 or h < 3:
        return
    for _ in range(count):
        if direction in ('up', 'down'):
            x, y, span = rng.randrange(1, w - 1), (h - 1 if direction == 'up' else 0), h
        else:
            x, y, span = (w - 1 if direction == 'left' else 0), rng.randrange(1, h - 1), w
        stack = [(x, y, max(3, int(round(span * reach * rng.uniform(0.75, 1.0)))), 0)]
        while stack:
            x, y, n, depth = stack.pop()
            drift = rng.choice((-1, 1))
            last_step = 0
            for i in range(n):
                if not (0 <= x < w and 0 <= y < h):
                    break
                t = i / max(1, n - 1)
                put(c, region, x, y, VEIN, max(0.3, 0.9 - t * 0.55 - depth * 0.25))
                if depth == 0 and i < n * 0.4:
                    put(c, region, x - drift, y, VEIN_HALO, 0.3)           # gonflement de la veine
                if depth < 1 and i > 1 and rng.random() < 0.2 and n - i > 3:
                    stack.append((x - drift, y, (n - i) // 2 + 1, depth + 1))
                if rng.random() < 0.12:
                    drift = -drift                                   # la veine serpente
                step = drift if (rng.random() < 0.42 and last_step == 0) else 0
                last_step = step
                if direction == 'up':
                    y, x = y - 1, x + step
                elif direction == 'down':
                    y, x = y + 1, x + step
                elif direction == 'left':
                    x, y = x - 1, y + step
                else:
                    x, y = x + 1, y + step


def paper(c, rng, region, face, seed, density=1.0, top=0.08, bottom=0.3):
    """Peau de papier mâché froissé : des plis droits traversent la face (trait sombre, liseré clair d'un côté) et
    la découpent en facettes polygonales légèrement plus claires ou plus sombres, sur le dégradé d'ombre."""
    x0, y0, w, h = region
    n = max(1, int(round(density * math.sqrt(w * h) / 2.6)))
    creases = []
    for _ in range(n):
        px, py = rng.uniform(0, w), rng.uniform(0, h)
        ang = rng.uniform(0, math.pi)
        half = rng.uniform(1.5, 4.5)
        creases.append((px, py, math.cos(ang), math.sin(ang), half, rng.choice((-1, 1))))
    for y in range(h):
        for x in range(w):
            cx, cy = x + 0.5, y + 0.5
            code, crease, edge = 0, False, False
            for i, (px, py, dx, dy, half, s) in enumerate(creases):
                dist = (cx - px) * dy - (cy - py) * dx                # distance signée à la ligne du pli
                along = (cx - px) * dx + (cy - py) * dy
                if dist > 0:
                    code |= 1 << i
                if abs(along) <= half:
                    if abs(dist) < 0.5:
                        crease = True
                    elif 0.5 <= dist * s < 1.5:
                        edge = True
            facet = (((code + 1) * 2654435761 + seed * 40503) % 997) / 997.0 - 0.5
            f = face_light(face, x, y, w, h, top, bottom) * (1 + 0.075 * facet)
            col = tint(skin_tone(x0 + x, y0 + y, seed), f, SKIN_DARK, SKIN_LIGHT)
            if crease:
                col = mix(col, SKIN_DARK, 0.33)
            elif edge:
                col = mix(col, SKIN_LIGHT, 0.12)
            c.set(x0 + x, y0 + y, jitter(col, 1, rng))


def combine(*pairs):
    """Peintre composé : [(peintre, faces), ...] ; faces None = toutes les faces restantes."""
    def paint(c, regs):
        used = set()
        for painter, fs in pairs:
            if fs is None:
                sub = {k: v for k, v in regs.items() if k not in used}
            else:
                sub = {k: v for k, v in regs.items() if k in fs}
                used.update(fs)
            painter(c, sub)
    return paint


def frayed_bottom(c, rng, regs, cut_choices=(0, 0, 1, 1, 2), fray=FRAY):
    """Bas de tissu en lambeaux : texels retirés (découpe), fils clairs au bord."""
    for face in SIDES:
        if face not in regs:
            continue
        x0, y0, w, h = regs[face]
        for x in range(w):
            cut = rng.choice(cut_choices)
            for y in range(h - cut, h):
                c.set(x0 + x, y0 + y, CLEAR)
            if h - cut - 1 >= 0 and rng.random() < 0.65:
                put(c, regs[face], x, h - cut - 1, fray, 0.8)


# ---------------------------------------------------------------- matières
def skin_painter(seed, veins=(), density=1.0, bottom=0.3, top_shadow=0):
    """Peau froissée ; veins = [(faces, nombre, portée, direction)] ; top_shadow = rangées ombrées sous un tissu."""
    def paint(c, regs):
        rng = new_rng(seed)
        for face, region in regs.items():
            paper(c, rng, region, face, seed, density if face in SIDES else density * 0.7, bottom=bottom)
            if top_shadow and face in SIDES:
                for y in range(min(top_shadow, region[3])):
                    for x in range(region[2]):
                        put(c, region, x, y, SKIN_DARK, 0.55 - 0.3 * y / top_shadow)
        for fs, n, reach, direction in veins:
            for face in fs:
                if face in regs:
                    draw_veins(c, rng, regs[face], n, reach, direction)
    return paint


def cavity_painter(seed, depth=0.0):
    """Chair sombre et humide de la cavité, plus noire avec la profondeur."""
    def paint(c, regs):
        rng = new_rng(seed)

        def fn(face, gx, gy, x, y, w, h):
            col = mix(FLESH, FLESH_DEEP, min(1.0, depth + 0.45 * vnoise(gx, gy, seed, 1.6)))
            if rng.random() < 0.05:
                col = mix(col, hexc('#4d2224'), 0.6)            # reflets humides
            return col
        fill(c, regs, fn, rng, 1)
    return paint


def shirt_painter(seed, holes=(), folds=(), hem=None):
    """Haut sombre en lambeaux. holes = [(face, cx, cy, rx, ry)] trous qui montrent la peau froissée ;
    folds = [(face, (x0, y0), (x1, y1))] plis ; hem = bas déchiré en découpe."""
    def paint(c, regs):
        rng = new_rng(seed)
        fill(c, regs, lambda face, gx, gy, x, y, w, h: cloth_px(gx, gy, seed, face, x, y, w, h), rng)
        for face, a, b in folds:
            if face in regs:
                line(c, regs[face], a, b, CLOTH_DARK, 0.6, light=CLOTH_HI)
        for face, cx, cy, rx, ry in holes:
            if face not in regs:
                continue
            region = regs[face]
            tmp = Canvas(region[2], region[3])
            paper(tmp, rng, (0, 0, region[2], region[3]), 'north', seed + 4, 1.2, bottom=0.15)
            for gx, gy, x, y, w, h in each(region):
                d = math.hypot((x - cx) / rx, (y - cy) / ry) + rng.uniform(-0.18, 0.18)
                if d < 1:
                    col = tmp.get(x, y)
                    if d > 0.6 and y < cy:
                        col = mix(col, SKIN_DARK, 0.4)                   # ombre du bord du tissu
                    c.set(gx, gy, col)
                elif d < 1.4:
                    c.set(gx, gy, jitter(FRAY if rng.random() < 0.45 else CLOTH_DARK, 3, rng))
        if hem:
            frayed_bottom(c, rng, regs, hem)
    return paint


# ================================================================== le modèle
# Repères (pixels) : pieds à y=0, devant = -Z. Jambes courtes (11, pieds compris), ventre en tonneau, torse large
# de 18 penché de 30°, bosse dans le dos (point le plus haut), tête 12x12x10 enfoncée entre les trapèzes et
# projetée en avant, plus basse que la bosse.
HIP_Y = 11.0
LEG_X = 4.4
OUT = {'right': 1, 'left': -1}       # signe de la rotation Z qui écarte un membre du corps (bras/jambe)


def leg_painter(seed):
    """Jambe courte et épaisse : pantalon sombre arraché en dents de scie sous le genou, mollet gris froissé."""
    def paint(c, regs):
        rng = new_rng(seed)
        torn = 6
        for face, region in regs.items():
            x0, y0, w, h = region
            if face == 'down':
                paper(c, rng, region, face, seed)
                continue
            for gx, gy, x, y, w, h in each(region):
                c.set(gx, gy, jitter(cloth_px(gx, gy, seed, face, x, y, w, h, PANTS, PANTS_HI, PANTS_SH, 0.06, 0.1), 2, rng))
            if face == 'up':
                continue
            line(c, region, (1 + seed % 2, 0), (1 + seed % 2, torn - 2), PANTS_SH, 0.7, light=PANTS_HI)
            put(c, region, 3, torn - 2, PANTS_HI, 0.4)                  # genou usé
            put(c, region, 2, torn - 2, PANTS_HI, 0.3)
            tmp = Canvas(w, h)
            paper(tmp, rng, (0, 0, w, h), face, seed + 3, 0.8, top=0.0, bottom=0.4)
            for x in range(w):
                e = torn + rng.choice((0, 0, 1, -1, 1, 2))
                for y in range(max(0, e), h):
                    col = tmp.get(x, y)
                    if y == e:
                        col = mix(col, SKIN_DARK, 0.65)                  # ombre portée du tissu
                    c.set(x0 + x, y0 + y, col)
                if 0 <= e - 1 < h and rng.random() < 0.7:
                    put(c, region, x, e - 1, FRAY, 0.7)
            if face in ('north', 'south'):
                draw_veins(c, rng, (x0, y0 + torn + 1, w, h - torn - 1), 1, 1.0, 'up')
    return paint


def foot_painter(seed):
    """Pied nu, large et gris : trois gros orteils, ongles noirs, plante sale."""
    def paint(c, regs):
        rng = new_rng(seed)
        for face, region in regs.items():
            paper(c, rng, region, face, seed, 0.9, top=0.0, bottom=0.35)
        for gx, gy, x, y, w, h in each(regs['down']):
            c.set(gx, gy, mix(c.get(gx, gy), DIRT, 0.6))
        region = regs['north']
        for x in range(region[2]):
            if x % 2 == 1:
                put(c, region, x, 0, SKIN_DARK, 0.6)                    # sillons entre les orteils
                put(c, region, x, 1, SKIN_DARK, 0.35)
            else:
                put(c, region, x, 1, NAIL, 0.75)                        # ongles
        region = regs['up']                                             # dessus retourné : l'avant est en bas
        for x in range(region[2]):
            put(c, region, x, region[3] - 1, SKIN_DARK if x % 2 else NAIL, 0.55)
            if x % 2:
                put(c, region, x, region[3] - 2, SKIN_DARK, 0.35)
    return paint


for side in ('right', 'left'):
    sx = -1 if side == 'right' else 1
    new_bone(f'{side}_leg', 'root', (sx * LEG_X, HIP_Y - 0.5, 0.2))
    part(f'{side}_leg', (sx * LEG_X - 2.5, 2, -2.3), (5, 9, 5), leg_painter(11 if sx < 0 else 12))
    part(f'{side}_leg', (sx * LEG_X - 3, 0, -4.8), (6, 2, 7), foot_painter(13 if sx < 0 else 14))

# --- tronc : ventre en tonneau, torse large penché, bosse, trapèzes --------------------------------
new_bone('body', 'root', (0, HIP_Y - 0.5, 0.5))


def belly_painter(c, regs):
    """Ventre : chemise en lambeaux (trous, ourlet arraché qui laisse voir la peau grise), ceinture du pantalon."""
    rng = new_rng(21)
    for face, region in regs.items():
        x0, y0, w, h = region
        if face in ('up', 'down'):
            fill(c, {face: region}, lambda f, gx, gy, x, y, w, h: cloth_px(gx, gy, 21, f, x, y, w, h, PANTS, PANTS_HI, PANTS_SH), rng)
            continue
        fill(c, {face: region}, lambda f, gx, gy, x, y, w, h: cloth_px(gx, gy, 22, f, x, y, w, h, top=0.04, bottom=0.12), rng)
        tmp = Canvas(w, h)
        paper(tmp, rng, (0, 0, w, h), face, 23, 1.1, top=0.0, bottom=0.2)
        for x in range(w):                                    # ourlet arraché : la peau grise apparaît dessous
            hem = h - 3 - rng.choice((0, 0, 0, 1, 1, 2))
            for y in range(hem, h - 3):
                col = tmp.get(x, y)
                c.set(x0 + x, y0 + y, mix(col, SKIN_DARK, 0.5) if y == hem else col)
            if rng.random() < 0.6:
                put(c, region, x, hem - 1, FRAY, 0.6)
            for y in range(h - 3, h):                         # ceinture et haut du pantalon
                col = cloth_px(x0 + x, y0 + y, 24, face, x, y, w, h, PANTS, PANTS_HI, PANTS_SH)
                c.set(x0 + x, y0 + y, jitter(mix(col, CLOTH_DARK, 0.45) if y == h - 3 else col, 2, rng))
        if face == 'north':                                   # grand accroc sur le ventre
            for gx, gy, x, y, w, h in each(region):
                d = math.hypot((x - 9.5) / 2.4, (y - 2.6) / 1.7) + rng.uniform(-0.15, 0.15)
                if d < 1:
                    c.set(gx, gy, tmp.get(x, y))
                elif d < 1.4:
                    c.set(gx, gy, jitter(FRAY if rng.random() < 0.4 else CLOTH_DARK, 3, rng))
            line(c, region, (2, 1), (5, 4), CLOTH_DARK, 0.55, light=CLOTH_HI)
            draw_veins(c, rng, (x0 + 7, y0 + 1, 5, 3), 1, 1.0, 'right')


part('body', (-7.5, HIP_Y - 1.5, -5), (15, 9, 9), belly_painter)

CHEST_PIVOT = (0, HIP_Y + 6.5, 2.5)
CHEST_TILT = 30.0
CHEST_H = 12


def chest_pt(local):
    """Point du repère « torse droit » (x, y, z) vers le torse penché."""
    return rot_point(local, CHEST_PIVOT, (CHEST_TILT, 0, 0))


CY = CHEST_PIVOT[1]
LOW_H = 7                                # bas du torse en tonneau ; le haut (épaules) est en retrait devant
part('body', (-9, CY, -4), (18, LOW_H, 8),
     shirt_painter(25, holes=[('north', 4.0, 4.0, 2.2, 1.7), ('east', 3.5, 3.5, 1.6, 1.6), ('south', 12.5, 3.5, 2.2, 1.6)],
                   folds=[('north', (1, 1), (6, 5)), ('north', (16, 1), (12, 5)), ('south', (2, 5), (15, 5)),
                          ('east', (1, 1), (5, 5)), ('west', (6, 1), (2, 5))]),
     rot=(CHEST_TILT, 0, 0), pivot=CHEST_PIVOT)
part('body', (-8, CY + LOW_H, -2), (16, CHEST_H - LOW_H, 6),
     shirt_painter(30, holes=[('west', 2.5, 2.0, 1.5, 1.4), ('south', 4.0, 2.0, 2.0, 1.3)],
                   folds=[('north', (2, 0), (5, 3)), ('north', (13, 0), (10, 3)), ('south', (2, 3), (13, 3))]),
     rot=(CHEST_TILT, 0, 0), pivot=CHEST_PIVOT)
# bosse du dos : la peau grise crève le tissu sur les vertèbres
centered('body', chest_pt((0, CY + CHEST_H - 2.2, 3.9)), (14, 5, 5),
         combine((skin_painter(26, veins=[(('south',), 2, 0.9, 'up')], density=1.2), ('south', 'up')),
                 (shirt_painter(27, folds=[('north', (1, 1), (12, 1))]), None)),
         rot=(CHEST_TILT + 28, 0, 0))
# trapèzes massifs qui montent vers la tête (épaules haussées, pas de cou), sous le tissu
for side in ('right', 'left'):
    sx = -1 if side == 'right' else 1
    centered('body', chest_pt((sx * 5.6, CY + CHEST_H - 0.3, 1.0)), (7, 3, 6),
             shirt_painter(28 + sx, holes=[('up', 3.0 + sx, 2.5, 1.4, 1.4)], folds=[('north', (0, 1), (6, 1))]),
             rot=(CHEST_TILT, 0, -sx * 14))


# lambeaux qui pendent du bas de la chemise (sur le ventre et dans le dos)
def rag_painter(seed):
    def paint(c, regs):
        rng = new_rng(seed)
        fill(c, regs, lambda face, gx, gy, x, y, w, h: cloth_px(gx, gy, seed, face, x, y, w, h, bottom=0.35), rng)
        frayed_bottom(c, rng, regs, (0, 1, 1, 2, 3))
        for face in ('north', 'south'):
            line(c, regs[face], (1, 0), (1 + seed % 2, regs[face][3] - 2), CLOTH_DARK, 0.5)
    return paint


centered('body', (-3.2, HIP_Y + 3.6, -5.35), (5, 5, 1), rag_painter(31), rot=(-6, 0, 5), inflate=-0.15)
centered('body', (5.0, HIP_Y + 3.2, -5.1), (3, 4, 1), rag_painter(32), rot=(-4, 0, -8), inflate=-0.15)
centered('body', (1.5, HIP_Y + 3.4, 4.45), (6, 5, 1), rag_painter(33), rot=(5, 0, 3), inflate=-0.15)

# --- tête ronde, cabossée, creusée d'une cavité ---------------------------------------------------
HW = HH = 12
HD = 10
HB = HIP_Y + 5.8                        # bas de la tête : elle pend devant le torse, entre les épaules
HEAD_BACK = -3.4                        # l'arrière du crâne rentre dans le haut du torse
HF = HEAD_BACK - HD                     # plan de la face (le trou)
HOLE_C = (0.0, HB + 6.0, HF)            # centre du trou, sur le plan de la face
new_bone('head', 'body', (0, HB + 2.5, HEAD_BACK - 2.5))


def head_skin(seed, veins=(), hair_up=False, hair_back=False, rim=None, dents=0, radial=None):
    """Peau du crâne froissée ; rim(x, y, w, h) -> True près du trou (lèvre enflammée) ; radial = côté du trou
    ('down', 'up', 'left', 'right') vers lequel convergent des plis de peau tirée ; hair_* = cheveux collés ;
    dents = creux cabossés (ombre en haut, reflet en bas)."""
    base = skin_painter(seed, veins=veins, density=1.0, bottom=0.18)

    def paint(c, regs):
        base(c, regs)
        rng = new_rng(seed + 100)
        if hair_up and 'up' in regs:                 # quelques mèches grasses collées sur le crâne gris
            region = regs['up']
            for k in range(2):
                x = rng.randrange(region[2])
                for y in range(region[3]):
                    put(c, region, x, y, HAIR if (y + k) % 3 else HAIR_HI, 0.9)
                    if rng.random() < 0.3:
                        x = max(0, min(region[2] - 1, x + rng.choice((-1, 1))))
        if hair_back and 'south' in regs:
            region = regs['south']
            for k in range(3):
                x = rng.randrange(region[2])
                for y in range(int(region[3] * rng.uniform(0.4, 0.9))):
                    put(c, region, x, y, HAIR if (y + k) % 3 else HAIR_HI, 0.9)
                    if rng.random() < 0.25:
                        x = max(0, min(region[2] - 1, x + rng.choice((-1, 1))))
        for face in ('east', 'west', 'up', 'south'):
            if face not in regs:
                continue
            region = regs[face]
            for _ in range(dents if region[2] >= 5 and region[3] >= 4 else 0):
                cx, cy = rng.randrange(1, region[2] - 2), rng.randrange(1, region[3] - 2)
                for dx in range(2):
                    put(c, region, cx + dx, cy, SKIN_DARK, 0.45)            # ombre du creux
                    put(c, region, cx + dx, cy + 1, SKIN_DARK, 0.2)
                    put(c, region, cx + dx, cy + 2, SKIN_LIGHT, 0.25)       # bord éclairé en dessous
        if 'north' in regs and (rim or radial):
            region = regs['north']
            w, h = region[2], region[3]
            for gx, gy, x, y, w, h in each(region):        # la face est un peu plus terne que les côtés
                c.set(gx, gy, mix(c.get(gx, gy), SKIN_DARK, 0.1))
            if rim:
                for gx, gy, x, y, w, h in each(region):
                    if rim(x, y, w, h):                    # lèvre enflammée, plus sombre contre le trou
                        c.set(gx, gy, jitter(mix(mix(c.get(gx, gy), RIM, 0.45), SKIN_DARK, 0.2), 2, rng))
            if radial:                                    # veines noires et plis qui rayonnent depuis le trou
                n = max(1, (w if radial in ('up', 'down') else h) // 3)
                for k in range(n):
                    if radial in ('up', 'down'):
                        x = int((k + 0.5) * w / n + rng.uniform(-0.8, 0.8))
                        y0, y1 = (h - 1, 0) if radial == 'down' else (0, h - 1)
                        line(c, region, (x, y0), (x + rng.choice((-1, 0, 1)), y1), VEIN if k % 2 == 0 else SKIN_DARK,
                             0.75 if k % 2 == 0 else 0.4)
                    else:
                        y = int((k + 0.5) * h / n + rng.uniform(-0.8, 0.8))
                        x0_, x1_ = (w - 1, 0) if radial == 'right' else (0, w - 1)
                        line(c, region, (x0_, y), (x1_, y + rng.choice((-1, 0, 1))), VEIN if k % 2 == 0 else SKIN_DARK,
                             0.75 if k % 2 == 0 else 0.4)
    return paint


x_l, x_r = -HW / 2, HW / 2
# Section avant (profondeur 3) : trou octogonal de 8 qui mange presque toute la face, lèvre de 2 px.
# front : il avance de 0,6 px au-dessus du trou (arcade qui jette une ombre dans la cavité)
part('head', (-4, HB + 10, HF - 0.6), (8, 2, 4),
     combine((head_skin(41, hair_up=True, rim=lambda x, y, w, h: y == h - 1 and 1 <= x < w - 1, radial='down'),
              ('north', 'up', 'east', 'west', 'south')), (cavity_painter(41, 0.2), None)), inflate=0.1)
part('head', (-4, HB, HF), (8, 2, 3),
     combine((head_skin(42, veins=[(('down',), 2, 1.0, 'down')], rim=lambda x, y, w, h: y == 0 and 1 <= x < w - 1,
                        radial='up'),
              ('north', 'down', 'east', 'west', 'south')), (cavity_painter(42, 0.2), None)))


def col_paint(seed):
    """Colonne latérale tournée : north = lèvre (sa rangée du haut, « up » local, touche le trou), down = tempe,
    up = paroi."""
    sk = head_skin(seed, veins=[(('down',), 1, 0.9, 'right')], rim=lambda x, y, w, h: y == 0, radial='up')
    return combine((sk, ('north', 'down')), (cavity_painter(seed, 0.2), None))


side_wall('head', x_l, x_l + 2, HB + 2, HB + 10, HF, HF + 3, True, col_paint(43))
side_wall('head', x_r - 2, x_r, HB + 2, HB + 10, HF, HF + 3, False, col_paint(44))
# Biseaux à 45° sur les quatre arêtes du crâne, de la face jusqu'à l'arrière : face « up » = pan coupé du trou
# (vers le centre, sombre), « down » = arête extérieure arrondie (peau). La tête devient un prisme octogonal.
for (cx, cy), rz in (((-4, HB + 10), 135), ((4, HB + 10), -135), ((-4, HB + 2), 45), ((4, HB + 2), -45)):
    centered('head', (cx, cy, HF + 4), (3, 3, 8),
             combine((head_skin(45 + rz % 7, veins=[(('down',), 1, 0.8, 'right')], rim=lambda x, y, w, h: y == 0),
                      ('north', 'down', 'south', 'east', 'west')), (cavity_painter(45, 0.25), None)),
             rot=(0, 0, rz), inflate=-0.1)
# Section du milieu (profondeur 2) : l'entonnoir se resserre à 6x6. Les colonnes extérieures sont peintes peau
# des deux côtés (leur face intérieure est cachée), les doublures intérieures sombres des deux côtés.
part('head', (-4, HB + 9, HF + 3), (8, 3, 2),
     combine((head_skin(46, hair_up=True), ('up', 'east', 'west', 'south')), (cavity_painter(46, 0.55), None)))
part('head', (-4, HB, HF + 3), (8, 3, 2),
     combine((head_skin(47, veins=[(('down',), 2, 1.0, 'down')]), ('down', 'east', 'west', 'south')),
             (cavity_painter(47, 0.55), None)))
for sx in (-1, 1):
    part('head', (min(sx * 6, sx * 4), HB + 2, HF + 3), (2, 8, 2), head_skin(48 + sx, veins=[(SIDES, 1, 0.8, 'up')]))
    part('head', (min(sx * 4, sx * 3), HB + 3, HF + 3), (1, 6, 2), cavity_painter(50 + sx, 0.6))


def ember(x, y, w, h):
    """Distance au cœur de la braise sur la face du fond (un peu décentrée, bords irréguliers)."""
    return math.hypot(x - (w / 2 - 0.2), y - (h / 2 - 0.6)) + 0.3 * (vnoise(x, y, 52, 1.3) - 0.5)


def back_paint(c, regs):
    """Arrière du crâne ; sa face avant est le fond du trou : noir, lueur rouge au centre."""
    head_skin(52, veins=[(('east', 'west'), 2, 0.8, 'up'), (('south',), 1, 0.6, 'up'), (('down',), 2, 1.0, 'down')],
              hair_up=True, hair_back=True, dents=1)(c, {k: v for k, v in regs.items() if k != 'north'})
    rng = new_rng(53)
    x0, y0, w, h = regs['north']
    for gx, gy, x, y, w, h in each((x0, y0, w, h)):
        c.set(gx, gy, jitter(mix(EMBER, VOID, min(1.0, max(0.0, ember(x, y, w, h) - 0.2) / 1.2)), 1, rng))


# Arrière du crâne (profondeur 4 + calotte) : arrondi par paliers.
part('head', (x_l, HB + 2, HF + 5), (12, 8, 4), back_paint)
part('head', (-4, HB + 10, HF + 5), (8, 2, 3), head_skin(54, hair_up=True, hair_back=True, dents=1))
part('head', (-4, HB, HF + 5), (8, 2, 3), head_skin(55, veins=[(('down', 'south'), 2, 1.0, 'up')]))
part('head', (-4, HB + 3, HF + 9), (8, 6, 1), head_skin(56, hair_back=True, veins=[(('south',), 2, 0.7, 'up')]))
# bosse du crâne cabossé (en haut, décentrée)
centered('head', (-1.8, HB + 12.4, HF + 5.2), (5, 1, 5), head_skin(57, hair_up=True), rot=(-6, 0, 7))

# Dents : trois anneaux d'aiguilles plantées dans la paroi, couchées vers le fond (crochets de lamproie)
new_bone('teeth_outer', 'head', (0, HOLE_C[1], HF + 1.0))
new_bone('teeth_inner', 'head', (0, HOLE_C[1], HF + 3.8))
new_bone('eyes', 'head', HOLE_C)


def tooth_painter(seed, dim=0.0):
    """Dent : pointe ivoire (haut des faces), racine jaunie puis gencive ; dim = assombrie par la profondeur."""
    def paint(c, regs):
        rng = new_rng(seed)

        def fn(face, gx, gy, x, y, w, h):
            if face == 'up':
                col = TOOTH
            elif face == 'down':
                col = GUM
            else:
                t = y / max(1, h - 1)          # 0 = pointe (haut), 1 = racine
                col = TOOTH if t < 0.34 else (TOOTH_MID if t < 0.67 else mix(TOOTH_BASE, GUM, 0.45))
            return mix(col, hexc('#22090a'), dim)
        fill(c, regs, fn, rng, 3)
    return paint


def tooth_ring(bone_name, n, radius, z, lengths, tilt, phase, seed, dim, jit=5.0, period=2, thin=-0.2):
    """Anneau de n dents plantées dans la paroi (base à `radius` du centre du trou, à la profondeur z), pointées
    vers l'axe et couchées de `tilt` degrés vers le fond. Le motif se répète toutes les `period` dents : une
    rotation de l'os d'un multiple de 360*period/n degrés boucle sans à-coup."""
    for i in range(n):
        rng = new_rng(seed + i % period)
        psi = phase + 360.0 * i / n
        a = math.radians(psi)
        base = (HOLE_C[0] - radius * math.sin(a), HOLE_C[1] - radius * math.cos(a), z)
        tl = tilt + rng.uniform(-jit, jit)
        length = lengths[i % len(lengths)]
        part(bone_name, (base[0] - 0.5, base[1], base[2] - 0.5), (1, length, 1), tooth_painter(seed + i % period, dim),
             rot=(-tl, rng.uniform(-jit, jit), psi + rng.uniform(-jit, jit)), pivot=base, inflate=thin)


RING_A, RING_B, RING_C = 10, 10, 8
tooth_ring('teeth_outer', RING_A, 4.5, HF + 0.7, (3, 2), 52, 0, 600, 0.12)
tooth_ring('teeth_outer', RING_B, 4.4, HF + 2.1, (2, 2), 44, 180 / RING_B, 620, 0.38, jit=6)
tooth_ring('teeth_inner', RING_C, 3.4, HF + 3.6, (2,), 42, 360 / RING_C / 2, 700, 0.5, period=1, thin=-0.25)
OUTER_PERIOD = 360 * 2 / RING_A           # 72° : une rotation de l'anneau extérieur qui boucle sans à-coup
INNER_PERIOD = 360 / RING_C               # 45°


# Cheveux collés : deux mèches grasses plaquées sur le crâne, une qui retombe sur la tempe
def hair_painter(seed):
    def paint(c, regs):
        rng = new_rng(seed)

        def fn(face, gx, gy, x, y, w, h):
            if face in SIDES and y == h - 1 and (x + seed) % 2 == 0:
                return CLEAR                                   # pointe effilochée (découpe)
            return mix(HAIR, HAIR_HI, 0.5 if (x + y // 2 + seed) % 3 == 0 else 0.08)
        fill(c, regs, fn, rng)
    return paint


part('head', (1.6, HB + 11.75, HF + 1.5), (1, 1, 7), hair_painter(61), rot=(4, 8, -6), pivot=(2.1, HB + 12, HF + 5))
part('head', (x_r - 0.25, HB + 6.0, HF + 2.5), (1, 6, 1), hair_painter(62), rot=(0, 0, 9), pivot=(x_r, HB + 12, HF + 3))
part('head', (-3.6, HB + 11.8, HF + 3.0), (1, 1, 6), hair_painter(63), rot=(-3, -10, 4), pivot=(-3.1, HB + 12, HF + 6))

# --- bras courts et massifs --------------------------------------------------------------------
UPPER, FORE = 6, 5
FORE_BEND = -24.0                       # avant-bras porté en avant (coude plié au repos)


def arm_skin(seed, veins=(), top_shadow=0, sleeve=False):
    """Peau des bras ; sleeve = reste de manche arrachée en haut (deltoïde)."""
    sk = skin_painter(seed, veins=veins, density=0.7, bottom=0.34, top_shadow=top_shadow)

    def paint(c, regs):
        sk(c, regs)
        if sleeve:                               # bande de manche arrachée, bord en dents de scie régulières
            rng = new_rng(seed + 5)
            fill(c, {'up': regs['up']}, lambda f, gx, gy, x, y, w, h: cloth_px(gx, gy, seed, 'up', x, y, w, h), rng)
            for face in SIDES:
                region = regs[face]
                for x in range(region[2]):
                    e = 2 if (x + len(face)) % 3 else 1
                    for y in range(e):
                        c.set(region[0] + x, region[1] + y,
                              jitter(cloth_px(x, y, seed, face, x, y, region[2], region[3], top=0.1, bottom=0.0), 2, rng))
                    put(c, region, x, e, SKIN_DARK, 0.5)                 # ombre portée du tissu
                    if e == 2:
                        put(c, region, x, 1, FRAY, 0.35)
    return paint


def finger_painter(seed):
    """Doigt boudiné : bourrelet à la phalange, ongle noir au bout (face avant), bout sombre."""
    def paint(c, regs):
        rng = new_rng(seed)
        for face, region in regs.items():
            paper(c, rng, region, face, seed, 0.5, top=0.14, bottom=0.18)
        for face in SIDES:
            region = regs[face]
            for x in range(region[2]):
                put(c, region, x, 1, SKIN_DARK, 0.38)                   # pli de la phalange
                put(c, region, x, 0, SKIN_LIGHT, 0.18)
                if face == 'north':
                    put(c, region, x, region[3] - 1, NAIL, 0.6 if x == 0 else 0.35)   # ongle noir, rongé
            put(c, region, 0, 2, SKIN_DARK, 0.3)                        # doigts bien séparés
            put(c, region, region[2] - 1, 2, SKIN_DARK, 0.3)
        for gx, gy, x, y, w, h in each(regs['down']):
            c.set(gx, gy, mix(c.get(gx, gy), NAIL, 0.6))
    return paint


for side in ('right', 'left'):
    sx = -1 if side == 'right' else 1
    o = OUT[side]
    sh = chest_pt((sx * 10.4, CY + CHEST_H - 1.6, -0.6))
    new_bone(f'{side}_arm', 'body', sh)
    # deltoïde énorme, incliné dans la pente de l'épaule
    # (asymétrie : l'épaule droite, plus grosse et plus haute, comme déformée)
    big = side == 'right'
    centered(f'{side}_arm', (sx * (11.2 if big else 10.9), sh[1] + (1.0 if big else 0.6), sh[2]), (7, 7, 7) if big else (6, 6, 7),
             arm_skin(71 + sx, veins=[(('north', 'south'), 1, 0.8, 'up')], sleeve=True), rot=(0, 0, o * (16 if big else 12)))
    part(f'{side}_arm', (sx * 11.2 - 2.5, sh[1] - UPPER, sh[2] - 2.5), (5, UPPER, 5),
         arm_skin(73 + sx, veins=[(('east', 'west'), 1, 1.0, 'down')]), rot=(0, 0, o * 5), pivot=sh)
    elbow = rot_point((sx * 11.2, sh[1] - UPPER + 0.8, sh[2]), sh, (0, 0, o * 5))
    part(f'{side}_arm', (elbow[0] - 2.5, elbow[1] - FORE, elbow[2] - 2.5), (5, FORE, 5),
         arm_skin(75 + sx, veins=[(('north', 'east', 'west'), 1, 1.0, 'down')], top_shadow=1),
         rot=(FORE_BEND, 0, o * 3), pivot=elbow, inflate=0.2)
    wrist = rot_point((elbow[0], elbow[1] - FORE + 0.4, elbow[2]), elbow, (FORE_BEND, 0, o * 3))
    new_bone(f'{side}_hand', f'{side}_arm', wrist)
    HAND_BEND = FORE_BEND * 0.5
    part(f'{side}_hand', (wrist[0] - 3, wrist[1] - 3, wrist[2] - 2.5), (6, 3, 5),
         skin_painter(77 + sx, veins=[(('north',), 1, 1.0, 'down')], density=0.8, bottom=0.12),
         rot=(HAND_BEND, 0, 0), pivot=wrist)
    knuck = rot_point((wrist[0], wrist[1] - 2.6, wrist[2] - 0.6), wrist, (HAND_BEND, 0, 0))
    for i, fx in enumerate((-2.15, 0.0, 2.15)):
        x = knuck[0] + fx * sx - 1
        part(f'{side}_hand', (x, knuck[1] - 3, knuck[2] - 1.2), (2, 3, 2), finger_painter(80 + i),
             rot=(HAND_BEND + 12 + 4 * i, 0, -fx * o * 3), pivot=(x + 1, knuck[1], knuck[2] - 0.2))
    thumb = (wrist[0] - sx * 3.0, wrist[1] - 1.6, wrist[2] - 1.6)
    part(f'{side}_hand', (thumb[0] - 1, thumb[1] - 2, thumb[2] - 1), (2, 2, 2), finger_painter(84),
         rot=(-20, 0, -o * 20), pivot=thumb, inflate=0.1)


# ================================================================== assemblage géométrie + texture
def pack(parts):
    order = sorted(range(len(parts)), key=lambda i: (-(parts[i]['size'][2] + parts[i]['size'][1]),
                                                      -(parts[i]['size'][0] + parts[i]['size'][2])))
    x = y = row_h = 0
    for i in order:
        w, h, d = parts[i]['size']
        fw, fh = 2 * d + 2 * w, d + h
        if x + fw > TEX:
            x, y, row_h = 0, y + row_h, 0
        if y + fh > TEX:
            raise SystemExit('texture trop petite')
        parts[i]['uv'] = (x, y)
        x += fw
        row_h = max(row_h, fh)


def build():
    pack(PARTS)
    c = Canvas(TEX, TEX)
    by_bone = {}
    for p in PARTS:
        w, h, d = p['size']
        u, v = p['uv']
        cb = {'origin': p['origin'], 'size': p['size'], 'uv': faces(u, v, w, h, d)}
        if p['inflate']:
            cb['inflate'] = p['inflate']
        if p['rot']:
            cb['rotation'] = [round(a, 3) for a in p['rot']]
            cb['pivot'] = [round(a, 3) for a in p['pivot']]
        by_bone.setdefault(p['bone'], []).append(cb)
        p['paint'](c, box_regions(u, v, w, h, d))
    bones = [bone('root', (0, 0, 0))]
    for name, parent, pivot in BONES:
        bones.append(bone(name, pivot, parent, by_bone.get(name)))
    return geometry('geometry.creux', TEX, TEX, bones, visible=(3, 3, 1.5)), c


def cube_contains(p, cube_part, margin=0.0):
    """Le point p (repos) est-il dans le cube (rotation du cube comprise) ?"""
    q = p
    if cube_part['rot']:
        rx, ry, rz = cube_part['rot']
        piv = cube_part['pivot']
        # rotation inverse : on défait Z puis Y puis X (dans l'ordre inverse de rot_point)
        x, y, z = -(q[0] - piv[0]), q[1] - piv[1], q[2] - piv[2]
        a = math.radians(-rz)
        x, y = x * math.cos(a) - y * math.sin(a), x * math.sin(a) + y * math.cos(a)
        a = math.radians(ry)
        x, z = x * math.cos(a) + z * math.sin(a), -x * math.sin(a) + z * math.cos(a)
        a = math.radians(rx)
        y, z = y * math.cos(a) - z * math.sin(a), y * math.sin(a) + z * math.cos(a)
        q = (piv[0] - x, piv[1] + y, piv[2] + z)
    o, s = cube_part['origin'], cube_part['size']
    inf = (cube_part['inflate'] or 0) + margin
    return all(o[i] - inf <= q[i] <= o[i] + s[i] + inf for i in range(3))


def cavity_points():
    """Points qui remplissent la cavité (au repos) : si un cube du corps ou des bras en contient un, il se voit au
    fond du trou."""
    pts = []
    for k in range(24):
        z = HF + 0.3 + 4.4 * k / 23
        r = 3.6 if z < HF + 3 else 2.8
        for j in range(16):
            a = TAU * j / 16
            for rr in (0.0, r * 0.5, r):
                pts.append((HOLE_C[0] + rr * math.cos(a), HOLE_C[1] + rr * math.sin(a), z))
    return pts


def pose_matrices(pose):
    """Matrices monde de chaque os pour une pose {os: {'rotation': .., 'position': ..}} — même calcul que GeckoLib
    et tools/geo_preview.py (espace Java, X miroir), sans échelle."""
    def mul(a, b):
        return [[sum(a[i][k] * b[k][j] for k in range(4)) for j in range(4)] for i in range(4)]

    def tr(x, y, z):
        return [[1, 0, 0, x], [0, 1, 0, y], [0, 0, 1, z], [0, 0, 0, 1]]

    def rot(rx, ry, rz):
        cx, sx_ = math.cos(math.radians(-rx)), math.sin(math.radians(-rx))
        cy, sy = math.cos(math.radians(-ry)), math.sin(math.radians(-ry))
        cz, sz = math.cos(math.radians(rz)), math.sin(math.radians(rz))
        mx = [[1, 0, 0, 0], [0, cx, -sx_, 0], [0, sx_, cx, 0], [0, 0, 0, 1]]
        my = [[cy, 0, sy, 0], [0, 1, 0, 0], [-sy, 0, cy, 0], [0, 0, 0, 1]]
        mz = [[cz, -sz, 0, 0], [sz, cz, 0, 0], [0, 0, 1, 0], [0, 0, 0, 1]]
        return mul(mul(mz, my), mx)
    parents = {n: par for n, par, _ in BONES}
    pivots = {n: pv for n, _, pv in BONES}
    out = {'root': tr(0, 0, 0)}

    def m(name):
        if name not in out:
            par = m(parents[name])
            p = pivots[name]
            an = pose.get(name, {})
            r = an.get('rotation', [0, 0, 0])
            pos = an.get('position', [0, 0, 0])
            out[name] = mul(mul(mul(mul(par, tr(-pos[0], pos[1], pos[2])), tr(-p[0], p[1], p[2])), rot(*r)),
                            tr(p[0], -p[1], -p[2]))
        return out[name]
    for n in parents:
        m(n)
    return out


def check_cavity(anims_dict=None):
    """Vérifie, au repos et à chaque instant échantillonné des animations, qu'aucun cube du corps ou des bras n'entre
    dans la cavité de la tête (sinon on le verrait au fond du trou)."""
    def to_java(p):
        return (-p[0], p[1], p[2], 1.0)

    def apply(mm, v):
        return [sum(mm[i][k] * v[k] for k in range(4)) for i in range(3)]

    def inv_rigid(mm):
        rt = [[mm[j][i] for j in range(3)] for i in range(3)]
        t = [mm[i][3] for i in range(3)]
        it = [-sum(rt[i][k] * t[k] for k in range(3)) for i in range(3)]
        return [rt[0] + [it[0]], rt[1] + [it[1]], rt[2] + [it[2]], [0, 0, 0, 1]]
    others = [(i, cp) for i, cp in enumerate(PARTS) if cp['bone'] in ('body', 'right_arm', 'left_arm', 'right_hand', 'left_hand')]
    pts = cavity_points()
    poses = [('repos', 0.0, {})]
    for name, an in (anims_dict or {}).items():
        L = an['animation_length']
        for k in range(24):
            t = L * k / 24
            pose = {}
            for b, tracks in an['bones'].items():
                pose[b] = {kind: sample_track(tracks[kind], t) for kind in ('rotation', 'position') if kind in tracks}
            poses.append((name.split('.')[-1], t, pose))
    ok = True
    for label, t, pose in poses:
        mats = pose_matrices(pose)
        inv = {b: inv_rigid(mats[b]) for b in mats}
        bad = set()
        for p in pts:
            wp = apply(mats['head'], to_java(p)) + [1.0]
            for i, cp in others:
                lp = apply(inv[cp['bone']], wp)
                if cube_contains((-lp[0], lp[1], lp[2]), cp, 0.05):
                    bad.add(i)
        if bad:
            ok = False
            print(f'  ATTENTION {label} t={t:.2f} : cubes {sorted(bad)} dans la cavité')
    return ok


def sample_track(track, t):
    """Valeur d'une piste (interpolation linéaire, comme l'aperçu)."""
    keys = sorted((float(k), (v['vector'] if isinstance(v, dict) else v)) for k, v in track.items())
    if t <= keys[0][0]:
        return keys[0][1]
    for (t0, v0), (t1, v1) in zip(keys, keys[1:]):
        if t0 <= t <= t1:
            f = 0.0 if t1 == t0 else (t - t0) / (t1 - t0)
            return [a + (b - a) * f for a, b in zip(v0, v1)]
    return keys[-1][1]


def glow_mask():
    """Masque lumineux : seulement la lueur au fond du trou (face avant de l'arrière du crâne)."""
    g = Canvas(TEX, TEX)
    back = [p for p in PARTS if p['paint'] is back_paint][0]
    u, v = back['uv']
    x0, y0, w, h = box_regions(u, v, *back['size'])['north']
    for y in range(h):
        for x in range(w):
            d = ember(x, y, w, h)
            if d < 2.4:
                k = (1 - max(0.0, d - 0.2) / 2.2) ** 1.5
                g.set(x0 + x, y0 + y, (clamp(160 * k + 12), clamp(12 * k + 1), clamp(8 * k + 1), 255))
    return g


# ================================================================== animations
# Rotations en degrés : X positif = pencher en avant (bras : X négatif = lever devant soi), Z = basculer de côté
# (OUT[côté] * Z positif écarte un bras ou une jambe du corps) ; positions en pixels. Les cycles (marche, course)
# sont échantillonnés finement à partir de fonctions périodiques, avec un retard propre à chaque os (la tête suit
# le corps avec retard, les bras traînent derrière les épaules, les mains derrière les bras) ; les gestes
# (tressaillements, inclinaisons) sont posés à la main avec easing.
TAU = 2 * math.pi
SINE = 'easeInOutSine'


def cyc(p, phase=0.0):
    """cos(2π(p - phase)) : 1 au début du cycle."""
    return math.cos(TAU * (p - phase))


def syc(p, phase=0.0):
    return math.sin(TAU * (p - phase))


def bump(p, center, width):
    """Bosse douce périodique (0..1) centrée sur `center`, de demi-largeur `width` (fraction du cycle)."""
    d = abs(((p - center + 0.5) % 1.0) - 0.5)
    return 0.5 + 0.5 * math.cos(math.pi * d / width) if d < width else 0.0


def sampled(length, fn, steps):
    """Images clés échantillonnées sur un cycle ; la dernière reprend exactement la première (boucle propre)."""
    return kf(*[(length * i / steps, fn((i % steps) / steps)) for i in range(steps + 1)])


def gait(length, steps, legs, leg_bias, body_lean, roll, yaw, bob, arm, arm_bias, arm_out, hand, head_lean, twitch=None,
         chatter=0.05):
    """Cycle de marche commun (pas droit à p = 0, pas gauche à p = 0.5). Le corps roule au-dessus de la jambe
    d'appui (dandinement), tombe lourdement à chaque contact, la tête compense avec retard, les bras battent à
    l'opposé des jambes avec retard et s'écartent quand le corps roule, les mains suivent avec plus de retard."""
    L = length
    tw = twitch or (lambda p: (0, 0, 0))
    contact = lambda p: bump(p, 0.06, 0.16) + bump(p, 0.56, 0.16)        # noqa: E731  (choc au contact)
    b = {
        'body': {
            'rotation': sampled(L, lambda p: [body_lean + 2.0 * contact(p), yaw * cyc(p, 0.04), -roll * syc(p, 0.02)], steps),
            'position': sampled(L, lambda p: [0, -bob[0] * contact(p) + bob[1] * (bump(p, 0.3, 0.12) + bump(p, 0.8, 0.12)), 0],
                                steps),
        },
        'head': {'rotation': sampled(L, lambda p: [head_lean - 2.5 * (bump(p, 0.16, 0.15) + bump(p, 0.66, 0.15)) + tw(p)[0],
                                                   -0.6 * yaw * cyc(p, 0.12) + tw(p)[1],
                                                   0.7 * roll * syc(p, 0.12) + tw(p)[2]], steps)},
        'teeth_outer': {'scale': sampled(L, lambda p: [1 + chatter * contact(p)] * 2 + [1], steps)},
        'teeth_inner': {'rotation': sampled(L, lambda p: [0, 0, 7 * syc(p, 0.1)], steps)},
    }
    for side, ph in (('right', 0.0), ('left', 0.5)):
        o = OUT[side]
        b[f'{side}_leg'] = {'rotation': sampled(L, lambda p, ph=ph, o=o: [leg_bias - legs * cyc(p, ph), 0,
                                                                         o * (1.5 + 3.5 * bump(p, ph + 0.75, 0.2))], steps)}
        b[f'{side}_arm'] = {'rotation': sampled(L, lambda p, ph=ph, o=o: [arm_bias + arm * cyc(p, ph + 0.08), 0,
                                                                         o * (arm_out + 4 * bump(p, ph + 0.55, 0.22))], steps)}
        b[f'{side}_hand'] = {'rotation': sampled(L, lambda p, ph=ph: [hand[1] + hand[0] * cyc(p, ph + 0.25), 0, 0], steps)}
    return b


def walk_twitch(p):
    """Petit tic de la tête pendant la marche : à-coup sec puis relâchement lent."""
    q = (p - 0.62) % 1.0
    k = q / 0.04 if q < 0.04 else ((1 - (q - 0.04) / 0.3) ** 2 if q < 0.34 else 0.0)
    return (2 * k, 5 * k, 9 * k)


def anims():
    A = {}
    # --- repos : respiration lourde, tête qui tressaille par à-coups, dents qui palpitent ---------------
    idle = {
        'body': {
            'rotation': kf((0, [0, 0, 0]), (1.2, [-2.8, 0, 0.5], SINE), (1.45, [-3.0, 0, 0.5], SINE),
                           (1.95, [2.0, 0, -0.4], 'easeInQuad'), (2.1, [1.3, 0, -0.3], 'easeOutQuad'), (2.5, [0, 0, 0], SINE)),
            'position': kf((0, [0, 0, 0]), (1.25, [0, 0.4, 0], SINE), (1.95, [0, -0.5, 0], 'easeInQuad'), (2.5, [0, 0, 0], SINE))},
        'head': {'rotation': kf((0, [0, 0, 0]), (0.5, [0.5, -1, -2.5], SINE), (0.56, [3.5, 9, 15], 'easeOutQuad'),
                                (0.62, [2.5, 7, 12]), (0.66, [3.5, 8.5, 14]), (0.7, [2.7, 7.5, 12.5]),
                                (1.2, [3.2, 3, 5], 'easeOutSine'), (1.7, [-1.5, 0, 0], SINE),
                                (1.8, [-3, -7, -10], 'easeOutQuad'), (1.86, [-2.2, -5, -7.5]), (1.9, [-2.8, -6.5, -9]),
                                (2.5, [0, 0, 0], SINE))},
        'teeth_outer': {
            'scale': kf((0, [1, 1, 1]), (0.45, [1.1, 1.1, 1], SINE), (0.58, [0.94, 0.94, 1], 'easeInQuad'),
                        (0.9, [1.07, 1.07, 1], SINE), (1.4, [0.97, 0.97, 1], SINE), (1.95, [1.09, 1.09, 1], SINE),
                        (2.5, [1, 1, 1], SINE)),
            'rotation': kf((0, [0, 0, 0]), (0.58, [0, 0, 7], 'easeOutQuad'), (1.4, [0, 0, -4], SINE), (2.5, [0, 0, 0], SINE)),
            'position': kf((0, [0, 0, 0]), (0.45, [0, 0, -0.35], SINE), (0.58, [0, 0, 0.25], 'easeInQuad'),
                           (1.95, [0, 0, -0.3], SINE), (2.5, [0, 0, 0], SINE))},
        'teeth_inner': {
            'scale': kf((0, [1, 1, 1]), (0.35, [0.93, 0.93, 1], SINE), (0.9, [1.12, 1.12, 1], SINE),
                        (1.5, [0.96, 0.96, 1], SINE), (2.1, [1.08, 1.08, 1], SINE), (2.5, [1, 1, 1], SINE)),
            'rotation': kf((0, [0, 0, 0]), (1.0, [0, 0, -11], SINE), (1.7, [0, 0, -6], SINE), (2.5, [0, 0, 0], SINE))},
    }
    for side, off in (('right', 0.0), ('left', 0.12)):
        o = OUT[side]
        idle[f'{side}_leg'] = {'rotation': kf((0, [-1 if side == 'right' else 0.5, 0, o * 2]))}
        idle[f'{side}_arm'] = {'rotation': kf((0, [-2, 0, o * 4]), (1.35 + off, [-4.5, 0, o * 7], SINE),
                                              (2.05 + off, [-0.5, 0, o * 3], 'easeInQuad'), (2.5, [-2, 0, o * 4], SINE))}
    idle['right_hand'] = {'rotation': kf((0, [-6, 0, 0]), (1.5, [-9, 0, 0], SINE), (1.56, [10, 0, 3], 'easeOutQuad'),
                                         (1.68, [2, 0, 1]), (1.72, [7, 0, 2]), (2.2, [-5, 0, 0], SINE), (2.5, [-6, 0, 0], SINE))}
    idle['left_hand'] = {'rotation': kf((0, [-5, 0, 0]), (0.3, [-5, 0, 0]), (0.36, [9, 0, -2], 'easeOutQuad'),
                                        (0.5, [1, 0, 0]), (1.0, [-7, 0, 0], SINE), (2.5, [-5, 0, 0], SINE))}
    A['animation.creux.idle'] = {'loop': True, 'animation_length': 2.5, 'bones': idle}

    # --- marche : lourde et dandinante, comme un joueur mais trop massif --------------------------------
    A['animation.creux.walk'] = {'loop': True, 'animation_length': 1.0, 'bones': gait(
        1.0, 20, legs=21, leg_bias=0, body_lean=4, roll=8, yaw=5, bob=(1.4, 0.25), arm=14, arm_bias=2, arm_out=5,
        hand=(12, -7), head_lean=-4, twitch=walk_twitch)}

    # --- course : pesante, penchée, foulées courtes et lourdes ------------------------------------------
    A['animation.creux.run'] = {'loop': True, 'animation_length': 0.6, 'bones': gait(
        0.6, 16, legs=36, leg_bias=-10, body_lean=19, roll=4.5, yaw=8, bob=(1.9, 0.8), arm=30, arm_bias=-6, arm_out=10,
        hand=(16, -12), head_lean=-9, chatter=0.08)}

    # --- fixe : immobile face à vous, la tête se penche lentement d'un côté puis de l'autre --------------
    stare = {
        'body': {'rotation': kf((0, [0, 0, 0]), (1.6, [-1.4, 0, 0], SINE), (3.0, [0, 0, 0], SINE))},
        'head': {'rotation': kf((0, [-3, -3, -16]), (1.35, [-4, 4, 21], SINE), (1.6, [-4, 4.5, 22], SINE),
                                (1.66, [-3.5, 3.5, 18.5], 'easeOutQuad'), (1.78, [-4, 4, 20.5], SINE),
                                (3.0, [-3, -3, -16], SINE))},
        'teeth_outer': {'rotation': kf((0, [0, 0, 0]), (3.0, [0, 0, OUTER_PERIOD])),
                        'scale': kf((0, [1, 1, 1]), (1.5, [1.05, 1.05, 1], SINE), (3.0, [1, 1, 1], SINE))},
        'teeth_inner': {'rotation': kf((0, [0, 0, 0]), (3.0, [0, 0, -INNER_PERIOD])),
                        'scale': kf((0, [1.04, 1.04, 1]), (1.5, [0.96, 0.96, 1], SINE), (3.0, [1.04, 1.04, 1], SINE))},
        'right_hand': {'rotation': kf((0, [-4, 0, 0]), (1.5, [-12, 0, 0], SINE), (2.3, [-10, 0, 0], SINE),
                                      (2.36, [-19, 0, 2], 'easeOutQuad'), (3.0, [-4, 0, 0], SINE))},
        'left_hand': {'rotation': kf((0, [-10, 0, 0]), (1.5, [-4, 0, 0], SINE), (3.0, [-10, 0, 0], SINE))},
    }
    for side in ('right', 'left'):
        o = OUT[side]
        stare[f'{side}_arm'] = {'rotation': kf((0, [-2, 0, o * 4]))}
        stare[f'{side}_leg'] = {'rotation': kf((0, [0, 0, o * 2]))}
    A['animation.creux.stare'] = {'loop': True, 'animation_length': 3.0, 'bones': stare}
    return A


if __name__ == '__main__':
    geo, canvas = build()
    write(NAME, geo, anims())
    canvas.save(texture_path(NAME))
    glow_mask().save(texture_path(NAME).replace('.png', '_glow.png'))
    eyes = [b for b in BONES if b[0] == 'eyes'][0][2]
    check_cavity(anims())
    print(f'creux OK : {len(PARTS)} cubes, {len(BONES) + 1} os, tête y {HB:.1f}..{HB + HH:.1f}, trou {eyes}')
