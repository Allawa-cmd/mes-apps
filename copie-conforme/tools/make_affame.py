"""Génère le modèle GeckoLib de l'Affamé (geometry.affame) : une bête à quatre pattes sans poils, de la taille d'un
gros loup (1,2 bloc au garrot, 2,4 blocs du museau à la croupe). Dos voûté et osseux (vertèbres, côtes, omoplates et
hanches qui saillent), peau rose-gris maladive tachée de sombre, pattes avant longues terminées par des mains
humaines griffues, pattes arrière de chien aux jarrets inversés, queue nue et maigre. Au bout d'un cou épais, un
visage humain presque normal (nez, oreilles, yeux écarquillés aux iris jaunâtres) dont la mâchoire se décroche
jusqu'au sol en montrant des dents jaunes et une gorge noire.

Écrit la géométrie, les animations (idle, run, grab, throw) et les textures 128x128 : affame.png et affame_glow.png
(transparente sauf les iris, qui renvoient la lumière comme des yeux de bête).

Usage : python tools/make_affame.py
Aperçu : python tools/geo_preview.py affame --anim animation.affame.grab --times 0,0.6,1.5,2.5
"""
import math
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

from geo_kit import bone, geometry, kf, texture_path, write  # noqa: E402
from pixels import Canvas  # noqa: E402

NAME = 'affame'
TEX = 128


# ================================================================ cubes
class Part:
    """Un cube : os, coin min, taille (pixels), matière (peintre), rotation de cube éventuelle, infos de peinture."""

    def __init__(self, bone_name, origin, size, mat, rot=None, pivot=None, info=None):
        self.bone = bone_name
        self.origin = [round(v, 4) for v in origin]
        self.size = [round(v, 4) for v in size]
        self.mat = mat
        self.rot = [round(v, 3) for v in rot] if rot else None
        self.pivot = [round(v, 4) for v in pivot] if pivot else None
        self.info = info or {}
        self.u = self.v = None

    def slots(self):
        w, h, d = self.size
        return ceil1(w), ceil1(h), ceil1(d)

    def footprint(self):
        W, H, D = self.slots()
        return 2 * D + 2 * W, D + H


PARTS = []


def ceil1(x):
    return max(1, int(math.ceil(x - 1e-6)))


def add(bone_name, origin, size, mat, rot=None, pivot=None, **info):
    p = Part(bone_name, origin, size, mat, rot, pivot, info)
    PARTS.append(p)
    return p


def mirror_x(p):
    return (-p[0], p[1], p[2])


def add_pair(bone_r, bone_l, origin, size, mat, rot=None, pivot=None, **info):
    """Cube du côté droit (x négatif) tel quel, puis son miroir à gauche."""
    add(bone_r, origin, size, mat, rot, pivot, side='r', **info)
    mo = (-(origin[0] + size[0]), origin[1], origin[2])
    mr = (rot[0], -rot[1], -rot[2]) if rot else None
    add(bone_l, mo, size, mat, mr, mirror_x(pivot) if pivot else None, side='l', **info)


def seg_pair(bone_r, bone_l, top, bot, w, d, mat, ext_top=0.0, ext_bot=0.0, **info):
    """Segment de membre (côté droit + miroir) : un pavé posé le long de top -> bot dans le plan YZ, tourné autour
    de top (rotation X > 0 : le bas part vers l'arrière). Les os enfants pivotent exactement en bot."""
    x, ty, tz = top
    dy, dz = bot[1] - ty, bot[2] - tz
    length = math.hypot(dy, dz)
    ang = math.degrees(math.atan2(dz, -dy))
    add_pair(bone_r, bone_l, (x - w / 2, ty - length - ext_bot, tz - d / 2), (w, length + ext_top + ext_bot, d), mat,
             rot=(ang, 0, 0), pivot=top, seg_len=length, **info)


def seg3d_pair(bone_r, bone_l, top, bot, w, d, mat, ext_top=0.0, ext_bot=0.0, **info):
    """Comme seg_pair mais dans n'importe quelle direction : rotation X puis Z (convention GeckoLib), le pavé
    dessiné vers le bas depuis top finit exactement sur bot."""
    dx, dy, dz = bot[0] - top[0], bot[1] - top[1], bot[2] - top[2]
    length = math.sqrt(dx * dx + dy * dy + dz * dz)
    rx = math.degrees(math.asin(dz / length))
    rz = math.degrees(math.atan2(-dx / length, -dy / length))
    x, ty, tz = top
    add_pair(bone_r, bone_l, (x - w / 2, ty - length - ext_bot, tz - d / 2), (w, length + ext_top + ext_bot, d), mat,
             rot=(rx, 0, rz), pivot=top, seg_len=length, **info)


# ---------------------------------------------------------------- articulations (côté droit = x négatif, devant = -Z)
B_BODY = (0, 15.0, 9.5)      # hanches : le corps pivote ici, il se cabre autour des pattes arrière
B_CHEST = (0, 16.8, 0.0)     # jonction reins / cage thoracique : le dos se plie et se détend ici
B_RIBS = (0, 18.0, -5.0)
B_NECK = (0, 15.4, -9.8)
B_HEAD = (0, 13.6, -16.2)
B_EYES = (0, 16.3, -23.9)
B_JAW = (0, 11.5, -18.0)     # arrière de la mâchoire
SHOULDER = (-3.9, 14.6, -7.4)
ELBOW = (-8.6, 9.4, -2.8)       # coudes écartés et rejetés en arrière, comme une araignée
WRIST = (-5.8, 1.6, -7.8)
HIP = (-2.7, 15.0, 9.5)
STIFLE = (-2.7, 9.4, 7.0)
HOCK = (-2.7, 4.6, 10.6)
PAW = (-2.7, 0.9, 9.6)
TAIL0 = (0, 16.6, 14.0)
TAIL_LEN, TAIL_DROOP = 7.1, 35.0
TAIL1 = (0, round(TAIL0[1] - (TAIL_LEN - 0.5) * math.sin(math.radians(TAIL_DROOP)), 3),
         round(TAIL0[2] + (TAIL_LEN - 0.5) * math.cos(math.radians(TAIL_DROOP)), 3))

BONES = [
    ('root', None, (0, 0, 0)),
    ('body', 'root', B_BODY),
    ('chest', 'body', B_CHEST),
    ('ribs', 'chest', B_RIBS),
    ('neck', 'chest', B_NECK),
    ('head', 'neck', B_HEAD),
    ('eyes', 'head', B_EYES),
    ('jaw', 'head', B_JAW),
    ('front_right_leg', 'chest', SHOULDER),
    ('front_right_forearm', 'front_right_leg', ELBOW),
    ('front_right_hand', 'front_right_forearm', WRIST),
    ('front_left_leg', 'chest', mirror_x(SHOULDER)),
    ('front_left_forearm', 'front_left_leg', mirror_x(ELBOW)),
    ('front_left_hand', 'front_left_forearm', mirror_x(WRIST)),
    ('back_right_thigh', 'body', HIP),
    ('back_right_shin', 'back_right_thigh', STIFLE),
    ('back_right_foot', 'back_right_shin', HOCK),
    ('back_left_thigh', 'body', mirror_x(HIP)),
    ('back_left_shin', 'back_left_thigh', mirror_x(STIFLE)),
    ('back_left_foot', 'back_left_shin', mirror_x(HOCK)),
    ('tail', 'body', TAIL0),
    ('tail_tip', 'tail', TAIL1),
]

FR = ('front_right_leg', 'front_left_leg')
FF = ('front_right_forearm', 'front_left_forearm')
FH = ('front_right_hand', 'front_left_hand')


def build_parts():
    # ---------------------------------------------------------- arrière du corps : reins hauts (dos voûté), bassin
    # incliné vers la queue (crêtes iliaques peintes), vertèbres qui saillent
    add('body', (-2.4, 14.0, -0.6), (4.8, 5.8, 7.4), 'loins')
    add('body', (-3.0, 13.0, 5.8), (6.0, 5.4, 9.0), 'pelvis', rot=(-10, 0, 0), pivot=B_BODY)
    for z, y in ((1.0, 19.55), (5.2, 19.4)):
        add('body', (-0.6, y, z), (1.2, 0.95, 1.6), 'bony', spine=True)
    # ---------------------------------------------------------- cage thoracique (os « ribs », elle se soulève) :
    # poitrine profonde, arrière qui remonte vers le ventre creux, cinq côtes en relief inclinées vers l'arrière
    add('ribs', (-3.6, 9.6, -10.6), (7.2, 8.8, 7.6), 'ribcore', rot=(6, 0, 0), pivot=B_RIBS)
    add('ribs', (-3.3, 11.8, -3.4), (6.6, 6.6, 3.9), 'ribcore', rot=(6, 0, 0), pivot=B_RIBS)
    for k, (z, h) in enumerate(((-9.2, 8.9), (-6.6, 8.5), (-4.0, 7.6), (-1.4, 6.2))):
        w = 7.9 - 0.2 * k
        add('ribs', (-w / 2, 18.25 - h, z), (w, h, 0.7), 'rib', rot=(14, 0, 0), pivot=(0, 18.25, z + 0.35))
    # omoplates qui pointent au-dessus du dos, vertèbres du garrot
    add_pair('chest', 'chest', (-4.35, 13.6, -9.9), (1.05, 6.4, 4.2), 'scapula', rot=(-22, 0, 0),
             pivot=(-3.825, 13.6, -7.8))
    for z in (-7.4, -3.2):
        add('chest', (-0.6, 18.25, z), (1.2, 1.0, 1.6), 'bony', spine=True)
    # ---------------------------------------------------------- cou épais, qui tombe vers une tête basse
    add('neck', (-2.5, 12.4, -16.6), (5.0, 5.4, 7.2), 'neck', rot=(14, 0, 0), pivot=B_NECK)
    # ---------------------------------------------------------- tête humaine chauve : crâne, front, arête du nez,
    # tempes, joues + lèvre du haut, nez, yeux écarquillés (globe, iris, pupille), oreilles décollées
    add('head', (-4.0, 12.6, -23.0), (8.0, 7.6, 7.6), 'skull')
    add('head', (-3.4, 20.2, -22.3), (6.8, 0.9, 6.4), 'skull', cap=True)
    add('head', (-4.0, 17.0, -23.8), (8.0, 2.8, 0.8), 'forehead')
    add('head', (-0.9, 15.6, -23.8), (1.8, 1.4, 0.8), 'facefill')
    add_pair('head', 'head', (-4.0, 15.6, -23.8), (1.0, 1.4, 0.8), 'facefill')
    add('head', (-4.0, 12.6, -23.8), (8.0, 3.0, 0.8), 'cheek')
    add('head', (-0.5, 15.2, -24.3), (1.0, 1.7, 0.5), 'nose', bridge=True)
    add('head', (-0.8, 13.6, -24.8), (1.6, 1.9, 1.0), 'nose')
    add_pair('head', 'head', (-3.0, 15.55, -23.95), (2.1, 1.5, 0.7), 'eyeball')
    add_pair('head', 'head', (-2.43, 15.82, -24.06), (0.96, 0.96, 0.11), 'iris')
    add_pair('head', 'head', (-2.13, 16.1, -24.12), (0.36, 0.4, 0.07), 'pupil')
    add_pair('head', 'head', (-4.3, 14.3, -24.1), (1.4, 1.0, 2.6), 'cheekbone')
    add_pair('head', 'head', (-4.5, 14.3, -19.6), (0.55, 2.6, 1.9), 'ear', rot=(0, -16, 0), pivot=(-4.0, 15.6, -19.6))
    # Gueule, cachée quand elle est fermée : dents du haut sous le palais, gorge noire au fond, parois de chair.
    for x, ln in ((-2.5, 1.0), (-1.45, 1.3), (-0.4, 1.15), (0.65, 1.25), (1.7, 0.95)):
        add('head', (x, 12.7 - ln, -23.0), (0.8, ln, 0.5), 'tooth', up=True)
    add('head', (-2.2, 10.8, -19.4), (4.4, 1.7, 0.8), 'throat')
    add_pair('head', 'head', (-2.45, 10.75, -22.9), (0.5, 1.75, 3.8), 'flesh')
    # filets de bave qui pendent du palais (cachés dans la mâchoire fermée, ils apparaissent quand elle tombe)
    add('head', (-1.15, 10.7, -22.3), (0.28, 2.0, 0.28), 'saliva')
    add('head', (1.25, 11.1, -21.6), (0.25, 1.6, 0.25), 'saliva')
    # ---------------------------------------------------------- mâchoire humaine : corps, menton, dents, langue
    add('jaw', (-2.9, 10.4, -23.7), (5.8, 2.2, 5.8), 'jaw')
    add('jaw', (-1.7, 9.9, -24.0), (3.4, 1.5, 2.6), 'chin')
    for x, ht in ((-2.3, 0.75), (-1.3, 0.95), (-0.35, 0.8), (0.6, 0.95), (1.55, 0.75)):
        add('jaw', (x, 12.5, -23.35), (0.75, ht, 0.5), 'tooth', up=False)
    add('jaw', (-1.1, 12.55, -22.6), (2.2, 0.45, 3.6), 'tongue')
    # ---------------------------------------------------------- pattes avant : bras humains, coude vers l'arrière,
    # main posée à plat (paume au sol), quatre doigts aux griffes qui mordent le sol, pouce en dedans
    seg3d_pair(FR[0], FR[1], SHOULDER, ELBOW, 1.9, 2.0, 'arm', ext_top=0.8, ext_bot=0.4)
    add_pair(FF[0], FF[1], (ELBOW[0] - 1.0, ELBOW[1] - 0.9, ELBOW[2] - 0.6), (1.9, 1.9, 2.0), 'bony')
    seg3d_pair(FF[0], FF[1], ELBOW, WRIST, 1.5, 1.6, 'arm', ext_top=0.4, ext_bot=0.3, fore=True)
    hx, hz = WRIST[0], WRIST[2] + 0.4                               # paume : du poignet vers l'avant
    add_pair(FH[0], FH[1], (hx - 1.4, 0.0, hz - 3.4), (2.8, 1.1, 3.4), 'palm')
    fz = hz - 3.4
    for dx, ln in ((-1.25, 1.7), (-0.55, 2.2), (0.15, 2.5), (0.85, 2.3)):
        x = hx + dx
        add_pair(FH[0], FH[1], (x, 0.2, fz - ln), (0.6, 0.6, ln), 'finger')
        add_pair(FH[0], FH[1], (x + 0.08, 0.4, fz - ln - 1.35), (0.44, 0.4, 1.4), 'claw',
                 rot=(22, 0, 0), pivot=(x + 0.3, 0.8, fz - ln))
    add_pair(FH[0], FH[1], (hx + 1.2, 0.15, hz - 3.0), (0.65, 0.6, 1.7), 'finger', rot=(0, -28, 0),
             pivot=(hx + 1.5, 0.45, hz - 1.3))
    # ---------------------------------------------------------- pattes arrière de chien : cuisse vers l'avant,
    # jambe vers l'arrière, jarret pointu (l'articulation « inversée »), métatarse et patte posée sur les doigts
    seg_pair('back_right_thigh', 'back_left_thigh', HIP, STIFLE, 2.4, 3.0, 'thigh', ext_top=1.0, ext_bot=0.4)
    seg_pair('back_right_shin', 'back_left_shin', STIFLE, HOCK, 1.5, 1.6, 'shin', ext_top=0.4, ext_bot=0.3)
    add_pair('back_right_foot', 'back_left_foot', (-3.4, 3.9, 10.4), (1.4, 1.4, 1.5), 'bony')
    seg_pair('back_right_foot', 'back_left_foot', HOCK, PAW, 1.2, 1.2, 'meta', ext_top=0.3, ext_bot=0.5)
    add_pair('back_right_foot', 'back_left_foot', (-3.7, 0.0, 7.6), (2.0, 1.15, 2.8), 'paw')
    # ---------------------------------------------------------- queue nue, en deux segments qui pendent
    add('tail', (-0.55, TAIL0[1] - 0.55, TAIL0[2] - 0.3), (1.1, 1.1, TAIL_LEN), 'tail', rot=(-TAIL_DROOP, 0, 0),
        pivot=TAIL0)
    add('tail_tip', (-0.4, TAIL1[1] - 0.4, TAIL1[2] - 0.2), (0.8, 0.8, 6.2), 'tail', rot=(-62, 0, 0), pivot=TAIL1,
        tip=True)


# ================================================================ UV : une zone par cube, faces calées sur les texels
def pack():
    order = sorted(range(len(PARTS)), key=lambda i: (-PARTS[i].footprint()[1], -PARTS[i].footprint()[0], i))
    x = y = row_h = 0
    for i in order:
        p = PARTS[i]
        fw, fh = p.footprint()
        if x + fw > TEX:
            x, y, row_h = 0, y + row_h, 0
        p.u, p.v = x, y
        x += fw
        row_h = max(row_h, fh)
    if y + row_h > TEX:
        raise SystemExit(f'texture trop petite ({y + row_h} > {TEX})')


def face_slots(p):
    W, H, D = p.slots()
    u, v = p.u, p.v
    return {
        'east': (u, v + D, D, H), 'north': (u + D, v + D, W, H), 'west': (u + D + W, v + D, D, H),
        'south': (u + 2 * D + W, v + D, W, H), 'up': (u + D, v, W, D), 'down': (u + D + W, v, W, D),
    }


def uv_faces(p):
    """UV par face (1 texel par pixel) : même topologie que la « box UV », mais chaque face commence sur un texel."""
    w, h, d = p.size
    W, H, D = p.slots()
    u, v = p.u, p.v
    return {
        'north': {'uv': [u + D, v + D], 'uv_size': [w, h]},
        'east': {'uv': [u, v + D], 'uv_size': [d, h]},
        'south': {'uv': [u + 2 * D + W, v + D], 'uv_size': [w, h]},
        'west': {'uv': [u + D + W, v + D], 'uv_size': [d, h]},
        'up': {'uv': [round(u + D + w, 4), round(v + d, 4)], 'uv_size': [-w, -d]},
        'down': {'uv': [round(u + D + W + w, 4), v], 'uv_size': [-w, d]},
    }


def build_geometry():
    bones = []
    for name, parent, pivot in BONES:
        cubes = []
        for p in PARTS:
            if p.bone != name:
                continue
            c = {'origin': p.origin, 'size': p.size, 'uv': uv_faces(p)}
            if p.rot:
                c['rotation'] = p.rot
                c['pivot'] = p.pivot
            cubes.append(c)
        bones.append(bone(name, [round(v, 4) for v in pivot], parent, cubes or None))
    return geometry('geometry.affame', TEX, TEX, bones, visible=(4, 3.5, 1.5))


# ================================================================ peinture
def H(s):
    s = s.lstrip('#')
    return (int(s[0:2], 16), int(s[2:4], 16), int(s[4:6], 16))


SKIN_PALE = H('e4c7bc')
SKIN_HI = H('d2b0a5')
SKIN = H('ba978d')
SKIN_MID = H('a17f78')
SKIN_SH = H('7d5f5c')
SKIN_DEEP = H('4b3637')
SKIN_COLD = H('9b8f93')
BLOTCH = H('604544')
BLOTCH_DK = H('402c2d')
BRUISE = H('6d4b5b')
VEIN = H('6f5878')
SORE_HI = H('a8433c')
SORE = H('77231f')
SORE_DK = H('3a100e')
BONE_SKIN = H('ecd6cb')
DIRT = H('4f4139')
FLESH_HI = H('a8474a')
FLESH = H('7c2a30')
FLESH_DK = H('4a1419')
VOID = H('060304')
GUM = H('8c4a52')
LIP = H('8f6369')
LIP_DK = H('5e3c44')
TOOTH_HI = H('e6d384')
TOOTH = H('cdb25a')
TOOTH_OLD = H('9b7f37')
TOOTH_ROOT = H('6a5228')
SCLERA = H('e7e0cd')
SCLERA_RED = H('c4685f')
IRIS = H('d9bd3c')
IRIS_DK = H('8c711e')
PUPIL = H('080505')
CLAW_HI = H('6e5d3d')
CLAW = H('2d241a')
CLAW_TIP = H('100c09')
IRIS_GLOW = (226, 196, 70)

SIDES = ('north', 'south', 'east', 'west')


def lerp(a, b, t):
    t = 0.0 if t < 0 else (1.0 if t > 1 else t)
    return (a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, a[2] + (b[2] - a[2]) * t)


def mul(c, f):
    return (c[0] * f, c[1] * f, c[2] * f)


def smooth(e0, e1, x):
    if e0 == e1:
        return 1.0 if x >= e1 else 0.0
    t = (x - e0) / (e1 - e0)
    t = 0.0 if t < 0 else (1.0 if t > 1 else t)
    return t * t * (3 - 2 * t)


def _hash(ix, iy, iz, seed):
    n = (ix * 73856093) ^ (iy * 19349663) ^ (iz * 83492791) ^ (seed * 974634121)
    n &= 0xFFFFFFFF
    n = ((n ^ (n >> 15)) * 2246822519) & 0xFFFFFFFF
    n = ((n ^ (n >> 13)) * 3266489917) & 0xFFFFFFFF
    n ^= n >> 16
    return (n & 0xFFFFFF) / float(0xFFFFFF)


def vnoise(x, y, z, seed):
    """Bruit de valeur 3D lissé (0..1) : la peau est peinte dans l'espace du modèle, sans couture entre les faces."""
    ix, iy, iz = math.floor(x), math.floor(y), math.floor(z)
    fx, fy, fz = x - ix, y - iy, z - iz
    fx, fy, fz = fx * fx * (3 - 2 * fx), fy * fy * (3 - 2 * fy), fz * fz * (3 - 2 * fz)

    def h(a, b, c):
        return _hash(ix + a, iy + b, iz + c, seed)

    x00 = h(0, 0, 0) + (h(1, 0, 0) - h(0, 0, 0)) * fx
    x10 = h(0, 1, 0) + (h(1, 1, 0) - h(0, 1, 0)) * fx
    x01 = h(0, 0, 1) + (h(1, 0, 1) - h(0, 0, 1)) * fx
    x11 = h(0, 1, 1) + (h(1, 1, 1) - h(0, 1, 1)) * fx
    y0 = x00 + (x10 - x00) * fy
    y1 = x01 + (x11 - x01) * fy
    return y0 + (y1 - y0) * fz


def fbm(x, y, z, seed):
    return (0.5 * vnoise(x / 3.5, y / 3.5, z / 3.5, seed) + 0.3 * vnoise(x / 1.7, y / 1.7, z / 1.7, seed + 1)
            + 0.2 * vnoise(x / 0.8, y / 0.8, z / 0.8, seed + 2))


class Tx:
    """Un texel à peindre : point 3D (cube non tourné), normale, face, position dans la face (s, t de 0 à 1)."""
    __slots__ = ('P', 'n', 'face', 'i', 'j', 'W', 'H', 's', 't', 'part', 'idx')


def face_dims(p, face):
    w, h, d = p.size
    return {'north': (w, h), 'south': (w, h), 'east': (d, h), 'west': (d, h), 'up': (w, d), 'down': (w, d)}[face]


def texel(p, face, i, j, idx):
    """Point du cube (sans sa rotation) vu par le texel (i, j) — même correspondance que tools/geo_preview.py
    (nord : u vers +x ; est = côté -x, u de l'arrière vers l'avant ; dessus/dessous : rangée du haut = avant,
    colonne de gauche = côté +x)."""
    (x0, y0, z0), (w, h, d) = p.origin, p.size
    fw, fh = face_dims(p, face)

    def f(k, span):
        return min(k + 0.5, max(span - 0.2, span * 0.5))

    if face == 'north':
        P, n = (x0 + f(i, w), y0 + h - f(j, h), z0), (0, 0, -1)
    elif face == 'south':
        P, n = (x0 + w - f(i, w), y0 + h - f(j, h), z0 + d), (0, 0, 1)
    elif face == 'east':
        P, n = (x0, y0 + h - f(j, h), z0 + d - f(i, d)), (-1, 0, 0)
    elif face == 'west':
        P, n = (x0 + w, y0 + h - f(j, h), z0 + f(i, d)), (1, 0, 0)
    elif face == 'up':
        P, n = (x0 + w - f(i, w), y0 + h, z0 + f(j, d)), (0, 1, 0)
    else:
        P, n = (x0 + w - f(i, w), y0, z0 + f(j, d)), (0, -1, 0)
    c = Tx()
    c.P, c.n, c.face, c.i, c.j, c.part, c.idx = P, n, face, i, j, p, idx
    c.W, c.H = ceil1(fw), ceil1(fh)
    c.s = f(i, fw) / fw
    c.t = f(j, fh) / fh
    return c


# ---------------------------------------------------------------- détails communs : plaies, veines, ombrage
# Plaies ouvertes (centre, axe, demi-longueur, demi-largeur), en coordonnées du cube non tourné.
SORES = [
    dict(c=(-3.6, 13.6, -6.2), a=(0, 0.6, 1), L=1.3, W=0.7),      # flanc droit, entre deux côtes
    dict(c=(3.0, 15.6, 11.2), a=(0, 0.3, 1), L=1.5, W=0.8),       # hanche gauche
    dict(c=(2.5, 14.6, -13.4), a=(0, 0.2, 1), L=1.2, W=0.6),      # cou, côté gauche
    dict(c=(-2.4, 14.4, 2.8), a=(0, 0, 1), L=1.1, W=0.6),         # reins, côté droit
    dict(c=(0.0, 16.0, 17.0), a=(0, 0, 1), L=1.0, W=0.5),         # queue
]
for _t in SORES:
    _n = math.sqrt(sum(v * v for v in _t['a']))
    _t['a'] = tuple(v / _n for v in _t['a'])


def sore_overlay(col, c):
    P = c.P
    for T in SORES:
        d = (P[0] - T['c'][0], P[1] - T['c'][1], P[2] - T['c'][2])
        dist2 = d[0] * d[0] + d[1] * d[1] + d[2] * d[2]
        if dist2 > (T['L'] * 1.9) ** 2:
            continue
        along = d[0] * T['a'][0] + d[1] * T['a'][1] + d[2] * T['a'][2]
        perp2 = max(0.0, dist2 - along * along)
        r = math.sqrt((along / T['L']) ** 2 + perp2 / T['W'] ** 2)
        r += (vnoise(P[0] * 2.3, P[1] * 2.3, P[2] * 2.3, 77) - 0.5) * 0.5
        if r < 1.0:
            col = lerp(SORE_DK, SORE_HI, r)
        elif r < 1.3:
            col = lerp(col, H('d9b5a0'), 0.45)             # bord boursouflé, jaunâtre
        elif r < 1.7:
            col = lerp(col, BRUISE, 0.4 * (1.7 - r) / 0.4)
    return col


def vein_overlay(col, c, k=0.4):
    x, y, z = c.P
    v = vnoise(x * 0.55, y * 0.4, z * 0.55, 31)
    r = abs(v - 0.5)
    if r < 0.035:
        col = lerp(col, VEIN, k * (1 - r / 0.035))
    return col


def grain(u, v):
    return (_hash(u, v, 7, 99) - 0.5) * 7


def skin_base(P, spots=1.0):
    """Peau rose-gris maladive : marbrures, dos plus clair que les pattes, grandes plaques brunes aux bords flous
    (cœur plus sombre) et petites taches éparses."""
    x, y, z = P
    m = fbm(x, y, z, 11)
    col = lerp(SKIN_HI, SKIN_MID, smooth(0.3, 0.75, m))
    col = lerp(col, lerp(SKIN_MID, SKIN_COLD, 0.45), 0.4 * smooth(11.0, 3.0, y))
    col = lerp(col, SKIN_PALE, 0.1 * smooth(16.0, 20.0, y))
    big = vnoise(x / 6.0, y / 6.0, z / 6.0, 12)
    col = lerp(col, SKIN_COLD, 0.3 * smooth(0.5, 0.85, big))
    sp = 0.75 * vnoise(x / 2.6 + 7, y / 2.6, z / 2.6, 13) + 0.25 * vnoise(x / 1.1, y / 1.1, z / 1.1, 14)
    col = lerp(col, lerp(BLOTCH, SKIN_MID, 0.5), spots * 0.75 * smooth(0.57, 0.65, sp))
    col = lerp(col, BLOTCH, spots * 0.85 * smooth(0.65, 0.71, sp))
    col = lerp(col, BLOTCH_DK, spots * 0.7 * smooth(0.73, 0.8, sp))
    dots = vnoise(x * 1.7 + 3, y * 1.7, z * 1.7, 15)
    col = lerp(col, BLOTCH_DK, spots * 0.55 * smooth(0.8, 0.87, dots))
    return col


def shade(col, c, rim=0.06, ao=0.12, down=0.42):
    """Ombrage peint : dessus éclairé, dessous sombre, liseré clair en haut des faces, creux en bas, bords des
    grandes faces assombris (le volume se lit même sous la lumière plate de Minecraft)."""
    if c.face == 'up':
        f = 1.05
        if c.W >= 3 and c.i in (0, c.W - 1):
            f -= 0.06
        if c.H >= 3 and c.j in (0, c.H - 1):
            f -= 0.06
        return mul(col, f)
    if c.face == 'down':
        return lerp(col, SKIN_DEEP, down)
    f = 1.0
    if c.H >= 3:
        if c.j == 0:
            f += rim
        if c.j == c.H - 1:
            f -= ao
    f += 0.04 - 0.1 * c.t
    if c.W >= 3 and c.i in (0, c.W - 1):
        f -= 0.07
    return mul(col, f)


def finish(col, c):
    col = sore_overlay(col, c)
    if c.part.info.get('veins'):
        col = vein_overlay(col, c)
    return col


def along_z(c):
    """Avancement le long d'un cube orienté selon -Z (0 = arrière, 1 = bout avant)."""
    z0, d = c.part.origin[2], c.part.size[2]
    return 1 - (c.P[2] - z0) / d


# ---------------------------------------------------------------- peintres
def p_skin(c):
    return finish(shade(skin_base(c.P), c), c)


def p_bony(c):
    # os qui pousse sous la peau tendue : clair au sommet, ombre autour
    col = lerp(skin_base(c.P, 0.4), BONE_SKIN, 0.45)
    if c.face in SIDES:
        col = mul(col, 1.0 - 0.18 * c.t)
    return finish(shade(col, c, rim=0.1, ao=0.2), c)


def p_loins(c):
    x, y, z = c.P
    col = skin_base(c.P)
    if c.face == 'down':
        return lerp(lerp(col, SKIN_PALE, 0.35), SKIN_SH, 0.2)       # ventre creux, plus pâle
    if c.face in ('east', 'west'):
        col = mul(col, 0.92 - 0.12 * smooth(0.6, 1.0, c.t))
    if c.face == 'up' and abs(x) > 1.2:
        col = mul(col, 0.88)                                        # gouttières de chaque côté de l'échine
    return finish(shade(col, c), c)


def p_pelvis(c):
    x, y, z = c.P
    col = skin_base(c.P)
    if c.face in ('east', 'west', 'up') and y > 16.6 and z < 9.6:
        col = lerp(col, BONE_SKIN, 0.32)                            # crêtes iliaques qui tendent la peau
    if c.face == 'south':
        col = lerp(col, SKIN_SH, 0.25)
        if abs(x) < 0.8 and y < 15.2:
            col = lerp(col, SKIN_DEEP, 0.5)
    if c.face == 'down':
        return lerp(col, SKIN_DEEP, 0.3)
    return finish(shade(col, c, ao=0.18), c)


def p_ribcore(c):
    x, y, z = c.P
    col = lerp(skin_base(c.P), SKIN_DEEP, 0.38)                     # peau creusée entre les côtes, dans l'ombre
    if c.face == 'down':
        return lerp(lerp(skin_base(c.P), SKIN_PALE, 0.4), SKIN_SH, 0.2)   # poitrail
    if c.face == 'up':
        return mul(lerp(skin_base(c.P), SKIN, 0.3), 1.0)
    return finish(shade(col, c, rim=0.0, ao=0.1), c)


def p_rib(c):
    # côte qui tend la peau : claire, liseré lumineux sur l'arête, dessous dans l'ombre
    x, y, z = c.P
    col = lerp(skin_base(c.P, 0.4), BONE_SKIN, 0.48)
    if c.face in ('east', 'west'):
        col = mul(col, 1.06 - 0.16 * c.t)
        if c.i == 0 or c.W == 1:
            col = lerp(col, BONE_SKIN, 0.15)
    elif c.face == 'north':
        col = mul(col, 0.95)
    elif c.face == 'south':
        col = lerp(col, SKIN_DEEP, 0.35)
    elif c.face == 'down':
        col = lerp(col, SKIN_PALE, 0.25)
    return sore_overlay(col, c)


def p_scapula(c):
    col = lerp(skin_base(c.P, 0.5), BONE_SKIN, 0.25)
    if c.face in ('east', 'west'):
        col = mul(col, 0.92 + 0.14 * (1 - c.t))                     # l'arête du haut accroche la lumière
    return finish(shade(col, c, rim=0.1), c)


def p_neck(c):
    x, y, z = c.P
    col = skin_base(c.P)
    # plis de peau autour du cou (anneaux le long de z) et gorge plus pâle dessous
    ring = (z * 0.9) % 1.0
    if c.face in ('east', 'west', 'up') and ring < 0.22:
        col = mul(col, 0.84)
    if c.face == 'down':
        col = lerp(lerp(col, SKIN_PALE, 0.3), SKIN_SH, 0.25 if ring < 0.22 else 0.0)
        return finish(col, c)
    col = vein_overlay(col, c, 0.5)
    return finish(shade(col, c, rim=0.04, ao=0.16), c)


def head_skin(P):
    return skin_base(P, 0.18)                                       # visage moins taché : « presque normal »


def p_skull(c):
    x, y, z = c.P
    if c.face == 'north' and y < 19.6 and not c.part.info.get('cap'):
        return lerp(SKIN_DEEP, VOID, 0.4)                           # caché derrière le visage
    if c.face == 'down' and not c.part.info.get('cap'):
        if abs(x) > 2.9:
            return lerp(head_skin(c.P), SKIN_DEEP, 0.55)            # dessous des joues
        # palais : gencive derrière les dents, bourrelets, puis le fond qui noircit
        depth = smooth(-23.0, -19.0, z)
        col = lerp(GUM, FLESH_DK, depth)
        if c.j % 2 == 1 and depth < 0.8:
            col = lerp(col, FLESH_HI, 0.3)
        return lerp(col, VOID, smooth(0.7, 1.0, depth) * 0.6)
    col = head_skin(c.P)
    if c.face == 'up':
        col = lerp(col, SKIN_HI, 0.12)
    if c.face in ('east', 'west') and z < -20.5 and 15.5 < y < 18.0:
        col = lerp(col, SKIN_SH, 0.2)                               # tempes creusées
    col = vein_overlay(col, c, 0.55)
    return finish(shade(col, c, rim=0.03), c)


def p_forehead(c):
    x, y, z = c.P
    col = head_skin(c.P)
    if c.face == 'north':
        if c.j == 1 and (c.i + 1) % 3:
            col = mul(col, 0.9)                                     # rides du front
        if c.j == 2:
            col = lerp(col, SKIN_HI, 0.18)                          # arcades (pas de sourcils)
            if abs(x) < 0.6:
                col = mul(col, 0.86)                                # pli entre les yeux
        col = vein_overlay(col, c, 0.4)
    elif c.face == 'down':
        return lerp(col, SKIN_DEEP, 0.55)
    return finish(shade(col, c, rim=0.03, ao=0.0), c)


def p_facefill(c):
    col = head_skin(c.P)
    if c.face in ('east', 'west'):
        return lerp(col, SKIN_DEEP, 0.45)
    return finish(shade(col, c, rim=0.0, ao=0.0), c)


def p_cheek(c):
    x, y, z = c.P
    col = head_skin(c.P)
    if c.face == 'north':
        ax = abs(x)
        if c.j == 0 and 0.9 < ax < 3.2:
            col = lerp(col, BRUISE, 0.3)                            # cernes violacés sous les yeux
        if c.j == 1 and 0.9 < ax < 1.7:
            col = mul(col, 0.86)                                    # sillons du nez à la bouche
        if c.j >= 1 and ax > 2.9:
            col = lerp(col, SKIN_SH, 0.22)                          # joues creuses
        if c.j == 2:
            if ax < 2.0:
                col = lerp(col, LIP, 0.38)                          # lèvre du haut, mince, gris-violet
            elif ax < 2.6:
                col = lerp(col, LIP_DK, 0.5)                        # commissures qui tombent
    elif c.face == 'down':
        return lerp(LIP_DK, FLESH_DK, 0.4) if abs(x) < 2.9 else lerp(col, SKIN_DEEP, 0.5)
    elif c.face == 'up':
        return lerp(col, SKIN_DEEP, 0.4)
    return finish(shade(col, c, rim=0.0, ao=0.0), c)


def p_nose(c):
    x, y, z = c.P
    col = head_skin(c.P)
    if c.part.info.get('bridge'):
        if c.face in ('north', 'up'):
            col = lerp(col, SKIN_HI, 0.18)                          # arête qui accroche la lumière
        elif c.face in ('east', 'west'):
            col = mul(col, 0.82)
        return shade(col, c, rim=0.0, ao=0.0)
    if c.face == 'north':
        col = lerp(col, H('b9817c'), 0.3 + 0.15 * c.t)              # bout du nez rougi
    elif c.face == 'down':
        if c.j <= 1 and c.i != 1 and c.W >= 2:
            return lerp(col, H('1a0e0e'), 0.85)                     # narines
        return lerp(col, SKIN_DEEP, 0.45)
    elif c.face in ('east', 'west'):
        col = mul(col, 0.84)
    elif c.face == 'up':
        col = lerp(col, SKIN_HI, 0.1)
    return shade(col, c, rim=0.04, ao=0.06)


def p_cheekbone(c):
    col = lerp(head_skin(c.P), SKIN_HI, 0.12)
    if c.face == 'up':
        return lerp(col, SKIN_PALE, 0.15)
    if c.face == 'down':
        return lerp(col, SKIN_DEEP, 0.55)
    return finish(shade(col, c, rim=0.05, ao=0.1), c)


def p_chin(c):
    x, y, z = c.P
    col = head_skin(c.P)
    if c.face == 'north':
        col = lerp(col, SKIN_HI, 0.12 if c.j < c.H - 1 else 0.0)
    if c.face == 'down':
        return lerp(col, SKIN_DEEP, 0.5)
    if c.face == 'up':
        return lerp(col, SKIN_SH, 0.2)
    return finish(shade(col, c, rim=0.0, ao=0.12), c)


def p_eyeball(c):
    x, y, z = c.P
    if c.face != 'north':
        return lerp(SCLERA, SKIN_SH, 0.45)
    col = SCLERA
    inner = (c.i == c.W - 1) if c.part.info.get('side') == 'r' else (c.i == 0)
    if inner:
        col = lerp(col, SCLERA_RED, 0.45)                           # coin rouge, côté nez
    if _hash(c.idx, c.i, c.j, 71) > 0.62:
        col = lerp(col, SCLERA_RED, 0.35)                           # veinules
    return lerp(col, H('b8a890'), 0.25 * c.t)


def p_iris(c):
    if c.face != 'north':
        return IRIS_DK
    return lerp(IRIS, IRIS_DK, 0.15 + 0.35 * c.t)


def p_pupil(c):
    return PUPIL


def p_ear(c):
    x, y, z = c.P
    col = head_skin(c.P)
    outer = 'east' if c.part.info.get('side') == 'r' else 'west'
    if c.face == outer:
        rim = c.i in (0, c.W - 1) or c.j in (0, c.H - 1)
        col = lerp(col, H('c49a92'), 0.25) if rim else lerp(col, SKIN_DEEP, 0.4)     # ourlet, conque
        if not rim and c.j == c.H // 2:
            col = lerp(col, VOID, 0.6)                              # trou de l'oreille
    elif c.face in SIDES:
        col = mul(col, 0.9)
    return shade(col, c, rim=0.0, ao=0.0)


def p_tooth(c):
    up = c.part.info.get('up')
    stain = _hash(c.idx, 3, 5, 61)
    base = TOOTH if stain < 0.65 else (TOOTH_OLD if stain < 0.9 else H('5a4220'))
    tip_col = TOOTH_HI if stain < 0.65 else lerp(base, TOOTH_HI, 0.3)
    if c.face in SIDES:
        tip = c.t if up else 1 - c.t                                # 0 = racine, 1 = pointe
        col = lerp(lerp(TOOTH_ROOT, base, 0.6), tip_col, smooth(0.0, 0.9, tip))
        if c.face != 'north':
            col = mul(col, 0.88)
    elif (c.face == 'down') == bool(up):
        col = tip_col
    else:
        col = GUM
    return col


def p_throat(c):
    x, y, z = c.P
    if c.face == 'north':
        r = math.sqrt((x / 2.4) ** 2 + ((y - 11.9) / 1.3) ** 2)
        return lerp(VOID, FLESH_DK, smooth(0.75, 1.15, r) * 0.7)  # gorge noire, bord à peine rouge
    return VOID


def p_flesh(c):
    x, y, z = c.P
    outer = 'east' if c.part.info.get('side') == 'r' else 'west'
    if c.face == outer:
        return lerp(SKIN_SH, SKIN_DEEP, 0.4)
    col = FLESH if c.j % 2 == 0 else lerp(FLESH, FLESH_DK, 0.5)
    return lerp(col, FLESH_DK, smooth(-21.0, -19.0, z) * 0.7)


def p_jaw(c):
    x, y, z = c.P
    if c.face == 'up':
        col = lerp(FLESH, FLESH_DK, smooth(-22.0, -18.5, z))         # plancher de la gueule
        return lerp(col, GUM, 0.4 * smooth(2.4, 3.2, abs(x)))
    if c.face == 'south':
        return lerp(SKIN_DEEP, SKIN_SH, 0.3)
    col = head_skin(c.P)
    if c.face == 'north':
        if c.j == 0:
            col = lerp(col, LIP, 0.32) if abs(x) < 1.6 else col
        elif c.j == 1:
            col = lerp(col, SKIN_SH, 0.22)                          # creux sous la lèvre
    if c.face == 'down':
        return lerp(col, SKIN_DEEP, 0.5)
    return finish(shade(col, c, rim=0.0, ao=0.12), c)


def p_lip(c):
    if c.face == 'up':
        return lerp(LIP_DK, FLESH_DK, 0.3)
    col = LIP
    if c.face == 'north' and c.i in (0, c.W - 1):
        col = lerp(col, LIP_DK, 0.6)
    if c.face == 'south':
        col = lerp(col, FLESH, 0.4)
    return col


def p_saliva(c):
    return lerp(H('d8d6c4'), H('9c9a86'), 0.6 * c.t)               # bave épaisse, grisâtre vers le bas


def p_tongue(c):
    x, y, z = c.P
    base = H('9a6067')                                              # langue grisâtre, malade
    if c.face == 'up':
        col = lerp(base, H('b47a7e'), 0.4 * vnoise(x * 3, y, z * 3, 55))
        return mul(col, 0.82) if abs(x) < 0.4 else col
    return lerp(base, FLESH_DK, 0.5)


def p_arm(c):
    x, y, z = c.P
    col = lerp(skin_base(c.P), SKIN_COLD, 0.12)
    if c.part.info.get('fore'):
        top = c.part.origin[1] + c.part.size[1]
        col = lerp(col, lerp(DIRT, BRUISE, 0.4), 0.55 * smooth(top - 4.0, top - 7.6, y))   # crasse vers le poignet
        if c.j == 0 and c.face in SIDES:
            col = lerp(col, BONE_SKIN, 0.3)                         # pointe du coude
    elif c.face in SIDES and c.j == c.H - 1:
        col = lerp(col, BONE_SKIN, 0.2)
    col = vein_overlay(col, c, 0.5)
    return finish(shade(col, c), c)


def p_palm(c):
    x, y, z = c.P
    col = lerp(skin_base(c.P, 0.7), DIRT, 0.3)
    if c.face == 'up':
        if c.j <= 0:
            col = lerp(col, SKIN_HI, 0.25)                          # jointures
        elif c.i % 2 == 1:
            col = lerp(col, SKIN_HI, 0.12)                          # tendons sur le dos de la main
        col = vein_overlay(col, c, 0.55)
    elif c.face == 'down':
        col = lerp(col, H('5a463c'), 0.45)                          # paume crasseuse, plis plus sombres
        return mul(col, 0.85) if c.j % 2 else col
    return shade(col, c, rim=0.0, ao=0.1)


def p_finger(c):
    a = along_z(c)
    col = lerp(lerp(skin_base(c.P, 0.5), DIRT, 0.25 + 0.45 * a), SKIN_DEEP, 0.0)
    if c.face == 'up' and abs(a - 0.5) < 0.18:
        col = lerp(col, SKIN_HI, 0.2)                               # jointure
    if c.face == 'north':
        col = lerp(col, H('2a1f18'), 0.6)
    if c.face == 'down':
        col = mul(col, 0.75)
    return col


def p_claw(c):
    a = along_z(c)
    col = lerp(CLAW_HI, CLAW_TIP, smooth(0.0, 1.0, a))
    if c.face == 'up' and a < 0.5:
        col = lerp(col, H('9a8a60'), 0.3)                           # reflet jaunâtre
    return col


def p_thigh(c):
    col = skin_base(c.P)
    if c.face in ('east', 'west') and c.j <= 1:
        col = lerp(col, SKIN_HI, 0.1)
    return finish(shade(col, c, ao=0.16), c)


def p_shin(c):
    x, y, z = c.P
    col = skin_base(c.P)
    if c.face == 'south':
        col = lerp(col, BONE_SKIN, 0.18)                            # tendon d'Achille
    col = lerp(col, DIRT, 0.3 * c.t)
    return finish(shade(col, c), c)


def p_meta(c):
    col = lerp(skin_base(c.P, 0.6), DIRT, 0.25 + 0.35 * c.t)
    return shade(col, c, ao=0.1)


def p_paw(c):
    x, y, z = c.P
    col = lerp(skin_base(c.P, 0.5), DIRT, 0.5)
    if c.face in ('north', 'up') and along_z(c) > 0.7 and c.i % 2 == 0:
        col = lerp(CLAW, CLAW_HI, 0.2)                              # ongles noirs
    if c.face == 'up' and c.i % 2 == 1:
        col = lerp(col, SKIN_DEEP, 0.3)                             # entre les doigts
    if c.face == 'down':
        return lerp(col, H('241c17'), 0.7)
    return shade(col, c, rim=0.04, ao=0.15)


def p_tail(c):
    x, y, z = c.P
    col = skin_base(c.P)
    tip = c.part.info.get('tip')
    a = along_z(c)
    if tip:
        col = lerp(col, SKIN_DEEP, 0.25 + 0.45 * (1 - a))           # le bout noircit
    if (z * 1.1) % 1.0 < 0.25:
        col = mul(col, 0.85)                                        # anneaux de peau ridée
    return finish(shade(col, c, rim=0.0, ao=0.1, down=0.3), c)


PAINT = {
    'skin': p_skin, 'bony': p_bony, 'loins': p_loins, 'pelvis': p_pelvis, 'ribcore': p_ribcore, 'rib': p_rib,
    'scapula': p_scapula, 'neck': p_neck, 'skull': p_skull, 'forehead': p_forehead, 'facefill': p_facefill,
    'cheek': p_cheek, 'nose': p_nose, 'eyeball': p_eyeball, 'iris': p_iris, 'pupil': p_pupil, 'ear': p_ear,
    'cheekbone': p_cheekbone, 'chin': p_chin,
    'tooth': p_tooth, 'throat': p_throat, 'flesh': p_flesh, 'jaw': p_jaw, 'lip': p_lip, 'tongue': p_tongue,
    'arm': p_arm, 'palm': p_palm, 'finger': p_finger, 'claw': p_claw, 'thigh': p_thigh, 'shin': p_shin,
    'meta': p_meta, 'paw': p_paw, 'tail': p_tail, 'saliva': p_saliva,
}


def paint():
    tex = Canvas(TEX, TEX)
    glow = Canvas(TEX, TEX)
    for idx, p in enumerate(PARTS):
        fn = PAINT[p.mat]
        for face, (fx, fy, fw, fh) in face_slots(p).items():
            for j in range(fh):
                for i in range(fw):
                    col = fn(texel(p, face, i, j, idx))
                    g = 0 if p.mat in ('iris', 'pupil') else grain(fx + i, fy + j)
                    tex.set(fx + i, fy + j, tuple(max(0, min(255, int(round(col[k] + g)))) for k in range(3)) + (255,))
                    if p.mat == 'iris':
                        glow.set(fx + i, fy + j, IRIS_GLOW + (255,))
    return tex, glow


# ================================================================ animations
E_IO, E_OUT, E_IN, E_BACK, E_LIN = 'easeInOutSine', 'easeOutQuad', 'easeInQuad', 'easeOutBack', 'linear'


def table_at(table, t, smooth_keys=True):
    """Valeur d'une table [(t, v[, easing]), ...] (v nombre ou vecteur) au temps t."""
    if t <= table[0][0]:
        return table[0][1]
    for a, b in zip(table, table[1:]):
        t0, v0, t1, v1 = a[0], a[1], b[0], b[1]
        if t0 <= t <= t1:
            f = 0.0 if t1 == t0 else (t - t0) / (t1 - t0)
            if smooth_keys:
                f = f * f * (3 - 2 * f)
            if isinstance(v0, (list, tuple)):
                return [p + (q - p) * f for p, q in zip(v0, v1)]
            return v0 + (v1 - v0) * f
    return table[-1][1]


def dense(fn, length, step):
    """Piste échantillonnée (mouvements continus décalés dans le temps : respiration, balancements)."""
    n = max(1, int(round(length / step)))
    return kf(*[(length * k / n, fn(length * k / n)) for k in range(n + 1)])


def rot(*pts):
    return {'rotation': kf(*pts)}


def tremble(t0, t1, base_fn, amp_fn, seed, step=(0.055, 0.09)):
    """Clés d'un tremblement irrégulier (alternance autour d'une valeur de base) entre t0 et t1."""
    out, t, k = [], t0, 0
    while t < t1 - 1e-6:
        sign = 1 if k % 2 == 0 else -1
        out.append((round(t, 3), base_fn(t) + sign * amp_fn(t)))
        t += step[0] + (step[1] - step[0]) * _hash(seed, k, 1, 5)
        k += 1
    out.append((t1, base_fn(t1)))
    return out


def mirror(v):
    return [v[0], -v[1], -v[2]]


def legs4(fr, ff, fh, fl=None, lf=None, lh=None):
    """Pose des pattes avant : droite (fr, ff, fh) et gauche (miroir par défaut)."""
    fl = mirror(fr) if fl is None else fl
    lf = mirror(ff) if lf is None else lf
    lh = mirror(fh) if lh is None else lh
    return {FR[0]: {'rotation': fr}, FF[0]: {'rotation': ff}, FH[0]: {'rotation': fh},
            FR[1]: {'rotation': fl}, FF[1]: {'rotation': lf}, FH[1]: {'rotation': lh}}


def hind(th, sh, ft, lth=None, lsh=None, lft=None):
    lth = mirror(th) if lth is None else lth
    lsh = mirror(sh) if lsh is None else lsh
    lft = mirror(ft) if lft is None else lft
    return {'back_right_thigh': {'rotation': th}, 'back_right_shin': {'rotation': sh}, 'back_right_foot': {'rotation': ft},
            'back_left_thigh': {'rotation': lth}, 'back_left_shin': {'rotation': lsh}, 'back_left_foot': {'rotation': lft}}


def pose(*parts):
    out = {}
    for p in parts:
        for b, chans in p.items():
            out.setdefault(b, {}).update(chans)
    return out


def timeline(frames):
    """frames : [(t, pose, easing)] ; chaque canal présent quelque part reçoit une clé à chaque instant
    (valeur de la pose, ou la précédente si la pose ne le mentionne pas)."""
    chans = []
    for _, p, _ in frames:
        for b, d in p.items():
            for ch in d:
                if (b, ch) not in chans:
                    chans.append((b, ch))
    out = {}
    for b, ch in chans:
        pts, last = [], None
        for t, p, e in frames:
            v = p.get(b, {}).get(ch)
            if v is None:
                v = last if last is not None else ([1, 1, 1] if ch == 'scale' else [0, 0, 0])
            pts.append((t, v, e) if e else (t, v))
            last = v
        out.setdefault(b, {})[ch] = kf(*pts)
    return out


# ---------------------------------------------------------------- poses de base
# Debout à quatre pattes, tête basse (repos de l'idle et de la fin du throw).
STAND = pose(
    {'body': {'position': [0, -0.25, 0], 'rotation': [0, 0, 0]}, 'chest': {'rotation': [3, 0, 0]},
     'neck': {'rotation': [16, 0, 0]}, 'head': {'rotation': [-14, 0, 0]}, 'jaw': {'rotation': [2, 0, 0]},
     'tail': {'rotation': [0, 0, 0]}, 'tail_tip': {'rotation': [0, 0, 0]}},
    legs4([0, 0, 0], [-8, 0, 0], [5, 0, 0]),
    hind([-3, 0, 0], [5, 0, 0], [-2, 0, 0]),
)


def anim_idle():
    L = 3.0
    breath = [(0, 0.0), (0.42, 0.45), (0.56, 0.5), (0.95, 1.0), (1.15, 0.96), (1.3, 0.6), (1.38, 0.56), (1.6, 0.1),
              (2.3, 0.8), (2.45, 0.82), (3.0, 0.0)]

    def b(t):
        return table_at(breath, t % L)

    bones = timeline([(0, STAND, None), (L, STAND, None)])
    # côtes qui se soulèvent (le tronc ne bouge pas : mains et pattes restent plantées) ; les omoplates suivent
    bones['ribs'] = {'scale': dense(lambda t: [1 + 0.1 * b(t), 1 + 0.06 * b(t), 1 + 0.02 * b(t)], L, 0.1)}
    # tête basse qui se tourne par saccades (dépassement, arrêt net), se penche trop, revient d'un coup
    head = [(0.0, [-14, 0, 0]), (0.5, [-14, 0, 0]), (0.56, [-17, 32, -8], E_OUT), (0.64, [-17, 26, -6], E_IO),
            (0.92, [-16, 27, -6], E_IO), (0.96, [-16, 24, -5], E_LIN), (1.22, [-16, 24, -5], E_IO),
            (1.28, [-11, -24, 12], E_OUT), (1.36, [-11, -18, 9], E_IO), (1.9, [-10, -17, 15], E_IO),
            (2.15, [-10, -17, 24], E_IO), (2.22, [-12, -16, 20], E_LIN), (2.4, [-12, -16, 21], E_IO),
            (2.47, [-18, 4, -3], E_OUT), (2.56, [-14, 0, 0], E_IO), (3.0, [-14, 0, 0])]
    bones['head'] = rot(*head)
    bones['neck'] = {'rotation': dense(lambda t: [16 - 3 * b(t - 0.15), 0.3 * table_at(head, (t - 0.07) % L, False)[1],
                                                  0.2 * table_at(head, (t - 0.07) % L, False)[2]], L, 0.05)}

    def jaw_base(t):
        return 2 + table_at([(0, 0), (1.12, 0), (1.3, 12), (1.62, 4), (2.42, 2), (2.62, 9), (3.0, 0)], t)

    def jaw_amp(t):
        return 1.0 + 1.2 * smooth(1.1, 1.3, t) * smooth(1.8, 1.5, t) + 0.7 * smooth(2.5, 2.7, t)

    jaw = tremble(0.0, L, jaw_base, jaw_amp, 21)
    jaw[0] = (0.0, jaw_base(0))
    bones['jaw'] = rot(*[(t, [v, 0, 0]) for t, v in jaw])
    # la queue fouette : coups secs d'un côté à l'autre, le bout suit avec retard
    tail = [(0, [6, 0, 0]), (0.35, [6, 22, 0], E_OUT), (0.55, [4, 16, 0], E_IO), (0.75, [7, -26, 0], E_OUT),
            (1.0, [5, -18, 0], E_IO), (1.7, [5, -14, 0], E_IO), (1.82, [8, 28, 0], E_OUT), (2.1, [6, 20, 0], E_IO),
            (2.6, [6, 4, 0], E_IO), (3.0, [6, 0, 0], E_IO)]
    bones['tail'] = rot(*tail)
    bones['tail_tip'] = {'rotation': dense(lambda t: [10, -1.2 * (table_at(tail, (t - 0.1) % L)[1]
                                                                  - table_at(tail, (t - 0.02) % L)[1]) * 2.5, 0], L, 0.05)}
    return {'loop': True, 'animation_length': L, 'bones': bones}


def flat_hand(body, chest, arm, fore):
    """Angle de main qui garde la paume à plat au sol (somme des rotations X de la chaîne nulle)."""
    return -(body + chest + arm + fore)


def flat_foot(body, thigh, shin):
    return -(body + thigh + shin)


# Galop (pattes avant ensemble, arrière ensemble) en huit temps sur 0,5 s :
# (phase, chest, body, hauteur, bras (épaule, coude, main|None=à plat|+x=talon levé), arrière (cuisse, jambe, pied|None))
GALLOP = [
    (0.000, -8, 3, -0.4, (-40, 15, -6), (32, -15, 25)),      # appel des pattes arrière, mains lancées devant
    (0.125, -10, 3, 0.9, (-52, 22, -14), (30, 8, 15)),       # suspension allongée, dos détendu
    (0.250, -3, 0, -0.3, (-30, 9.75, None), (5, 30, -15)),   # les mains se posent
    (0.375, 6, -4, -0.7, (-4, -9.5, None), (-25, 32, -20)),  # appui avant, le dos se plie
    (0.500, 12, -7, -0.2, (24, -27, 26), (-45, 15, -10)),    # poussée des bras, pattes arrière loin devant
    (0.625, 14, -8, 0.7, (34, -46, -22), (-50, 5, None)),    # suspension groupée
    (0.750, 8, -4, -0.3, (10, -64, -30), (-26.5, -0.5, None)),  # réception des pattes arrière
    (0.875, 0, 0, -0.4, (-18, -30, -16), (-6, 10, None)),    # appui arrière, le dos se détend
]
RUN_T = 0.5


def anim_run():
    frames = []
    rows = GALLOP + [(1.0,) + GALLOP[0][1:]]
    for ph, ch, bo, y, (a, f, h), (th, sh, ft) in rows:
        t = round(ph * RUN_T, 4)
        hh = flat_hand(bo, ch, a, f) if h is None else (flat_hand(bo, ch, a, f) + h if h > 0 and ph in (0.5,) else h)
        fft = flat_foot(bo, th, sh) if ft is None else ft
        neck = -12 - 0.5 * ch
        head = -(bo + ch + neck) - 2
        p = pose({'body': {'position': [0, y, 0], 'rotation': [bo, 0, 0]}, 'chest': {'rotation': [ch, 0, 0]},
                  'neck': {'rotation': [neck, 0, 0]}, 'head': {'rotation': [head, 0, 0]}},
                 legs4([a, 0, 0], [f, 0, 0], [hh, 0, 0], [a + 4, 0, 0], [f, 0, 0], [hh, 0, 0]),
                 hind([th, 0, 0], [sh, 0, 0], [fft, 0, 0], [th + 4, 0, 0], [sh, 0, 0], [fft, 0, 0]))
        frames.append((t, p, E_IO))
    bones = timeline(frames)
    bones['jaw'] = rot((0, [16, 0, 0]), (0.15, [34, 0, 0], E_OUT), (0.27, [14, 0, 0], E_IO), (0.4, [30, 0, 0], E_OUT),
                       (0.5, [16, 0, 0], E_IO))
    bones['tail'] = rot((0, [38, 0, 0]), (0.12, [44, 4, 0], E_IO), (0.25, [30, 0, 0], E_IO), (0.37, [24, -4, 0], E_IO),
                        (0.5, [38, 0, 0], E_IO))
    bones['tail_tip'] = rot((0, [10, 0, 0]), (0.16, [26, 0, 0], E_IO), (0.32, [4, 0, 0], E_IO), (0.5, [10, 0, 0], E_IO))
    bones['ribs'] = {'scale': kf((0, [1.03, 1.02, 1.0]), (0.125, [1.09, 1.05, 1.0], E_IO), (0.25, [1.03, 1.02, 1.0], E_IO),
                                 (0.375, [1.09, 1.05, 1.0], E_IO), (0.5, [1.03, 1.02, 1.0], E_IO))}
    return {'loop': True, 'animation_length': RUN_T, 'bones': bones}


# Cabré : le corps pivote autour des hanches (presque vertical), pattes arrière fléchies et plantées, cou tendu
# vers l'avant, bras tendus qui tiennent la victime à hauteur du visage, environ un bloc devant.
REAR_BODY, REAR_THX, REAR_SH = -70, -12, 18
ARM_HOLD = ([-34, -12, -14], [47.5, 0, 32], [60, 59.5, -56])  # mains de part et d'autre de la victime
# Variantes autour de la prise (Z+ de l'épaule écarte le bras, X- le lève, X- du coude le déplie) :
ARM_REACH = ([-28, -12, -4], [30, 0, 26], [28, 30, -28])        # bras lancés vers la victime, mains ouvertes
ARM_WIND = ([-22, -12, -18], [64, 0, 34], [66, 59.5, -56])      # il ramène la victime contre lui
ARM_THRUST = ([-38, -12, -12], [34, 0, 30], [50, 50, -50])      # bras projetés vers l'avant
ARM_SPREAD = ([-40, -12, 36], [20, 0, 16], [10, 20, -20])       # puis grands écartés, mains ouvertes


def rear_pose(body=REAR_BODY, by=-1.05, chest=-6, neck=68, head=(8, 0, 0), arms=ARM_HOLD, tail=(84, 0, 0),
              tip=(24, 0, 0)):
    th = -body + REAR_THX
    return pose(
        {'body': {'position': [0, by, 0], 'rotation': [body, 0, 0]}, 'chest': {'rotation': [chest, 0, 0]},
         'neck': {'rotation': [neck, 0, 0]}, 'head': {'rotation': list(head)},
         'tail': {'rotation': list(tail)}, 'tail_tip': {'rotation': list(tip)}},
        legs4(*arms),
        hind([th, 0, 0], [REAR_SH, 0, 0], [-(REAR_THX + REAR_SH), 0, 0]),
    )


REAR = rear_pose()


def jerk_track(base, jerks, axis=0):
    """Ajoute à une valeur de base de petits coups secs (instant, amplitude) qui reviennent en 0,15 s."""
    pts = [(0, base)]
    for t, amp in jerks:
        v = list(base)
        v[axis] += amp
        pts += [(t - 0.02, base), (t + 0.04, v, E_OUT), (t + 0.18, base, E_IO)]
    return pts


def crouch_pose(by, bx, chest, leg, fore, th, sh, neck=22, head=-20, tail=-10):
    """À quatre pattes, ramassé (mains et pattes à plat au sol, angles résolus pour l'appui)."""
    return pose(STAND, {'body': {'position': [0, by, 0], 'rotation': [bx, 0, 0]}, 'chest': {'rotation': [chest, 0, 0]},
                        'neck': {'rotation': [neck, 0, 0]}, 'head': {'rotation': [head, 0, 0]},
                        'tail': {'rotation': [tail, 0, 0]}},
                legs4([leg, 0, 0], [fore, 0, 0], [flat_hand(bx, chest, leg, fore), 0, 0]),
                hind([th, 0, 0], [sh, 0, 0], [flat_foot(bx, th, sh), 0, 0]))


CROUCH = crouch_pose(-1.0, 3, 6, 6, -28.5, -10, 16.75)        # élan avant de se cabrer
LANDING = crouch_pose(-1.1, 2, 8, 4, -28.75, -8, 17.75, tail=10)  # retombée du jet


def anim_grab():
    L = 2.5
    over = rear_pose(body=REAR_BODY - 5, by=-0.7, chest=-9, neck=60, head=(2, 0, 0), arms=ARM_REACH,
                     tail=(95, 0, 0), tip=(40, 0, 0))
    grip = rear_pose(body=REAR_BODY + 2, by=-1.2, chest=-5, neck=70, head=(10, 0, 4))
    frames = [(0, STAND, None), (0.1, CROUCH, E_OUT), (0.27, over, E_OUT), (0.37, grip, E_IO), (0.6, REAR, E_IO),
              (1.4, rear_pose(head=(8, 0, 10)), E_IO), (2.5, rear_pose(head=(8, 0, 15)), E_IO)]
    bones = timeline(frames)
    # tête : se tord lentement, et part en arrière à chaque à-coup de la mâchoire
    bones['head'] = rot((0, [-14, 0, 0]), (0.1, [-20, 0, 0], E_OUT), (0.27, [2, 0, 0], E_OUT), (0.37, [10, 0, 4], E_IO),
                        (0.4, [10, 0, 4]), (0.44, [3, 0, 2], E_OUT), (0.6, [8, 0, 6], E_IO),
                        (0.88, [8, 0, 9], E_IO), (0.93, [0, 2, 6], E_OUT), (1.08, [7, 0, 10], E_IO),
                        (1.48, [7, 0, 12], E_IO), (1.53, [-2, -3, 8], E_OUT), (1.68, [6, 0, 13], E_IO),
                        (1.98, [6, 0, 14], E_IO), (2.03, [-4, 3, 9], E_OUT), (2.18, [5, 0, 15], E_IO),
                        (2.5, [6, 0, 16], E_IO))
    # mâchoire : quatre à-coups (0,4 / 0,9 / 1,5 / 2 s), chacun avec un dépassement, puis elle se déboîte
    bones['jaw'] = {
        'rotation': kf((0, [2, 0, 0]), (0.37, [3, 0, 0]), (0.42, [20, 0, 0], E_OUT), (0.5, [15, 0, 0], E_IO),
                       (0.87, [17, 0, 0], E_IO), (0.92, [48, 0, 0], E_OUT), (1.0, [41, 0, 0], E_IO),
                       (1.47, [44, 0, 0], E_IO), (1.52, [78, 0, 0], E_OUT), (1.6, [71, 0, 0], E_IO),
                       (1.97, [74, 0, 0], E_IO), (2.02, [107, 0, 0], E_OUT), (2.12, [99, 0, 0], E_IO),
                       (2.24, [102, 0, 0], E_IO), (2.36, [100, 0, 0], E_IO), (2.5, [101, 0, 0], E_IO)),
        'position': kf((0, [0, 0, 0]), (1.47, [0, 0, 0]), (1.52, [0, -0.3, -0.2], E_OUT), (1.97, [0, -0.35, -0.2]),
                       (2.02, [0, -0.7, -0.5], E_OUT), (2.5, [0, -0.7, -0.5])),
    }
    # respiration haletante ; queue qui fouette pour garder l'équilibre, le bout suit avec retard
    bones['ribs'] = {'scale': kf((0, [1, 1, 1]), (0.3, [1.1, 1.06, 1.0], E_IO), (0.6, [1.02, 1.01, 1.0], E_IO),
                                 (1.0, [1.09, 1.05, 1.0], E_IO), (1.45, [1.02, 1.01, 1.0], E_IO),
                                 (1.95, [1.1, 1.06, 1.0], E_IO), (2.5, [1.04, 1.02, 1.0], E_IO))}
    bones['tail'] = rot((0, [0, 0, 0]), (0.1, [-10, 0, 0], E_OUT), (0.27, [95, 0, 0], E_OUT), (0.6, [84, 0, 0], E_IO),
                        (0.85, [84, 24, 0], E_IO), (1.25, [80, -22, 0], E_IO), (1.7, [86, 18, 0], E_IO),
                        (2.1, [82, -20, 0], E_IO), (2.5, [84, 6, 0], E_IO))
    bones['tail_tip'] = rot((0, [0, 0, 0]), (0.27, [40, 0, 0], E_OUT), (0.6, [24, 0, 0], E_IO),
                            (0.95, [24, 30, 0], E_IO), (1.35, [26, -28, 0], E_IO), (1.8, [22, 26, 0], E_IO),
                            (2.2, [24, -24, 0], E_IO), (2.5, [24, 0, 0], E_IO))
    return {'loop': 'hold_on_last_frame', 'animation_length': L, 'bones': bones}


def anim_throw():
    L = 0.5
    start = rear_pose(head=(6, 0, 16))
    wind = rear_pose(body=REAR_BODY - 5, by=-1.3, chest=-8, neck=62, head=(-6, 0, 8), arms=ARM_WIND)
    thrust = rear_pose(body=REAR_BODY + 8, by=-0.8, chest=-2, neck=70, head=(12, 0, 0), arms=ARM_THRUST)
    spread = rear_pose(body=REAR_BODY + 18, by=-0.5, chest=2, neck=62, head=(6, 0, -4), arms=ARM_SPREAD,
                       tail=(70, 0, 0))
    fall = rear_pose(body=-20, by=0.0, chest=6, neck=34, head=(-8, 0, -2), arms=([-14, 0, 6], [0, 0, 0], [5, 0, 0]),
                     tail=(30, 0, 0), tip=(10, 0, 0))
    frames = [(0, start, None), (0.07, wind, E_OUT), (0.13, thrust, E_IN), (0.21, spread, E_OUT), (0.34, fall, E_IN),
              (0.42, LANDING, E_IN), (0.5, STAND, E_IO)]
    bones = timeline(frames)
    # la mâchoire claque : grande ouverte, elle se referme d'un coup sur le jet (léger rebond)
    bones['jaw'] = {
        'rotation': kf((0, [101, 0, 0]), (0.07, [96, 0, 0], E_OUT), (0.14, [-5, 0, 0], E_IN), (0.2, [9, 0, 0], E_OUT),
                       (0.27, [1, 0, 0], E_IO), (0.42, [6, 0, 0], E_OUT), (0.5, [2, 0, 0], E_IO)),
        'position': kf((0, [0, -0.7, -0.5]), (0.07, [0, -0.7, -0.5]), (0.14, [0, 0, 0], E_IN), (0.5, [0, 0, 0])),
    }
    return {'loop': False, 'animation_length': L, 'bones': bones}


def animations():
    return {
        'animation.affame.idle': anim_idle(),
        'animation.affame.run': anim_run(),
        'animation.affame.grab': anim_grab(),
        'animation.affame.throw': anim_throw(),
    }


# ================================================================
def main():
    PARTS.clear()
    build_parts()
    pack()
    geo = build_geometry()
    write(NAME, geo, animations())
    tex, glow = paint()
    tex.save(texture_path(NAME))
    glow.save(os.path.join(os.path.dirname(texture_path(NAME)), f'{NAME}_glow.png'))
    used = max(p.v + p.footprint()[1] for p in PARTS)
    print(f'affame OK : {len(PARTS)} cubes, {len(BONES)} os, texture {TEX}x{TEX} (hauteur utilisée {used})')


if __name__ == '__main__':
    main()
