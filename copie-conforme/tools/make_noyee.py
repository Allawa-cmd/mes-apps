"""Génère « La Noyée » (GeckoLib) : une noyée cambrée à l'envers, en pont, qui marche en crabe comme une possédée.
Ventre vers le ciel, dos arqué, quatre membres au sol (coudes et genoux pliés vers l'extérieur comme une
araignée). La tête pend à l'envers entre les épaules, tournée vers l'avant : visage renversé (bouche en haut,
yeux en bas), bouche immense, un œil laiteux exorbité. Très longs cheveux noirs mouillés qui pendent jusqu'au
sol et s'y étalent ; chemise de nuit blanche trempée qui retombe vers le sol. Peau gris-bleu marbrée de violet.
Silhouette basse et large : environ 1 bloc de haut, 2 de long, 1,2 de large. Le devant (-Z) est côté tête.

Comme elle est sur le dos, son côté droit est en +X (os right_*), son côté gauche en -X.
La pose de repos est décrite par des positions d'articulations (poignets, chevilles au sol) : le script calcule
lui-même les rotations de repos des membres (IK), avec la même cinématique que GeckoLib.

Écrit : geo/entity/noyee.geo.json, animations/entity/noyee.animation.json,
        textures/entity/noyee.png et noyee_glow.png (128 x 128, 1 texel par pixel de modèle).

Usage : python tools/make_noyee.py
Aperçu : python tools/geo_preview.py noyee --anim animation.noyee.crawl --times 0,0.15,0.3,0.45
"""
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from geo_kit import box_regions, bone, cube, faces, geometry, kf, texture_path, write  # noqa: E402
from pixels import Canvas, hexc, new_rng  # noqa: E402

NAME = 'noyee'
TEX = 128
SIDES = ('north', 'south', 'east', 'west')
SIDE_X = {'right': 1, 'left': -1}     # elle est sur le dos : sa droite est en +X

# ---- pose de repos (pixels, devant = -Z)
BODY_PIVOT = (0, 12.6, 2.5)           # pivot du torse : au niveau des hanches
SHOULDER = (3.2, 12.4, -9.9)          # articulation de l'épaule droite (la gauche en miroir)
HIP = (2.1, 12.6, 4.6)                # hanche droite
NECK_BASE = (0, 12.9, -10.9)
NECK_LEN, NECK_TILT = 3.2, 15         # le cou part vers l'avant, un peu vers le bas
HEAD_P = (0, round(NECK_BASE[1] - NECK_LEN * math.sin(math.radians(NECK_TILT)), 3),
          round(NECK_BASE[2] - NECK_LEN * math.cos(math.radians(NECK_TILT)), 3))   # pivot de la tête (bout du cou)
WRIST = (5.2, 0.62, -13.4)            # poignet droit posé au sol, à côté de la tête
ARM_POLE = (0.75, 0.9, 0.1)           # coude haut et vers l'extérieur
FINGERS_DIR = (0.7, -0.02, -0.7)      # doigts à plat, vers l'avant et l'extérieur
ANKLE = (6.4, 1.3, 11.2)              # cheville droite
LEG_POLE = (0.8, 0.85, 0.15)          # genou haut et écarté
TOES_DIR = (0.5, 0, 1)                # orteils vers l'arrière et l'extérieur
HAIR_FAN = 105                        # les cheveux étalés au sol s'ouvrent sur les côtés
JAW_REST = 12                         # bouche toujours entrouverte : on voit les dents


# ================================================================= bruit et couleurs
def _hash(ix, iy, seed):
    h = ((ix * 73856093) ^ (iy * 19349663) ^ (seed * 83492791)) & 0xffffffff
    h = (((h >> 16) ^ h) * 0x45d9f3b) & 0xffffffff
    h = (((h >> 16) ^ h) * 0x45d9f3b) & 0xffffffff
    return (((h >> 16) ^ h) & 0xffff) / 65535.0


def vnoise(x, y, seed):
    ix, iy = math.floor(x), math.floor(y)
    fx, fy = x - ix, y - iy
    sx, sy = fx * fx * (3 - 2 * fx), fy * fy * (3 - 2 * fy)
    a, b = _hash(ix, iy, seed), _hash(ix + 1, iy, seed)
    c, d = _hash(ix, iy + 1, seed), _hash(ix + 1, iy + 1, seed)
    top, bot = a + (b - a) * sx, c + (d - c) * sx
    return top + (bot - top) * sy


def fbm(x, y, seed, octaves=3):
    s, amp, f, norm = 0.0, 1.0, 1.0, 0.0
    for i in range(octaves):
        s += vnoise(x * f, y * f, seed + i * 17) * amp
        norm += amp
        amp *= 0.5
        f *= 2.0
    return s / norm


def lerp(a, b, t):
    return a + (b - a) * t


def mixc(a, b, t):
    t = max(0.0, min(1.0, t))
    return tuple(int(round(a[i] + (b[i] - a[i]) * t)) for i in range(3)) + (a[3] if len(a) > 3 else 255,)


def ramp(stops, t):
    t = max(0.0, min(1.0, t))
    n = len(stops) - 1
    i = min(n - 1, int(t * n))
    return mixc(stops[i], stops[i + 1], t * n - i)


RNG = new_rng(1907)


def jit(c, amount=3):
    d = RNG.randint(-amount, amount)
    return tuple(max(0, min(255, c[i] + d)) for i in range(3)) + (c[3] if len(c) > 3 else 255,)


SKIN_RAMP = [hexc('#3c4352'), hexc('#58636f'), hexc('#77858f'), hexc('#93a2a9'), hexc('#b1bec0')]
FACE_RAMP = [hexc('#4a5262'), hexc('#6c7884'), hexc('#909ea6'), hexc('#adbabd'), hexc('#c8d1d0')]
GOWN_RAMP = [hexc('#6c7473'), hexc('#929997'), hexc('#b3b8b2'), hexc('#cdd0c8'), hexc('#e2e3da')]
HAIR_RAMP = [hexc('#050608'), hexc('#0b0d10'), hexc('#13161b'), hexc('#1d2229'), hexc('#2c343e'), hexc('#46515d')]
VEIN = hexc('#4f4166')
BRUISE = hexc('#6c5679')
BRUISE_DK = hexc('#45354f')
GREEN_SKIN = hexc('#7a8a7e')
SKIN_SHOW = hexc('#7f8d97')
STAIN = hexc('#8a8a70')
ALGAE = hexc('#5f6a4a')
MUD = hexc('#6a5c48')
NAIL = hexc('#0c0b0f')
LIP = hexc('#3e3448')
GUM = hexc('#6a2c3a')
MOUTH = hexc('#2a0d14')
VOID = hexc('#080305')
TOOTH = hexc('#d4c9a8')
TOOTH_DK = hexc('#9c8e6c')
EYE_W = hexc('#e8ede6')
EYE_C = hexc('#bcc7c4')

# lumière peinte par face (le moteur ajoute son propre ombrage, on reste doux)
FACE_LIGHT = {'up': 0.70, 'north': 0.60, 'east': 0.56, 'west': 0.56, 'south': 0.52, 'down': 0.36}


def marble(col, tx, ty, k=1.0):
    """Marbrures violacées (réseau de veines + taches) et zones verdâtres de peau gorgée d'eau."""
    m = abs(fbm(tx * 0.29, ty * 0.29, 11) - 0.5)
    if m < 0.028:
        col = mixc(col, VEIN, 0.6 * k)
    elif m < 0.055:
        col = mixc(col, VEIN, 0.28 * k)
    b = fbm(tx * 0.11 + 3.7, ty * 0.11 + 1.3, 16)
    if b > 0.56:
        col = mixc(col, BRUISE, min(0.55, (b - 0.56) * 3.2) * k)
    g = fbm(tx * 0.17 + 9.1, ty * 0.17, 20)
    if g > 0.62:
        col = mixc(col, GREEN_SKIN, min(0.35, (g - 0.62) * 3.0))
    return col


# ================================================================= description du modèle
BONES = []   # [nom, parent, pivot, rotation de repos]
PARTS = []   # cubes : dict(bone, origin, size, uvs, mat, inflate, rot, pivot, opts)


def B(name, parent, pivot, rot=None):
    BONES.append([name, parent, list(pivot), list(rot) if rot else None])


def C(bone_name, origin, size, mat, uvs=None, inflate=0.0, rot=None, pivot=None, **opts):
    uvs = uvs or tuple(max(1, int(s + 0.5)) for s in size)
    PARTS.append(dict(bone=bone_name, origin=list(origin), size=list(size), uvs=tuple(uvs), mat=mat,
                      inflate=inflate, rot=list(rot) if rot else None, pivot=list(pivot) if pivot else None, opts=opts))


def CC(bone_name, center, size, mat, rx=0.0, uvs=None, **opts):
    """Cube donné par son centre, incliné de rx autour de X (autour de son centre)."""
    origin = [center[i] - size[i] / 2 for i in range(3)]
    C(bone_name, origin, size, mat, uvs=uvs, rot=[rx, 0, 0] if rx else None, pivot=list(center) if rx else None,
      **opts)


def set_rest(name, rot):
    for b in BONES:
        if b[0] == name:
            b[3] = [round(v, 3) for v in rot] if any(abs(v) > 1e-6 for v in rot) else None


def limb_pair(s):
    """Bras et jambe d'un côté, dessinés pendants (axe -Y) : solve_rest() les oriente ensuite.
    Coordonnées données pour le côté droit (+X), miroir pour la gauche."""
    sx = SIDE_X[s]

    def O(origin, size):
        return list(origin) if sx > 0 else [-(origin[0] + size[0]), origin[1], origin[2]]

    def R(rot):
        return list(rot) if sx > 0 else [rot[0], -rot[1], -rot[2]]

    def P(x, y, z):
        return [sx * x, y, z]

    ax, ay, az = SHOULDER
    # ---- bras : épaule (manche déchirée), coude saillant, avant-bras, main à plat, doigts longs
    B(f'{s}_arm', 'body', P(ax, ay, az))
    C(f'{s}_arm', O([ax - 0.9, ay - 8.0, az - 0.9], [1.8, 8.0, 1.8]), [1.8, 8.0, 1.8], 'upper_arm', uvs=(2, 8, 2))
    C(f'{s}_arm', O([ax - 1.15, ay - 3.2, az - 1.15], [2.3, 3.4, 2.3]), [2.3, 3.4, 2.3], 'sleeve', uvs=(2, 3, 2))
    ey = ay - 8.0
    B(f'{s}_forearm', f'{s}_arm', P(ax, ey, az))
    C(f'{s}_forearm', O([ax - 0.95, ey - 0.7, az - 0.95], [1.9, 1.4, 1.9]), [1.9, 1.4, 1.9], 'elbow', uvs=(2, 1, 2))
    C(f'{s}_forearm', O([ax - 0.8, ey - 8.0, az - 0.8], [1.6, 8.0, 1.6]), [1.6, 8.0, 1.6], 'forearm', uvs=(2, 8, 2))
    wy = ey - 8.0
    B(f'{s}_hand', f'{s}_forearm', P(ax, wy, az))
    C(f'{s}_hand', O([ax - 1.0, wy - 2.2, az - 0.35], [2.0, 2.2, 0.7]), [2.0, 2.2, 0.7], 'palm', uvs=(2, 2, 1))
    C(f'{s}_hand', O([ax - 1.45, wy - 3.0, az - 0.22], [0.45, 2.4, 0.45]), [0.45, 2.4, 0.45], 'finger',
      uvs=(1, 2, 1), rot=R([10, 0, 30]), pivot=P(ax - 1.0, wy - 1.1, az))
    fy = wy - 2.2
    B(f'{s}_fingers', f'{s}_hand', P(ax, fy, az))
    for xo, length in ((0.7, 3.4), (0.24, 4.1), (-0.22, 4.4), (-0.68, 3.9)):
        o = [ax + xo - 0.22, fy - length, az - 0.22]
        C(f'{s}_fingers', O(o, [0.45, length, 0.45]), [0.45, length, 0.45], 'finger', uvs=(1, int(length + 0.5), 1),
          rot=R([0, 0, -14 * xo]), pivot=P(ax + xo, fy, az))

    hx, hy, hz = HIP
    # ---- jambe : cuisse, genou osseux, tibia, pied nu à plat
    B(f'{s}_leg', 'body', P(hx, hy, hz))
    C(f'{s}_leg', O([hx - 1.1, hy - 8.5, hz - 1.1], [2.2, 8.5, 2.2]), [2.2, 8.5, 2.2], 'thigh', uvs=(2, 9, 2))
    ky = hy - 8.5
    B(f'{s}_shin', f'{s}_leg', P(hx, ky, hz))
    C(f'{s}_shin', O([hx - 1.15, ky - 0.8, hz - 1.15], [2.3, 1.7, 2.3]), [2.3, 1.7, 2.3], 'knee', uvs=(2, 2, 2))
    C(f'{s}_shin', O([hx - 0.9, ky - 9.5, hz - 0.9], [1.8, 9.5, 1.8]), [1.8, 9.5, 1.8], 'shin', uvs=(2, 10, 2))
    fy2 = ky - 9.5
    B(f'{s}_foot', f'{s}_shin', P(hx, fy2, hz))
    C(f'{s}_foot', O([hx - 1.05, fy2 - 1.3, hz - 1.0], [2.1, 1.3, 4.4]), [2.1, 1.3, 4.4], 'foot', uvs=(2, 1, 4))


def build_model():
    """Les parents sont toujours déclarés avant leurs enfants."""
    B('root', None, (0, 0, 0))
    # ---- torse arqué, ventre vers le ciel : cubes inclinés le long de la colonne
    B('body', 'root', BODY_PIVOT)
    CC('body', (0, 13.75, -6.6), (5.6, 3.6, 7.0), 'chest', rx=22, uvs=(6, 4, 7))
    CC('body', (0, 15.2, -1.0), (4.8, 3.2, 5.0), 'belly', rx=2, uvs=(5, 3, 5))
    CC('body', (0, 13.95, 3.45), (5.4, 3.2, 4.4), 'pelvis', rx=-26, uvs=(5, 3, 4))
    CC('body', (0, 12.4, -9.9), (7.0, 2.6, 2.4), 'shoulders', rx=22, uvs=(7, 3, 2))

    # ---- chemise de nuit qui retombe vers le sol (pans en lambeaux, chacun peut flotter)
    B('dress', 'body', (0, 14.0, -1.0))
    for side, sx in (('l', -1), ('r', 1)):
        B(f'dress_{side}', 'dress', (sx * 2.9, 13.0, -2.0))
        x0 = sx * 2.95 - 0.3
        C(f'dress_{side}', [x0, 7.6, -8.4], [0.6, 4.6, 6.0], 'drape', uvs=(1, 5, 6), part=f'{side}f')
        C(f'dress_{side}', [x0 + sx * 0.05, 6.4, -2.8], [0.6, 7.2, 7.0], 'drape', uvs=(1, 7, 7), part=f'{side}b')
    B('dress_b', 'dress', (0, 12.6, 5.0))
    C('dress_b', [-2.5, 5.6, 4.75], [5.0, 7.0, 0.6], 'drape', uvs=(5, 7, 1), part='b')
    C('dress_b', [-1.6, 3.4, 4.8], [1.1, 2.6, 0.4], 'drape', uvs=(1, 3, 1), part='t')

    # ---- cou tendu vers l'avant, tête renversée (dessinée droite puis retournée de 180° autour de Z)
    B('neck', 'body', NECK_BASE)
    C('neck', [-0.95, NECK_BASE[1] - 0.9, NECK_BASE[2] - 3.6], [1.9, 1.8, 4.0], 'neck', uvs=(2, 2, 4),
      rot=[NECK_TILT, 0, 0], pivot=list(NECK_BASE))
    px, py, pz = HEAD_P
    B('head', 'neck', HEAD_P, (0, 0, 180))
    C('head', [-3.0, py + 0.6, pz - 3.8], [6, 6, 6], 'skull')
    C('head', [-3.0, py + 0.6, pz - 3.8], [6, 6, 6], 'helmet', inflate=0.35)
    C('head', [0.45, py + 2.7, pz - 4.5], [1.9, 1.9, 0.9], 'eye', uvs=(2, 2, 1))
    C('head', [-0.45, py + 2.0, pz - 4.3], [0.9, 1.7, 0.5], 'nose', uvs=(1, 2, 1))
    C('head', [-2.5, py - 1.6, pz - 1.8], [5.0, 2.3, 2.6], 'throat', uvs=(5, 2, 3))
    C('head', [-2.7, py - 0.9, pz - 3.45], [5.4, 1.6, 0.5], 'teeth_up', uvs=(5, 2, 1))
    B('eyes', 'head', (0, py + 3.65, pz - 3.8))
    B('jaw', 'head', (0, py + 0.6, pz + 0.8), (JAW_REST, 0, 0))
    C('jaw', [-3.1, py - 2.2, pz - 3.8], [6.2, 2.8, 4.8], 'jaw', uvs=(6, 3, 5))
    C('jaw', [-2.6, py + 0.6, pz - 3.4], [5.2, 1.1, 0.5], 'teeth_lo', uvs=(5, 1, 1))
    # cheveux : deux rideaux qui tombent du crâne jusqu'au sol, puis s'étalent par terre en éventail
    top = py + 6.95
    B('hair', 'head', (0, top, pz - 0.8))
    for side, sg in (('l', 1), ('r', -1)):
        def HX(x0, wd):                     # x d'une nappe donnée pour le côté l (+X dans le repère droit de la tête)
            return x0 if sg > 0 else -(x0 + wd)
        B(f'hair_{side}', 'hair', (sg * 1.7, top - 0.35, pz - 0.8))
        # nappe de devant (sous le visage renversé) et nappe de côté, mèches séparées par des vides
        C(f'hair_{side}', [HX(0.0, 3.3), top - 0.6, pz - 3.95], [3.3, 5.3, 0.6], 'hair_sheet', uvs=(3, 5, 1),
          side=side, sheet='f', ncols=3)
        C(f'hair_{side}', [HX(2.85, 0.6), top - 0.6, pz - 3.0], [0.6, 5.1, 4.2], 'hair_sheet', uvs=(1, 5, 4),
          side=side, sheet='s', ncols=4)
        C(f'hair_{side}', [HX(0.6, 2.2), top - 0.6, pz + 1.35], [2.2, 4.6, 0.6], 'hair_sheet', uvs=(2, 5, 1),
          side=side, sheet='b', ncols=2)
        B(f'hair_{side}_tip', f'hair_{side}', (sg * 1.9, top + 4.7, pz - 3.4), (90, sg * HAIR_FAN, 0))
        C(f'hair_{side}_tip', [HX(0.3, 3.2), top + 4.7, pz - 3.7], [3.2, 5.5, 0.6], 'hair_ground', uvs=(3, 6, 1),
          side=side)

    limb_pair('right')
    limb_pair('left')


def solve_rest():
    """Rotations de repos des membres : poignets et chevilles posés au sol, coudes et genoux vers l'extérieur,
    mains à plat (paume au sol), pieds à plat."""
    for s in ('right', 'left'):
        sx = SIDE_X[s]
        info = bone_info()
        pose = {}
        ik2(pose, f'{s}_arm', f'{s}_forearm', info[f'{s}_hand'][1], [sx * WRIST[0], WRIST[1], WRIST[2]],
            [sx * ARM_POLE[0], ARM_POLE[1], ARM_POLE[2]])
        set_rest(f'{s}_arm', pose[f'{s}_arm']['rotation'])
        set_rest(f'{s}_forearm', pose[f'{s}_forearm']['rotation'])
        set_rest(f'{s}_hand', orient_axes({}, f'{s}_hand', [sx * FINGERS_DIR[0], FINGERS_DIR[1], FINGERS_DIR[2]],
                                          [0, -1, 0]))
        info = bone_info()
        pose = {}
        ik2(pose, f'{s}_leg', f'{s}_shin', info[f'{s}_foot'][1], [sx * ANKLE[0], ANKLE[1], ANKLE[2]],
            [sx * LEG_POLE[0], LEG_POLE[1], LEG_POLE[2]])
        set_rest(f'{s}_leg', pose[f'{s}_leg']['rotation'])
        set_rest(f'{s}_shin', pose[f'{s}_shin']['rotation'])
        set_rest(f'{s}_foot', orient_axes({}, f'{s}_foot', [0, -1, 0], [sx * TOES_DIR[0], TOES_DIR[1], TOES_DIR[2]]))


# ================================================================= atlas + géométrie
def allocate():
    order = sorted(range(len(PARTS)), key=lambda i: -(PARTS[i]['uvs'][2] + PARTS[i]['uvs'][1]))
    x = y = row_h = 0
    for i in order:
        w, h, d = PARTS[i]['uvs']
        bw, bh = 2 * d + 2 * w, d + h
        if x + bw > TEX:
            x, y, row_h = 0, y + row_h, 0
        if y + bh > TEX:
            raise SystemExit('texture pleine')
        PARTS[i]['uv'] = (x, y)
        x += bw
        row_h = max(row_h, bh)


def build_geo():
    by_bone = {}
    for p in PARTS:
        u, v = p['uv']
        c = cube([round(a, 4) for a in p['origin']], [round(a, 4) for a in p['size']], faces(u, v, *p['uvs']),
                 inflate=p['inflate'] or None, rotation=p['rot'],
                 pivot=[round(a, 4) for a in p['pivot']] if p['pivot'] else None)
        by_bone.setdefault(p['bone'], []).append(c)
    bones = []
    for name, parent, pivot, rot in BONES:
        rot = rot if rot and any(rot) else None
        bones.append(bone(name, [round(a, 4) for a in pivot], parent, by_bone.get(name), rot))
    return geometry('geometry.noyee', TEX, TEX, bones, visible=(3, 3, 1.0))


# ================================================================= peinture
class Ctx:
    def __init__(self, part, face, rx, ry):
        self.p, self.o, self.face, self.rx, self.ry = part, part['opts'], face, rx, ry


def side_light(face, x, y, w, h, top=0.05, bot=0.12, edge=0.07):
    L = FACE_LIGHT[face]
    if face in SIDES:
        fy = (y + 0.5) / h
        L += top * (1 - fy) - bot * fy
        if w >= 2 and (x == 0 or x == w - 1):
            L -= edge
    return L


def skin_px(c, face, x, y, w, h, top=0.05, bot=0.12, k=1.0, extra=0.0):
    L = side_light(face, x, y, w, h, top, bot) + extra
    col = ramp(SKIN_RAMP, L)
    return jit(marble(col, c.rx + x, c.ry + y, k), 3)


def gown_px(c, face, x, y, w, h, cling=0.5, stain=0.0, bot=0.08, folds=True):
    """Tissu blanc trempé : plis nets (arête claire, creux sombre), la peau grise transparaît là où il colle,
    auréoles d'eau croupie, ourlet boueux et verdâtre."""
    tx, ty = c.rx + x, c.ry + y
    L = FACE_LIGHT[face] + 0.14
    fy = (y + 0.5) / h
    if face in SIDES and folds:
        phase = tx * 1.7 + 5.0 * fbm(tx * 0.21, ty * 0.06, 31)
        fold = math.sin(phase)
        L += 0.06 * fold + (0.07 if fold > 0.85 else 0.0) - (0.08 if fold < -0.8 else 0.0)
        L += 0.05 * (1 - fy) - bot * fy
        if w >= 2 and (x == 0 or x == w - 1):
            L -= 0.05
    col = ramp(GOWN_RAMP, L)
    if cling:
        wet = fbm(tx * 0.27, ty * 0.19, 41)
        col = mixc(col, SKIN_SHOW, cling * (0.12 + 0.4 * max(0.0, wet - 0.38)))
    if stain:
        tide = abs(math.sin(ty * 0.8 + 3.0 * fbm(tx * 0.17, ty * 0.09, 43)))
        if tide < 0.14:
            col = mixc(col, STAIN, 0.3 * stain)           # auréole d'eau
        s = stain * fy ** 2.2
        col = mixc(col, STAIN, min(0.55, s * 0.8))
        if fy > 0.65 and fbm(tx * 0.5, ty * 0.5, 53) > 0.5:
            col = mixc(col, ALGAE, 0.5 * stain * fy)
        if fy > 0.8:
            col = mixc(col, MUD, 0.35 * stain)
    if fbm(tx * 0.5, ty * 0.5, 59) > 0.76:
        col = mixc(col, MUD, 0.25)
    return jit(col, 3)


def hair_px(col_id, row, total, base, seed=0):
    """Cheveux noirs mouillés : une valeur par mèche (colonne), des sillons sombres entre les mèches et
    de longs reflets humides bleutés qui glissent le long de certaines mèches."""
    L = base + 0.16 * (_hash(col_id, 1, 300 + seed) - 0.5)
    if _hash(col_id, 2, 310 + seed) < 0.22:
        L -= 0.13                                   # sillon entre deux mèches
    for k in range(2):
        start = int(_hash(col_id, 3 + k, 320 + seed) * total)
        length = 2 + int(_hash(col_id, 5 + k, 330 + seed) * 3)
        if start <= row < start + length and _hash(col_id, 7 + k, 340 + seed) < 0.75:
            L += 0.26 + (0.14 if row == start + length // 2 else 0.0)
    L += 0.05 * (_hash(col_id * 31 + row, 9, 350 + seed) - 0.5)
    return ramp(HAIR_RAMP, L)


def hair_sheet_px(c, face, x, y, w, h):
    """Nappe de cheveux qui pend du crâne (dessinée montante, la tête étant retournée) : une colonne = une mèche,
    des vides entre les mèches, pointes inégales côté sol (rangée 0) ; les deux dernières rangées (racines) pleines."""
    sheet = c.o['sheet']
    seed = (60 if c.o['side'] == 'l' else 70) + 'fsb'.index(sheet)
    thin_z = sheet in 'fb'
    big = ('north', 'south') if thin_z else ('east', 'west')
    if face == 'up':
        return None
    if face == 'down':
        return jit(hair_px(seed * 7, 0, 6, 0.22, seed), 2)
    if face in big:
        idx = x if face in ('north', 'east') else w - 1 - x
    elif thin_z:
        idx = c.o.get('ncols', 3) - 1 if face == 'east' else 0
    else:
        idx = 0 if face == 'north' else c.o.get('ncols', 5) - 1
    col_id = seed * 7 + idx
    if y < h - 2 and _hash(col_id, 1, 800) < 0.4:
        return None                                     # vide entre deux mèches
    if y < int(_hash(col_id, 2, 810) * 2.6):
        return None                                     # pointe plus courte
    base = 0.3 if face in big else 0.24
    return jit(hair_px(col_id, h - 1 - y, 12, base, seed), 2)


def hair_ground_px(c, face, x, y, w, h):
    """Cheveux étalés au sol (la face nord regarde le ciel) : rangée 0 = pointes, effilées et inégales."""
    seed = 50 if c.o['side'] == 'l' else 51
    if face == 'up':
        return None
    if face in ('south', 'down'):
        return jit(hair_px(c.rx + x, y, 6, 0.16, seed), 2)
    col = {'north': x, 'east': w - 1, 'west': 0}[face]
    col_id = c.rx * 3 + col
    cut = int(_hash(col_id, 3, 720 + seed) * 3.5)
    if y < cut:
        return None
    if y < cut + 2 and _hash(col_id, 5 + y, 730 + seed) < 0.3:
        return None
    return jit(hair_px(col_id, y + 5, 12, 0.3, seed), 2)


def drape_px(c, face, x, y, w, h):
    """Pan de chemise qui pend vers le sol : bas déchiré (transparent par endroits), sale près du sol."""
    tx = c.rx + x
    part = c.o['part']
    big = ('east', 'west') if part[0] in 'lr' else ('north', 'south')
    if face == 'down':
        return None
    if face == 'up':
        return gown_px(c, face, x, y, w, h, cling=0.2, folds=False)
    if face not in big:     # tranche du pan : suit le bord déchiré de la grande face
        tx = c.rx + (0 if face in ('north', 'west') else w - 1)
    cut = int(_hash(tx, 3, 740 + len(part)) * 3.6)
    if y >= h - cut:
        return None
    if y >= h - cut - 2 and _hash(tx, y, 750) < 0.25:
        return None
    if 2 <= y <= h - 4 and _hash(tx, y, 760) < 0.04:
        return None                                     # petits trous
    col = gown_px(c, face, x, y, w, h, cling=0.25, stain=0.85, bot=0.1)
    inner = (face == 'west') if part[0] == 'r' else (face == 'east') if part[0] == 'l' else (face == 'north')
    if face in big and inner:
        col = mixc(col, GOWN_RAMP[0], 0.35)             # face intérieure, vers le dessous du corps
    return col


def gown_top_px(c, x, y, w, h, ribs=False, tear=None, navel=None):
    """Dessus du torse (le devant du corps, tourné vers le ciel) : tissu blanc trempé tendu sur le corps arqué,
    plis en travers, plaques où la peau grise transparaît, côtes devinées, déchirures, taches d'eau croupie."""
    tx, ty = c.rx + x, c.ry + y
    L = 0.8 + 0.07 * math.sin(y * 1.9 + 3.0 * fbm(tx * 0.35, ty * 0.15, 33))     # plis en travers
    if fbm(tx * 0.6, ty * 0.6, 35) > 0.7:
        L -= 0.12                                                                  # pli marqué
    if x == 0 or x == w - 1:
        L -= 0.07
    col = ramp(GOWN_RAMP, L)
    wet = fbm(tx * 0.31, ty * 0.27, 41)
    if wet > 0.5:
        col = mixc(col, SKIN_SHOW, min(0.5, (wet - 0.5) * 2.4 + 0.15))           # la peau transparaît
    if ribs and y % 2 == 1:
        col = mixc(col, ramp(SKIN_RAMP, 0.32), 0.22)
    if fbm(tx * 0.45, ty * 0.45, 47) > 0.66:
        col = mixc(col, STAIN, 0.4)                                                # auréole d'eau
    if fbm(tx * 0.7, ty * 0.7, 49) > 0.78:
        col = mixc(col, MUD, 0.35)
    if tear and tear(x, y):
        col = skin_px(c, 'up', x, y, w, h, extra=-0.04)
        col = mixc(col, VOID, 0.25) if tear(x, y) == 'edge' else col
    if navel and (x, y) in navel:
        col = mixc(col, BRUISE_DK, 0.6)
    return jit(col, 3)


def torso_px(c, face, x, y, w, h):
    """Torse couché sur le dos : face « up » = devant du corps (ventre, poitrine), « down » = dos vers le sol.
    Sur la face up, la rangée 0 est côté tête (-Z) et la colonne 0 côté +X (sa droite)."""
    m = c.p['mat']
    if face == 'down':                                  # le dos, trempé, dans l'ombre
        col = gown_px(c, face, x, y, w, h, cling=0.3, stain=0.3, folds=False)
        if x == w // 2:
            col = mixc(col, GOWN_RAMP[0], 0.25)         # creux de la colonne vertébrale
        return mixc(col, VOID, 0.12)
    if m == 'shoulders':
        if face == 'up':
            if x in (1, w - 2):
                return gown_top_px(c, x, y, w, h)                                  # bretelles
            col = skin_px(c, face, x, y, w, h, k=0.6, extra=0.08)
            return mixc(col, ramp(SKIN_RAMP, 0.3), 0.5) if y == h - 1 and 2 <= x <= w - 3 else col   # clavicules
        if face == 'north':
            return skin_px(c, face, x, y, w, h, k=0.6, extra=0.02)
        return gown_px(c, face, x, y, w, h, cling=0.4)
    if m == 'chest':
        if face == 'up':
            if y == 0:
                return skin_px(c, face, x, y, w, h, k=0.6, extra=0.06)          # décolleté
            if y == 1 and 1 <= x <= w - 2:
                return gown_top_px(c, x, y, w, h)                                 # bord du col
            return gown_top_px(c, x, y, w, h, ribs=True,
                               tear=lambda xx, yy: ('edge' if xx == 2 else 'in') if xx <= 2 and 3 <= yy <= 5 else None)
        col = gown_px(c, face, x, y, w, h, cling=0.6)
        if face in ('east', 'west') and x % 2 == 0:
            col = mixc(col, ramp(SKIN_RAMP, 0.3), 0.2)                            # côtes sur les flancs
        return col
    if m == 'belly':
        if face == 'up':
            return gown_top_px(c, x, y, w, h, navel=((2, 2),),
                               tear=lambda xx, yy: ('edge' if xx == 3 or yy == 1 else 'in') if xx >= 3 and yy >= 1 else None)
        return gown_px(c, face, x, y, w, h, cling=0.5, stain=0.2)
    # bassin
    if face == 'up':
        col = gown_top_px(c, x, y, w, h)
        if x in (0, w - 1) and y <= 1:
            col = mixc(col, ramp(SKIN_RAMP, 0.45), 0.4)                           # os des hanches
        return col
    return gown_px(c, face, x, y, w, h, cling=0.5, stain=0.35)


FACE = (   # 6 x 6 (tête dessinée droite) : rangée 0 = front, colonne 0 = côté droit de la Noyée
    "ffhfff",   # h : mèche mouillée collée au front
    "bBbbBb",
    "PKPsPP",   # orbite droite noire cernée ; à gauche l'œil laiteux exorbité (cube) sur un cerne violet
    "PkPnPP",
    "TSnnST",   # T : commissures déchirées qui remontent dans les joues (bouche trop grande)
    "TLLLLT",
)


def face_px(c, x, y):
    ch = FACE[y][x]
    tx, ty = c.rx + x, c.ry + y
    col = {
        'f': ramp(FACE_RAMP, 0.8), 'b': ramp(FACE_RAMP, 0.66), 'B': ramp(FACE_RAMP, 0.34),
        's': ramp(FACE_RAMP, 0.74), 'K': hexc('#07060a'), 'k': hexc('#d9dfd8'), 'P': mixc(BRUISE_DK, VOID, 0.45),
        'n': ramp(FACE_RAMP, 0.48), 't': ramp(FACE_RAMP, 0.56), 'c': ramp(FACE_RAMP, 0.36),
        'S': ramp(FACE_RAMP, 0.5), 'L': LIP, 'T': mixc(LIP, VOID, 0.6), 'h': ramp(HAIR_RAMP, 0.3),
    }[ch]
    if ch in 'fbsSc':
        col = marble(col, tx, ty, 0.5)
    return jit(col, 3)


def paint(c, face, x, y, w, h):
    m = c.p['mat']
    tx, ty = c.rx + x, c.ry + y
    fy = (y + 0.5) / h

    if m in ('chest', 'belly', 'pelvis', 'shoulders'):
        return torso_px(c, face, x, y, w, h)
    if m == 'drape':
        return drape_px(c, face, x, y, w, h)
    if m == 'hair_sheet':
        return hair_sheet_px(c, face, x, y, w, h)
    if m == 'hair_ground':
        return hair_ground_px(c, face, x, y, w, h)

    # ------------------------------------------------ peau
    if m == 'thigh':
        return skin_px(c, face, x, y, w, h, top=0.0, bot=0.06)
    if m == 'shin':
        extra = 0.08 if face == 'north' and x == 0 else 0.0     # arête du tibia
        col = skin_px(c, face, x, y, w, h, top=0.04, bot=0.1, extra=extra)
        if face in SIDES and fy > 0.75:
            col = mixc(col, BRUISE_DK, (fy - 0.75) * 1.2)
        return col
    if m == 'knee':
        col = skin_px(c, face, x, y, w, h, top=0.1, bot=0.18, extra=0.06 if face == 'north' else 0)
        if face == 'north' and y == 1:
            col = mixc(col, BRUISE, 0.45)
        return col
    if m == 'foot':           # orteils vers +Z (face sud), plante en bas
        if face == 'down':
            return jit(mixc(ramp(SKIN_RAMP, 0.25), ALGAE, 0.4), 3)
        if face == 'south':
            return jit(NAIL if x % 2 == 0 else mixc(ramp(SKIN_RAMP, 0.3), BRUISE_DK, 0.4), 2)
        if face == 'up' and y == h - 1:
            return jit(mixc(ramp(SKIN_RAMP, 0.45), BRUISE_DK, 0.5), 3)
        col = skin_px(c, face, x, y, w, h, extra=-0.04)
        return mixc(col, BRUISE_DK, 0.25)
    if m == 'upper_arm':
        return skin_px(c, face, x, y, w, h, top=0.0, bot=0.08)
    if m == 'elbow':
        col = skin_px(c, face, x, y, w, h, top=0.1, bot=0.15, extra=0.08 if face == 'south' else 0)
        return mixc(col, BRUISE, 0.25) if face == 'south' else col
    if m == 'forearm':
        col = skin_px(c, face, x, y, w, h, top=0.03, bot=0.1)
        if face in SIDES and fy > 0.75:
            col = mixc(col, BRUISE_DK, (fy - 0.75) * 1.4)
        return col
    if m == 'palm':
        col = skin_px(c, face, x, y, w, h, extra=-0.02)
        if face == 'north' and y == h - 1:
            col = mixc(col, BRUISE_DK, 0.35)                     # jointures
        return mixc(col, BRUISE_DK, 0.25 if face == 'north' else 0.45)
    if m == 'finger':
        if face == 'down':
            return jit(NAIL, 2)
        if face == 'up':
            return jit(mixc(ramp(SKIN_RAMP, 0.45), BRUISE_DK, 0.3), 2)
        if y == h - 1:
            return jit(NAIL, 2)
        t = y / max(1, h - 1)
        col = ramp(SKIN_RAMP, 0.6 - 0.25 * t)
        col = mixc(col, BRUISE_DK, 0.15 + 0.5 * t * t)
        if y == 1:
            col = mixc(col, BRUISE_DK, 0.3)     # pli de la jointure
        return jit(col, 3)
    if m == 'neck':           # cou tendu : la gorge regarde le ciel
        if face == 'up':
            col = skin_px(c, face, x, y, w, h, k=0.5, extra=0.06)
            return mixc(col, ramp(SKIN_RAMP, 0.35), 0.4) if y % 2 == 1 else col   # anneaux de la trachée
        return skin_px(c, face, x, y, w, h, top=-0.05, bot=0.05)
    if m == 'nose':
        if face == 'down':
            return jit(hexc('#241e2a'), 2)
        return jit(ramp(FACE_RAMP, 0.7 if face == 'north' else 0.6), 3)

    # ------------------------------------------------ visage
    if m == 'skull':
        if face == 'down':   # palais : gencive devant, gorge noire au fond
            t = y / max(1, h - 1)
            col = mixc(GUM, VOID, 0.15 + 0.85 * t)
            if y > 0 and x in (2, 3):
                col = mixc(col, VOID, 0.3)
            return jit(col, 2)
        if face != 'north':      # sous le casque de cheveux : cuir chevelu sombre
            return jit(mixc(ramp(HAIR_RAMP, 0.35), ramp(SKIN_RAMP, 0.3), 0.25), 2)
        return face_px(c, x, y)
    if m == 'jaw':
        if face == 'up':     # plancher de la bouche : gencive, langue noire gonflée, fond noir
            t = y / max(1, h - 1)
            col = GUM if y == 0 else mixc(hexc('#47202c'), VOID, t * 0.9)
            if 1 <= y <= 3 and 1 <= x <= 4:
                col = mixc(col, hexc('#5a2f3c'), 0.5)
            return jit(col, 2)
        if face == 'north':
            row = ("TllllT", "cssssc", "csSSsc")[y][x]
            col = {'T': mixc(LIP, VOID, 0.6), 'l': LIP, 'c': ramp(FACE_RAMP, 0.36), 's': ramp(FACE_RAMP, 0.62),
                   'S': ramp(FACE_RAMP, 0.52)}[row]
            if row in 'sS':
                col = marble(col, tx, ty, 0.5)
            return jit(col, 3)
        if face == 'down':
            return jit(ramp(FACE_RAMP, 0.42), 3)
        return jit(marble(ramp(FACE_RAMP, 0.5), tx, ty, 0.6), 3)
    if m == 'throat':
        if face == 'north':
            d = abs(x - 2) / 2.5 + abs(y - 0.5)
            return jit(mixc(VOID, MOUTH, min(1.0, d * 0.7)), 2)
        return jit(mixc(MOUTH, VOID, 0.5), 2)
    if m == 'teeth_up':
        if face == 'north':
            if (x, y) in ((2, 0), (2, 1)) or (x == 4 and y == 1):
                return None             # dent manquante, dent cassée
            col = mixc(TOOTH, GUM, 0.3) if y == 0 else (TOOTH_DK if x in (0, 3) else TOOTH)
            return jit(col, 4)
        return jit(TOOTH_DK, 3)
    if m == 'teeth_lo':
        if face == 'north':
            if x == 1:
                return None
            return jit(TOOTH_DK if x == 4 else TOOTH, 4)
        return jit(TOOTH_DK, 3)
    if m == 'eye':
        if face == 'north':
            return jit((EYE_W, EYE_W, EYE_C, EYE_W)[y * 2 + x], 2)
        if face == 'south':
            return jit(hexc('#1a1620'), 2)
        return jit(mixc(EYE_W, hexc('#9a5a5c'), 0.35 if y == 0 else 0.15), 3)

    # ------------------------------------------------ casque de cheveux collés au crâne
    if m == 'helmet':
        if face == 'down':
            return None
        if face == 'north':
            if y == 0 or ((x == 0 or x == w - 1) and y <= 3):
                return jit(hair_px(c.rx + x, y, 6, 0.3, 4), 2)
            return None
        return jit(hair_px(c.rx + x, y, 6, 0.28, 4), 2)

    # ------------------------------------------------ manche
    if m == 'sleeve':
        if face in ('up', 'down'):
            return None
        if y == h - 1 and _hash(tx, 1, 61) < 0.5:
            return None
        return gown_px(c, face, x, y, w, h, cling=0.4, stain=0.2)
    raise SystemExit(f'matière inconnue {m}')


def paint_all():
    tex = Canvas(TEX, TEX)
    for p in PARTS:
        u, v = p['uv']
        for face, (fx, fy, fw, fh) in box_regions(u, v, *p['uvs']).items():
            c = Ctx(p, face, fx, fy)
            for yy in range(fh):
                for xx in range(fw):
                    col = paint(c, face, xx, yy, fw, fh)
                    if col is not None:
                        tex.set(fx + xx, fy + yy, col)
    return tex


def paint_glow(tex):
    """Seulement l'œil laiteux (vif) et quelques reflets humides (très faibles) sur les cheveux."""
    glow = Canvas(TEX, TEX)
    for p in PARTS:
        u, v = p['uv']
        regions = box_regions(u, v, *p['uvs'])
        if p['mat'] == 'eye':
            for face, (fx, fy, fw, fh) in regions.items():
                for yy in range(fh):
                    for xx in range(fw):
                        r, g, b, a = tex.get(fx + xx, fy + yy)
                        k = 1.0 if face == 'north' else 0.35
                        if a:
                            glow.set(fx + xx, fy + yy, (int(r * k), int(g * k), int(min(255, b * 1.04) * k), 255))
        elif p['mat'] in ('hair_sheet', 'hair_ground', 'helmet'):
            for face, (fx, fy, fw, fh) in regions.items():
                for yy in range(fh):
                    for xx in range(fw):
                        r, g, b, a = tex.get(fx + xx, fy + yy)
                        if a and r + g + b > 165:
                            glow.set(fx + xx, fy + yy, (int(r * 0.4), int(g * 0.45), int(b * 0.5), 255))
    return glow


# ================================================================= outils d'animation
# Même cinématique que GeckoLib (et tools/geo_preview.py) : X miroir, rotation = Z * Y(-ry) * X(-rx), degrés,
# rotation de repos du .geo.json + rotation animée. Sert à poser mains et pieds (IK à deux os), à orienter
# la tête et à faire pendre cheveux et chemise selon la gravité.
def _m(a, b):
    return [[sum(a[i][k] * b[k][j] for k in range(4)) for j in range(4)] for i in range(4)]


def _t(x, y, z):
    return [[1, 0, 0, x], [0, 1, 0, y], [0, 0, 1, z], [0, 0, 0, 1]]


def _rx(d):
    c, s = math.cos(math.radians(d)), math.sin(math.radians(d))
    return [[1, 0, 0, 0], [0, c, -s, 0], [0, s, c, 0], [0, 0, 0, 1]]


def _ry(d):
    c, s = math.cos(math.radians(d)), math.sin(math.radians(d))
    return [[c, 0, s, 0], [0, 1, 0, 0], [-s, 0, c, 0], [0, 0, 0, 1]]


def _rz(d):
    c, s = math.cos(math.radians(d)), math.sin(math.radians(d))
    return [[c, -s, 0, 0], [s, c, 0, 0], [0, 0, 1, 0], [0, 0, 0, 1]]


def geck(rx, ry, rz):
    return _m(_m(_rz(rz), _ry(-ry)), _rx(-rx))


def bone_info():
    return {name: (parent, pivot, rot or [0, 0, 0]) for name, parent, pivot, rot in BONES}


def world_mats(pose):
    info = bone_info()
    out = {}

    def mat(name):
        if name in out:
            return out[name]
        parent, p, rest = info[name]
        m = mat(parent) if parent else [[1 if i == j else 0 for j in range(4)] for i in range(4)]
        an = pose.get(name, {})
        r = an.get('rotation', [0, 0, 0])
        pos = an.get('position', [0, 0, 0])
        m = _m(m, _t(-pos[0], pos[1], pos[2]))
        m = _m(m, _t(-p[0], p[1], p[2]))
        m = _m(m, geck(rest[0] + r[0], rest[1] + r[1], rest[2] + r[2]))
        m = _m(m, _t(p[0], -p[1], -p[2]))
        out[name] = m
        return m
    for n in info:
        mat(n)
    return out


def wpoint(mats, name, p):
    m = mats[name]
    q = [m[i][0] * -p[0] + m[i][1] * p[1] + m[i][2] * p[2] + m[i][3] for i in range(3)]
    return (-q[0], q[1], q[2])


def _norm(v):
    n = math.sqrt(sum(c * c for c in v)) or 1.0
    return [c / n for c in v]


def _sub(a, b):
    return [a[i] - b[i] for i in range(3)]


def _add(a, b, k=1.0):
    return [a[i] + b[i] * k for i in range(3)]


def _dot(a, b):
    return sum(a[i] * b[i] for i in range(3))


def aim(pose, name, direction):
    """Rotation animée (X, 0, Z) qui fait pointer l'axe -Y de l'os vers `direction` (repère du modèle)."""
    parent, _, rest = bone_info()[name]
    pm = world_mats(pose)[parent]
    t = _norm([-direction[0], direction[1], direction[2]])
    tl = [sum(pm[k][i] * t[k] for k in range(3)) for i in range(3)]       # dans le repère du parent
    rx = math.degrees(math.asin(max(-1.0, min(1.0, tl[2]))))
    rz = math.degrees(math.atan2(tl[0], -tl[1]))
    return [rx - rest[0], -rest[1], rz - rest[2]]


def _near(x, t):
    return x + 360.0 * round((t - x) / 360.0)


def _decompose(pm, w, rest, ref=None):
    """Angles (repère GeckoLib) de la rotation locale ; parmi les deux solutions d'Euler équivalentes, garde la plus
    proche de `ref` (image clé précédente) ou, à défaut, de la pose de repos : pas de demi-tours parasites."""
    r = [[sum(pm[k][i] * w[k][j] for k in range(3)) for j in range(3)] for i in range(3)]
    b = math.asin(max(-1.0, min(1.0, -r[2][0])))
    c = math.atan2(r[2][1], r[2][2])
    a = math.atan2(r[1][0], r[0][0])
    tgt = ref or [0.0, 0.0, 0.0]
    best = None
    for aa, bb, cc in ((a, b, c), (a + math.pi, math.pi - b, c + math.pi)):
        v = [-math.degrees(cc) - rest[0], -math.degrees(bb) - rest[1], math.degrees(aa) - rest[2]]
        v = [_near(v[k], tgt[k]) for k in range(3)]
        cost = sum(abs(v[k] - tgt[k]) for k in range(3))
        if best is None or cost < best[0]:
            best = (cost, v)
    return best[1]


def orient_m(pose, name, wmat, ref=None):
    """Rotation animée qui donne à l'os l'orientation absolue wmat (matrice GeckoLib, repère Java)."""
    parent, _, rest = bone_info()[name]
    return _decompose(world_mats(pose)[parent], wmat, rest, ref)


def orient_axes(pose, name, minus_y, plus_z, ref=None):
    """Rotation animée qui envoie l'axe -Y local de l'os sur minus_y et son axe +Z sur plus_z (repère du modèle)."""
    yj = _norm([minus_y[0], -minus_y[1], -minus_y[2]])
    zj = [-plus_z[0], plus_z[1], plus_z[2]]
    zj = _norm(_add(zj, yj, -_dot(zj, yj)))
    xj = [yj[1] * zj[2] - yj[2] * zj[1], yj[2] * zj[0] - yj[0] * zj[2], yj[0] * zj[1] - yj[1] * zj[0]]
    return orient_m(pose, name, [[xj[i], yj[i], zj[i]] for i in range(3)], ref)


def ik2(pose, upper, lower, end, target, pole):
    """IK à deux os : place le point `end` (repère de repos du modèle) de la chaîne upper -> lower sur `target`,
    le coude/genou tourné vers `pole`. Écrit les rotations dans pose."""
    info = bone_info()
    pu, pl = info[upper][1], info[lower][1]
    l1 = math.dist(pu, pl)
    l2 = math.dist(pl, end)
    mats = world_mats(pose)
    s = wpoint(mats, upper, pu)
    d = _sub(target, s)
    dist = max(abs(l1 - l2) + 0.05, min(l1 + l2 - 0.05, math.sqrt(_dot(d, d))))
    dn = _norm(d)
    a = (l1 * l1 - l2 * l2 + dist * dist) / (2 * dist)
    h = math.sqrt(max(0.0, l1 * l1 - a * a))
    pp = _norm(_add(pole, dn, -_dot(pole, dn)))
    elbow = _add(_add(s, dn, a), pp, h)
    pose.setdefault(upper, {})['rotation'] = aim(pose, upper, _sub(elbow, s))
    tgt = _add(s, dn, dist)
    pose.setdefault(lower, {})['rotation'] = aim(pose, lower, _sub(tgt, elbow))
    return elbow


class Anim:
    def __init__(self, length, loop):
        self.length, self.loop = length, loop
        self.tracks = {}

    def key(self, bone_name, kind, t, vec, ease=None):
        tr = self.tracks.setdefault(bone_name, {}).setdefault(kind, {})
        tr[round(t, 4)] = ([float(v) for v in vec], ease)

    def keys(self, bone_name, kind, *pts):
        for p in pts:
            self.key(bone_name, kind, p[0], p[1], p[2] if len(p) > 2 else None)

    def rot(self, bone_name, *pts):
        self.keys(bone_name, 'rotation', *pts)

    def pos(self, bone_name, *pts):
        self.keys(bone_name, 'position', *pts)

    def wave(self, bone_name, base, amps, phases, periods=None, step=None, kind='rotation'):
        """base + amp * sin(2 pi t / période + phase) par axe, échantillonné (boucle sans couture)."""
        periods = periods or (self.length,) * 3
        step = step or self.length / 16
        n = int(round(self.length / step))
        for i in range(n + 1):
            t = i * step
            v = [base[k] + amps[k] * math.sin(2 * math.pi * t / periods[k] + phases[k]) for k in range(3)]
            self.key(bone_name, kind, t, v)

    def sample(self, t):
        pose = {}
        for b, kinds in self.tracks.items():
            for kind, tr in kinds.items():
                ts = sorted(tr)
                if t <= ts[0]:
                    v = tr[ts[0]][0]
                elif t >= ts[-1]:
                    v = tr[ts[-1]][0]
                else:
                    for t0, t1 in zip(ts, ts[1:]):
                        if t0 <= t <= t1:
                            f = (t - t0) / (t1 - t0)
                            v = [a + (c - a) * f for a, c in zip(tr[t0][0], tr[t1][0])]
                            break
                pose.setdefault(b, {})[kind] = list(v)
        return pose

    def export(self):
        bones = {}
        for b, kinds in self.tracks.items():
            bones[b] = {}
            for kind, tr in kinds.items():
                pts = [(t, v) if e is None else (t, v, e) for t, (v, e) in sorted(tr.items())]
                bones[b][kind] = kf(*pts)
        return {'loop': self.loop, 'animation_length': self.length, 'bones': bones}


def unwrap(seq):
    """Évite les sauts de 360° entre deux images clés successives."""
    out = [list(seq[0])]
    for v in seq[1:]:
        v = list(v)
        for k in range(3):
            while v[k] - out[-1][k] > 180:
                v[k] -= 360
            while v[k] - out[-1][k] < -180:
                v[k] += 360
        out.append(v)
    return out


def w(t, period, phase):
    return math.sin(2 * math.pi * t / period + phase)


def ease_f(f, kind):
    if kind == 'in':
        return f * f
    if kind == 'out':
        return 1 - (1 - f) ** 2
    if kind == 'inout':
        return f * f * (3 - 2 * f)
    return f


def traj(pts, t):
    """Trajectoire par points (t, valeur[, easing du segment qui arrive à ce point])."""
    for p0, p1 in zip(pts, pts[1:]):
        t0, v0, t1, v1 = p0[0], p0[1], p1[0], p1[1]
        if t0 <= t <= t1:
            f = 0.0 if t1 == t0 else (t - t0) / (t1 - t0)
            f = ease_f(f, p1[2] if len(p1) > 2 else 'lin')
            return [v0[k] + (v1[k] - v0[k]) * f for k in range(len(v0))]
    return list(pts[-1][1])


def keep(a, rows, times):
    """Écrit des rotations calculées (une par instant) en évitant les sauts de 360°."""
    for b, seq in rows.items():
        for t, v in zip(times, unwrap(seq)):
            a.key(b, 'rotation', t, v)


def put(rows, name, value):
    rows.setdefault(name, []).append(value)


def head_world(pitch=0.0, yaw=0.0, roll=0.0, base=0.0):
    """Orientation absolue de la tête renversée : visage vers l'avant (après un tangage de base), puis
    tangage / lacet / roulis dans le monde."""
    return _m(geck(base + pitch, yaw, roll), geck(0, 0, 180))


# ================================================================= animations
def bone_axis(mats, name, k, sign=1):
    """Direction (repère du modèle) de l'axe local k (0 = X, 1 = Y, 2 = Z) de l'os."""
    m = mats[name]
    return [-sign * m[0][k] * (-1 if k == 0 else 1), sign * m[1][k], sign * m[2][k]]


def _flat(v, fallback=(0, 0, 1)):
    h = [v[0], 0.0, v[2]]
    return _norm(h) if math.hypot(h[0], h[2]) > 1e-4 else list(fallback)


def _descend(horiz, drop, length, lift=0.0):
    """Direction horizontale `horiz` inclinée vers le bas pour descendre de `drop` sur `length` (bornée)."""
    vy = max(-0.25, min(0.95, drop / length)) - lift
    vy = max(-0.8, min(0.97, vy))
    hk = math.sqrt(max(0.0, 1 - vy * vy))
    return [horiz[0] * hk, -vy, horiz[2] * hk]


def lowest(pose, bone_name):
    """Hauteur du point le plus bas des cubes d'un os dans la pose (pour ne pas traverser le sol)."""
    mats = world_mats(pose)
    m = mats[bone_name]
    lo = 1e9
    for p in PARTS:
        if p['bone'] != bone_name:
            continue
        o, sz, inf = p['origin'], p['size'], p['inflate']
        cm = m
        if p['rot']:
            cp = p['pivot']
            cm = _m(_m(_m(m, _t(-cp[0], cp[1], cp[2])), geck(*p['rot'])), _t(cp[0], -cp[1], -cp[2]))
        for x in (-(o[0] + sz[0]) - inf, -o[0] + inf):
            for y in (o[1] - inf, o[1] + sz[1] + inf):
                for z in (o[2] - inf, o[2] + sz[2] + inf):
                    lo = min(lo, cm[1][0] * x + cm[1][1] * y + cm[1][2] * z + cm[1][3])
    return lo


HAIR_LEN, TIP_LEN, GROUND_C, GROUND_T = 5.05, 5.5, -0.15, 0.35


def hang_hair(rows, pose, sway=0.0, drag=0.0, lift=0.0, spread=0.0):
    """Les deux rideaux pendent selon la gravité (balancement, traînée vers l'arrière, écartement) sans jamais
    traverser le sol ; les pointes restent à plat et s'étalent par terre (ou se soulèvent si lift > 0)."""
    info = bone_info()
    mats = world_mats(pose)
    back = _flat(bone_axis(mats, 'head', 2))                     # vers l'arrière de la tête, à l'horizontale
    lat = [back[2], 0.0, -back[0]]
    center = wpoint(mats, 'hair', info['hair'][1])
    for side in ('l', 'r'):
        piv = wpoint(mats, f'hair_{side}', info[f'hair_{side}'][1])
        out = _flat(_sub(piv, center), lat)
        hang = _norm([0.18 * sway * lat[0] + 0.35 * drag * back[0] + 0.3 * spread * out[0], -1.0,
                      0.18 * sway * lat[2] + 0.35 * drag * back[2] + 0.3 * spread * out[2]])
        room = piv[1] - GROUND_C
        tilt = _flat([out[0] + 0.3 * back[0], 0, out[2] + 0.3 * back[2]], out)   # s'incline vers l'extérieur
        if -hang[1] * HAIR_LEN > room:                          # pas la place de pendre : le rideau s'incline
            hang = _descend(_flat(hang, tilt) if math.hypot(hang[0], hang[2]) > 0.2 else tilt, room, HAIR_LEN)
        ref = (rows.get(f'hair_{side}') or [None])[-1]
        pose[f'hair_{side}'] = {'rotation': orient_axes(pose, f'hair_{side}', [-hang[0], -hang[1], -hang[2]], back,
                                                        ref)}
        for _ in range(8):                                       # les coins des nappes ne s'enfoncent pas dans le sol
            lo = lowest(pose, f'hair_{side}')
            if lo >= -0.25 or -hang[1] < 0.36:                  # (au plus ~70° de la verticale)
                break
            horiz = _flat(hang, tilt) if math.hypot(hang[0], hang[2]) > 0.2 else tilt
            hang = _descend(horiz, (-hang[1] - max(0.03, (-0.25 - lo) / HAIR_LEN)) * HAIR_LEN, HAIR_LEN)
            pose[f'hair_{side}'] = {'rotation': orient_axes(pose, f'hair_{side}', [-hang[0], -hang[1], -hang[2]],
                                                            back, ref)}
        put(rows, f'hair_{side}', pose[f'hair_{side}']['rotation'])
        mats = world_mats(pose)
        tp = wpoint(mats, f'hair_{side}_tip', info[f'hair_{side}_tip'][1])
        base = _flat([-back[0] * (1 - 1.6 * drag) + out[0] * 0.9 * (1 + spread) + 0.2 * sway * lat[0], 0,
                      -back[2] * (1 - 1.6 * drag) + out[2] * 0.9 * (1 + spread) + 0.2 * sway * lat[2]], out)
        d = _descend(base, tp[1] - GROUND_T, TIP_LEN, lift)
        ref = (rows.get(f'hair_{side}_tip') or [None])[-1]
        pose[f'hair_{side}_tip'] = {'rotation': orient_axes(pose, f'hair_{side}_tip', [-d[0], -d[1], -d[2]],
                                                            [0, -1, 0], ref)}
        for _ in range(8):
            lo = lowest(pose, f'hair_{side}_tip')
            if lo >= -0.2:
                break
            d = _descend(_flat(d, base), (-d[1] - max(0.03, (-0.2 - lo) / TIP_LEN)) * TIP_LEN, TIP_LEN)
            pose[f'hair_{side}_tip'] = {'rotation': orient_axes(pose, f'hair_{side}_tip', [-d[0], -d[1], -d[2]],
                                                                [0, -1, 0], ref)}
        put(rows, f'hair_{side}_tip', pose[f'hair_{side}_tip']['rotation'])


def hang_dress(rows, pose, sway=0.0, back=0.0, flare=0.0):
    for side, sx in (('l', -1), ('r', 1)):
        d = [sx * (0.12 + 0.3 * flare) + 0.12 * sway, -1.0, 0.25 * back]
        pose[f'dress_{side}'] = {'rotation': aim(pose, f'dress_{side}', d)}
        put(rows, f'dress_{side}', pose[f'dress_{side}']['rotation'])
    pose['dress_b'] = {'rotation': aim(pose, 'dress_b', [0.12 * sway, -1.0, 0.25 + 0.4 * back + 0.2 * flare])}
    put(rows, 'dress_b', pose['dress_b']['rotation'])


def step_cycle(u, duty=0.5):
    """Phase d'un membre : appui (le contact recule de f=0 à 1) puis retour en l'air, rapide et sec.
    Renvoie (f, lift)."""
    if u < duty:
        return u / duty, 0.0
    g = (u - duty) / (1 - duty)
    g2 = min(1.0, g / 0.7)                       # le pas part d'un coup puis se fige (saccade)
    f = (1 - g2) ** 2
    return f, math.sin(math.pi * g / 0.8) if g < 0.8 else 0.0


def place_limbs(rows, pose, phases):
    """Pose les quatre membres au sol (marche en crabe) : phases = [(côté, 'arm'|'leg', (f, lift)), ...]."""
    info = bone_info()
    for s, kind, (f, lift) in phases:
        sx = SIDE_X[s]
        if kind == 'arm':
            target = [sx * WRIST[0], WRIST[1] + 3.2 * lift, lerp(-16.4, -11.8, f)]
            ik2(pose, f'{s}_arm', f'{s}_forearm', info[f'{s}_hand'][1], target,
                [sx * ARM_POLE[0], ARM_POLE[1] + 0.4 * lift, ARM_POLE[2]])
            pose[f'{s}_hand'] = {'rotation': orient_axes(pose, f'{s}_hand',
                                                         [sx * FINGERS_DIR[0], -0.02 - 0.5 * lift, FINGERS_DIR[2]],
                                                         [0, -1, 0.3 * lift], (rows.get(f'{s}_hand') or [None])[-1])}
            pose[f'{s}_fingers'] = {'rotation': [-30 * lift, 0, 0]}
            bones = (f'{s}_arm', f'{s}_forearm', f'{s}_hand', f'{s}_fingers')
        else:
            target = [sx * ANKLE[0], ANKLE[1] + 2.6 * lift, lerp(9.8, 14.4, f)]
            ik2(pose, f'{s}_leg', f'{s}_shin', info[f'{s}_foot'][1], target, [sx * LEG_POLE[0], LEG_POLE[1], LEG_POLE[2]])
            pose[f'{s}_foot'] = {'rotation': orient_axes(pose, f'{s}_foot', [0, -1, -0.5 * lift],
                                                         [sx * TOES_DIR[0], 0.3 * lift, TOES_DIR[2]],
                                                         (rows.get(f'{s}_foot') or [None])[-1])}
            bones = (f'{s}_leg', f'{s}_shin', f'{s}_foot')
        for b in bones:
            put(rows, b, pose[b]['rotation'])


# ----------------------------------------------------------------- à quatre pattes (marche en crabe)
def anim_crawl():
    """Marche en crabe très rapide et saccadée : diagonales ensemble, le corps tangue, la tête renversée se tord
    d'un côté à l'autre, les cheveux traînent par terre."""
    L = 0.6
    a = Anim(L, True)
    n = 16
    times = [L * i / n for i in range(n + 1)]
    for t in times:
        u = t / L
        a.key('root', 'position', t, [0.25 * math.sin(2 * math.pi * u), 0.55 * abs(math.sin(2 * math.pi * u)) - 0.2, 0])
        a.key('body', 'rotation', t, [2.5 * math.sin(4 * math.pi * u + 0.6), 5 * math.sin(2 * math.pi * u + 0.4),
                                      -6 * math.sin(2 * math.pi * u)])
    a.rot('neck', (0, [0, 0, 0]), (0.15, [4, 6, 0]), (0.3, [0, 0, 0]), (0.45, [4, -6, 0]), (0.6, [0, 0, 0]))
    rows = {}
    for t in times:
        pose = a.sample(t)
        u = t / L
        place_limbs(rows, pose, [(s, kind, step_cycle((u + ph) % 1.0)) for s, kind, ph in
                                 (('right', 'arm', 0.0), ('left', 'leg', 0.0), ('left', 'arm', 0.5), ('right', 'leg', 0.5))])
    keep(a, rows, times)
    # la tête renversée se tord d'un côté à l'autre, par à-coups (tenue, puis torsion brutale)
    head = []
    for t in times:
        u = t / L
        twist = 38 * max(-1.0, min(1.0, 1.8 * math.sin(2 * math.pi * u)))     # sinus écrêté : arrêts et départs secs
        head.append(orient_m(a.sample(t), 'head', head_world(pitch=-6 + 4 * math.sin(4 * math.pi * u),
                                                              yaw=0.35 * twist, roll=twist), head[-1] if head else None))
    keep(a, {'head': head}, times)
    a.rot('jaw', (0, [10, 0, 0]), (0.15, [22, 0, 4]), (0.3, [8, 0, 0]), (0.45, [24, 0, -4]), (0.6, [10, 0, 0]))
    rows = {}
    for t in times:
        pose = a.sample(t)
        u = t / L
        hang_hair(rows, pose, sway=math.sin(2 * math.pi * u + 1.0), drag=0.8)
        hang_dress(rows, pose, sway=math.sin(2 * math.pi * u + 0.5), back=0.4)
    keep(a, rows, times)
    return a


# ----------------------------------------------------------------- flotte (immergée au fond du puits)
def anim_float():
    """Immergée au fond du puits : le corps flotte au ras du fond (cheveux et chemise ondulent), les membres
    dérivent mollement, la tête renversée se tourne lentement vers le haut, les doigts s'ouvrent lentement."""
    L = 4.0
    a = Anim(L, True)
    a.wave('root', [0, 4.6, 0], [0.4, 0.8, 0.3], [1.0, 0.0, 2.0], kind='position')
    a.wave('body', [-4, 0, 0], [3, 3, 4], [0.6, 2.0, 1.3])
    a.wave('neck', [-6, 0, 0], [4, 3, 0], [0.2, 1.4, 0])
    times = [L * i / 16 for i in range(17)]
    info = bone_info()
    rows = {}
    for t in times:
        pose = a.sample(t)
        for s, ph in (('right', 0.0), ('left', 2.1)):
            sx = SIDE_X[s]
            # bras et jambes portés par l'eau : ils pendent et dérivent, sans appui
            wrist = [sx * (7.8 + 1.4 * w(t, 4, ph)), 6.6 + 1.3 * w(t, 2, ph + 0.5), -12.0 + 1.6 * w(t, 4, ph + 1.0)]
            ik2(pose, f'{s}_arm', f'{s}_forearm', info[f'{s}_hand'][1], wrist, [sx * 0.9, 0.6, 0.2])
            pose[f'{s}_hand'] = {'rotation': orient_axes(pose, f'{s}_hand',
                                                         [sx * 0.7, -0.35 + 0.3 * w(t, 4, ph - 1.2), -0.5],
                                                         [0, -0.3, 1])}
            ankle = [sx * (7.2 + 1.0 * w(t, 4, ph + 2)), 5.6 + 1.1 * w(t, 2, ph + 1.4), 11.0 + 1.2 * w(t, 4, ph + 2.6)]
            ik2(pose, f'{s}_leg', f'{s}_shin', info[f'{s}_foot'][1], ankle, [sx * 0.8, 0.85, 0.15])
            pose[f'{s}_foot'] = {'rotation': orient_axes(pose, f'{s}_foot', [0, -0.6, 0.8 + 0.2 * w(t, 4, ph)],
                                                         [sx * 0.3, -0.6, 0.6])}
            for b in (f'{s}_arm', f'{s}_forearm', f'{s}_hand', f'{s}_leg', f'{s}_shin', f'{s}_foot'):
                put(rows, b, pose[b]['rotation'])
    keep(a, rows, times)
    for s in ('right', 'left'):     # doigts : crispés, puis ils s'ouvrent lentement (et se referment)
        a.rot(f'{s}_fingers', (0, [64, 0, 0]), (1.2, [58, 0, 0], 'easeInOutSine'), (2.4, [-6, 0, 0], 'easeInOutSine'),
              (3.1, [-2, 0, 0]), (4.0, [64, 0, 0], 'easeInOutSine'))
    # la tête renversée se tourne lentement vers le haut (vers la surface), petite saccade vers 3 s
    head, htimes = [], (0.0, 1.0, 2.2, 2.9, 2.96, 3.05, 4.0)
    for t, pitch, yaw, roll in zip(htimes, (0, -14, -58, -70, -72, -68, 0), (0, 6, 4, -2, -8, 0, 0),
                                   (0, -4, 6, 4, 14, 2, 0)):
        head.append(orient_m(a.sample(t), 'head', head_world(pitch, yaw, roll), head[-1] if head else None))
    for t, v in zip(htimes, unwrap(head)):
        a.key('head', 'rotation', t, v, None if t in (2.96, 3.05) else 'easeInOutSine')
    a.rot('jaw', (0, [-4, 0, 0]), (1.4, [6, 0, 2], 'easeInOutSine'), (2.96, [18, 0, 4]), (3.1, [2, 0, 0]),
          (4.0, [-4, 0, 0], 'easeInOutSine'))
    # cheveux et chemise portés par l'eau : ils dérivent vers l'avant comme des algues, les pointes en retard
    rows = {}
    for t in times:
        pose = a.sample(t)
        for side, sg, ph in (('l', 1, 0.0), ('r', -1, 1.3)):
            out = [0.3 * w(t, 4, ph) - 0.3 * sg, -0.3 + 0.3 * w(t, 2, ph), -0.8]       # direction depuis le crâne
            pose[f'hair_{side}'] = {'rotation': aim(pose, f'hair_{side}', [-out[0], -out[1], -out[2]])}
            put(rows, f'hair_{side}', pose[f'hair_{side}']['rotation'])
            tip = [-0.45 * sg + 0.3 * w(t, 4, ph - 1), 0.15 + 0.35 * w(t, 2, ph - 1.2), -0.85]
            pose[f'hair_{side}_tip'] = {'rotation': orient_axes(pose, f'hair_{side}_tip', [-tip[0], -tip[1], -tip[2]],
                                                                [0, -1, 0])}
            put(rows, f'hair_{side}_tip', pose[f'hair_{side}_tip']['rotation'])
        for side, sx, ph in (('l', -1, 0.0), ('r', 1, 1.1)):
            d = [sx * (0.45 + 0.2 * w(t, 2, ph)), -0.8 + 0.3 * w(t, 4, ph), 0.25 * w(t, 2, ph + 0.7)]
            pose[f'dress_{side}'] = {'rotation': aim(pose, f'dress_{side}', d)}
            put(rows, f'dress_{side}', pose[f'dress_{side}']['rotation'])
        pose['dress_b'] = {'rotation': aim(pose, 'dress_b', [0.2 * w(t, 4, 2), -0.7, 0.6 + 0.3 * w(t, 2, 1.5)])}
        put(rows, 'dress_b', pose['dress_b']['rotation'])
    keep(a, rows, times)
    return a


# ----------------------------------------------------------------- escalade de la paroi du puits
WALL_Z = -2.0
CLIMB_ROOT = (0, 15.5, -4.0)


def anim_climb():
    """Elle remonte la paroi : le corps se redresse presque à la verticale (racine pivotée de 80°, tête en haut,
    dos vers la paroi située devant elle, en -Z), mains et pieds grimpent en alternance comme une araignée,
    la tête renversée regarde vers le haut."""
    L = 0.8
    a = Anim(L, True)
    a.rot('root', (0, [-80, 0, 0]), (L, [-80, 0, 0]))
    cy, cz = CLIMB_ROOT[1], CLIMB_ROOT[2]
    a.pos('root', (0, [0, cy, cz]), (0.08, [0, cy + 0.8, cz], 'easeOutQuad'), (0.4, [0, cy, cz], 'easeInOutSine'),
          (0.48, [0, cy + 0.8, cz], 'easeOutQuad'), (0.8, [0, cy, cz], 'easeInOutSine'))
    a.rot('body', (0, [0, 4, -5]), (0.08, [2, 3, -6]), (0.4, [0, -4, 5], 'easeInOutSine'), (0.48, [2, -3, 6]),
          (0.8, [0, 4, -5], 'easeInOutSine'))
    info = bone_info()
    n = 16
    times = sorted({round(L * i / n, 4) for i in range(n + 1)} | {0.06, 0.46})
    rows = {}
    for t in times:
        pose = a.sample(t)
        u = t / L
        for s, kind, ph in (('right', 'arm', 0.0), ('left', 'leg', 0.0), ('left', 'arm', 0.5), ('right', 'leg', 0.5)):
            sx = SIDE_X[s]
            f, lift = step_cycle((u + ph) % 1.0, duty=0.55)
            if kind == 'arm':
                target = [sx * 5.6, lerp(33.5, 27.5, f), WALL_Z + 2.2 * lift]
                ik2(pose, f'{s}_arm', f'{s}_forearm', info[f'{s}_hand'][1], target, [sx, 0.1, 0.6])
                pose[f'{s}_hand'] = {'rotation': orient_axes(pose, f'{s}_hand', [sx * 0.35, 1.0, -0.2 + 0.6 * lift],
                                                             [0, 0.15, -1])}
                pose[f'{s}_fingers'] = {'rotation': [-30 * lift, 0, 0]}
                bones = (f'{s}_arm', f'{s}_forearm', f'{s}_hand', f'{s}_fingers')
            else:
                target = [sx * 6.0, lerp(10.0, 4.0, f), WALL_Z + 0.4 + 2.0 * lift]
                ik2(pose, f'{s}_leg', f'{s}_shin', info[f'{s}_foot'][1], target, [sx, 0.2, 0.8])
                pose[f'{s}_foot'] = {'rotation': orient_axes(pose, f'{s}_foot', [0, 0.1, -1], [sx * 0.2, -1, 0])}
                bones = (f'{s}_leg', f'{s}_shin', f'{s}_foot')
            for b in bones:
                put(rows, b, pose[b]['rotation'])
    keep(a, rows, times)
    # tête renversée qui regarde vers le haut, avec des à-coups
    head = []
    htimes = (0, 0.1, 0.16, 0.4, 0.5, 0.56, 0.8)
    for t, pitch, yaw, roll in zip(htimes, (-22, -26, -20, -22, -26, -20, -22), (0, 8, 4, 0, -8, -4, 0),
                                   (0, 10, 4, 0, -10, -4, 0)):
        head.append(orient_m(a.sample(t), 'head', head_world(pitch, yaw, roll, base=-80),
                             head[-1] if head else None))
    keep(a, {'head': head}, htimes)
    a.rot('jaw', (0, [16, 0, 0]), (0.1, [28, 0, 3]), (0.2, [14, 0, 0]), (0.5, [28, 0, -3]), (0.6, [14, 0, 0]),
          (0.8, [16, 0, 0]))
    rows = {}
    for t in times:
        pose = a.sample(t)
        jolt = 0.3 * math.sin(2 * math.pi * t / 0.4)
        hang_hair(rows, pose, sway=jolt, drag=0.3, lift=0.9)
        hang_dress(rows, pose, sway=jolt, back=0.6)
    keep(a, rows, times)
    return a


# ----------------------------------------------------------------- révélation
def anim_reveal():
    """La tête renversée, d'abord tournée de l'autre côté, pivote d'un coup de 180° comme un hibou pour vous fixer ;
    les cheveux s'écartent, la mâchoire (en haut) tombe et se décroche. Garde la dernière pose."""
    L = 1.2
    a = Anim(L, 'hold_on_last_frame')
    a.rot('head', (0, [0, 180, 0]), (0.3, [0, 180, 0]), (0.36, [5, 172, 6]), (0.44, [0, 180, 0]),
          (0.52, [0, 182, -2]), (0.62, [-4, -16, -10]), (0.7, [0, 7, 3]), (0.78, [0, -3, 8]),
          (0.9, [0, 0, 8]), (1.2, [0, 0, 9]))
    a.rot('neck', (0, [0, 0, 0]), (0.52, [-4, 0, 0]), (0.62, [6, 0, 0]), (0.75, [2, 0, 0]), (1.2, [3, 0, 0]))
    a.rot('body', (0, [0, 0, 0]), (0.5, [2, 0, 0]), (0.62, [-5, 0, 0]), (0.8, [-3, 0, 0]), (1.2, [-3, 0, 0]))
    a.rot('jaw', (0, [0, 0, 0]), (0.78, [0, 0, 0]), (0.84, [18, 0, 2]), (0.9, [14, 0, 2]), (0.98, [66, 0, 6]),
          (1.06, [58, 0, 7], 'easeOutSine'), (1.2, [62, 0, 7]))
    a.pos('jaw', (0, [0, 0, 0]), (0.9, [0, 0, 0]), (1.0, [0, -1.0, 0.4]), (1.2, [0, -0.9, 0.4]))
    # les cheveux : pendent, giclent vers l'extérieur pendant la rotation, puis restent écartés
    spin = ((0.0, (0.0, 0.0)), (0.3, (0.0, 0.0)), (0.52, (0.1, 0.0)), (0.6, (1.6, 0.9)), (0.68, (1.3, -0.6)),
            (0.8, (0.9, 0.3)), (0.95, (1.05, 0.0)), (1.2, (1.0, 0.0)))
    htimes = [0.0, 0.3, 0.36, 0.4, 0.44] + [round(0.5 + 0.02 * i, 2) for i in range(12)] + [0.8, 0.95, 1.2]
    rows = {}
    for t in htimes:
        k, swing = traj(spin, t)
        hang_hair(rows, a.sample(t), sway=swing, spread=k, lift=0.4 * k)
    keep(a, rows, htimes)
    rows = {}
    btimes = (0.0, 0.5, 0.56, 0.62, 0.7, 0.8, 1.2)
    for t in btimes:
        place_limbs(rows, a.sample(t), [(sd, kind, (0.5, 0.0)) for sd in ('right', 'left') for kind in ('arm', 'leg')])
    rows = {b: v for b, v in rows.items() if not b.endswith('_fingers')}
    keep(a, rows, btimes)
    for s in ('right', 'left'):
        a.rot(f'{s}_fingers', (0, [0, 0, 0]), (0.36, [0, 0, 0]), (0.4, [-22, 0, 0]), (0.48, [0, 0, 0]),
              (0.6, [0, 0, 0]), (0.66, [-34, 0, 0]), (1.2, [-28, 0, 0]))
    return a


# ----------------------------------------------------------------- bond
def anim_lunge():
    """Elle se projette en avant : appel (le corps s'écrase), puis le torse se soulève, bras tendus vers l'avant,
    doigts écartés, bouche grande ouverte, cheveux et chemise qui fouettent derrière. Garde la dernière pose."""
    L = 0.5
    a = Anim(L, 'hold_on_last_frame')
    a.pos('root', (0, [0, 0, 0]), (0.12, [0, -0.8, 0.8], 'easeOutSine'), (0.28, [0, 2.6, -5.0], 'easeInQuad'),
          (0.4, [0, 3.0, -6.0], 'easeOutSine'), (0.5, [0, 2.8, -6.0]))
    a.rot('body', (0, [0, 0, 0]), (0.12, [3, 0, 0], 'easeOutSine'), (0.28, [-30, 0, 0], 'easeInQuad'),
          (0.4, [-36, 0, 0], 'easeOutSine'), (0.5, [-34, 0, 0]))
    a.rot('neck', (0, [0, 0, 0]), (0.12, [8, 0, 0]), (0.28, [-14, 0, 0]), (0.5, [-12, 0, 0]))
    info = bone_info()
    times = (0.0, 0.04, 0.08, 0.12, 0.16, 0.2, 0.24, 0.28, 0.32, 0.36, 0.44, 0.5)
    rows = {}
    for t in times:
        pose = a.sample(t)
        k = traj(((0.0, (0.0,)), (0.12, (0.0,)), (0.28, (0.8,), 'in'), (0.4, (1.0,), 'out'), (0.5, (1.0,))), t)[0]
        crouch = traj(((0.0, (0.0,)), (0.12, (1.0,), 'out'), (0.22, (0.0,)), (0.5, (0.0,))), t)[0]
        for s in ('right', 'left'):
            sx = SIDE_X[s]
            # bras : du sol vers l'avant, tendus, un peu écartés et relevés
            rest_w = [sx * WRIST[0], WRIST[1], WRIST[2] + 0.6 * crouch]
            reach = [sx * 6.5, 19.0, -27.0]
            target = [lerp(rest_w[i], reach[i], k) for i in range(3)]
            ik2(pose, f'{s}_arm', f'{s}_forearm', info[f'{s}_hand'][1], target,
                [sx * ARM_POLE[0], ARM_POLE[1] + 0.8 * crouch, ARM_POLE[2]])
            fd = [lerp(sx * FINGERS_DIR[0], sx * 0.5, k), lerp(FINGERS_DIR[1], 0.75, k), lerp(FINGERS_DIR[2], -0.45, k)]
            pose[f'{s}_hand'] = {'rotation': orient_axes(pose, f'{s}_hand', fd, [0, lerp(-1, -0.3, k), lerp(0, -1, k)])}
            pose[f'{s}_fingers'] = {'rotation': [lerp(0, -26, k), 0, 0]}
            # jambes : les pieds poussent puis décollent et traînent derrière
            ankle = [sx * ANKLE[0], ANKLE[1] + 1.5 * k, ANKLE[2] + 4.5 * k]
            ik2(pose, f'{s}_leg', f'{s}_shin', info[f'{s}_foot'][1], ankle, [sx * LEG_POLE[0], LEG_POLE[1], LEG_POLE[2]])
            pose[f'{s}_foot'] = {'rotation': orient_axes(pose, f'{s}_foot', [0, -1, -1.2 * k], [sx * 0.3, 0.8 * k, 1])}
            for b in (f'{s}_arm', f'{s}_forearm', f'{s}_hand', f'{s}_fingers', f'{s}_leg', f'{s}_shin', f'{s}_foot'):
                put(rows, b, pose[b]['rotation'])
        # tête : face à la cible, bouche grande ouverte
        pose['head'] = {'rotation': orient_m(pose, 'head', head_world(pitch=-6 * k, roll=6 * k),
                                             (rows.get('head') or [None])[-1])}
        put(rows, 'head', pose['head']['rotation'])
        hang_hair(rows, pose, drag=1.4 * k, lift=0.6 * k, spread=0.3 * k)
        hang_dress(rows, pose, back=1.6 * k, flare=0.6 * k)
    keep(a, rows, times)
    a.rot('jaw', (0, [0, 0, 0]), (0.14, [8, 0, 0]), (0.28, [58, 0, 4]), (0.36, [76, 0, 8], 'easeOutSine'),
          (0.5, [72, 0, 7]))
    a.pos('jaw', (0, [0, 0, 0]), (0.28, [0, -0.4, 0]), (0.36, [0, -1.1, 0.4]), (0.5, [0, -1.0, 0.4]))
    return a


def animations():
    return {
        'animation.noyee.float': anim_float().export(),
        'animation.noyee.climb': anim_climb().export(),
        'animation.noyee.crawl': anim_crawl().export(),
        'animation.noyee.reveal': anim_reveal().export(),
        'animation.noyee.lunge': anim_lunge().export(),
    }


def main():
    build_model()
    solve_rest()
    allocate()
    write(NAME, build_geo(), animations())
    tex = paint_all()
    tex.save(texture_path(NAME))
    paint_glow(tex).save(texture_path(NAME + '_glow'))
    print(f'noyee OK : {len(PARTS)} cubes, {len(BONES)} os')


if __name__ == '__main__':
    main()
