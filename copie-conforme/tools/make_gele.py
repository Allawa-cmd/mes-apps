"""Génère le modèle GeckoLib du Gelé, « la Chose sous la glace » : géométrie, animations, texture 128x128 et
masque lumineux.

Un énorme visage plat de noyé (2 x 2 blocs, un demi-bloc d'épaisseur), gonflé et pâle : peau blanc-bleuté craquelée
de givre, veines bleu sombre, lèvres bleu-noir, deux yeux laiteux énormes aux pupilles bleu pâle lumineuses, une
bouche ronde béante couronnée de crocs de glace, des cristaux qui poussent sur le front. Tout autour, huit bras
humains maigres et blanchâtres (bras, avant-bras, main à quatre doigts) disposés comme les pattes d'une araignée,
paumes tournées vers le haut.

Construit COUCHÉ, comme en jeu : le visage regarde vers +Y, le front vers -Z (devant du modèle = sens de nage), le
menton vers +Z ; origine au centre, y = 0 au dos du visage. Le jeu ne le tourne pas : il reste à plat sous la glace.
Les poses press/knock visent le dessous de la glace à y = 16 px (1 bloc au-dessus de l'origine).

Sorties : geo/entity/gele.geo.json, animations/entity/gele.animation.json, textures/entity/gele.png et
textures/entity/gele_glow.png (pupilles, cristaux, un peu de givre ; rendu « eyes »).
Usage : python tools/make_gele.py
"""
import math
import os
import sys
import zlib

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from geo_kit import bone, geometry, kf, texture_path, write  # noqa: E402
from pixels import Canvas, hexc, jitter, mix, new_rng  # noqa: E402

NAME = 'gele'
TEX = 128
ICE_Y = 16.0          # dessous de la glace visé par les mains (press) et les poings (knock)

# ---------------------------------------------------------------- palette
SKIN = [hexc(c) for c in ('#182037', '#36466a', '#5f7699', '#91a8c2', '#bccddc', '#dde8f0', '#f6fafc')]
LIVID = [hexc(c) for c in ('#17142a', '#342f52', '#5a567c', '#8583a8', '#adb1cb', '#d2d8e6')]
ICE = [hexc(c) for c in ('#1c4573', '#3672a8', '#68acd9', '#a4daf3', '#dcf5ff', '#ffffff')]
TOOTH = [hexc(c) for c in ('#4f7590', '#8bb8cd', '#c4e7f4', '#f0fbff')]
MOUTH = [hexc(c) for c in ('#04050a', '#110f1f', '#271f38', '#433553', '#625174')]
LIPS = [hexc(c) for c in ('#090c18', '#131a2e', '#1f2b4a', '#2f4068', '#4a5e8a', '#6d82ab')]
NAIL = [hexc(c) for c in ('#0a0d18', '#1a2238', '#33405e', '#5c6d8f')]
VEIN = hexc('#1f3170')
CRACK = hexc('#4a6a8c')
FROST = hexc('#f3faff')
BRUISE = hexc('#57507e')
SCLERA = hexc('#e9eff1')
HAZE = hexc('#b8c7d1')
IRIS = hexc('#93acbf')
LIMBUS = hexc('#5d7487')
PUPIL = hexc('#a6ecff')
GLOW_PUPIL = (165, 242, 255)
GLOW_IRIS = (40, 86, 112)
GLOW_FROST = (46, 104, 142)
GLOW_ICE = (60, 142, 196)

FACE_LIGHT = {'up': 0.09, 'north': 0.0, 'east': -0.05, 'west': -0.05, 'south': -0.09, 'down': -0.24}
SIDES = ('north', 'south', 'east', 'west')

C = Canvas(TEX, TEX)      # couleur
G = Canvas(TEX, TEX)      # masque lumineux (transparent = noir : rien n'est ajouté)


def crc(s):
    return zlib.crc32(s.encode('utf-8'))


# ---------------------------------------------------------------- bruit, rampes, petits pinceaux
def _hash(ix, iy, seed):
    n = (ix * 374761393 + iy * 668265263 + seed * 2246822519) & 0xFFFFFFFF
    n = ((n ^ (n >> 13)) * 1274126177) & 0xFFFFFFFF
    return ((n ^ (n >> 16)) & 0xFFFFFFFF) / 4294967295.0


def vnoise(x, y, seed):
    """Bruit de valeur lissé (0..1) : taches douces, marbrures."""
    ix, iy = math.floor(x), math.floor(y)
    fx, fy = x - ix, y - iy
    sx, sy = fx * fx * (3 - 2 * fx), fy * fy * (3 - 2 * fy)
    a, b = _hash(ix, iy, seed), _hash(ix + 1, iy, seed)
    c, d = _hash(ix, iy + 1, seed), _hash(ix + 1, iy + 1, seed)
    return a + (b - a) * sx + (c - a) * sy + (a - b - c + d) * sx * sy


def ramp(stops, t):
    t = max(0.0, min(1.0, t))
    n = len(stops) - 1
    k = min(n - 1, int(t * n))
    return mix(stops[k], stops[k + 1], t * n - k)


def put(x, y, col):
    C.set(x, y, col)


def blend(x, y, col, a):
    C.set(x, y, mix(C.get(x, y), col, a))


def lit(x, y, col, k=1.0):
    G.set(x, y, (min(255, int(col[0] * k)), min(255, int(col[1] * k)), min(255, int(col[2] * k)), 255))


def vein(rect, rng, strength=0.42, mask=None):
    """Veine bleu sombre qui serpente (avec une petite ramification). mask(x, y) -> False = ne pas peindre."""
    x0, y0, w, h = rect
    if w * h < 10 or max(w, h) < 5:
        return
    vertical = h >= w
    x, y = x0 + rng.randrange(w), y0 + rng.randrange(h)
    for _ in range(rng.randint(4, max(5, max(w, h)))):
        if not (x0 <= x < x0 + w and y0 <= y < y0 + h):
            break
        if mask is None or mask(x, y):
            blend(x, y, VEIN, strength)
            if rng.random() < 0.2 and x0 <= x + 1 < x0 + w:
                blend(x + 1, y, VEIN, strength * 0.5)
        if vertical:
            y += 1
            x += rng.choice((-1, 1)) if rng.random() < 0.35 else 0
        else:
            x += 1
            y += rng.choice((-1, 1)) if rng.random() < 0.35 else 0


def crack(rect, rng, mask=None):
    """Craquelure de givre : un trait bleu-gris bordé de blanc."""
    x0, y0, w, h = rect
    if w * h < 6:
        return
    x, y = x0 + rng.randrange(w), y0 + rng.randrange(h)
    dx = rng.choice((-1, 1))
    for _ in range(rng.randint(3, 7)):
        if not (x0 <= x < x0 + w and y0 <= y < y0 + h):
            break
        if mask is None or mask(x, y):
            blend(x, y, CRACK, 0.65)
            if y - 1 >= y0:
                blend(x, y - 1, FROST, 0.5)
        if rng.random() < 0.7:
            x += dx
        y += rng.choice((-1, 0, 1))


def paint_skin(p, regs, tone=0.62, grad=0.16, stops=None, livid=0.0, livid_grad=0.0, frost=0.0, glow_frost=0.0,
               veins=0, cracks=0, bruise=0.0, tmod=None, skip=(), noise=0.08):
    """Peau peinte face par face : lumière par face, dégradé vertical, marbrures douces, livor violacé, givre,
    veines. Peu de bruit au texel : les volumes doivent se lire de loin."""
    stops = stops or SKIN
    rng = new_rng(crc(p.name))
    s = rng.randrange(1, 9999)
    for face, (x0, y0, w, h) in regs.items():
        if face in skip:
            continue
        for j in range(h):
            for i in range(w):
                fy = (j + 0.5) / h
                t = tone + FACE_LIGHT[face]
                if face in SIDES:
                    t += grad * (0.5 - fy)
                    if h > 2 and j == 0:
                        t += 0.035
                    if h > 2 and j == h - 1:
                        t -= 0.06
                t += noise * 2 * (vnoise((x0 + i) * 0.42, (y0 + j) * 0.42, s) - 0.5)
                t += rng.uniform(-0.015, 0.015)
                if tmod:
                    t += tmod(face, i, j, w, h)
                col = ramp(stops, t)
                lv = livid + livid_grad * (fy if face in SIDES else 0.5)
                if lv > 0:
                    col = mix(col, ramp(LIVID, t), min(1.0, lv))
                if bruise > 0:
                    nb = vnoise((x0 + i) * 0.33, (y0 + j) * 0.33, s + 7)
                    if nb > 1 - bruise:
                        col = mix(col, BRUISE, min(0.45, (nb - (1 - bruise)) * 1.8))
                if frost > 0:
                    nf = vnoise((x0 + i) * 0.38, (y0 + j) * 0.38, s + 13)
                    nf += 0.2 if face == 'up' else (-0.3 if face == 'down' else 0.12 * (0.5 - fy))
                    if nf > 1 - frost:
                        a = min(0.8, (nf - (1 - frost)) * 2.6)
                        col = mix(col, FROST, a)
                        if glow_frost and a > 0.45 and rng.random() < glow_frost:
                            lit(x0 + i, y0 + j, GLOW_FROST, 0.5 + 0.5 * a)
                put(x0 + i, y0 + j, col)
    for face in regs:
        if face in skip or face == 'down':
            continue
        for _ in range(veins):
            vein(regs[face], rng)
        for _ in range(cracks):
            crack(regs[face], rng)


def side_dark(k=0.12):
    """Assombrit les colonnes du bord des faces (volume arrondi)."""
    def f(face, i, j, w, h):
        if w > 2:
            return -k * abs(i - (w - 1) / 2) / ((w - 1) / 2)
        return 0.0
    return f


# ---------------------------------------------------------------- squelette, cubes, UV
BONES = {}
ORDER = []
PARTS = []
FACES = ('north', 'south', 'east', 'west', 'up', 'down')


class Part:
    """Un cube. UV par face, chaque face a sa propre zone (1 texel par pixel), mêmes conventions de retournement
    que geo_kit.faces (dessus/dessous en tailles négatives). Correspondance texel -> modèle (sans rotation) :
    up/down (c, r) -> x = xmax - c - 0.5, z = zmin + r + 0.5 ; north (c, r) -> x = xmin + c + 0.5 ;
    south -> x = xmax - c - 0.5 ; east (+X) -> z = zmin + c + 0.5 ; west -> z = zmax - c - 0.5 ; r = 0 en haut."""

    def __init__(self, bone_name, name, origin, size, paint, rot=None, pivot=None, inflate=None, omit=()):
        self.bone, self.name, self.origin, self.size = bone_name, name, list(origin), list(size)
        self.paint, self.rot, self.pivot, self.inflate, self.omit = paint, rot, pivot, inflate, omit
        self.rects = {}

    def dims(self):
        return [int(math.ceil(s - 1e-6)) for s in self.size]

    def face_sizes(self):
        w, h, d = self.dims()
        sizes = {'north': (w, h), 'south': (w, h), 'east': (d, h), 'west': (d, h), 'up': (w, d), 'down': (w, d)}
        return [(f, *sizes[f]) for f in FACES if f not in self.omit and sizes[f][0] > 0 and sizes[f][1] > 0]

    def to_json(self):
        uv = {}
        for face, (x, y, w, h) in self.rects.items():
            if face == 'up':
                uv[face] = {'uv': [x + w, y + h], 'uv_size': [-w, -h]}
            elif face == 'down':
                uv[face] = {'uv': [x + w, y], 'uv_size': [-w, h]}
            else:
                uv[face] = {'uv': [x, y], 'uv_size': [w, h]}
        c = {'origin': [round(v, 3) for v in self.origin], 'size': [round(v, 3) for v in self.size], 'uv': uv}
        if self.inflate:
            c['inflate'] = self.inflate
        if self.rot:
            c['rotation'] = [round(v, 3) for v in self.rot]
            c['pivot'] = [round(v, 3) for v in self.pivot]
        return c


def B(name, parent, pivot, rot=None):
    BONES[name] = (parent, [round(v, 3) for v in pivot], [round(v, 3) for v in rot] if rot else None)
    ORDER.append(name)


def box(bone_name, name, origin, size, paint, rot=None, pivot=None, inflate=None, omit=()):
    PARTS.append(Part(bone_name, name, origin, size, paint, rot, pivot, inflate, omit))


def pack():
    """Range toutes les faces en étagères sur la texture (aucun chevauchement, tout dans les limites)."""
    rects = [(p, f, w, h) for p in PARTS for f, w, h in p.face_sizes()]
    rects.sort(key=lambda r: (-r[3], -r[2], r[0].name, r[1]))
    x = y = row_h = 0
    for p, f, w, h in rects:
        if x + w > TEX:
            x, y, row_h = 0, y + row_h, 0
        p.rects[f] = (x, y, w, h)
        x += w
        row_h = max(row_h, h)
    if y + row_h > TEX:
        raise SystemExit(f'texture trop petite : {y + row_h} > {TEX}')
    return y + row_h


# ---------------------------------------------------------------- le visage : formes
FACE_X, FACE_Z = 12.0, 14.0                    # demi-largeur et demi-longueur du visage
MOUTH_C, MOUTH_R = (0.0, 6.5), 6.0             # bouche ronde (centre x, z ; rayon du puits peint)
EYES = ((7.0, -4.5), (-7.0, -4.5))             # centres des yeux (x, z)
# Le visage vu d'en haut : un octogone de pavés emboîtés (hauteurs décalées de 0,2 px : pas de scintillement),
# plus une marche plus basse tout autour qui arrondit le bord. (nom, origine, taille)
SLAB = [
    ('slab_mid', (-12, 0, -9), (24, 6, 18)),
    ('slab_long', (-8, 0.2, -14), (16, 6, 28)),
    ('slab_ne', (8, -0.2, -12), (3, 6, 3)), ('slab_nw', (-11, -0.2, -12), (3, 6, 3)),
    ('slab_se', (8, -0.2, 9), (3, 6, 3)), ('slab_sw', (-11, -0.2, 9), (3, 6, 3)),
]
RIMS = [
    ('rim_e', (12, 0.5, -7), (2, 4, 14)), ('rim_w', (-14, 0.5, -7), (2, 4, 14)),
    ('rim_n', (-6, 0.5, -16), (12, 4, 2)), ('rim_s', (-6, 0.5, 14), (12, 4, 2)),
]
OUTLINE = [(12, 9), (8, 14), (11, 12), (14, 7), (6, 16)]     # demi-tailles des rectangles du contour
FEATURES = [   # rectangles (x0, x1, z0, z1) des reliefs posés sur le visage (ombre portée peinte autour)
    (-8, 8, -14, -9), (2.5, 11.5, -9, -2), (-11.5, -2.5, -9, -2), (2, 12, -10, -7), (-12, -2, -10, -7),
    (-2.5, 2.5, -5, 0), (6, 11, 1, 11), (-11, -6, 1, 11),
]
CRYSTALS = [   # nom, taille, base (x, y, z), rotation : ils poussent du front, penchés vers l'avant et l'extérieur
    ('crystal1', (2, 5, 2), (-0.8, 6.8, -11.6), (30, 45, 4)),
    ('crystal2', (2, 5, 2), (3.8, 6.8, -11.0), (28, 20, 24)),
    ('crystal3', (2, 4, 2), (-4.8, 6.8, -11.4), (26, -15, -28)),
    ('crystal4', (1, 4, 1), (6.6, 6.8, -12.4), (36, 30, 40)),
    ('crystal5', (1, 3, 1), (-7.0, 6.8, -10.4), (22, 0, -44)),
    ('crystal6', (1, 3, 1), (1.6, 6.8, -13.3), (48, 45, 10)),
]


def rect_dist(x, z, r):
    x0, x1, z0, z1 = r
    dx = max(x0 - x, 0.0, x - x1)
    dz = max(z0 - z, 0.0, z - z1)
    return math.hypot(dx, dz) if (dx or dz) else -min(x - x0, x1 - x, z - z0, z1 - z)


# ---------------------------------------------------------------- peintres du visage
FACE_SEED = 4711


def face_lines():
    """Veines (qui partent du bord et se ramifient vers le centre) et craquelures de givre, tracées dans le
    repère du modèle : elles passent d'un pavé à l'autre sans coupure. -> (veines, givre) : {(ix, iz): force}."""
    rng = new_rng(FACE_SEED + 21)
    veins, cracks = {}, {}

    def walk(store, x, z, hd, n, s, depth, turn=0.45, branch=0.22):
        for i in range(n):
            cell = (math.floor(x), math.floor(z))
            store[cell] = max(store.get(cell, 0.0), s * (1.0 - 0.45 * i / n))
            hd += rng.uniform(-turn, turn)
            x, z = x + math.cos(hd), z + math.sin(hd)
            if depth == 0 and rng.random() < branch:
                walk(store, x, z, hd + rng.choice((-0.9, 0.9)), rng.randint(3, 5), s * 0.7, 1, turn, 0)

    for k in range(10):                               # veines depuis le pourtour (tempes, mâchoire, front)
        ang = 2 * math.pi * k / 10 + rng.uniform(-0.2, 0.2)
        x, z = 11.0 * math.sin(ang), -13.0 * math.cos(ang)
        walk(veins, x, z, math.atan2(-z, -x) + rng.uniform(-0.5, 0.5), rng.randint(6, 10), 0.6, 0)
    for k in range(7):                                # craquelures : front et pommettes surtout
        x = rng.uniform(-9, 9)
        z = rng.uniform(-13.5, -9.5) if k < 4 else rng.uniform(-1, 10)
        if k >= 4:
            x = math.copysign(rng.uniform(8, 11), x)
        walk(cracks, x, z, rng.uniform(0, 2 * math.pi), rng.randint(4, 7), 0.75, 0, 0.7, 0.3)
    return veins, cracks


VEINS, CRACKS = face_lines()


def face_color(x, z, rng):
    """Couleur du dessus du visage au point (x, z) du modèle (continue d'un pavé à l'autre), et 'peau ?'."""
    mx, mz = (x - MOUTH_C[0]) / MOUTH_R, (z - MOUTH_C[1]) / MOUTH_R
    dm = math.hypot(mx, mz)
    if dm < 1.0 and abs(x) <= 6.0:                         # gueule : puits sombre, chair, crocs sur le bord
        col = mix(MOUTH[0], MOUTH[2], max(0.0, dm - 0.3) / 0.7)
        if 0.66 < dm and abs(mx) > 0.55:
            ang = math.atan2(mz, mx)
            if int((ang + math.pi) / (2 * math.pi) * 24) % 2 == 0:
                col = mix(TOOTH[2], TOOTH[0], max(0.0, (1.0 - dm) * 2.2))
        return jitter(col, 3, rng), False
    radial = (x / FACE_X) ** 2 + (z / FACE_Z) ** 2
    t = 0.78 - 0.22 * radial ** 1.2
    t += 0.12 * (vnoise(x * 0.3, z * 0.3, FACE_SEED) - 0.5) + rng.uniform(-0.012, 0.012)
    d = min(rect_dist(x, z, f) for f in FEATURES)
    if d < 0:
        t = 0.24                                           # sous un relief (orbite, creux) : sombre
    elif d < 1.6:
        t -= 0.15 * (1.6 - d) / 1.6                        # ombre portée autour des reliefs
    if abs(x) <= 7.5 and -0.5 < z < 13.5 and dm >= 1.0:
        t -= 0.08                                          # chair qui s'enfonce autour des lèvres
    col = ramp(SKIN, t)
    for ex, ez in EYES:                                    # poches livides sous les yeux
        if abs(x - ex) < 4.0 and -2.0 < z < -0.3:
            col = mix(col, mix(ramp(LIVID, 0.38), BRUISE, 0.35), 0.55 if z < -1.2 else 0.28)
    nb = vnoise(x * 0.22, z * 0.22, FACE_SEED + 5)
    if nb > 0.74:
        col = mix(col, BRUISE, min(0.35, (nb - 0.74) * 1.5))
    nf = vnoise(x * 0.33, z * 0.33, FACE_SEED + 9) + (0.3 if z < -8 else 0.0) - 0.12 * radial
    if nf > 0.74:
        col = mix(col, FROST, min(0.7, (nf - 0.74) * 2.4))
    cell = (math.floor(x), math.floor(z))
    if cell in VEINS and d >= 0:
        col = mix(col, VEIN, VEINS[cell] * 0.75)
    if cell in CRACKS and d >= 0:
        col = mix(col, CRACK, CRACKS[cell])
    elif (cell[0], cell[1] + 1) in CRACKS and d >= 0:
        col = mix(col, FROST, 0.55)                        # bord de la craquelure accroché par la lumière
    return col, True


def P_slab(p, regs):
    """Pavé du visage : le dessus est peint en coordonnées du modèle (yeux, gueule, ombres), le reste en peau
    livide qui s'assombrit vers le dos."""
    paint_skin(p, {f: r for f, r in regs.items() if f != 'up'}, tone=0.62, grad=0.26, livid=0.12, veins=1,
               bruise=0.2, tmod=side_dark(0.06))
    rng = new_rng(crc(p.name) + 1)
    x0, y0, w, h = regs['up']
    xmax, zmin = p.origin[0] + p.size[0], p.origin[2]
    for r in range(h):
        for c in range(w):
            x, z = xmax - c - 0.5, zmin + r + 0.5
            col, is_skin = face_color(x, z, rng)
            put(x0 + c, y0 + r, col)
            if is_skin and (math.floor(x), math.floor(z) + 1) in CRACKS and rng.random() < 0.5:
                lit(x0 + c, y0 + r, GLOW_FROST, 0.6)               # un peu de givre luit dans les fissures


def P_rim(p, regs):
    paint_skin(p, regs, tone=0.5, grad=0.24, livid=0.18, frost=0.15, veins=1, bruise=0.2)


def P_forehead(p, regs):
    def tm(face, i, j, w, h):
        return 0.05 - 0.1 * abs(i - (w - 1) / 2) / ((w - 1) / 2) if face == 'up' else 0.0
    paint_skin(p, regs, tone=0.78, grad=0.1, frost=0.55, glow_frost=0.35, cracks=2, veins=1, tmod=tm)


def P_eye(p, regs):
    """Œil laiteux énorme : blanc voilé, iris gris-bleu cerclé, pupille bleu pâle lumineuse au centre."""
    rng = new_rng(crc(p.name))
    x0, y0, w, h = regs['up']
    xmax, zmin = p.origin[0] + p.size[0], p.origin[2]
    cx = p.origin[0] + p.size[0] / 2
    cz = EYES[0][1]
    for r in range(h):
        for c in range(w):
            x, z = xmax - c - 0.5, zmin + r + 0.5
            if z < -7:                                         # sous la paupière
                put(x0 + c, y0 + r, jitter(ramp(LIVID, 0.3), 3, rng))
                continue
            dx, dz = x - cx, z - cz
            d = math.hypot(dx, dz)
            col = mix(SCLERA, HAZE, min(1.0, abs(dx) / 4.5) * 0.75)
            if z < -6:
                col = mix(col, HAZE, 0.6)                      # ombre de la paupière
            if abs(dx) > 3.4 and rng.random() < 0.55:
                col = mix(col, mix(VEIN, BRUISE, 0.5), 0.45)   # veinules au coin
            if d < 2.5:
                col = mix(IRIS, LIMBUS, max(0.0, d - 1.6) / 0.9)
                lit(x0 + c, y0 + r, GLOW_IRIS)
            if d < 1.5:                                        # pupille ronde 3 x 3, coins adoucis
                col = PUPIL if d < 1.05 else mix(PUPIL, IRIS, 0.45)
                lit(x0 + c, y0 + r, GLOW_PUPIL, 1.0 if d < 1.05 else 0.6)
            put(x0 + c, y0 + r, jitter(col, 3, rng) if d >= 1.5 else col)
    for face in ('north', 'south', 'east', 'west', 'down'):
        x0, y0, w, h = regs[face]
        for j in range(h):
            for i in range(w):
                col = mix(HAZE, ramp(LIVID, 0.35), 0.35 + 0.3 * j)
                if face == 'south' and j == 0:
                    col = mix(col, ramp(LIVID, 0.2), 0.5)      # paupière inférieure
                put(x0 + i, y0 + j, jitter(col, 3, rng))


def P_lid(p, regs):
    """Paupière supérieure gonflée et livide, ligne de cils sombre côté œil (vers +Z)."""
    def tm(face, i, j, w, h):
        if face == 'up':
            return 0.06 - 0.1 * (j / max(1, h - 1)) - 0.08 * abs(i - (w - 1) / 2) / ((w - 1) / 2)
        return 0.0
    paint_skin(p, regs, tone=0.6, grad=0.2, livid=0.55, bruise=0.3, frost=0.12, tmod=tm)
    rng = new_rng(crc(p.name) + 1)
    x0, y0, w, h = regs['south']
    for i in range(w):
        put(x0 + i, y0, jitter(NAIL[0], 2, rng))
        put(x0 + i, y0 + 1, jitter(ramp(LIVID, 0.2), 2, rng))


def P_nose(p, regs):
    """Nez gonflé, aplati : arête claire, narines noires (côté bouche)."""
    def tm(face, i, j, w, h):
        if face == 'up':
            return 0.08 - 0.12 * abs(i - (w - 1) / 2) / ((w - 1) / 2) - 0.03 * j
        return -0.04
    paint_skin(p, regs, tone=0.74, grad=0.2, livid=0.08, frost=0.15, tmod=tm)
    x0, y0, w, h = regs['south']
    for i in (1, 3):
        put(x0 + i, y0 + 1, MOUTH[0])
        put(x0 + i, y0, mix(MOUTH[1], ramp(SKIN, 0.4), 0.4))
    x0, y0, w, h = regs['up']
    for i in (1, 3):
        put(x0 + i, y0 + h - 1, mix(MOUTH[1], ramp(SKIN, 0.45), 0.35))


def P_cheek(inner):
    """Joue boursouflée ; face intérieure (vers la bouche) en chair sombre."""
    def f(p, regs):
        def tm(face, i, j, w, h):
            if face == 'up':
                return 0.04 - 0.1 * abs(i - (w - 1) / 2) / ((w - 1) / 2)
            return 0.0
        paint_skin(p, regs, tone=0.72, grad=0.18, livid=0.1, bruise=0.3, veins=1, cracks=1, tmod=tm)
        rng = new_rng(crc(p.name) + 2)
        for face in inner:
            x0, y0, w, h = regs[face]
            for j in range(h):
                for i in range(w):
                    put(x0 + i, y0 + j, jitter(ramp(MOUTH, 0.75 - 0.35 * j), 3, rng))
    return f


def P_lip(inner):
    """Lèvre gonflée bleu-noir, gercée de givre ; face intérieure en chair sombre."""
    def f(p, regs):
        rng = new_rng(crc(p.name))
        for face, (x0, y0, w, h) in regs.items():
            for j in range(h):
                for i in range(w):
                    if face in inner:
                        col = ramp(MOUTH, 0.5 - 0.3 * j)
                        if j == 0 and i % 2 == 0 and len(inner) > 1 and face in ('east', 'west'):
                            col = mix(TOOTH[2], TOOTH[0], 0.3)          # petits crocs sur les côtés du trou
                    else:
                        t = 0.55 + FACE_LIGHT[face]
                        if face == 'up':
                            ridge = 1.0 - abs(j - (h - 1) / 2) / ((h - 1) / 2 + 0.01)
                            t += 0.12 * ridge - 0.12 * abs(i - (w - 1) / 2) / ((w - 1) / 2)
                        col = ramp(LIPS, t + rng.uniform(-0.04, 0.04))
                        if rng.random() < 0.07:
                            col = mix(col, FROST, 0.55)
                    put(x0 + i, y0 + j, col)
        for _ in range(2):
            crack(regs['up'], rng)
    return f


def P_fangs(tip_row):
    """Rangée de crocs translucides (plaque horizontale) : rangée de base pleine, pointes séparées par du vide."""
    def f(p, regs):
        rng = new_rng(crc(p.name))
        for face, (x0, y0, w, h) in regs.items():
            for j in range(h):
                for i in range(w):
                    col = TOOTH[3] if i % 2 == 0 else TOOTH[2]
                    if face in ('up', 'down'):
                        if j == tip_row and i % 2 == 1:
                            continue
                        if j == tip_row:
                            col = mix(col, hexc('#ffffff'), 0.4)
                    elif (face == 'south' and tip_row == 1) or (face == 'north' and tip_row == 0):
                        k = i if face == 'south' else w - 1 - i
                        if k % 2 == 1:
                            continue
                    else:
                        col = TOOTH[1]
                    put(x0 + i, y0 + j, jitter(col, 4, rng))
    return f


def P_ice(p, regs):
    """Cristal de glace : base bleu profond, pointe blanche, arête claire ; la moitié haute luit un peu."""
    rng = new_rng(crc(p.name))
    for face, (x0, y0, w, h) in regs.items():
        for j in range(h):
            for i in range(w):
                if face in SIDES:
                    hgt = 1 - (j + 0.5) / h
                    t = 0.16 + 0.72 * hgt
                    if w > 1 and i == 0:
                        t += 0.15
                    elif w > 1 and i == w - 1:
                        t -= 0.08
                    elif w == 1:
                        t += 0.06 if face in ('north', 'east') else -0.04
                elif face == 'up':
                    t = 0.92
                else:
                    t = 0.25
                t += rng.uniform(-0.05, 0.05)
                col = ramp(ICE, t)
                if rng.random() < 0.05:
                    col = ICE[-1]
                put(x0 + i, y0 + j, col)
                if face != 'down' and t > 0.6:
                    lit(x0 + i, y0 + j, GLOW_ICE, 0.3 + 0.7 * (t - 0.6) / 0.4)


# ---------------------------------------------------------------- peintres des bras
def P_upper(p, regs):
    paint_skin(p, regs, tone=0.72, grad=0.12, livid=0.05, frost=0.15, veins=1, bruise=0.15, tmod=side_dark(0.05))


def P_fore(p, regs):
    def tm(face, i, j, w, h):
        return -0.06 * (1 - (j + 0.5) / h) if face in ('up', 'down') else 0.0      # plus livide vers la main
    paint_skin(p, regs, tone=0.68, grad=0.12, livid=0.2, frost=0.1, veins=1, tmod=tm)


def P_palm(p, regs):
    """Paume (dessus) pâle et fripée de noyé ; dos de la main (dessous) livide et veiné."""
    def tm(face, i, j, w, h):
        if face == 'up':
            return 0.05 if (i + j) % 3 == 0 else (-0.07 if j == 0 else 0.0)
        return 0.0
    paint_skin(p, regs, tone=0.66, grad=0.1, livid=0.35, tmod=tm)
    rng = new_rng(crc(p.name) + 4)
    x0, y0, w, h = regs['down']
    for i in range(w):
        blend(x0 + i, y0 + rng.randrange(h), VEIN, 0.4)


def P_finger(p, regs):
    """Doigt maigre : pulpe livide, bout noirci par le gel (vu d'en haut), ongle sombre dessous."""
    paint_skin(p, regs, tone=0.62, grad=0.0, livid=0.45, frost=0.08)
    rng = new_rng(crc(p.name) + 3)
    x0, y0, w, h = regs['up']                    # rangée 0 = bout du doigt
    put(x0, y0, jitter(NAIL[1], 3, rng))
    put(x0, y0 + 1, jitter(mix(NAIL[2], ramp(LIVID, 0.4), 0.5), 3, rng))
    x0, y0, w, h = regs['down']
    put(x0, y0, jitter(NAIL[0], 2, rng))
    put(x0, y0 + 1, jitter(NAIL[2], 3, rng))
    x0, y0, w, h = regs['north']
    put(x0, y0, NAIL[1])


# ---------------------------------------------------------------- construction
ARM_ANGLES = (30, 70, 110, 150, -150, -110, -70, -30)     # depuis le front (-Z), positif vers +X
FINGER_X = (-1.5, -0.5, 0.5, 1.5)
FINGER_LEN = (5, 6, 6, 5)
SPREAD_REST = (16, 5, -5, -16)
SPREAD_DIR = (1.0, 0.35, -0.35, -1.0)
REST_CURL = -6.0
UPPER, FORE, PALM = 9, 9, 4                     # longueurs (px) : bras, avant-bras, paume


class Arm:
    def __init__(self, k, alpha):
        self.k, self.alpha = k, alpha
        self.name = f'arm{k + 1}'
        self.side = 1 if alpha > 0 else -1
        rng = new_rng(500 + k)
        self.ru = -8.0 + rng.uniform(-3, 3)        # repos : léger soulèvement du bras
        self.yaw = -alpha + rng.uniform(-4, 4)      # lacet de repos (bras orienté vers l'extérieur)
        self.rf = 14.0 + rng.uniform(-4, 4)         # coude légèrement plié vers le bas
        self.rh = -6.0                              # poignet : main à plat, paume en l'air
        # épaule : là où la direction du bras sort du contour du visage, un pixel à l'intérieur
        dx, dz = math.sin(math.radians(alpha)), -math.cos(math.radians(alpha))
        t = max(min(hx / abs(dx) if abs(dx) > 1e-6 else 1e9, hz / abs(dz) if abs(dz) > 1e-6 else 1e9)
                for hx, hz in OUTLINE)
        self.sx, self.sz = round((t - 1.0) * dx, 2), round((t - 1.0) * dz, 2)


ARMS = [Arm(k, a) for k, a in enumerate(ARM_ANGLES)]


def build():
    B('root', None, (0, 0, 0))
    B('face', 'root', (0, 3, 0))
    # Le visage : un octogone bombé (pavés emboîtés, marche plus basse tout autour), reliefs gonflés par-dessus.
    for name, origin, size in SLAB:
        box('face', name, origin, size, P_slab)
    for name, origin, size in RIMS:
        box('face', name, origin, size, P_rim)
    box('face', 'forehead', (-8, 6.2, -14), (16, 1, 5), P_forehead)
    box('face', 'eye_r', (2.5, 5.6, -9), (9, 2, 7), P_eye)
    box('face', 'eye_l', (-11.5, 5.6, -9), (9, 2, 7), P_eye)
    box('face', 'nose', (-2.5, 6.2, -5), (5, 2, 5), P_nose)
    box('face', 'cheek_r', (6, 5.6, 1), (5, 2, 10), P_cheek(('west',)))
    box('face', 'cheek_l', (-11, 5.6, 1), (5, 2, 10), P_cheek(('east',)))
    for name, size, (cx, by, cz), r in CRYSTALS:
        w, h, d = size
        box('face', name, (cx - w / 2, by - 0.6, cz - d / 2), size, P_ice, rot=r, pivot=(cx, by, cz))
    B('lid_r', 'face', (7, 7.6, -10))
    box('lid_r', 'lid_r', (2, 6.6, -10), (10, 2, 3), P_lid)
    B('lid_l', 'face', (-7, 7.6, -10))
    box('lid_l', 'lid_l', (-12, 6.6, -10), (10, 2, 3), P_lid)
    B('eyes', 'face', (0, 8.2, -4.5))
    # La bouche ronde : un anneau de lèvres en deux moitiés (haut en ∩, bas en ∪) qui s'écartent et se
    # retroussent ; chaque moitié porte une rangée de crocs pointée vers le trou.
    B('jaw', 'face', (0, 6.2, MOUTH_C[1]))
    B('jaw_upper', 'jaw', (0, 6.2, 1.5))
    box('jaw_upper', 'lip_up', (-4, 6.2, 1.5), (8, 2, 2), P_lip(('south',)))
    box('jaw_upper', 'lip_up_e', (4, 6.2, 1.5), (2, 2, 4), P_lip(('west', 'south')))
    box('jaw_upper', 'lip_up_w', (-6, 6.2, 1.5), (2, 2, 4), P_lip(('east', 'south')))
    box('jaw_upper', 'fangs_up', (-4, 7.7, 3), (8, 1, 2), P_fangs(1))
    B('jaw_lower', 'jaw', (0, 6.2, 11.5))
    box('jaw_lower', 'lip_down', (-4, 6.2, 9.5), (8, 2, 2), P_lip(('north',)))
    box('jaw_lower', 'lip_down_e', (4, 6.2, 7.5), (2, 2, 4), P_lip(('west', 'north')))
    box('jaw_lower', 'lip_down_w', (-6, 6.2, 7.5), (2, 2, 4), P_lip(('east', 'north')))
    box('jaw_lower', 'fangs_down', (-4, 7.7, 8), (8, 1, 2), P_fangs(0))
    # Huit bras : chaque bras est construit le long de -Z depuis son épaule puis tourné (lacet) vers l'extérieur.
    for arm in ARMS:
        n, sx, sz = arm.name, arm.sx, arm.sz
        ez, wz, fz = sz - UPPER, sz - UPPER - FORE, sz - UPPER - FORE - PALM
        B(n, 'face', (sx, 3, sz), rot=(arm.ru, arm.yaw, 0))
        box(n, f'{n}_upper', (sx - 1, 2, ez), (2, 2, UPPER + 1), P_upper)
        B(f'{n}_fore', n, (sx, 3, ez), rot=(arm.rf, 0, 0))
        box(f'{n}_fore', f'{n}_lower', (sx - 1, 2, wz), (2, 2, FORE + 1), P_fore)
        B(f'{n}_hand', f'{n}_fore', (sx, 3, wz), rot=(arm.rh, 0, 0))
        box(f'{n}_hand', f'{n}_palm', (sx - 2, 2.5, fz), (4, 1, PALM), P_palm)
        for f, (ox, ln) in enumerate(zip(FINGER_X, FINGER_LEN)):
            fb = f'{n}_finger{f + 1}'
            B(fb, f'{n}_hand', (sx + ox, 3, fz), rot=(REST_CURL, SPREAD_REST[f], 0))
            box(fb, f'{fb}_c', (sx + ox - 0.5, 2.5, fz - ln), (1, 1, ln), P_finger, inflate=-0.1)


def geo_json():
    bones = []
    for name in ORDER:
        parent, pivot, rot = BONES[name]
        cubes = [p.to_json() for p in PARTS if p.bone == name]
        bones.append(bone(name, pivot, parent, cubes or None, rot))
    return geometry('geometry.gele', TEX, TEX, bones, visible=(6, 2, 0.4))


# ---------------------------------------------------------------- animations
EASE = {
    'linear': lambda x: x,
    'easeInSine': lambda x: 1 - math.cos(x * math.pi / 2),
    'easeOutSine': lambda x: math.sin(x * math.pi / 2),
    'easeInOutSine': lambda x: -(math.cos(math.pi * x) - 1) / 2,
    'easeInQuad': lambda x: x * x,
    'easeOutQuad': lambda x: 1 - (1 - x) ** 2,
    'easeInOutQuad': lambda x: 2 * x * x if x < 0.5 else 1 - (-2 * x + 2) ** 2 / 2,
    'easeInCubic': lambda x: x ** 3,
    'easeOutCubic': lambda x: 1 - (1 - x) ** 3,
}


def ev(keys, t):
    """Valeur d'images clés [(t, [valeurs...], easing?)] au temps t ; l'easing décrit l'arrivée sur la clé."""
    if t <= keys[0][0]:
        return list(keys[0][1])
    for k0, k1 in zip(keys, keys[1:]):
        if t <= k1[0]:
            f = (t - k0[0]) / (k1[0] - k0[0]) if k1[0] > k0[0] else 1.0
            f = EASE[k1[2] if len(k1) > 2 else 'linear'](f)
            return [a + (b - a) * f for a, b in zip(k0[1], k1[1])]
    return list(keys[-1][1])


def lerp(p, q, f):
    return [a + (b - a) * f for a, b in zip(p, q)]


class Anim:
    def __init__(self, length, loop):
        self.length, self.loop, self.bones = length, loop, {}

    def keys(self, bone_name, channel, points):
        self.bones.setdefault(bone_name, {})[channel] = kf(*points)

    def fn(self, bone_name, channel, f, step):
        n = int(round(self.length / step))
        self.keys(bone_name, channel, [(round(k * step, 4), f(k * step)) for k in range(n + 1)])

    def to_json(self):
        return {'loop': self.loop, 'animation_length': self.length, 'bones': self.bones}


def pose_keys(a, arm, keys):
    """keys : [(t, [bras, avant-bras, main, lacet], easing?)] en angles de pose (relatifs au parent, dans le plan
    du bras ; négatif = vers le haut) ; écrit les rotations d'animation (pose - repos) des trois os du bras."""
    tracks = ([], [], [])
    for k in keys:
        t, (u, f, h, yaw), e = k[0], k[1], tuple(k[2:])
        tracks[0].append((t, [u - arm.ru, yaw, 0]) + e)
        tracks[1].append((t, [f - arm.rf, 0, 0]) + e)
        tracks[2].append((t, [h - arm.rh, 0, 0]) + e)
    for b, tr in zip(('', '_fore', '_hand'), tracks):
        a.keys(arm.name + b, 'rotation', tr)


def pose_fn(a, arm, f, step):
    """f(t) -> [bras, avant-bras, main, lacet] en angles de pose ; pistes échantillonnées."""
    a.fn(arm.name, 'rotation', lambda t: [f(t)[0] - arm.ru, f(t)[3], 0], step)
    a.fn(arm.name + '_fore', 'rotation', lambda t: [f(t)[1] - arm.rf, 0, 0], step)
    a.fn(arm.name + '_hand', 'rotation', lambda t: [f(t)[2] - arm.rh, 0, 0], step)


def finger_keys(a, arm, keys):
    """keys : [(t, écart, flexion, easing?)] ; flexion en angle de pose (0 = doigts tendus, négatif = repliés vers
    la paume, positif = cambrés), écart ajouté à l'éventail de repos."""
    for f in range(4):
        a.keys(f'{arm.name}_finger{f + 1}', 'rotation',
               [(q[0], [q[2] - REST_CURL, SPREAD_DIR[f] * q[1], 0]) + tuple(q[3:]) for q in keys])


def finger_fn(a, arm, g, step):
    for f in range(4):
        a.fn(f'{arm.name}_finger{f + 1}', 'rotation',
             lambda t, f=f: [g(t)[1] - REST_CURL, SPREAD_DIR[f] * g(t)[0], 0], step)


def mouth_fn(a, open_fn, step, wide=1.0):
    """open_fn(t) : 0 = fermée (crocs presque jointifs), 0.35 = repos, 1 = grande ouverte."""
    def up(t):
        o = open_fn(t)
        return [-6 + (18 + 18 * wide) * o, 0, 0]

    def low(t):
        o = open_fn(t)
        return [6 - (20 + 20 * wide) * o, 0, 0]
    a.fn('jaw_upper', 'rotation', up, step)
    a.fn('jaw_upper', 'position', lambda t: [0, 0, 0.9 - (1.6 + 1.0 * wide) * open_fn(t)], step)
    a.fn('jaw_lower', 'rotation', low, step)
    a.fn('jaw_lower', 'position', lambda t: [0, 0, -0.9 + (2.4 + 1.6 * wide) * open_fn(t)], step)
    a.fn('jaw', 'position', lambda t: [0, 0.6 * open_fn(t), 0], step)


def swim():
    """Nage à plat : les huit bras rament en vague tout autour, le visage ondule, la bouche s'ouvre lentement."""
    L, st = 1.6, 0.1
    w = 2 * math.pi / L
    a = Anim(L, True)
    # Un coup de rame : propulsion (bras bas, balayé vers le menton) puis retour (bras levé, coude replié).
    sweep = [(0.0, [-23]), (0.9, [23], 'easeInOutSine'), (1.6, [-23], 'easeInOutSine')]
    lift = [(0.0, [2, -4, 4]), (0.45, [7, -9, 10], 'easeInOutSine'), (0.9, [2, -2, 0], 'easeInOutSine'),
            (1.25, [-24, 34, -20], 'easeInOutSine'), (1.6, [2, -4, 4], 'easeInOutSine')]
    fing = [(0.0, [2, -6]), (0.4, [9, 2], 'easeOutSine'), (0.9, [6, -4], 'easeInOutSine'),
            (1.25, [-4, -34], 'easeInOutSine'), (1.6, [2, -6], 'easeInOutSine')]
    for arm in ARMS:
        d = arm.k * 0.2                                       # vague : un huitième de cycle d'un bras au suivant

        def f(t, arm=arm, d=d):
            tt = (t - d) % L
            s = ev(sweep, tt)[0]
            u, fo, h = ev(lift, tt)
            return [arm.ru + u, arm.rf + fo, arm.rh + h, -arm.side * s]
        pose_fn(a, arm, f, st)
        finger_fn(a, arm, lambda t, d=d: ev(fing, (t - d) % L), st)
    a.fn('face', 'rotation', lambda t: [2.2 * math.sin(w * t), 0, 2.2 * math.cos(w * t)], st)
    a.fn('face', 'position', lambda t: [0, 0.35 * math.sin(2 * w * t + 0.5), 0], st)
    # Bouche : s'ouvre lentement, reste béante, puis se referme d'un coup sec (les crocs claquent).
    gape = [(0.0, [0.05]), (0.85, [1.0], 'easeInOutSine'), (1.4, [0.62], 'easeInOutSine'), (1.48, [0.0], 'easeInQuad'),
            (1.6, [0.05], 'easeOutQuad')]
    mouth_fn(a, lambda t: ev(gape, t)[0], 0.04, wide=0.2)
    # Paupières : dérive lente, et la gauche tressaille une fois.
    a.keys('lid_r', 'position', [(0.0, [0, 0, 0]), (0.8, [0, 0, 0.3], 'easeInOutSine'), (1.6, [0, 0, 0], 'easeInOutSine')])
    a.keys('lid_l', 'position', [(0.0, [0, 0, 0.2]), (1.08, [0, 0, 0.1], 'easeInOutSine'), (1.13, [0, -0.2, 1.4], 'easeOutQuad'),
                                 (1.34, [0, 0, 0.3], 'easeOutSine'), (1.6, [0, 0, 0.2], 'easeInOutSine')])
    return a


# Poses d'un bras (angles relatifs au parent dans le plan du bras ; négatif = vers le haut).
KNOCK_STRIKE = [-30.0, 20.5, 9.5]        # visage levé de 1 : bout du poing (doigts repliés vers le haut) à y = 16
KNOCK_WIND = [-30.0, 50.0, -20.0]        # avant-bras retombé : poing 5 px plus bas
KNOCK_DEEP = [-26.0, 62.0, -36.0]        # armé plus loin (anticipation)
CROUCH = [8.0, 32.0, 6.0]                # bras ramassés avant de bondir (ajouté au repos)


def press_pose(face_lift):
    """Bras plaqué contre la glace : coude à y = 15 (dessus de l'avant-bras contre la glace à 16), avant-bras et
    main à plat, quelle que soit la hauteur du visage (les mains restent collées pendant que le visage rebondit)."""
    a = math.degrees(math.asin(max(-1.0, min(1.0, (ICE_Y - 1 - 3 - face_lift) / UPPER))))
    return [-a, a, 0.0]
PULL_REACH = [-75.0, -5.0, -10.0]        # bras tendu au-dessus (à travers le trou)
PULL_DOWN = [35.0, 40.0, 20.0]           # tiré vers le fond, coude replié
PULL_BACK = [-20.0, -8.0, 0.0]           # retour, bras tendu par l'extérieur
KNOCKERS = {7: 0.0, 0: 0.02, 1: 0.035}   # bras qui frappent (index) et léger décalage


def knock():
    """Trois mains montent et frappent trois coups secs contre la glace ; les autres bras se crispent."""
    L = 1.0
    a = Anim(L, True)
    hits = (0.14, 0.37, 0.6)
    for arm in ARMS:
        if arm.k in KNOCKERS:
            dt = KNOCKERS[arm.k]
            yaw = arm.side * (20 if arm.k == 1 else 12)                 # ramenés vers le front
            P = lambda q: q + [yaw]  # noqa: E731
            rebound = lerp(KNOCK_STRIKE, KNOCK_WIND, 0.35)
            pose_keys(a, arm, [
                (0.0, P(KNOCK_WIND)), (0.09 + dt, P(KNOCK_DEEP), 'easeOutSine'),
                (hits[0] + dt, P(KNOCK_STRIKE), 'easeInQuad'), (hits[0] + dt + 0.04, P(rebound), 'easeOutQuad'),
                (0.29 + dt, P(KNOCK_WIND), 'easeOutSine'),
                (hits[1] + dt, P(KNOCK_STRIKE), 'easeInQuad'), (hits[1] + dt + 0.04, P(rebound), 'easeOutQuad'),
                (0.51 + dt, P(KNOCK_DEEP), 'easeOutSine'),
                (hits[2] + dt, P(KNOCK_STRIKE), 'easeInCubic'), (hits[2] + dt + 0.05, P(rebound), 'easeOutQuad'),
                (0.72 + dt, P(lerp(KNOCK_STRIKE, KNOCK_WIND, 0.35)), 'easeOutSine'),
                (L, P(KNOCK_WIND), 'easeInOutSine')])
            finger_keys(a, arm, [(0.0, -4, -85)])
        else:
            # Crispés : bras plaqués, coudes repliés, doigts en griffes ; tremblement et sursaut à chaque coup.
            rng = new_rng(900 + arm.k)
            base = [arm.ru + 7, arm.rf + 24, arm.rh - 10]

            def f(t, base=base, rng_off=rng.uniform(0, 1)):
                n = int(round(t / 0.05))
                tr = 1.3 * (1 if (n + int(rng_off * 2)) % 2 == 0 else -1)
                jolt = sum(4.0 * max(0.0, 1 - abs(t - (h + 0.07)) / 0.07) for h in hits)
                if t <= 0.0 or t >= L - 1e-6:
                    tr = 0.0
                return [base[0] + tr * 0.6 + jolt, base[1] - tr - jolt * 0.8, base[2] + tr, 0.0]
            pose_fn(a, arm, f, 0.05)
            finger_keys(a, arm, [(0.0, -8, -62), (hits[2], -8, -62), (hits[2] + 0.04, -12, -78, 'easeOutQuad'),
                                 (0.85, -8, -62, 'easeInOutSine'), (L, -8, -62)])
    # Le visage reste à plat au moment des coups (poings justes contre la glace), puis encaisse juste après.
    face_y, face_r = [(0.0, [0, 1.0, 0])], [(0.0, [0, 0, 0])]
    for n, h in enumerate(hits):
        k = 1.6 if n == 2 else 1.0
        face_y += [(h + 0.04, [0, 1.0, 0]), (h + 0.08, [0, 1.0 + 0.35 * k, 0], 'easeOutQuad'),
                   (h + 0.19, [0, 1.0, 0], 'easeOutSine')]
        face_r += [(h + 0.04, [0, 0, 0]), (h + 0.08, [1.2 * k, 0, 1.0 * k], 'easeOutQuad'),
                   (h + 0.19, [0, 0, 0], 'easeOutSine')]
    face_y.append((L, [0, 1.0, 0], 'easeInOutSine'))
    face_r += [(0.86, [0, 0, 0]), (0.88, [-1, 0, -2.5], 'linear'), (0.95, [0, 0, 0], 'easeOutQuad'), (L, [0, 0, 0])]
    a.keys('face', 'position', face_y)
    a.keys('face', 'rotation', face_r)
    o = [(0.0, [0.3]), (0.12, [0.15], 'easeInOutSine'), (0.6, [0.2]), (0.64, [1.0], 'easeOutQuad'),
         (0.88, [0.45], 'easeInOutSine'), (L, [0.3], 'easeInOutSine')]
    mouth_fn(a, lambda t: ev(o, t)[0], 0.02, wide=0.6)
    for lid in ('lid_r', 'lid_l'):
        squint = [(0.0, [0, 0, 0])]
        for h in hits:
            squint += [(h + 0.01, [0, 0, 0]), (h + 0.04, [0, -0.1, 0.8], 'easeOutQuad'), (h + 0.12, [0, 0, 0.1], 'easeOutSine')]
        squint.append((L, [0, 0, 0]))
        a.keys(lid, 'position', squint)
    return a


def press():
    """Collé contre la glace comme contre une vitre : toutes les mains se plaquent paumes en l'air, doigts écartés,
    le visage monte, la bouche s'ouvre en grand, les yeux s'écarquillent."""
    L = 0.8
    a = Anim(L, 'hold_on_last_frame')
    lifts = (4.9, 4.3, 4.5)                     # visage : impact (dépasse), tassement, pose finale
    for arm in ARMS:
        st = 0.012 * ((arm.k * 3) % 8)                                  # les mains arrivent en ondée
        rng = new_rng(700 + arm.k)
        yaw = arm.side * rng.uniform(-6, 6)
        rest = [arm.ru, arm.rf, arm.rh, 0.0]
        crouch = [arm.ru + CROUCH[0], arm.rf + CROUCH[1], arm.rh + CROUCH[2], 0.0]
        impact, settle, final = (press_pose(f) + [yaw] for f in lifts)
        impact[2] += 6                                                  # la main claque, poignet cassé
        pose_keys(a, arm, [(0.0, rest), (0.24, crouch, 'easeOutSine'), (0.4 + st, impact, 'easeInQuad'),
                           (0.52, settle, 'easeOutQuad'), (L, final, 'easeInOutSine')])
        finger_keys(a, arm, [(0.0, 0, REST_CURL), (0.24, -6, -42, 'easeOutSine'), (0.38 + st, 14, -4, 'easeInQuad'),
                             (0.43 + st, 22, 8, 'easeOutQuad'), (0.6, 16, 4, 'easeOutSine'), (L, 17, 5, 'easeInOutSine')])
    a.keys('face', 'position', [(0.0, [0, 0, 0]), (0.24, [0, -1.5, 0], 'easeOutSine'), (0.42, [0, lifts[0], 0], 'easeInQuad'),
                                (0.52, [0, lifts[1], 0], 'easeOutQuad'), (L, [0, lifts[2], 0], 'easeInOutSine')])
    a.keys('face', 'rotation', [(0.0, [0, 0, 0]), (0.24, [2, 0, 0], 'easeOutSine'), (0.42, [-1, 0, 0], 'easeInQuad'),
                                (0.56, [0, 0, 0], 'easeOutSine'), (0.7, [0, 0, 0]), (0.72, [-1.2, 0, 2.5], 'linear'),
                                (L, [0, 0, 0], 'easeOutQuad')])
    o = [(0.0, [0.35]), (0.24, [0.0], 'easeOutSine'), (0.44, [0.1], 'easeInQuad'), (0.62, [0.8], 'easeOutQuad'),
         (L, [1.0], 'easeOutSine')]
    mouth_fn(a, lambda t: ev(o, t)[0], 0.02, wide=1.0)
    for lid in ('lid_r', 'lid_l'):
        a.keys(lid, 'position', [(0.0, [0, 0, 0]), (0.24, [0, -0.2, 0.9], 'easeOutSine'), (0.42, [0, 0, 0.2], 'easeInQuad'),
                                 (0.55, [0, 0.2, -1.1], 'easeOutQuad'), (L, [0, 0.2, -1.0], 'easeInOutSine')])
    return a


def pull():
    """Traîne au fond : les bras montent au-dessus et tirent vers le bas l'un après l'autre, bouche béante."""
    L, st = 0.8, 0.05
    w = 2 * math.pi / L
    a = Anim(L, True)
    cycle = [(0.0, PULL_REACH + [0]), (0.06, PULL_REACH + [0]), (0.38, PULL_DOWN + [-8], 'easeInOutQuad'),
             (0.46, lerp(PULL_DOWN + [-8], PULL_BACK + [6], 0.2), 'easeOutSine'),
             (0.62, PULL_BACK + [6], 'easeInOutSine'), (L, PULL_REACH + [0], 'easeOutSine')]
    grip = [(0.0, [12, 0]), (0.06, [-4, -82], 'easeOutQuad'), (0.38, [-4, -82]), (0.46, [10, -10], 'easeOutQuad'),
            (0.7, [12, -4], 'easeInOutSine'), (L, [12, 0], 'easeInOutSine')]
    for arm in ARMS:
        d = arm.k * 0.1

        def f(t, arm=arm, d=d):
            u, fo, h, yaw = ev(cycle, (t - d) % L)
            return [u, fo, h, arm.side * yaw]
        pose_fn(a, arm, f, st)
        finger_fn(a, arm, lambda t, d=d: ev(grip, (t - d) % L), st)
    # Le visage tangue avec la vague de bras, s'enfonce un peu, et a un sursaut nerveux (secousse brève).
    jerk = lambda t: max(0.0, 1.0 - abs(t - 0.5) / 0.05)  # noqa: E731
    a.fn('face', 'rotation', lambda t: [3 * math.sin(w * t) - 2.5 * jerk(t), 0, 3 * math.cos(w * t) + 5 * jerk(t)], 0.025)
    a.fn('face', 'position', lambda t: [0, -0.8 + 0.4 * math.sin(2 * w * t) + 0.6 * jerk(t), 0], st)
    mouth_fn(a, lambda t: 0.88 + 0.12 * math.sin(2 * w * t), st, wide=1.0)
    for lid in ('lid_r', 'lid_l'):
        a.keys(lid, 'position', [(0.0, [0, 0.2, -1.0])])
    return a


def animations():
    return {
        'animation.gele.swim': swim().to_json(),
        'animation.gele.knock': knock().to_json(),
        'animation.gele.press': press().to_json(),
        'animation.gele.pull': pull().to_json(),
    }


# ---------------------------------------------------------------- sortie
def main():
    build()
    used = pack()
    for p in PARTS:
        p.paint(p, p.rects)
    write(NAME, geo_json(), animations())
    C.save(texture_path(NAME))
    G.save(texture_path(NAME + '_glow'))
    print(f'gele OK : {len(PARTS)} cubes, {len(ORDER)} os, texture {TEX}x{TEX} (hauteur utilisée {used})')


if __name__ == '__main__':
    main()
