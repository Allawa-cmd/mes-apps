"""Génère le modèle GeckoLib du Grand Mince : une silhouette noire de près de six blocs, membres interminables,
visage pâle sans bouche. Texture 64x128 (peinte par make_textures.py). Le .geo.json s'ouvre dans Blockbench.

Usage : python tools/make_tall.py
"""
import json
import os

HERE = os.path.dirname(os.path.abspath(__file__))
ASSETS = os.path.join(HERE, '..', 'src', 'main', 'resources', 'assets', 'copieconforme')


def faces(u, v, w, h, d):
    """UV « box » Blockbench d'une boîte w x h x d posée en (u, v) sur la texture."""
    return {
        'north': {'uv': [u + d, v + d], 'uv_size': [w, h]},
        'east': {'uv': [u, v + d], 'uv_size': [d, h]},
        'south': {'uv': [u + d + w + d, v + d], 'uv_size': [w, h]},
        'west': {'uv': [u + d + w, v + d], 'uv_size': [d, h]},
        'up': {'uv': [u + d + w, v + d], 'uv_size': [-w, -d]},
        'down': {'uv': [u + d + w + w, v], 'uv_size': [-w, d]},
    }


def cube(origin, size, uv):
    return {'origin': origin, 'size': size, 'uv': uv}


# Emplacements sur la texture 64x128 (même convention que make_textures.tall()).
TORSO = (0, 0, 6, 30, 3)
HEAD = (20, 0, 6, 8, 6)
NECK = (46, 0, 2, 4, 2)
LIMB = (2, 23, 2)            # bras et jambes : 2 x 23 x 2 par segment
ARM_UV = [(0, 34), (8, 34), (16, 34), (24, 34)]     # bras droit, avant-bras droit, bras gauche, avant-bras gauche
LEG_UV = [(0, 62), (8, 62), (16, 62), (24, 62)]     # cuisse droite, tibia droit, cuisse gauche, tibia gauche
FINGER_UV = (32, 34)


def limb(u, v):
    return faces(u, v, *LIMB)


def finger(x, top):
    return cube([x, top - 8, -0.3], [0.6, 8, 0.6], faces(FINGER_UV[0], FINGER_UV[1], 1, 8, 1))


def geometry():
    bones = [
        {'name': 'root', 'pivot': [0, 0, 0]},
        {'name': 'right_leg', 'parent': 'root', 'pivot': [-1.6, 47, 0], 'cubes': [cube([-2.6, 24, -1], [2, 23, 2], limb(*LEG_UV[0]))]},
        {'name': 'right_shin', 'parent': 'right_leg', 'pivot': [-1.6, 24, 0], 'cubes': [cube([-2.6, 1, -1], [2, 23, 2], limb(*LEG_UV[1]))]},
        {'name': 'left_leg', 'parent': 'root', 'pivot': [1.6, 47, 0], 'cubes': [cube([0.6, 24, -1], [2, 23, 2], limb(*LEG_UV[2]))]},
        {'name': 'left_shin', 'parent': 'left_leg', 'pivot': [1.6, 24, 0], 'cubes': [cube([0.6, 1, -1], [2, 23, 2], limb(*LEG_UV[3]))]},
        {'name': 'body', 'parent': 'root', 'pivot': [0, 47, 0], 'cubes': [cube([-3, 47, -1.5], [6, 30, 3], faces(*TORSO))]},
        {'name': 'neck', 'parent': 'body', 'pivot': [0, 77, 0], 'cubes': [cube([-1, 77, -1], [2, 4, 2], faces(*NECK))]},
        {'name': 'head', 'parent': 'neck', 'pivot': [0, 81, 0], 'cubes': [cube([-3, 81, -3], [6, 8, 6], faces(*HEAD))]},
        {'name': 'right_arm', 'parent': 'body', 'pivot': [-4, 76, 0], 'cubes': [cube([-5, 53, -1], [2, 23, 2], limb(*ARM_UV[0]))]},
        {'name': 'right_forearm', 'parent': 'right_arm', 'pivot': [-4, 53, 0], 'cubes': [cube([-5, 30, -1], [2, 23, 2], limb(*ARM_UV[1]))]},
        {'name': 'right_hand', 'parent': 'right_forearm', 'pivot': [-4, 30, 0], 'cubes': [finger(-5.0, 30), finger(-4.3, 30), finger(-3.6, 30)]},
        {'name': 'left_arm', 'parent': 'body', 'pivot': [4, 76, 0], 'cubes': [cube([3, 53, -1], [2, 23, 2], limb(*ARM_UV[2]))]},
        {'name': 'left_forearm', 'parent': 'left_arm', 'pivot': [4, 53, 0], 'cubes': [cube([3, 30, -1], [2, 23, 2], limb(*ARM_UV[3]))]},
        {'name': 'left_hand', 'parent': 'left_forearm', 'pivot': [4, 30, 0], 'cubes': [finger(3.0, 30), finger(3.7, 30), finger(4.4, 30)]},
    ]
    return {
        'format_version': '1.12.0',
        'minecraft:geometry': [{
            'description': {
                'identifier': 'geometry.tall',
                'texture_width': 64, 'texture_height': 128,
                'visible_bounds_width': 3, 'visible_bounds_height': 7, 'visible_bounds_offset': [0, 3, 0],
            },
            'bones': bones,
        }],
    }


def kf(points):
    return {f'{t:.2f}'.rstrip('0').rstrip('.') if t else '0.0': v for t, v in points}


def animations():
    anims = {}
    # Immobile, il oscille à peine ; la tête penche lentement, puis se redresse d'un coup.
    anims['animation.tall.idle'] = {'loop': True, 'animation_length': 6.0, 'bones': {
        'body': {'rotation': kf([(0, [0, 0, -1.5]), (3.0, [0, 0, 1.5]), (6.0, [0, 0, -1.5])])},
        'head': {'rotation': kf([(0, [0, 0, 0]), (2.0, [0, 0, 0]), (4.4, [0, 0, 18]), (4.6, [0, 0, -3]), (4.8, [0, 0, 0]), (6.0, [0, 0, 0])])},
        'right_arm': {'rotation': kf([(0, [0, 0, 2]), (3.0, [2, 0, 3]), (6.0, [0, 0, 2])])},
        'left_arm': {'rotation': kf([(0, [0, 0, -2]), (3.0, [2, 0, -3]), (6.0, [0, 0, -2])])},
        'right_hand': {'rotation': kf([(0, [0, 0, 0]), (1.0, [0, 0, 0]), (1.05, [-25, 0, 0]), (1.2, [0, 0, 0]), (6.0, [0, 0, 0])])},
    }}
    # Accroupi contre la fenêtre : les jambes se replient, le buste se penche, le visage reste droit (il regarde dedans).
    anims['animation.tall.lean'] = {'loop': 'hold_on_last_frame', 'animation_length': 1.6, 'bones': {
        'root': {'position': kf([(0, [0, 0, 0]), (1.6, [0, -32, 0])])},
        'right_leg': {'rotation': kf([(0, [0, 0, 0]), (1.6, [-70, 0, 4])])},
        'left_leg': {'rotation': kf([(0, [0, 0, 0]), (1.6, [-70, 0, -4])])},
        'right_shin': {'rotation': kf([(0, [0, 0, 0]), (1.6, [112, 0, 0])])},
        'left_shin': {'rotation': kf([(0, [0, 0, 0]), (1.6, [112, 0, 0])])},
        'body': {'rotation': kf([(0, [0, 0, 0]), (1.6, [70, 0, 0])])},
        'neck': {'rotation': kf([(0, [0, 0, 0]), (1.6, [-25, 0, 0])])},
        'head': {'rotation': kf([(0, [0, 0, 0]), (1.2, [-45, 0, 0]), (1.4, [-45, 0, 10]), (1.6, [-45, 0, 6])])},
        'right_arm': {'rotation': kf([(0, [0, 0, 0]), (1.6, [-75, 0, 6])])},
        'left_arm': {'rotation': kf([(0, [0, 0, 0]), (1.6, [-75, 0, -6])])},
        'right_forearm': {'rotation': kf([(0, [0, 0, 0]), (1.6, [-40, 0, 0])])},
        'left_forearm': {'rotation': kf([(0, [0, 0, 0]), (1.6, [-40, 0, 0])])},
    }}
    return {'format_version': '1.8.0', 'animations': anims}


def write(rel, data):
    path = os.path.join(ASSETS, rel)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, 'w', encoding='utf-8') as f:
        json.dump(data, f, indent=1)


if __name__ == '__main__':
    write(os.path.join('geo', 'entity', 'tall.geo.json'), geometry())
    write(os.path.join('animations', 'entity', 'tall.animation.json'), animations())
    print('grand mince OK')
