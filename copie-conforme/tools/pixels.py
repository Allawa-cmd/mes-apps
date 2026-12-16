"""Petit outil d'images sans dépendance : une toile RGBA et un écrivain PNG (zlib + struct)."""
import random
import struct
import zlib


class Canvas:
    def __init__(self, w, h, fill=(0, 0, 0, 0)):
        self.w, self.h = w, h
        self.px = [fill] * (w * h)

    def set(self, x, y, c):
        if 0 <= x < self.w and 0 <= y < self.h:
            if len(c) == 3:
                c = (c[0], c[1], c[2], 255)
            self.px[y * self.w + x] = c

    def get(self, x, y):
        return self.px[y * self.w + x]

    def rect(self, x, y, w, h, c):
        for yy in range(y, y + h):
            for xx in range(x, x + w):
                self.set(xx, yy, c)

    def noisy_rect(self, x, y, w, h, c, amount, rng):
        for yy in range(y, y + h):
            for xx in range(x, x + w):
                self.set(xx, yy, jitter(c, amount, rng))

    def scaled(self, k):
        out = Canvas(self.w * k, self.h * k)
        for y in range(self.h):
            for x in range(self.w):
                c = self.get(x, y)
                for dy in range(k):
                    for dx in range(k):
                        out.set(x * k + dx, y * k + dy, c)
        return out

    def save(self, path):
        raw = bytearray()
        for y in range(self.h):
            raw.append(0)
            for x in range(self.w):
                r, g, b, a = self.px[y * self.w + x]
                raw += bytes((r, g, b, a))

        def chunk(tag, data):
            body = tag + data
            return struct.pack('>I', len(data)) + body + struct.pack('>I', zlib.crc32(body) & 0xFFFFFFFF)

        png = b'\x89PNG\r\n\x1a\n'
        png += chunk(b'IHDR', struct.pack('>IIBBBBB', self.w, self.h, 8, 6, 0, 0, 0))
        png += chunk(b'IDAT', zlib.compress(bytes(raw), 9))
        png += chunk(b'IEND', b'')
        with open(path, 'wb') as f:
            f.write(png)


def jitter(c, amount, rng):
    if len(c) == 3:
        c = (c[0], c[1], c[2], 255)
    d = rng.randint(-amount, amount)
    return (clamp(c[0] + d), clamp(c[1] + d), clamp(c[2] + d), c[3])


def mix(a, b, t):
    return tuple(clamp(round(a[i] + (b[i] - a[i]) * t)) for i in range(3)) + (255,)


def clamp(v):
    return max(0, min(255, int(v)))


def hexc(s):
    s = s.lstrip('#')
    return (int(s[0:2], 16), int(s[2:4], 16), int(s[4:6], 16), 255)


def box_regions(u, v, w, h, d):
    """Régions d'une boîte en « box UV » Minecraft : (x, y, largeur, hauteur) par face."""
    return {
        'top': (u + d, v, w, d),
        'bottom': (u + d + w, v, w, d),
        'right': (u, v + d, d, h),
        'front': (u + d, v + d, w, h),
        'left': (u + d + w, v + d, d, h),
        'back': (u + d + w + d, v + d, w, h),
    }


def new_rng(seed):
    return random.Random(seed)
