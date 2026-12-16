"""Le Marionnettiste géant (boss) : il règne sur un théâtre abandonné et descend des cintres.

Une immense tête de poupée en porcelaine fêlée (2,5 blocs), joues peintes délavées, une orbite vide (deux points
rouges tout au fond) et l'autre avec un gros œil de verre qui roule, mâchoire de pantin de ventriloque, perruque de
cheveux noirs emmêlés, couronne de théâtre en carton doré cassée. Sous la tête, au lieu d'un corps : une grande croix
de marionnettiste en bois sculpté (4 blocs d'envergure) et HUIT longs bras de bois articulés (4 segments, rotules en
boules) terminés par des mains de pantin gantées de blanc sale. Sous la croix pendent des lambeaux de rideau de scène,
de vieilles cordes (dont un nœud coulant) et deux petits pantins accrochés par des fils : une ballerine (la tête
montée à l'envers) et un soldat de bois manchot. Rien ne touche le sol.

Même identité que le petit Marionnettiste (tools/make_marionnettiste.py), en géant.

Os repères vides : eyes (entre les yeux), string1..string8 (bout de chaque main), string_up (sommet du mât).
Os en plus de la liste : shard (éclat du front, côté orbite vide, qui se détache à la mort), puppetN_* (membres).

Écrit geo/entity/marionnettiste_geant.geo.json, animations/entity/marionnettiste_geant.animation.json,
textures/entity/marionnettiste_geant.png et marionnettiste_geant_glow.png (256x256, 1 texel par pixel de modèle).

Usage : python tools/make_marionnettiste_geant.py
Aperçu : python tools/geo_preview.py marionnettiste_geant --anim animation.marionnettiste_geant.idle --times 0,1,2,3
"""
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from geo_kit import box_regions, bone, cube, faces, geometry, kf, texture_path, write  # noqa: E402
from pixels import Canvas, clamp, hexc, jitter, mix, new_rng  # noqa: E402

NAME = 'marionnettiste_geant'
TW = TH = 256

BONES = []
PARTS = []


def B(name, parent, pivot, rot=None):
    BONES.append({'name': name, 'parent': parent, 'pivot': [round(v, 3) for v in pivot], 'rot': rot})


def P(bone_name, tag, origin, size, mat, uvd=None, rot=None, piv=None):
    if uvd is None:
        uvd = tuple(max(1, math.ceil(s - 0.01)) for s in size)
    PARTS.append({'bone': bone_name, 'tag': tag, 'origin': [round(v, 3) for v in origin], 'size': list(size),
                  'uvd': tuple(uvd), 'mat': mat, 'rot': rot, 'piv': piv})


# ---------------------------------------------------------------- bras
# (point d'attache, lacet, t1, t2, t3, t4) : t = angle de chaque segment depuis la verticale basse (positif = vers
# l'extérieur dans la direction du lacet). Valeurs du côté droit (X négatif) ; les bras pairs sont les miroirs.
ARM_DEF = {
    'arm1': ((-16.5, 41.5, -22.5), 44, 140, 62, 20, 0),
    'arm3': ((-33, 45, -1.5), 72, 145, 60, 18, -2),
    'arm5': ((-33, 45, 1.5), 108, 142, 58, 16, -2),
    'arm7': ((-16.5, 41.5, 22.5), 148, 134, 56, 14, 2),
}
L1, L2, L3, L4 = 16, 20, 16, 5
ARMS = {}
for _n, (_a, _yaw, *_t) in ARM_DEF.items():
    ARMS[_n] = (_a, _yaw, tuple(_t))
    _m = 'arm' + str(int(_n[3:]) + 1)
    ARMS[_m] = ((-_a[0], _a[1], _a[2]), -_yaw, tuple(_t))
ARM_NAMES = ['arm%d' % i for i in range(1, 9)]
SEGS = ('', '_b', '_c', '_hand')


def is_left(name):
    return int(name[3]) % 2 == 0


def rest_rel(name, pose=None):
    """Rotations locales des 4 os d'un bras pour une pose (lacet, t1..t4) donnée côté droit."""
    _, yaw0, t0 = ARMS[name]
    yaw, t1, t2, t3, t4 = pose if pose else (abs(yaw0), *t0)
    s = -1 if is_left(name) else 1
    return [[-t1, s * yaw, 0], [t1 - t2, 0, 0], [t2 - t3, 0, 0], [t3 - t4, 0, 0]]


# ---------------------------------------------------------------- géométrie
def build():
    B('root', None, [0, 0, 0])

    # --- la croix : barre de 4 blocs (pommeaux compris), barre avant-arrière, traverses en T, moyeu sculpté,
    # mât de suspension derrière la tête, collerette de velours sous le menton
    B('cross', 'root', [0, 45, 0])
    P('cross', 'hub', [-5, 40, -5], [10, 8, 10], 'hub')
    P('cross', 'bar_r', [-30, 43, -2], [25, 4, 4], 'bar_x')
    P('cross', 'bar_l', [5, 43, -2], [25, 4, 4], 'bar_x')
    P('cross', 'knob_r', [-36, 41.5, -3.5], [6, 7, 7], 'knob')
    P('cross', 'knob_l', [30, 41.5, -3.5], [6, 7, 7], 'knob')
    P('cross', 'bar_f', [-8, 43, -15], [16, 4, 4], 'bar_x', rot=[0, 90, 0], piv=[0, 45, -13])
    P('cross', 'bar_b', [-8, 43, 11], [16, 4, 4], 'bar_x', rot=[0, 90, 0], piv=[0, 45, 13])
    P('cross', 't_front', [-19, 40, -24], [38, 3, 3], 'bar_t')
    P('cross', 't_back', [-19, 40, 21], [38, 3, 3], 'bar_t')
    P('cross', 'mast', [-1.5, 44, 18], [3, 58, 3], 'mast')
    P('cross', 'ring', [-3, 101, 18.5], [6, 6, 2], 'ring')
    P('cross', 'ruff', [-12, 44.5, -9], [24, 3, 20], 'ruff')
    B('string_up', 'cross', [0, 107, 19.5])

    # --- rideau de scène en lambeaux, cordes, nœud coulant
    B('curtain', 'cross', [0, 42, 0])
    P('curtain', 'c_front', [-13, 11, -9], [26, 31, 1], 'velvet_f', rot=[-5, 0, 0], piv=[0, 42, -8.5])
    P('curtain', 'c_back', [-12, 6, 8], [24, 36, 1], 'velvet_b', rot=[6, 0, 0], piv=[0, 42, 8.5])
    P('curtain', 'c_side_r', [-21.5, 13, -0.5], [16, 29, 1], 'velvet_f', rot=[0, 90, 6], piv=[-13.5, 42, 0])
    P('curtain', 'c_side_l', [5.5, 15, -0.5], [16, 27, 1], 'velvet_f', rot=[0, 90, -6], piv=[13.5, 42, 0])
    P('curtain', 'c_drape', [-29, 4, -0.5], [6, 39, 1], 'velvet_f', rot=[0, 0, -4], piv=[-26, 43, 0])
    P('curtain', 'rope1', [-21, 2, 0.5], [1, 41, 1], 'rope', rot=[3, 0, 5], piv=[-20.5, 43, 1])
    P('curtain', 'rope2', [20, 12, -1.5], [1, 31, 1], 'rope', rot=[-2, 0, -3], piv=[20.5, 43, -1])
    P('curtain', 'rope3', [25.5, 18, 0], [1, 25, 1], 'rope', rot=[0, 0, 4], piv=[26, 43, 0.5])
    P('curtain', 'noose', [23.5, 11, -0.5], [5, 7, 1], 'noose', rot=[0, 0, 4], piv=[26, 43, 0.5])

    # --- la tête : crâne + masque de face en morceaux (vrais trous d'orbites), éclat du front à part (shard)
    B('head', 'cross', [0, 48, 0])
    P('head', 'core', [-15, 48, -10], [30, 39, 22], 'core')
    P('head', 'forehead_l', [-1, 70, -14], [17, 17, 4], 'mask')
    P('head', 'bridge', [-5, 62, -14], [10, 8, 4], 'mask')
    P('head', 'rim_l', [13, 62, -14], [3, 8, 4], 'mask')
    P('head', 'cheeks', [-15, 55, -14], [30, 7, 4], 'mask')
    P('head', 'low_r', [-13, 48, -14], [6, 7, 4], 'mask')
    P('head', 'low_l', [7, 48, -14], [6, 7, 4], 'mask')
    P('head', 'nose', [-2, 58, -16], [4, 7, 2], 'mask')
    B('shard', 'head', [-8, 70, -12])
    P('shard', 'forehead_r', [-16, 70, -14], [15, 17, 4], 'mask')
    P('shard', 'rim_r', [-16, 62, -14], [3, 8, 4], 'mask')
    B('jaw', 'head', [0, 55, -8])
    P('jaw', 'jaw', [-7, 44, -14.5], [14, 11, 5], 'mask')
    B('eye', 'head', [9, 66, -11.5])
    P('eye', 'glass_eye', [5.5, 62.5, -15], [7, 7, 7], 'glass_eye')
    B('eyes', 'head', [0, 66, -14])

    # --- perruque emmêlée
    B('wig', 'head', [0, 87, 2])
    P('wig', 'cap', [-17, 85, -15], [34, 6, 30], 'hair_cap')
    P('wig', 'side_r', [-30, 42, -1], [26, 45, 4], 'hair', rot=[0, 90, 5], piv=[-17, 87, 1])
    P('wig', 'side_l', [4.5, 46, -0.5], [25, 41, 4], 'hair', rot=[0, 90, -4], piv=[17, 87, 1.5])
    P('wig', 'back', [-17, 35, 12], [34, 52, 4], 'hair')
    P('wig', 'bang', [3, 71, -16], [6, 16, 1], 'hair', rot=[0, 0, 9], piv=[6, 87, -15.5])
    P('wig', 'lock', [-18.5, 22, -14], [3, 26, 2], 'hair', rot=[-4, 0, -6], piv=[-17, 48, -13])
    P('wig', 'lock2', [15, 30, -14.5], [3, 22, 2], 'hair', rot=[-3, 0, 7], piv=[16.5, 52, -13.5])

    # --- couronne de théâtre en carton doré, de travers, une pointe pliée
    B('crown', 'wig', [0, 91, 0], rot=[-7, 12, 13])
    P('crown', 'band_f', [-12, 91, -11], [24, 8, 1], 'crown')
    P('crown', 'band_b', [-12, 91, 10], [24, 8, 1], 'crown')
    P('crown', 'band_r', [-21.5, 91, -0.5], [20, 8, 1], 'crown', rot=[0, 90, 0], piv=[-11.5, 91, 0])
    P('crown', 'band_l', [1.5, 91, -0.5], [20, 8, 1], 'crown', rot=[0, 90, 0], piv=[11.5, 91, 0])
    P('crown', 'bent', [2, 96, -11.5], [6, 7, 1], 'crown_spike', rot=[-38, 0, -24], piv=[5, 96, -11])

    # --- les huit bras
    for name in ARM_NAMES:
        (px, py, pz), yaw, t = ARMS[name]
        r = rest_rel(name)
        B(name, 'cross', [px, py, pz], rot=r[0])
        if name in ('arm1', 'arm2', 'arm7', 'arm8'):
            P(name, name + '_j0', [px - 2.5, py - 2.5, pz - 2.5], [5, 5, 5], 'ball')
        P(name, name + '_r1', [px - 1.5, py - L1, pz - 1.5], [3, L1, 3], 'rod')
        y2 = py - L1
        B(name + '_b', name, [px, y2, pz], rot=r[1])
        P(name + '_b', name + '_j1', [px - 2.25, y2 - 2.25, pz - 2.25], [4.5, 4.5, 4.5], 'ball', uvd=(5, 5, 5))
        P(name + '_b', name + '_r2', [px - 1.3, y2 - L2, pz - 1.3], [2.6, L2, 2.6], 'rod', uvd=(3, L2, 3))
        y3 = y2 - L2
        B(name + '_c', name + '_b', [px, y3, pz], rot=r[2])
        P(name + '_c', name + '_j2', [px - 2, y3 - 2, pz - 2], [4, 4, 4], 'ball')
        P(name + '_c', name + '_r3', [px - 1.1, y3 - L3, pz - 1.1], [2.2, L3, 2.2], 'rod', uvd=(2, L3, 2))
        y4 = y3 - L3
        B(name + '_hand', name + '_c', [px, y4, pz], rot=r[3])
        P(name + '_hand', name + '_j3', [px - 1.75, y4 - 1.75, pz - 1.75], [3.5, 3.5, 3.5], 'ball', uvd=(4, 4, 4))
        P(name + '_hand', name + '_r4', [px - 1, y4 - L4, pz - 1], [2, L4, 2], 'rod')
        yh = y4 - L4
        P(name + '_hand', name + '_cuff', [px - 2.5, yh - 2.5, pz - 2.5], [5, 3, 5], 'cuff')
        P(name + '_hand', name + '_glove', [px - 2.25, yh - 10, pz - 1.25], [4.5, 7.5, 2.5], 'glove', uvd=(5, 8, 3))
        B('string' + name[3], name + '_hand', [px, yh - 10, pz])

    # --- les deux pantins, pendus au T avant par un fil
    # 1. ballerine : tête montée à l'envers, tutu rose sale, une jambe repliée
    B('puppet1', 'cross', [-9, 40, -22.5])
    P('puppet1', 'p1_string', [-9.15, 27, -22.65], [0.3, 13, 0.3], 'string', uvd=(1, 13, 1))
    P('puppet1', 'p1_torso', [-10.5, 16, -23.5], [3, 7, 2], 'bodice')
    P('puppet1', 'p1_tutu', [-12.5, 15, -25.5], [7, 2, 6], 'tutu')
    B('puppet1_head', 'puppet1', [-9, 23, -22.5], rot=[0, 180, 8])
    P('puppet1_head', 'p1_head', [-11, 23, -24.5], [4, 4, 4], 'p1_head')
    B('puppet1_arms', 'puppet1', [-9, 22, -22.5])
    P('puppet1_arms', 'p1_arms', [-13.5, 21.5, -23], [9, 1, 1], 'porcelain_small')
    B('puppet1_leg_r', 'puppet1', [-9.75, 16, -22.5])
    P('puppet1_leg_r', 'p1_leg_r', [-10.5, 8, -23], [1.5, 8, 1], 'tights', uvd=(2, 8, 1))
    B('puppet1_leg_l', 'puppet1', [-8.25, 16, -22.5], rot=[-50, 0, 0])
    P('puppet1_leg_l', 'p1_leg_l', [-9, 8, -23], [1.5, 8, 1], 'tights', uvd=(2, 8, 1))
    # 2. soldat de bois : shako, habit rouge, un seul bras
    B('puppet2', 'cross', [9, 40, -22.5])
    P('puppet2', 'p2_string', [8.85, 31, -22.65], [0.3, 9, 0.3], 'string', uvd=(1, 9, 1))
    P('puppet2', 'p2_torso', [7, 15, -23.75], [4, 7, 2.5], 'coat', uvd=(4, 7, 3))
    B('puppet2_head', 'puppet2', [9, 22, -22.5], rot=[10, -15, -6])
    P('puppet2_head', 'p2_head', [7, 22, -24.5], [4, 4, 4], 'p2_head')
    P('puppet2_head', 'p2_shako', [7.5, 26, -24], [3, 5, 3], 'shako')
    B('puppet2_arm', 'puppet2', [11.5, 21.5, -22.5], rot=[0, 0, 12])
    P('puppet2_arm', 'p2_arm', [11, 15, -23.1], [1.2, 7, 1.2], 'coat_arm', uvd=(2, 7, 2))
    B('puppet2_leg_r', 'puppet2', [8, 15, -22.5])
    P('puppet2_leg_r', 'p2_leg_r', [7.2, 7, -23.3], [1.6, 8, 1.6], 'trousers', uvd=(2, 8, 2))
    B('puppet2_leg_l', 'puppet2', [10, 15, -22.5], rot=[0, 0, -8])
    P('puppet2_leg_l', 'p2_leg_l', [9.2, 7, -23.3], [1.6, 8, 1.6], 'trousers', uvd=(2, 8, 2))


# ---------------------------------------------------------------- UV
def pack():
    """Rangement « ligne d'horizon » (la plus haute zone d'abord, posée le plus haut possible dans la texture)."""
    def fp(p):
        w, h, d = p['uvd']
        return 2 * d + 2 * w, d + h
    orders = [lambda p: (-fp(p)[1], -fp(p)[0]), lambda p: (-fp(p)[0], -fp(p)[1]),
              lambda p: (-fp(p)[0] * fp(p)[1], 0), lambda p: (-max(fp(p)), 0)]
    best_top, best_uv = None, None
    for key in orders:
        sky = [0] * TW
        uv = {}
        for p in sorted(PARTS, key=key):
            fw, fh = fp(p)
            best = None
            for x in range(0, TW - fw + 1):
                y = max(sky[x:x + fw])
                if best is None or y < best[0]:
                    best = (y, x)
            y, x = best
            uv[p['tag']] = (x, y)
            for k in range(x, x + fw):
                sky[k] = y + fh
        if best_top is None or max(sky) < best_top:
            best_top, best_uv = max(sky), uv
    if best_top > TH:
        raise SystemExit(f'texture trop petite : {best_top} > {TH}')
    for p in PARTS:
        p['uv'] = best_uv[p['tag']]
    return best_top


def regions(p):
    return box_regions(p['uv'][0], p['uv'][1], *p['uvd'])


def part(tag):
    return next(p for p in PARTS if p['tag'] == tag)


def geo_json():
    bones = []
    for b in BONES:
        cubes = [cube(p['origin'], p['size'], faces(p['uv'][0], p['uv'][1], *p['uvd']), rotation=p['rot'], pivot=p['piv'])
                 for p in PARTS if p['bone'] == b['name']]
        bones.append(bone(b['name'], b['pivot'], parent=b['parent'], cubes=cubes or None,
                          rotation=[round(v, 3) for v in b['rot']] if b['rot'] else None))
    return geometry('geometry.' + NAME, TW, TH, bones, visible=(10, 9, 3))


# ---------------------------------------------------------------- textures
C = hexc
DARK, DARK_LO, DARK_HI = C('#4a2e1f'), C('#1f120a'), C('#74503a')       # noyer sculpté de la croix
PALE, PALE_LO, PALE_HI = C('#a68660'), C('#5e4a32'), C('#cfb58c')       # bois clair des bras
BALL, BALL_LO, BALL_HI = C('#6a4a2e'), C('#2a180c'), C('#b08a5c')
VELV, VELV_LO, VELV_HI = C('#6e0d18'), C('#230307'), C('#a8303e')
GOLD, GOLD_LO, GOLD_HI = C('#a8873a'), C('#56421a'), C('#e6cb72')
CARD = C('#857660')
STRING, STRING_LO = C('#ddd6c6'), C('#8e877a')
ROPE, ROPE_LO, ROPE_HI = C('#7d6a48'), C('#3e3222'), C('#a8946a')
IRON, IRON_HI = C('#2e2d31'), C('#6c6a70')
HAIR, HAIR_LO, HAIR_HI, HAIR_GREY = C('#141012'), C('#060405'), C('#3d3337'), C('#6e686a')
PORC, PORC_LO, PORC_HI, PORC_OLD = C('#ebe4d4'), C('#9d968b'), C('#fffbf2'), C('#cdbf9f')
GRIME, RUST = C('#5e4d3d'), C('#4a100a')
BLUSH, LIP, LIP_LO, LIP_HI = C('#d7838a'), C('#a01522'), C('#4a060c'), C('#d84a55')
BROW, LASH, CRACK, HOLLOW = C('#2e1d16'), C('#120a08'), C('#1c1512'), C('#120c0a')
SOCKET, MOUTH, TOOTH = C('#030202'), C('#1d0306'), C('#d9cfb0')
GLOVE, GLOVE_LO, GLOVE_HI, STITCH = C('#d6cfbe'), C('#8a8070'), C('#f0ebdf'), C('#3b332a')
SCLERA, VEIN, IRIS, IRIS_LO, PUPIL = C('#e8e2d6'), C('#a8323a'), C('#8fc4ea'), C('#3e6f9a'), C('#05070a')
GLOW_BLUE, GLOW_RED = (176, 222, 255, 255), (255, 36, 20, 255)
CLEAR = (0, 0, 0, 0)
SIDES = ('north', 'south', 'east', 'west')
FACE_K = {'north': 1.0, 'south': 0.93, 'east': 0.88, 'west': 0.88, 'up': 1.08, 'down': 0.66}

# Visage : coordonnées du modèle (x de -16 à 16, y de 44 à 87). Orbite vide côté x < 0, œil de verre côté x > 0.
ORBIT_R = (-13, -5, 62, 70)
ORBIT_L = (5, 13, 62, 70)


def shade(col, k):
    return (clamp(col[0] * k), clamp(col[1] * k), clamp(col[2] * k), col[3] if len(col) > 3 else 255)


def line_cells(pts):
    out = set()
    for (x0, y0), (x1, y1) in zip(pts, pts[1:]):
        n = int(max(abs(x1 - x0), abs(y1 - y0)) * 2) + 1
        for i in range(n + 1):
            t = i / n
            out.add((math.floor(x0 + (x1 - x0) * t), math.floor(y0 + (y1 - y0) * t)))
    return out


# La grande fêlure : du sommet du front, le long de la cassure de l'éclat (x = -1), jusqu'à l'orbite vide,
# puis de l'orbite à la commissure et sur le côté de la mâchoire. Fêlures rayonnantes autour du point d'impact.
CRACKS = line_cells([(0.5, 86.5), (-0.5, 84.5), (0.4, 82.5), (-0.6, 80), (-0.5, 77.5), (0.3, 75), (-0.6, 72.5),
                     (-1.5, 70.5), (-2.5, 68.5), (-4, 66.5), (-5, 65.5)])
CRACKS |= line_cells([(-12.5, 61.5), (-12, 59.5), (-10.5, 57.5), (-8.5, 55.5), (-7.5, 53), (-8.5, 50.5), (-9.5, 48)])
CRACKS |= line_cells([(-0.5, 79), (-4.5, 80.5), (-8, 83.5), (-11.5, 84.5), (-14.5, 86.5)])
CRACKS |= line_cells([(13.5, 61.5), (14.5, 58), (15.5, 56.5)])
CHIPS = {(-2, 78), (-1, 78), (-2, 77), (-3, 79), (15, 86), (14, 86), (15, 85), (-16, 52), (-16, 51), (-15, 51)}
TEARS = [(-11, 61, 48, 0.9), (-9, 61, 51, 0.8), (-7, 61, 55, 0.6), (-12, 61, 54, 0.6), (9, 61, 57, 0.3)]


def face_px(x, y, rng):
    """Couleur de la porcelaine peinte au point (x, y) de la face (centre du texel)."""
    ix, iy = math.floor(x), math.floor(y)
    ax = abs(x) / 16.0
    n = math.sin(x * 0.61 + y * 0.27) * math.sin(y * 0.83 - x * 0.19) + 0.5 * math.sin(x * 1.7 - y * 1.3)
    base = mix(PORC, PORC_LO, 0.04 + 0.32 * ax ** 2.2 + 0.1 * max(0, (y - 82) / 5))
    base = mix(base, PORC_OLD, 0.15 + 0.1 * n)
    base = mix(base, GRIME, max(0, 0.12 * n))
    # crasse qui a coulé en traînées verticales
    for sx, k in ((-15, 0.2), (-3, 0.12), (3.5, 0.15), (11, 0.12), (15, 0.25)):
        if ix == math.floor(sx) and y < 84:
            base = mix(base, GRIME, k * (0.5 + 0.5 * math.sin(y * 0.4 + sx)))
    # larmes de rouille sous les orbites
    for tx, y0, y1, k in TEARS:
        if ix == tx and y1 <= y <= y0:
            f = (y - y1) / max(1, y0 - y1)
            base = mix(base, RUST, k * (0.35 + 0.65 * f))
        elif abs(ix - tx) == 1 and y1 + 3 <= y <= y0:
            base = mix(base, RUST, k * 0.18)
    # joues peintes, délavées et tachées
    for cx in (-10, 10):
        d = math.hypot(x - cx, (y - 57.5) * 1.15)
        if d < 5.2:
            f = (1 - d / 5.2) ** 0.8 * (0.5 + 0.18 * math.sin(x * 2.1 + y * 1.7))
            base = mix(base, BLUSH, f)
    # sourcils peints, très hauts : l'un arqué (côté œil), l'autre tombant (côté orbite vide)
    for cx, lift, tilt in ((9.5, 2.0, 0.0), (-9.5, 0.0, -0.22)):
        u = (x - cx) / 5.8
        if abs(u) <= 1:
            yc = 77 + lift + 2.6 * (1 - u * u) + tilt * (x - cx)
            th = 1.05 if abs(u) < 0.55 else 0.6
            if abs(y - yc) < th and not (cx < 0 and 0.2 < u < 0.4):
                base = mix(base, BROW, 0.95 - 0.3 * abs(u))
    # cils peints autour des orbites, ombre à paupière
    for (x0, x1, y0, y1) in (ORBIT_R, ORBIT_L):
        if x0 <= x <= x1 and y1 <= y < y1 + 2:
            if (ix % 2 == 0) == (y < y1 + 1) or y < y1 + 1:
                base = mix(base, LASH, 0.8 if y < y1 + 1 else 0.6)
        if x0 - 1 <= x <= x1 + 1 and y1 + 2 <= y < y1 + 3.2:
            base = mix(base, C('#8c7a8a'), 0.35)
        if x0 <= x <= x1 and y0 - 1 <= y < y0:
            base = mix(base, LASH, 0.65 if ix % 2 == 0 else 0.15)
        if (x0 - 2 <= x < x0 or x1 < x <= x1 + 2) and y0 <= y <= y1:
            base = mix(base, C('#8c7a8a'), 0.3)
    # nez : bout rosé
    if -2 <= x <= 2 and 58 <= y <= 60:
        base = mix(base, BLUSH, 0.4)
    # bouche peinte : lèvre du haut en arc de cupidon (lèvre du bas sur la mâchoire)
    if abs(x) < 6.5 and 55 <= y < 57:
        base = LIP if y >= 56 else mix(LIP, LIP_LO, 0.55)
        if y >= 56 and abs(x) < 1.2:
            base = mix(LIP, LIP_LO, 0.3)
    if 1.2 < abs(x) < 4.8 and 57 <= y < 58:
        base = mix(LIP, base, 0.15)
    if abs(x) < 5.5 and 53 <= y < 55:
        base = mix(LIP, LIP_LO, 0.35) if y >= 54 else mix(LIP, LIP_HI, 0.3 if abs(x) < 2 else 0.0)
    if abs(x) < 4 and 52 <= y < 53:
        base = mix(base, LIP_LO, 0.3)
    # sillons de pantin aux commissures (le long des fentes de la mâchoire)
    if (abs(ix + 0.5) in (7.5,)) and 44 <= y < 56:
        base = mix(base, CRACK, 0.85)
    if (abs(ix + 0.5) in (6.5,)) and 44 <= y < 55:
        base = mix(base, PORC_LO, 0.4)
    if abs(x + 0.0) > 6 and abs(x) < 7 and y < 55:
        base = mix(base, PORC_LO, 0.25)
    # écaille : éclats manquants
    if (ix, iy) in CHIPS:
        return jitter(HOLLOW, 2, rng)
    if (ix, iy) in CRACKS:
        return jitter(CRACK, 2, rng)
    if (ix - 1, iy) in CRACKS:
        base = mix(base, PORC_HI, 0.45)
    elif (ix + 1, iy) in CRACKS or (ix, iy + 1) in CRACKS:
        base = mix(base, PORC_LO, 0.35)
    return jitter(base, 2, rng)


class Painter:
    def __init__(self):
        self.c = Canvas(TW, TH)
        self.glow = Canvas(TW, TH)
        self.rng = new_rng(6612)

    def px(self, p, face, x, y, col):
        fx, fy, w, h = regions(p)[face]
        if 0 <= x < w and 0 <= y < h:
            self.c.set(fx + x, fy + y, col)

    def gpx(self, p, face, x, y, col):
        fx, fy, w, h = regions(p)[face]
        if 0 <= x < w and 0 <= y < h:
            self.glow.set(fx + x, fy + y, col)

    def blend(self, p, face, x, y, col, t):
        fx, fy, w, h = regions(p)[face]
        if 0 <= x < w and 0 <= y < h:
            old = self.c.get(fx + x, fy + y)
            if old[3]:
                self.c.set(fx + x, fy + y, mix(old, col, t))

    def size(self, p, face):
        return regions(p)[face][2:]

    def fill(self, p, fn):
        for face, (fx, fy, w, h) in regions(p).items():
            for y in range(h):
                for x in range(w):
                    col = fn(face, x, y, w, h)
                    self.c.set(fx + x, fy + y, col if col is not None else CLEAR)

    # -- bois
    def wood(self, p, base, lo, hi, axis, grime=0.45, cracks=1, knots=1):
        rng = self.rng
        for face, (fx, fy, w, h) in regions(p).items():
            ph = rng.random() * 6.3
            along_x = (axis == 'x' and face in ('north', 'south', 'up', 'down')) or (axis == 'z' and face in ('east', 'west'))
            end_grain = (axis == 'x' and face in ('east', 'west')) or (axis == 'z' and face in ('north', 'south')) or \
                        (axis == 'y' and face in ('up', 'down'))
            for y in range(h):
                for x in range(w):
                    if end_grain:
                        r = math.hypot(x - (w - 1) / 2, y - (h - 1) / 2)
                        f = math.sin(r * 2.4 + ph)
                    elif along_x:
                        f = 0.65 * math.sin(y * 2.3 + ph + 0.12 * x) + 0.35 * math.sin(x * 0.31 + ph * 2)
                    else:
                        f = 0.65 * math.sin(x * 2.3 + ph + 0.12 * y) + 0.35 * math.sin(y * 0.31 + ph * 2)
                    col = mix(base, hi, f * 0.3) if f > 0 else mix(base, lo, -f * 0.4)
                    n = w if along_x else h
                    t = x if along_x else y
                    if not end_grain and n > 3 and (t == 0 or t == n - 1):
                        col = mix(col, lo, grime)
                    self.c.set(fx + x, fy + y, jitter(shade(col, FACE_K[face]), 3, rng))
            if end_grain:
                continue
            n = w if along_x else h
            for _ in range(cracks if n > 5 else 0):
                a = rng.randrange(1, n - 4)
                b = rng.randrange(h if along_x else w)
                for k in range(rng.randint(2, 5)):
                    xx, yy = (a + k, b) if along_x else (b, a + k)
                    self.blend(p, face, xx, yy, lo, 0.75)
            for _ in range(knots if n > 6 and rng.random() < 0.6 else 0):
                a, b = rng.randrange(2, n - 2), rng.randrange(h if along_x else w)
                xx, yy = (a, b) if along_x else (b, a)
                self.blend(p, face, xx, yy, lo, 0.85)

    def carve(self, p, axis):
        """Moulure torsadée sculptée le long d'une barre, restes de dorure au fond des creux."""
        for face, (fx, fy, w, h) in regions(p).items():
            along_x = (axis == 'x' and face in ('north', 'south', 'up', 'down')) or (axis == 'z' and face in ('east', 'west'))
            if face in ('down',) or not (along_x or axis == 'y'):
                continue
            n, m = (w, h) if along_x else (h, w)
            for a in range(n):
                for b in range(m):
                    if (a + b) % 4 == 0:
                        xx, yy = (a, b) if along_x else (b, a)
                        self.blend(p, face, xx, yy, DARK_LO, 0.55)
                        if self.rng.random() < 0.35:
                            self.blend(p, face, xx, yy, GOLD, 0.7)
                    elif (a + b) % 4 == 1:
                        xx, yy = (a, b) if along_x else (b, a)
                        self.blend(p, face, xx, yy, DARK_HI, 0.3)

    def bar_x(self, p):
        self.wood(p, DARK, DARK_LO, DARK_HI, 'x', grime=0.35, cracks=3, knots=1)
        self.carve(p, 'x')
        w = self.size(p, 'north')[0]
        for face in ('north', 'south'):   # bagues dorées
            for x in (2, 3, w - 4, w - 3):
                for y in range(4):
                    self.blend(p, face, x, y, GOLD_HI if x % 2 else GOLD, 0.75)

    def bar_z(self, p):
        self.wood(p, DARK, DARK_LO, DARK_HI, 'z', grime=0.35, cracks=2)
        self.carve(p, 'z')

    def bar_t(self, p):
        self.wood(p, mix(DARK, DARK_HI, 0.2), DARK_LO, DARK_HI, 'x', grime=0.4, cracks=3)
        w = self.size(p, 'north')[0]
        for face in ('north', 'south', 'up'):
            for x in (0, 1, w - 2, w - 1):
                for y in range(3):
                    self.blend(p, face, x, y, VELV_HI, 0.5)
            for x in range(4, w - 4, 6):
                self.px(p, face, x, 1, IRON_HI)

    def knob(self, p):
        """Pommeau sculpté : bois sombre, collier doré, sculpté en bouton de fleur."""
        rng = self.rng
        for face, (fx, fy, w, h) in regions(p).items():
            for y in range(h):
                for x in range(w):
                    r = math.hypot(x - (w - 1) / 2, y - (h - 1) / 2) / (w / 2)
                    col = mix(DARK_HI, DARK_LO, min(1, r * 0.9))
                    if face in SIDES and y in (1, h - 2):
                        col = mix(GOLD, GOLD_HI if x % 2 else GOLD_LO, 0.4)
                    elif face in SIDES and (x + y) % 3 == 0 and 2 <= y <= h - 3:
                        col = mix(col, DARK_LO, 0.5)
                    self.c.set(fx + x, fy + y, jitter(shade(col, FACE_K[face]), 3, rng))

    def hub(self, p):
        self.wood(p, mix(DARK, DARK_LO, 0.25), DARK_LO, DARK_HI, 'y', grime=0.3, cracks=1)
        for face in SIDES:   # rosace sculptée dorée, clous aux coins
            w, h = self.size(p, face)
            cx, cy = (w - 1) / 2, (h - 1) / 2
            for y in range(h):
                for x in range(w):
                    r = math.hypot(x - cx, y - cy)
                    a = math.atan2(y - cy, x - cx)
                    if r < 3.2 and math.cos(a * 6) > 0.2 and r > 1:
                        self.blend(p, face, x, y, GOLD, 0.65)
                    elif r <= 1:
                        self.blend(p, face, x, y, VELV, 0.7)
            for x, y in ((0, 0), (w - 1, 0), (0, h - 1), (w - 1, h - 1)):
                self.px(p, face, x, y, IRON_HI)

    def mast(self, p):
        self.wood(p, DARK, DARK_LO, DARK_HI, 'y', grime=0.3, cracks=3, knots=2)

    def ring(self, p):
        def fn(face, x, y, w, h):
            if face in ('north', 'south') and 1 <= x <= w - 2 and 1 <= y <= h - 2:
                return None
            return jitter(mix(IRON, IRON_HI, 0.5 if (x + y) % 3 == 0 else 0.1), 3, self.rng)
        self.fill(p, fn)

    def ruff(self, p):
        rng = self.rng

        def fn(face, x, y, w, h):
            pleat = (x % 2 == 0) if face != 'up' else ((x + y) % 2 == 0)
            col = mix(VELV, VELV_HI if pleat else VELV_LO, 0.45)
            if face in SIDES and y == h - 1:
                col = mix(GOLD, GOLD_LO, 0.5 * (x % 2))
            if face in SIDES and y == 0 and x % 3 == 0:
                return None
            return jitter(shade(col, FACE_K[face]), 3, rng)
        self.fill(p, fn)

    # -- velours
    def velvet(self, p, outer, inner, ragged=0.5):
        rng = self.rng
        for face, (fx, fy, w, h) in regions(p).items():
            ph = rng.random() * 6.3
            for y in range(h):
                for x in range(w):
                    f = 0.6 * math.sin(x * 1.2 + ph + 0.08 * y) + 0.4 * math.sin(x * 0.55 + ph * 1.7)
                    col = mix(VELV, VELV_HI, f * 0.6) if f > 0 else mix(VELV, VELV_LO, -f * 0.65)
                    col = mix(col, VELV_LO, 0.3 * y / max(1, h - 1))
                    if face == inner:
                        col = mix(col, VELV_LO, 0.4)
                    if rng.random() < 0.05:
                        col = mix(col, C('#6a5a55'), 0.35)
                    self.c.set(fx + x, fy + y, jitter(shade(col, FACE_K[face]), 3, rng))
            if face in SIDES and h > 4:
                for x in range(w):
                    self.px(p, face, x, 0, jitter(mix(GOLD, GOLD_LO, 0.5 * (x % 2)), 4, rng))
                    self.px(p, face, x, 1, jitter(mix(GOLD, VELV, 0.5 if x % 2 else 0.2), 4, rng))
        horiz = outer in ('north', 'south')
        fa, fb = ('north', 'south') if horiz else ('east', 'west')
        w, h = self.size(p, fa)
        cut = [0] * w
        x = 0
        while x < w:   # bas déchiqueté par lanières
            run = rng.randint(1, 3)
            depth = rng.choice((0, 1, 2, 3, 5, 7)) if rng.random() < ragged else 0
            for k in range(run):
                if x + k < w:
                    cut[x + k] = depth + (k % 2)
            x += run
        for x in range(w):
            for k in range(cut[x]):
                self.px(p, fa, x, h - 1 - k, CLEAR)
                self.px(p, fb, w - 1 - x, h - 1 - k, CLEAR)
        if h > 12 and w > 4:   # trous de mites
            for _ in range(2 + w // 8):
                x, y = rng.randrange(1, w - 1), rng.randrange(5, h - 6)
                for dx, dy in ((0, 0), (1, 0), (0, 1)):
                    if rng.random() < 0.8:
                        self.px(p, fa, x + dx, y + dy, CLEAR)
                        self.px(p, fb, w - 1 - x - dx, y + dy, CLEAR)

    def velvet_f(self, p):
        self.velvet(p, 'north', 'south')

    def velvet_b(self, p):
        self.velvet(p, 'south', 'north')

    def velvet_r(self, p):
        self.velvet(p, 'west', 'east')

    def velvet_l(self, p):
        self.velvet(p, 'east', 'west')

    def rope(self, p):
        def fn(face, x, y, w, h):
            f = (y + x * 2) % 3
            col = ROPE_HI if f == 0 else ROPE if f == 1 else ROPE_LO
            if y > h - 3 and face in SIDES:
                col = mix(col, ROPE_HI, 0.3)   # bout effiloché
            return jitter(col, 5, self.rng)
        self.fill(p, fn)

    def noose(self, p):
        def fn(face, x, y, w, h):
            if face in ('north', 'south') and 1 <= x <= w - 2 and 1 <= y <= h - 2 and not (y <= 1 and x == w // 2):
                return None
            f = (y + x * 2) % 3
            return jitter(ROPE_HI if f == 0 else ROPE if f == 1 else ROPE_LO, 5, self.rng)
        self.fill(p, fn)

    def string(self, p):
        self.fill(p, lambda f, x, y, w, h: jitter(mix(STRING, STRING_LO, 0.15 + 0.5 * (self.rng.random() < 0.25)), 4, self.rng))

    # -- bras
    def rod(self, p):
        self.wood(p, PALE, PALE_LO, PALE_HI, 'y', grime=0.55, cracks=2, knots=1)
        h = self.size(p, 'north')[1]
        for face in SIDES:   # bagues de peinture rouge écaillée sous chaque rotule
            for x in range(3):
                for y in (0, 1):
                    if self.rng.random() < 0.75:
                        self.blend(p, face, x, y, VELV_HI, 0.7)
            if h > 10 and self.rng.random() < 0.5:   # fil de pêche enroulé
                yy = self.rng.randrange(4, h - 4)
                for x in range(3):
                    self.blend(p, face, x, yy, STRING, 0.7)

    def ball(self, p):
        for face, (fx, fy, w, h) in regions(p).items():
            for y in range(h):
                for x in range(w):
                    r = math.hypot(x - (w - 1) * 0.35, y - (h - 1) * 0.35) / max(1, w - 1)
                    col = mix(BALL_HI, BALL, min(1, r * 1.4))
                    if r > 0.75:
                        col = mix(col, BALL_LO, 0.55)
                    self.c.set(fx + x, fy + y, jitter(shade(col, FACE_K[face]), 3, self.rng))
        for face in ('east', 'west'):
            w, h = self.size(p, face)
            self.px(p, face, w // 2, h // 2, IRON_HI)

    def cuff(self, p):
        """Revers du gant, retroussé, sale ; liseré grisé."""
        def fn(face, x, y, w, h):
            col = mix(GLOVE, GLOVE_HI, 0.3) if y == 0 else GLOVE if y < h - 1 else GLOVE_LO
            if self.rng.random() < 0.15:
                col = mix(col, GRIME, 0.4)
            return jitter(shade(col, FACE_K[face]), 3, self.rng)
        self.fill(p, fn)

    def glove(self, p):
        """Main de pantin gantée : trois coutures sur le dos, doigts séparés, bouts crasseux, une tache rousse."""
        rng = self.rng
        stain = rng.random() < 0.35

        def fn(face, x, y, w, h):
            col = mix(GLOVE, GLOVE_LO, 0.12 + 0.5 * (y / max(1, h - 1)) ** 2)
            if face in ('north', 'south'):
                if 1 <= y <= 3 and x in (1, 3):
                    col = mix(col, STITCH, 0.75)   # coutures
                if y >= h - 3 and x % 2 == 1:
                    col = mix(col, GLOVE_LO, 0.7)  # séparation des doigts
                if y == h - 1:
                    col = mix(col, GRIME, 0.6)
                if stain and face == 'north' and 3 <= y <= 5 and 1 <= x <= 3 and rng.random() < 0.7:
                    col = mix(col, RUST, 0.55)
            if face == 'down':
                col = mix(GLOVE_LO, GRIME, 0.4)
            if rng.random() < 0.1:
                col = mix(col, GRIME, 0.35)
            return jitter(shade(col, FACE_K[face]), 3, rng)
        self.fill(p, fn)

    # -- tête
    def core(self, p):
        rng = self.rng
        ox, oy = p['origin'][0], p['origin'][1]
        hgt = p['uvd'][1]

        def fn(face, x, y, w, h):
            if face == 'north':
                gx, gy = ox + x + 0.5, oy + hgt - y - 0.5
                x0, x1, y0, y1 = ORBIT_R
                if x0 <= gx <= x1 and y0 <= gy <= y1:   # orbite vide : un puits noir
                    d = math.hypot((gx - (x0 + x1) / 2) / 4, (gy - (y0 + y1) / 2) / 4)
                    return jitter(mix(SOCKET, C('#2a1410'), max(0, d - 0.55) * 0.9), 1, rng)
                if abs(gx) < 7 and 48 <= gy < 55:      # gorge : dents du haut, puis le noir
                    if gy >= 53.0 and abs(gx) < 6:
                        return jitter(TOOTH if math.floor(gx) % 2 == 0 else mix(TOOTH, GRIME, 0.5), 4, rng)
                    return jitter(mix(MOUTH, SOCKET, 0.5 + 0.5 * (gy < 51)), 2, rng)
                x0, x1, y0, y1 = ORBIT_L
                if x0 - 0.5 <= gx <= x1 + 0.5 and y0 - 0.5 <= gy <= y1 + 0.5:   # orbite de l'œil de verre (vide à la mort)
                    return jitter(mix(SOCKET, C('#3a1a14'), 0.3 * (rng.random() < 0.3)), 1, rng)
                if gy < 62 or gx > -1:   # bords du menton (sous le masque rétréci) : porcelaine dans l'ombre
                    return jitter(shade(mix(PORC, PORC_LO, 0.55), 0.8), 3, rng)
                # derrière l'éclat : l'intérieur creux de la tête (visible quand l'éclat tombe)
                col = mix(HOLLOW, C('#3a2c22'), 0.25 * (rng.random() < 0.15))
                if rng.random() < 0.03:
                    col = STRING_LO
                return jitter(col, 2, rng)
            if face == 'down':
                return jitter(mix(PORC_LO, HOLLOW, 0.4), 3, rng)
            return jitter(shade(mix(PORC, PORC_LO, 0.5), FACE_K[face]), 3, rng)
        self.fill(p, fn)
        # deux points rouges tout au fond de l'orbite vide (lumineux)
        for gx in (-10.5, -7.5):
            x, y = int(gx - ox), int(oy + hgt - 66.5)
            self.px(p, 'north', x, y, (255, 70, 50, 255))
            self.gpx(p, 'north', x, y, GLOW_RED)

    def mask(self, p):
        rng = self.rng
        ox, oy, oz = p['origin']
        w, h, d = p['uvd']
        for face, (fx, fy, fw, fh) in regions(p).items():
            for y in range(fh):
                for x in range(fw):
                    if face == 'north':
                        col = face_px(ox + x + 0.5, oy + h - y - 0.5, rng)
                    elif face == 'south':
                        col = jitter(mix(HOLLOW, PORC_LO, 0.25), 2, rng)
                    else:
                        k = {'up': 0.95, 'down': 0.72}.get(face, 0.84)
                        col = jitter(shade(mix(PORC, PORC_LO, 0.35), k), 3, rng)
                    self.c.set(fx + x, fy + y, col)
        tag = p['tag']
        wall = mix(SOCKET, PORC_LO, 0.25)
        # parois des orbites
        if tag in ('rim_r', 'bridge', 'rim_l'):
            for f in ('east', 'west'):
                for yy in range(h):
                    for xx in range(d):
                        self.px(p, f, xx, yy, jitter(mix(wall, SOCKET, 0.2 * xx), 2, rng))
        if tag in ('forehead_r', 'forehead_l'):
            for xx in range(w):
                for zz in range(d):
                    self.px(p, 'down', xx, zz, jitter(wall, 2, rng))
        if tag == 'cheeks':
            for xx in range(w):
                for zz in range(d):
                    self.px(p, 'up', xx, zz, jitter(wall, 2, rng))
                    gx = 16 - xx - 0.5   # dessous de la lèvre du haut : dents
                    if abs(gx) < 6.5:
                        self.px(p, 'down', xx, zz, jitter(TOOTH if zz < 2 and math.floor(gx) % 2 else MOUTH, 3, rng))
        if tag == 'jaw':   # dents du bas sur le dessus de la mâchoire, côtés sombres (fentes de pantin)
            for xx in range(w):
                for zz in range(d):
                    col = TOOTH if zz >= d - 2 and xx % 2 == 0 and 2 <= xx <= w - 3 else MOUTH
                    self.px(p, 'up', xx, zz, jitter(col, 3, rng))
            for f in ('east', 'west'):
                for yy in range(h):
                    for xx in range(d):
                        self.px(p, f, xx, yy, jitter(mix(PORC_LO, CRACK, 0.4), 2, rng))
        if tag in ('forehead_r', 'rim_r'):   # tranche de la cassure (visible quand l'éclat tombe)
            f = 'west' if tag == 'forehead_r' else None
            if f:
                for yy in range(h):
                    for xx in range(d):
                        self.px(p, f, xx, yy, jitter(mix(PORC_OLD, CRACK, 0.25 * (yy % 3 == 0)), 3, rng))

    def glass_eye(self, p):
        """Gros œil de verre : sclère veinée et jaunie, iris bleu pâle lumineux, reflet de verre."""
        rng = self.rng
        for face, (fx, fy, w, h) in regions(p).items():
            for y in range(h):
                for x in range(w):
                    r = math.hypot(x - 3, y - 3)
                    col = mix(SCLERA, C('#b9ad96'), min(1, r / 4.5) ** 2)
                    if rng.random() < 0.12 + 0.1 * (r > 2.5):
                        col = mix(col, VEIN, 0.55)
                    if face == 'north':
                        if r < 1.5:
                            col = PUPIL
                        elif r < 3.1:
                            col = mix(IRIS, IRIS_LO, (r - 1.5) / 1.6 * 0.8 + 0.1 * math.sin(math.atan2(y - 3, x - 3) * 5))
                            self.glow.set(fx + x, fy + y, GLOW_BLUE)
                        elif r < 3.6:
                            col = mix(IRIS_LO, SCLERA, 0.3)
                    self.c.set(fx + x, fy + y, jitter(col, 2, rng))
            if face == 'north':
                self.c.set(fx + 2, fy + 2, (255, 255, 255, 255))   # reflet
                self.glow.set(fx + 2, fy + 2, (230, 245, 255, 255))
                self.glow.set(fx + 3, fy + 3, CLEAR)
            if face == 'south':   # nerf / tige de l'œil mécanique
                self.c.set(fx + 3, fy + 3, IRON)

    def hair(self, p, cap=False):
        """Mèches noires emmêlées, reflets, cheveux gris, bas en pointes inégales et trous."""
        rng = self.rng
        tag = p['tag']
        for face, (fx, fy, w, h) in regions(p).items():
            ph = rng.random() * 9
            clumps, x = [], 0
            while x < w:
                run = rng.randint(1, 3)
                cut = 0 if face in ('up', 'down') else int(max(0, rng.gauss(4, 4)))
                if tag in ('bang', 'lock', 'lock2'):
                    cut = rng.randint(0, 5)
                if cap:
                    cut = rng.choice((0, 0, 1, 2))
                clumps += [cut + rng.randint(0, 1) for _ in range(run)]
                x += run
            for y in range(h):
                for x in range(w):
                    if face in SIDES and y >= h - clumps[x]:
                        self.c.set(fx + x, fy + y, CLEAR)
                        continue
                    if face == 'down' and not cap and rng.random() < 0.35:
                        self.c.set(fx + x, fy + y, CLEAR)
                        continue
                    f = math.sin(x * 1.7 + 0.25 * y * math.sin(x * 0.7 + ph) + ph)
                    col = mix(HAIR, HAIR_HI, 0.5 * f) if f > 0.2 else mix(HAIR, HAIR_LO, 0.6 * (0.2 - f))
                    if rng.random() < 0.006:
                        col = HAIR_GREY
                    if rng.random() < 0.004:
                        col = mix(col, C('#8a857f'), 0.5)   # poussière, toile d'araignée
                    if face in ('south',) and tag in ('side_r', 'side_l'):
                        col = mix(col, HAIR_LO, 0.4)
                    self.c.set(fx + x, fy + y, jitter(shade(col, FACE_K[face]), 2, rng))
            if face in SIDES and h > 10:   # trous dans la masse
                for _ in range(w // 10):
                    x, y = rng.randrange(w), rng.randrange(h // 3, h - 2)
                    self.c.set(fx + x, fy + y, CLEAR)

    def hair_cap(self, p):
        self.hair(p, cap=True)
        rng = self.rng
        w, h = self.size(p, 'north')   # frange : mèches qui tombent sur le haut du front
        for x in range(w):
            if rng.random() < 0.45:
                self.px(p, 'north', x, h - 1, CLEAR)
            if rng.random() < 0.2:
                self.px(p, 'north', x, h - 2, CLEAR)
        w, d = self.size(p, 'up')
        for _ in range(12):   # cheveux gris et nœuds sur le dessus
            self.px(p, 'up', rng.randrange(w), rng.randrange(d), HAIR_GREY if rng.random() < 0.4 else HAIR_HI)

    def crown(self, p, spike_only=False):
        """Carton doré : dorure écaillée (carton gris dessous), pointes découpées, faux joyaux, une pointe arrachée."""
        rng = self.rng
        jewels = [C('#9a1020'), C('#1c6a3a'), C('#2a3f9a')]
        missing = rng.randrange(4)
        for face, (fx, fy, w, h) in regions(p).items():
            long_face = w >= 6 and face in SIDES
            for y in range(h):
                for x in range(w):
                    f = math.sin(x * 0.9 + y * 0.4)
                    col = mix(GOLD, GOLD_HI, 0.4 * f) if f > 0 else mix(GOLD, GOLD_LO, -0.5 * f)
                    if rng.random() < 0.12:
                        col = mix(CARD, GOLD_LO, 0.3)
                    if long_face and y == h - 1:
                        col = GOLD_LO
                    if long_face and not spike_only and y < 4:
                        k = x % 6
                        spike = abs(k - 2.5) <= (y + 0.6) * 0.75
                        if not spike or (x // 6 == missing and y < 3):
                            self.c.set(fx + x, fy + y, CLEAR)
                            continue
                    if spike_only and face in ('north', 'south'):
                        if abs(x - 2.5) > (y + 0.5) * 0.45:
                            self.c.set(fx + x, fy + y, CLEAR)
                            continue
                    self.c.set(fx + x, fy + y, jitter(shade(col, FACE_K[face]), 3, rng))
            if long_face and not spike_only:
                for x in range(2, w - 1, 6):
                    self.c.set(fx + x, fy + 5, jewels[(x // 6) % 3])
                    self.c.set(fx + x + 1, fy + 5, mix(jewels[(x // 6) % 3], PORC_HI, 0.4))
                for x in range(w):   # bordure festonnée
                    if x % 2 == 0:
                        self.c.set(fx + x, fy + 6, GOLD_HI)

    def crown_spike(self, p):
        self.crown(p, spike_only=True)

    # -- pantins
    def solid(self, p, base, lo, hi, k=0.3):
        self.fill(p, lambda f, x, y, w, h: jitter(shade(mix(base, hi if (x + y) % 3 == 0 else lo, k * self.rng.random()),
                                                       FACE_K[f]), 3, self.rng))

    def porcelain_small(self, p):
        self.solid(p, PORC, PORC_LO, PORC_HI)

    def bodice(self, p):
        self.solid(p, C('#a86878'), C('#5a2a36'), C('#d898a6'))
        for y in range(7):
            self.blend(p, 'north', 1, y, C('#e8d8c8'), 0.4)

    def tutu(self, p):
        rng = self.rng

        def fn(face, x, y, w, h):
            if face in ('up', 'down') and ((x in (0, w - 1) and y in (0, h - 1)) or rng.random() < 0.15):
                return None
            if face in SIDES and y == h - 1 and rng.random() < 0.4:
                return None
            col = mix(C('#d6a2ac'), C('#7a5a5c'), 0.2 + 0.4 * rng.random())
            return jitter(shade(col, FACE_K[face]), 4, rng)
        self.fill(p, fn)

    def tights(self, p):
        def fn(face, x, y, w, h):
            col = C('#d9b8b0') if y < h - 2 else C('#c47c8a')   # chausson de pointe
            return jitter(shade(mix(col, GRIME, 0.15 * self.rng.random()), FACE_K[face]), 3, self.rng)
        self.fill(p, fn)

    def p1_head(self, p):
        """Tête de la ballerine (montée à l'envers) : chignon brun derrière, petit visage de porcelaine devant."""
        rng = self.rng

        def fn(face, x, y, w, h):
            col = mix(PORC, PORC_OLD, 0.3)
            if face == 'up' or (face in ('south', 'east', 'west') and y < 2) or face == 'south':
                col = C('#3a2418')
            if face == 'north':
                if y == 1 and x in (0, 3):
                    col = C('#3a2418')
                if y == 1 and x in (1, 2):
                    col = SOCKET
                if y == 2 and x in (0, 3):
                    col = mix(col, BLUSH, 0.5)
                if y == 3 and x in (1, 2):
                    col = LIP
            return jitter(shade(col, FACE_K[face]), 2, rng)
        self.fill(p, fn)
        self.px(p, 'north', 2, 2, (40, 20, 20, 255))   # fêlure

    def coat(self, p):
        def fn(face, x, y, w, h):
            col = C('#8e1a1a')
            if face in ('north', 'south') and (x == y // 2 or x == w - 1 - y // 2):
                col = C('#ddd6c6')   # baudriers croisés
            if y == h - 1:
                col = C('#1a1a1a')
            if face == 'north' and x == w // 2 and y in (1, 3, 5):
                col = GOLD_HI
            return jitter(shade(mix(col, GRIME, 0.2 * self.rng.random()), FACE_K[face]), 3, self.rng)
        self.fill(p, fn)

    def coat_arm(self, p):
        self.fill(p, lambda f, x, y, w, h: jitter(shade(C('#8e1a1a') if y < h - 1 else C('#c09060'), FACE_K[f]), 3, self.rng))

    def trousers(self, p):
        self.fill(p, lambda f, x, y, w, h: jitter(shade(C('#1f2a4a') if y < h - 3 else C('#0e0d0f'), FACE_K[f]), 3, self.rng))

    def p2_head(self, p):
        def fn(face, x, y, w, h):
            col = C('#c09060')
            if face == 'north':
                if y == 1 and x in (0, 3):
                    col = SOCKET
                if y == 2 and x in (0, 3):
                    col = C('#c03028')
                if y == 2 and x in (1, 2):
                    col = C('#2a1a10')   # moustache
                if y == 3 and x in (1, 2):
                    col = MOUTH
            return jitter(shade(col, FACE_K[face]), 3, self.rng)
        self.fill(p, fn)

    def shako(self, p):
        def fn(face, x, y, w, h):
            col = C('#141316')
            if face == 'north' and 1 <= y <= 2 and x == 1:
                col = GOLD_HI
            if y == h - 1:
                col = C('#2a2a2e')
            return jitter(shade(col, FACE_K[face]), 3, self.rng)
        self.fill(p, fn)


def paint():
    pt = Painter()
    for p in PARTS:
        getattr(pt, p['mat'])(p)
    return pt.c, pt.glow


# ---------------------------------------------------------------- animations
TAU = 2 * math.pi


def rest_pose(name):
    _, yaw, t = ARMS[name]
    return (abs(yaw), *t)


def arm_tracks(name, pts, ease='easeInOutSine'):
    """Pistes de rotation des 4 os d'un bras à partir de poses absolues (lacet, t1, t2, t3, t4) côté droit."""
    base = rest_rel(name)
    out = {}
    for i, seg in enumerate(SEGS):
        keys = []
        for p in pts:
            t, pose = p[0], p[1]
            e = p[2] if len(p) > 2 else ease
            v = rest_rel(name, pose)[i]
            d = [v[k] - base[i][k] for k in range(3)]
            keys.append((t, d, e) if e else (t, d))
        out[name + seg] = {'rotation': kf(*keys)}
    return out


def add(pose, dyaw=0, d1=0, d2=0, d3=0, d4=0):
    return (pose[0] + dyaw, pose[1] + d1, pose[2] + d2, pose[3] + d3, pose[4] + d4)


def sampled(length, fn, n):
    return kf(*[(length * i / n, fn(length * i / n if i < n else 0.0)) for i in range(n + 1)])


def sampled_once(length, fn, n):
    return kf(*[(length * i / n, fn(length * i / n)) for i in range(n + 1)])


def limp_pose(name, swing=0.0):
    """Bras qui pend, tous les fils coupés : chaque segment vertical."""
    yaw = rest_pose(name)[0]
    return (yaw, 6 + swing, 2 + swing, -2, -6)


CONDUCT = ['arm1', 'arm6', 'arm3', 'arm8', 'arm2', 'arm5', 'arm4', 'arm7']


def anim_idle():
    L = 4.0
    b = {}
    b['cross'] = {
        'position': sampled(L, lambda t: [0, 1.5 * math.sin(TAU * t / L - 1.57), 0], 16),
        'rotation': sampled(L, lambda t: [2.0 * math.sin(TAU * t / L + 1.2), 3 * math.sin(TAU * t / L), 3.0 * math.sin(TAU * t / L + 0.3)], 16)}
    b['curtain'] = {'rotation': sampled(L, lambda t: [-3.0 * math.sin(TAU * t / L + 0.5), 0, -3.5 * math.sin(TAU * t / L - 0.4)], 16)}
    b['head'] = {'rotation': kf((0, [4, 0, -5]), (1.3, [6, 10, 8], 'easeInOutSine'), (2.2, [5, 8, 12], 'easeInOutSine'),
                                (2.26, [8, 4, 22]), (2.36, [5, 6, 10]), (2.5, [5, 6, 12], 'easeOutSine'),
                                (4.0, [4, 0, -5], 'easeInOutSine'))}
    clack = [0.0, 0.9, 0.98, 1.06, 1.14, 2.25, 2.3, 2.36, 3.3, 3.4, 4.0]
    jp = [0, 0, -4.5, 0, -3.5, 0, -6, 0, 0, -3, 0]
    jr = [0, 0, 6, 0, 4, 0, 10, 0, 0, 4, 0]
    b['jaw'] = {'position': kf(*[(t, [0, v, 0]) for t, v in zip(clack, jp)]),
                'rotation': kf(*[(t, [v, 0, 0]) for t, v in zip(clack, jr)])}
    # l'œil roule : lent tour, puis se fige sur le joueur, puis claque en haut
    b['eye'] = {'rotation': kf((0, [0, 0, 0]), (0.6, [-25, 30, 0], 'easeInOutSine'), (1.2, [10, 40, 0], 'easeInOutSine'),
                               (1.8, [30, -10, 0], 'easeInOutSine'), (2.24, [0, 0, 0], 'easeOutQuad'), (3.1, [0, 0, 0]),
                               (3.16, [-45, 5, 0]), (3.5, [-40, -20, 0], 'easeInOutSine'), (4.0, [0, 0, 0], 'easeInOutSine'))}
    b['wig'] = {'rotation': sampled(L, lambda t: [1.5 * math.sin(TAU * t / L - 0.4), 0, -2 * math.sin(TAU * t / L - 0.2)], 8)}
    b['crown'] = {'rotation': kf((0, [0, 0, 0]), (2.26, [0, 0, 0]), (2.34, [-5, 0, -8]), (2.6, [2, 0, 3], 'easeOutSine'),
                                 (3.0, [0, 0, 0], 'easeInOutSine'), (4.0, [0, 0, 0]))}
    for i, name in enumerate(CONDUCT):
        ph = i / 8.0
        rp = rest_pose(name)

        def pose(t, ph=ph, rp=rp):
            a = TAU * (t / L * 2 - ph)    # deux mesures par boucle
            d = ((t / L * 2 - ph - 0.25) % 1.0) * L / 2
            flick = 30 * math.exp(-((d - 0.08) / 0.07) ** 2) if d < 0.4 else 0.0
            return add(rp, 9 * math.cos(a), 12 * math.sin(a), 14 * math.sin(a + 0.8), 10 * math.sin(a + 1.6),
                       12 * math.sin(a + 2.2) + flick)
        n = 32
        b.update(arm_tracks(name, [(L * k / n, pose(L * k / n if k < n else 0.0), None) for k in range(n + 1)]))
    for pn, ph in (('puppet1', 0.0), ('puppet2', 1.7)):
        b[pn] = {'rotation': sampled(L, lambda t, ph=ph: [6 * math.sin(TAU * t / L + ph), 10 * math.sin(TAU * t / L * 0.5 + ph),
                                                           7 * math.sin(TAU * t / L + ph + 1)], 16)}
    b['puppet1_head'] = {'rotation': sampled(L, lambda t: [0, 0, 8 * math.sin(TAU * t / L * 2)], 16)}
    b['puppet1_arms'] = {'rotation': sampled(L, lambda t: [0, 0, 10 * math.sin(TAU * t / L * 2 + 1)], 16)}
    b['puppet1_leg_r'] = {'rotation': sampled(L, lambda t: [8 * math.sin(TAU * t / L * 2 + 2), 0, 0], 16)}
    b['puppet2_arm'] = {'rotation': sampled(L, lambda t: [12 * math.sin(TAU * t / L * 2 + 0.5), 0, 0], 16)}
    b['puppet2_leg_r'] = {'rotation': sampled(L, lambda t: [10 * math.sin(TAU * t / L * 2), 0, 0], 16)}
    b['puppet2_leg_l'] = {'rotation': sampled(L, lambda t: [-10 * math.sin(TAU * t / L * 2), 0, 0], 16)}
    return {'loop': True, 'animation_length': L, 'bones': b}


def anim_descend():
    L = 2.5
    b = {}
    b['cross'] = {
        'position': kf((0, [0, 80, 0]), (1.25, [0, -3, 0], 'easeOutSine'), (1.4, [0, 2.5, 0], 'easeOutQuad'), (1.5, [0, 0, 0]),
                       (1.62, [0, 6, 0], 'easeOutQuad'), (1.95, [0, -1, 0], 'easeInOutSine'), (2.5, [0, 0, 0], 'easeInOutSine')),
        'rotation': kf((0, [0, 40, 0]), (1.25, [6, 0, 4], 'easeOutSine'), (1.5, [4, 0, -2], 'easeInOutSine'),
                       (1.62, [-10, 0, 0], 'easeOutQuad'), (2.0, [2, 0, 0], 'easeInOutSine'), (2.5, [0, 0, 0], 'easeInOutSine'))}
    b['head'] = {'rotation': kf((0, [34, 0, 18]), (1.45, [38, 0, 22], 'easeInOutSine'), (1.55, [-24, 0, -6], 'easeOutQuad'),
                                (1.75, [-14, 0, 0], 'easeInOutSine'), (1.85, [-16, 0, 30]), (1.95, [-8, 0, 18]),
                                (2.5, [0, 0, 0], 'easeInOutSine'))}
    b['jaw'] = {'position': kf((0, [0, -3, 0]), (1.45, [0, -3, 0]), (1.55, [0, -9, 0], 'easeOutQuad'), (2.05, [0, -8, 0]),
                               (2.2, [0, 0, 0], 'easeInQuad'), (2.5, [0, 0, 0])),
                'rotation': kf((0, [8, 0, 8]), (1.45, [8, 0, 8]), (1.55, [14, 0, 0]), (2.05, [12, 0, 0]), (2.2, [0, 0, 0]), (2.5, [0, 0, 0]))}
    b['eye'] = {'rotation': kf((0, [-70, 0, 0]), (1.45, [-70, 0, 0]), (1.6, [20, 360, 0], 'easeOutQuad'), (1.9, [0, 360, 0]),
                               (2.5, [0, 360, 0]))}
    b['curtain'] = {'rotation': kf((0, [-20, 0, 0]), (1.25, [-6, 0, 0], 'easeOutSine'), (1.62, [16, 0, 4], 'easeOutQuad'),
                                   (2.0, [-6, 0, -2], 'easeInOutSine'), (2.5, [0, 0, 0], 'easeInOutSine'))}
    b['wig'] = {'rotation': kf((0, [-10, 0, 0]), (1.5, [-6, 0, 0]), (1.65, [10, 0, -4], 'easeOutQuad'), (2.1, [-2, 0, 1]),
                               (2.5, [0, 0, 0], 'easeInOutSine'))}
    b['crown'] = {'rotation': kf((0, [0, 0, 0]), (1.55, [0, 0, 0]), (1.68, [-12, 0, -15], 'easeOutQuad'), (2.1, [3, 0, 4]),
                                 (2.5, [0, 0, 0], 'easeInOutSine'))}
    for i, name in enumerate(ARM_NAMES):
        rp = rest_pose(name)
        folded = (rp[0], 160, 330, 300, 230)    # repliés en boule sous la croix, comme une araignée morte
        lag = 0.02 * (i // 2)
        burst = add(rp, 8, 30, 40, 20, 10)
        b.update(arm_tracks(name, [(0, folded), (1.45, add(folded, 0, 5, 5, 5, 5)), (1.6 + lag, burst, 'easeOutQuad'),
                                   (1.85 + lag, add(rp, -3, -6, -8, -4, -6), 'easeInOutSine'),
                                   (2.15, add(rp, 2, 4, 4, 2, 10), 'easeInOutSine'), (2.5, rp, 'easeInOutSine')]))
    for pn in ('puppet1', 'puppet2'):
        b[pn] = {'rotation': kf((0, [-30, 0, 10]), (1.5, [-10, 0, 0]), (1.7, [35, 0, -12], 'easeOutQuad'),
                                (2.1, [-12, 0, 6], 'easeInOutSine'), (2.5, [0, 0, 0], 'easeInOutSine'))}
    return {'loop': 'hold_on_last_frame', 'animation_length': L, 'bones': b}


def anim_puppets():
    L = 1.5
    b = {}
    beats = [0.25, 0.65, 1.05]
    b['cross'] = {'position': kf((0, [0, 0, 0]), (0.25, [0, 3, 0], 'easeOutQuad'), (0.45, [0, 0.5, 0]), (0.65, [0, 4, 0], 'easeOutQuad'),
                                 (0.85, [0, 1, 0]), (1.05, [0, 5, 0], 'easeOutQuad'), (1.5, [0, 0, 0], 'easeInOutSine')),
                  'rotation': kf((0, [0, 0, 0]), (0.25, [-4, 0, 3], 'easeOutQuad'), (0.65, [-4, 0, -3], 'easeOutQuad'),
                                 (1.05, [-7, 0, 0], 'easeOutQuad'), (1.5, [0, 0, 0], 'easeInOutSine'))}
    b['head'] = {'rotation': kf((0, [0, 0, 0]), (0.25, [-8, 0, 10], 'easeOutQuad'), (0.65, [-8, 0, -10], 'easeOutQuad'),
                                (1.05, [-18, 0, 0], 'easeOutQuad'), (1.5, [0, 0, 0], 'easeInOutSine'))}
    b['jaw'] = {'position': kf((0, [0, 0, 0]), (0.25, [0, -5, 0]), (0.4, [0, 0, 0]), (0.65, [0, -5, 0]), (0.8, [0, 0, 0]),
                               (1.05, [0, -8, 0]), (1.3, [0, -6, 0]), (1.5, [0, 0, 0]))}
    b['eye'] = {'rotation': kf((0, [0, 0, 0]), (0.25, [-20, 0, 0]), (1.05, [-35, 10, 0]), (1.5, [0, 0, 0]))}
    for i, name in enumerate(ARM_NAMES):
        rp = rest_pose(name)
        up = add(rp, 0, 28, 70, 70, 90)        # le bras se lève, avant-bras et main tirent vers le ciel
        down = add(rp, 0, 4, 10, 6, -10)
        off = 0.04 if i % 2 else 0.0
        pts = [(0, rp)]
        for k, t in enumerate(beats):
            pts.append((t - 0.12 + off, down, 'easeInOutSine'))
            pts.append((t + off, add(up, 0, 4 * k, 0, 0, 0), 'easeOutQuad'))
        pts.append((1.5, rp, 'easeInOutSine'))
        b.update(arm_tracks(name, pts))
    for pn, s in (('puppet1', 1), ('puppet2', -1)):
        pos, rot = [(0, [0, 0, 0])], [(0, [0, 0, 0])]
        for k, t in enumerate(beats):
            pos += [(t - 0.12, [0, 0, 0]), (t, [0, 8 + 3 * k, 0], 'easeOutQuad')]
            rot += [(t - 0.12, [10, 0, -10 * s]), (t, [-20, 0, 20 * s], 'easeOutQuad')]
        pos.append((1.5, [0, 0, 0], 'easeInQuad'))
        rot.append((1.5, [0, 0, 0], 'easeInOutSine'))
        b[pn] = {'position': kf(*pos), 'rotation': kf(*rot)}
    fl = lambda a: kf((0, [0, 0, 0]), (0.25, [0, 0, a]), (0.45, [0, 0, -a]), (0.65, [0, 0, a]), (0.85, [0, 0, -a]),  # noqa: E731
                      (1.05, [0, 0, a]), (1.5, [0, 0, 0]))
    b['puppet1_arms'] = {'rotation': fl(30)}
    b['puppet1_head'] = {'rotation': fl(25)}
    b['puppet2_arm'] = {'rotation': kf((0, [0, 0, 0]), (0.25, [-150, 0, 0]), (0.45, [-20, 0, 0]), (0.65, [-150, 0, 0]),
                                       (0.85, [-20, 0, 0]), (1.05, [-170, 0, 0]), (1.5, [0, 0, 0]))}
    b['puppet1_leg_r'] = {'rotation': kf((0, [0, 0, 0]), (0.25, [-60, 0, 0]), (0.45, [10, 0, 0]), (0.65, [-60, 0, 0]),
                                         (0.85, [10, 0, 0]), (1.05, [-80, 0, 0]), (1.5, [0, 0, 0]))}
    b['puppet2_leg_r'] = {'rotation': kf((0, [0, 0, 0]), (0.25, [-50, 0, 0]), (0.65, [20, 0, 0]), (1.05, [-60, 0, 0]), (1.5, [0, 0, 0]))}
    b['puppet2_leg_l'] = {'rotation': kf((0, [0, 0, 0]), (0.25, [20, 0, 0]), (0.65, [-50, 0, 0]), (1.05, [20, 0, 0]), (1.5, [0, 0, 0]))}
    return {'loop': 'hold_on_last_frame', 'animation_length': L, 'bones': b}


def anim_control():
    L = 2.0
    b = {}
    b['cross'] = {'position': sampled(L, lambda t: [0, 1.0 * math.sin(TAU * t / L), -1.5 * math.sin(TAU * t / L - 1.0)], 8),
                  'rotation': sampled(L, lambda t: [-3 + 2 * math.sin(TAU * t / L - 1.0), 0, 1.5 * math.sin(TAU * t / L)], 8)}
    b['head'] = {'rotation': kf((0, [8, -8, 22]), (0.9, [10, -4, 26], 'easeInOutSine'), (1.0, [12, -6, 30]), (1.06, [9, -5, 24]),
                                (2.0, [8, -8, 22], 'easeInOutSine'))}
    b['jaw'] = {'position': kf((0, [0, -1.5, 0]), (1.0, [0, -1.5, 0]), (1.05, [0, -3.5, 0]), (1.1, [0, -1, 0]), (1.15, [0, -3.5, 0]),
                               (1.2, [0, -1.5, 0]), (2.0, [0, -1.5, 0]))}
    b['eye'] = {'rotation': kf((0, [12, 0, 0]), (1.0, [15, -5, 0], 'easeInOutSine'), (2.0, [12, 0, 0], 'easeInOutSine'))}
    # deux bras de devant tendus vers le joueur, qui tirent lentement les fils (main crispée)
    for name in ('arm1', 'arm2'):
        reach = (8, 100, 92, 88, 70)
        pulled = (14, 132, 70, 40, 140)
        b.update(arm_tracks(name, [(0, reach), (1.0, pulled, 'easeInOutSine'), (1.15, add(pulled, 0, 2, 0, 0, 10)),
                                   (2.0, reach, 'easeInOutSine')]))
    for i, name in enumerate(ARM_NAMES[2:]):
        rp = rest_pose(name)
        ph = i / 6.0
        n = 8
        b.update(arm_tracks(name, [(L * k / n, add(rp, 3 * math.sin(TAU * (k / n - ph)), 5 * math.sin(TAU * (k / n - ph)),
                                                   6 * math.sin(TAU * (k / n - ph) + 1), 0, 8 * math.sin(TAU * (k / n - ph) + 2)), None)
                                   for k in range(n + 1)]))
    return {'loop': True, 'animation_length': L, 'bones': b}


def anim_slam():
    L = 1.0
    b = {}
    b['cross'] = {'position': kf((0, [0, 0, 0]), (0.4, [0, 6, 4], 'easeOutQuad'), (0.52, [0, -9, -8], 'easeInQuad'),
                                 (0.62, [0, -7, -7], 'easeOutQuad'), (1.0, [0, 0, 0], 'easeInOutSine')),
                  'rotation': kf((0, [0, 0, 0]), (0.4, [-12, 0, 0], 'easeOutQuad'), (0.52, [24, 0, 0], 'easeInQuad'),
                                 (0.62, [19, 0, 0], 'easeOutQuad'), (1.0, [0, 0, 0], 'easeInOutSine'))}
    b['head'] = {'rotation': kf((0, [0, 0, 0]), (0.4, [-14, 0, 0], 'easeOutQuad'), (0.52, [-4, 0, 0]), (0.58, [-10, 0, 6]),
                                (1.0, [0, 0, 0], 'easeInOutSine'))}
    b['jaw'] = {'position': kf((0, [0, 0, 0]), (0.4, [0, -9, 0], 'easeOutQuad'), (0.52, [0, 0, 0], 'easeInQuad'), (0.6, [0, -3, 0]),
                               (0.7, [0, 0, 0]), (1.0, [0, 0, 0]))}
    b['curtain'] = {'rotation': kf((0, [0, 0, 0]), (0.4, [8, 0, 0]), (0.55, [-24, 0, 0], 'easeOutQuad'), (1.0, [0, 0, 0], 'easeInOutSine'))}
    b['crown'] = {'rotation': kf((0, [0, 0, 0]), (0.52, [0, 0, 0]), (0.6, [-10, 0, 8], 'easeOutQuad'), (1.0, [0, 0, 0], 'easeInOutSine'))}
    for name in ('arm1', 'arm2', 'arm3', 'arm4'):
        rp = rest_pose(name)
        yaw = 12 if name in ('arm1', 'arm2') else 32
        raised = (yaw, 172, 178, 176, 170)
        slam = (yaw, 104, 52, 12, -4)
        b.update(arm_tracks(name, [(0, rp), (0.38, raised, 'easeOutQuad'), (0.5, add(slam, 0, -4, -6, -4, -6), 'easeInQuad'),
                                   (0.56, add(slam, 0, 2, 3, 2, 8), 'easeOutQuad'), (0.72, slam), (1.0, rp, 'easeInOutSine')]))
    for name in ARM_NAMES[4:]:
        rp = rest_pose(name)
        b.update(arm_tracks(name, [(0, rp), (0.4, add(rp, 0, 10, 10, 0, 0)), (0.52, add(rp, 0, -8, -10, -5, 10), 'easeOutQuad'),
                                   (1.0, rp, 'easeInOutSine')]))
    return {'loop': 'hold_on_last_frame', 'animation_length': L, 'bones': b}


def anim_laugh():
    L = 1.5
    b = {}
    rng = new_rng(31)
    shake = lambda amp: [rng.uniform(-amp, amp) for _ in range(3)]  # noqa: E731
    b['cross'] = {'position': sampled_once(L, lambda t: [0, 2 * math.sin(t * 40) * (1 - t / L) + (1 - abs(2 * t / L - 1)) * 3, 0], 30),
                  'rotation': sampled_once(L, lambda t: [-6 * (1 - abs(2 * t / L - 1)), 0, 3 * math.sin(t * 33) * (1 - t / L)], 30)}
    b['head'] = {'rotation': kf((0, [0, 0, 0]), (0.2, [-40, 0, -8], 'easeOutQuad'), (0.5, [-46, 0, 8]), (0.8, [-40, 0, -10]),
                                (1.1, [-44, 0, 6]), (1.3, [-20, 0, 0], 'easeInOutSine'), (1.5, [0, 0, 0], 'easeInOutSine'))}
    jt = [0.0] + [0.15 + 0.065 * k for k in range(19)] + [1.5]
    b['jaw'] = {'position': kf(*[(t, [0, (-8 if k % 2 else -1) if 0 < k < 20 else 0, 0]) for k, t in enumerate(jt)]),
                'rotation': kf(*[(t, [(14 if k % 2 else 2) if 0 < k < 20 else 0, 0, 0]) for k, t in enumerate(jt)])}
    b['eye'] = {'rotation': kf((0, [0, 0, 0]), (0.25, [-60, 0, 0]), (0.6, [-50, 180, 0], 'easeInOutSine'), (1.0, [-60, 360, 0]),
                               (1.5, [0, 360, 0], 'easeInOutSine'))}
    b['wig'] = {'rotation': sampled_once(L, lambda t: [3 * math.sin(t * 37) * (1 - t / L), 0, 4 * math.sin(t * 29) * (1 - t / L)], 30)}
    b['crown'] = {'rotation': sampled_once(L, lambda t: [5 * math.sin(t * 41) * (1 - t / L), 0, 8 * math.sin(t * 31) * (1 - t / L)], 30)}
    for name in ARM_NAMES:
        rp = rest_pose(name)
        n = 25
        pts = [(0, rp)]
        for k in range(1, n):
            t = L * k / n
            env = math.sin(math.pi * k / n)
            s = shake(10 * env)
            pts.append((t, add(rp, s[0] * 0.5, 10 * env + s[0], 12 * env + s[1], s[2], 18 * env + s[1]), None))
        pts.append((L, rp))
        b.update(arm_tracks(name, pts))
    for pn in ('puppet1', 'puppet2'):
        b[pn] = {'rotation': sampled_once(L, lambda t: [8 * math.sin(t * 20), 0, 12 * math.sin(t * 17) * (1 - t / L)], 20)}
    return {'loop': 'hold_on_last_frame', 'animation_length': L, 'bones': b}


def anim_hurt():
    L = 0.5
    b = {}
    b['cross'] = {'rotation': kf((0, [0, 0, 0]), (0.06, [4, 0, 8]), (0.2, [-2, 0, 4], 'easeOutQuad'), (0.5, [0, 0, 0], 'easeInOutSine')),
                  'position': kf((0, [0, 0, 0]), (0.06, [0, -2, 0]), (0.5, [0, 0, 0], 'easeInOutSine'))}
    b['head'] = {'rotation': kf((0, [0, 0, 0]), (0.05, [10, 0, -14]), (0.15, [-6, 0, 8], 'easeOutQuad'), (0.5, [0, 0, 0], 'easeInOutSine'))}
    b['jaw'] = {'position': kf((0, [0, 0, 0]), (0.05, [0, -6, 0]), (0.3, [0, -2, 0]), (0.45, [0, 0, 0]))}
    b['eye'] = {'rotation': kf((0, [0, 0, 0]), (0.05, [40, -30, 0]), (0.3, [-10, 15, 0]), (0.5, [0, 0, 0]))}
    rp = rest_pose('arm3')
    limp = limp_pose('arm3')
    b.update(arm_tracks('arm3', [(0, rp), (0.16, limp, 'easeInQuad'), (0.22, add(limp, 0, 14, 22, 10, 6), 'easeOutQuad'),
                                 (0.28, add(limp, 0, -4, -6, -6, -4), 'easeInOutSine'), (0.5, rp, 'easeInOutSine')]))
    for name in ('arm1', 'arm2', 'arm4', 'arm5', 'arm6', 'arm7', 'arm8'):
        r = rest_pose(name)
        b.update(arm_tracks(name, [(0, r), (0.06, add(r, 0, 10, 14, 10, 20), 'easeOutQuad'), (0.5, r, 'easeInOutSine')]))
    return {'loop': 'hold_on_last_frame', 'animation_length': L, 'bones': b}


def anim_death():
    L = 3.0
    b = {}
    b['cross'] = {
        'position': kf((0, [0, 0, 0]), (0.3, [0, 4, 0], 'easeOutQuad'), (0.9, [0, -14, 0], 'easeInQuad'), (1.05, [0, -10, 0], 'easeOutQuad'),
                       (1.25, [0, -13, 0], 'easeInOutSine'), (3.0, [0, -12, 0], 'easeInOutSine')),
        'rotation': kf((0, [0, 0, 0]), (0.3, [-6, 0, -4], 'easeOutQuad'), (0.9, [10, 6, 34], 'easeInQuad'), (1.1, [6, 4, 24], 'easeOutQuad'),
                       (1.4, [10, 5, 31], 'easeInOutSine'), (1.8, [8, 5, 26], 'easeInOutSine'), (2.3, [9, 5, 29], 'easeInOutSine'),
                       (3.0, [9, 5, 28], 'easeInOutSine'))}
    b['curtain'] = {'rotation': kf((0, [0, 0, 0]), (0.9, [-6, 0, -20]), (1.3, [4, 0, -38], 'easeOutQuad'), (1.9, [-2, 0, -26], 'easeInOutSine'),
                                   (3.0, [0, 0, -30], 'easeInOutSine'))}
    # la tête : cri muet, puis bascule, se fend, l'œil de verre tombe
    b['head'] = {'rotation': kf((0, [0, 0, 0]), (0.3, [-26, 0, 0], 'easeOutQuad'), (0.95, [-20, 0, 0]), (1.15, [12, -10, -22], 'easeInQuad'),
                                (1.3, [6, -7, -14], 'easeOutQuad'), (1.5, [11, -9, -20], 'easeInOutSine'), (3.0, [10, -9, -19]))}
    b['jaw'] = {'position': kf((0, [0, 0, 0]), (0.3, [0, -9, 0], 'easeOutQuad'), (1.0, [0, -8, 0]), (1.2, [0, -11, 0], 'easeInQuad'),
                               (1.35, [0, -9.5, 0], 'easeOutQuad'), (3.0, [0, -10, 0])),
                'rotation': kf((0, [0, 0, 0]), (0.3, [12, 0, 0]), (1.2, [22, 0, 14], 'easeInQuad'), (1.4, [18, 0, 10]), (3.0, [20, 0, 12]))}
    b['shard'] = {'rotation': kf((0, [0, 0, 0]), (1.15, [0, 0, 0]), (1.2, [-3, 0, -4]), (1.32, [-2, 0, -2]),
                                 (1.6, [-14, -10, -24], 'easeInQuad'), (1.72, [-11, -8, -19], 'easeOutQuad'),
                                 (3.0, [-12, -9, -21], 'easeInOutSine')),
                  'position': kf((0, [0, 0, 0]), (1.15, [0, 0, 0]), (1.2, [0, 0, -0.6]), (1.6, [-2.5, -2.5, -3], 'easeInQuad'),
                                 (1.72, [-2.2, -2, -2.7], 'easeOutQuad'), (3.0, [-2.3, -2.2, -2.8]))}
    b['eye'] = {'position': kf((0, [0, 0, 0]), (1.2, [0, 0, 0]), (1.3, [0, 0, -2], 'easeOutQuad'), (1.7, [0, -13, -4], 'easeInQuad'),
                               (1.85, [0, -10, -4], 'easeOutQuad'), (2.1, [0, -12, -4], 'easeInOutSine'), (3.0, [0, -11.5, -4])),
                'rotation': kf((0, [0, 0, 0]), (0.3, [-50, 0, 0]), (1.2, [-30, 20, 0]), (1.7, [80, 120, 30]), (2.1, [60, 140, 20]),
                               (3.0, [65, 135, 25]))}
    b['crown'] = {'rotation': kf((0, [0, 0, 0]), (1.1, [0, 0, 0]), (1.4, [-20, 10, -40], 'easeInQuad'), (1.6, [-16, 8, -32]),
                                 (3.0, [-18, 9, -36])),
                  'position': kf((0, [0, 0, 0]), (1.1, [0, 0, 0]), (1.4, [-4, -3, -2], 'easeInQuad'), (3.0, [-4, -3, -2]))}
    b['wig'] = {'rotation': kf((0, [0, 0, 0]), (1.15, [0, 0, 0]), (1.35, [6, 0, -8], 'easeOutQuad'), (3.0, [4, 0, -6]))}
    # les fils lâchent un à un : chaque bras tombe mollement, rebondit, pend
    order = ['arm3', 'arm6', 'arm1', 'arm8', 'arm4', 'arm7', 'arm2', 'arm5']
    for k, name in enumerate(order):
        rp = rest_pose(name)
        t0 = 0.35 + 0.1 * k
        limp = limp_pose(name, swing=(k % 3) * 4)
        b.update(arm_tracks(name, [(0, rp), (0.3, add(rp, 0, 10, 20, 10, 20), 'easeOutQuad'), (t0, add(rp, 0, 12, 22, 12, 24)),
                                   (t0 + 0.32, add(limp, 0, -6, -10, -8, -6), 'easeInQuad'),
                                   (t0 + 0.48, add(limp, 0, 10, 16, 10, 8), 'easeOutQuad'),
                                   (t0 + 0.75, add(limp, 0, -3, -5, -3, -3), 'easeInOutSine'), (min(3.0, t0 + 1.2), limp, 'easeInOutSine'),
                                   (3.0, limp)]))
    for pn, s in (('puppet1', 1), ('puppet2', -1)):
        b[pn] = {'position': kf((0, [0, 0, 0]), (0.6, [0, 0, 0]), (0.9, [0, -8, 0], 'easeInQuad'), (1.0, [0, -6, 0], 'easeOutQuad'),
                                (3.0, [0, -7, 0])),
                 'rotation': kf((0, [0, 0, 0]), (0.9, [10, 0, -30 * s]), (1.3, [-6, 0, -20 * s], 'easeInOutSine'), (3.0, [0, 0, -25 * s]))}
    b['puppet1_head'] = {'rotation': kf((0, [0, 0, 0]), (1.0, [40, 0, 30], 'easeInQuad'), (3.0, [45, 0, 35]))}
    b['puppet2_head'] = {'rotation': kf((0, [0, 0, 0]), (1.0, [50, 0, -20], 'easeInQuad'), (3.0, [55, 0, -24]))}
    b['puppet2_arm'] = {'rotation': kf((0, [0, 0, 0]), (1.0, [0, 0, -12], 'easeInQuad'), (3.0, [0, 0, -12]))}
    b['puppet1_leg_l'] = {'rotation': kf((0, [0, 0, 0]), (1.0, [50, 0, 0], 'easeInQuad'), (3.0, [50, 0, 0]))}
    return {'loop': 'hold_on_last_frame', 'animation_length': L, 'bones': b}


def animations():
    return {f'animation.{NAME}.idle': anim_idle(), f'animation.{NAME}.descend': anim_descend(),
            f'animation.{NAME}.puppets': anim_puppets(), f'animation.{NAME}.control': anim_control(),
            f'animation.{NAME}.slam': anim_slam(), f'animation.{NAME}.laugh': anim_laugh(),
            f'animation.{NAME}.hurt': anim_hurt(), f'animation.{NAME}.death': anim_death()}


# ---------------------------------------------------------------- contrôles
def mat_mul(a, b):
    return [[sum(a[i][k] * b[k][j] for k in range(4)) for j in range(4)] for i in range(4)]


def trans(x, y, z):
    return [[1, 0, 0, x], [0, 1, 0, y], [0, 0, 1, z], [0, 0, 0, 1]]


def rot(rx, ry, rz):
    """Rotation GeckoLib (espace Java, X en miroir) : Z puis Y puis X, X et Y inversés."""
    def rx_(d):
        c, s = math.cos(math.radians(d)), math.sin(math.radians(d))
        return [[1, 0, 0, 0], [0, c, -s, 0], [0, s, c, 0], [0, 0, 0, 1]]

    def ry_(d):
        c, s = math.cos(math.radians(d)), math.sin(math.radians(d))
        return [[c, 0, s, 0], [0, 1, 0, 0], [-s, 0, c, 0], [0, 0, 0, 1]]

    def rz_(d):
        c, s = math.cos(math.radians(d)), math.sin(math.radians(d))
        return [[c, -s, 0, 0], [s, c, 0, 0], [0, 0, 1, 0], [0, 0, 0, 1]]
    return mat_mul(mat_mul(rz_(rz), ry_(-ry)), rx_(-rx))


def locator_positions(names):
    """Position au repos (pixels du modèle, repère Blockbench : X du fichier) des os repères."""
    bones = {b['name']: b for b in BONES}
    cache = {}

    def m(n):
        if n in cache:
            return cache[n]
        b = bones[n]
        par = m(b['parent']) if b['parent'] else [[1 if i == j else 0 for j in range(4)] for i in range(4)]
        p = b['pivot']
        r = b['rot'] or [0, 0, 0]
        mm = mat_mul(mat_mul(mat_mul(par, trans(-p[0], p[1], p[2])), rot(*r)), trans(p[0], -p[1], -p[2]))
        cache[n] = mm
        return mm
    out = {}
    for n in names:
        b = bones[n]
        par = m(b['parent'])
        p = b['pivot']
        v = [-p[0], p[1], p[2], 1]
        w = [sum(par[i][k] * v[k] for k in range(4)) for i in range(3)]
        out[n] = (round(-w[0], 2), round(w[1], 2), round(w[2], 2))
    return out


def check(anims):
    used = set()
    for p in PARTS:
        for (x, y, w, h) in regions(p).values():
            for yy in range(y, y + h):
                for xx in range(x, x + w):
                    assert 0 <= xx < TW and 0 <= yy < TH, p['tag']
                    assert (xx, yy) not in used, ('UV chevauchée', p['tag'])
                    used.add((xx, yy))
    names = {b['name'] for b in BONES}
    need = ['root', 'cross', 'head', 'jaw', 'eye', 'wig', 'crown', 'curtain', 'puppet1', 'puppet2', 'eyes', 'string_up']
    need += [a + s for a in ARM_NAMES for s in SEGS] + ['string%d' % i for i in range(1, 9)]
    for n in need:
        assert n in names, n
    for an, a in anims.items():
        for bn, tr in a['bones'].items():
            assert bn in names, (an, bn)
            for kind, keys in tr.items():
                for v in keys.values():
                    vec = v['vector'] if isinstance(v, dict) else v
                    assert all(isinstance(c, (int, float)) for c in vec), (an, bn)
    assert 60 <= len(PARTS) <= 140, len(PARTS)
    print(f'{len(PARTS)} cubes, {len(BONES)} os, {len(used)} texels UV utilisés sur {TW * TH}')


if __name__ == '__main__':
    build()
    top = pack()
    anims = animations()
    check(anims)
    write(NAME, geo_json(), anims)
    tex, glow = paint()
    tex.save(texture_path(NAME))
    glow.save(texture_path(NAME + '_glow'))
    locs = locator_positions(['eyes', 'string_up'] + ['string%d' % i for i in range(1, 9)])
    for k, v in locs.items():
        print(f'  {k:10s} {v}')
    ys = [p['origin'][1] for p in PARTS]
    print(f'UV jusqu\'à y={top} ; cube le plus bas (origine) y={min(ys)}')
    print('marionnettiste_geant OK')
