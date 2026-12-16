"""La Mère des copies (boss) : une énorme masse de chair rose-gris et violacée, molle et boursouflée (5 blocs de
large, 4 de haut), posée au sol, sans jambes. Huit visages humains à moitié fondus dans la chair (les joueurs
copiés : tailles différentes, yeux qui roulent, bouches qui s'ouvrent), une gueule verticale immense bordée de dents
au centre-avant, des sacs translucides sur le dessus où l'on devine des silhouettes recroquevillées (les copies en
gestation), et quatre longs bras-tentacules de chair (6 segments) qui sortent des flancs, terminés par des mains
humaines aux doigts trop longs.

Os imposés : root, body (la masse, gonfle par scale), maw (+ maw_l, maw_r : les lèvres), face1..face8 (+ fN_eyes,
fN_jaw), sac1..sac3, tentacle1..tentacle4 (= tN_1, puis tN_2..tN_6, tN_hand, tN_fingers, tN_tips).
Os repères vides : eyes (centre de la gueule) et hand1..hand4 (dans la paume, là où la main tient sa prise).

Écrit geo/entity/mere.geo.json, animations/entity/mere.animation.json, textures/entity/mere.png et mere_glow.png
(256x256 ; la masse est peinte à 1 texel pour 2 pixels de modèle). La chair est peinte d'après la position 3D de
chaque texel (bruit 3D) : pas de couture visible d'un cube à l'autre. Les quatre tentacules partagent les mêmes UV.

Usage : python tools/make_mere.py
Aperçu : python tools/geo_preview.py mere --anim animation.mere.idle --times 0,1,2,3 --views front,three,side,top
"""
import math
import os
import random
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from geo_kit import bone, box_regions, cube, faces, geometry, kf, texture_path, write  # noqa: E402
from pixels import Canvas, clamp, hexc, jitter, mix, new_rng  # noqa: E402

NAME = 'mere'
TW = TH = 256
BONES = []
PARTS = []
TAU = 2 * math.pi


def B(name, parent, pivot, rot=None):
    BONES.append({'name': name, 'parent': parent, 'pivot': [round(v, 3) for v in pivot],
                  'rot': [round(r, 3) for r in rot] if rot else None})


def P(bone_name, tag, origin, size, mat, dens=1.0, rot=None, piv=None, share=None, **info):
    uvd = tuple(max(1, math.ceil(s * dens - 0.05)) for s in size)
    PARTS.append({'bone': bone_name, 'tag': tag, 'origin': [round(v, 3) for v in origin],
                  'size': [round(v, 3) for v in size], 'uvd': uvd, 'mat': mat, 'rot': rot, 'piv': piv,
                  'share': share, 'info': info})


# ================================================================ géométrie
# Tentacules : point d'attache sur le flanc, lacet de repos (positif = vers la droite de la bête, -X), courbure.
TENTS = {
    1: {'att': (-34, 27, -15), 'yaw': 84, 'curl': -21},
    2: {'att': (34, 26, -14), 'yaw': -82, 'curl': 20},
    3: {'att': (-33, 25, 13), 'yaw': 112, 'curl': 19},
    4: {'att': (33, 26, 12), 'yaw': -116, 'curl': -18},
}
SEG_L = [22, 21, 20, 19, 18, 17]
SEG_W = [10, 8.6, 7.4, 6.4, 5.4, 4.6]
REST_PITCH = [16, 26, -38, -6, -10, -16]     # relatif, segment par segment (X positif = vers le bas)
REST_HAND = [-18, 0, 0]
REST_FINGERS = [24, 0, 0]
REST_TIPS = [30, 0, 0]
PALM_D = 7.0
FING_L = 9.0
TIP_L = 8.5

# Visages : centre (pivot, à la surface de la chair), taille d'un « texel de visage » k, orientation de repos,
# affaissement (l'œil droit plus bas), côté du pli de chair qui le mange (+1 / -1).
FACES = {
    1: {'c': (23, 41, -26.5), 'k': 2.6, 'rot': [8, -6, 10], 'sag': 0.8, 'fold': 1},
    2: {'c': (-21, 25, -33.5), 'k': 1.9, 'rot': [-4, 18, -14], 'sag': 1.0, 'fold': -1},
    3: {'c': (27, 10, -31), 'k': 1.45, 'rot': [-20, -10, 7], 'sag': 0.5, 'fold': 1},
    4: {'c': (-41, 21, -2), 'k': 1.8, 'rot': [0, 84, -10], 'sag': 1.2, 'fold': 1},
    5: {'c': (41, 19, 2), 'k': 2.2, 'rot': [4, -86, 14], 'sag': 0.6, 'fold': -1},
    6: {'c': (-9, 55, -13.5), 'k': 1.25, 'rot': [-50, 10, 4], 'sag': 0.4, 'fold': -1},
    7: {'c': (-14, 34, 38.5), 'k': 1.6, 'rot': [0, 160, 8], 'sag': 1.0, 'fold': 1},
    8: {'c': (-31, 9, -30.5), 'k': 1.15, 'rot': [-12, 24, 18], 'sag': 1.3, 'fold': 1},
}


def tent_rest(n):
    """Rotations de repos (totales) de chaque os d'un tentacule."""
    t = TENTS[n]
    r = {f't{n}_1': [REST_PITCH[0], t['yaw'], 0]}
    for i in range(2, 7):
        r[f't{n}_{i}'] = [REST_PITCH[i - 1], t['curl'], 0]
    r[f't{n}_hand'] = list(REST_HAND)
    r[f't{n}_fingers'] = list(REST_FINGERS)
    r[f't{n}_tips'] = list(REST_TIPS)
    return r


def build():
    B('root', None, [0, 0, 0])
    B('body', 'root', [0, 0, 0])
    d = 0.5
    # La masse : couches empilées qui débordent, lobes, bosses, tumeurs.
    P('body', 'skirt', [-42, 0, -30], [84, 12, 62], 'flesh', d, rot=[0, 5, 0], piv=[0, 0, 0])
    P('body', 'belly', [-37, 10, -27], [74, 22, 56], 'flesh', d, rot=[0, -4, 0], piv=[0, 0, 0])
    P('body', 'upper', [-29, 30, -22], [57, 18, 45], 'flesh', d, rot=[0, 7, 0], piv=[0, 39, 0])
    P('body', 'crown', [-21, 46, -15], [38, 10, 30], 'flesh', d, rot=[4, -6, 3], piv=[0, 51, 0])
    P('body', 'lobe_r', [-47, 5, -14], [16, 27, 32], 'flesh', d, rot=[0, 0, 9], piv=[-39, 5, 2])
    P('body', 'lobe_l', [31, 4, -12], [16, 25, 30], 'flesh', d, rot=[0, 0, -8], piv=[39, 4, 3])
    P('body', 'hump', [-23, 22, 18], [44, 25, 19], 'flesh', d, rot=[-8, 0, 0], piv=[0, 22, 27])
    P('body', 'bulge_fr', [-27, 15, -33], [15, 23, 10], 'flesh', d, rot=[0, -10, 0], piv=[-19, 26, -28])
    P('body', 'lump_a', [-37, 27, -25], [14, 10, 14], 'flesh', d, rot=[10, 20, -15], piv=[-30, 32, -18])
    P('body', 'lump_b', [25, 29, -20], [12, 9, 12], 'flesh', d, rot=[-10, 30, 12], piv=[31, 33, -14])
    P('body', 'lump_c', [-31, 43, -2], [14, 9, 16], 'flesh', d, rot=[0, -15, 12], piv=[-24, 47, 6])
    P('body', 'lump_d', [19, 43, 2], [13, 10, 14], 'flesh', d, rot=[8, 25, -10], piv=[25, 48, 9])
    P('body', 'lump_e', [-14, 6, 27], [28, 18, 10], 'flesh', d, rot=[-12, 0, 0], piv=[0, 6, 30])
    P('body', 'lump_f', [32, 4, -30], [11, 10, 11], 'flesh', d, rot=[0, 35, 0], piv=[37, 4, -25])
    P('body', 'lump_g', [-44, 3, -29], [11, 9, 10], 'flesh', d, rot=[0, -30, 0], piv=[-39, 3, -24])
    P('body', 'tumor_top', [6, 54, -8], [13, 9, 13], 'flesh', d, rot=[0, 20, 8], piv=[12, 54, -1])
    P('body', 'tumor_side', [-43, 29, 8], [11, 12, 15], 'flesh', d)
    P('body', 'belly_roll', [-22, 0, -36], [44, 8, 9], 'flesh', d)

    # La gueule verticale au centre-avant : fond de gorge (lumineux), bourrelets haut et bas, deux lèvres-battants.
    B('maw', 'body', [0, 28, -32])
    P('maw', 'throat', [-7, 10, -31.5], [14, 36, 3], 'throat', 1.0)
    P('maw', 'gum_top', [-13, 44.5, -37], [26, 6, 8], 'gum', 0.5, rot=[-8, 0, 0], piv=[0, 45, -33])
    P('maw', 'gum_bot', [-13, 6, -37.5], [26, 6, 9], 'gum', 0.5, rot=[8, 0, 0], piv=[0, 11, -33])
    B('eyes', 'maw', [0, 28, -33])
    for side, sx in (('r', -1), ('l', 1)):
        bn = 'maw_' + side
        B(bn, 'maw', [sx * 12, 28, -29], rot=[0, -sx * 7, 0])
        x0 = 3 if sx > 0 else -12
        P(bn, 'lip_' + side, [x0, 8.5, -38], [9, 39, 9], 'lip', 1.0, side=side)
        ys = [12, 20.5, 29, 37.5] if sx < 0 else [16, 24.5, 33, 41]
        for i, y in enumerate(ys):
            h = (6.5, 5, 7, 4.5)[i] if sx < 0 else (5, 7.5, 4.5, 6)[i]
            tx = -3.2 if sx < 0 else 0.4
            P(bn, f'tooth_{side}{i}', [tx, y - h / 2, -36.5], [2.8, h, 2.2], 'tooth', 1.0,
              rot=[0, 0, (-14 if sx < 0 else 14) * (1 if i % 2 else -0.6)], piv=[tx + (1.4 - sx * 1.4), y, -35.4])

    # Les visages des copiés.
    for i, f in FACES.items():
        cx, cy, cz = f['c']
        k, sag = f['k'], f['sag']
        fn = f'face{i}'
        B(fn, 'body', [cx, cy, cz], rot=f['rot'])
        P(fn, f'plate{i}', [cx - 5 * k, cy - 6 * k, cz - 0.8 * k], [10 * k, 12 * k, 2.2 * k], 'plate', 1 / k, face=i)
        P(fn, f'nose{i}', [cx - 1 * k, cy - 3 * k, cz - 1.8 * k], [2 * k, 3 * k, 0.8 * k], 'nose', 1 / k)
        ey = cy + 1.5 * k
        B(fn + '_eyes', fn, [cx, ey - sag * k / 2, cz - 1.0 * k])
        e = 2.6 * k
        P(fn + '_eyes', f'eye{i}r', [cx - 2.5 * k - e / 2, ey - sag * k - e / 2, cz - 1.2 * k - e / 2], [e, e, e], 'eye', 3 / e)
        P(fn + '_eyes', f'eye{i}l', [cx + 2.5 * k - e / 2, ey - e / 2, cz - 1.2 * k - e / 2], [e, e, e], 'eye', 3 / e)
        B(fn + '_jaw', fn, [cx, cy - 3 * k, cz - 0.6 * k])
        P(fn + '_jaw', f'jaw{i}', [cx - 3 * k, cy - 6 * k, cz - 1.7 * k], [6 * k, 3 * k, 1.6 * k], 'jaw', 1 / k)
        s = f['fold']
        if i in (6, 8):
            continue
        P(fn, f'fold{i}', [cx + (2.5 * k if s > 0 else -6.5 * k), cy + 1.5 * k, cz - 1.3 * k], [4 * k, 6 * k, 3 * k], 'flesh',
          0.5, rot=[0, 0, -28 * s], piv=[cx + 4.5 * s * k, cy + 4.5 * k, cz])

    # Les sacs de gestation sur le dessus.
    sacs = {1: ((-11, 56, -3), 13, 16, 12, (0, 0, -8)), 2: ((14, 56, 6), 10, 13, 10, (6, 0, 12)),
            3: ((-1, 45, 25), 9, 11, 9, (-24, 0, 4))}
    for i, ((x, y, z), w, h, dd, rot) in sacs.items():
        bn = f'sac{i}'
        B(bn, 'body', [x, y, z], rot=list(rot))
        P(bn, f'sac{i}', [x - w / 2, y + 2.5, z - dd / 2], [w, h, dd], 'sac', 1.0, n=i)
        if i == 1:
            P(bn, 'sac_cap1', [x - 4, y + 2.5 + h - 0.5, z - 3.5], [8, 3, 7], 'sac', 1.0, n=0)

    # Les quatre bras-tentacules : segments le long de -Z (devant), la pose de repos est dans les os.
    for n, t in TENTS.items():
        ax, ay, az = t['att']
        rest = tent_rest(n)
        z = az
        B(f'tentacle{n}', 'body', [ax, ay, az])   # conteneur vide du bras (à cacher / viser depuis Java)
        parent = f'tentacle{n}'
        for i in range(6):
            bn = f't{n}_{i + 1}'
            B(bn, parent, [ax, ay, z], rot=rest[bn])
            w, L = SEG_W[i], SEG_L[i]
            ov = w * 0.45
            P(bn, f'seg{n}_{i + 1}', [ax - w / 2, ay - w / 2, z - L], [w, w, L + ov], 'tentacle', 1.0, share=f'seg_{i + 1}', i=i)
            parent = bn
            z -= L
        hb = f't{n}_hand'
        B(hb, parent, [ax, ay, z], rot=rest[hb])
        P(hb, f'palm{n}', [ax - 3.6, ay - 1.3, z - PALM_D], [7.2, 2.6, PALM_D + 1.5], 'palm', 1.0, share='palm')
        tx = 1 if ax < 0 else -1   # pouce du côté intérieur (vers l'axe de la bête)
        P(hb, f'thumb{n}', [ax + tx * 3.2 - 0.8, ay - 1.0, z - 6.5], [1.6, 1.6, 7.5], 'finger', 1.0,
          rot=[8, -tx * 38, 0], piv=[ax + tx * 3.2, ay, z - 2], share='thumb')
        B(f'hand{n}', hb, [ax, ay - 3.5, z - PALM_D - 4])
        fb = f't{n}_fingers'
        zf = z - PALM_D
        B(fb, hb, [ax, ay, zf], rot=rest[fb])
        tb = f't{n}_tips'
        B(tb, fb, [ax, ay, zf - FING_L], rot=rest[tb])
        for j, (ox, sp) in enumerate(((-2.4, 7), (0, 0), (2.4, -7))):
            P(fb, f'fing{n}_{j}', [ax + ox - 0.8, ay - 0.8, zf - FING_L], [1.6, 1.6, FING_L + 0.6], 'finger', 1.0,
              rot=[0, sp, 0], piv=[ax + ox, ay, zf], share=f'fing_{j}')
            ox2 = ox - math.sin(math.radians(sp)) * FING_L * -1   # suit l'écart du doigt
            P(tb, f'tip{n}_{j}', [ax + ox2 - 0.65, ay - 0.65, zf - FING_L - TIP_L], [1.3, 1.3, TIP_L + 0.5], 'fingertip', 1.0,
              rot=[0, sp * 1.4, 0], piv=[ax + ox2, ay, zf - FING_L], share=f'tip_{j}')


def pack():
    """Étagères : chaque zone (ou groupe partagé) reçoit une place unique dans la texture."""
    groups = {}
    for p in PARTS:
        groups.setdefault(p['share'] or p['tag'], []).append(p)
    keys = sorted(groups, key=lambda g: (-(groups[g][0]['uvd'][2] + groups[g][0]['uvd'][1]),
                                         -(groups[g][0]['uvd'][0] + groups[g][0]['uvd'][2])))
    x = y = row_h = 0
    for g in keys:
        w, h, d = groups[g][0]['uvd']
        fw, fh = 2 * d + 2 * w, d + h
        if x + fw > TW:
            x, y, row_h = 0, y + row_h, 0
        for p in groups[g]:
            p['uv'] = (x, y)
            p['owner'] = p is groups[g][0]
        x += fw
        row_h = max(row_h, fh)
    if y + row_h > TH:
        raise SystemExit(f'texture trop petite : {y + row_h} > {TH}')
    return y + row_h


def regions(p):
    return box_regions(p['uv'][0], p['uv'][1], *p['uvd'])


def part(tag):
    return next(p for p in PARTS if p['tag'] == tag)


def geo_json():
    bones = []
    for b in BONES:
        cubes = [cube(p['origin'], p['size'], faces(p['uv'][0], p['uv'][1], *p['uvd']), rotation=p['rot'], pivot=p['piv'])
                 for p in PARTS if p['bone'] == b['name']]
        bones.append(bone(b['name'], b['pivot'], parent=b['parent'], cubes=cubes or None, rotation=b['rot']))
    return geometry('geometry.' + NAME, TW, TH, bones, visible=(16, 9, 3))


# ================================================================ cinématique (mêmes conventions que geo_preview)
def mm(a, b):
    return [[sum(a[i][k] * b[k][j] for k in range(4)) for j in range(4)] for i in range(4)]


def ident():
    return [[1.0 if i == j else 0.0 for j in range(4)] for i in range(4)]


def tr(x, y, z):
    m = ident()
    m[0][3], m[1][3], m[2][3] = x, y, z
    return m


def rx_(d):
    c, s = math.cos(math.radians(d)), math.sin(math.radians(d))
    return [[1, 0, 0, 0], [0, c, -s, 0], [0, s, c, 0], [0, 0, 0, 1]]


def ry_(d):
    c, s = math.cos(math.radians(d)), math.sin(math.radians(d))
    return [[c, 0, s, 0], [0, 1, 0, 0], [-s, 0, c, 0], [0, 0, 0, 1]]


def rz_(d):
    c, s = math.cos(math.radians(d)), math.sin(math.radians(d))
    return [[c, -s, 0, 0], [s, c, 0, 0], [0, 0, 1, 0], [0, 0, 0, 1]]


def app(m, p):
    return tuple(m[i][0] * p[0] + m[i][1] * p[1] + m[i][2] * p[2] + m[i][3] for i in range(3))


def world(pose, totals=None):
    """Positions (espace modèle) du pivot de chaque os. pose = valeurs d'animation ; totals = rotations totales
    imposées (remplacent repos + animation)."""
    mats, out = {}, {}
    totals = totals or {}
    for b in BONES:
        n = b['name']
        par = mats[b['parent']] if b['parent'] else ident()
        p = b['pivot']
        a = pose.get(n, {})
        if n in totals:
            r = totals[n]
        else:
            rest = b['rot'] or [0, 0, 0]
            ar = a.get('rotation', [0, 0, 0])
            r = [rest[0] + ar[0], rest[1] + ar[1], rest[2] + ar[2]]
        pos = a.get('position', [0, 0, 0])
        sc = a.get('scale', [1, 1, 1])
        m = mm(par, tr(-pos[0], pos[1], pos[2]))
        m = mm(m, tr(-p[0], p[1], p[2]))
        m = mm(m, mm(mm(rz_(r[2]), ry_(-r[1])), rx_(-r[0])))
        m = mm(m, [[sc[0], 0, 0, 0], [0, sc[1], 0, 0], [0, 0, sc[2], 0], [0, 0, 0, 1]])
        m = mm(m, tr(p[0], -p[1], -p[2]))
        mats[n] = m
        q = app(m, (-p[0], p[1], p[2]))
        out[n] = (-q[0], q[1], q[2])
    return out


def chain_totals(n, rp, ry, bp, by, hand=None, fingers=None, tips=None, wave=None):
    """Rotations totales d'un tentacule : racine (rp, ry), courbure uniforme (bp, by) sur les segments suivants."""
    t = {f't{n}_1': [rp, ry, 0]}
    for i in range(2, 7):
        w = wave[i - 2] if wave else 0
        t[f't{n}_{i}'] = [bp + w, by, 0]
    t[f't{n}_hand'] = list(hand or REST_HAND)
    t[f't{n}_fingers'] = list(fingers or REST_FINGERS)
    t[f't{n}_tips'] = list(tips or REST_TIPS)
    return t


def solve(n, target, init, free, extra=None, body_pose=None, avoid_body=True, low=4.0, reg=0.02):
    """Cherche les paramètres de chain_totals qui amènent hand<n> sur target (descente coordonnée)."""
    params = list(init)
    body_pose = body_pose or {}

    def cost(ps):
        tot = chain_totals(n, *ps, **(extra or {}))
        w = world(body_pose, tot)
        h = w[f'hand{n}']
        c = sum((h[i] - target[i]) ** 2 for i in range(3))
        for i in range(2, 7):
            x, y, z = w[f't{n}_{i}']
            if y < low:
                c += 4 * (low - y) ** 2
            if avoid_body and abs(x) < 33 and -26 < z < 26 and y < 46:
                c += 30
        for name in ('fingers', 'tips'):
            y = w[f't{n}_{name}'][1]
            if y < low - 2:
                c += 4 * (low - 2 - y) ** 2
        c += reg * (ps[2] ** 2 + ps[3] ** 2)
        return c

    best = cost(params)
    step = 16.0
    while step > 0.05:
        moved = False
        for i in free:
            for s in (step, -step):
                trial = list(params)
                trial[i] += s
                c = cost(trial)
                if c < best:
                    best, params, moved = c, trial, True
        if not moved:
            step *= 0.5
    tot = chain_totals(n, *params, **(extra or {}))
    return params, tot, world(body_pose, tot)[f'hand{n}']


def rest_of(bn):
    b = next(b for b in BONES if b['name'] == bn)
    return b['rot'] or [0, 0, 0]


def as_anim(totals):
    """Rotations totales -> valeurs d'animation (on retire la pose de repos des os)."""
    out = {}
    for bn, r in totals.items():
        rest = rest_of(bn)
        out[bn] = {'rotation': [r[0] - rest[0], r[1] - rest[1], r[2] - rest[2]]}
    return out


# ================================================================ textures
C = hexc
FLESH, FLESH_HI, FLESH_LO = C('#a48287'), C('#d3aba8'), C('#654258')
PURPLE, BRUISE, VEIN, VEIN2 = C('#6c4064'), C('#3f2240'), C('#2a1026'), C('#4d1a38')
YELLOW, PUS = C('#a99464'), C('#d8c98a')
RAW, RAW_LO, RAW_HI = C('#7c2434'), C('#3a0812'), C('#b0404c')
SKIN, SKIN_HI, SKIN_LO = C('#e2d2c6'), C('#f6ece2'), C('#a08a8c')
SOCKET, MOUTH, TOOTH, TOOTH_LO = C('#1c0a10'), C('#120306'), C('#ddd0a6'), C('#8a7448')
IRIS, PUPIL, WHITE, EYEVEIN = C('#e8dc8a'), C('#120a08'), C('#e6e0d4'), C('#b0383c')
MEMB, MEMB_HI, MEMB_LO, FETUS = C('#e0c09a'), C('#f8e6c4'), C('#a07c6a'), C('#3a1c26')
NAIL, NAIL_LO = C('#5a4a38'), C('#2a2018')
CLEAR = (0, 0, 0, 0)
FACE_K = {'north': 1.0, 'south': 0.9, 'east': 0.86, 'west': 0.86, 'up': 1.08, 'down': 0.6}

_rng = random.Random(1717)
PERM = list(range(256))
_rng.shuffle(PERM)
PERM += PERM


def _h(x, y, z):
    return PERM[(PERM[(PERM[x & 255] + y) & 255] + z) & 255] / 255.0


def vnoise(x, y, z):
    xi, yi, zi = math.floor(x), math.floor(y), math.floor(z)
    xf, yf, zf = x - xi, y - yi, z - zi
    u, v, w = xf * xf * (3 - 2 * xf), yf * yf * (3 - 2 * yf), zf * zf * (3 - 2 * zf)

    def lerp(a, b, t):
        return a + (b - a) * t
    x0 = lerp(lerp(_h(xi, yi, zi), _h(xi + 1, yi, zi), u), lerp(_h(xi, yi + 1, zi), _h(xi + 1, yi + 1, zi), u), v)
    x1 = lerp(lerp(_h(xi, yi, zi + 1), _h(xi + 1, yi, zi + 1), u), lerp(_h(xi, yi + 1, zi + 1), _h(xi + 1, yi + 1, zi + 1), u), v)
    return lerp(x0, x1, w)


def fbm(x, y, z, octaves=3):
    s, a, tot = 0.0, 1.0, 0.0
    for o in range(octaves):
        s += a * vnoise(x * (2 ** o) + 31 * o, y * (2 ** o) + 17 * o, z * (2 ** o) + 7 * o)
        tot += a
        a *= 0.5
    return s / tot


def shade(col, k):
    return (clamp(col[0] * k), clamp(col[1] * k), clamp(col[2] * k), col[3] if len(col) > 3 else 255)


def texel_pos(p, face, i, j):
    o, s = p['origin'], p['size']
    W, H, D = p['uvd']
    x0, y0, z0 = o
    x1, y1, z1 = o[0] + s[0], o[1] + s[1], o[2] + s[2]
    fx, fy, fz = (i + 0.5) / W, (j + 0.5) / H, (i + 0.5) / D
    if face == 'north':
        return x0 + fx * s[0], y1 - fy * s[1], z0
    if face == 'south':
        return x1 - fx * s[0], y1 - fy * s[1], z1
    if face == 'east':
        return x0, y1 - fy * s[1], z1 - fz * s[2]
    if face == 'west':
        return x1, y1 - fy * s[1], z0 + fz * s[2]
    gz = (j + 0.5) / D
    if face == 'up':
        return x1 - fx * s[0], y1, z0 + gz * s[2]
    return x1 - fx * s[0], y0, z0 + gz * s[2]


def flesh_color(x, y, z, face, rng, raw=0.0):
    n = fbm(x / 13.0, y / 13.0, z / 13.0)
    col = mix(FLESH_LO, FLESH_HI, max(0.0, min(1.0, (n - 0.25) * 1.7)))
    m = vnoise(x / 24.0 + 40, y / 24.0, z / 24.0 + 9)
    if m > 0.6:
        col = mix(col, PURPLE, min(0.65, (m - 0.6) * 2.6))
    b = vnoise(x / 9.0 + 70, y / 9.0 + 3, z / 9.0)
    if b > 0.72:
        col = mix(col, BRUISE, min(0.55, (b - 0.72) * 3))
    if raw:
        col = mix(col, RAW, raw)
    v1 = abs(vnoise(x / 11.0 + 5, y / 11.0 + 80, z / 11.0) - 0.5)
    v2 = abs(vnoise(x / 5.0 + 200, y / 5.0, z / 5.0 + 50) - 0.5)
    if v1 < 0.035:
        col = mix(col, VEIN, 0.78)
    elif v1 < 0.06:
        col = mix(col, VEIN2, 0.35)
    elif v2 < 0.022:
        col = mix(col, VEIN2, 0.55)
    s = vnoise(x / 3.0 + 9, y / 3.0 + 9, z / 3.0 + 300)
    if s > 0.86:
        col = mix(col, PUS, 0.55)
    elif s > 0.8:
        col = mix(col, YELLOW, 0.35)
    if y < 7:
        col = mix(col, BRUISE, 0.55 * (7 - y) / 7)
    return jitter(shade(col, FACE_K[face]), 4, rng)


class Painter:
    def __init__(self):
        self.c = Canvas(TW, TH)
        self.g = Canvas(TW, TH)
        self.rng = new_rng(5150)

    def px(self, p, face, x, y, col, glow=None):
        fx, fy, w, h = regions(p)[face]
        if 0 <= x < w and 0 <= y < h:
            self.c.set(fx + x, fy + y, col)
            if glow:
                self.g.set(fx + x, fy + y, glow)

    def get(self, p, face, x, y):
        fx, fy, w, h = regions(p)[face]
        return self.c.get(fx + x, fy + y)

    def blend(self, p, face, x, y, col, t):
        fx, fy, w, h = regions(p)[face]
        if 0 <= x < w and 0 <= y < h:
            self.c.set(fx + x, fy + y, mix(self.c.get(fx + x, fy + y), col, t))

    def each(self, p, fn):
        for face, (fx, fy, w, h) in regions(p).items():
            for j in range(h):
                for i in range(w):
                    self.c.set(fx + i, fy + j, fn(face, i, j, w, h))

    # -- chair de la masse
    def flesh(self, p):
        self.each(p, lambda f, i, j, w, h: flesh_color(*texel_pos(p, f, i, j), f, self.rng))
        # ombre de contact sous les lobes et reflets humides sur le dessus
        for i in range(regions(p)['up'][2]):
            for j in range(regions(p)['up'][3]):
                if self.rng.random() < 0.025:
                    self.blend(p, 'up', i, j, C('#ead0cc'), 0.6)

    # -- tentacule : chair + plis annulaires + dessous plus rose
    def tentacle(self, p):
        i_seg = p['info']['i']

        def fn(f, i, j, w, h):
            x, y, z = texel_pos(p, f, i, j)
            col = flesh_color(x * 1.3, y * 1.3 + 40, z * 1.3, f, self.rng, raw=0.08)
            along = z
            if f in ('east', 'west', 'up', 'down'):
                ring = (int(-along) + i_seg) % 4 == 0
                if ring:
                    col = mix(col, VEIN, 0.4)
            if f == 'down':
                col = mix(col, C('#b88a8a'), 0.3)
            if f in ('north', 'south'):
                col = mix(col, FLESH_LO, 0.3)
            return col
        self.each(p, fn)

    def palm(self, p):
        def fn(f, i, j, w, h):
            col = mix(SKIN, SKIN_LO, 0.25 + 0.2 * self.rng.random())
            if f == 'up':
                col = mix(col, FLESH, 0.35)   # dos de la main gris violacé
                if j % 3 == 0 and self.rng.random() < 0.7:
                    col = mix(col, VEIN2, 0.4)   # tendons
            if f == 'down':
                col = mix(col, C('#c49a96'), 0.3)
            if f == 'south':
                col = mix(col, FLESH, 0.6)   # le poignet se fond dans le tentacule
            return jitter(shade(col, FACE_K[f]), 3, self.rng)
        self.each(p, fn)

    def finger(self, p):
        def fn(f, i, j, w, h):
            col = mix(SKIN, SKIN_LO, 0.2 + 0.25 * self.rng.random())
            if f in ('east', 'west', 'up', 'down'):
                L = w if f in ('up', 'down') else w
                t = i if f in ('east', 'west') else j
                if t in (2, 6):
                    col = mix(col, SKIN_LO, 0.6)   # plis des phalanges
            return jitter(shade(col, FACE_K[f]), 3, self.rng)
        self.each(p, fn)

    def fingertip(self, p):
        def fn(f, i, j, w, h):
            col = mix(SKIN, SKIN_LO, 0.3 + 0.2 * self.rng.random())
            if f in ('east', 'west'):
                if i <= 2:
                    col = mix(NAIL, NAIL_LO, 0.4 * (2 - i) / 2)
            elif f in ('up', 'down'):
                if j >= h - 3:
                    col = mix(NAIL, NAIL_LO, 0.3 * (j - (h - 3)) / 2)
            elif f == 'north':
                col = NAIL_LO
            return jitter(shade(col, FACE_K[f]), 3, self.rng)
        self.each(p, fn)

    # -- gueule
    def throat(self, p):
        for face, (fx, fy, w, h) in regions(p).items():
            for j in range(h):
                for i in range(w):
                    dx = (i - (w - 1) / 2) / (w / 2)
                    dy = (j - (h - 1) / 2) / (h / 2)
                    r = min(1.0, math.hypot(dx * 1.0, dy * 0.75))
                    ring = 0.5 + 0.5 * math.sin(j * 1.9)
                    col = mix(C('#e0283a'), C('#2a0208'), min(1.0, r ** 0.7 * 1.1))
                    col = mix(col, C('#200206'), 0.45 * ring * (0.3 + r))
                    if j % 5 == 2 and abs(dx) > 0.55 and face == 'north':
                        col = mix(TOOTH, TOOTH_LO, 0.5)   # dents de la gorge, au fond
                    if face == 'north':
                        self.c.set(fx + i, fy + j, jitter(col, 4, self.rng))
                        a = int(255 * max(0.0, 1 - r * 0.8) * (0.75 + 0.25 * (1 - ring)))
                        if a > 20:
                            self.g.set(fx + i, fy + j, (255, 40 + int(40 * (1 - r)), 40, a))
                    else:
                        self.c.set(fx + i, fy + j, jitter(shade(RAW_LO, 0.8), 3, self.rng))

    def gum(self, p):
        top = p['tag'] == 'gum_top'

        def fn(f, i, j, w, h):
            x, y, z = texel_pos(p, f, i, j)
            col = flesh_color(x, y, z, f, self.rng, raw=0.15)
            edge = (j == h - 1) if top else (j == 0)
            if f == 'north' and edge:
                col = mix(RAW, RAW_LO, 0.3)
            if (f == 'down' and top) or (f == 'up' and not top):
                col = jitter(mix(RAW, RAW_LO, 0.5), 5, self.rng)
            return col
        self.each(p, fn)
        # rangée de petites dents peintes sur le bord intérieur
        f = 'down' if top else 'up'
        w, h = regions(p)[f][2:]
        for i in range(1, w - 1):
            if i % 2:
                self.px(p, f, i, h - 1 if top else 0, jitter(TOOTH, 6, self.rng))
                self.px(p, 'north', i, h - 1 if top else 0, jitter(mix(TOOTH, TOOTH_LO, 0.3), 6, self.rng))

    def lip(self, p):
        side = p['info']['side']
        inner = 'west' if side == 'r' else 'east'

        def fn(f, i, j, w, h):
            x, y, z = texel_pos(p, f, i, j)
            col = flesh_color(x, y, z, f, self.rng, raw=0.06)
            if f == inner:
                col = jitter(mix(RAW, RAW_LO, 0.35 + 0.35 * ((j % 3) == 0)), 5, self.rng)
            if f == 'north':
                edge = (w - 1 - i) if side == 'r' else i     # distance au bord intérieur
                # la lèvre est plus épaisse au milieu : bord rouge qui s'élargit au centre
                mid = 1 - abs(j - (h - 1) / 2) / ((h - 1) / 2)
                if edge == 0:
                    col = mix(RAW_HI, RAW_LO, 0.3)
                elif edge < 1 + 2.2 * mid:
                    col = mix(col, RAW, 0.7 - 0.15 * edge)
                elif edge == w - 1:
                    col = mix(col, FLESH_LO, 0.4)
                # plis de la lèvre (rides horizontales)
                if j % 4 == 1 and edge > 0:
                    col = mix(col, VEIN2, 0.35)
            return col
        self.each(p, fn)
        # moignons de dents peints sur le bord intérieur de la face avant
        w, h = regions(p)['north'][2:]
        col_x = w - 1 if side == 'r' else 0
        for j in range(1, h - 1, 2):
            if self.rng.random() < 0.75:
                self.px(p, 'north', col_x, j, jitter(mix(TOOTH, TOOTH_LO, self.rng.random() * 0.4), 5, self.rng))
        # face intérieure : chair crue à côtes sombres, une rangée de crocs le long du bord avant
        dw = regions(p)[inner][2]
        front = 0 if inner == 'west' else dw - 1      # colonne du bord avant (z min)
        step = -1 if front == dw - 1 else 1
        for j in range(h):
            for i in range(dw):
                col = mix(RAW, RAW_LO, 0.25 + 0.5 * (j % 4 == 0) + 0.04 * abs(i - front))
                self.px(p, inner, i, j, jitter(col, 5, self.rng))
        for j in range(1, h - 1):
            if j % 3 != 0:
                self.px(p, inner, front, j, jitter(mix(TOOTH, TOOTH_LO, 0.15 + 0.3 * (j % 3 == 2)), 6, self.rng))
                if j % 3 == 1:
                    self.px(p, inner, front + step, j, jitter(mix(TOOTH, TOOTH_LO, 0.4), 6, self.rng))

    def tooth(self, p):
        def fn(f, i, j, w, h):
            t = j / max(1, h - 1)
            col = mix(TOOTH_LO, TOOTH, 0.3 + 0.7 * t if f != 'down' else 1.0)
            if j == 0:
                col = mix(col, RAW, 0.55)   # gencive
            if self.rng.random() < 0.12:
                col = mix(col, C('#6a5030'), 0.5)
            return jitter(shade(col, FACE_K[f]), 4, self.rng)
        self.each(p, fn)

    # -- visages
    FACE_GRID = ['mppppppppm',
                 'pppwppwppp',
                 'pbbbppbbbp',
                 'psssppsssp',
                 'psssppsssp',
                 'pssspsssp ',
                 'pdddnndddp',
                 'pkkpnnpkkp',
                 'pkpphhppkp',
                 'pcTTTTTTcp',
                 'pcMMMMMMcp',
                 'mmMMMMMMmm']

    def plate(self, p):
        i_face = p['info']['face']
        rng = self.rng
        tone = [SKIN, C('#dcc6ba'), C('#e4d4be'), C('#d4c4c4'), C('#e6cdbb'), C('#d8bdb4'), C('#dccacb'), C('#d0bca6')][i_face - 1]
        melt_side = FACES[i_face]['fold']
        # côtés et dessous : la peau se fond dans la chair
        for face, (fx, fy, w, h) in regions(p).items():
            if face == 'north':
                continue
            for j in range(h):
                for i in range(w):
                    x, y, z = texel_pos(p, face, i, j)
                    col = mix(flesh_color(x, y, z, face, rng), tone, 0.15)
                    self.c.set(fx + i, fy + j, col)
        fx, fy, w, h = regions(p)['north']
        for j, line in enumerate(self.FACE_GRID):
            for i, ch in enumerate(line):
                base = jitter(mix(tone, SKIN_LO, 0.12 * abs(i - 4.5) / 4.5 + 0.1 * j / 11), 3, rng)
                col = {
                    'p': base, 'm': mix(base, FLESH, 0.5), 'w': mix(base, SKIN_LO, 0.45), 'b': mix(base, C('#4a3a36'), 0.6),
                    's': mix(SOCKET, base, 0.18), 'd': mix(base, C('#7a5a6a'), 0.4), 'n': mix(base, SKIN_LO, 0.3),
                    'k': mix(base, C('#b88a8a'), 0.3), 'h': mix(base, SOCKET, 0.55), 'c': mix(base, RAW_LO, 0.45),
                    'T': jitter(TOOTH, 8, rng) if i % 2 else MOUTH, 'M': mix(MOUTH, RAW_LO, 0.25 * (j == 10)), ' ': mix(base, FLESH, 0.7),
                }[ch]
                # fonte : un côté et le bas glissent dans la chair, avec des coulures
                x, y, z = texel_pos(p, 'north', i, j)
                side = (i / 9.0) if melt_side > 0 else (1 - i / 9.0)
                melt = max(0.0, (side - 0.55) * 1.6) + max(0.0, (j - 8) / 6) * (0.6 if ch not in 'TM' else 0)
                melt += (fbm(x / 3.0, y / 3.0, z / 3.0) - 0.5) * 0.9
                if ch not in 'sTM' and melt > 0.2:
                    col = mix(col, flesh_color(x, y, z, 'north', rng), min(0.85, melt))
                self.c.set(fx + i, fy + j, col)
        # coulures de peau pâle sur la chair des côtés (vers le bas)
        for k in range(3):
            i = rng.randrange(1, w - 1)
            self.blend(p, 'north', i, 11, tone, 0.5)

    def nose(self, p):
        def fn(f, i, j, w, h):
            col = mix(SKIN, SKIN_LO, 0.15 + 0.1 * self.rng.random())
            if f == 'north':
                if j == h - 1:
                    col = mix(col, SOCKET, 0.5)
                if j == 0:
                    col = mix(col, SKIN_HI, 0.3)
            if f == 'down':
                col = mix(SOCKET, SKIN_LO, 0.3)
            return jitter(shade(col, FACE_K[f]), 3, self.rng)
        self.each(p, fn)

    def eye(self, p):
        rng = self.rng
        for face, (fx, fy, w, h) in regions(p).items():
            for j in range(h):
                for i in range(w):
                    col = jitter(mix(WHITE, C('#d8b8b0'), 0.25 * rng.random()), 4, rng)
                    if face in ('up', 'down', 'east', 'west', 'south') and rng.random() < 0.3:
                        col = mix(col, EYEVEIN, 0.6)
                    glow = None
                    if face == 'north':
                        if (i, j) == (1, 1):
                            col, glow = PUPIL, (60, 40, 10, 140)
                        elif i == 1 or j == 1:
                            col, glow = jitter(IRIS, 6, rng), (255, 244, 170, 255)
                        else:
                            col = mix(WHITE, EYEVEIN, 0.25)
                    self.c.set(fx + i, fy + j, col)
                    if glow:
                        self.g.set(fx + i, fy + j, glow)

    def jaw(self, p):
        def fn(f, i, j, w, h):
            col = jitter(mix(SKIN, SKIN_LO, 0.2), 3, self.rng)
            if f == 'north':
                if j == 0:
                    col = mix(C('#9a6a6c'), RAW_LO, 0.2)    # lèvre inférieure
                elif j == h - 1:
                    col = mix(col, FLESH, 0.45)
            if f == 'up':
                col = jitter(TOOTH, 8, self.rng) if (i + j) % 2 == 0 and j == h - 1 else MOUTH
            if f == 'south':
                col = MOUTH
            if f in ('east', 'west', 'down'):
                col = mix(col, FLESH, 0.4)
            return shade(col, FACE_K[f])
        self.each(p, fn)

    # -- sacs : membrane pâle, silhouette recroquevillée devinée à travers
    FETUS = ['..........',
             '...###....',
             '..#####...',
             '..#####...',
             '...###....',
             '...####...',
             '..######..',
             '.########.',
             '.###..###.',
             '.##...####',
             '.###.####.',
             '..######..',
             '...####...']

    def sac(self, p):
        """Membrane tendue, rétro-éclairée (couche lumineuse faible) : la silhouette sombre se détache dessus."""
        rng = self.rng
        n = p['info']['n']
        for fi, (face, (fx, fy, w, h)) in enumerate(regions(p).items()):
            for j in range(h):
                for i in range(w):
                    dx = (i - (w - 1) / 2) / max(1, w / 2)
                    dy = (j - (h - 1) / 2) / max(1, h / 2)
                    r = min(1.0, math.hypot(dx, dy))
                    col = mix(MEMB_HI, MEMB_LO, r ** 2 * 0.9)
                    col = mix(col, C('#d8a888'), 0.18 * rng.random())
                    lit = max(0.0, 1 - r) * 0.8
                    inside = False
                    if face in ('north', 'south', 'east', 'west') and n:
                        gx = int((i + 0.5) / w * 10)
                        gy = int((j + 0.5) / h * 13)
                        if face in ('south', 'west'):
                            gx = 9 - gx
                        if self.FETUS[gy][gx] == '#':
                            inside = True
                            col = mix(col, FETUS, 0.82 if face == 'north' else 0.72)
                    elif face == 'up' and n and r < 0.45:
                        inside = True
                        col = mix(col, FETUS, 0.55)
                    v = abs(vnoise(i / 2.5 + n * 10, j / 2.5, fi * 7) - 0.5)
                    if v < 0.025 and not inside:
                        col = mix(col, C('#a8303c'), 0.55)
                    if r > 0.92:
                        col = mix(col, C('#8a5a5a'), 0.4)   # bords plus épais, rosés
                    self.c.set(fx + i, fy + j, jitter(shade(col, FACE_K[face] ** 0.5), 3, rng))
                    if not inside and face != 'down':
                        a = int(70 + 60 * lit)
                        self.g.set(fx + i, fy + j, (255, 214, 150, a))
        if n:
            # reflet mouillé et deux points sombres (les yeux fermés de la copie)
            self.px(p, 'north', 2, 2, C('#fff6ee'))
            self.px(p, 'north', 3, 2, C('#f8e8dc'))


def paint():
    pt = Painter()
    for p in PARTS:
        if p.get('owner', True):
            getattr(pt, p['mat'])(p)
    return pt.c, pt.g


# ================================================================ animations
def frames(seq):
    """seq = [(t, pose, easing)] ; pose = {os: {canal: valeur}} ; un canal absent d'une pose vaut le repos."""
    chans = []
    for _, pose, _ in seq:
        for b, d in pose.items():
            for ch in d:
                if (b, ch) not in chans:
                    chans.append((b, ch))
    out = {}
    for b, ch in chans:
        pts = []
        for t, pose, e in seq:
            v = pose.get(b, {}).get(ch, [1, 1, 1] if ch == 'scale' else [0, 0, 0])
            pts.append((t, v, e) if e else (t, v))
        out.setdefault(b, {})[ch] = kf(*pts)
    return out


def sampled(L, fn, n, loop=True):
    return kf(*[(L * i / n, fn(L * i / n if (i < n or not loop) else 0.0)) for i in range(n + 1)])


def merge(*poses):
    """Additionne des poses (rotations / positions s'ajoutent ; scale se multiplie)."""
    out = {}
    for p in poses:
        for b, d in p.items():
            for ch, v in d.items():
                cur = out.setdefault(b, {}).get(ch)
                if cur is None:
                    out[b][ch] = list(v)
                elif ch == 'scale':
                    out[b][ch] = [cur[i] * v[i] for i in range(3)]
                else:
                    out[b][ch] = [cur[i] + v[i] for i in range(3)]
    return out


def lip_open(a, spread=None):
    """Lèvres de la gueule : a = angle d'ouverture (degrés), elles s'écartent comme deux battants vers l'avant."""
    s = spread if spread is not None else a / 12.0
    return {'maw_r': {'rotation': [0, a, 0], 'position': [-s, 0, 0]},
            'maw_l': {'rotation': [0, -a, 0], 'position': [s, 0, 0]}}


def face_scream(i, amount=1.0, eyes_x=0.0, eyes_y=0.0, pop=0.0):
    k = FACES[i]['k']
    return {f'face{i}_jaw': {'position': [0, -2.6 * k * amount, -0.4 * k * amount], 'rotation': [-14 * amount, 0, 0]},
            f'face{i}_eyes': {'rotation': [eyes_x, eyes_y, 0], 'position': [0, 0, -0.5 * k * pop]}}


def all_faces(fn):
    return merge(*[fn(i) for i in FACES])


def tent_offsets(n, rp=0.0, bp=0.0, ry=0.0, hand=0.0, fing=0.0):
    """Décalages d'animation simples d'un tentacule (racine, segments, main, doigts)."""
    out = {f't{n}_1': {'rotation': [rp, ry, 0]}}
    for i in range(2, 7):
        out[f't{n}_{i}'] = {'rotation': [bp, 0, 0]}
    out[f't{n}_hand'] = {'rotation': [hand, 0, 0]}
    out[f't{n}_fingers'] = {'rotation': [fing, 0, 0]}
    out[f't{n}_tips'] = {'rotation': [fing * 1.1, 0, 0]}
    return out


def anim_idle():
    L = 4.0
    b = {}
    b['body'] = {'scale': sampled(L, lambda t: [1 + 0.03 * math.sin(TAU * t / L) + 0.012 * math.sin(TAU * 3 * t / L + 1.0),
                                                1 + 0.045 * math.sin(TAU * t / L) + 0.01 * math.sin(TAU * 3 * t / L + 1.0),
                                                1 + 0.03 * math.sin(TAU * t / L) + 0.012 * math.sin(TAU * 3 * t / L + 1.0)], 24)}
    b['maw_r'] = {'rotation': sampled(L, lambda t: [0, 4 + 4 * math.sin(TAU * t / L - 0.6), 0], 12)}
    b['maw_l'] = {'rotation': sampled(L, lambda t: [0, -4 - 4 * math.sin(TAU * t / L - 0.4), 0], 12)}
    for i in FACES:
        ph = i * 0.79
        spd = (1, 2, 1, 1, 2, 1, 1, 2)[i - 1] * (1 if i % 3 else -1)
        k = FACES[i]['k']

        def eyes(t, ph=ph, spd=spd):
            a = TAU * spd * t / L + ph
            return [34 * math.sin(a), 30 * math.cos(a), 0]

        def jaw_amt(t, ph=ph, i=i):
            o = max(0.0, math.sin(TAU * t / L * (2 if i % 2 else 1) + ph * 1.7))
            return o ** 3

        b[f'face{i}_eyes'] = {'rotation': sampled(L, eyes, 16)}
        b[f'face{i}_jaw'] = {'position': sampled(L, lambda t, k=k, j=jaw_amt: [0, -2.4 * k * j(t), -0.3 * k * j(t)], 24),
                             'rotation': sampled(L, lambda t, j=jaw_amt: [-12 * j(t), 0, 0], 24)}
        b[f'face{i}'] = {'rotation': sampled(L, lambda t, ph=ph: [2.5 * math.sin(TAU * t / L + ph), 3 * math.sin(TAU * 2 * t / L + ph),
                                                                 2 * math.sin(TAU * t / L + ph * 2)], 12)}
    for i in (1, 2, 3):
        ph = i * 2.1
        b[f'sac{i}'] = {'scale': sampled(L, lambda t, ph=ph: [1 + 0.07 * math.sin(TAU * 2 * t / L + ph), 1 + 0.1 * math.sin(TAU * 2 * t / L + ph),
                                                             1 + 0.07 * math.sin(TAU * 2 * t / L + ph)], 16),
                        'rotation': sampled(L, lambda t, ph=ph: [3 * math.sin(TAU * t / L + ph), 0, 4 * math.sin(TAU * t / L + ph + 1)], 8)}
    for n in TENTS:
        ph = n * 1.6
        side = -1 if TENTS[n]['att'][0] < 0 else 1
        for s in range(1, 7):
            amp = 3 + s * 1.3
            b[f't{n}_{s}'] = {'rotation': sampled(L, lambda t, ph=ph, s=s, amp=amp: [
                amp * 0.6 * math.sin(TAU * t / L + ph - 0.7 * s), amp * math.sin(TAU * t / L + ph - 0.55 * s), 0], 16)}
        b[f't{n}_hand'] = {'rotation': sampled(L, lambda t, ph=ph: [10 * math.sin(TAU * t / L + ph - 4.5), 0, 8 * math.sin(TAU * t / L + ph)], 12)}
        b[f't{n}_fingers'] = {'rotation': sampled(L, lambda t, ph=ph: [14 * math.sin(TAU * 2 * t / L + ph), 0, 0], 16)}
        b[f't{n}_tips'] = {'rotation': sampled(L, lambda t, ph=ph: [16 * math.sin(TAU * 2 * t / L + ph - 0.8), 0, 0], 16)}
        _ = side
    return {'loop': True, 'animation_length': L, 'bones': b}


def anim_spawn():
    L = 1.5
    seq = []
    shake = lambda t: [2 * math.sin(t * 61), 0, 2 * math.cos(t * 47)]  # noqa: E731
    for t, sac, body, scream in ((0, [1, 1, 1], [1, 1, 1], 0), (0.3, [1.15, 1.22, 1.15], [1.03, 0.97, 1.03], 0),
                                 (0.5, [1.08, 1.12, 1.08], [1.0, 1.0, 1.0], 0), (0.8, [1.45, 1.6, 1.45], [0.95, 1.06, 0.95], 0.3),
                                 (0.97, [1.75, 1.95, 1.75], [0.93, 1.08, 0.93], 0.6), (1.02, [0.25, 0.18, 0.25], [1.1, 0.88, 1.1], 1.0),
                                 (1.2, [0.42, 0.3, 0.42], [0.97, 1.03, 0.97], 0.8), (1.5, [0.7, 0.6, 0.7], [1, 1, 1], 0)):
        pose = {'sac1': {'scale': sac, 'rotation': shake(t) if 0.6 < t < 1.0 else [0, 0, 0]}, 'body': {'scale': body}}
        pose = merge(pose, all_faces(lambda i, a=scream: face_scream(i, a, eyes_x=-30 * a, pop=a)))
        pose = merge(pose, lip_open(18 * scream))
        brace = 8 if 0.6 < t < 1.1 else 0
        for n in TENTS:
            pose = merge(pose, tent_offsets(n, rp=brace, bp=-brace * 0.3, fing=brace * 3))
        seq.append((t, pose, 'easeInOutSine' if t else None))
    return {'loop': False, 'animation_length': L, 'bones': frames(seq)}


# poses du tentacule 1 (calculées au chargement)
G = {}


def compute_tentacle_poses():
    fing_open = [-30, 0, 0]
    tips_open = [-20, 0, 0]
    fing_closed = [75, 0, 0]
    tips_closed = [85, 0, 0]
    # bras armé : tentacule ramené en arrière, relevé
    G['windup'] = chain_totals(1, -35, 80, -14, -6, hand=[-30, 0, 0], fingers=[40, 0, 0], tips=[50, 0, 0])
    # bras tendu : la main va à ~6 blocs devant le centre, à hauteur de poitrine
    ps, tot, h = solve(1, (-2, 22, -114), [0, 20, 2, 0], [0, 1, 2, 3], reg=0.4,
                       extra={'hand': [0, 0, 0], 'fingers': fing_open, 'tips': tips_open})
    G['reach'] = tot
    G['reach_params'] = ps
    ps2, tot2, _ = solve(1, (2, 28, -124), list(ps), [0, 1, 2, 3], reg=0.4, extra={'hand': [-8, 0, 0], 'fingers': fing_open, 'tips': tips_open})
    G['over'] = tot2
    G['closed'] = chain_totals(1, *ps, hand=[6, 0, 0], fingers=fing_closed, tips=tips_closed)
    G['tug'] = chain_totals(1, ps[0] - 4, ps[1], ps[2] + 1.5, ps[3], hand=[10, 0, 0], fingers=fing_closed, tips=tips_closed)
    # traction : la prise est levée haut devant, puis amenée devant la gueule
    hold = {'hand': [10, 0, 0], 'fingers': fing_closed, 'tips': tips_closed}
    ps3, tot3, _ = solve(1, (-6, 66, -64), list(ps), [0, 1, 2, 3], extra=hold)
    G['lift'] = tot3
    ps4, tot4, _ = solve(1, (0, 34, -52), list(ps3), [0, 1, 2, 3], extra=hold)
    G['near'] = tot4
    ps5, tot5, h5 = solve(1, (0, 27, -43), list(ps4), [0, 1, 2, 3], extra=hold)
    G['mouth'] = tot5
    # coup au sol : bras levés, puis abattus à plat loin autour
    for n, t in TENTS.items():
        G[f'raise{n}'] = chain_totals(n, -58, t['yaw'] * 1.05, -9, t['curl'] * 0.5, hand=[-25, 0, 0], fingers=[-20, 0, 0], tips=[-10, 0, 0])
        ax, ay, az = t['att']
        yaw = math.radians({1: 48, 2: -48, 3: 132, 4: -132}[n])
        dist = 80
        target = (ax - math.sin(yaw) * dist, 4, az - math.cos(yaw) * dist)
        psn, totn, hn = solve(n, target, [20, t['yaw'], -2, 0], [0, 1, 2, 3], avoid_body=False, low=3.5, reg=0.05,
                              extra={'hand': [12, 0, 0], 'fingers': [-15, 0, 0], 'tips': [-10, 0, 0]})
        G[f'slam{n}'] = totn
        G[f'slam{n}_hand'] = hn


def anim_grab():
    L = 1.2
    rest = tent_rest(1)
    seq = [
        (0, as_anim(rest), None),
        (0.28, merge(as_anim(G['windup']), {'body': {'scale': [0.97, 1.04, 0.97], 'rotation': [-3, 4, 0]}},
                     lip_open(6)), 'easeOutSine'),
        (0.5, merge(as_anim(G['over']), {'body': {'scale': [1.04, 0.97, 1.04], 'rotation': [4, -3, 0]}}, lip_open(14),
                    all_faces(lambda i: face_scream(i, 0.6, pop=0.6))), 'easeInQuad'),
        (0.66, merge(as_anim(G['reach']), {'body': {'scale': [1.02, 0.99, 1.02], 'rotation': [3, -2, 0]}}, lip_open(10),
                     all_faces(lambda i: face_scream(i, 0.4, pop=0.4))), 'easeOutQuad'),
        (0.86, merge(as_anim(G['closed']), {'body': {'rotation': [2, -2, 0]}}, lip_open(8)), 'easeInQuad'),
        (1.0, merge(as_anim(G['tug']), {'body': {'rotation': [1, -1, 0]}}, lip_open(10)), 'easeOutSine'),
        (1.2, merge(as_anim(G['closed']), {'body': {'rotation': [2, -2, 0]}}, lip_open(10)), 'easeInOutSine'),
    ]
    return {'loop': 'hold_on_last_frame', 'animation_length': L, 'bones': frames(seq)}


def anim_pull():
    L = 2.0
    end_grab = merge(as_anim(G['closed']), {'body': {'rotation': [2, -2, 0]}}, lip_open(10))
    seq = [
        (0, end_grab, None),
        (0.25, merge(as_anim(G['tug']), {'body': {'rotation': [-2, -3, 0], 'scale': [0.98, 1.03, 0.98]}}, lip_open(6)), 'easeInOutSine'),
        (0.7, merge(as_anim(G['lift']), {'body': {'rotation': [-4, 0, 0], 'scale': [1.0, 1.05, 1.0]}}, lip_open(25),
                    all_faces(lambda i: face_scream(i, 0.5, eyes_x=-15))), 'easeInOutSine'),
        (1.2, merge(as_anim(G['near']), {'body': {'rotation': [3, 0, 0], 'scale': [1.06, 1.06, 1.06]}}, lip_open(58, 6),
                    all_faces(lambda i: face_scream(i, 1.0, pop=1))), 'easeInOutSine'),
        (1.6, merge(as_anim(G['mouth']), {'body': {'rotation': [5, 0, 0], 'scale': [1.08, 1.05, 1.08]}}, lip_open(68, 7),
                    all_faces(lambda i: face_scream(i, 1.0, pop=1))), 'easeOutQuad'),
        (2.0, merge(as_anim(G['mouth']), {'body': {'rotation': [5, 0, 0], 'scale': [1.08, 1.05, 1.08]}}, lip_open(68, 7),
                    all_faces(lambda i: face_scream(i, 1.0, pop=1))), 'easeInOutSine'),
    ]
    # les trois autres tentacules se crispent sur le sol
    for t, pose, e in seq:
        a = 0 if t == 0 else 1
        for n in (2, 3, 4):
            pose.update(tent_offsets(n, rp=6 * a, bp=-3 * a, fing=40 * a))
    return {'loop': 'hold_on_last_frame', 'animation_length': L, 'bones': frames(seq)}


def anim_slam():
    L = 1.0
    raised = merge(*[as_anim(G[f'raise{n}']) for n in TENTS])
    slam = merge(*[as_anim(G[f'slam{n}']) for n in TENTS])
    rebound = merge(*[as_anim({k: [v[0] - 6 if k.endswith(('_1', '_2')) else v[0], v[1], v[2]]
                               for k, v in G[f'slam{n}'].items()}) for n in TENTS])
    seq = [
        (0, {}, None),
        (0.38, merge(raised, {'body': {'scale': [0.94, 1.1, 0.94]}}, lip_open(20),
                     all_faces(lambda i: face_scream(i, 0.5, eyes_x=-25))), 'easeOutQuad'),
        (0.52, merge(slam, {'body': {'scale': [1.12, 0.86, 1.12]}}, lip_open(30),
                     all_faces(lambda i: face_scream(i, 1.0, pop=1))), 'easeInQuad'),
        (0.62, merge(rebound, {'body': {'scale': [0.98, 1.03, 0.98]}}, lip_open(18),
                     all_faces(lambda i: face_scream(i, 0.7))), 'easeOutQuad'),
        (0.72, merge(slam, {'body': {'scale': [1.03, 0.98, 1.03]}}, lip_open(10)), 'easeInOutSine'),
        (1.0, {}, 'easeInOutSine'),
    ]
    return {'loop': False, 'animation_length': L, 'bones': frames(seq)}


def anim_scream():
    L = 1.5
    seq = [(0, {}, None)]
    inhale = merge({'body': {'scale': [0.95, 0.93, 0.95]}}, lip_open(-3, 0),
                   *[tent_offsets(n, rp=6, bp=2, fing=30) for n in TENTS])
    seq.append((0.28, inhale, 'easeInOutSine'))
    for j, t in enumerate((0.42, 0.55, 0.68, 0.81, 0.94, 1.07, 1.2)):
        s = 1.15 + (0.02 if j % 2 else -0.01)
        tw = 3 if j % 2 else -3
        pose = merge({'body': {'scale': [s, s, s], 'rotation': [0, tw * 0.5, tw * 0.3]}}, lip_open(72 + tw, 8),
                     all_faces(lambda i, tw=tw: face_scream(i, 1.15, eyes_x=tw * 3, eyes_y=-tw * 4, pop=1.2)),
                     *[tent_offsets(n, rp=-34 + tw, bp=-12, ry=tw * 2, hand=-25, fing=-35) for n in TENTS],
                     {f'face{i}': {'rotation': [tw * 0.8, -tw, tw]} for i in FACES},
                     {f'sac{i}': {'scale': [1.15, 1.2, 1.15]} for i in (1, 2, 3)})
        seq.append((t, pose, 'easeOutQuad' if j == 0 else None))
    seq.append((1.5, {}, 'easeInOutSine'))
    return {'loop': False, 'animation_length': L, 'bones': frames(seq)}


def anim_hurt():
    L = 0.4
    seq = [(0, {}, None),
           (0.07, merge({'body': {'scale': [1.08, 0.9, 1.08], 'rotation': [-4, 0, 5]}}, lip_open(25),
                        all_faces(lambda i: face_scream(i, 0.9, eyes_x=-40, pop=0.5)),
                        *[tent_offsets(n, rp=-16, bp=-6, fing=-30) for n in TENTS]), 'easeOutQuad'),
           (0.17, merge({'body': {'scale': [0.95, 1.06, 0.95], 'rotation': [3, 0, -4]}}, lip_open(12),
                        all_faces(lambda i: face_scream(i, 0.6, eyes_x=25)),
                        *[tent_offsets(n, rp=8, bp=4, fing=30) for n in TENTS]), 'easeInOutSine'),
           (0.27, merge({'body': {'scale': [1.02, 0.98, 1.02], 'rotation': [-1, 0, 1]}}, lip_open(5),
                        *[tent_offsets(n, rp=-3, fing=10) for n in TENTS]), 'easeInOutSine'),
           (0.4, {}, 'easeInOutSine')]
    return {'loop': False, 'animation_length': L, 'bones': frames(seq)}


def anim_death():
    L = 3.0
    def limp(n, a):
        # tentacules qui retombent à plat, mains qui se recroquevillent
        out = {f't{n}_1': {'rotation': [14 * a, 0, 0]}}
        rel = [0, -REST_PITCH[1] * 0.6, -REST_PITCH[2] * 0.9, -REST_PITCH[3], -REST_PITCH[4], -REST_PITCH[5]]
        for i in range(2, 7):
            out[f't{n}_{i}'] = {'rotation': [rel[i - 1] * a, 0, 0]}
        out[f't{n}_hand'] = {'rotation': [30 * a, 0, 0]}
        out[f't{n}_fingers'] = {'rotation': [45 * a, 0, 0]}
        out[f't{n}_tips'] = {'rotation': [50 * a, 0, 0]}
        return out

    def closed(i, a):
        k = FACES[i]['k']
        return {f'face{i}_eyes': {'rotation': [-55 * a, 0, 0], 'position': [0, 0, 1.6 * k * a]},
                f'face{i}_jaw': {'position': [0, -0.6 * k * a, 0], 'rotation': [4 * a, 0, 0]},
                f'face{i}': {'position': [0, -0.4 * k * a, 0.5 * k * a]}}
    seq = [(0, {}, None),
           (0.3, merge({'body': {'scale': [1.08, 1.12, 1.08], 'rotation': [-3, 0, 2]}}, lip_open(50, 5),
                       all_faces(lambda i: face_scream(i, 1.1, eyes_x=-20, pop=1)),
                       *[tent_offsets(n, rp=-30, bp=-8, fing=-40) for n in TENTS]), 'easeOutQuad'),
           (0.6, merge({'body': {'scale': [1.06, 1.05, 1.06], 'rotation': [2, 0, -2]}}, lip_open(40, 4),
                       all_faces(lambda i: face_scream(i, 0.9, eyes_x=10, pop=0.6)),
                       *[tent_offsets(n, rp=-24, bp=-6, fing=-30) for n in TENTS]), 'easeInOutSine'),
           (1.3, merge({'body': {'scale': [1.12, 0.78, 1.12], 'rotation': [4, 0, 3]}}, lip_open(18, 2),
                       all_faces(lambda i: closed(i, 0.5)), *[limp(n, 0.7) for n in TENTS],
                       {f'sac{i}': {'scale': [1.1, 0.7, 1.1]} for i in (1, 2, 3)}), 'easeInQuad'),
           (2.2, merge({'body': {'scale': [1.2, 0.52, 1.2], 'rotation': [5, 0, 4]}}, lip_open(10, 1),
                       all_faces(lambda i: closed(i, 1.0)), *[limp(n, 1.0) for n in TENTS],
                       {f'sac{i}': {'scale': [1.3, 0.3, 1.3]} for i in (1, 2, 3)}), 'easeOutQuad'),
           (3.0, merge({'body': {'scale': [1.24, 0.44, 1.24], 'rotation': [5, 0, 4]}}, lip_open(7, 1),
                       all_faces(lambda i: closed(i, 1.0)), *[limp(n, 1.0) for n in TENTS],
                       {f'sac{i}': {'scale': [1.35, 0.22, 1.35]} for i in (1, 2, 3)}), 'easeInOutSine')]
    return {'loop': 'hold_on_last_frame', 'animation_length': L, 'bones': frames(seq)}


def animations():
    compute_tentacle_poses()
    return {f'animation.{NAME}.idle': anim_idle(), f'animation.{NAME}.spawn': anim_spawn(),
            f'animation.{NAME}.grab': anim_grab(), f'animation.{NAME}.pull': anim_pull(),
            f'animation.{NAME}.slam': anim_slam(), f'animation.{NAME}.scream': anim_scream(),
            f'animation.{NAME}.hurt': anim_hurt(), f'animation.{NAME}.death': anim_death()}


# ================================================================ contrôles et rapport
def sample(track, t):
    keys = []
    for k, v in track.items():
        if isinstance(v, dict):
            v = v['vector']
        keys.append((float(k), v))
    keys.sort()
    if t <= keys[0][0]:
        return keys[0][1]
    for (t0, v0), (t1, v1) in zip(keys, keys[1:]):
        if t0 <= t <= t1:
            f = 0 if t1 == t0 else (t - t0) / (t1 - t0)
            return [a + (b - a) * f for a, b in zip(v0, v1)]
    return keys[-1][1]


def pose_at(anim, t):
    return {b: {ch: sample(tr_, t) for ch, tr_ in d.items()} for b, d in anim['bones'].items()}


def check(anims):
    used = {}
    for p in PARTS:
        key = p['share'] or p['tag']
        for (x, y, w, h) in regions(p).values():
            for yy in range(y, y + h):
                for xx in range(x, x + w):
                    assert 0 <= xx < TW and 0 <= yy < TH, p['tag']
                    assert used.setdefault((xx, yy), key) == key, ('UV chevauchée', p['tag'])
    names = {b['name'] for b in BONES}
    need = ['root', 'body', 'maw', 'maw_l', 'maw_r', 'eyes'] + [f'face{i}' for i in range(1, 9)] + \
        [f'sac{i}' for i in (1, 2, 3)] + [f'hand{i}' for i in range(1, 5)] + [f'tentacle{i}' for i in range(1, 5)]
    need += [f't{n}_{s}' for n in TENTS for s in list(range(1, 7)) + ['hand']]
    for n in need:
        assert n in names, n
    for a in anims.values():
        for bn, d in a['bones'].items():
            assert bn in names, bn
            for ch, tr_ in d.items():
                for v in tr_.values():
                    vec = v['vector'] if isinstance(v, dict) else v
                    assert all(isinstance(x, (int, float)) for x in vec), (bn, ch)
    assert 60 <= len(PARTS) <= 140, len(PARTS)
    print(f'{len(PARTS)} cubes, {len(BONES)} os, {len(used)} texels UV utilisés sur {TW * TH}')


def report(anims):
    w0 = world({})
    print('eyes (repos) :', [round(v, 1) for v in w0['eyes']], f"-> {w0['eyes'][1] / 16:.2f} bloc")
    g = anims[f'animation.{NAME}.grab']
    wg = world(pose_at(g, g['animation_length']))
    h = wg['hand1']
    print('hand1 fin de grab :', [round(v, 1) for v in h], f'-> {-h[2] / 16:.2f} blocs devant, {h[1] / 16:.2f} de haut')
    p = anims[f'animation.{NAME}.pull']
    wp = world(pose_at(p, p['animation_length']))
    print('hand1 fin de pull :', [round(v, 1) for v in wp['hand1']], ' eyes :', [round(v, 1) for v in wp['eyes']])
    for n in TENTS:
        print(f'hand{n} repos :', [round(v, 1) for v in w0[f'hand{n}']], ' slam :', [round(v, 1) for v in G[f'slam{n}_hand']])
    for n in TENTS:
        print(f't{n} hauteurs repos :', [round(w0[f't{n}_{i}'][1], 1) for i in range(1, 7)] + [round(w0[f't{n}_hand'][1], 1)])


if __name__ == '__main__':
    build()
    used_h = pack()
    anims = animations()
    check(anims)
    write(NAME, geo_json(), anims)
    tex, glow = paint()
    tex.save(texture_path(NAME))
    glow.save(texture_path(NAME + '_glow'))
    print('texture remplie jusqu\'à y =', used_h)
    report(anims)
    print('mere OK')
