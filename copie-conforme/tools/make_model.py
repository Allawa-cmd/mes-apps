"""Génère le modèle GeckoLib de la vraie forme de l'Imitateur (géométrie + animations).

La géométrie reprend la disposition d'une skin de joueur (64x64) : chaque face est
étirée sur des membres trop longs. Avec la skin d'un joueur copié, on obtient
« ton pote, mais étiré ». Le fichier .geo.json s'ouvre aussi dans Blockbench.

Usage : python tools/make_model.py
"""
import json
import os

HERE = os.path.dirname(os.path.abspath(__file__))
ASSETS = os.path.join(HERE, '..', 'src', 'main', 'resources', 'assets', 'copieconforme')


def faces(u, v, w, h, d, y0=0, y1=None):
    """UV par face (convention « box UV » Blockbench) d'une boîte de skin, limitée aux rangées y0..y1."""
    if y1 is None:
        y1 = h
    rows = y1 - y0
    return {
        'north': {'uv': [u + d, v + d + y0], 'uv_size': [w, rows]},
        'east': {'uv': [u, v + d + y0], 'uv_size': [d, rows]},
        'south': {'uv': [u + d + w + d, v + d + y0], 'uv_size': [w, rows]},
        'west': {'uv': [u + d + w, v + d + y0], 'uv_size': [d, rows]},
        'up': {'uv': [u + d + w, v + d], 'uv_size': [-w, -d]},
        'down': {'uv': [u + d + w + w, v], 'uv_size': [-w, d]},
    }


def region(u, v, w, h):
    """Toutes les faces sur le même rectangle de texture (zones libres d'une skin : gueule, dents, griffes)."""
    return {face: {'uv': [u, v], 'uv_size': [w, h]} for face in ('north', 'east', 'south', 'west', 'up', 'down')}


# Zones de la texture 64x64 inutilisées par les skins de joueur : transparentes sur une skin,
# peintes par la couche de corruption (et par la peau grise par défaut).
PALATE_UV = (56, 16, 8, 8)      # palais strié (dessous du crâne)
TEETH_UP_UV = (56, 24, 8, 2)
TEETH_DOWN_UV = (56, 26, 8, 2)
CLAWS_UV = (56, 28, 4, 4)
THROAT_UV = (56, 32, 8, 8)      # fond de gorge (sombre au centre)
WALL_UV = (56, 40, 8, 8)        # joues vues de l'intérieur (chair)
FLOOR_UV = (24, 0, 8, 8)        # langue / plancher de la gueule
INNER_TEETH_UV = (32, 0, 8, 2)  # deuxième rangée de dents, plus au fond
DROOL_UV = (32, 2, 2, 6)        # filets de bave
MOUTH_UV = PALATE_UV


def cavity(origin, size):
    """Gueule creuse : pas de face avant (on voit dedans), murs de chair, fond de gorge sombre."""
    return {'origin': origin, 'size': size, 'uv': {
        'south': {'uv': [THROAT_UV[0], THROAT_UV[1]], 'uv_size': [THROAT_UV[2], THROAT_UV[3]]},
        'east': {'uv': [WALL_UV[0], WALL_UV[1]], 'uv_size': [WALL_UV[2], WALL_UV[3]]},
        'west': {'uv': [WALL_UV[0], WALL_UV[1]], 'uv_size': [WALL_UV[2], WALL_UV[3]]},
        'up': {'uv': [PALATE_UV[0], PALATE_UV[1]], 'uv_size': [PALATE_UV[2], PALATE_UV[3]]},
        'down': {'uv': [THROAT_UV[0], THROAT_UV[1]], 'uv_size': [THROAT_UV[2], THROAT_UV[3]]},
    }}


def with_face(uv, face, rect):
    """Remplace une face par un rectangle de texture (ex. dessous du crâne = palais)."""
    uv = dict(uv)
    uv[face] = {'uv': [rect[0], rect[1]], 'uv_size': [rect[2], rect[3]]}
    return uv


def without_face(uv, face):
    """Retire une face (la couche extérieure n'a rien à faire à l'intérieur de la gueule)."""
    uv = dict(uv)
    uv.pop(face, None)
    return uv


def cube(origin, size, uv, inflate=0.0):
    c = {'origin': origin, 'size': size, 'uv': uv}
    if inflate:
        c['inflate'] = inflate
    return c


def limb_pair(name, parent, pivot_x, x0, top, seg, base_uv, over_uv, child, grandchild=None, w=2, d=2):
    """Deux segments (haut/bas) d'un membre fin, avec la couche extérieure de la skin par-dessus."""
    bu, bv = base_uv
    ou, ov = over_uv
    z0 = -d / 2
    upper = {
        'name': name, 'parent': parent, 'pivot': [pivot_x, top, 0],
        'cubes': [
            cube([x0, top - seg, z0], [w, seg, d], faces(bu, bv, 4, 12, 4, 0, 6)),
            cube([x0, top - seg, z0], [w, seg, d], faces(ou, ov, 4, 12, 4, 0, 6), 0.25),
        ],
    }
    lower = {
        'name': child, 'parent': name, 'pivot': [pivot_x, top - seg, 0],
        'cubes': [
            cube([x0, top - 2 * seg, z0], [w, seg, d], faces(bu, bv, 4, 12, 4, 6, 12)),
            cube([x0, top - 2 * seg, z0], [w, seg, d], faces(ou, ov, 4, 12, 4, 6, 12), 0.25),
        ],
    }
    bones = [upper, lower]
    if grandchild:
        wrist = top - 2 * seg
        claws = [cube([x0 + 0.05 + i * 0.68, wrist - 8, -0.3], [0.55, 5, 0.6], region(*CLAWS_UV)) for i in range(3)]
        bones.append({
            'name': grandchild, 'parent': child, 'pivot': [pivot_x, wrist, 0],
            'cubes': [cube([x0, wrist - 3, -0.75], [w, 3, 1.5], faces(bu, bv, 4, 12, 4, 10, 12))] + claws,
        })
    return bones


def geometry():
    # Silhouette : jambes de 22 px, buste de 14, cou de 5, tête de 8 (≈ 3 blocs), membres de 2 px, bras écartés du corps.
    bones = [
        {'name': 'root', 'pivot': [0, 0, 0]},
        {'name': 'hips', 'parent': 'root', 'pivot': [0, 22, 0]},
        {'name': 'torso_lower', 'parent': 'hips', 'pivot': [0, 22, 0], 'cubes': [
            cube([-3, 22, -1.5], [6, 7, 3], faces(16, 16, 8, 12, 4, 6, 12)),
            cube([-3, 22, -1.5], [6, 7, 3], faces(16, 32, 8, 12, 4, 6, 12), 0.25),
        ]},
        {'name': 'torso_upper', 'parent': 'torso_lower', 'pivot': [0, 29, 0], 'cubes': [
            cube([-3, 29, -1.5], [6, 7, 3], faces(16, 16, 8, 12, 4, 0, 6)),
            cube([-3, 29, -1.5], [6, 7, 3], faces(16, 32, 8, 12, 4, 0, 6), 0.25),
        ]},
        # Cou court : il s'arrête sous la gueule (qui est creuse), on ne le voit jamais dedans.
        {'name': 'neck', 'parent': 'torso_upper', 'pivot': [0, 36, 0], 'cubes': [
            cube([-1, 36, -1], [2, 2.3, 2], faces(0, 0, 8, 8, 8, 6, 8)),
        ]},
        # Crâne (palais strié dessous) + gueule CREUSE : ouverte devant, joues de chair, gorge qui s'enfonce,
        # deux rangées de dents (devant et au fond) et des filets de bave qui pendent quand elle s'ouvre.
        {'name': 'head', 'parent': 'neck', 'pivot': [0, 41, 0], 'cubes': [
            cube([-3.5, 43, -3.5], [7, 6, 7], with_face(faces(0, 0, 8, 8, 8, 0, 5), 'down', PALATE_UV)),
            cube([-3.5, 43, -3.5], [7, 6, 7], without_face(faces(32, 0, 8, 8, 8, 0, 5), 'down'), 0.5),
            cavity([-2.5, 38.4, -3.1], [5, 5.4, 5.4]),
            cube([-2.6, 42.2, -3.25], [5.2, 0.9, 0.35], region(*TEETH_UP_UV)),
            cube([-2.1, 42.3, -1.7], [4.2, 0.7, 0.3], region(*INNER_TEETH_UV)),
            cube([-1.7, 40.5, -2.7], [0.25, 2.5, 0.25], region(*DROOL_UV)),
            cube([1.1, 41.1, -2.2], [0.25, 1.9, 0.25], region(*DROOL_UV)),
        ]},
        # Longue mâchoire (bas du visage étiré, langue dessus) qui se décroche autour d'une charnière arrière.
        {'name': 'jaw', 'parent': 'head', 'pivot': [0, 43, 2.6], 'cubes': [
            cube([-3, 38, -3.35], [6, 5, 6], with_face(faces(0, 0, 8, 8, 8, 5, 8), 'up', FLOOR_UV)),
            cube([-3, 38, -3.35], [6, 5, 6], without_face(faces(32, 0, 8, 8, 8, 5, 8), 'up'), 0.45),
            cube([-2.6, 42.5, -3.2], [5.2, 0.9, 0.35], region(*TEETH_DOWN_UV)),
            cube([-2.1, 42.6, -1.6], [4.2, 0.6, 0.3], region(*INNER_TEETH_UV)),
        ]},
    ]
    bones += limb_pair('right_arm', 'torso_upper', -5, -6, 35, 13, (40, 16), (40, 32), 'right_forearm', 'right_hand')
    bones += limb_pair('left_arm', 'torso_upper', 5, 4, 35, 13, (32, 48), (48, 48), 'left_forearm', 'left_hand')
    bones += limb_pair('right_leg', 'hips', -1.5, -2.5, 22, 11, (0, 16), (0, 32), 'right_shin')
    bones += limb_pair('left_leg', 'hips', 1.5, 0.5, 22, 11, (16, 48), (0, 48), 'left_shin')
    return {
        'format_version': '1.12.0',
        'minecraft:geometry': [{
            'description': {
                'identifier': 'geometry.imitator',
                'texture_width': 64, 'texture_height': 64,
                'visible_bounds_width': 4, 'visible_bounds_height': 5, 'visible_bounds_offset': [0, 2, 0],
            },
            'bones': bones,
        }],
    }


def kf(points):
    """{temps: [x, y, z]} -> clés au format Bedrock."""
    return {f'{t:.2f}'.rstrip('0').rstrip('.') if t else '0.0': v for t, v in points}


def legs(amp, knee, length, phase_shift=True):
    half = length / 2
    q = length / 4
    return {
        'right_leg': {'rotation': kf([(0, [amp, 0, 0]), (half, [-amp, 0, 0]), (length, [amp, 0, 0])])},
        'left_leg': {'rotation': kf([(0, [-amp, 0, 0]), (half, [amp, 0, 0]), (length, [-amp, 0, 0])])},
        'right_shin': {'rotation': kf([(0, [5, 0, 0]), (q, [knee, 0, 0]), (half, [5, 0, 0]), (half + q, [knee * 0.3, 0, 0]), (length, [5, 0, 0])])},
        'left_shin': {'rotation': kf([(0, [5, 0, 0]), (q, [knee * 0.3, 0, 0]), (half, [5, 0, 0]), (half + q, [knee, 0, 0]), (length, [5, 0, 0])])},
    }


def animations():
    anims = {}

    idle = {
        'torso_upper': {'rotation': kf([(0, [4, 0, 0]), (1.6, [7, 0, 0]), (3.2, [4, 0, 0])])},
        'head': {'rotation': kf([(0, [0, 0, 0]), (1.8, [0, 0, 0]), (1.9, [0, 0, 24]), (2.05, [0, 0, -6]), (2.2, [0, 0, 0]), (3.2, [0, 0, 0])])},
        'right_arm': {'rotation': kf([(0, [0, 0, 3]), (1.6, [3, 0, 5]), (3.2, [0, 0, 3])])},
        'left_arm': {'rotation': kf([(0, [0, 0, -3]), (1.6, [3, 0, -5]), (3.2, [0, 0, -3])])},
        'right_forearm': {'rotation': kf([(0, [-8, 0, 0]), (1.6, [-12, 0, 0]), (3.2, [-8, 0, 0])])},
        'left_forearm': {'rotation': kf([(0, [-8, 0, 0]), (1.6, [-12, 0, 0]), (3.2, [-8, 0, 0])])},
        'right_hand': {'rotation': kf([(0, [0, 0, 0]), (2.5, [0, 0, 0]), (2.55, [-35, 0, 0]), (2.7, [0, 0, 0]), (3.2, [0, 0, 0])])},
        'left_hand': {'rotation': kf([(0, [0, 0, 0]), (0.9, [0, 0, 0]), (0.95, [-30, 0, 0]), (1.1, [0, 0, 0]), (3.2, [0, 0, 0])])},
    }
    anims['animation.imitator.idle'] = {'loop': True, 'animation_length': 3.2, 'bones': idle}

    walk = legs(26, 38, 1.4)
    walk.update({
        'hips': {'position': kf([(0, [0, 0, 0]), (0.35, [0, -0.6, 0]), (0.7, [0, 0, 0]), (1.05, [0, -0.6, 0]), (1.4, [0, 0, 0])])},
        'torso_upper': {'rotation': kf([(0, [8, 0, 0]), (0.7, [10, 0, 0]), (1.4, [8, 0, 0])])},
        'right_arm': {'rotation': kf([(0, [-12, 0, 3]), (0.7, [12, 0, 3]), (1.4, [-12, 0, 3])])},
        'left_arm': {'rotation': kf([(0, [12, 0, -3]), (0.7, [-12, 0, -3]), (1.4, [12, 0, -3])])},
        'right_forearm': {'rotation': kf([(0, [-6, 0, 0]), (0.9, [-22, 0, 0]), (1.4, [-6, 0, 0])])},
        'left_forearm': {'rotation': kf([(0, [-22, 0, 0]), (0.2, [-6, 0, 0]), (1.4, [-22, 0, 0])])},
        'head': {'rotation': kf([(0, [-4, 0, 0]), (0.7, [-6, 0, 0]), (1.4, [-4, 0, 0])])},
    })
    anims['animation.imitator.walk'] = {'loop': True, 'animation_length': 1.4, 'bones': walk}

    run = legs(52, 85, 0.6)
    run.update({
        'torso_lower': {'rotation': kf([(0, [18, 0, 0]), (0.3, [22, 0, 0]), (0.6, [18, 0, 0])])},
        'torso_upper': {'rotation': kf([(0, [16, 0, -4]), (0.3, [16, 0, 4]), (0.6, [16, 0, -4])])},
        'head': {'rotation': kf([(0, [-28, 0, 0]), (0.3, [-24, 0, 6]), (0.6, [-28, 0, 0])])},
        'right_arm': {'rotation': kf([(0, [-75, 0, 8]), (0.3, [-20, 0, 8]), (0.6, [-75, 0, 8])])},
        'left_arm': {'rotation': kf([(0, [-20, 0, -8]), (0.3, [-75, 0, -8]), (0.6, [-20, 0, -8])])},
        'right_forearm': {'rotation': kf([(0, [-30, 0, 0]), (0.3, [-10, 0, 0]), (0.6, [-30, 0, 0])])},
        'left_forearm': {'rotation': kf([(0, [-10, 0, 0]), (0.3, [-30, 0, 0]), (0.6, [-10, 0, 0])])},
        'hips': {'position': kf([(0, [0, -1, 0]), (0.15, [0, 0, 0]), (0.3, [0, -1, 0]), (0.45, [0, 0, 0]), (0.6, [0, -1, 0])])},
    })
    anims['animation.imitator.run'] = {'loop': True, 'animation_length': 0.6, 'bones': run}

    hunch = {
        'hips': {'position': kf([(0, [0, -8, 0]), (0.35, [0, -7, 0]), (0.7, [0, -8, 0])])},
        'torso_lower': {'rotation': kf([(0, [52, 0, 0]), (0.35, [56, 0, 0]), (0.7, [52, 0, 0])])},
        'torso_upper': {'rotation': kf([(0, [30, 0, -5]), (0.35, [30, 0, 5]), (0.7, [30, 0, -5])])},
        'neck': {'rotation': kf([(0, [-40, 0, 0]), (0.7, [-40, 0, 0])])},
        'head': {'rotation': kf([(0, [-42, 0, 0]), (0.35, [-38, 0, 10]), (0.7, [-42, 0, 0])])},
        'right_leg': {'rotation': kf([(0, [-25, 0, 0]), (0.35, [-75, 0, 0]), (0.7, [-25, 0, 0])])},
        'left_leg': {'rotation': kf([(0, [-75, 0, 0]), (0.35, [-25, 0, 0]), (0.7, [-75, 0, 0])])},
        'right_shin': {'rotation': kf([(0, [85, 0, 0]), (0.35, [40, 0, 0]), (0.7, [85, 0, 0])])},
        'left_shin': {'rotation': kf([(0, [40, 0, 0]), (0.35, [85, 0, 0]), (0.7, [40, 0, 0])])},
        'right_arm': {'rotation': kf([(0, [-40, 0, 6]), (0.35, [-100, 0, 6]), (0.7, [-40, 0, 6])])},
        'left_arm': {'rotation': kf([(0, [-100, 0, -6]), (0.35, [-40, 0, -6]), (0.7, [-100, 0, -6])])},
        'right_forearm': {'rotation': kf([(0, [-15, 0, 0]), (0.7, [-15, 0, 0])])},
        'left_forearm': {'rotation': kf([(0, [-15, 0, 0]), (0.7, [-15, 0, 0])])},
    }
    anims['animation.imitator.hunch'] = {'loop': True, 'animation_length': 0.7, 'bones': hunch}

    stare = {
        'torso_upper': {'rotation': kf([(0, [5, 0, 0]), (4, [5, 0, 0])])},
        'head': {'rotation': kf([(0, [0, 0, 0]), (1.5, [0, 0, 0]), (2.6, [0, 0, 42]), (3.2, [0, 0, 42]), (3.28, [0, 0, -4]), (3.4, [0, 0, 0]), (4, [0, 0, 0])])},
        'right_hand': {'rotation': kf([(0, [0, 0, 0]), (0.8, [0, 0, 0]), (0.85, [-40, 0, 0]), (1.0, [0, 0, 0]), (4, [0, 0, 0])])},
        'left_hand': {'rotation': kf([(0, [0, 0, 0]), (3.5, [0, 0, 0]), (3.55, [-40, 0, 0]), (3.7, [0, 0, 0]), (4, [0, 0, 0])])},
        'right_arm': {'rotation': kf([(0, [0, 0, 2]), (4, [0, 0, 2])])},
        'left_arm': {'rotation': kf([(0, [0, 0, -2]), (4, [0, 0, -2])])},
    }
    anims['animation.imitator.stare'] = {'loop': True, 'animation_length': 4.0, 'bones': stare}

    # Révélation : part de la taille d'un joueur (60 %) et s'étire jusqu'à 3 blocs, le dos qui craque en arrière,
    # la tête qui se tord, les bras qui tressautent près du corps (plus de bras en bâton à l'horizontale).
    reveal = {
        'root': {'scale': kf([(0, [1.12, 0.62, 1.12]), (0.12, [1.1, 0.7, 1.1]), (0.3, [1.04, 0.86, 1.04]), (0.5, [0.97, 1.05, 0.97]), (0.68, [1.0, 0.98, 1.0]), (1.0, [1, 1, 1])])},
        'torso_upper': {'rotation': kf([(0, [0, 0, 0]), (0.15, [-22, 0, 0]), (0.3, [-8, 0, 6]), (0.45, [18, 0, -4]), (0.7, [8, 0, 0]), (1.0, [6, 0, 0])])},
        'neck': {'rotation': kf([(0, [0, 0, 0]), (0.2, [-15, 0, 0]), (0.5, [10, 0, 0]), (1.0, [0, 0, 0])])},
        'head': {'rotation': kf([(0, [0, 0, 0]), (0.12, [-35, 0, 0]), (0.26, [-35, 0, 25]), (0.4, [20, 0, -15]), (0.55, [10, 20, 28]), (0.75, [5, 0, 10]), (1.0, [0, 0, 0])])},
        'right_arm': {'rotation': kf([(0, [0, 0, 0]), (0.15, [-10, 0, 7]), (0.3, [6, 0, 3]), (0.45, [-7, 0, 6]), (0.7, [0, 0, 4]), (1.0, [0, 0, 3])])},
        'left_arm': {'rotation': kf([(0, [0, 0, 0]), (0.18, [-9, 0, -7]), (0.33, [6, 0, -3]), (0.48, [-7, 0, -6]), (0.7, [0, 0, -4]), (1.0, [0, 0, -3])])},
        'right_forearm': {'rotation': kf([(0, [0, 0, 0]), (0.15, [-22, 0, 0]), (0.3, [-6, 0, 0]), (0.5, [-18, 0, 0]), (1.0, [-8, 0, 0])])},
        'left_forearm': {'rotation': kf([(0, [0, 0, 0]), (0.18, [-20, 0, 0]), (0.34, [-7, 0, 0]), (0.52, [-16, 0, 0]), (1.0, [-8, 0, 0])])},
        'right_hand': {'rotation': kf([(0, [0, 0, 0]), (0.2, [-45, 0, 0]), (0.35, [10, 0, 0]), (0.5, [-30, 0, 0]), (1.0, [0, 0, 0])])},
        'left_hand': {'rotation': kf([(0, [0, 0, 0]), (0.22, [-40, 0, 0]), (0.38, [8, 0, 0]), (0.52, [-28, 0, 0]), (1.0, [0, 0, 0])])},
    }
    anims['animation.imitator.reveal'] = {'loop': False, 'animation_length': 1.0, 'bones': reveal}

    attack = {
        'right_arm': {'rotation': kf([(0, [0, 0, 0]), (0.1, [-150, 0, 10]), (0.25, [-100, 0, 10]), (0.5, [0, 0, 3])])},
        'left_arm': {'rotation': kf([(0, [0, 0, 0]), (0.1, [-150, 0, -10]), (0.25, [-100, 0, -10]), (0.5, [0, 0, -3])])},
        'right_forearm': {'rotation': kf([(0, [0, 0, 0]), (0.1, [-20, 0, 0]), (0.5, [-8, 0, 0])])},
        'left_forearm': {'rotation': kf([(0, [0, 0, 0]), (0.1, [-20, 0, 0]), (0.5, [-8, 0, 0])])},
        'torso_lower': {'rotation': kf([(0, [0, 0, 0]), (0.1, [30, 0, 0]), (0.5, [0, 0, 0])])},
        'head': {'rotation': kf([(0, [0, 0, 0]), (0.1, [-30, 0, 0]), (0.5, [0, 0, 0])])},
    }
    anims['animation.imitator.attack'] = {'loop': False, 'animation_length': 0.5, 'bones': attack}

    # Fuite : il détale courbé, à toute vitesse, les longs bras traînant derrière lui (plus de bras en l'air).
    flee = legs(48, 75, 0.5)
    flee.update({
        'hips': {'position': kf([(0, [0, -2, 0]), (0.125, [0, -1, 0]), (0.25, [0, -2, 0]), (0.375, [0, -1, 0]), (0.5, [0, -2, 0])])},
        'torso_lower': {'rotation': kf([(0, [16, 0, 0]), (0.25, [19, 0, 0]), (0.5, [16, 0, 0])])},
        'torso_upper': {'rotation': kf([(0, [12, 0, -6]), (0.25, [12, 0, 6]), (0.5, [12, 0, -6])])},
        'head': {'rotation': kf([(0, [-20, 0, 0]), (0.25, [-16, 0, 8]), (0.5, [-20, 0, 0])])},
        'right_arm': {'rotation': kf([(0, [22, 0, 10]), (0.25, [38, 0, 13]), (0.5, [22, 0, 10])])},
        'left_arm': {'rotation': kf([(0, [38, 0, -13]), (0.25, [22, 0, -10]), (0.5, [38, 0, -13])])},
        'right_forearm': {'rotation': kf([(0, [-8, 0, 0]), (0.25, [-28, 0, 0]), (0.5, [-8, 0, 0])])},
        'left_forearm': {'rotation': kf([(0, [-28, 0, 0]), (0.25, [-8, 0, 0]), (0.5, [-28, 0, 0])])},
    })
    anims['animation.imitator.flee'] = {'loop': True, 'animation_length': 0.5, 'bones': flee}

    # La prise : il te tient à bout de bras devant son visage, la tête qui penche, pendant que la mâchoire
    # se décroche lentement, de plus en plus grand (la pose finale est tenue).
    grab = {
        'torso_lower': {'rotation': kf([(0, [0, 0, 0]), (0.3, [8, 0, 0]), (2.5, [10, 0, 0])])},
        'torso_upper': {'rotation': kf([(0, [0, 0, 0]), (0.3, [12, 0, 0]), (1.4, [16, 0, -3]), (2.5, [18, 0, 3])])},
        'neck': {'rotation': kf([(0, [0, 0, 0]), (0.6, [-8, 0, 0]), (2.5, [-14, 0, 0])])},
        'head': {'rotation': kf([(0, [0, 0, 0]), (0.5, [-10, 0, 6]), (1.2, [-14, 0, 14]), (1.9, [-18, 4, 22]), (2.2, [-16, -2, 18]), (2.5, [-20, 0, 24])])},
        'right_arm': {'rotation': kf([(0, [0, 0, 3]), (0.25, [-88, 0, 12]), (2.5, [-92, 0, 10])])},
        'left_arm': {'rotation': kf([(0, [0, 0, -3]), (0.25, [-88, 0, -12]), (2.5, [-92, 0, -10])])},
        'right_forearm': {'rotation': kf([(0, [0, 0, 0]), (0.25, [-28, 0, 0]), (2.5, [-32, 0, 0])])},
        'left_forearm': {'rotation': kf([(0, [0, 0, 0]), (0.25, [-28, 0, 0]), (2.5, [-32, 0, 0])])},
        'right_hand': {'rotation': kf([(0, [0, 0, 0]), (0.3, [-55, 0, 0]), (2.5, [-60, 0, 0])])},
        'left_hand': {'rotation': kf([(0, [0, 0, 0]), (0.3, [-55, 0, 0]), (2.5, [-60, 0, 0])])},
    }
    anims['animation.imitator.grab'] = {'loop': 'hold_on_last_frame', 'animation_length': 2.5, 'bones': grab}

    # La mâchoire : fermée au repos (avec un tic), s'ouvre lentement quand il fixe, claque à la révélation,
    # reste béante quand il court.
    jaw = {
        'animation.imitator.idle': kf([(0, [0, 0, 0]), (2.4, [0, 0, 0]), (2.5, [12, 0, 0]), (2.62, [2, 0, 0]), (3.2, [0, 0, 0])]),
        'animation.imitator.walk': kf([(0, [4, 0, 0]), (0.7, [9, 0, 0]), (1.4, [4, 0, 0])]),
        'animation.imitator.run': kf([(0, [40, 0, 0]), (0.15, [58, 0, 0]), (0.3, [40, 0, 0]), (0.45, [58, 0, 0]), (0.6, [40, 0, 0])]),
        'animation.imitator.hunch': kf([(0, [48, 0, 0]), (0.35, [62, 0, 0]), (0.7, [48, 0, 0])]),
        'animation.imitator.stare': kf([(0, [0, 0, 0]), (1.0, [0, 0, 0]), (2.6, [40, 0, 0]), (3.2, [44, 0, 0]), (3.26, [0, 0, 0]), (4.0, [0, 0, 0])]),
        'animation.imitator.reveal': kf([(0, [0, 0, 0]), (0.18, [70, 0, 0]), (0.32, [50, 0, 0]), (0.48, [75, 0, 0]), (1.0, [55, 0, 0])]),
        'animation.imitator.attack': kf([(0, [35, 0, 0]), (0.1, [80, 0, 0]), (0.5, [45, 0, 0])]),
        'animation.imitator.flee': kf([(0, [55, 0, 0]), (0.25, [66, 0, 0]), (0.5, [55, 0, 0])]),
        'animation.imitator.grab': kf([(0, [0, 0, 0]), (0.4, [6, 0, 0]), (0.9, [22, 0, 0]), (1.0, [18, 0, 0]), (1.5, [48, 0, 0]),
                                       (1.6, [44, 0, 0]), (2.0, [80, 0, 0]), (2.1, [76, 0, 0]), (2.5, [92, 0, 0])]),
    }
    for name, frames in jaw.items():
        anims[name]['bones']['jaw'] = {'rotation': frames}

    return {'format_version': '1.8.0', 'animations': anims}


def write(rel, data):
    path = os.path.join(ASSETS, rel)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, 'w', encoding='utf-8') as f:
        json.dump(data, f, indent=1)


if __name__ == '__main__':
    write(os.path.join('geo', 'entity', 'imitator.geo.json'), geometry())
    write(os.path.join('animations', 'entity', 'imitator.animation.json'), animations())
    print('model OK')
