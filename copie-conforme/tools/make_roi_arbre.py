"""Le Roi-Arbre : boss. Un chêne mort gigantesque (environ 8 blocs) à l'écorce noire craquelée, sans feuilles.
Dans le tronc, un visage immense : deux orbites profondes où brûlent des yeux orange (fente de pupille noire,
fissures de braise autour), et un sourire qui fend le tronc d'un côté à l'autre, hérissé de dents en échardes.
La mâchoire (le bas du tronc, devant) s'ouvre. À sa base, six racines articulées comme des pattes d'araignée
(3 segments, ergot de terre au bout) sur lesquelles il se dresse et marche. Deux longues branches-bras griffues,
tenues devant lui comme une mante. Deux grosses branches latérales où pendent un lapin, un corbeau et deux
lanternes éteintes. Couronne de branches tordues au sommet.

Os repères vides : eyes (entre les yeux), mouth (fond de la bouche), claw_l / claw_r (bout des griffes).
Racines : leg1/leg2 = avant droite/gauche, leg3/leg4 = milieu, leg5/leg6 = arrière (droite = x négatif).

Écrit geo/entity/roi_arbre.geo.json, animations/entity/roi_arbre.animation.json,
textures/entity/roi_arbre.png et roi_arbre_glow.png (256x256).

Usage : python tools/make_roi_arbre.py
Aperçu : python tools/geo_preview.py roi_arbre --anim animation.roi_arbre.walk --times 0,0.3,0.6,0.9
"""
import math
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

from geo_kit import bone, geometry, kf, texture_path, write  # noqa: E402
from pixels import Canvas  # noqa: E402

NAME = 'roi_arbre'
TEX = 256


# ================================================================ cubes
def ceil1(x):
    return max(1, int(math.ceil(x - 1e-6)))


class Part:
    def __init__(self, bone_name, origin, size, mat, rot=None, pivot=None, k=None, info=None):
        self.bone = bone_name
        self.origin = [round(v, 4) for v in origin]
        self.size = [round(v, 4) for v in size]
        self.mat = mat
        self.rot = [round(v, 3) for v in rot] if rot else None
        self.pivot = [round(v, 4) for v in pivot] if pivot else None
        self.k = k if k is not None else (1.0 if max(size) <= 16 else 0.5)
        self.info = info or {}
        self.u = self.v = None

    def slots(self):
        w, h, d = self.size
        return ceil1(w * self.k), ceil1(h * self.k), ceil1(d * self.k)

    def footprint(self):
        W, H, D = self.slots()
        return 2 * D + 2 * W, D + H


PARTS = []
BONES = []          # (name, parent, pivot, rest rotation)


def B(name, parent, pivot, rot=None):
    BONES.append((name, parent, tuple(round(v, 4) for v in pivot), tuple(rot) if rot else (0.0, 0.0, 0.0)))


def add(bone_name, origin, size, mat, rot=None, pivot=None, k=None, **info):
    p = Part(bone_name, origin, size, mat, rot, pivot, k, info)
    PARTS.append(p)
    return p


def mirror_box(origin, size):
    return (-(origin[0] + size[0]), origin[1], origin[2])


def seg3d(bone_name, a, b, w, d, mat, ext=0.0, k=None, **info):
    """Pavé de section w x d allant du point a au point b (n'importe quelle direction)."""
    dx, dy, dz = b[0] - a[0], b[1] - a[1], b[2] - a[2]
    length = math.sqrt(dx * dx + dy * dy + dz * dz)
    rx = math.degrees(math.asin(max(-1.0, min(1.0, dz / length))))
    rz = math.degrees(math.atan2(-dx / length, -dy / length))
    x, ty, tz = a
    return add(bone_name, (x - w / 2, ty - length - ext, tz - d / 2), (w, length + 2 * ext, d), mat,
               rot=(rx, 0, rz), pivot=a, k=k, **info)


# ---------------------------------------------------------------- squelette
TRUNK_P = (0, 26, 0)
JAW_P = (0, 47, 5)
JAW_REST = 7.0         # la gueule reste entrouverte : on voit toujours le fond noir entre les dents
FACE_P = (0, 52, 6)
L1, L2, L3 = 24.0, 30.0, 24.0       # racines : cuisse, tibia, ergot (L3 = segment + pointe)
T3_REST = -12.0
ARM_LEN = (30.0, 28.0)

# attache, lacet de repos (0 = devant, + = vers la droite), portée au sol
LEGS = {
    'leg1': ((-10.0, 28.0, -9.0), 40.0, 40.0),
    'leg2': ((10.0, 28.0, -9.0), -40.0, 40.0),
    'leg3': ((-13.0, 28.0, 1.0), 92.0, 43.0),
    'leg4': ((13.0, 28.0, 1.0), -92.0, 43.0),
    'leg5': ((-10.0, 28.0, 10.0), 145.0, 40.0),
    'leg6': ((10.0, 28.0, 10.0), -145.0, 40.0),
}
LEG_ORDER = ['leg1', 'leg2', 'leg3', 'leg4', 'leg5', 'leg6']


def ydir(yaw):
    return -math.sin(math.radians(yaw)), -math.cos(math.radians(yaw))


def rest_tip(leg):
    (ax, ay, az), yaw, r = LEGS[leg]
    dx, dz = ydir(yaw)
    return (ax + dx * r, 0.0, az + dz * r)


def leg_ik(leg, tip, t3=T3_REST):
    """Angles (lacet, t1, t2, t3) mesurés depuis la verticale basse, positifs vers l'extérieur, pour poser la
    pointe de la racine sur tip (coordonnées du tronc au repos)."""
    (ax, ay, az), _, _ = LEGS[leg]
    dx, dz = tip[0] - ax, tip[2] - az
    yaw = math.degrees(math.atan2(-dx, -dz))
    R = math.hypot(dx, dz)
    r3 = math.radians(t3)
    Ar, Ay = R - L3 * math.sin(r3), tip[1] + L3 * math.cos(r3)
    dr, dy = Ar, Ay - ay
    d = math.hypot(dr, dy)
    d = max(abs(L1 - L2) + 0.05, min(L1 + L2 - 0.05, d))
    phi = math.atan2(dr, -dy)
    alpha = math.acos(max(-1.0, min(1.0, (L1 * L1 + d * d - L2 * L2) / (2 * L1 * d))))
    t1 = phi + alpha
    Kr, Ky = L1 * math.sin(t1), ay - L1 * math.cos(t1)
    t2 = math.atan2(Ar - Kr, -(Ay - Ky))
    return yaw, math.degrees(t1), math.degrees(t2), t3


def leg_rots(yaw, t1, t2, t3):
    return {'': [-t1, yaw, 0.0], '_mid': [t1 - t2, 0.0, 0.0], '_tip': [t2 - t3, 0.0, 0.0]}


ARM_REST = {'arm_r': (-18.0, 0.0, 32.0), 'arm_r_fore': (-35.0, 0.0, 0.0), 'arm_r_claw': (15.0, 0.0, 0.0)}
ARM_REST.update({'arm_l': (-18.0, 0.0, -32.0), 'arm_l_fore': (-35.0, 0.0, 0.0), 'arm_l_claw': (15.0, 0.0, 0.0)})

BOUGH_R = ((-12.0, 100.0, 0.0), (-37.0, 106.0, -2.0), (-41.0, 98.5, -3.0))
BOUGH_L = ((12.0, 97.0, 1.0), (35.0, 96.0, 0.0), (38.5, 103.5, 1.0))


def on_bough(bg, s, drop):
    a, b = bg[0], bg[1]
    return (a[0] + (b[0] - a[0]) * s, a[1] + (b[1] - a[1]) * s - drop, a[2] + (b[2] - a[2]) * s)


HANGS = {
    'hang_1': ('rabbit', on_bough(BOUGH_R, 0.86, 2.3)),
    'hang_2': ('lantern', on_bough(BOUGH_R, 0.56, 2.3)),
    'hang_3': ('crow', on_bough(BOUGH_L, 0.9, 2.3)),
    'hang_4': ('lantern', on_bough(BOUGH_L, 0.58, 2.3)),
}

# couronne : (lacet, rayon au départ, inclinaison 1, longueur 1, inclinaison 2, longueur 2, torsion, épaisseur, os)
CROWN = [
    (0, 0.0, 6, 19, 22, 11, 40, 5.0, 'crown'),
    (0, 7.0, 38, 14, 12, 11, 30, 4.0, 'crown'),
    (55, 7.0, 52, 16, 24, 13, -25, 4.5, 'crown_r'),
    (112, 7.0, 62, 17, 30, 12, 20, 4.0, 'crown_r'),
    (168, 6.0, 42, 15, 18, 11, -30, 3.5, 'crown'),
    (-58, 7.0, 48, 17, 20, 12, 28, 4.5, 'crown_l'),
    (-115, 7.0, 64, 16, 34, 13, -18, 4.0, 'crown_l'),
]


def build():
    B('root', None, (0, 0, 0))
    B('trunk', 'root', TRUNK_P)
    # bas du tronc : cœur, évasement des racines, bande arrière, fond de la bouche (sombre)
    add('trunk', (-14, 24, -6), (28, 20, 20), 'bark')
    add('trunk', (-17, 21, -8), (34, 11, 24), 'bark', flare=1)
    add('trunk', (-14, 44, 4), (28, 18, 10.5), 'bark')
    add('trunk', (-13.5, 42, -10), (27, 20, 14.5), 'maw', k=1.0)
    B('mouth', 'trunk', (0, 50, -9))

    # mâchoire : bas du tronc, devant ; le bord supérieur remonte sur les côtés (sourire)
    B('jaw', 'trunk', JAW_P, (JAW_REST, 0, 0))
    add('jaw', (-9, 26, -16.5), (18, 19, 10.5), 'jawbark', k=1.0)
    for sgn in (-1, 1):
        o = (-14, 26, -15.5) if sgn < 0 else mirror_box((-14, 26, -15.5), (5, 23, 9.5))
        add('jaw', o, (5, 23, 9.5), 'jawbark', k=1.0)
        o = (-16.5, 25, -13) if sgn < 0 else mirror_box((-16.5, 25, -13), (2.5, 29, 17))
        add('jaw', o, (2.5, 29, 17), 'jawbark', k=0.5)
    add('jaw', (-6, 22.5, -19), (12, 8, 4), 'jawbark', k=1.0, chin=1)
    # dents du bas (échardes dressées, irrégulières), en avant des dents du haut ; le sourire remonte aux coins
    low = [(-12.0, 49, 7.5, 2.0, -14), (-7.4, 45, 9.0, 2.4, 9), (-3.8, 45, 4.5, 1.6, -5), (0.2, 45, 8.5, 2.2, 12),
           (3.9, 45, 5.0, 1.8, -10), (7.6, 45, 7.0, 2.0, 4), (12.2, 49, 8.0, 2.2, 16)]
    for x, y0, h, w, rz in low:
        add('jaw', (x - w / 2, y0 - 1, -16.0), (w, h + 1, 1.8), 'tooth', rot=(-10, 0, rz), pivot=(x, y0, -15.1), k=1.0, up=1)
    for sgn in (-1, 1):
        add('jaw', (sgn * 15.25 - 0.8, 53, -9.5), (1.6, 6.5, 1.6), 'tooth', rot=(0, 0, -sgn * 10), pivot=(sgn * 15.25, 54, -8.7), k=1.0, up=1)

    # visage : haut du tronc. Plaques avant (z -15..-10) percées de deux orbites profondes (8 x 12).
    B('face', 'trunk', FACE_P)
    add('face', (-14, 62, -10), (28, 32, 24), 'core', k=0.5)
    add('face', (-9, 53, -15), (18, 9, 5), 'plate', k=1.0, lip=1)
    for sgn in (-1, 1):
        add('face', (-15, 58, -15) if sgn < 0 else (9, 58, -15), (6, 4, 5), 'plate', k=1.0, lip=1)
        add('face', (-16.5, 61, -13) if sgn < 0 else (14, 61, -13), (2.5, 33, 18), 'bark', k=0.5)
    add('face', (-15, 62, -15), (30, 6, 5), 'plate', k=1.0)
    add('face', (-15, 68, -15), (4, 12, 5), 'plate', k=1.0)
    add('face', (-3, 68, -15), (6, 12, 5), 'plate', k=1.0)
    add('face', (11, 68, -15), (4, 12, 5), 'plate', k=1.0)
    add('face', (-15, 80, -15), (30, 14, 5), 'plate', k=1.0)
    add('face', (-13, 77.5, -18.5), (11, 3.5, 4.5), 'plate', rot=(0, 0, 18), pivot=(-7.5, 79.25, -16), k=1.0, brow=1)
    add('face', (2, 77.5, -18.5), (11, 3.5, 4.5), 'plate', rot=(0, 0, -18), pivot=(7.5, 79.25, -16), k=1.0, brow=1)
    add('face', (-2, 61, -17.5), (4, 9, 2.5), 'plate', k=1.0, nose=1)
    up = [(-13.6, 58, 6.0, 1.8, 12), (-11.0, 58, 8.0, 2.2, -7), (-7.6, 53, 7.5, 2.2, 6), (-4.6, 53, 4.5, 1.6, -9),
          (-1.6, 53, 9.0, 2.4, 4), (1.6, 53, 5.0, 1.8, -12), (4.6, 53, 7.0, 2.0, 8), (7.8, 53, 6.0, 2.0, -4),
          (11.2, 58, 7.5, 2.2, 10), (13.8, 58, 5.5, 1.8, -14)]
    for x, y0, h, w, rz in up:
        add('face', (x - w / 2, y0 - h, -14.4), (w, h + 1, 1.8), 'tooth', rot=(8, 0, rz), pivot=(x, y0, -13.5), k=1.0, up=0)
    B('eyes', 'face', (0, 74, -15))
    for nm, x in (('eye_r', -7.0), ('eye_l', 7.0)):
        B(nm, 'face', (x, 74, -10))
        add(nm, (x - 2.5, 70.5, -10.7), (5, 7, 0.7), 'eye', k=1.0)
    add('face', (-18.5, 82, -6), (4, 9, 9), 'bark', k=1.0, burl=1)
    seg3d('face', (14, 88, -3), (22, 93, -7), 4.0, 4.0, 'bark', ext=1.0, k=1.0, limb=1, stub=1)
    add('face', (-12, 94, -11), (24, 17, 22), 'bark', k=0.5, rot=(0, 0, -4), pivot=(0, 94, 0))
    add('face', (-4, 99, -13.5), (7, 6, 3), 'bark', k=1.0, knothole=1)
    a, b, c = BOUGH_R
    seg3d('face', a, b, 5.0, 5.0, 'bark', ext=1.0, k=1.0, limb=1)
    seg3d('face', b, c, 3.0, 3.0, 'bark', ext=0.5, k=1.0, limb=1)
    a, b, c = BOUGH_L
    seg3d('face', a, b, 4.5, 4.5, 'bark', ext=1.0, k=1.0, limb=1)
    seg3d('face', b, c, 2.8, 2.8, 'bark', ext=0.5, k=1.0, limb=1)

    # couronne
    B('crown', 'face', (0, 110, 0))
    B('crown_r', 'crown', (-6, 110, 0))
    B('crown_l', 'crown', (6, 110, 0))
    for yaw, r0, ta, la, tb, lb, tw, th, bn in CROWN:
        dx, dz = ydir(yaw)
        p0 = (dx * r0, 108.0, dz * r0)
        ra, rb = math.radians(ta), math.radians(tb)
        p1 = (p0[0] + la * math.sin(ra) * dx, p0[1] + la * math.cos(ra), p0[2] + la * math.sin(ra) * dz)
        ex, ez = ydir(yaw + tw)
        p2 = (p1[0] + lb * math.sin(rb) * ex, p1[1] + lb * math.cos(rb), p1[2] + lb * math.sin(rb) * ez)
        seg3d(bn, p0, p1, th, th, 'bark', ext=0.6, k=1.0, limb=1, crown=1)
        seg3d(bn, p1, p2, th * 0.55, th * 0.55, 'bark', ext=0.4, k=1.0, limb=1, crown=1, tip=1)

    # bras-branches (modelés droits vers le bas, la pose de repos est dans les os)
    for side, sgn in (('r', -1), ('l', 1)):
        sx = sgn * 15.0
        arm, fore, claw = f'arm_{side}', f'arm_{side}_fore', f'arm_{side}_claw'
        B(arm, 'face', (sx, 88, -1), ARM_REST[arm])
        add(arm, (sx - 4, 58, -5), (8, 32, 8), 'bark', k=0.5, limb=1)
        add(arm, (sx - 5, 83, -6), (10, 8, 10), 'bark', k=0.5, burl=1)
        B(fore, arm, (sx, 60, -1), ARM_REST[fore])
        add(fore, (sx - 3, 32, -4), (6, 30, 6), 'bark', k=0.5, limb=1)
        B(claw, fore, (sx, 34, -1), ARM_REST[claw])
        add(claw, (sx - 3.5, 27, -4.5), (7, 9, 7), 'bark', k=1.0, burl=1)
        fingers = [(-2.6, -2.2, 1.0), (0.0, -3.0, 1.15), (2.6, -2.2, 1.0), (0.0, 2.6, 0.85)]
        tips = []
        for fx, fz, sc in fingers:
            f0 = (sx + fx, 28.0, -1 + fz)
            back = fz > 0
            f1 = (f0[0] + fx * 1.1, f0[1] - 12 * sc, f0[2] + (3.0 if back else fz * 0.9 - 1.5))
            f2 = (f1[0] + fx * 0.25, f1[1] - 9 * sc, f1[2] + (-5.5 if back else -5.0))
            seg3d(claw, f0, f1, 2.4, 2.4, 'claw', ext=0.5, k=1.0)
            seg3d(claw, f1, f2, 1.6, 1.6, 'claw', ext=0.3, k=1.0, tip=1)
            if not back:
                tips.append(f2)
        tx = sum(t[0] for t in tips) / len(tips)
        ty = sum(t[1] for t in tips) / len(tips)
        tz = sum(t[2] for t in tips) / len(tips)
        B(f'claw_{side}', claw, (tx, ty, tz))

    # racines-pattes
    for leg in LEG_ORDER:
        (ax, ay, az), yaw, r = LEGS[leg]
        rots = leg_rots(*leg_ik(leg, rest_tip(leg)))
        B(leg, 'trunk', (ax, ay, az), rots[''])
        add(leg, (ax - 3.75, ay - L1, az - 3.75), (7.5, L1 + 2, 7.5), 'root', k=0.5)
        y2 = ay - L1
        B(leg + '_mid', leg, (ax, y2, az), rots['_mid'])
        add(leg + '_mid', (ax - 4.5, y2 - 4.5, az - 4.5), (9, 9, 9), 'root', k=0.5, burl=1)
        add(leg + '_mid', (ax - 2.75, y2 - L2, az - 2.75), (5.5, L2 + 1, 5.5), 'root', k=0.5)
        y3 = y2 - L2
        B(leg + '_tip', leg + '_mid', (ax, y3, az), rots['_tip'])
        add(leg + '_tip', (ax - 2, y3 - 18, az - 2), (4, 19, 4), 'root', k=0.5, soil=1)
        add(leg + '_tip', (ax - 1, y3 - L3, az - 1), (2, 6.5, 2), 'root', k=1.0, soil=1, spike=1)

    # objets pendus
    B('hanging', 'face', (0, 100, 0))
    for hn, (kind, (hx, top, hz)) in HANGS.items():
        B(hn, 'hanging', (hx, top, hz))
        if kind == 'rabbit':
            add(hn, (hx - 0.3, top - 6, hz - 0.3), (0.6, 6.2, 0.6), 'rope', k=1.0)
            add(hn, (hx - 1.5, top - 9, hz - 0.75), (3, 3.2, 1.5), 'fur', k=1.0, feet=1)
            add(hn, (hx - 2, top - 17, hz - 1.75), (4, 8.2, 3.5), 'fur', k=1.0)
            add(hn, (hx - 1.75, top - 21, hz - 1.9), (3.5, 4.2, 3.8), 'fur', k=1.0, head=1)
            add(hn, (hx - 1.4, top - 24.3, hz - 0.3), (1, 3.5, 0.6), 'fur', k=1.0, ear=1, rot=(0, 0, -10), pivot=(hx - 0.9, top - 21, hz))
            add(hn, (hx + 0.4, top - 24.0, hz - 0.3), (1, 3.2, 0.6), 'fur', k=1.0, ear=1, rot=(8, 0, 14), pivot=(hx + 0.9, top - 21, hz))
        elif kind == 'crow':
            add(hn, (hx - 0.3, top - 7, hz - 0.3), (0.6, 7.2, 0.6), 'rope', k=1.0)
            add(hn, (hx - 2, top - 14, hz - 1.5), (4, 7.2, 3), 'crow', k=1.0)
            add(hn, (hx - 2.8, top - 21, hz - 1.0), (0.8, 9, 5), 'crow', k=1.0, wing=1, rot=(0, 0, -22), pivot=(hx - 2, top - 12.5, hz))
            add(hn, (hx + 2.0, top - 21, hz - 1.0), (0.8, 9, 5), 'crow', k=1.0, wing=1, rot=(0, 0, 18), pivot=(hx + 2, top - 12.5, hz))
            add(hn, (hx - 1.25, top - 17, hz - 1.25), (2.5, 3.2, 2.5), 'crow', k=1.0, head=1)
            add(hn, (hx - 0.5, top - 19.2, hz - 1.4), (1, 2.4, 1), 'beak', k=1.0)
        else:
            add(hn, (hx - 0.25, top - 6.5, hz - 0.25), (0.5, 6.7, 0.5), 'chain', k=1.0)
            add(hn, (hx - 2.5, top - 13.5, hz - 2.5), (5, 7.1, 5), 'lantern', k=1.0)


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
    return y + row_h


def face_slots(p):
    W, H, D = p.slots()
    u, v = p.u, p.v
    return {
        'east': (u, v + D, D, H), 'north': (u + D, v + D, W, H), 'west': (u + D + W, v + D, D, H),
        'south': (u + 2 * D + W, v + D, W, H), 'up': (u + D, v, W, D), 'down': (u + D + W, v, W, D),
    }


def uv_faces(p):
    W, H, D = p.slots()
    u, v = p.u, p.v
    return {
        'north': {'uv': [u + D, v + D], 'uv_size': [W, H]},
        'east': {'uv': [u, v + D], 'uv_size': [D, H]},
        'south': {'uv': [u + 2 * D + W, v + D], 'uv_size': [W, H]},
        'west': {'uv': [u + D + W, v + D], 'uv_size': [D, H]},
        'up': {'uv': [u + D + W, v + D], 'uv_size': [-W, -D]},
        'down': {'uv': [u + D + W + W, v], 'uv_size': [-W, D]},
    }


def build_geometry():
    bones = []
    for name, parent, pivot, rot in BONES:
        cubes = []
        for p in PARTS:
            if p.bone != name:
                continue
            c = {'origin': p.origin, 'size': p.size, 'uv': uv_faces(p)}
            if p.rot:
                c['rotation'] = p.rot
                c['pivot'] = p.pivot
            cubes.append(c)
        r = [round(v, 3) for v in rot] if any(abs(v) > 1e-6 for v in rot) else None
        bones.append(bone(name, list(pivot), parent, cubes or None, rotation=r))
    return geometry('geometry.' + NAME, TEX, TEX, bones, visible=(9, 10, 4))


# ================================================================ cinématique (mêmes conventions que geo_preview)
def mat_mul(a, b):
    return [[sum(a[i][k] * b[k][j] for k in range(4)) for j in range(4)] for i in range(4)]


def ident():
    return [[1.0 if i == j else 0.0 for j in range(4)] for i in range(4)]


def trans(x, y, z):
    m = ident()
    m[0][3], m[1][3], m[2][3] = x, y, z
    return m


def rot_x(deg):
    c, s = math.cos(math.radians(deg)), math.sin(math.radians(deg))
    return [[1, 0, 0, 0], [0, c, -s, 0], [0, s, c, 0], [0, 0, 0, 1]]


def rot_y(deg):
    c, s = math.cos(math.radians(deg)), math.sin(math.radians(deg))
    return [[c, 0, s, 0], [0, 1, 0, 0], [-s, 0, c, 0], [0, 0, 0, 1]]


def rot_z(deg):
    c, s = math.cos(math.radians(deg)), math.sin(math.radians(deg))
    return [[c, -s, 0, 0], [s, c, 0, 0], [0, 0, 1, 0], [0, 0, 0, 1]]


def apply(m, p):
    return tuple(m[i][0] * p[0] + m[i][1] * p[1] + m[i][2] * p[2] + m[i][3] for i in range(3))


def geck_rot(rx, ry, rz):
    return mat_mul(mat_mul(rot_z(rz), rot_y(-ry)), rot_x(-rx))


BONE_MAP = {}


def bone_matrix(name, P, memo=None):
    """Matrice (espace Java) d'un os pour une pose P (rotations absolues)."""
    if memo is None:
        memo = {}
    if name in memo:
        return memo[name]
    _, parent, piv, rest = BONE_MAP[name]
    m = bone_matrix(parent, P, memo) if parent else ident()
    e = P.get(name, {})
    r = e.get('rot', rest)
    pos = e.get('pos', (0, 0, 0))
    sc = e.get('scl', (1, 1, 1))
    m = mat_mul(m, trans(-pos[0], pos[1], pos[2]))
    m = mat_mul(m, trans(-piv[0], piv[1], piv[2]))
    m = mat_mul(m, geck_rot(*r))
    m = mat_mul(m, [[sc[0], 0, 0, 0], [0, sc[1], 0, 0], [0, 0, sc[2], 0], [0, 0, 0, 1]])
    m = mat_mul(m, trans(piv[0], -piv[1], -piv[2]))
    memo[name] = m
    return m


def world(name, P, local=None):
    """Position (coordonnées du modèle, pixels) d'un point d'un os ; par défaut son pivot."""
    piv = BONE_MAP[name][2]
    p = local if local is not None else piv
    j = apply(bone_matrix(name, P), (-p[0], p[1], p[2]))
    return (-j[0], j[1], j[2])


def to_local(name, P, p):
    """Point du modèle -> coordonnées de repos de l'os (inverse d'une matrice rigide)."""
    m = bone_matrix(name, P)
    j = (-p[0] - m[0][3], p[1] - m[1][3], p[2] - m[2][3])
    l = tuple(m[0][i] * j[0] + m[1][i] * j[1] + m[2][i] * j[2] for i in range(3))
    return (-l[0], l[1], l[2])


def tip_point(leg):
    (ax, ay, az), _, _ = LEGS[leg]
    return (ax, ay - L1 - L2 - L3, az)


def set_legs(P, tips, t3=None):
    """Racines : la pointe de chaque patte sur tips[leg] (coordonnées du modèle), quelle que soit la pose du tronc."""
    for leg, tip in tips.items():
        loc = to_local('trunk', P, tip)
        a = leg_ik(leg, loc, T3_REST if t3 is None else (t3[leg] if isinstance(t3, dict) else t3))
        for seg, r in leg_rots(*a).items():
            P.setdefault(leg + seg, {})['rot'] = r


# ================================================================ peinture
def H(s):
    s = s.lstrip('#')
    return (int(s[0:2], 16), int(s[2:4], 16), int(s[4:6], 16))


FISSURE = H('050404')
BARK_DK = H('171514')
BARK = H('262321')
ASH = H('4a4642')
ASH_HI = H('7b766e')
ASH_WHITE = H('a29d94')
ROOT_DK = H('1a1410')
ROOT = H('2c241d')
SOIL = H('3d2c1f')
SOIL_HI = H('5a4431')
SAP_DK = H('260304')
SAP = H('4c090b')
SAP_HI = H('761612')
SAP_WET = H('c84634')
EMBER_DK = H('5a1404')
EMBER = H('ff6a12')
EMBER_HI = H('ffc350')
VOID = H('030202')
GUM = H('3a0d0e')
TOOTH_HI = H('a99c78')
TOOTH = H('6f644c')
TOOTH_DK = H('2e2820')
EYE_CORE = H('fff4c2')
EYE_MID = H('ffaa2a')
EYE_EDGE = H('a8300a')
EYE_OUT = H('3a0a03')
PUPIL = H('140300')
FUR = H('6f6253')
FUR_DK = H('3e352d')
FUR_HI = H('9a8b78')
BLOOD = H('5e0c0c')
CROW = H('131317')
CROW_HI = H('2f3446')
BEAK = H('3a3836')
ROPE = H('7b6a4b')
ROPE_DK = H('4a3d29')
IRON = H('2a292b')
IRON_HI = H('57545a')
RUST = H('5a3420')
GLASS = H('34403a')
GLASS_HI = H('6c7c70')
WAX = H('cfc6a8')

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


class Tx:
    __slots__ = ('P', 'n', 'face', 'i', 'j', 'W', 'H', 's', 't', 'part')


def texel(p, face, i, j, W, H):
    (x0, y0, z0), (w, h, d) = p.origin, p.size
    s, t = (i + 0.5) / W, (j + 0.5) / H
    if face == 'north':
        P, n = (x0 + s * w, y0 + h - t * h, z0), (0, 0, -1)
    elif face == 'south':
        P, n = (x0 + w - s * w, y0 + h - t * h, z0 + d), (0, 0, 1)
    elif face == 'east':
        P, n = (x0, y0 + h - t * h, z0 + d - s * d), (-1, 0, 0)
    elif face == 'west':
        P, n = (x0 + w, y0 + h - t * h, z0 + s * d), (1, 0, 0)
    elif face == 'up':
        P, n = (x0 + w - s * w, y0 + h, z0 + t * d), (0, 1, 0)
    else:
        P, n = (x0 + w - s * w, y0, z0 + t * d), (0, -1, 0)
    c = Tx()
    c.P, c.n, c.face, c.i, c.j, c.W, c.H, c.s, c.t, c.part = P, n, face, i, j, W, H, s, t, p
    return c


def grain(u, v):
    return (_hash(u, v, 7, 99) - 0.5) * 9


def bark_base(P, seed=3, warm=0.0):
    """Écorce de chêne mort calcinée : plaques gris cendre séparées par de profondes fissures verticales noires,
    cassures horizontales, écailles claires, mouchetures de cendre blanche."""
    x, y, z = P
    wob = vnoise(x * 0.1, y * 0.05, z * 0.1, seed + 9) * 3.0
    f = vnoise(x * 0.24 + wob, y * 0.045, z * 0.24 + wob, seed)
    ridge = abs(f - 0.5) * 2
    plate = smooth(0.1, 0.32, ridge)
    m = vnoise(x * 0.35, y * 0.12, z * 0.35, seed + 1)
    col = lerp(BARK_DK, ASH, smooth(0.3, 0.85, m) * 0.95)
    col = lerp(col, BARK, 0.2)
    hb = vnoise(x * 0.18, y * 0.42, z * 0.18, seed + 2)
    if abs(hb - 0.5) < 0.035:
        plate *= 0.35
    col = lerp(FISSURE, col, plate)
    fl = vnoise(x * 0.8, y * 0.35, z * 0.8, seed + 4)
    col = lerp(col, ASH_HI, 0.55 * smooth(0.72, 0.85, fl) * plate)
    sp = _hash(int(x * 2.1), int(y * 2.1), int(z * 2.1), seed + 5)
    if sp > 0.985 and plate > 0.5:
        col = lerp(col, ASH_WHITE, 0.7)
    if warm:
        col = lerp(col, ROOT, warm)
    return col, plate


def shade(col, c, rim=0.07, ao=0.16):
    if c.face == 'up':
        return mul(col, 1.08)
    if c.face == 'down':
        return mul(col, 0.55)
    f = 1.0
    if c.H >= 3:
        if c.j == 0:
            f += rim
        if c.j == c.H - 1:
            f -= ao
    if c.W >= 3 and c.i in (0, c.W - 1):
        f -= 0.08
    if c.face == 'south':
        f -= 0.05
    return mul(col, f)


# coulées de sève : (x, y du haut, longueur, demi-largeur) sur les faces avant
DRIPS = [(-10.5, 44.5, 7, 0.55), (-4.6, 44.5, 13, 0.7), (2.4, 44.5, 9, 0.6), (8.6, 44.5, 16, 0.7),
         (-13.4, 48.5, 5, 0.5), (12.8, 48.5, 9, 0.6), (-1.5, 30.0, 5, 0.6)]
TEARS = [(-8.4, 68.0, 8, 0.55), (5.6, 68.0, 11, 0.6)]
# fissures de braise (polylignes sur la façade, x, y), asymétriques : une grande lézarde fend le front
EMBERS = [
    [(-10.5, 80), (-11.5, 82.5), (-10.0, 84.5), (-12.5, 87.5), (-11.5, 90), (-13.5, 93.5)],
    [(-4.0, 80), (-3.0, 82), (-4.5, 84), (-2.0, 86.5), (-2.8, 88.5)],
    [(11.0, 80), (12.5, 82.5), (11.6, 84.5)],
    [(-11.0, 69.0), (-12.5, 66.5), (-11.8, 64.5), (-13.5, 62.5)],
    [(10.6, 68.0), (12.0, 65.0)],
    [(3.2, 70.0), (2.0, 67.5), (2.6, 65.0)],
]
def seg_dist(px, py, a, b):
    ax, ay = a
    bx, by = b
    vx, vy = bx - ax, by - ay
    L = vx * vx + vy * vy
    t = 0 if L == 0 else max(0.0, min(1.0, ((px - ax) * vx + (py - ay) * vy) / L))
    return math.hypot(px - ax - vx * t, py - ay - vy * t)


def ember_dist(x, y):
    """Distance à la fissure la plus proche, élargie au départ (bord de l'orbite), fine au bout."""
    d = 9.0
    for path in EMBERS:
        n = len(path) - 1
        for k, (a, b) in enumerate(zip(path, path[1:])):
            d = min(d, seg_dist(x, y, a, b) * (1.0 + 0.35 * k / max(1, n)))
    return d


def sap_overlay(col, c, drips):
    if c.face not in ('north', 'east', 'west'):
        return col, 0.0
    x, y, _ = c.P
    for dx, top, length, hw in drips:
        if c.face != 'north' and abs(abs(dx) - 14.5) > 1.5:
            continue
        if c.face == 'north' and abs(x - dx) > hw + 1.2:
            continue
        if c.face != 'north' and (dx < 0) != (x < 0):
            continue
        wob = (vnoise(y * 0.4, dx, 1.0, 61) - 0.5) * 0.8
        ddx = abs(x - dx - wob) if c.face == 'north' else abs(c.P[2] + 9.0) * 0.6
        bottom = top - length
        if bottom - 1.2 <= y <= top:
            w = hw + (0.6 if y < bottom + 1.2 else 0.0)
            if ddx < w:
                k = (top - y) / max(1, length)
                tcol = lerp(SAP_HI, SAP, k)
                if ddx < 0.35 and _hash(int(y * 3), int(dx * 7), 2, 8) > 0.82:
                    tcol = SAP_WET
                return tcol, 1.0
    return col, 0.0


def p_bark(c):
    info = c.part.info
    col, plate = bark_base(c.P, 3 + (11 if info.get('limb') else 0))
    if info.get('flare'):
        col = lerp(col, ROOT_DK, 0.35)
    if info.get('crown'):
        # bouts de la couronne plus clairs (bois mort blanchi), cassures nettes
        col = lerp(col, ASH_HI, 0.25 * (1 - c.t) if info.get('tip') else 0.05)
    if info.get('stub') and c.face == 'down':
        r = math.hypot(c.s - 0.5, c.t - 0.5)
        return lerp(H('a89b80'), H('5e5242'), r * 1.6 + 0.3 * _hash(c.i, c.j, 3, 3))    # cassure : bois clair
    if info.get('knothole') and c.face == 'north':
        r = math.hypot((c.s - 0.5) * 2.2, (c.t - 0.55) * 1.6)
        if r < 0.55:
            col = lerp(VOID, SAP_DK, 0.3 * (r / 0.55))
        elif r < 0.85:
            col = lerp(col, FISSURE, 0.6)
    if info.get('burl') and c.face != 'down':
        r = vnoise(c.P[0] * 0.5, c.P[1] * 0.5, c.P[2] * 0.5, 41)
        col = lerp(col, FISSURE, 0.5 * smooth(0.6, 0.8, r))
    return shade(col, c)


def p_root(c):
    info = c.part.info
    col, plate = bark_base(c.P, 23, warm=0.3)
    if info.get('soil'):
        p = c.part
        frac = (p.origin[1] + p.size[1] - c.P[1]) / p.size[1]       # 0 en haut, 1 en bas
        k = smooth(0.35, 0.9, frac) if not info.get('spike') else 0.85
        n = vnoise(c.P[0] * 0.9, c.P[1] * 0.9, c.P[2] * 0.9, 51)
        col = lerp(col, lerp(SOIL, SOIL_HI, n), k * (0.6 + 0.4 * n))
    if info.get('burl'):
        r = vnoise(c.P[0] * 0.45, c.P[1] * 0.45, c.P[2] * 0.45, 43)
        col = lerp(col, FISSURE, 0.55 * smooth(0.55, 0.75, r))
        col = lerp(col, ASH, 0.3 * smooth(0.2, 0.05, r))
    return shade(col, c)


def p_claw(c):
    col, plate = bark_base(c.P, 31)
    col = lerp(col, FISSURE, 0.45)
    if c.part.info.get('tip'):
        col = lerp(col, VOID, 0.5 * c.t)
        if c.face in ('north', 'west') and c.i == 0 and c.j < c.H - 1:
            col = lerp(col, ASH_HI, 0.5)
        if c.j >= c.H - 2:
            col = lerp(col, SAP_DK, 0.55)       # sang séché au bout des griffes
    return shade(col, c)


def p_core(c):
    """Cœur du haut du tronc : vu par les orbites, c'est le fond noir des yeux."""
    if c.face == 'north':
        x, y, _ = c.P
        col = lerp(VOID, SAP_DK, 0.25 * vnoise(x * 0.7, y * 0.7, 0, 71))
        de = ember_dist(x, y)
        if de < 2.5:
            col = lerp(col, EMBER_DK, 0.6 * (1 - de / 2.5))
        return col
    col, plate = bark_base(c.P, 3)
    return shade(col, c)


def p_plate(c):
    """Plaques du visage : écorce, parois des orbites noires, braises dans les fissures, sève qui pleure."""
    info = c.part.info
    col, plate = bark_base(c.P, 3)
    x, y, z = c.P
    if c.face == 'north':
        col = lerp(col, ASH, 0.12)
        # creux autour des orbites
        for ex in (-7.0, 7.0):
            r = math.hypot((x - ex) / 6.0, (y - 74.0) / 7.5)
            if r < 1.6:
                col = lerp(col, FISSURE, 0.55 * smooth(1.6, 0.9, r))
        if info.get('lip'):
            col = lerp(col, FISSURE, 0.45 * smooth(57.0, 53.0, y))
        if info.get('nose') and c.j >= c.H - 3 and c.i in (0, c.W - 1):
            col = VOID
        if info.get('brow'):
            col = lerp(col, ASH_HI, 0.25 if c.j == 0 else 0.0)
            col = lerp(col, FISSURE, 0.5 if c.j == c.H - 1 else 0.0)
        col, wet = sap_overlay(col, c, TEARS + DRIPS)
        if not wet and not info.get('brow') and not info.get('nose'):
            de = ember_dist(x, y)
            if de < 0.6:
                col = lerp(EMBER, EMBER_HI, 1 - de / 0.6)
            elif de < 1.4:
                col = lerp(col, FISSURE, 0.8)
    elif c.face in ('east', 'west', 'up', 'down') and not info.get('brow') and not info.get('nose'):
        # parois des orbites et de la bouche : vues de biais, très sombres
        inside = False
        if c.face in ('east', 'west') and 68 <= y <= 80 and z < -10.1:
            inside = abs(abs(x) - 11) < 0.01 or abs(abs(x) - 3) < 0.01
        if c.face in ('up', 'down') and z < -10.1 and (abs(y - 68) < 0.01 or abs(y - 80) < 0.01):
            inside = 3 < abs(x) < 11
        if inside:
            col = lerp(VOID, SAP_DK, 0.35 * (z + 15) / 5)
        elif c.face == 'down' and info.get('lip'):
            col = lerp(GUM, VOID, 0.5)
        else:
            col = shade(col, c)
        return col
    return shade(col, c, rim=0.1)


def p_jawbark(c):
    info = c.part.info
    col, plate = bark_base(c.P, 3)
    x, y, z = c.P
    if c.face == 'up':
        return lerp(GUM, SAP_DK, 0.5 * vnoise(x, z, 0, 5))
    col = lerp(col, FISSURE, 0.4 * smooth(42.0, 47.0, y))   # lèvre basse noircie
    col, wet = sap_overlay(col, c, DRIPS)
    if info.get('chin') and c.face == 'north':
        col = lerp(col, SAP, 0.35 * smooth(0.6, 1.0, c.t))
    return shade(col, c)


def p_maw(c):
    """Fond de la bouche : gorge noire, gencives rouge sombre, filaments de sève, braises au fond."""
    x, y, z = c.P
    n = vnoise(x * 0.6, y * 0.6, z * 0.6, 81)
    col = lerp(VOID, GUM, 0.55 * n)
    if c.face == 'north':
        r = math.hypot(x / 9.0, (y - 49.5) / 3.5)
        col = lerp(col, VOID, smooth(1.2, 0.2, r))
        if _hash(int(x + 20), 3, 1, 17) > 0.72:
            col = lerp(col, SAP, 0.6 * smooth(58, 46, y))
        if r < 0.38 and _hash(int(x * 2), int(y * 2), 5, 19) > 0.45:
            col = lerp(EMBER_DK, EMBER, 0.7 * (1 - r / 0.38))
    return col


def p_tooth(c):
    info = c.part.info
    x, y, z = c.P
    p = c.part
    frac = (p.origin[1] + p.size[1] - y) / p.size[1]      # 0 en haut, 1 en bas
    tipk = (1 - frac) if info.get('up') else frac          # 1 à la pointe
    st = vnoise(x * 2.5, y * 0.4, z * 2.5, 91)
    col = lerp(TOOTH, TOOTH_HI, 0.5 * st)
    col = lerp(col, TOOTH_DK, 0.75 * smooth(0.4, 0.55, abs(st - 0.5) * 2) * 0.6)
    col = lerp(col, TOOTH_DK, 0.6 * smooth(0.65, 1.0, tipk))
    col = lerp(col, SAP, 0.85 * smooth(0.25, 0.0, tipk))
    if c.face == 'south':
        col = lerp(col, SAP_DK, 0.4)
    return shade(col, c, rim=0.0, ao=0.0)


def p_eye(c):
    if c.face != 'north':
        return EYE_OUT
    dx, dy = c.i - 2, c.j - 3
    r = math.hypot(dx * 1.15, dy * 0.75)
    col = lerp(EYE_CORE, EYE_MID, smooth(0.5, 1.5, r))
    col = lerp(col, EYE_EDGE, smooth(1.3, 2.2, r))
    col = lerp(col, EYE_OUT, smooth(2.2, 3.0, r))
    if dx == 0 and abs(dy) <= 1:
        col = PUPIL
    return col


def p_fur(c):
    info = c.part.info
    x, y, z = c.P
    n = vnoise(x * 1.3, y * 0.7, z * 1.3, 101)
    col = lerp(FUR_DK, FUR, smooth(0.25, 0.7, n))
    col = lerp(col, FUR_HI, 0.4 * smooth(0.75, 0.9, n))
    if _hash(int(x * 3), int(y * 3), int(z * 3), 5) > 0.8:
        col = lerp(col, FUR_DK, 0.6)        # poils emmêlés
    if info.get('head'):
        col = lerp(col, BLOOD, 0.45 * smooth(0.0, 0.6, 1 - c.t))     # sang descendu à la tête (pendu à l'envers)
        if c.face == 'north' and c.j == 1 and c.i in (0, 2):
            col = H('0c0909')                                    # œil mort
        if c.face == 'north' and c.j == c.H - 1:
            col = lerp(BLOOD, SAP_DK, 0.4)
    if info.get('feet'):
        col = lerp(col, ROPE_DK, 0.5 if c.j == 1 else 0.0)
    if info.get('ear') and c.face == 'north':
        col = lerp(col, H('8c6c6a'), 0.4)
    if not info:
        if c.face == 'north' and c.t > 0.75:
            col = lerp(col, BLOOD, 0.6)        # gorge tranchée
    return shade(col, c)


def p_crow(c):
    info = c.part.info
    x, y, z = c.P
    n = vnoise(x * 1.5, y * 1.5, z * 1.5, 111)
    col = lerp(CROW, CROW_HI, 0.5 * smooth(0.6, 0.9, n))
    if info.get('wing'):
        if c.face in ('east', 'west') and (c.i % 2 == 0) and c.t > 0.55:
            col = lerp(col, H('050506'), 0.7)        # rémiges séparées
        if c.face in ('east', 'west') and c.t > 0.85 and c.i % 2 == 1:
            return (0, 0, 0, 0)
    if info.get('head') and c.face == 'north' and c.j == 1:
        col = H('8a7a50') if c.i in (0, 2) else col   # yeux vitreux
    return shade(col, c)


def p_beak(c):
    return shade(lerp(BEAK, H('1a1918'), c.t), c)


def p_rope(c):
    k = ((c.j + c.i) % 3) / 2
    return lerp(ROPE, ROPE_DK, 0.6 * k)


def p_chain(c):
    return IRON_HI if c.j % 2 == 0 else IRON


def p_iron(c):
    col = lerp(IRON, IRON_HI, 0.3 if c.face == 'up' else 0.0)
    if _hash(c.i, c.j, c.part.u, 3) > 0.7:
        col = lerp(col, RUST, 0.6)
    return shade(col, c)


def p_lantern(c):
    if c.face in ('up', 'down'):
        return shade(lerp(IRON, RUST, 0.3 * _hash(c.i, c.j, 1, 9)), c)
    frame = c.i in (0, c.W - 1) or c.j in (0, c.H - 1)
    if frame:
        col = lerp(IRON, RUST, 0.45 * _hash(c.i, c.j, c.part.u, 4))
        if c.j == 0:
            col = lerp(col, IRON_HI, 0.4)
        return shade(col, c)
    col = lerp(GLASS, GLASS_HI, 0.35 if (c.i + c.j) % 4 == 0 else 0.0)
    if c.i == 2 and c.j >= c.H - 3:
        col = lerp(WAX, H('8c8470'), 0.4 * (c.j - (c.H - 3)))    # bougie morte
    if c.i == 2 and c.j == c.H - 4:
        col = H('121010')                                     # mèche noire
    if c.face == 'north' and c.i == 1 and c.j == 2:
        col = H('11140f')                                     # vitre fêlée
    if c.face == 'north' and c.i == 3 and c.j == 1:
        col = lerp(col, H('9aa59a'), 0.5)
    return col


PAINT = {'bark': p_bark, 'root': p_root, 'claw': p_claw, 'core': p_core, 'plate': p_plate, 'jawbark': p_jawbark,
         'maw': p_maw, 'tooth': p_tooth, 'eye': p_eye, 'fur': p_fur, 'crow': p_crow, 'beak': p_beak, 'rope': p_rope,
         'chain': p_chain, 'iron': p_iron, 'lantern': p_lantern}
NO_GRAIN = ('eye',)


def paint():
    tex = Canvas(TEX, TEX)
    glow = Canvas(TEX, TEX)
    for p in PARTS:
        fn = PAINT[p.mat]
        for face, (fx, fy, fw, fh) in face_slots(p).items():
            for j in range(fh):
                for i in range(fw):
                    c = texel(p, face, i, j, fw, fh)
                    col = fn(c)
                    if len(col) == 4:
                        continue
                    g = 0 if p.mat in NO_GRAIN else grain(fx + i, fy + j)
                    rgb = tuple(max(0, min(255, int(round(col[k] + g)))) for k in range(3))
                    tex.set(fx + i, fy + j, rgb + (255,))
                    gl = glow_of(p, c, rgb)
                    if gl:
                        glow.set(fx + i, fy + j, gl)
    return tex, glow


def glow_of(p, c, rgb):
    """Calque lumineux : yeux, braises des fissures, braises au fond de la gorge."""
    if p.mat == 'eye':
        if c.face == 'north' and c.i == 2 and abs(c.j - 3) <= 1:
            return None
        return rgb + (255,)
    if p.mat in ('plate', 'maw', 'core') and c.face == 'north':
        r, g, b = rgb
        if r > 150 and r > g * 1.3 and b < 120:
            return rgb + (255,)
        if p.mat == 'core' and r > 45 and r > 3 * b:
            return (min(255, r * 2), min(255, g * 2), b, 255)
    return None


# ================================================================ animations
TAU = 2 * math.pi
REST = {}
EYE_BONES = ('eye_r', 'eye_l')
HANG_NAMES = list(HANGS)


def ease(kind, f):
    if kind == 'lin':
        return f
    if kind == 'in':
        return f * f
    if kind == 'out':
        return 1 - (1 - f) * (1 - f)
    if kind == 'in3':
        return f * f * f
    if kind == 'back':          # dépasse puis revient
        c = 1.9
        return 1 + (c + 1) * (f - 1) ** 3 + c * (f - 1) ** 2
    return f * f * (3 - 2 * f)


def E(table, t):
    """Table [(t, valeur[, easing du segment qui arrive])] -> valeur (nombre ou vecteur) au temps t."""
    if t <= table[0][0]:
        return table[0][1]
    for a, b in zip(table, table[1:]):
        if a[0] <= t <= b[0]:
            f = 0.0 if b[0] == a[0] else (t - a[0]) / (b[0] - a[0])
            f = ease(b[2] if len(b) > 2 else 'smooth', f)
            v0, v1 = a[1], b[1]
            if isinstance(v0, (list, tuple)):
                return [p + (q - p) * f for p, q in zip(v0, v1)]
            return v0 + (v1 - v0) * f
    return table[-1][1]


def add3(a, b):
    return [a[0] + b[0], a[1] + b[1], a[2] + b[2]]


def jit(t, freq, seed, amp=1.0):
    """Tremblement pseudo-aléatoire lisse (bruit 1D)."""
    x = t * freq
    i = math.floor(x)
    f = x - i
    f = f * f * (3 - 2 * f)
    a, b = _hash(i, seed, 3, 1) - 0.5, _hash(i + 1, seed, 3, 1) - 0.5
    return 2 * amp * (a + (b - a) * f)


def rest_rot(name):
    return list(REST[name])


def R(P, name, rot=None, pos=None, scl=None, add=None):
    e = P.setdefault(name, {})
    if rot is not None:
        e['rot'] = list(rot)
    if add is not None:
        e['rot'] = add3(e.get('rot', rest_rot(name)), add)
    if pos is not None:
        e['pos'] = list(pos)
    if scl is not None:
        e['scl'] = list(scl) if isinstance(scl, (list, tuple)) else [scl, scl, scl]


def arm_rest(P, side, d_arm=(0, 0, 0), d_fore=(0, 0, 0), d_claw=(0, 0, 0)):
    R(P, f'arm_{side}', add3(rest_rot(f'arm_{side}'), d_arm))
    R(P, f'arm_{side}_fore', add3(rest_rot(f'arm_{side}_fore'), d_fore))
    R(P, f'arm_{side}_claw', add3(rest_rot(f'arm_{side}_claw'), d_claw))


def mir(v):
    return [v[0], -v[1], -v[2]]


def tips_rest(dr=0.0, dy=0.0):
    out = {}
    for leg in LEG_ORDER:
        (ax, ay, az), yaw, r = LEGS[leg]
        dx, dz = ydir(yaw)
        out[leg] = (ax + dx * (r + dr), dy, az + dz * (r + dr))
    return out


def sway_hangs(P, t, amp, period, lag=0.0, bias=(0, 0)):
    for k, hn in enumerate(HANG_NAMES):
        ph = k * 1.3
        R(P, hn, [bias[0] + amp * math.sin(TAU * (t - lag) / period + ph), 0,
                  bias[1] + amp * 1.3 * math.sin(TAU * (t - lag) / period * 1.0 + ph + 1.1)])


# ---------------------------------------------------------------- idle (4 s)
def a_idle(t):
    L = 4.0
    w = TAU * t / L
    P = {}
    jolt = math.exp(-((t - 1.8) / 0.06) ** 2)          # grincement : petite saccade
    R(P, 'trunk', [1.2 * math.sin(w), 1.0 * math.sin(w + 2), 1.6 * math.sin(w + 0.8) + 1.4 * jolt],
      pos=[0, 0.5 * math.sin(2 * w), 0])
    R(P, 'face', [1.5 * math.sin(w - 0.6) - 1.0 * jolt, 4.0 * math.sin(w + 1.0), -1.2 * math.sin(w + 0.3) + 1.5 * jolt])
    R(P, 'jaw', add=[2.0 + 1.5 * max(0.0, math.sin(3 * w)) + 3.0 * jolt, 0, 0])
    R(P, 'crown', [2.0 * math.sin(w + 1.5), 0, 2.5 * math.sin(w + 2.0)])
    R(P, 'crown_r', [0, 0, 1.5 * math.sin(2 * w + 1)])
    R(P, 'crown_l', [0, 0, -1.5 * math.sin(2 * w + 2)])
    for side, ph in (('r', 0.0), ('l', 2.2)):
        tw = 9 * math.exp(-((((t + ph) % L) - 3.0) / 0.05) ** 2)      # doigts qui se crispent
        arm_rest(P, side, (3 * math.sin(w + ph), 0, 2 * math.sin(w + ph + 1) * (1 if side == 'r' else -1)),
                 (4 * math.sin(w + ph + 0.5), 0, 0), (6 * math.sin(w + ph + 1) - tw, 0, 0))
        R(P, f'arm_{side}_claw', scl=[1 - 0.02 * tw, 1, 1 - 0.02 * tw])
    sway_hangs(P, t, 4.0, L)
    blink = 0.0
    for c, wdt in ((2.5, 0.07),):
        blink = max(blink, math.exp(-((t - c) / wdt) ** 2))
    late = math.exp(-((t - 3.55) / 0.06) ** 2)                      # l'œil droit cligne seul, une seconde fois
    R(P, 'eye_r', scl=[1, 1 - 0.92 * max(blink, late), 1])
    R(P, 'eye_l', scl=[1, 1 - 0.92 * blink, 1])
    tips = tips_rest()
    tap = 0.0
    for c in (3.0, 3.3):
        tap = max(tap, math.exp(-((t - c) / 0.07) ** 2))
    x, y, z = tips['leg2']
    tips['leg2'] = (x, 5.0 * tap, z + 2.0 * tap)                    # une racine tapote le sol, impatiente
    set_legs(P, tips)
    return P


# ---------------------------------------------------------------- roots (1,5 s)
def a_roots(t):
    P = {}
    ty = E([(0, 0), (0.35, -15, 'out'), (0.5, -3, 'in'), (0.58, -5.5), (1.25, -5), (1.5, 0)], t)
    vib = 1.0 if 0.5 <= t <= 1.25 else 0.0
    R(P, 'trunk', [E([(0, 0), (0.35, -6), (0.5, 7, 'in'), (0.6, 4), (1.25, 4), (1.5, 0)], t) + vib * jit(t, 30, 1, 1.4),
                   vib * jit(t, 26, 2, 1.5), vib * jit(t, 28, 3, 1.8)], pos=[0, ty + vib * jit(t, 34, 4, 0.6), 0])
    R(P, 'face', [E([(0, 0), (0.35, -12), (0.5, 10, 'in'), (0.65, 6), (1.25, 6), (1.5, 0)], t) + vib * jit(t, 22, 5, 2),
                  vib * jit(t, 18, 6, 2.5), 0])
    R(P, 'jaw', add=[E([(0, 0), (0.35, 22), (0.48, 4, 'in'), (0.6, 24, 'out'), (1.25, 20), (1.5, 0)], t) + vib * jit(t, 24, 7, 4), 0, 0])
    sp = E([(0, 0), (0.35, 1), (0.5, 0.2, 'in'), (1.25, 0.3), (1.5, 0)], t)
    for side, s in (('r', 1), ('l', -1)):
        arm_rest(P, side, (-25 * sp + vib * jit(t, 20, 8 + s, 3), 0, s * 30 * sp),
                 (30 * sp, 0, 0), (-40 * sp + vib * jit(t, 30, 10 + s, 8), 0, 0))
    R(P, 'crown', [vib * jit(t, 25, 12, 3), 0, vib * jit(t, 25, 13, 3)])
    sway_hangs(P, t, 5 + 10 * vib, 0.5)
    R(P, 'eye_r', scl=E([(0, 1), (0.45, 1), (0.55, 1.35), (1.25, 1.3), (1.5, 1)], t))
    R(P, 'eye_l', scl=E([(0, 1), (0.45, 1), (0.55, 1.35), (1.25, 1.3), (1.5, 1)], t))
    lift = E([(0, 0), (0.35, 22, 'out'), (0.5, -12, 'in'), (1.25, -12), (1.5, 0)], t)
    pull = E([(0, 0), (0.35, -4, 'out'), (0.5, 3, 'in'), (1.25, 3), (1.5, 0)], t)
    tips = {}
    for k, leg in enumerate(LEG_ORDER):
        (ax, ay, az), yaw, r = LEGS[leg]
        dx, dz = ydir(yaw)
        y = lift + vib * jit(t, 38, 20 + k, 1.6)
        tips[leg] = (ax + dx * (r + pull), y, az + dz * (r + pull))
    set_legs(P, tips)
    return P


# ---------------------------------------------------------------- marche / course (trépieds alternés)
GROUP_A = ('leg1', 'leg4', 'leg5')


def gait(P, t, L, stride, lift, duty=0.5, dr=0.0):
    tips = {}
    for leg in LEG_ORDER:
        ph = 0.0 if leg in GROUP_A else 0.5
        u = (t / L + ph) % 1.0
        x, _, z = tips_rest(dr)[leg]
        if u < duty:                      # appui : la pointe recule (le corps avance vers -Z)
            f = u / duty
            dz, y = -stride + 2 * stride * f, 0.0
        else:                             # retour en l'air
            f = (u - duty) / (1 - duty)
            fe = f * f * (3 - 2 * f)
            dz, y = stride - 2 * stride * fe, lift * math.sin(math.pi * f) ** 0.8
        tips[leg] = (x, y, z + dz)
    set_legs(P, tips)


def a_walk(t):
    L = 1.2
    w = TAU * t / L
    P = {}
    R(P, 'trunk', [3.0 + 1.0 * math.sin(2 * w), 4.0 * math.sin(w), 3.0 * math.sin(w + 0.4)],
      pos=[0, 15.0 + 1.5 * math.cos(2 * w), 0])
    R(P, 'face', [4.0 + 2.0 * math.sin(2 * w - 0.8), -3.5 * math.sin(w - 0.5), -2.5 * math.sin(w)])
    R(P, 'jaw', add=[5.0 + 3.0 * math.sin(2 * w + 1), 0, 0])
    R(P, 'crown', [3.0 * math.sin(2 * w - 1.5), 0, 4.0 * math.sin(w - 1.2)])
    for side, s in (('r', 1), ('l', -1)):
        ph = 0.0 if side == 'r' else math.pi
        arm_rest(P, side, (14 * math.sin(w + ph), 0, s * (4 + 3 * math.sin(w + ph))),
                 (-10 * math.sin(w + ph - 0.6), 0, 0), (14 * math.sin(w + ph - 1.2), 0, 0))
    sway_hangs(P, t, 9.0, L, lag=0.15)
    gait(P, t, L, stride=10.0, lift=11.0)
    return P


def a_charge(t):
    L = 0.6
    w = TAU * t / L
    P = {}
    R(P, 'trunk', [10.0 + 2.0 * math.sin(2 * w), 3.0 * math.sin(w), 4.0 * math.sin(w + 0.3)],
      pos=[0, 12.0 + 2.0 * math.cos(2 * w), 0])
    R(P, 'face', [17.0 + 4.0 * math.sin(2 * w - 1), -4 * math.sin(w), -3 * math.sin(w)])
    R(P, 'jaw', add=[20.0 + 6.0 * math.sin(2 * w + 0.5), 0, 0])
    R(P, 'crown', [8.0 + 4 * math.sin(2 * w - 1.5), 0, 5 * math.sin(w - 1.0)])
    for side, s in (('r', 1), ('l', -1)):
        ph = 0.0 if side == 'r' else math.pi
        R(P, f'arm_{side}', [-62 + 10 * math.sin(w + ph), s * -12, s * 40])
        R(P, f'arm_{side}_fore', [-12 + 8 * math.sin(w + ph + 0.5), 0, 0])
        R(P, f'arm_{side}_claw', [-15 + 10 * math.sin(w + ph + 1), 0, 0])
    sway_hangs(P, t, 9.0, L / 2, bias=(16, 0))
    gait(P, t, L, stride=15.0, lift=13.0, dr=2.0)
    return P


# ---------------------------------------------------------------- swipe (0,8 s)
def a_swipe(t):
    P = {}
    kt = [0, 0.3, 0.42, 0.56, 0.8]
    R(P, 'trunk', E([(0, [0, 0, 0]), (0.3, [-3, 8, 2], 'out'), (0.42, [5, -10, -2], 'in'), (0.56, [4, -14, -2]),
                     (0.8, [0, 0, 0])], t))
    R(P, 'face', E([(0, [0, 0, 0]), (0.3, [-6, 20, 3], 'out'), (0.42, [8, -24, -4], 'in'), (0.56, [6, -28, -3]),
                    (0.8, [0, 0, 0])], t))
    R(P, 'jaw', add=[E([(0, 0), (0.3, 12), (0.42, 28, 'in'), (0.56, 22), (0.8, 0)], t), 0, 0])
    R(P, 'arm_r', E([(0, rest_rot('arm_r')), (0.3, [-55, 80, 18], 'out'), (0.42, [-50, -40, 12], 'in'),
                     (0.56, [-44, -72, 8], 'out'), (0.8, rest_rot('arm_r'))], t))
    R(P, 'arm_r_fore', E([(0, rest_rot('arm_r_fore')), (0.3, [-40, 0, 0]), (0.42, [-6, 0, 0], 'in'), (0.56, [-14, 0, 0]),
                          (0.8, rest_rot('arm_r_fore'))], t))
    R(P, 'arm_r_claw', E([(0, rest_rot('arm_r_claw')), (0.3, [35, 0, 0]), (0.42, [-12, 0, 0], 'in'), (0.56, [0, 0, 0]),
                          (0.8, rest_rot('arm_r_claw'))], t))
    R(P, 'arm_l', E([(0, rest_rot('arm_l')), (0.3, [-8, 0, -30]), (0.5, [-30, 0, -18]), (0.8, rest_rot('arm_l'))], t))
    R(P, 'crown', E([(0, [0, 0, 0]), (0.3, [-3, 0, -5]), (0.45, [4, 0, 8], 'in'), (0.62, [-2, 0, -3]), (0.8, [0, 0, 0])], t))
    sway_hangs(P, t, E([(0, 3), (0.45, 18), (0.8, 8)], t), 0.5, lag=0.1)
    set_legs(P, tips_rest())
    return P


# ---------------------------------------------------------------- grab (2,5 s, garde la dernière image)
GRAB_TARGETS = {0.45: (-6.0, 22.0, -46.0), 1.1: (-6.0, 62.0, -44.0), 1.75: (-3.0, 96.0, -31.0), 2.5: (-2.0, 94.0, -28.0)}
GRAB_SOL = {}


def grab_body(P, t):
    ty = E([(0, 0), (0.45, -6), (0.75, -6), (1.75, 14, 'smooth'), (2.5, 14)], t)
    R(P, 'trunk', E([(0, [0, 0, 0]), (0.45, [9, 0, 0]), (0.75, [8, 0, 0]), (1.75, [-2, 0, 0]), (2.5, [-3, 0, 0])], t),
      pos=[0, ty, 0])
    R(P, 'face', E([(0, [0, 0, 0]), (0.45, [24, 4, 0]), (0.75, [22, 4, 0]), (1.75, [-4, 0, 2]), (2.5, [-12, 0, 3])], t))
    R(P, 'jaw', add=[E([(0, 0), (0.45, 8), (0.75, 4), (1.4, 4), (2.5, 40, 'in')], t), 0, 0])
    set_legs(P, tips_rest(dr=E([(0, 0), (0.45, 2), (1.75, -6), (2.5, -6)], t)))


def claw_open(t):
    return 25 * E([(0, 0), (0.35, 1), (0.5, 1), (0.62, 0)], t)


def solve_grab():
    """Trouve les angles du bras droit qui posent la griffe sur chaque cible (descente par coordonnées)."""
    names = ['arm_r', 'arm_r_fore', 'arm_r_claw']
    x = [-60.0, 0.0, 15.0, -30.0, 10.0]
    for tk, target in sorted(GRAB_TARGETS.items()):
        def cost(v):
            P = {}
            grab_body(P, tk)
            R(P, 'arm_r', [v[0], v[1], v[2]])
            R(P, 'arm_r_fore', [v[3], 0, 0])
            R(P, 'arm_r_claw', [v[4] - claw_open(tk), 0, 0])
            p = world('claw_r', P)
            d2 = sum((p[i] - target[i]) ** 2 for i in range(3))
            reg = 0.004 * (v[1] ** 2 + (v[2] - 12) ** 2) + 0.002 * (v[4] - 10) ** 2 + 0.001 * max(0, v[3]) ** 2
            return d2 + reg
        best = cost(x)
        step = 20.0
        while step > 0.05:
            improved = False
            for i in range(5):
                for sgn in (1, -1):
                    y = list(x)
                    y[i] += sgn * step
                    c = cost(y)
                    if c < best:
                        best, x, improved = c, y, True
            if not improved:
                step *= 0.5
        GRAB_SOL[tk] = list(x)
    _ = names


def a_grab(t):
    P = {}
    grab_body(P, t)
    s = GRAB_SOL
    r0 = rest_rot('arm_r') + rest_rot('arm_r_fore')[:1] + rest_rot('arm_r_claw')[:1]
    table = [(0, r0), (0.45, s[0.45], 'smooth'), (0.75, s[0.45]), (1.1, s[1.1], 'in'), (1.75, s[1.75], 'out'),
             (2.5, s[2.5])]
    v = E(table, t)
    sq = E([(0, 0), (0.5, 0), (0.62, 1, 'out'), (2.5, 1)], t)
    tr = jit(t, 14, 31, 1.5) if t > 0.62 else 0.0
    R(P, 'arm_r', [v[0], v[1], v[2]])
    R(P, 'arm_r_fore', [v[3], 0, 0])
    R(P, 'arm_r_claw', [v[4] - claw_open(t) + tr, 0, 0],
      scl=[1 - 0.32 * sq, 1 - 0.08 * sq, 1 - 0.32 * sq])
    arm_rest(P, 'l', (E([(0, 0), (0.5, -20), (1.75, -35), (2.5, -38)], t), 0, E([(0, 0), (1.0, -12), (2.5, -16)], t)),
             (E([(0, 0), (1.75, 25), (2.5, 28)], t), 0, 0), (E([(0, 0), (1.75, -35), (2.5, -40)], t), 0, 0))
    R(P, 'crown', E([(0, [0, 0, 0]), (0.45, [-4, 0, 0]), (1.75, [5, 0, 2]), (2.5, [7, 0, 2])], t))
    sway_hangs(P, t, E([(0, 3), (0.5, 9), (1.8, 12), (2.5, 6)], t), 0.9)
    e = E([(0, 1), (1.4, 1), (2.2, 1.3), (2.5, 1.32)], t)
    R(P, 'eye_r', scl=e)
    R(P, 'eye_l', scl=e)
    return P


# ---------------------------------------------------------------- summon (2 s)
def a_summon(t):
    P = {}
    scream = 1.0 if 0.85 <= t <= 1.6 else 0.0
    R(P, 'trunk', [E([(0, 0), (0.45, 6), (0.85, -6, 'out'), (1.6, -5), (2.0, 0)], t) + scream * jit(t, 24, 1, 1.2),
                   scream * jit(t, 20, 2, 1.5), scream * jit(t, 22, 3, 1.5)],
      pos=[0, E([(0, 0), (0.45, -5), (0.85, 9, 'out'), (1.6, 8), (2.0, 0)], t), 0])
    R(P, 'face', [E([(0, 0), (0.45, 12), (0.85, -24, 'out'), (1.6, -22), (2.0, 0)], t) + scream * jit(t, 30, 4, 2.5),
                  scream * jit(t, 16, 5, 3), scream * jit(t, 26, 6, 2)])
    R(P, 'jaw', add=[E([(0, 0), (0.45, 0), (0.85, 44, 'out'), (1.6, 42), (2.0, 4)], t) + scream * jit(t, 36, 7, 4), 0, 0])
    up = E([(0, 0), (0.45, -0.15), (0.9, 1, 'out'), (1.6, 1), (2.0, 0.1)], t)
    for side, s in (('r', 1), ('l', -1)):
        a = rest_rot(f'arm_{side}')
        R(P, f'arm_{side}', [a[0] + (-155 - a[0]) * up + scream * jit(t, 18, 8 + s, 4), s * -10 * up,
                             a[2] + (s * 28 - a[2]) * up + scream * jit(t, 20, 10 + s, 3)])
        f = rest_rot(f'arm_{side}_fore')
        R(P, f'arm_{side}_fore', [f[0] + (-15 - f[0]) * up, 0, 0])
        c = rest_rot(f'arm_{side}_claw')
        R(P, f'arm_{side}_claw', [c[0] + (-25 - c[0]) * up + scream * jit(t, 40, 12 + s, 10), 0, 0])
    R(P, 'crown', [scream * jit(t, 40, 14, 4) - 4 * up, 0, scream * jit(t, 40, 15, 4)])
    R(P, 'crown_r', [0, 0, scream * jit(t, 45, 16, 6)])
    R(P, 'crown_l', [0, 0, scream * jit(t, 45, 17, 6)])
    sway_hangs(P, t, 6 + 14 * scream, 0.4)
    e = E([(0, 1), (0.8, 1), (0.95, 1.45), (1.6, 1.4), (2.0, 1)], t)
    R(P, 'eye_r', scl=e)
    R(P, 'eye_l', scl=e)
    set_legs(P, tips_rest(dr=E([(0, 0), (0.85, 7), (1.6, 7), (2.0, 0)], t)))
    return P


# ---------------------------------------------------------------- burn (1 s, boucle)
def a_burn(t):
    w = TAU * t
    P = {}
    R(P, 'trunk', [4 * math.sin(2 * w) + 2.5 * math.sin(3 * w + 1), 6 * math.sin(2 * w + 2) + 2 * math.sin(5 * w),
                   6 * math.sin(w + 0.5) + 3 * math.sin(4 * w + 1.3)],
      pos=[0, 2.5 + 2.0 * math.sin(4 * w), 0])
    R(P, 'face', [-8 + 8 * math.sin(3 * w) + 3 * math.sin(7 * w), 14 * math.sin(2 * w + 1) + 4 * math.sin(5 * w + 2),
                  8 * math.sin(3 * w + 0.4)])
    R(P, 'jaw', add=[26 + 14 * math.sin(4 * w) + 5 * math.sin(9 * w), 0, 0])
    for side, s, ph in (('r', 1, 0.0), ('l', -1, 2.1)):
        R(P, f'arm_{side}', [-70 + 60 * math.sin(2 * w + ph) + 10 * math.sin(5 * w + ph), s * 25 * math.sin(3 * w + ph),
                             s * (35 + 25 * math.sin(3 * w + ph + 1))])
        R(P, f'arm_{side}_fore', [-35 + 30 * math.sin(4 * w + ph), 0, 0])
        R(P, f'arm_{side}_claw', [10 + 35 * math.sin(6 * w + ph), 0, 0])
    R(P, 'crown', [8 * math.sin(4 * w), 0, 10 * math.sin(3 * w + 1)])
    R(P, 'crown_r', [0, 0, 8 * math.sin(6 * w)])
    R(P, 'crown_l', [0, 0, -8 * math.sin(6 * w + 1)])
    for k, hn in enumerate(HANG_NAMES):
        R(P, hn, [25 * math.sin(2 * w + k), 0, 30 * math.sin(3 * w + 1.7 * k)])
    e = 1.1 + 0.25 * math.sin(6 * w) + 0.1 * math.sin(11 * w)
    R(P, 'eye_r', scl=e)
    R(P, 'eye_l', scl=[1.2 + 0.25 * math.sin(6 * w + 2), 1.2 + 0.25 * math.sin(6 * w + 2), 1])
    tips = tips_rest()
    for k, leg in enumerate(LEG_ORDER):
        x, y, z = tips[leg]
        tips[leg] = (x, 9.0 * max(0.0, math.sin(2 * w + k * TAU / 6 * 2.5)) ** 1.5, z)
    set_legs(P, tips)
    return P


# ---------------------------------------------------------------- death (3 s, garde)
def a_death(t):
    P = {}
    tilt = E([(0, 0), (0.4, -9, 'out'), (1.0, -4), (1.9, 80, 'in'), (2.05, 72, 'out'), (2.3, 79), (3.0, 78)], t)
    ty = E([(0, 0), (0.4, 6, 'out'), (1.1, -15, 'in'), (1.9, -11), (2.05, -8), (2.3, -11), (3.0, -11)], t)
    R(P, 'trunk', [tilt + (jit(t, 25, 1, 2) if t < 1.0 else 0),
                   jit(t, 18, 2, 2) * (1 if t < 1.0 else 0) + E([(0, 0), (1.0, 0), (1.9, 16), (3.0, 18)], t),
                   E([(0, 0), (1.0, 4), (1.9, 20), (2.1, 24), (3.0, 23)], t)], pos=[0, ty, 0])
    R(P, 'face', [E([(0, 0), (0.4, -22, 'out'), (1.0, -16), (1.9, -8), (2.0, 14, 'out'), (2.3, 6), (3.0, 8)], t),
                  E([(0, 0), (0.4, 0), (1.9, -6), (2.3, -10), (3.0, -10)], t), 0])
    R(P, 'jaw', add=[E([(0, 0), (0.4, 44, 'out'), (1.0, 40), (1.9, 38), (2.0, 20, 'out'), (2.3, 30), (3.0, 30)], t), 0, 0])
    for side, s in (('r', 1), ('l', -1)):
        a = rest_rot(f'arm_{side}')
        R(P, f'arm_{side}', E([(0, a), (0.4, [-150, s * -10, s * 30], 'out'), (1.0, [-120, 0, s * 35]),
                               (1.9, [-170, s * 10, s * 50], 'in'), (2.1, [-188, 0, s * 70], 'out'), (3.0, [-185, 0, s * 75])], t))
        R(P, f'arm_{side}_fore', E([(0, rest_rot(f'arm_{side}_fore')), (0.4, [-20, 0, 0]), (1.9, [-5, 0, 0]),
                                    (2.1, [-6, 0, 0], 'out'), (3.0, [0, 0, 0])], t))
        R(P, f'arm_{side}_claw', E([(0, rest_rot(f'arm_{side}_claw')), (0.4, [-30, 0, 0]), (1.9, [0, 0, 0]),
                                    (2.2, [45, 0, 0], 'out'), (3.0, [50, 0, 0])], t))
    # la couronne se brise à l'impact : deux morceaux se détachent
    R(P, 'crown', E([(0, [0, 0, 0]), (0.4, [-6, 0, 0]), (1.9, [-10, 0, 0]), (2.0, [22, 0, -8], 'out'), (3.0, [26, 0, -10])], t))
    R(P, 'crown_r', E([(0, [0, 0, 0]), (1.92, [0, 0, 0]), (2.15, [20, 10, 70], 'out'), (3.0, [25, 10, 85])], t),
      pos=E([(0, [0, 0, 0]), (1.92, [0, 0, 0]), (2.2, [-14, -10, -6], 'out'), (3.0, [-16, -14, -6])], t))
    R(P, 'crown_l', E([(0, [0, 0, 0]), (1.92, [0, 0, 0]), (2.12, [-30, -10, -80], 'out'), (3.0, [-35, -10, -95])], t),
      pos=E([(0, [0, 0, 0]), (1.92, [0, 0, 0]), (2.2, [16, -12, 4], 'out'), (3.0, [19, -15, 4])], t))
    sway_hangs(P, t, E([(0, 4), (1.9, 6), (2.0, 30), (3.0, 10)], t), 0.45)
    e = E([(0, 1), (0.4, 1.4), (1.9, 1.2), (2.4, 1.0), (2.75, 0.35), (2.95, 0.0)], t)
    R(P, 'eye_r', scl=max(0.0, e))
    R(P, 'eye_l', scl=max(0.0, E([(0, 1), (0.4, 1.4), (1.9, 1.2), (2.5, 1.0), (2.9, 0.0)], t)))
    # racines : debout (IK) puis repliées sous le tronc comme une araignée morte
    if t <= 0.4:
        set_legs(P, tips_rest(dr=E([(0, 0), (0.4, -4)], t)))
    else:
        P0 = {}
        R(P0, 'trunk', [-9, 0, 0], pos=[0, 6, 0])
        set_legs(P0, tips_rest(dr=-4))
        f = ease('in', min(1.0, (t - 0.4) / 0.8))
        f2 = min(1.0, max(0.0, (t - 1.2) / 0.8))
        for k, leg in enumerate(LEG_ORDER):
            curl = [[-45, 0, 0], [95, 0, 0], [75, 0, 0]] if leg in ('leg1', 'leg2') else [[-25, 0, 0], [85, 0, 0], [70, 0, 0]]
            for seg, c in zip(('', '_mid', '_tip'), curl):
                base = P0[leg + seg]['rot']
                lag = 1.0 + 0.15 * math.sin(k * 2.1)
                ff = min(1.0, f * lag)
                v = [base[0] + c[0] * ff - 10 * f2 * (1 if seg == '' else 0), base[1], base[2]]
                v[0] += jit(t, 20, 40 + k, 6) * max(0.0, 1 - abs(t - 1.0) / 0.6) if seg == '_tip' else 0
                R(P, leg + seg, v)
    return P


ANIMS = {
    'idle': (a_idle, 4.0, True, 0.05),
    'roots': (a_roots, 1.5, False, 0.025),
    'walk': (a_walk, 1.2, True, 0.04),
    'charge': (a_charge, 0.6, True, 0.025),
    'swipe': (a_swipe, 0.8, False, 0.025),
    'grab': (a_grab, 2.5, 'hold_on_last_frame', 0.05),
    'summon': (a_summon, 2.0, False, 0.025),
    'burn': (a_burn, 1.0, True, 0.025),
    'death': (a_death, 3.0, 'hold_on_last_frame', 0.05),
}

TOL = {'rotation': 0.3, 'position': 0.06, 'scale': 0.006}


def reduce_keys(times, vals, tol):
    """Retire les images clés qu'une interpolation linéaire retrouve à tol près."""
    keep = [0]
    a = 0
    n = len(times)
    j = 2
    while j < n:
        ok = True
        for k in range(a + 1, j):
            f = (times[k] - times[a]) / (times[j] - times[a])
            for c in range(3):
                if abs(vals[a][c] + (vals[j][c] - vals[a][c]) * f - vals[k][c]) > tol:
                    ok = False
                    break
            if not ok:
                break
        if not ok:
            keep.append(j - 1)
            a = j - 1
        j += 1
    keep.append(n - 1)
    return sorted(set(keep))


def bake(fn, L, loop, step):
    n = max(2, int(round(L / step)))
    times = [round(L * i / n, 4) for i in range(n + 1)]
    poses = [fn(t if not (loop is True and i == n) else 0.0) for i, t in enumerate(times)]
    chans = {}
    for P in poses:
        for b, e in P.items():
            for k in e:
                chans.setdefault((b, k), None)
    bones = {}
    for (b, k) in chans:
        vals = []
        for P in poses:
            e = P.get(b, {})
            if k == 'rot':
                v = e.get('rot', REST[b])
                vals.append([v[i] - REST[b][i] for i in range(3)])
            elif k == 'pos':
                vals.append(list(e.get('pos', (0, 0, 0))))
            else:
                vals.append(list(e.get('scl', (1, 1, 1))))
        name = {'rot': 'rotation', 'pos': 'position', 'scl': 'scale'}[k]
        dflt = 1.0 if k == 'scl' else 0.0
        if all(abs(v[c] - dflt) < 1e-3 for v in vals for c in range(3)):
            continue
        idx = reduce_keys(times, vals, TOL[name])
        bones.setdefault(b, {})[name] = kf(*[(times[i], vals[i]) for i in idx])
    return {'loop': loop, 'animation_length': L, 'bones': bones}


def animations():
    return {f'animation.{NAME}.{k}': bake(fn, L, loop, step) for k, (fn, L, loop, step) in ANIMS.items()}


# ================================================================ contrôles
def check(anims):
    used = set()
    for p in PARTS:
        for (x, y, w, h) in face_slots(p).values():
            for yy in range(y, y + h):
                for xx in range(x, x + w):
                    assert 0 <= xx < TEX and 0 <= yy < TEX, p.mat
                    assert (xx, yy) not in used, ('UV chevauchée', p.mat)
                    used.add((xx, yy))
    names = {b[0] for b in BONES}
    need = ['root', 'trunk', 'crown', 'face', 'jaw', 'hanging', 'eyes', 'mouth', 'claw_l', 'claw_r']
    need += [f'arm_{s}{x}' for s in 'lr' for x in ('', '_fore', '_claw')]
    need += [f'leg{i}{x}' for i in range(1, 7) for x in ('', '_mid', '_tip')]
    for n in need:
        assert n in names, n
    for n in ('eyes', 'mouth', 'claw_l', 'claw_r'):
        assert not any(p.bone == n for p in PARTS), n
    for a in anims.values():
        for bn, tr in a['bones'].items():
            assert bn in names, bn
            for ch in tr.values():
                for v in ch.values():
                    vec = v['vector'] if isinstance(v, dict) else v
                    assert all(isinstance(x, (int, float)) and math.isfinite(x) for x in vec)
    assert 60 <= len(PARTS) <= 140, len(PARTS)
    # les pointes des racines tombent bien où l'IK les pose
    P = {}
    err = 0.0
    for leg in LEG_ORDER:
        p = world(leg + '_tip', P, tip_point(leg))
        err = max(err, max(abs(p[i] - rest_tip(leg)[i]) for i in range(3)))
    assert err < 0.3, ('IK', err)
    P = a_walk(0.3)
    tips = [world(leg + '_tip', P, tip_point(leg)) for leg in LEG_ORDER]
    print(f'{len(PARTS)} cubes, {len(BONES)} os, {len(used)} texels sur {TEX * TEX}, erreur IK repos {err:.3f}px')
    print('  pointes en marche t=0.3 :', ' '.join(f'({p[0]:.0f},{p[1]:.1f},{p[2]:.0f})' for p in tips))


def report():
    P = {}
    h = lambda n: world(n, P)
    print('repères au repos (pixels, devant = -Z) :')
    for n in ('eyes', 'mouth', 'claw_r', 'claw_l'):
        p = h(n)
        print(f'  {n:7s} x={p[0]:6.1f} y={p[1]:6.1f} z={p[2]:6.1f}   ({p[1] / 16:.2f} blocs de haut)')
    for tk in sorted(GRAB_TARGETS):
        P = a_grab(tk)
        p = world('claw_r', P)
        print(f'  grab t={tk}: claw_r = ({p[0]:.1f}, {p[1]:.1f}, {p[2]:.1f}) cible {GRAB_TARGETS[tk]}')
    P = a_grab(2.5)
    for n in ('eyes', 'mouth'):
        p = world(n, P)
        print(f'  grab fin : {n} = ({p[0]:.1f}, {p[1]:.1f}, {p[2]:.1f})')
    ys = []
    for p in PARTS:
        P = {}
        o, s = p.origin, p.size
        ys.append(world(p.bone, P, (o[0], o[1] + s[1], o[2]))[1])
    print(f'  hauteur max approx : {max(ys):.1f} px')


if __name__ == '__main__':
    build()
    BONE_MAP.update({b[0]: b for b in BONES})
    REST.update({b[0]: list(b[3]) for b in BONES})
    used_h = pack()
    solve_grab()
    anims = animations()
    check(anims)
    write(NAME, build_geometry(), anims)
    tex, glow = paint()
    tex.save(texture_path(NAME))
    glow.save(texture_path(NAME + '_glow'))
    report()
    print(f'texture : {used_h} rangées utilisées sur {TEX}')
    print('roi_arbre OK')
