"""Le Marionnettiste : une grande croix de marionnettiste en bois (2 blocs d'envergure) qui flotte dans l'air.
Au centre, une tête de poupée en porcelaine (masque fêlé, joues rosées, lèvres rouges, orbites vides, mâchoire
de pantin de ventriloque, petit haut-de-forme cabossé). Six longs bras de bois articulés comme des pattes
d'araignée (3 segments, rotules en boules), terminés par de petites mains de pantin qui pincent des fils. Sous la
croix pendent des lambeaux de velours rouge sombre et des fils emmêlés. Rien ne touche le sol.

Os repères vides : string_r / string_l au bout des mains des deux bras de devant (le jeu y accroche les fils
qui vont à la tête du joueur), string_up au sommet de la croix (anneau de suspension : fils vers le ciel).

Écrit geo/entity/marionnettiste.geo.json, animations/entity/marionnettiste.animation.json,
textures/entity/marionnettiste.png et marionnettiste_glow.png (128x128, 1 texel par pixel de modèle).

Usage : python tools/make_marionnettiste.py
Aperçu : python tools/geo_preview.py marionnettiste --anim animation.marionnettiste.idle --times 0,0.75,1.5,2.25
"""
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from geo_kit import box_regions, bone, cube, faces, geometry, kf, texture_path, write  # noqa: E402
from pixels import Canvas, clamp, hexc, jitter, mix, new_rng  # noqa: E402

NAME = 'marionnettiste'
TW = TH = 128

BONES = []   # {'name', 'parent', 'pivot', 'rot'} dans l'ordre d'écriture
PARTS = []   # un dict par cube : os, étiquette, origine, taille, zone UV (w, h, d entiers), matière, rotation


def B(name, parent, pivot, rot=None):
    BONES.append({'name': name, 'parent': parent, 'pivot': [round(v, 3) for v in pivot], 'rot': rot})


def P(bone_name, tag, origin, size, mat, uvd=None, rot=None, piv=None):
    if uvd is None:
        uvd = tuple(max(1, math.ceil(s - 0.01)) for s in size)
    PARTS.append({'bone': bone_name, 'tag': tag, 'origin': [round(v, 3) for v in origin], 'size': list(size),
                  'uvd': tuple(uvd), 'mat': mat, 'rot': rot, 'piv': piv})


# Bras : point d'attache sur la croix, lacet (Y, vers où la patte s'étend), puis angles de chaque segment
# mesurés depuis la verticale basse (positif = vers l'extérieur). La pose de repos est mise dans les os.
ARMS = {
    'arm_fr': ((-6.2, 30.75, -11), 30, 140, -15, 60),
    'arm_fl': ((6.2, 30.75, -11), -30, 140, -15, 60),
    'arm_mr': ((-16, 29, 0), 90, 130, -8, 0),
    'arm_ml': ((16, 29, 0), -90, 130, -8, 0),
    'arm_br': ((-5.2, 30.75, 11), 145, 118, -14, -4),
    'arm_bl': ((5.2, 30.75, 11), -145, 118, -14, -4),
}
L1, L2, L3 = 11, 21, 9


# ---------------------------------------------------------------- géométrie
def build():
    B('root', None, [0, 0, 0])

    # La croix : barre principale (2 blocs), barre avant-arrière, deux traverses en T, moyeu, cheville du cou,
    # fraise de velours, mât arrière et anneau de suspension.
    B('cross', 'root', [0, 29, 0])
    P('cross', 'hub', [-2, 27.5, -2], [4, 3, 4], 'hub')
    P('cross', 'bar_r', [-16, 28, -1], [14, 2, 2], 'bar_x')
    P('cross', 'bar_l', [2, 28, -1], [14, 2, 2], 'bar_x')
    P('cross', 'bar_f', [-1, 28, -11.5], [2, 2, 9.5], 'bar_z', uvd=(2, 2, 10))
    P('cross', 'bar_b', [-1, 28, 2], [2, 2, 9.5], 'bar_z', uvd=(2, 2, 10))
    P('cross', 't_front', [-7, 30, -11.75], [14, 1.5, 1.5], 'bar_t', uvd=(14, 2, 2))
    P('cross', 't_back', [-6, 30, 10.25], [12, 1.5, 1.5], 'bar_t', uvd=(12, 2, 2))
    P('cross', 'mast', [-0.5, 30, 4.5], [1, 13.5, 1], 'mast', uvd=(1, 14, 1))
    P('cross', 'ring', [-1.2, 43.3, 4.8], [2.4, 2.4, 0.4], 'ring', uvd=(3, 3, 1))
    P('cross', 'peg', [-1, 30.5, -1.5], [2, 1.5, 2], 'peg', uvd=(2, 2, 2))
    P('cross', 'ruff', [-4, 29.8, -3.5], [8, 1.2, 7], 'ruff', uvd=(8, 2, 7))
    B('string_up', 'cross', [0, 45.7, 5])

    # Lambeaux de velours et fils emmêlés sous la croix.
    B('velvet', 'cross', [0, 27.5, 0])
    P('velvet', 'v_front', [-3.5, 15, -3], [7, 12.5, 0.5], 'velvet_f', uvd=(7, 13, 1), rot=[-6, 0, 0], piv=[0, 27.5, -2.75])
    P('velvet', 'v_back', [-3, 13, 2.5], [6.5, 14.5, 0.5], 'velvet_b', uvd=(7, 15, 1), rot=[7, 0, 0], piv=[0, 27.5, 2.75])
    P('velvet', 'v_side_r', [-3, 17, -2.5], [0.5, 10.5, 5], 'velvet_r', uvd=(1, 11, 5), rot=[0, 0, 7], piv=[-2.75, 27.5, 0])
    P('velvet', 'v_side_l', [2.5, 16, -2.5], [0.5, 11.5, 5], 'velvet_l', uvd=(1, 12, 5), rot=[0, 0, -7], piv=[2.75, 27.5, 0])
    P('velvet', 'v_tail', [0.6, 8.5, -3.4], [1.5, 19, 0.4], 'velvet_f', uvd=(2, 19, 1), rot=[-4, 0, -3], piv=[1.35, 27.5, -3.2])
    P('velvet', 's_tangle1', [-8.6, 15.5, 0.1], [0.2, 12.5, 0.2], 'string', uvd=(1, 13, 1), rot=[0, 0, 14], piv=[-8.5, 28, 0.2])
    P('velvet', 's_tangle2', [-6.4, 17.5, -0.3], [0.2, 10.5, 0.2], 'string', uvd=(1, 11, 1), rot=[6, 0, -16], piv=[-6.3, 28, -0.2])
    P('velvet', 's_tangle3', [8.9, 14, 0.2], [0.2, 14, 0.2], 'string', uvd=(1, 14, 1), rot=[-5, 0, -12], piv=[9, 28, 0.3])
    P('velvet', 's_tangle4', [10.6, 19, -0.2], [0.2, 9, 0.2], 'string', uvd=(1, 9, 1), rot=[0, 0, 18], piv=[10.7, 28, -0.1])

    # Tête de poupée posée sur la cheville : crâne aux cheveux peints, masque plus large devant (orbites =
    # vrais trous, grille 9 x 11 vue de face), nez, fond de bouche ; mâchoire de pantin à part.
    B('head', 'cross', [0, 32, -0.5])
    P('head', 'core', [-3.5, 32, -3.5], [7, 10, 6], 'hair')
    P('head', 'm_forehead', [-4.5, 39, -4.5], [9, 3, 1], 'mask')
    P('head', 'm_rim_r', [-4.5, 35, -4.5], [1, 4, 1], 'mask')
    P('head', 'm_bridge', [-0.5, 35, -4.5], [1, 4, 1], 'mask')
    P('head', 'm_rim_l', [3.5, 35, -4.5], [1, 4, 1], 'mask')
    P('head', 'm_cheekbones', [-4.5, 34, -4.5], [9, 1, 1], 'mask')
    P('head', 'm_lips', [-4.5, 33, -4.5], [9, 1, 1], 'mask')
    P('head', 'm_low_r', [-4.5, 32, -4.5], [3, 1, 1], 'mask')
    P('head', 'm_low_l', [1.5, 32, -4.5], [3, 1, 1], 'mask')
    P('head', 'nose', [-0.5, 34.5, -5.1], [1, 1.5, 0.6], 'nose', uvd=(1, 2, 1))
    P('head', 'mouth', [-1.5, 31.1, -3.4], [3, 0.9, 2.9], 'mouth', uvd=(3, 1, 3))
    P('head', 'eye_r', [-2.25, 36.3, -3.6], [0.5, 0.5, 0.1], 'eye', uvd=(1, 1, 1))   # points de lumière
    P('head', 'eye_l', [1.75, 36.3, -3.6], [0.5, 0.5, 0.1], 'eye', uvd=(1, 1, 1))
    B('mask_jaw', 'head', [0, 33, -3.5])
    P('mask_jaw', 'jaw', [-1.5, 31, -4.5], [3, 2, 1], 'mask')
    B('hat', 'head', [0.6, 42, -0.5])
    hr = {'rot': [0, 0, -14], 'piv': [0.6, 42, -0.5]}
    P('hat', 'brim', [-2.4, 42, -3.5], [6, 0.5, 6], 'hat_brim', uvd=(6, 1, 6), **hr)
    P('hat', 'crown', [-1.4, 42.4, -2.5], [4, 3, 4], 'hat_crown', **hr)
    P('hat', 'crown_top', [-2.02, 45.15, -2.3], [3.6, 0.9, 3.6], 'hat_top', uvd=(4, 1, 4), rot=[-8, 0, -22], piv=[-0.22, 45.3, -0.5])

    # Six bras : rotule + tige par segment, petite main de pantin qui pince un fil au bout.
    for name, (att, yaw, t1, t2, t3) in ARMS.items():
        px, py, pz = att
        B(name, 'cross', att, rot=[-t1, yaw, 0])
        P(name, name + '_j1', [px - 1.2, py - 1.2, pz - 1.2], [2.4, 2.4, 2.4], 'ball')
        P(name, name + '_r1', [px - 0.8, py - L1, pz - 0.8], [1.6, L1, 1.6], 'rod', uvd=(2, L1, 2))
        y2 = py - L1
        B(name + '_mid', name, [px, y2, pz], rot=[t1 - t2, 0, 0])
        P(name + '_mid', name + '_j2', [px - 1.1, y2 - 1.1, pz - 1.1], [2.2, 2.2, 2.2], 'ball')
        P(name + '_mid', name + '_r2', [px - 0.65, y2 - L2, pz - 0.65], [1.3, L2, 1.3], 'rod', uvd=(2, L2, 2))
        y3 = y2 - L2
        B(name + '_hand', name + '_mid', [px, y3, pz], rot=[t2 - t3, 0, 0])
        P(name + '_hand', name + '_j3', [px - 1, y3 - 1, pz - 1], [2, 2, 2], 'ball')
        P(name + '_hand', name + '_r3', [px - 0.55, y3 - L3, pz - 0.55], [1.1, L3, 1.1], 'rod', uvd=(2, L3, 2))
        yh = y3 - L3
        P(name + '_hand', name + '_palm', [px - 1.1, yh - 2.4, pz - 0.4], [2.2, 2.6, 0.8], 'palm', uvd=(3, 3, 1))
        P(name + '_hand', name + '_pinch', [px - 0.6, yh - 3.6, pz - 0.9], [1.2, 1.4, 1], 'pinch', uvd=(2, 2, 1))
        if name in ('arm_fr', 'arm_fl'):
            B('string_' + name[-1], name + '_hand', [px, yh - 3.6, pz - 0.4])
        else:
            P(name + '_hand', name + '_str', [px - 0.1, yh - 5.6, pz - 0.5], [0.2, 2.0, 0.2], 'string', uvd=(1, 2, 1))


def pack():
    """Range les zones UV (box) en étagères sur la texture : aucune ne se chevauche, tout reste dans 128x128."""
    order = sorted(PARTS, key=lambda p: (-(p['uvd'][2] + p['uvd'][1]), -(p['uvd'][0] + p['uvd'][2])))
    x = y = row_h = 0
    for p in order:
        w, h, d = p['uvd']
        fw, fh = 2 * d + 2 * w, d + h
        if x + fw > TW:
            x, y, row_h = 0, y + row_h, 0
        p['uv'] = (x, y)
        x += fw
        row_h = max(row_h, fh)
    if y + row_h > TH:
        raise SystemExit(f'texture trop petite : {y + row_h} > {TH}')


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
    return geometry('geometry.' + NAME, TW, TH, bones, visible=(7, 4, 1.5))


# ---------------------------------------------------------------- textures
C = hexc
DARK, DARK_LO, DARK_HI = C('#4b3122'), C('#24150c'), C('#73503a')        # noyer de la croix
PALE, PALE_LO, PALE_HI = C('#a8895f'), C('#625036'), C('#d2b88f')        # bois clair des bras
BALL, BALL_LO, BALL_HI = C('#6e4c30'), C('#2e1c10'), C('#b48a5e')
VELV, VELV_LO, VELV_HI = C('#4e0c16'), C('#1c0307'), C('#8e2a38')
GOLD, GOLD_LO = C('#8a7238'), C('#4a3a18')
STRING, STRING_LO = C('#ddd6c6'), C('#8e877a')
IRON, IRON_HI = C('#2e2d31'), C('#6c6a70')
BRASS, BRASS_HI = C('#7a6640'), C('#cdb378')
HAIR, HAIR_LO, HAIR_HI = C('#1d1513'), C('#0a0706'), C('#4e3d35')
PORC, PORC_LO, PORC_HI, PORC_OLD = C('#f3eee5'), C('#b3b0b2'), C('#ffffff'), C('#d9ceb5')
BLUSH, LIP, LIP_LO, LIP_HI = C('#e2808a'), C('#b5101e'), C('#5c050d'), C('#e8565f')
BROW, CRACK, SOCKET, TOOTH = C('#3b261e'), C('#2b2420'), C('#040303'), C('#e9e2cf')
HAT, HAT_LO, HAT_HI, DUST, BAND = C('#1e1c21'), C('#0b0a0c'), C('#403c45'), C('#5a5552'), C('#5e121d')
MOUTH, EYE_DOT = C('#1e0306'), C('#f8eecb')
GLOW_DOT = (255, 238, 196, 255)
CLEAR = (0, 0, 0, 0)
SIDES = ('north', 'south', 'east', 'west')
FACE_K = {'north': 1.0, 'south': 0.93, 'east': 0.88, 'west': 0.88, 'up': 1.1, 'down': 0.68}

# Visage du masque vu de face (9 colonnes x 11 rangs), colonne 0 = côté droit de la poupée (gauche de l'écran).
#   p porcelaine  P reflet  b sourcil  s ombre d'orbite  . trou (orbite)  k joue rosée  i cerne  n ombre du nez
#   v trait de pantin  c commissure  L lèvre  l creux de lèvre  M lèvre inférieure  H reflet  e bord du menton
FACE = ['pppbPbppp',
        'pbbpPpbbp',
        'pssPPPssp',
        'p...p...p',
        'p...p...p',
        'p...p...p',
        'p...p...p',
        'kkiinIikk',
        'kkvLlLvkk',
        'kkvmHmvkk',
        '   eje   ']
CRACK_PATH = [(4, 0), (4, 1), (5, 2), (6, 7), (7, 8)]   # du haut du front, à travers l'orbite, jusqu'à l'éclat
CHIP = (8, 9)


def mask_cell(col, row):
    """Cube et texel (face nord) d'une case de la grille du masque, ou None (orbite / vide)."""
    if row <= 2:
        return 'm_forehead', col, row
    if row <= 6:
        return {0: ('m_rim_r', 0, row - 3), 4: ('m_bridge', 0, row - 3), 8: ('m_rim_l', 0, row - 3)}.get(col)
    if row == 7:
        return 'm_cheekbones', col, 0
    if row == 8:
        return 'm_lips', col, 0
    if row == 9:
        return ('m_low_r', col, 0) if col <= 2 else ('jaw', col - 3, 0) if col <= 5 else ('m_low_l', col - 6, 0)
    if row == 10 and 3 <= col <= 5:
        return 'jaw', col - 3, 1
    return None


def shade(col, k):
    return (clamp(col[0] * k), clamp(col[1] * k), clamp(col[2] * k), col[3] if len(col) > 3 else 255)


class Painter:
    def __init__(self):
        self.c = Canvas(TW, TH)
        self.glow = Canvas(TW, TH)
        self.rng = new_rng(2727)

    def px(self, p, face, x, y, col):
        fx, fy, w, h = regions(p)[face]
        if 0 <= x < w and 0 <= y < h:
            self.c.set(fx + x, fy + y, col)

    def blend(self, p, face, x, y, col, t):
        fx, fy, w, h = regions(p)[face]
        if 0 <= x < w and 0 <= y < h:
            old = self.c.get(fx + x, fy + y)
            if old[3]:
                self.c.set(fx + x, fy + y, mix(old, col, t))

    def size(self, p, face):
        return regions(p)[face][2:]

    # -- bois : veinage dans le sens de la longueur, extrémités encrassées, fentes, nœuds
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
                    elif not end_grain and n > 5 and (t == 1 or t == n - 2):
                        col = mix(col, lo, grime * 0.45)
                    self.c.set(fx + x, fy + y, jitter(shade(col, FACE_K[face]), 3, rng))
            if end_grain:
                continue
            n = w if along_x else h
            for _ in range(cracks if n > 4 else 0):   # fente sombre dans le fil du bois
                a = rng.randrange(1, n - 3)
                b = rng.randrange(h if along_x else w)
                for k in range(rng.randint(2, 4)):
                    xx, yy = (a + k, b) if along_x else (b, a + k)
                    self.blend(p, face, xx, yy, lo, 0.75)
            for _ in range(knots if n > 6 and rng.random() < 0.5 else 0):
                a, b = rng.randrange(2, n - 2), rng.randrange(h if along_x else w)
                xx, yy = (a, b) if along_x else (b, a)
                self.blend(p, face, xx, yy, lo, 0.8)

    def bar_x(self, p):
        self.wood(p, DARK, DARK_LO, DARK_HI, 'x', grime=0.35, cracks=2, knots=1)
        w = self.size(p, 'up')[0]
        inner = 0 if p['tag'] == 'bar_l' else w - 1      # côté du moyeu
        for face in ('north', 'south', 'up'):   # bandes de peinture rouge écaillée près du bout
            end = 1 if inner == w - 1 else w - 2
            for y in range(2):
                if self.rng.random() < 0.75:
                    self.blend(p, face, end + (1 if inner == w - 1 else -1), y, VELV_HI, 0.55)
                if self.rng.random() < 0.6:
                    self.blend(p, face, end, y, VELV_HI, 0.45)
        self.px(p, 'up', w // 2, 0, BRASS_HI)   # piton de laiton
        self.px(p, 'up', w // 2, 1, BRASS)

    def bar_z(self, p):
        self.wood(p, DARK, DARK_LO, DARK_HI, 'z', grime=0.35, cracks=2)
        d = self.size(p, 'east')[0]
        for face in ('east', 'west'):
            self.px(p, face, d // 2, 0, IRON_HI)   # clou

    def bar_t(self, p):
        self.wood(p, mix(DARK, DARK_HI, 0.25), DARK_LO, DARK_HI, 'x', grime=0.4, cracks=1)
        w = self.size(p, 'north')[0]
        for x in (w // 2 - 1, w // 2):
            self.px(p, 'up', x, 0, IRON_HI if x % 2 else IRON)   # clous sur la barre centrale
        for face in ('north', 'south'):
            for x in (0, w - 1):
                self.blend(p, face, x, 1, VELV_HI, 0.45)

    def hub(self, p):
        self.wood(p, mix(DARK, DARK_LO, 0.3), DARK_LO, DARK_HI, 'y', grime=0.3, cracks=1)
        for face in SIDES:
            w, h = self.size(p, face)
            for x, y in ((0, 0), (w - 1, 0), (0, h - 1), (w - 1, h - 1)):
                self.px(p, face, x, y, IRON_HI if (x + y) % 2 else IRON)
        for x in (1, 2):   # plaque de laiton ternie
            self.px(p, 'north', x, 1, BRASS if x == 1 else BRASS_HI)
            self.px(p, 'north', x, 2, mix(BRASS, DARK_LO, 0.45))

    def mast(self, p):
        self.wood(p, DARK, DARK_LO, DARK_HI, 'y', grime=0.3, cracks=1, knots=1)

    def ring(self, p):
        for face, (fx, fy, w, h) in regions(p).items():
            for y in range(h):
                for x in range(w):
                    col = mix(IRON, IRON_HI, 0.5 if (x + y) % 3 == 0 else 0.1)
                    self.c.set(fx + x, fy + y, jitter(mix(col, C('#5a3018'), 0.25 * self.rng.random()), 3, self.rng))
        self.px(p, 'north', 1, 1, CLEAR)
        self.px(p, 'south', 1, 1, CLEAR)

    def peg(self, p):
        self.wood(p, PALE, PALE_LO, PALE_HI, 'y', grime=0.5, cracks=0, knots=0)

    def ruff(self, p):
        """Fraise de velours plissée, galon doré, coins arrondis."""
        for face, (fx, fy, w, h) in regions(p).items():
            for y in range(h):
                for x in range(w):
                    pleat = (x % 2 == 0) if face != 'up' else ((x + y) % 2 == 0)
                    col = mix(VELV, VELV_HI if pleat else VELV_LO, 0.4)
                    if face in SIDES and y == h - 1:
                        col = mix(GOLD, GOLD_LO, 0.5 * (x % 2))
                    self.c.set(fx + x, fy + y, jitter(shade(col, FACE_K[face]), 3, self.rng))
        for face in ('up', 'down'):
            w, h = self.size(p, face)
            for x, y in ((0, 0), (w - 1, 0), (0, h - 1), (w - 1, h - 1)):
                self.px(p, face, x, y, CLEAR)

    # -- velours : plis profonds, reflets, galon en haut, bas déchiqueté
    def velvet(self, p, outer, inner, ragged_prob=0.45):
        rng = self.rng
        for face, (fx, fy, w, h) in regions(p).items():
            ph = rng.random() * 6.3
            for y in range(h):
                for x in range(w):
                    f = 0.6 * math.sin(x * 1.5 + ph + 0.1 * y) + 0.4 * math.sin(x * 0.7 + ph * 1.7)
                    col = mix(VELV, VELV_HI, f * 0.55) if f > 0 else mix(VELV, VELV_LO, -f * 0.6)
                    col = mix(col, VELV_LO, 0.25 * y / max(1, h - 1))
                    if face == inner:
                        col = mix(col, VELV_LO, 0.35)
                    if rng.random() < 0.06:
                        col = mix(col, C('#6a5a55'), 0.3)   # poussière
                    self.c.set(fx + x, fy + y, jitter(shade(col, FACE_K[face]), 3, rng))
            if face in SIDES and h > 4:
                for x in range(w):
                    self.px(p, face, x, 0, jitter(mix(GOLD, GOLD_LO, 0.5 * (x % 2)), 4, rng))
        if outer in ('north', 'south'):
            w, h = self.size(p, 'north')
            for x in range(w):
                if rng.random() < ragged_prob:
                    depth = 1 + (rng.random() < 0.4) + (rng.random() < 0.2)
                    for k in range(depth):
                        self.px(p, 'north', x, h - 1 - k, CLEAR)
                        self.px(p, 'south', w - 1 - x, h - 1 - k, CLEAR)
                    self.px(p, 'down', w - 1 - x, 0, CLEAR)
            if h > 8 and w > 3:   # trou mangé aux mites
                x, y = rng.randrange(1, w - 1), rng.randrange(4, h - 4)
                self.px(p, 'north', x, y, CLEAR)
                self.px(p, 'south', w - 1 - x, y, CLEAR)
        else:
            d, h = self.size(p, 'east')
            for k in range(d):
                if rng.random() < ragged_prob:
                    depth = 1 + (rng.random() < 0.4)
                    for j in range(depth):
                        self.px(p, 'east', k, h - 1 - j, CLEAR)
                        self.px(p, 'west', d - 1 - k, h - 1 - j, CLEAR)
                    self.px(p, 'down', 0, k, CLEAR)

    def velvet_f(self, p):
        self.velvet(p, 'north', 'south')

    def velvet_b(self, p):
        self.velvet(p, 'south', 'north')

    def velvet_r(self, p):
        self.velvet(p, 'west', 'east')

    def velvet_l(self, p):
        self.velvet(p, 'east', 'west')

    def string(self, p):
        for face, (fx, fy, w, h) in regions(p).items():
            for y in range(h):
                for x in range(w):
                    col = mix(STRING, STRING_LO, 0.15 + 0.5 * (self.rng.random() < 0.25))
                    self.c.set(fx + x, fy + y, jitter(col, 4, self.rng))

    # -- bras
    def rod(self, p):
        self.wood(p, PALE, PALE_LO, PALE_HI, 'y', grime=0.55, cracks=1, knots=1)
        if p['tag'].endswith('_r3'):   # manchette peinte en rouge, écaillée, au poignet
            h = self.size(p, 'north')[1]
            for face in SIDES:
                for x in range(2):
                    for y in (h - 3, h - 2):
                        if self.rng.random() < 0.8:
                            self.blend(p, face, x, y, VELV_HI, 0.7)

    def ball(self, p):
        for face, (fx, fy, w, h) in regions(p).items():
            for y in range(h):
                for x in range(w):
                    r = math.hypot(x - (w - 1) * 0.35, y - (h - 1) * 0.35) / max(1, w - 1)
                    col = mix(BALL_HI, BALL, min(1, r * 1.4))
                    if r > 0.75:
                        col = mix(col, BALL_LO, 0.5)
                    self.c.set(fx + x, fy + y, jitter(shade(col, FACE_K[face]), 3, self.rng))
        for face in ('east', 'west'):   # goupille de l'articulation
            w, h = self.size(p, face)
            self.px(p, face, w // 2, h // 2, IRON_HI)

    def palm(self, p):
        self.wood(p, PALE, PALE_LO, PALE_HI, 'y', grime=0.2, cracks=0, knots=0)
        for face in ('north', 'south'):   # doigts sculptés : rainures sombres, jointures claires
            for x in range(3):
                self.blend(p, face, x, 2, PALE_LO if x % 2 else PALE_HI, 0.4)
            self.blend(p, face, 1, 1, PALE_LO, 0.35)
        self.blend(p, 'north', 0, 0, PALE_HI, 0.3)

    def pinch(self, p):
        self.wood(p, mix(PALE, PALE_HI, 0.2), PALE_LO, PALE_HI, 'y', grime=0.0, cracks=0, knots=0)
        for face in SIDES:   # bouts des doigts aux ongles peints en rouge, écaillés
            self.blend(p, face, 0, 1, LIP_LO, 0.6)
            self.blend(p, face, 1, 1, LIP, 0.35)
            self.blend(p, face, 1, 0, PALE_LO, 0.35)

    # -- tête
    def hair(self, p):
        """Crâne de porcelaine aux cheveux peints (noir brillant, raie au milieu, éclats)."""
        rng = self.rng
        for face, (fx, fy, w, h) in regions(p).items():
            for y in range(h):
                for x in range(w):
                    f = math.sin(x * 1.9 + 0.4 * y + (3 if face == 'south' else 0))
                    col = mix(HAIR, HAIR_HI, 0.35 * max(0, f)) if f > 0 else mix(HAIR, HAIR_LO, -0.5 * f)
                    if face == 'down':
                        col = mix(PORC, PORC_LO, 0.5)
                    self.c.set(fx + x, fy + y, jitter(shade(col, FACE_K[face]), 2, rng))
        w, h = self.size(p, 'up')
        for y in range(h):   # raie au milieu
            self.px(p, 'up', w // 2, y, jitter(mix(PORC, PORC_OLD, 0.3), 3, rng))
        self.px(p, 'south', 2, 4, mix(PORC, PORC_OLD, 0.3))   # peinture écaillée au dos du crâne
        self.blend(p, 'south', 3, 4, CRACK, 0.6)
        self.blend(p, 'south', 2, 5, CRACK, 0.4)
        for row in (3, 4, 5, 6):   # fond des orbites : noir, à peine rougi sur les bords
            for col in (0, 1, 2, 4, 5, 6):
                edge = col in (0, 2, 4, 6) or row in (3, 6)
                self.px(p, 'north', col, row, jitter(mix(SOCKET, VELV_LO, 0.3 if edge else 0.0), 1, rng))
        for col in (2, 3, 4):
            self.px(p, 'north', col, 9, MOUTH)

    def eye(self, p):
        """Minuscule point de lumière au fond de l'orbite (0,5 pixel) : seul élément du masque lumineux."""
        for face, (fx, fy, w, h) in regions(p).items():
            self.c.set(fx, fy, EYE_DOT)
            self.glow.set(fx, fy, GLOW_DOT)

    def mouth(self, p):
        for face, (fx, fy, w, h) in regions(p).items():
            for y in range(h):
                for x in range(w):
                    self.c.set(fx + x, fy + y, jitter(mix(MOUTH, SOCKET, 0.5 * self.rng.random()), 2, self.rng))
        self.px(p, 'north', 2, 0, C('#4a101a'))

    def nose(self, p):
        for face, (fx, fy, w, h) in regions(p).items():
            for y in range(h):
                for x in range(w):
                    self.c.set(fx + x, fy + y, jitter(shade(mix(PORC, PORC_LO, 0.3), FACE_K[face]), 2, self.rng))
        self.px(p, 'north', 0, 0, mix(PORC, PORC_HI, 0.6))
        self.px(p, 'north', 0, 1, mix(PORC, BLUSH, 0.4))
        self.blend(p, 'down', 0, 0, C('#6e6466'), 0.5)

    def mask(self):
        rng = self.rng
        tags = ('m_forehead', 'm_rim_r', 'm_bridge', 'm_rim_l', 'm_cheekbones', 'm_lips', 'm_low_r', 'm_low_l', 'jaw')
        for t in tags:   # tranches et dos : porcelaine dans l'ombre
            p = part(t)
            for face, (fx, fy, w, h) in regions(p).items():
                k = {'up': 0.95, 'down': 0.72, 'south': 0.5}.get(face, 0.84)
                for y in range(h):
                    for x in range(w):
                        self.c.set(fx + x, fy + y, jitter(shade(mix(PORC, PORC_LO, 0.35), k), 3, rng))
        wall = mix(SOCKET, PORC_LO, 0.22)   # parois des orbites (vues de biais)
        for t, fs in (('m_rim_r', ('east',)), ('m_bridge', ('east', 'west')), ('m_rim_l', ('west',))):
            for f in fs:
                for y in range(4):
                    self.px(part(t), f, 0, y, jitter(mix(wall, SOCKET, 0.25 * y), 2, rng))
        for x in range(9):
            self.px(part('m_forehead'), 'down', x, 0, jitter(wall, 2, rng))
            self.px(part('m_cheekbones'), 'up', x, 0, jitter(wall, 2, rng))
        for x in (3, 4, 5):   # petites dents sous la lèvre du haut et sur la mâchoire (visibles bouche ouverte)
            self.px(part('m_lips'), 'down', x, 0, jitter(TOOTH, 4, rng) if x != 4 else SOCKET)
        for x in range(3):
            self.px(part('jaw'), 'up', x, 0, jitter(TOOTH, 4, rng) if x == 1 else MOUTH)
        self.px(part('m_forehead'), 'up', 8 - CRACK_PATH[0][0], 0, CRACK)
        grid = {}
        for row, line in enumerate(FACE):
            for col, ch in enumerate(line):
                if ch in ' .' or not mask_cell(col, row):
                    continue
                d = abs(col - 4) / 4.0
                base = mix(PORC, PORC_LO, 0.04 + 0.34 * d * d)
                base = jitter(mix(base, PORC_OLD, 0.06 + 0.16 * row / 10), 2, rng)
                grid[(col, row)] = {
                    'p': base, 'P': mix(base, PORC_HI, 0.7), 'b': mix(base, BROW, 0.88),
                    's': mix(base, C('#9a919c'), 0.28),
                    'k': mix(base, BLUSH, 0.62 if row < 9 else 0.4),
                    'i': mix(base, C('#a39aa3'), 0.18), 'n': mix(base, PORC_LO, 0.45), 'I': mix(base, C('#a39aa3'), 0.12),
                    'c': mix(LIP_LO, base, 0.3), 'L': LIP, 'l': mix(LIP, LIP_LO, 0.45),
                    'v': mix(base, CRACK, 0.58), 'm': mix(base, LIP, 0.4), 'H': mix(LIP, LIP_HI, 0.35),
                    'e': mix(base, PORC_LO, 0.5), 'j': base,
                }[ch]
        for k in ((1, 7), (7, 7)):   # brillant de la porcelaine sur les pommettes
            grid[k] = mix(grid[k], PORC_HI, 0.3)
        for (cx, cy) in CRACK_PATH:
            if (cx, cy) in grid:
                grid[(cx, cy)] = mix(grid[(cx, cy)], CRACK, 0.85)
                if (cx + 1, cy) in grid and (cx + 1, cy) not in CRACK_PATH:
                    grid[(cx + 1, cy)] = mix(grid[(cx + 1, cy)], PORC_HI, 0.45)   # arête claire de la cassure
                if (cx - 1, cy) in grid and (cx - 1, cy) not in CRACK_PATH:
                    grid[(cx - 1, cy)] = mix(grid[(cx - 1, cy)], PORC_LO, 0.25)
        grid[CHIP] = mix(SOCKET, CRACK, 0.3)   # éclat manquant : le noir derrière
        for (gx, gy), col in grid.items():
            t, x, y = mask_cell(gx, gy)
            self.px(part(t), 'north', x, y, col)
        for y in range(2):   # côtés du menton de pantin plus sombres : la pièce se lit comme détachée
            self.px(part('jaw'), 'east', 0, y, mix(PORC_LO, CRACK, 0.35))
            self.px(part('jaw'), 'west', 0, y, mix(PORC_LO, CRACK, 0.35))

    # -- chapeau
    def cloth(self, p, base, lo, hi, folds=0.3, freq=1.6):
        for face, (fx, fy, w, h) in regions(p).items():
            ph = self.rng.random() * 6.3
            for y in range(h):
                for x in range(w):
                    f = math.sin(x * freq + ph + 0.2 * y) if face not in ('up', 'down') else self.rng.random() - 0.5
                    col = mix(base, hi, f * folds) if f > 0 else mix(base, lo, -f * folds)
                    self.c.set(fx + x, fy + y, jitter(shade(col, FACE_K[face]), 3, self.rng))

    def hat_brim(self, p):
        self.cloth(p, HAT, HAT_LO, HAT_HI, 0.2)
        w, h = self.size(p, 'up')
        for y in range(h):
            for x in range(w):
                if x in (0, w - 1) or y in (0, h - 1):
                    self.blend(p, 'up', x, y, HAT_HI, 0.4)
                if self.rng.random() < 0.18:
                    self.blend(p, 'up', x, y, DUST, 0.45)
        for face in SIDES:
            for x in range(self.size(p, face)[0]):
                self.blend(p, face, x, 0, mix(HAT_HI, DUST, 0.4), 0.5)

    def hat_crown(self, p):
        self.cloth(p, HAT, HAT_LO, HAT_HI, 0.35, 1.9)
        for face in SIDES:
            for x in range(self.size(p, face)[0]):
                self.px(p, face, x, 2, jitter(mix(BAND, LIP_LO, 0.3 * (x % 2)), 3, self.rng))
                self.blend(p, face, x, 0, DUST, 0.3)
        self.blend(p, 'north', 0, 0, HAT_LO, 0.7)   # cabosse
        self.blend(p, 'north', 1, 1, HAT_LO, 0.55)
        self.blend(p, 'north', 2, 1, HAT_HI, 0.4)

    def hat_top(self, p):
        self.cloth(p, HAT, HAT_LO, HAT_HI, 0.3)
        w, h = self.size(p, 'up')
        for y in range(h):
            for x in range(w):
                self.blend(p, 'up', x, y, DUST, 0.25 + 0.3 * self.rng.random())
        self.blend(p, 'up', 1, 1, HAT_LO, 0.6)
        self.blend(p, 'up', 2, 2, HAT_LO, 0.45)


def paint():
    pt = Painter()
    for p in PARTS:
        if p['mat'] != 'mask':
            getattr(pt, p['mat'])(p)
    pt.mask()
    return pt.c, pt.glow


# ---------------------------------------------------------------- animations
# Les valeurs s'ajoutent à la pose de repos des os (pattes déjà pliées). Pour un bras droit, Y négatif balaie la
# patte vers l'avant ; le bras gauche est le miroir (Y et Z opposés). X négatif lève / déplie, X positif replie.
ARM_ORDER = ['arm_fl', 'arm_mr', 'arm_bl', 'arm_fr', 'arm_ml', 'arm_br']   # trépieds alternés, comme une araignée
TAU = 2 * math.pi
SEGS = ('', '_mid', '_hand')


def mirror(name, v):
    return [v[0], -v[1], -v[2]] if name.endswith('l') else list(v)


def sampled(length, fn, n):
    """Images clés régulières d'une fonction périodique (la dernière = la première : boucle parfaite)."""
    return kf(*[(length * i / n, fn(length * i / n if i < n else 0.0)) for i in range(n + 1)])


def keys(name, pts, ease='easeInOutSine'):
    """Images clés d'un bras (valeurs écrites pour le côté droit, miroir automatique à gauche)."""
    return kf(*[(t, mirror(name, v), e) if e else (t, mirror(name, v)) for t, v, e in
                [(p[0], p[1], p[2] if len(p) > 2 else ease) for p in pts]])


def anim_idle():
    L = 3.0
    b = {}
    b['cross'] = {
        'position': sampled(L, lambda t: [0, 1.0 + 0.7 * math.sin(TAU * t / L - 1.57), 0], 12),
        'rotation': sampled(L, lambda t: [2.0 * math.sin(TAU * t / L + 1.2), 0, 2.5 * math.sin(TAU * t / L + 0.3)], 12)}
    b['velvet'] = {'rotation': sampled(L, lambda t: [-3.0 * math.sin(TAU * t / L + 0.3), 0,
                                                     -3.5 * math.sin(TAU * t / L - 0.6)], 12)}
    # tête : penche lentement, petite saccade, revient ; la mâchoire claque, le chapeau suit en retard
    b['head'] = {'rotation': kf((0, [6, 0, -6]), (1.2, [8, 8, 10], 'easeInOutSine'), (1.9, [7, 6, 14], 'easeInOutSine'),
                                (1.96, [9, 4, 21]), (2.06, [7, 5, 12]), (2.2, [7, 5, 13.5], 'easeOutSine'),
                                (3.0, [6, 0, -6], 'easeInOutSine'))}
    b['mask_jaw'] = {'position': kf((0, [0, 0, 0]), (1.94, [0, 0, 0]), (2.0, [0, -0.9, 0]), (2.1, [0, 0, 0]), (3.0, [0, 0, 0])),
                     'rotation': kf((0, [0, 0, 0]), (1.94, [0, 0, 0]), (2.0, [8, 0, 0]), (2.1, [0, 0, 0]), (3.0, [0, 0, 0]))}
    b['hat'] = {'rotation': kf((0, [0, 0, 0]), (1.96, [0, 0, 0]), (2.04, [-4, 0, -7]), (2.2, [2, 0, 3], 'easeOutSine'),
                               (2.45, [0, 0, 0], 'easeInOutSine'), (3.0, [0, 0, 0]))}
    # pattes : ellipses décalées (la pointe « tisse »), pincement sec de la main quand la patte remonte
    for k, name in enumerate(ARM_ORDER):
        ph = k / 6.0

        def root(t, ph=ph, name=name):
            a = TAU * (t / L - ph)
            return mirror(name, [6 * math.sin(a), -7 * math.cos(a), 0])

        def mid(t, ph=ph, name=name):
            return mirror(name, [-9 * math.sin(TAU * (t / L - ph) + 0.7), 0, 0])

        def hand(t, ph=ph, name=name):
            a = TAU * (t / L - ph)
            d = ((t / L - ph - 0.3) % 1.0) * L          # temps écoulé depuis le pincement
            pinch = 22 * math.exp(-((d - 0.1) / 0.07) ** 2) if d < 0.5 else 0.0
            return mirror(name, [8 * math.sin(a + 1.4) + pinch, 0, 0])
        b[name] = {'rotation': sampled(L, root, 12)}
        b[name + '_mid'] = {'rotation': sampled(L, mid, 12)}
        b[name + '_hand'] = {'rotation': sampled(L, hand, 30)}
    return {'loop': True, 'animation_length': L, 'bones': b}


def anim_pull():
    L = 2.0
    b = {}
    b['cross'] = {
        'position': kf((0, [0, 0.3, 0]), (0.7, [0, 1.1, 0.8], 'easeOutQuad'), (1.15, [0, 0.9, 0.6]), (1.6, [0, 0.6, -0.3], 'easeInOutSine'),
                       (2.0, [0, 0.3, 0], 'easeInOutSine')),
        'rotation': kf((0, [2, 0, 0]), (0.7, [-7, -9, 4], 'easeOutQuad'), (1.15, [-6, -7, 3]), (1.6, [3, 2, -2], 'easeInOutSine'),
                       (2.0, [2, 0, 0], 'easeInOutSine'))}
    b['velvet'] = {'rotation': kf((0, [-2, 0, 0]), (0.85, [7, 4, -4], 'easeOutSine'), (1.4, [-3, -2, 3], 'easeInOutSine'),
                                  (2.0, [-2, 0, 0], 'easeInOutSine'))}
    b['head'] = {'rotation': kf((0, [4, 0, 0]), (0.75, [0, -16, 18], 'easeOutQuad'), (0.95, [1, -14, 15]), (1.0, [2, -15, 19]),
                                (1.15, [1, -15, 17]), (1.7, [4, 2, -2], 'easeInOutSine'), (2.0, [4, 0, 0], 'easeInOutSine'))}
    b['mask_jaw'] = {'position': kf((0, [0, 0, 0]), (0.7, [0, -0.9, 0]), (1.3, [0, -0.6, 0]), (1.7, [0, 0, 0]), (2.0, [0, 0, 0]))}
    # bras de devant : tendus vers la victime, ils ramènent les fils (le droit tire plus fort : la tête tourne)
    # (angles trouvés au solveur : main tendue loin devant, puis ramenée haut près de la croix)
    for name, k in (('arm_fr', 1.0), ('arm_fl', 0.7)):
        def lerp(a, c):
            return [a[i] + (c[i] - a[i]) * k for i in range(3)]
        reach, far = [-33, -11, 0], [-37, -13, 0]
        pulled = lerp(reach, [-36, 7, 0])
        b[name] = {'rotation': keys(name, [(0, reach), (0.15, far, 'easeOutSine'), (0.7, pulled, 'easeOutQuad'),
                                           (0.92, lerp(reach, [-35, 6, 0])), (1.15, pulled), (1.6, [-30, -9, 0]), (2.0, reach)])}
        b[name + '_mid'] = {'rotation': keys(name, [(0, [4, 0, 0]), (0.15, [0, 0, 0], 'easeOutSine'), (0.7, [28 * k, 0, 0], 'easeOutQuad'),
                                                    (0.92, [25 * k, 0, 0]), (1.15, [28 * k, 0, 0]), (1.6, [7, 0, 0]),
                                                    (2.0, [4, 0, 0])])}
        b[name + '_hand'] = {'rotation': keys(name, [(0, [-17, 0, 0]), (0.15, [-26, 0, 0], 'easeOutSine'),
                                                     (0.55, [-72 * k, 0, 0], 'easeOutQuad'), (0.7, [-66 * k, 0, 0]),
                                                     (0.92, [-62 * k, 0, 0]), (1.15, [-68 * k, 0, 0]), (1.6, [-20, 0, 0]),
                                                     (2.0, [-17, 0, 0])])}
    # les autres bras se crispent, avec un tremblement
    for name in ('arm_mr', 'arm_ml', 'arm_br', 'arm_bl'):
        jit = [0.0, 1.5, -1.2, 1.8, -1.5, 1.0]
        mid = [(0, [0, 0, 0]), (0.35, [7, 0, 0], 'easeOutQuad')]
        mid += [(0.45 + 0.1 * i, [9 + jit[i], 0, 0], None) for i in range(6)]
        mid += [(1.5, [0, 0, 0], 'easeInOutSine'), (2.0, [0, 0, 0])]
        b[name] = {'rotation': keys(name, [(0, [0, 0, 0]), (0.4, [5, 0, 0], 'easeOutQuad'), (1.1, [6, 0, 0]),
                                           (1.6, [0, 0, 0]), (2.0, [0, 0, 0])])}
        b[name + '_mid'] = {'rotation': keys(name, mid)}
        b[name + '_hand'] = {'rotation': keys(name, [(0, [0, 0, 0]), (0.35, [18, 0, 0], 'easeOutQuad'), (0.6, [14, 0, 0]),
                                                     (0.75, [19, 0, 0]), (1.1, [16, 0, 0]), (1.55, [0, 0, 0]), (2.0, [0, 0, 0])])}
    return {'loop': True, 'animation_length': L, 'bones': b}


def anim_reveal():
    b = {}
    b['cross'] = {
        'position': kf((0, [0, 0, 0]), (0.32, [0, -1.0, 0], 'easeInOutSine'), (0.45, [0, 2.2, 0], 'easeOutQuad'),
                       (0.7, [0, 1.0, 0], 'easeInOutSine'), (1.0, [0, 1.4, 0], 'easeInOutSine'), (1.4, [0, 1.2, 0])),
        'rotation': kf((0, [0, 0, 0]), (0.32, [3, 0, 0], 'easeInOutSine'), (0.45, [-7, 0, 2], 'easeOutQuad'),
                       (0.8, [-3, 0, -1], 'easeInOutSine'), (1.4, [-3, 0, 0], 'easeInOutSine'))}
    b['velvet'] = {'rotation': kf((0, [0, 0, 0]), (0.32, [-3, 0, 0]), (0.47, [-14, 0, 6], 'easeOutQuad'),
                                  (0.75, [8, 0, -4], 'easeInOutSine'), (1.05, [-3, 0, 1], 'easeInOutSine'), (1.4, [0, 0, 0]))}
    # la tête se casse d'un coup à 90°, rebondit, puis petites saccades
    b['head'] = {
        'rotation': kf((0, [0, 0, 0]), (0.33, [-4, 0, -10], 'easeInOutSine'), (0.4, [4, 6, 100]), (0.47, [2, 4, 83]),
                       (0.55, [3, 5, 94]), (0.65, [3, 5, 88], 'easeInOutSine'), (0.8, [3, 5, 90], 'easeInOutSine'),
                       (1.12, [3, 5, 90]), (1.15, [5, 6, 95]), (1.2, [3, 5, 90]), (1.4, [3, 5, 90])),
        'position': kf((0, [0, 0, 0]), (0.33, [0, 0, 0]), (0.4, [0, 1.2, 0]), (0.6, [0, 0.6, 0], 'easeOutSine'), (1.4, [0, 0.6, 0]))}
    b['mask_jaw'] = {
        'position': kf((0, [0, 0, 0]), (0.42, [0, 0, 0]), (0.5, [0, -3.4, 0], 'easeInQuad'), (0.6, [0, -2.5, 0], 'easeOutQuad'),
                       (0.72, [0, -3.2, 0], 'easeInQuad'), (0.85, [0, -2.9, 0]), (1.4, [0, -3.0, 0])),
        'rotation': kf((0, [0, 0, 0]), (0.42, [0, 0, 0]), (0.5, [16, 0, 0]), (0.6, [10, 0, 0]), (0.72, [15, 0, 0]), (1.4, [14, 0, 0]))}
    b['hat'] = {
        'rotation': kf((0, [0, 0, 0]), (0.4, [0, 0, 0]), (0.48, [-12, 0, -20], 'easeOutQuad'), (0.7, [-6, 0, -11], 'easeInOutSine'),
                       (1.4, [-7, 0, -13])),
        'position': kf((0, [0, 0, 0]), (0.4, [0, 0, 0]), (0.48, [0, 1.0, 0]), (0.7, [0, 0.3, 0]), (1.4, [0, 0.3, 0]))}
    # les six bras : se replient (anticipation) puis se déploient d'un coup, dépassent et se posent
    spread = {'arm_fr': (36, 0.6), 'arm_fl': (36, 0.6), 'arm_mr': (0, 1.0), 'arm_ml': (0, 1.0), 'arm_br': (-16, 1.0), 'arm_bl': (-16, 1.0)}
    for i, name in enumerate(ARM_ORDER):
        (s, up), lag = spread[name], 0.012 * i     # les bras avant s'ouvrent sur les côtés (le visage reste dégagé)
        b[name] = {'rotation': keys(name, [(0, [0, 0, 0]), (0.32, [12, 0, 0]), (0.45 + lag, [-31 * up, s * 1.2, 0], 'easeOutQuad'),
                                           (0.62 + lag, [-23 * up, s, 0], 'easeInOutSine'), (0.85, [-27 * up, s, 0], 'easeInOutSine'),
                                           (1.4, [-26 * up, s, 0])])}
        b[name + '_mid'] = {'rotation': keys(name, [(0, [0, 0, 0]), (0.32, [18, 0, 0]), (0.47 + lag, [-14, 0, 0], 'easeOutQuad'),
                                                    (0.66 + lag, [0, 0, 0], 'easeInOutSine'), (0.9, [-5, 0, 0], 'easeInOutSine'),
                                                    (1.4, [-4, 0, 0])])}
        b[name + '_hand'] = {'rotation': keys(name, [(0, [0, 0, 0]), (0.32, [25, 0, 0]), (0.5 + lag, [-8, 0, 0], 'easeOutQuad'),
                                                     (0.7 + lag, [14, 0, 0], 'easeInOutSine'), (0.95, [8, 0, 0], 'easeInOutSine'),
                                                     (1.25, [10, 0, 0]), (1.3, [22, 0, 0]), (1.4, [10, 0, 0])])}
    return {'loop': 'hold_on_last_frame', 'animation_length': 1.4, 'bones': b}


def anim_lunge():
    b = {}
    b['cross'] = {
        'position': kf((0, [0, 0, 0]), (0.12, [0, 1.0, 2.0], 'easeOutQuad'), (0.3, [0, -3.0, -12], 'easeInQuad'),
                       (0.4, [0, -2.4, -13.5], 'easeOutQuad'), (0.5, [0, -2.6, -13])),
        'rotation': kf((0, [0, 0, 0]), (0.12, [-9, 0, 0], 'easeOutQuad'), (0.3, [36, 0, 0], 'easeInQuad'),
                       (0.4, [32, 0, -2], 'easeOutQuad'), (0.5, [34, 0, 0]))}
    b['velvet'] = {'rotation': kf((0, [0, 0, 0]), (0.12, [-5, 0, 0]), (0.3, [10, 0, 0]), (0.42, [-30, 0, 4], 'easeOutQuad'),
                                  (0.5, [-24, 0, 2]))}
    b['head'] = {'rotation': kf((0, [0, 0, 0]), (0.12, [8, 0, 0]), (0.3, [-28, 0, 6], 'easeInQuad'), (0.4, [-34, 0, 10]),
                                (0.5, [-31, 0, 8]))}
    b['mask_jaw'] = {'position': kf((0, [0, 0, 0]), (0.18, [0, 0, 0]), (0.3, [0, -3.4, 0]), (0.4, [0, -2.8, 0]), (0.5, [0, -3.1, 0])),
                     'rotation': kf((0, [0, 0, 0]), (0.18, [0, 0, 0]), (0.3, [16, 0, 0]), (0.5, [14, 0, 0]))}
    b['hat'] = {'rotation': kf((0, [0, 0, 0]), (0.12, [5, 0, 0]), (0.3, [-14, 0, -4]), (0.42, [-5, 0, -2]), (0.5, [-8, 0, -3]))}
    reach = {'arm_fr': ([-40, -14, 0], [-55, 0, 0], [-35, 0, 0]), 'arm_fl': ([-40, -14, 0], [-55, 0, 0], [-35, 0, 0]),
             'arm_mr': ([-25, -40, 0], [-40, 0, 0], [-25, 0, 0]), 'arm_ml': ([-25, -40, 0], [-40, 0, 0], [-25, 0, 0]),
             'arm_br': ([-5, -30, 0], [-20, 0, 0], [-10, 0, 0]), 'arm_bl': ([-5, -30, 0], [-20, 0, 0], [-10, 0, 0])}
    for name, (r, m, h) in reach.items():
        gather = [12, 0, 0]
        for seg, v, g in (('', r, gather), ('_mid', m, [14, 0, 0]), ('_hand', h, [20, 0, 0])):
            over = [v[0] * 1.12, v[1] * 1.05, 0]
            b[name + seg] = {'rotation': keys(name, [(0, [0, 0, 0]), (0.12, g, 'easeOutQuad'), (0.3, over, 'easeInQuad'),
                                                     (0.4, [v[0] * 0.92, v[1], 0], 'easeOutQuad'), (0.5, v)])}
    return {'loop': 'hold_on_last_frame', 'animation_length': 0.5, 'bones': b}


def anim_bow():
    b = {}
    b['cross'] = {
        'position': kf((0, [0, 0, 0]), (0.35, [0, 1.2, 0], 'easeOutSine'), (1.15, [0, 0.2, -2.0], 'easeInOutSine'),
                       (1.6, [0, 0.4, -1.8], 'easeInOutSine')),
        'rotation': kf((0, [0, 0, 0]), (0.35, [-6, 0, 0], 'easeOutSine'), (1.15, [42, 0, 0], 'easeInOutSine'),
                       (1.3, [45, 0, 1], 'easeOutSine'), (1.6, [41, 0, 0], 'easeInOutSine'))}
    b['velvet'] = {'rotation': kf((0, [0, 0, 0]), (0.35, [4, 0, 0]), (1.15, [-26, 0, 0], 'easeInOutSine'),
                                  (1.38, [-44, 0, 3], 'easeOutSine'), (1.6, [-38, 0, 0], 'easeInOutSine'))}
    b['head'] = {'rotation': kf((0, [0, 0, 0]), (0.35, [-10, 0, 0], 'easeOutSine'), (1.15, [34, 0, -4], 'easeInOutSine'),
                                (1.3, [30, 0, 2], 'easeOutSine'), (1.36, [24, 0, 11]), (1.42, [22, 0, 6]),
                                (1.6, [-2, 0, 8], 'easeInOutSine'))}
    b['mask_jaw'] = {'position': kf((0, [0, 0, 0]), (1.0, [0, 0, 0]), (1.25, [0, -1.6, 0], 'easeOutSine'), (1.6, [0, -1.4, 0]))}
    b['hat'] = {'rotation': kf((0, [0, 0, 0]), (0.35, [-3, 0, 0]), (1.15, [14, 0, -4], 'easeInOutSine'), (1.35, [18, 0, -6]),
                               (1.6, [15, 0, -5], 'easeInOutSine')),
                'position': kf((0, [0, 0, 0]), (1.15, [0, 0.4, -0.3]), (1.6, [0, 0.4, -0.3]))}
    # les deux bras de devant se croisent devant (l'un plus haut que l'autre), les autres font la révérence
    pose = {'arm_fr': ([-50, -62, 0], [-14, 0, 0], [6, 0, 0]), 'arm_fl': ([-38, -56, 0], [-20, 0, 0], [10, 0, 0]),
            'arm_mr': ([-26, 18, 0], [-12, 0, 0], [22, 0, 0]), 'arm_ml': ([-26, 18, 0], [-12, 0, 0], [22, 0, 0]),
            'arm_br': ([-20, 10, 0], [-10, 0, 0], [18, 0, 0]), 'arm_bl': ([-20, 10, 0], [-10, 0, 0], [18, 0, 0])}
    for name, segs in pose.items():
        for seg, v in zip(SEGS, segs):
            b[name + seg] = {'rotation': keys(name, [(0, [0, 0, 0]), (0.35, [v[0] * 0.2, -v[1] * 0.1, 0], 'easeOutSine'),
                                                     (1.15, [v[0] * 1.08, v[1] * 1.04, 0], 'easeInOutSine'),
                                                     (1.35, [v[0] * 0.96, v[1], 0], 'easeOutSine'), (1.6, v, 'easeInOutSine')])}
    return {'loop': 'hold_on_last_frame', 'animation_length': 1.6, 'bones': b}


def animations():
    return {f'animation.{NAME}.idle': anim_idle(), f'animation.{NAME}.pull': anim_pull(),
            f'animation.{NAME}.reveal': anim_reveal(), f'animation.{NAME}.lunge': anim_lunge(),
            f'animation.{NAME}.bow': anim_bow()}


def check(anims):
    """Contrôles : nombre de cubes, zones UV disjointes et dans la texture, noms imposés présents."""
    used = set()
    for p in PARTS:
        for (x, y, w, h) in regions(p).values():
            for yy in range(y, y + h):
                for xx in range(x, x + w):
                    assert 0 <= xx < TW and 0 <= yy < TH, p['tag']
                    assert (xx, yy) not in used, ('UV chevauchée', p['tag'])
                    used.add((xx, yy))
    names = {b['name'] for b in BONES}
    need = ['root', 'cross', 'head', 'mask_jaw', 'hat', 'velvet', 'string_r', 'string_l', 'string_up']
    need += [a + s for a in ARMS for s in ('', '_mid', '_hand')]
    for n in need:
        assert n in names, n
    for a in anims.values():
        for bn in a['bones']:
            assert bn in names, bn
    assert 30 <= len(PARTS) <= 90, len(PARTS)
    print(f'{len(PARTS)} cubes, {len(BONES)} os, {len(used)} texels UV utilisés sur {TW * TH}')


if __name__ == '__main__':
    build()
    pack()
    anims = animations()
    check(anims)
    write(NAME, geo_json(), anims)
    tex, glow = paint()
    tex.save(texture_path(NAME))
    glow.save(texture_path(NAME + '_glow'))
    print('marionnettiste OK')
