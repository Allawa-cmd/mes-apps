"""Outils communs aux modèles GeckoLib des monstres (tools/make_<monstre>.py).

Conventions (mêmes que make_tall.py / make_model.py) :
- unités en pixels (16 = un bloc), Y vers le haut, le devant du modèle regarde vers -Z (nord) ;
- les cubes sont en coordonnées absolues du modèle (origin = coin min), chaque os tourne autour de son pivot ;
- UV « box » : faces(u, v, w, h, d) pour une boîte w x h x d posée en (u, v) sur la texture ;
- animations : rotations en degrés (X positif = pencher vers l'avant / baisser la tête, X négatif = lever un bras
  devant soi), positions en pixels ; uniquement des nombres (pas de Molang).

Vérifier avec : python tools/geo_preview.py <nom> [--anim animation.<nom>.<anim> --times 0,0.3,0.6]
"""
import json
import os

HERE = os.path.dirname(os.path.abspath(__file__))
ASSETS = os.path.join(HERE, '..', 'src', 'main', 'resources', 'assets', 'copieconforme')


def faces(u, v, w, h, d):
    """UV « box » Blockbench d'une boîte w x h x d posée en (u, v) : occupe (2d + 2w) x (d + h) texels."""
    return {
        'north': {'uv': [u + d, v + d], 'uv_size': [w, h]},
        'east': {'uv': [u, v + d], 'uv_size': [d, h]},
        'south': {'uv': [u + d + w + d, v + d], 'uv_size': [w, h]},
        'west': {'uv': [u + d + w, v + d], 'uv_size': [d, h]},
        'up': {'uv': [u + d + w, v + d], 'uv_size': [-w, -d]},
        'down': {'uv': [u + d + w + w, v], 'uv_size': [-w, d]},
    }


def box_regions(u, v, w, h, d):
    """Rectangles (x, y, largeur, hauteur) de chaque face sur la texture, pour la peindre."""
    return {
        'north': (u + d, v + d, w, h), 'east': (u, v + d, d, h), 'south': (u + d + w + d, v + d, w, h),
        'west': (u + d + w, v + d, d, h), 'up': (u + d, v, w, d), 'down': (u + d + w, v, w, d),
    }


def cube(origin, size, uv, inflate=None, rotation=None, pivot=None):
    c = {'origin': list(origin), 'size': list(size), 'uv': uv}
    if inflate:
        c['inflate'] = inflate
    if rotation:
        c['rotation'] = list(rotation)
        c['pivot'] = list(pivot if pivot is not None else origin)
    return c


def bone(name, pivot, parent=None, cubes=None, rotation=None):
    b = {'name': name, 'pivot': list(pivot)}
    if parent:
        b['parent'] = parent
    if rotation:
        b['rotation'] = list(rotation)
    if cubes:
        b['cubes'] = cubes
    return b


def kf(*points):
    """Images clés : kf((0, [x, y, z]), (0.5, [x, y, z], 'easeInOutSine'), ...). Easing GeckoLib en option."""
    out = {}
    for p in points:
        t, vec = p[0], [round(float(x), 3) for x in p[1]]
        key = f'{t:.4f}'.rstrip('0').rstrip('.') if t else '0.0'
        out[key] = {'vector': vec, 'easing': p[2]} if len(p) > 2 else vec
    return out


def geometry(identifier, tex_w, tex_h, bones, visible=(3, 4, 1.5)):
    return {
        'format_version': '1.12.0',
        'minecraft:geometry': [{
            'description': {
                'identifier': identifier,
                'texture_width': tex_w, 'texture_height': tex_h,
                'visible_bounds_width': visible[0], 'visible_bounds_height': visible[1], 'visible_bounds_offset': [0, visible[2], 0],
            },
            'bones': bones,
        }],
    }


def write(name, geo, animations):
    """Écrit geo/entity/<name>.geo.json et animations/entity/<name>.animation.json."""
    for rel, data in ((os.path.join('geo', 'entity', f'{name}.geo.json'), geo),
                      (os.path.join('animations', 'entity', f'{name}.animation.json'), {'format_version': '1.8.0', 'animations': animations})):
        path = os.path.join(ASSETS, rel)
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, 'w', encoding='utf-8') as f:
            json.dump(data, f, indent=1)


def texture_path(name):
    return os.path.join(ASSETS, 'textures', 'entity', f'{name}.png')
