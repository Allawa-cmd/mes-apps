"""Génère « le Disparu » : la chose qui portait la peau de Leo (GeckoLib) — géométrie, animations, texture 128x128
et masque lumineux.

Une masse énorme, voûtée comme un gorille (~2,3 blocs, ~1,6 bloc d'épaules), chair rouge sombre et violacée à vif.
Par-dessus, la peau de Leo, trop petite : tendue, fendue aux coutures ; son visage (beige, yeux vides, bouche ouverte)
est étiré à plat sur l'avant d'une tête trop grosse (os leo_face, il peut se décoller et pendre) ; des lambeaux de
son sweat bleu sombre et de son jean pendent encore. Deux bras maigres et griffus sortent des déchirures du torse et
du dos ; sous le visage, la couture du cou s'ouvre en une gueule verticale pleine de dents (maw, lèvres maw_l/maw_r).

Usage : python tools/make_disparu.py
Aperçu : python tools/geo_preview.py disparu --anim animation.disparu.stretch --times 0,0.5,1,1.5 --views front,three,side
"""
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from geo_kit import faces, box_regions, cube, bone, kf, geometry, write, texture_path  # noqa: E402
from pixels import Canvas, hexc, mix, clamp  # noqa: E402

NAME = 'disparu'
TEX = 128


# ---------------------------------------------------------------- bruit et couleurs
def _h(ix, iy, seed):
    n = (ix * 374761393 + iy * 668265263 + seed * 982451653) & 0xFFFFFFFF
    n = ((n ^ (n >> 13)) * 1274126177) & 0xFFFFFFFF
    return ((n ^ (n >> 16)) & 0xFFFF) / 65535.0


def noise(x, y, seed, s=3.0):
    x, y = x / s, y / s
    ix, iy = math.floor(x), math.floor(y)
    fx, fy = x - ix, y - iy
    fx, fy = fx * fx * (3 - 2 * fx), fy * fy * (3 - 2 * fy)
    a, b = _h(ix, iy, seed), _h(ix + 1, iy, seed)
    c, d = _h(ix, iy + 1, seed), _h(ix + 1, iy + 1, seed)
    return (a + (b - a) * fx) * (1 - fy) + (c + (d - c) * fx) * fy


def fbm(x, y, seed):
    return 0.6 * noise(x, y, seed, 4.5) + 0.3 * noise(x, y, seed + 7, 2.0) + 0.1 * _h(x, y, seed + 13)


def sc(col, k):
    return (clamp(col[0] * k), clamp(col[1] * k), clamp(col[2] * k), 255)


def ramp(dark, mid, light, t):
    t = max(0.0, min(1.0, t))
    return mix(dark, mid, t * 2) if t < 0.5 else mix(mid, light, (t - 0.5) * 2)


def lit(f, x, y, w, h, top=1.08, bottom=0.82):
    """Ombrage peint : haut plus clair, bas plus sombre (occlusion), bords assombris."""
    if f == 'up':
        k = 1.07
    elif f == 'down':
        k = 0.68
    else:
        k = top + (bottom - top) * (y + 0.5) / max(1, h)
    if x == 0 or x == w - 1:
        k *= 0.9
    if f in ('up', 'down') and (y == 0 or y == h - 1):
        k *= 0.92
    return k


FLESH, FLESH_D, FLESH_L = hexc('#621b26'), hexc('#2a0910'), hexc('#933643')
FLESH_P, WET, VEIN = hexc('#4c1c3c'), hexc('#c66b74'), hexc('#2b0b27')
LEO, LEO_D, LEO_L = hexc('#c9a587'), hexc('#8d6c55'), hexc('#dfc4a8')
RIM = hexc('#6e2a24')
NAVY, NAVY_D, NAVY_L = hexc('#2e3c59'), hexc('#161d2c'), hexc('#4a5e82')
DIRT, MUD = hexc('#40372a'), hexc('#4d4131')
DENIM, DENIM_D, DENIM_L = hexc('#566f8e'), hexc('#34465e'), hexc('#91a7c0')
HAIR, HAIR_D, HAIR_L = hexc('#3d2a1c'), hexc('#1f150d'), hexc('#634631')
THREAD = hexc('#0b0909')
THREAD_W = hexc('#d9d6cb')
CLAW, CLAW_L = hexc('#191312'), hexc('#4a403a')
TOOTH, TOOTH_D = hexc('#d6cca8'), hexc('#9a8d68')
GUM, DEEP = hexc('#5a1820'), hexc('#120304')
SINEW, SINEW_D, SINEW_L = hexc('#7f6271'), hexc('#3a2430'), hexc('#b39aa4')


# ---------------------------------------------------------------- pièces du modèle
BONES = []          # (nom, pivot, parent, rotation)
PARTS = []          # dicts : os, origin, size, uvd, peintre, inflate, rotation, pivot, glow


def add_bone(name, pivot, parent=None, rotation=None):
    BONES.append((name, pivot, parent, rotation))


def U(v):
    return max(1, int(round(v)))


def part(bone_name, origin, size, painter, uv=None, inflate=None, rotation=None, pivot=None, glow=None):
    PARTS.append({'bone': bone_name, 'origin': origin, 'size': size, 'uvd': uv or (U(size[0]), U(size[1]), U(size[2])),
                  'paint': painter, 'inflate': inflate, 'rotation': rotation, 'pivot': pivot, 'glow': glow})


def mo(origin, size):
    """Origine miroir (côté gauche = +X)."""
    return [-(origin[0] + size[0]), origin[1], origin[2]]


def mp(p):
    return None if p is None else [-p[0], p[1], p[2]]


def mr(r):
    return None if r is None else [r[0], -r[1], -r[2]]


def surface(fn):
    """Peintre face par face : fn(face, x, y, w, h, X, Y) -> couleur (None = transparent)."""
    def paint(c, R):
        for f, (x0, y0, w, h) in R.items():
            for y in range(h):
                for x in range(w):
                    col = fn(f, x, y, w, h, x0 + x, y0 + y)
                    if col is not None:
                        c.set(x0 + x, y0 + y, col)
    return paint


def chain(*extras):
    def ex(f, x, y, w, h, X, Y, col):
        for e in extras:
            col = e(f, x, y, w, h, X, Y, col)
            if col is None or col[3] == 0:
                return col
        return col
    return ex


# ---------------------------------------------------------------- matières
def flesh(seed, extra=None, along='v', base=None):
    """Chair à vif : rouge sombre et violacée, fibres musculaires, reflets humides, veines noires."""
    dark, mid, light = base or (FLESH_D, FLESH, FLESH_L)

    def fn(f, x, y, w, h, X, Y):
        col = ramp(dark, mid, light, 0.2 + 0.6 * fbm(X, Y, seed))
        sx, sy = (3.0, 0.45) if along == 'v' else (0.45, 3.0)
        fib = noise(X * sx + 3 * noise(X, Y, seed + 5, 3.0), Y * sy, seed + 3, 1.3)
        if fib > 0.62:
            col = mix(col, light, min(0.35, (fib - 0.62) * 1.3))
        elif fib < 0.22:
            col = mix(col, dark, 0.3)
        m = noise(X, Y, seed + 17, 3.5)
        if m > 0.58:
            col = mix(col, FLESH_P, min(0.7, (m - 0.58) * 2.4))
        if noise(X * 1.3, Y * 1.3, seed + 23, 1.2) > 0.86:
            col = mix(col, VEIN, 0.55)
        if _h(X, Y, seed + 9) > 0.955:
            col = mix(col, WET, 0.65)
        col = sc(col, lit(f, x, y, w, h, 1.1, 0.76) * bulge(f, x, y, w, h))
        if extra:
            col = extra(f, x, y, w, h, X, Y, col)
        return col
    return fn


def bulge(f, x, y, w, h):
    """Masses arrondies : le milieu de chaque face un peu plus clair que ses bords."""
    u = (x + 0.5) / w * 2 - 1
    v = (y + 0.5) / h * 2 - 1
    return 0.9 + 0.16 * (1 - u * u) * (1 - 0.5 * v * v)


def rip_at(rips, f, x, y):
    """Déchirures dessinées : (face, x0, y0, x1, y1, largeur) -> 'chair', 'brin', 'bord' ou None."""
    for rf, x0, y0, x1, y1, wd in rips:
        if rf != f:
            continue
        px, py = x + 0.5, y + 0.5
        dx, dy = x1 - x0, y1 - y0
        L2 = dx * dx + dy * dy or 1
        t = max(0.0, min(1.0, ((px - x0) * dx + (py - y0) * dy) / L2))
        d = math.hypot(px - (x0 + t * dx), py - (y0 + t * dy))
        r = wd * math.sqrt(max(0.0, math.sin(math.pi * t)))
        if d < r:
            if wd >= 1.2 and int(t * math.sqrt(L2)) % 3 == 1 and d < r - 0.4:
                return 'brin'
            return 'chair'
        if d < r + 0.9:
            return 'bord'
    return None


def leo_skin(seed, cover, seams=(), faces_only=None, rips=()):
    """Extra : la peau de Leo tendue sur la chair (beige, vergetures, rouge qui transparaît), déchirée ;
    seams = [(face, 'x'|'y', index)] coutures fendues avec des points arrachés de part et d'autre."""
    def ex(f, x, y, w, h, X, Y, col):
        if faces_only and f not in faces_only:
            return col
        for seam in seams:
            sf, axis, idx = seam[:3]
            if sf != f:
                continue
            if len(seam) > 3 and not (seam[3] <= (y if axis == 'x' else x) <= seam[4]):
                continue
            i = idx if idx >= 0 else (w if axis == 'x' else h) + idx
            d = (x - i) if axis == 'x' else (y - i)
            along = y if axis == 'x' else x
            if d == 0:
                return sc(mix(col, FLESH_D, 0.35), 0.85)
            if abs(d) == 1:
                if along % 2 == 0:
                    return THREAD
                return mix(RIM, LEO_D, 0.4)
        rp = rip_at(rips, f, x, y)
        if rp == 'chair':
            return sc(col, 0.85)
        if rp == 'brin':
            return sc(mix(LEO_D, FLESH_L, 0.35), 0.95)                 # brins de peau tendus en travers
        if rp == 'bord':
            return mix(RIM, FLESH_D, 0.3) if _h(X, Y, seed + 54) > 0.3 else mix(LEO_D, RIM, 0.5)
        s = 0.8 * noise(X, Y, seed + 50, 6.5) + 0.2 * noise(X, Y, seed + 52, 2.2)
        thr = 1 - cover
        if s > thr + 0.06:
            sk = ramp(LEO_D, LEO, LEO_L, 0.3 + 0.5 * fbm(X, Y, seed + 60))
            if (Y + X // 4) % 3 == 0:
                sk = sc(sk, 0.91)                                  # vergetures
            sk = mix(sk, FLESH_L, 0.22 * noise(X, Y, seed + 61, 2.0))   # trop fine : le rouge transparaît
            if _h(X, Y, seed + 63) > 0.93:
                sk = mix(sk, LEO_D, 0.6)
            return sc(sk, lit(f, x, y, w, h, 1.06, 0.86))
        if s > thr:
            return mix(RIM, LEO_D, 0.35) if _h(X, Y, seed + 53) > 0.45 else sc(FLESH_D, 0.75)   # bord arraché
        return col
    return ex


def fabric(seed, rib=False, extra=None, open_faces=(), holes=0.0, ragged=0, top=1.08, bottom=0.8):
    """Lambeaux du sweat : molleton bleu sombre, bouloché, sale ; holes = trous (transparence), ragged = bas effiloché."""
    def fn(f, x, y, w, h, X, Y):
        if f in open_faces:
            return None
        if ragged and f not in ('up', 'down') and y >= h - ragged:
            if _h(X, Y, seed + 3) < (0.55 if y == h - 1 else 0.3):
                return None
        if holes and noise(X, Y, seed + 70, 2.2) < holes:
            return None
        col = ramp(NAVY_D, NAVY, NAVY_L, 0.2 + 0.6 * fbm(X, Y, seed))
        if rib and f not in ('up', 'down') and x % 2 == 0:
            col = sc(col, 0.82)
        d = noise(X, Y, seed + 31, 2.2)
        if d > 0.68:
            col = mix(col, DIRT, min(0.6, (d - 0.68) * 3))
        if holes and noise(X, Y, seed + 70, 2.2) < holes + 0.07:
            col = mix(col, THREAD_W, 0.3) if _h(X, Y, seed + 4) > 0.5 else sc(col, 0.55)
        col = sc(col, lit(f, x, y, w, h, top, bottom))
        if extra:
            col = extra(f, x, y, w, h, X, Y, col)
        return col
    return fn


def denim(seed, extra=None, holes=0.0, ragged=0, open_faces=()):
    """Lambeaux du jean délavé : trame, usure claire, boue ; trous et bas effiloché en transparence."""
    def fn(f, x, y, w, h, X, Y):
        if f in open_faces:
            return None
        if ragged and f not in ('up', 'down') and y >= h - ragged and _h(X, Y, seed + 2) < (0.6 if y == h - 1 else 0.3):
            return None
        if holes and noise(X, Y, seed + 80, 2.0) < holes:
            return None
        col = ramp(DENIM_D, DENIM, DENIM_L, 0.25 + 0.45 * fbm(X, Y, seed))
        if f not in ('up', 'down') and (X + Y // 2) % 3 == 0:
            col = sc(col, 0.92)
        if holes and noise(X, Y, seed + 80, 2.0) < holes + 0.07:
            col = THREAD_W if _h(X, Y, seed + 5) > 0.45 else sc(col, 0.5)
        if noise(X, Y, seed + 41, 2.0) > 0.68:
            col = mix(col, MUD, 0.5)
        col = sc(col, lit(f, x, y, w, h, 1.06, 0.82))
        if extra:
            col = extra(f, x, y, w, h, X, Y, col)
        return col
    return fn


def hair(seed, holes=0.0):
    """Cuir chevelu de Leo resté collé : cheveux bruns en bataille, arrachés par plaques."""
    def fn(f, x, y, w, h, X, Y):
        if holes and noise(X, Y, seed + 90, 1.8) < holes:
            return None
        s = noise(X * 3.0, Y * 0.5, seed, 1.5)
        col = ramp(HAIR_D, HAIR, HAIR_L, 0.15 + 0.75 * s)
        if _h(X, Y, seed + 4) > 0.86:
            col = mix(col, HAIR_D, 0.6)
        return sc(col, lit(f, x, y, w, h, 1.1, 0.8))
    return fn


def claw_fn(f, x, y, w, h, X, Y):
    col = CLAW if y < h - 1 or f in ('up', 'down') else CLAW_L
    return sc(col, 0.9 + 0.25 * _h(X, Y, 7))


def tooth_fn(f, x, y, w, h, X, Y):
    col = TOOTH if _h(X, Y, 11) > 0.25 else TOOTH_D
    if f in ('south', 'up') or y == 0:
        col = mix(col, GUM, 0.4)
    return sc(col, lit(f, x, y, w, h, 1.05, 0.9))


def sinew(seed, extra=None):
    """Bras supplémentaires : chair grise-violacée, tendons apparents, articulations osseuses."""
    return flesh(seed, extra, 'v', (SINEW_D, SINEW, SINEW_L))


# ---------------------------------------------------------------- détails peints
def leo_face_fn(f, x, y, w, h, X, Y):
    """Le visage de Leo étiré à plat : beige, yeux vides (troués), nez écrasé, bouche ouverte, bords arrachés."""
    if f == 'south':                                           # envers de la peau : rose-rouge mouillé
        col = mix(hexc('#a4505a'), FLESH, 0.4 * noise(X, Y, 5, 2.0))
        return sc(col if _h(X, Y, 6) < 0.9 else WET, 0.9)
    if f != 'north':
        return sc(mix(LEO_D, RIM, 0.4), 0.9)
    edge = x in (0, w - 1) or y == h - 1
    if edge and _h(X, Y, 3) < 0.3:
        return None                                            # bord déchiré
    col = ramp(LEO_D, LEO, LEO_L, 0.35 + 0.45 * fbm(X, Y, 4))
    if y == 0:
        return sc(mix(HAIR, HAIR_D, _h(X, Y, 8)), 0.95) if _h(X, Y, 9) > 0.3 else sc(col, 0.9)   # racine des cheveux
    if y == 1 and x in (1, 2, 6, 7):
        return mix(col, HAIR_D, 0.45)                          # sourcils
    if 2 <= y <= 3 and x in (1, 2, 6, 7):
        return None                                            # yeux vides : des trous
    if 2 <= y <= 4 and x in (0, 3, 5, 8):
        col = mix(col, hexc('#7a5a4c'), 0.45)                  # cernes, peau tirée vers les trous
    if y == 4:
        if x in (3, 5):
            return hexc('#3a2420')                             # narines écrasées
        if x == 4:
            col = sc(col, 0.85)
    if y == 5 and 2 <= x <= 6:
        return sc(hexc('#8a5550'), 0.9 + 0.15 * _h(X, Y, 12))   # lèvre du haut
    if y == 6 and 2 <= x <= 6:
        return None                                            # bouche ouverte : un trou
    if y == 7 and 2 <= x <= 6:
        return sc(hexc('#7d4b47'), 0.95)
    if edge:
        return THREAD if (x + y) % 2 == 0 else mix(col, RIM, 0.5)   # coutures arrachées sur le pourtour
    if (X + Y) % 5 == 0:
        col = sc(col, 0.93)
    return sc(col, lit(f, x, y, w, h, 1.04, 0.92))


def head_extra(f, x, y, w, h, X, Y, col):
    if f == 'north':                                           # la vraie face, sous la peau de Leo
        eye = (2 <= x <= 3 or 7 <= x <= 8) and 3 <= y <= 4
        extra_eye = (x, y) in ((5, 1), (6, 2), (9, 6), (1, 6), (6, 5), (1, 2))
        if eye or extra_eye:
            glint = (x, y) in ((3, 3), (7, 3), (5, 1), (9, 6))
            return hexc('#5a1414') if glint else hexc('#070405')
        if 3 <= x <= 7 and 7 <= y <= 8:
            return sc(TOOTH if (x + y) % 2 else TOOTH_D, 0.9)      # dents derrière la bouche de Leo
        if 2 <= x <= 8 and 6 <= y <= 9:
            return sc(GUM, 0.8)
    return col


def maw_lip_extra(inner_face):
    def ex(f, x, y, w, h, X, Y, col):
        if f == inner_face:
            return sc(GUM, 0.8 + 0.3 * _h(X, Y, 14))           # gencives
        if f == 'north':
            fx = x if inner_face == 'west' else w - 1 - x      # 0 = bord extérieur
            if fx == w - 1:
                return sc(GUM, 0.9)                            # lèvre fendue, à vif
            if fx == w - 2 and y % 2 == 0:
                return THREAD                                  # couture du cou
        return col
    return ex


def gullet_fn(f, x, y, w, h, X, Y):
    if f == 'north':
        cx, cy = (w - 1) / 2, (h - 1) / 2
        t = max(0.0, 1 - math.hypot((x - cx) / (w / 2), (y - cy) / (h / 2)))
        if (x in (0, w - 1) or y in (0, h - 1)) and (x + y) % 2 == 0:
            return sc(TOOTH, 0.8)                              # couronnes de petites dents
        return mix(DEEP, hexc('#4a0a0e'), t)
    return DEEP


def hood_extra(f, x, y, w, h, X, Y, col):
    if f == 'up':
        return sc(hexc('#5b6680'), 0.7)                        # doublure
    if f == 'south' and x == w // 2:
        return sc(col, 0.72)
    return col


def waist_extra(f, x, y, w, h, X, Y, col):
    if f == 'north' and y == 0 and x == w // 2:
        return hexc('#a57a3a')                                 # bouton du jean
    if f in ('north', 'south') and y == 0 and x % 4 == 1:
        return sc(col, 0.7)                                    # passants
    return col


def knuckle_extra(f, x, y, w, h, X, Y, col):
    if f == 'down' or (f == 'north' and y >= h - 1):
        return mix(col, hexc('#2a1a18'), 0.6)                  # cals noircis
    return col


def foot_extra(f, x, y, w, h, X, Y, col):
    if f == 'down':
        return mix(col, hexc('#2a1a18'), 0.6)
    if f == 'north' and y == h - 1:
        return sc(col, 0.7)
    return col


def sole_fn(f, x, y, w, h, X, Y):
    if f == 'down':
        return sc(hexc('#4d463d'), 0.9 + 0.2 * _h(X, Y, 71))
    col = sc(hexc('#ddd6c6'), 0.92 + 0.1 * _h(X, Y, 72))
    if _h(X, Y, 73) > 0.55:
        col = mix(col, MUD, 0.55)
    if f == 'up' and x % 2 == 0:
        return hexc('#b8b0a0')
    return sc(col, lit(f, x, y, w, h))


def flap_fn(seed):
    """Lambeau de peau de Leo : beige dessus, chair dessous, bord effiloché."""
    def fn(f, x, y, w, h, X, Y):
        if f not in ('up', 'down') and y == h - 1 and _h(X, Y, seed) < 0.5:
            return None
        if f == 'south':
            return sc(mix(hexc('#a4505a'), FLESH, 0.5 * _h(X, Y, seed + 1)), 0.85)
        col = ramp(LEO_D, LEO, LEO_L, 0.3 + 0.5 * fbm(X, Y, seed + 2))
        if y == h - 1 or x in (0, w - 1):
            col = mix(col, RIM, 0.45)
        return sc(col, lit(f, x, y, w, h, 1.04, 0.85))
    return fn


# ---------------------------------------------------------------- géométrie
def build():
    add_bone('root', [0, 0, 0])

    # --- petites jambes arquées, épaisses (cuisse vers l'extérieur, mollet qui revient), lambeaux de jean
    for side, s in (('right', 1), ('left', -1)):
        def P(o, sz, s=s):
            return o if s == 1 else mo(o, sz)

        def V(p, s=s):
            return p if s == 1 else mp(p)

        def R(r, s=s):
            return r if s == 1 else mr(r)
        leg = f'{side}_leg'
        add_bone(leg, V([-4.2, 12, 0.5]), 'root', R([0, 10, 4]))
        sz = [5.5, 7, 5.5]
        part(leg, P([-6.95, 6, -2.25], sz), sz, surface(flesh(100 + s, leo_skin(101 + s, 0.35), 'v')),
             rotation=R([0, 0, 16]), pivot=V([-4.2, 12, 0.5]))
        part(leg, P([-7.2, 7.2, -2.55], [6.1, 5.4, 6.1]), [6.1, 5.4, 6.1],
             surface(denim(102 + s, holes=0.32, ragged=2, open_faces=('up', 'down'))), uv=(6, 5, 6),
             rotation=R([0, 0, 16]), pivot=V([-4.2, 12, 0.5]))
        sz = [5, 5.8, 5]
        part(leg, P([-8.35, 1.4, -2.0], sz), sz, surface(flesh(110 + s, leo_skin(111 + s, 0.25), 'v')), uv=(5, 6, 5),
             rotation=R([0, 0, -18]), pivot=V([-5.85, 7, 0.5]))
        sz = [6, 2.2, 7.5]
        part(leg, P([-7.6, 0.25, -5.2], sz), sz, surface(flesh(120 + s, foot_extra)), uv=(6, 2, 8))
        for i, cx in enumerate((-7.2, -5.2, -3.2)):
            sz = [0.9, 0.9, 1.6]
            part(leg, P([cx, 0.25, -6.6], sz), sz, surface(claw_fn), uv=(1, 1, 2))
        if s == 1:                                             # semelle de basket éclatée restée au talon
            part(leg, [-7.85, 0.2, -0.2], [6.5, 0.9, 3.2], surface(sole_fn), uv=(6, 1, 3))
        else:                                                  # bande de jean qui pend du genou
            part(leg, [3.0, 1.8, -2.9], [2.2, 5.0, 0.4], surface(denim(130, ragged=1)), uv=(2, 5, 1),
                 rotation=[0, 0, 10], pivot=[4.1, 6.8, -2.7])

    # --- le corps : masse voûtée (modélisée droite, inclinée par la rotation de repos de l'os)
    add_bone('body', [0, 12, 1], 'root', [28, 0, 0])
    part('body', [-6.5, 10, -4], [13, 9.5, 9],
         surface(flesh(200, leo_skin(201, 0.5, rips=(('north', 2, 1, 5, 8, 1.3), ('north', 10, 0, 9, 6, 1.0),
                                                    ('south', 3, 2, 8, 7, 1.4), ('east', 2, 1, 7, 7, 1.1))), 'h')))
    part('body', [-8, 19, -5.5], [16, 12, 11],
         surface(flesh(210, leo_skin(211, 0.55, seams=(('north', 'x', 7, 0, 3), ('south', 'x', 9), ('east', 'y', 6)),
                                                  rips=(('north', 1.5, 6, 5.5, 11.5, 1.8), ('north', 12, 3, 14, 10, 1.2),
                                                        ('south', 2, 2, 5, 9, 1.4), ('west', 2, 3, 9, 8, 1.3))), 'h')))
    part('body', [-7, 27.5, 1.5], [14, 8, 7],
         surface(flesh(220, leo_skin(221, 0.75, seams=(('south', 'x', 6), ('up', 'x', 6)),
                                                  rips=(('south', -0.5, 3, 3.5, 8, 1.6), ('up', 9, 1, 12, 6, 1.2))), 'h')))
    for s in (1, -1):
        sz = [5, 7.5, 8]
        o = [-11.5, 23.5, -4]
        part('body', o if s == 1 else mo(o, sz), sz, surface(flesh(230 + s, leo_skin(231 + s, 0.8, rips=(('up', 1, 1, 4, 7, 1.2), ('north', 1, 2, 4, 7, 1.1))), 'v')),
             uv=(5, 8, 8))
    part('body', [-6.6, 10, -4.1], [13.2, 2.2, 9.2], surface(denim(240, holes=0.2, extra=waist_extra)), uv=(13, 2, 9),
         inflate=0.15)

    # --- lambeaux : capuche affaissée dans le dos, chiffons du sweat devant, peaux qui pendent
    add_bone('skin_flaps', [0, 29, 0], 'body')
    part('skin_flaps', [-4.5, 18.5, 5.5], [9, 7.5, 1.3], surface(fabric(300, holes=0.18, ragged=2, extra=hood_extra)),
         uv=(9, 8, 1))
    part('skin_flaps', [-8.3, 17.5, -6.1], [4.6, 7.5, 0.6], surface(fabric(301, holes=0.2, ragged=2)), uv=(5, 8, 1),
         rotation=[-6, 0, 4], pivot=[-6, 25, -5.8])
    part('skin_flaps', [4.2, 19.5, -6.1], [3.6, 5.5, 0.6], surface(fabric(302, holes=0.15, ragged=2)), uv=(4, 6, 1),
         rotation=[-4, 0, -6], pivot=[6, 25, -5.8])
    part('skin_flaps', [-3.2, 12.5, 5.2], [3.6, 6, 0.3], surface(flap_fn(303)), uv=(4, 6, 1),
         rotation=[8, 0, 0], pivot=[-1.4, 18.5, 5.2])
    part('skin_flaps', [7.6, 16, -2.5], [0.3, 6.5, 3.4], surface(flap_fn(304)), uv=(1, 7, 3),
         rotation=[0, 0, -6], pivot=[7.7, 22.5, -1])

    # --- la tête trop grosse, posée bas à l'avant du torse
    add_bone('head', [0, 28.5, -4], 'body', [-26, 0, 7])
    part('head', [-5.5, 26.5, -13.5], [11, 10, 10], surface(flesh(400, chain(leo_skin(401, 0.8, faces_only=('east', 'west', 'up', 'south')),
                                                                         head_extra))))
    part('head', [-5.1, 36.1, -12.8], [10.2, 0.9, 8], surface(hair(410, holes=0.3)), uv=(10, 1, 8), inflate=0.1)
    for i, (o, sz, rot, pv) in enumerate((
            ([-3.6, 36.7, -11.0], [1.6, 1.4, 1.6], [12, 0, 22], [-2.8, 36.7, -10.2]),
            ([0.8, 36.8, -8.5], [1.8, 1.2, 1.6], [-10, 0, -28], [1.7, 36.8, -7.7]),
            ([-1.0, 36.6, -6.5], [1.6, 1.5, 1.8], [-28, 0, 6], [-0.2, 36.6, -5.6]))):
        part('head', o, sz, surface(hair(420 + i)), rotation=rot, pivot=pv)
    for s in (1, -1):                                          # oreilles de Leo, tirées vers l'arrière
        o, sz = [-6.0, 30.8, -8.6], [0.5, 2.4, 1.8]
        part('head', o if s == 1 else mo(o, sz), sz, surface(flap_fn(430 + s)), uv=(1, 2, 2))
    add_bone('eyes', [0, 32.5, -14.0], 'head')

    # le visage de Leo : une plaque de peau collée devant, accrochée par le coin haut droit
    add_bone('leo_face', [-4.5, 35.5, -13.8], 'head')
    part('leo_face', [-4.5, 27.5, -14.0], [9, 8, 0.4], surface(leo_face_fn), uv=(9, 8, 1))

    # --- la gueule verticale : la couture du cou s'ouvre en deux lèvres dentées
    add_bone('maw', [0, 23.5, -5.6], 'body')
    part('maw', [-2.2, 19.6, -5.75], [4.4, 7.4, 0.3], surface(gullet_fn), uv=(4, 7, 1), glow='north')
    for side, s in (('maw_r', 1), ('maw_l', -1)):
        def P(o, sz, s=s):
            return o if s == 1 else mo(o, sz)
        add_bone(side, [-2.4 * s, 23.5, -5.9], 'maw', [0, 9 * s, 0])
        sz = [2.4, 8.2, 0.9]
        part(side, P([-2.4, 19.2, -6.6], sz), sz,
             surface(flesh(500 + s, chain(leo_skin(501 + s, 0.9, faces_only=('north',)),
                                          maw_lip_extra('east' if s == 1 else 'west')))), uv=(2, 8, 1))
        for i, y in enumerate((19.7, 21.6, 23.5, 25.4) if s == 1 else (20.6, 22.5, 24.4, 26.2)):
            sz = [1.0, 1.3, 0.7]
            part(side, P([-0.6, y, -6.85], sz), sz, surface(tooth_fn), uv=(1, 1, 1))

    # --- deux gros bras qui touchent presque le sol (poings sur les phalanges)
    for side, s in (('right', 1), ('left', -1)):
        def P(o, sz, s=s):
            return o if s == 1 else mo(o, sz)

        def V(p, s=s):
            return p if s == 1 else mp(p)

        def R(r, s=s):
            return r if s == 1 else mr(r)
        arm, fore, hand = f'{side}_arm', f'{side}_forearm', f'{side}_hand'
        add_bone(arm, V([-9.5, 27, 0]), 'body', R([-40, 0, 8]))
        sz = [6, 11, 6]
        part(arm, P([-12.5, 16.5, -3], sz), sz, surface(flesh(600 + s, leo_skin(601 + s, 0.55, seams=(('north', 'y', 5),),
                                                                 rips=(('west', 1, 1, 4, 11, 1.3), ('east', 4, 2, 2, 10, 1.1))), 'v')),
             uv=(6, 12, 6))
        if s == -1:                                            # manche du sweat restée coincée sur le bras gauche
            part(arm, mo([-12.9, 19, -3.4], [6.8, 6, 6.8]), [6.8, 6, 6.8],
                 surface(fabric(610, holes=0.22, ragged=2, open_faces=('up', 'down'))), uv=(7, 6, 7))
        add_bone(fore, V([-9.5, 17, 0]), arm, R([-5, 0, -4]))
        sz = [6.5, 11.5, 6.5]
        part(fore, P([-12.75, 6, -3.25], sz), sz, surface(flesh(620 + s, leo_skin(621 + s, 0.3), 'v')), uv=(7, 12, 7))
        add_bone(hand, V([-9.5, 6.5, -0.5]), fore, R([17, 0, 0]))
        sz = [6, 4.5, 6]
        part(hand, P([-12.5, 3.2, -3.5], sz), sz, surface(flesh(640 + s, knuckle_extra)), uv=(6, 5, 6))
        for i, cx in enumerate((-12.4, -10.4, -8.4)):
            sz = [1.9, 2.2, 2.4]
            part(hand, P([cx + 0.05, 2.0, -4.6], sz), sz, surface(flesh(650 + i + 10 * s, knuckle_extra)), uv=(2, 2, 2))
            sz = [0.8, 0.8, 1.6]
            part(hand, P([cx + 0.6, 2.1, -6.1], sz), sz, surface(claw_fn), uv=(1, 1, 2))

    # --- bras supplémentaires : maigres, griffus, sortis d'une déchirure du torse (droit) et du dos (gauche)
    add_bone('extra_r', [-4.5, 21.5, -5.0], 'body', [-50, 0, 47])
    part('extra_r', [-5.1, 13.5, -5.6], [1.2, 8.5, 1.2], surface(sinew(700)), uv=(1, 8, 1))
    add_bone('extra_r_hand', [-4.5, 14.0, -5.0], 'extra_r', [-140, 0, -39])
    part('extra_r_hand', [-5.0, 7.0, -5.5], [1.0, 7.4, 1.0], surface(sinew(710)), uv=(1, 7, 1))
    part('extra_r_hand', [-5.2, 5.8, -5.7], [1.4, 1.4, 1.4], surface(sinew(711)), uv=(1, 1, 1))
    for i, (dx, dz, rz, rx) in enumerate(((-0.45, -0.1, 12, -10), (0.2, -0.2, -4, -14), (0.35, 0.35, -16, 6))):
        part('extra_r_hand', [-4.7 + dx, 2.2, -5.2 + dz], [0.4, 3.8, 0.4], surface(claw_fn), uv=(1, 4, 1),
             rotation=[rx, 0, rz], pivot=[-4.5 + dx, 6.0, -5.0 + dz])
    add_bone('extra_l', [5.5, 29, 8.0], 'body', [-67, 0, 67])
    part('extra_l', [4.9, 29, 7.4], [1.2, 8.5, 1.2], surface(sinew(720)), uv=(1, 8, 1))
    add_bone('extra_l_hand', [5.5, 37, 8.0], 'extra_l', [140, 0, -1])
    part('extra_l_hand', [5.0, 37, 7.5], [1.0, 7.4, 1.0], surface(sinew(730)), uv=(1, 7, 1))
    part('extra_l_hand', [4.8, 44.1, 7.3], [1.4, 1.4, 1.4], surface(sinew(731)), uv=(1, 1, 1))
    for i, (dx, dz, rz, rx) in enumerate(((-0.45, -0.1, -12, 10), (0.2, -0.2, 4, 14), (0.35, 0.35, 16, -6))):
        part('extra_l_hand', [5.3 + dx, 45.3, 7.8 + dz], [0.4, 3.8, 0.4], surface(claw_fn), uv=(1, 4, 1),
             rotation=[rx, 0, rz], pivot=[5.5 + dx, 45.3, 8.0 + dz])


def pack():
    order = sorted(range(len(PARTS)), key=lambda i: (-(PARTS[i]['uvd'][2] + PARTS[i]['uvd'][1]), i))
    x = y = shelf = 0
    for i in order:
        w, h, d = PARTS[i]['uvd']
        fw, fh = 2 * d + 2 * w, d + h
        if x + fw > TEX:
            x, y, shelf = 0, y + shelf, 0
        if y + fh > TEX:
            raise SystemExit('texture pleine')
        PARTS[i]['uv'] = (x, y)
        x += fw
        shelf = max(shelf, fh)


def r3(v):
    return [round(float(a), 3) for a in v]


def geo_json():
    bones = []
    for name, pivot, parent, rotation in BONES:
        cubes = []
        for p in PARTS:
            if p['bone'] != name:
                continue
            u, v = p['uv']
            cubes.append(cube(r3(p['origin']), r3(p['size']), faces(u, v, *p['uvd']), inflate=p['inflate'],
                              rotation=r3(p['rotation']) if p['rotation'] else None,
                              pivot=r3(p['pivot']) if p['pivot'] else None))
        bones.append(bone(name, r3(pivot), parent, cubes or None, r3(rotation) if rotation else None))
    return geometry('geometry.disparu', TEX, TEX, bones, visible=(4, 5, 2))


def paint():
    c = Canvas(TEX, TEX)
    glow = Canvas(TEX, TEX)
    for p in PARTS:
        R = box_regions(p['uv'][0], p['uv'][1], *p['uvd'])
        p['paint'](c, R)
        if p['glow']:
            x0, y0, w, h = R[p['glow']]
            for y in range(h):
                for x in range(w):
                    t = max(0.0, 1 - math.hypot((x - (w - 1) / 2) / (w / 2), (y - (h - 1) / 2) / (h / 2)))
                    if t > 0.05:
                        glow.set(x0 + x, y0 + y, (int(16 + 60 * t), int(2 + 5 * t), int(2 + 4 * t), 255))
    # lueurs rouges des petits yeux de la chose (visibles par les trous du visage de Leo)
    head = next(p for p in PARTS if p['bone'] == 'head')
    x0, y0, w, h = box_regions(head['uv'][0], head['uv'][1], *head['uvd'])['north']
    for (x, y) in ((3, 3), (7, 3), (5, 1), (9, 6)):
        glow.set(x0 + x, y0 + y, (70, 6, 5, 255))
    return c, glow


# ---------------------------------------------------------------- animations
IO, O, I, OB, OQ, IQ = 'easeInOutSine', 'easeOutSine', 'easeInSine', 'easeOutBack', 'easeOutQuad', 'easeInQuad'


def tr(*pts):
    """Piste : (t, x, y, z[, easing]) ; l'easing s'applique au trajet qui arrive sur l'image clé (GeckoLib)."""
    return kf(*[(p[0], p[1:4], p[4]) if len(p) > 4 else (p[0], p[1:4]) for p in pts])


def M(pts):
    """Même piste pour le côté gauche (Y et Z inversés)."""
    return [(p[0], p[1], -p[2], -p[3]) + tuple(p[4:]) for p in pts]


def phase(pts, dt, period):
    """Piste en boucle décalée de dt (la valeur à t vaut l'ancienne à t + dt)."""
    def at(t):
        for a, b in zip(pts, pts[1:]):
            if a[0] <= t <= b[0]:
                f = 0 if b[0] == a[0] else (t - a[0]) / (b[0] - a[0])
                return tuple(a[i] + (b[i] - a[i]) * f for i in (1, 2, 3))
        return tuple(pts[-1][1:4])
    out = {}
    for p in pts[:-1]:
        t = round((p[0] - dt) % period, 4)
        out.setdefault(t, (t,) + tuple(p[1:]))
    v = at(dt % period)
    out.setdefault(0.0, (0.0,) + v)
    out[period] = (period,) + v
    return [out[t] for t in sorted(out)]


def rot(pts):
    return {'rotation': tr(*pts)}


def anim_idle():
    """Respiration lourde (le dos se soulève), lambeaux qui flottent, bras en plus qui tâtonnent, tête qui tressaute."""
    b = {
        'body': {'rotation': tr((0, 0, 0, 0), (1.2, -2.6, 0, 0.6, IO), (1.9, -2.3, 0, 0.4), (1.95, -3.0, 0, 0.1),
                                (2.02, -2.4, 0, 0.3), (2.7, 0.3, 0, -0.2, IO), (3.0, 0, 0, 0, IO)),
                 'position': tr((0, 0, 0, 0), (1.2, 0, 0.7, 0, IO), (2.7, 0, -0.1, 0, IO), (3.0, 0, 0, 0))},
        'skin_flaps': rot(((0, 0, 0, 0), (0.5, -1, 0, 0.6, IO), (1.5, 3.5, 0, -1.2, IO), (2.0, 3.8, 0, -1.4),
                           (2.06, 2.0, 0, 1.0), (2.8, -0.5, 0, 0.4, IO), (3.0, 0, 0, 0))),
        'head': rot(((0, 0, 0, 0), (0.6, 0, 0, 0), (0.65, 3, 0, 10), (0.9, 3, 0, 9), (1.4, 0, 0, 1, IO), (1.8, 0, 0, 1),
                     (1.84, 6, -12, -3), (2.3, 0, 0, 0, IO), (2.55, 0, 0, 0), (2.58, -2, 0, 2.5), (2.62, 1, 0, -2.5),
                     (2.66, 0, 0, 0), (3.0, 0, 0, 0))),
        'leo_face': rot(((0, 0, 0, 0), (0.66, 0, 0, 0), (0.72, -5, 0, 2), (0.95, -1, 0, 0, O), (1.86, 0, 0, 0),
                         (1.92, -4, 2, -1), (2.25, 0, 0, 0, O), (3.0, 0, 0, 0))),
        'maw_r': rot(((0, 0, 0, 0), (1.2, 0, 9, 0, IO), (2.4, 0, 1, 0, IO), (2.45, 0, 12, 0), (2.56, 0, 0, 0), (3.0, 0, 0, 0))),
        'extra_r': rot(((0, 0, 0, 0), (0.7, -15, 10, -8, IO), (1.3, -16, 11, -8), (1.36, -5, 4, 4), (2.1, 8, -8, 6, IO),
                        (2.6, -6, 4, 0, IO), (3.0, 0, 0, 0, IO))),
        'extra_r_hand': rot(((0, 0, 0, 0), (0.8, 22, 0, 0, IO), (1.3, 22, 0, 0), (1.34, -12, 0, 6), (1.6, -8, 0, 4),
                             (2.3, 16, 0, -4, IO), (3.0, 0, 0, 0, IO))),
        'extra_l': rot(((0, 0, 0, 0), (0.5, 6, 0, 4, IO), (1.1, -9, 6, -4, IO), (1.9, -9, 6, -4), (1.94, 4, -4, 6),
                        (2.5, 8, 0, 2, IO), (3.0, 0, 0, 0, IO))),
        'extra_l_hand': rot(((0, 0, 0, 0), (0.6, -16, 0, 0, IO), (1.2, 10, 0, 6, IO), (1.95, 10, 0, 6), (1.99, -20, 0, -4),
                             (2.6, -5, 0, 0, IO), (3.0, 0, 0, 0))),
        'right_hand': rot(((0, 0, 0, 0), (1.0, 0, 0, 0), (1.1, 0, 0, 3), (1.6, 0, 0, 1, IO), (3.0, 0, 0, 0, IO))),
        'left_hand': rot(((0, 0, 0, 0), (2.2, 0, 0, 0), (2.3, 0, 0, -3), (2.8, 0, 0, -1, IO), (3.0, 0, 0, 0, IO))),
    }
    b['maw_l'] = rot(M(((0, 0, 0, 0), (1.2, 0, 9, 0, IO), (2.4, 0, 1, 0, IO), (2.45, 0, 12, 0), (2.56, 0, 0, 0), (3.0, 0, 0, 0))))
    arm = ((0, 0, 0, 0), (1.2, 2.2, 0, -1, IO), (2.7, -0.3, 0, 0, IO), (3.0, 0, 0, 0))
    b['right_arm'], b['left_arm'] = rot(arm), rot(M(arm))
    return {'loop': True, 'animation_length': 3.0, 'bones': b}


def anim_walk():
    """Démarche lourde de gorille : appui sur les phalanges, roulis du corps, tête qui balance."""
    P = 1.2
    arm = [(0, -20, 0, 0), (0.3, -4, 0, 0, IO), (0.5, 3, 0, 0, IO), (0.75, -6, 0, 4, IO), (1.2, -20, 0, 0, IO)]
    fore = [(0, 0, 0, 0), (0.3, -8, 0, 0, IO), (0.5, -7, 0, 0, IO), (0.7, -30, 0, 0, IO), (1.0, -12, 0, 0, IO), (1.2, 0, 0, 0, IO)]
    hand = [(0, -8, 0, 0), (0.3, 0, 0, 0, IO), (0.5, 2, 0, 0, IO), (0.7, -25, 0, 0, IO), (1.0, -15, 0, 0), (1.2, -8, 0, 0, IO)]
    leg = [(0, 8, 0, 0), (0.6, -18, 0, 3, IO), (1.2, 8, 0, 0, IO)]
    b = {
        'body': {'rotation': tr((0, 2, -4, -4), (0.3, 0, 0, 0, IO), (0.6, 2, 4, 4, IO), (0.9, 0, 0, 0, IO), (1.2, 2, -4, -4, IO)),
                 'position': tr((0, 0, -0.6, 0), (0.3, 0, 0.5, 0, IO), (0.6, 0, -0.6, 0, IO), (0.9, 0, 0.5, 0, IO),
                                (1.2, 0, -0.6, 0, IO))},
        'right_arm': rot(arm), 'left_arm': rot(M(phase(arm, 0.6, P))),
        'right_forearm': rot(fore), 'left_forearm': rot(M(phase(fore, 0.6, P))),
        'right_hand': rot(hand), 'left_hand': rot(M(phase(hand, 0.6, P))),
        'right_leg': rot(phase(leg, 0.6, P)), 'left_leg': rot(M(leg)),
        'head': rot(((0, 2, 0, 2), (0.1, 4, 0, 3, IO), (0.4, -2, 0, 0, IO), (0.7, 4, 0, -3, IO), (1.0, -2, 0, 0, IO),
                     (1.2, 2, 0, 2, IO))),
        'leo_face': rot(((0, -1, 0, 0), (0.2, -3, 0, 1, IO), (0.5, 0, 0, 0, IO), (0.8, -3, 0, -1, IO), (1.1, 0, 0, 0, IO),
                         (1.2, -1, 0, 0))),
        'skin_flaps': rot(((0, 2, 0, -1), (0.35, -2, 0, 1, IO), (0.65, 2, 0, 1, IO), (0.95, -2, 0, -1, IO), (1.2, 2, 0, -1, IO))),
        'extra_r': rot(((0, 0, 0, 0), (0.3, -8, 0, 3, IO), (0.6, 0, 0, 0, IO), (0.9, -8, 0, -3, IO), (1.2, 0, 0, 0, IO))),
        'extra_r_hand': rot(((0, 0, 0, 0), (0.4, 12, 0, 0, IO), (0.7, 0, 0, 0, IO), (1.0, 12, 0, 0, IO), (1.2, 0, 0, 0, IO))),
        'extra_l': rot(((0, 0, 0, 0), (0.35, 7, 0, 0, IO), (0.65, 0, 0, 0, IO), (0.95, 7, 0, 0, IO), (1.2, 0, 0, 0, IO))),
        'extra_l_hand': rot(((0, 0, 0, 0), (0.45, -12, 0, 0, IO), (0.75, 0, 0, 0, IO), (1.05, -12, 0, 0, IO), (1.2, 0, 0, 0))),
    }
    return {'loop': True, 'animation_length': P, 'bones': b}


def anim_run():
    """Galop sur les quatre membres : les gros bras lancés ensemble, puis les jambes ; tête projetée en avant."""
    P = 0.6
    arm = [(0, -45, 0, 0), (0.12, -15, 0, 0, IO), (0.22, 0, 0, 0), (0.32, 12, 0, 0, IO), (0.45, -10, 0, 0, IO), (0.6, -45, 0, 0, OQ)]
    fore = [(0, 0, 0, 0), (0.12, -8, 0, 0), (0.22, -24, 0, 0), (0.32, -16, 0, 0), (0.42, -45, 0, 0, IO), (0.52, -20, 0, 0), (0.6, 0, 0, 0)]
    hand = [(0, -10, 0, 0), (0.12, 5, 0, 0), (0.22, 5, 0, 0), (0.32, 6, 0, 0), (0.42, -30, 0, 0), (0.6, -10, 0, 0)]
    leg = [(0, 18, 0, 0), (0.15, 12, 0, 0), (0.3, -28, 0, 0, IO), (0.45, -10, 0, 0), (0.6, 18, 0, 0, IO)]
    b = {
        'body': {'rotation': tr((0, -6, 0, -2), (0.15, 3, 0, 0, IO), (0.3, 6, 0, 2, IO), (0.45, 0, 0, 0, IO), (0.6, -6, 0, -2, IO)),
                 'position': tr((0, 0, 1.0, -1), (0.15, 0, 0.2, 0, IO), (0.3, 0, 0.4, 1, IO), (0.45, 0, 1.8, 0, IO),
                                (0.6, 0, 1.0, -1, IO))},
        'right_arm': rot(arm), 'left_arm': rot(M(phase(arm, 0.04, P))),
        'right_forearm': rot(fore), 'left_forearm': rot(M(phase(fore, 0.04, P))),
        'right_hand': rot(hand), 'left_hand': rot(M(phase(hand, 0.04, P))),
        'right_leg': rot(leg), 'left_leg': rot(M(phase(leg, 0.05, P))),
        'head': {'rotation': tr((0, -10, 0, 0), (0.15, -4, 0, 6, IO), (0.3, -2, 0, 0, IO), (0.45, -12, 0, -6, IO), (0.6, -10, 0, 0, IO)),
                 'position': tr((0, 0, 0, -1), (0.3, 0, 0, -1.5, IO), (0.6, 0, 0, -1, IO))},
        'leo_face': rot(((0, -6, 0, 0), (0.15, -14, 0, 3, IO), (0.3, -4, 0, 0, IO), (0.45, -16, 0, -3, IO), (0.6, -6, 0, 0, IO))),
        'skin_flaps': rot(((0, -8, 0, 0), (0.15, 6, 0, 2, IO), (0.3, -4, 0, 0, IO), (0.45, 10, 0, -2, IO), (0.6, -8, 0, 0, IO))),
        'extra_r': rot(((0, -20, 0, 0), (0.15, 15, 8, 6, IO), (0.3, -10, 0, 0, IO), (0.45, 25, -8, -6, IO), (0.6, -20, 0, 0, IO))),
        'extra_r_hand': rot(((0, 20, 0, 0), (0.2, -25, 0, 0, IO), (0.4, 30, 0, 0, IO), (0.6, 20, 0, 0, IO))),
        'extra_l': rot(((0, 15, 0, 0), (0.2, -20, 0, 5, IO), (0.4, 18, 0, -5, IO), (0.6, 15, 0, 0, IO))),
        'extra_l_hand': rot(((0, -20, 0, 0), (0.15, 25, 0, 0, IO), (0.35, -15, 0, 0, IO), (0.6, -20, 0, 0, IO))),
    }
    maw = [(0, 0, 12, 0), (0.15, 0, 20, 0, IO), (0.3, 0, 8, 0, IO), (0.45, 0, 22, 0, IO), (0.6, 0, 12, 0, IO)]
    b['maw_r'], b['maw_l'] = rot(maw), rot(M(maw))
    return {'loop': True, 'animation_length': P, 'bones': b}


def anim_stretch():
    """La révélation : elle se tasse, puis se redresse de toute sa taille ; la peau de Leo craque, les bras en plus
    jaillissent, le visage de Leo se décolle et pend par un coin, la gueule verticale s'ouvre."""
    arm = [(0, 0, 0, 0), (0.25, -6, 0, -4, IO), (0.8, 9, 0, 118, OB), (1.0, 6, 0, 104, IO), (1.5, 7, 0, 110, IO)]
    fore = [(0, 0, 0, 0), (0.25, -10, 0, 0, IO), (0.8, -38, 0, 28, OB), (1.5, -32, 0, 24, IO)]
    hand = [(0, 0, 0, 0), (0.8, -38, 0, -12, IO), (1.5, -33, 0, -9, IO)]
    leg = [(0, 0, 0, 0), (0.25, -4, 0, 0, IO), (0.8, 6, 0, -2, IO), (1.5, 5, 0, -2, IO)]
    maw = [(0, 0, 0, 0), (1.0, 0, 0, 0), (1.12, 0, 25, 0, I), (1.3, 0, 62, 0, OB), (1.5, 0, 58, 0, IO)]
    mawp = [(0, 0, 0, 0), (1.0, 0, 0, 0), (1.3, -1.0, 0, 0, O), (1.5, -1.0, 0, 0)]
    b = {
        'body': {'rotation': tr((0, 0, 0, 0), (0.25, 8, 0, 0, IO), (0.55, -20, 0, 0, IO), (0.8, -36, 0, -2, OB),
                                (1.0, -33, 0, 2, IO), (1.5, -34, 0, 0, IO)),
                 'position': tr((0, 0, 0, 0), (0.25, 0, -0.6, 0, IO), (0.8, 0, 3, 0.5, OB), (1.5, 0, 2.8, 0.5, IO))},
        'right_arm': rot(arm), 'left_arm': rot(M(arm)),
        'right_forearm': rot(fore), 'left_forearm': rot(M(fore)),
        'right_hand': rot(hand), 'left_hand': rot(M(hand)),
        'right_leg': rot(leg), 'left_leg': rot(M(leg)),
        'head': rot(((0, 0, 0, 0), (0.25, 14, 0, -3, IO), (0.8, 40, 0, -4, IO), (0.9, 44, 0, 14), (0.97, 42, 0, -12),
                     (1.05, 46, 0, 9), (1.15, 45, 0, -4), (1.5, 47, 0, 6, IO))),
        'leo_face': rot(((0, 0, 0, 0), (0.85, 0, 0, 0), (0.95, -12, 0, 8), (1.05, -25, 0, 40, IQ), (1.18, -20, 0, 78, OQ),
                         (1.3, -18, 0, 55, IO), (1.42, -19, 0, 66, IO), (1.5, -18, 0, 62, IO))),
        'maw': {'position': tr((0, 0, 0, 0), (1.0, 0, 0, 0), (1.3, 0, 0, -0.6, O), (1.5, 0, 0, -0.6))},
        'maw_r': {'rotation': tr(*maw), 'position': tr(*mawp)},
        'maw_l': {'rotation': tr(*M(maw)), 'position': tr(*[(p[0], -p[1], p[2], p[3]) + tuple(p[4:]) for p in mawp])},
        'skin_flaps': {'rotation': tr((0, 0, 0, 0), (0.6, 0, 0, 0), (0.85, -18, 0, 6, OQ), (1.0, -10, 0, -4, IO),
                                      (1.2, -22, 0, 8, IO), (1.5, -20, 0, 6, IO)),
                       'position': tr((0, 0, 0, 0), (0.6, 0, 0, 0), (0.85, 0, 0.5, -0.8, OQ), (1.5, 0, 0.5, -0.8))},
        'extra_r': rot(((0, 0, 0, 0), (0.25, 8, 0, -8, IO), (0.75, 8, 0, -8), (0.92, -14, 0, 75, OB),
                        (1.05, -8, 0, 62, IO), (1.5, -10, 0, 67, IO))),
        'extra_r_hand': rot(((0, 0, 0, 0), (0.75, -12, 0, 0), (0.92, 128, 0, 34, OB), (1.05, 115, 0, 26, IO), (1.5, 122, 0, 30, IO))),
        'extra_l': rot(((0, 0, 0, 0), (0.25, -6, 0, 0, IO), (0.8, -6, 0, 0), (0.97, 64, 0, -54, OB), (1.1, 50, 0, -42, IO),
                        (1.5, 57, 0, -48, IO))),
        'extra_l_hand': rot(((0, 0, 0, 0), (0.8, 8, 0, 0), (0.97, -42, 0, -88, OB), (1.1, -28, 0, -74, IO), (1.5, -35, 0, -81, IO))),
    }
    return {'loop': 'hold_on_last_frame', 'animation_length': 1.5, 'bones': b}


def anim_attack():
    """Elle se ramasse, se jette en avant et frappe des quatre bras, gueule béante, puis se reprend."""
    arm = [(0, 0, 0, 0), (0.15, -95, 0, 30, IO), (0.26, -48, 0, 8, IQ), (0.4, -44, 0, 10), (0.6, 0, 0, 0, IO)]
    fore = [(0, 0, 0, 0), (0.15, -40, 0, 0, IO), (0.26, -8, 0, 0, IQ), (0.4, -10, 0, 0), (0.6, 0, 0, 0, IO)]
    hand = [(0, 0, 0, 0), (0.15, -20, 0, 0, IO), (0.26, 10, 0, 0, IQ), (0.4, 8, 0, 0), (0.6, 0, 0, 0, IO)]
    maw = [(0, 0, 0, 0), (0.12, 0, 20, 0, IO), (0.24, 0, 60, 0, OQ), (0.42, 0, 55, 0), (0.6, 0, 0, 0, IO)]
    mawp = [(0, 0, 0, 0), (0.24, -1.0, 0, 0, OQ), (0.42, -1.0, 0, 0), (0.6, 0, 0, 0, IO)]
    b = {
        'root': {'position': tr((0, 0, 0, 0), (0.15, 0, 0, 1.5, IO), (0.26, 0, 0, -5, OQ), (0.4, 0, 0, -4.5), (0.6, 0, 0, 0, IO))},
        'body': {'rotation': tr((0, 0, 0, 0), (0.15, -14, 0, 0, IO), (0.26, 18, 0, 0, OQ), (0.32, 16, 0, -3), (0.38, 17, 0, 3),
                                (0.6, 0, 0, 0, IO)),
                 'position': tr((0, 0, 0, 0), (0.15, 0, 1.2, 0, IO), (0.26, 0, -1, 0, OQ), (0.6, 0, 0, 0, IO))},
        'right_arm': rot(arm), 'left_arm': rot(M([(p[0] + 0.02 if 0 < p[0] < 0.6 else p[0],) + tuple(p[1:]) for p in arm])),
        'right_forearm': rot(fore), 'left_forearm': rot(M(fore)),
        'right_hand': rot(hand), 'left_hand': rot(M(hand)),
        'extra_r': rot(((0, 0, 0, 0), (0.15, 12, 0, -10, IO), (0.25, -10, 0, 67, OQ), (0.4, -6, 0, 60), (0.6, 0, 0, 0, IO))),
        'extra_r_hand': rot(((0, 0, 0, 0), (0.15, -15, 0, 0, IO), (0.25, 122, 0, 30, OQ), (0.4, 110, 0, 25), (0.6, 0, 0, 0, IO))),
        'extra_l': rot(((0, 0, 0, 0), (0.15, -10, 0, 0, IO), (0.26, 43, 0, -55, OQ), (0.4, 38, 0, -50), (0.6, 0, 0, 0, IO))),
        'extra_l_hand': rot(((0, 0, 0, 0), (0.15, 15, 0, 0, IO), (0.26, -56, 0, -15, OQ), (0.4, -50, 0, -12), (0.6, 0, 0, 0, IO))),
        'head': rot(((0, 0, 0, 0), (0.15, 12, 0, 0, IO), (0.26, -20, 0, 0, OQ), (0.32, -18, 0, 6), (0.38, -20, 0, -6),
                     (0.6, 0, 0, 0, IO))),
        'maw_r': {'rotation': tr(*maw), 'position': tr(*mawp)},
        'maw_l': {'rotation': tr(*M(maw)), 'position': tr(*[(p[0], -p[1], p[2], p[3]) + tuple(p[4:]) for p in mawp])},
        'leo_face': rot(((0, 0, 0, 0), (0.15, -4, 0, 2, IO), (0.26, -16, 0, 6, OQ), (0.4, -10, 0, 3), (0.6, 0, 0, 0, IO))),
        'skin_flaps': rot(((0, 0, 0, 0), (0.15, 8, 0, 0, IO), (0.28, -14, 0, 4, OQ), (0.45, 6, 0, -2, IO), (0.6, 0, 0, 0, IO))),
    }
    return {'loop': False, 'animation_length': 0.6, 'bones': b}


def animations():
    return {'animation.disparu.idle': anim_idle(), 'animation.disparu.walk': anim_walk(), 'animation.disparu.run': anim_run(),
            'animation.disparu.stretch': anim_stretch(), 'animation.disparu.attack': anim_attack()}


if __name__ == '__main__':
    build()
    pack()
    write(NAME, geo_json(), animations())
    tex, glow = paint()
    tex.save(texture_path(NAME))
    glow.save(texture_path(NAME + '_glow'))
    print(f'disparu OK : {len(PARTS)} cubes, {len(BONES)} os')
