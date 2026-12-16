"""Aperçu d'un modèle GeckoLib (.geo.json + texture, et une animation si on veut) en PNG, sans lancer le jeu.

Rendu « fil de fer plein » texturé : chaque texel d'une face devient un petit quadrilatère coloré, faces triées
de la plus lointaine à la plus proche. Le modèle est montré comme en jeu (vu de face = ce que voit un joueur
devant la créature), avec les conventions de GeckoLib : X miroir, rotations X et Y inversées, ordre Z puis Y puis X.

Usage :
  python tools/geo_preview.py <nom> [--anim animation.<nom>.walk] [--times 0,0.25,0.5] [--out fichier.png]
  (nom = fichier geo/entity/<nom>.geo.json, texture textures/entity/<nom>.png, animations animations/entity/<nom>.animation.json)
  Options : --geo / --texture / --animfile pour d'autres chemins, --views front,side,three,back,top, --size 320
"""
import argparse
import json
import math
import os

from PIL import Image, ImageDraw

HERE = os.path.dirname(os.path.abspath(__file__))
ASSETS = os.path.join(HERE, '..', 'src', 'main', 'resources', 'assets', 'copieconforme')


# ---------------------------------------------------------------- petite algèbre 3x3 / 4x4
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
    return (m[0][0] * p[0] + m[0][1] * p[1] + m[0][2] * p[2] + m[0][3],
            m[1][0] * p[0] + m[1][1] * p[1] + m[1][2] * p[2] + m[1][3],
            m[2][0] * p[0] + m[2][1] * p[1] + m[2][2] * p[2] + m[2][3])


def geck_rot(rx, ry, rz):
    """Rotation GeckoLib (espace Java) à partir des degrés Bedrock : Z, puis Y, puis X ; X et Y inversés."""
    return mat_mul(mat_mul(rot_z(rz), rot_y(-ry)), rot_x(-rx))


# ---------------------------------------------------------------- animation
def sample(track, t):
    """Valeur d'une piste (rotation/position/scale) au temps t : interpolation linéaire entre images clés."""
    if isinstance(track, list):
        return track
    if isinstance(track, (int, float)):
        return [track] * 3
    keys = []
    for k, v in track.items():
        if isinstance(v, dict):
            v = v.get('vector', v.get('post', v.get('pre')))
        keys.append((float(k), v))
    keys.sort()
    if t <= keys[0][0]:
        return keys[0][1]
    for (t0, v0), (t1, v1) in zip(keys, keys[1:]):
        if t0 <= t <= t1:
            f = 0.0 if t1 == t0 else (t - t0) / (t1 - t0)
            return [a + (b - a) * f for a, b in zip(v0, v1)]
    return keys[-1][1]


def pose_at(anim, t):
    out = {}
    if not anim:
        return out
    length = anim.get('animation_length', 0) or 0
    if anim.get('loop') is True and length > 0:
        t = t % length
    for name, tracks in anim.get('bones', {}).items():
        out[name] = {kind: sample(tracks[kind], t) for kind in ('rotation', 'position', 'scale') if kind in tracks}
    return out


# ---------------------------------------------------------------- géométrie
FACE_ORDER = ('north', 'south', 'east', 'west', 'up', 'down')


def face_corners(x0, y0, z0, x1, y1, z1):
    """Coins de chaque face en espace Java (X déjà en miroir), dans l'ordre haut-gauche, haut-droite, bas-droite,
    bas-gauche vus de l'extérieur."""
    return {
        'north': [(x1, y1, z0), (x0, y1, z0), (x0, y0, z0), (x1, y0, z0)],
        'south': [(x0, y1, z1), (x1, y1, z1), (x1, y0, z1), (x0, y0, z1)],
        # Vérifié sur GeckoLib 4.9.3 (BakedModelFactory) : la face « east » reste du côté +X Java, « west » du côté -X.
        'east': [(x1, y1, z1), (x1, y1, z0), (x1, y0, z0), (x1, y0, z1)],
        'west': [(x0, y1, z0), (x0, y1, z1), (x0, y0, z1), (x0, y0, z0)],
        'up': [(x1, y1, z1), (x0, y1, z1), (x0, y1, z0), (x1, y1, z0)],
        'down': [(x1, y0, z0), (x0, y0, z0), (x0, y0, z1), (x1, y0, z1)],
    }


def box_uv(u, v, w, h, d):
    return {
        'north': ([u + d, v + d], [w, h]), 'east': ([u, v + d], [d, h]), 'south': ([u + d + w + d, v + d], [w, h]),
        'west': ([u + d + w, v + d], [d, h]), 'up': ([u + d + w, v + d], [-w, -d]), 'down': ([u + d + w + w, v], [-w, d]),
    }


def collect_quads(geo, pose, tex):
    """Tous les petits quadrilatères (4 coins en espace monde du modèle, couleur RGBA) du modèle posé."""
    g = geo['minecraft:geometry'][0]
    bones = {b['name']: b for b in g['bones']}
    world = {}

    def matrix(name):
        if name in world:
            return world[name]
        b = bones[name]
        parent = matrix(b['parent']) if b.get('parent') in bones else ident()
        p = b.get('pivot', [0, 0, 0])
        rest = b.get('rotation', [0, 0, 0])
        anim = pose.get(name, {})
        r = anim.get('rotation', [0, 0, 0])
        pos = anim.get('position', [0, 0, 0])
        sc = anim.get('scale', [1, 1, 1])
        m = mat_mul(parent, trans(-pos[0], pos[1], pos[2]))
        m = mat_mul(m, trans(-p[0], p[1], p[2]))
        m = mat_mul(m, geck_rot(rest[0] + r[0], rest[1] + r[1], rest[2] + r[2]))
        m = mat_mul(m, [[sc[0], 0, 0, 0], [0, sc[1], 0, 0], [0, 0, sc[2], 0], [0, 0, 0, 1]])
        m = mat_mul(m, trans(p[0], -p[1], -p[2]))
        world[name] = m
        return m

    tw, th = tex.size
    px = tex.load()
    quads = []
    for name, b in bones.items():
        m = matrix(name)
        for c in b.get('cubes', []):
            o, s = c['origin'], c['size']
            inf = c.get('inflate', 0)
            x0, x1 = -(o[0] + s[0]) - inf, -o[0] + inf
            y0, y1 = o[1] - inf, o[1] + s[1] + inf
            z0, z1 = o[2] - inf, o[2] + s[2] + inf
            cm = m
            if 'rotation' in c:
                cp = c.get('pivot', [0, 0, 0])
                cr = c['rotation']
                cm = mat_mul(mat_mul(mat_mul(m, trans(-cp[0], cp[1], cp[2])), geck_rot(cr[0], cr[1], cr[2])), trans(cp[0], -cp[1], -cp[2]))
            uvs = c.get('uv')
            if isinstance(uvs, list):
                regions = box_uv(uvs[0], uvs[1], s[0], s[1], s[2])
            else:
                regions = {f: (d['uv'], d['uv_size']) for f, d in (uvs or {}).items()}
            corners = face_corners(x0, y0, z0, x1, y1, z1)
            for face in FACE_ORDER:
                if face not in regions:
                    continue
                (u, v), (uw, vh) = regions[face]
                cols = max(1, int(round(abs(uw))))
                rows = max(1, int(round(abs(vh))))
                tl, tr, br, bl = [apply(cm, p) for p in corners[face]]
                for j in range(rows):
                    for i in range(cols):
                        tu = int(u + (i + 0.5) * uw / cols) if uw >= 0 else int(u + uw + (cols - i - 0.5) * (-uw) / cols)
                        tv = int(v + (j + 0.5) * vh / rows) if vh >= 0 else int(v + vh + (rows - j - 0.5) * (-vh) / rows)
                        if not (0 <= tu < tw and 0 <= tv < th):
                            continue
                        col = px[tu, tv]
                        if len(col) == 4 and col[3] < 20:
                            continue
                        a0, a1 = i / cols, (i + 1) / cols
                        b0, b1 = j / rows, (j + 1) / rows

                        def lerp(fa, fb):
                            top = [tl[k] + (tr[k] - tl[k]) * fa for k in range(3)]
                            bot = [bl[k] + (br[k] - bl[k]) * fa for k in range(3)]
                            return tuple(top[k] + (bot[k] - top[k]) * fb for k in range(3))

                        quads.append(([lerp(a0, b0), lerp(a1, b0), lerp(a1, b1), lerp(a0, b1)], col[:3], (tl, tr, bl)))
    return quads


def render(quads, yaw, pitch, size, bounds):
    view = mat_mul(rot_x(pitch), rot_y(yaw))
    img = Image.new('RGB', (size, size), (58, 66, 74))
    draw = ImageDraw.Draw(img)
    cx, cy, scale = bounds
    light = (0.45, 0.75, -0.5)
    ln = math.sqrt(sum(c * c for c in light))
    light = tuple(c / ln for c in light)
    prepared = []
    for pts, col, (tl, tr, bl) in quads:
        vp = [apply(view, p) for p in pts]
        e1 = [vp[1][k] - vp[0][k] for k in range(3)]
        e2 = [vp[3][k] - vp[0][k] for k in range(3)]
        # bas x droite = normale sortante (le regard va vers +Z, l'observateur est du côté -Z)
        n = (e2[1] * e1[2] - e2[2] * e1[1], e2[2] * e1[0] - e2[0] * e1[2], e2[0] * e1[1] - e2[1] * e1[0])
        nl = math.sqrt(sum(c * c for c in n)) or 1.0
        n = tuple(c / nl for c in n)
        if n[2] > 0.02:
            continue
        shade = 0.55 + 0.45 * max(0.0, n[0] * light[0] + n[1] * light[1] + n[2] * light[2])
        depth = sum(p[2] for p in vp) / 4
        poly = [(size / 2 + (-p[0] - cx) * scale, size / 2 - (p[1] - cy) * scale) for p in vp]
        prepared.append((depth, poly, tuple(int(min(255, c * shade)) for c in col)))
    prepared.sort(key=lambda q: -q[0])
    for _, poly, col in prepared:
        draw.polygon(poly, fill=col)
    return img


VIEWS = {'front': (0, 0), 'three': (35, -12), 'side': (90, 0), 'back': (180, 0), 'top': (25, -55), 'under': (25, 55)}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('name')
    ap.add_argument('--geo')
    ap.add_argument('--texture')
    ap.add_argument('--animfile')
    ap.add_argument('--anim')
    ap.add_argument('--times', default='0')
    ap.add_argument('--views', default='front,three,side')
    ap.add_argument('--size', type=int, default=320)
    ap.add_argument('--out')
    a = ap.parse_args()
    geo_path = a.geo or os.path.join(ASSETS, 'geo', 'entity', f'{a.name}.geo.json')
    tex_path = a.texture or os.path.join(ASSETS, 'textures', 'entity', f'{a.name}.png')
    anim_path = a.animfile or os.path.join(ASSETS, 'animations', 'entity', f'{a.name}.animation.json')
    geo = json.load(open(geo_path, encoding='utf-8'))
    tex = Image.open(tex_path).convert('RGBA')
    anim = None
    if a.anim:
        anim = json.load(open(anim_path, encoding='utf-8'))['animations'][a.anim]
    times = [float(t) for t in a.times.split(',')]
    views = a.views.split(',')
    # Cadrage commun : boîte englobante au repos, vue de face.
    rest = collect_quads(geo, {}, tex)
    xs = [-p[0] for q in rest for p in q[0]]
    ys = [p[1] for q in rest for p in q[0]]
    if not xs:
        raise SystemExit('modèle vide ?')
    span = max(max(xs) - min(xs), max(ys) - min(ys), 1)
    bounds = ((max(xs) + min(xs)) / 2, (max(ys) + min(ys)) / 2, a.size * 0.82 / span)
    sheet = Image.new('RGB', (a.size * len(views), (a.size + 16) * len(times)), (20, 20, 20))
    d = ImageDraw.Draw(sheet)
    for r, t in enumerate(times):
        quads = collect_quads(geo, pose_at(anim, t), tex) if anim else rest
        for c, v in enumerate(views):
            yaw, pitch = VIEWS[v]
            sheet.paste(render(quads, yaw, pitch, a.size, bounds), (c * a.size, r * (a.size + 16) + 16))
            d.text((c * a.size + 4, r * (a.size + 16) + 2), f'{v}  t={t:g}' + (f'  {a.anim}' if a.anim and c == 0 else ''), fill=(255, 220, 0))
    out = a.out or os.path.join(HERE, '..', 'build', 'preview', f'{a.name}{"_" + a.anim.split(".")[-1] if a.anim else ""}.png')
    os.makedirs(os.path.dirname(os.path.abspath(out)), exist_ok=True)
    sheet.save(out)
    print(out)


if __name__ == '__main__':
    main()
