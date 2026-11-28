#!/usr/bin/env python3
"""Pranto TV Anime logo: TV set (antenna + screen + stand) in bold orange
on white — the app's orange/white theme. Drawn at 4x, downscaled."""
from PIL import Image, ImageDraw
import os

SS = 4
ORANGE = (255, 122, 0)      # #FF7A00
WHITE = (255, 255, 255)

def draw_tv(d, s):
    def P(x, y): return (x * s, y * s)
    # antenna
    d.line([P(256, 152), P(170, 60)], fill=ORANGE, width=int(16 * s))
    d.line([P(256, 152), P(342, 60)], fill=ORANGE, width=int(16 * s))
    for cx, cy in [(170, 60), (342, 60)]:
        r = 15 * s
        d.ellipse([cx * s - r, cy * s - r, cx * s + r, cy * s + r], fill=ORANGE)
    # body: white screen, bold orange outline
    d.rounded_rectangle([92 * s, 148 * s, 420 * s, 352 * s],
                        radius=26 * s, fill=WHITE, outline=ORANGE, width=int(22 * s))
    # play triangle
    d.polygon([P(230, 198), P(230, 302), P(320, 250)], fill=ORANGE)
    # neck + foot
    d.rectangle([238 * s, 352 * s, 274 * s, 380 * s], fill=ORANGE)
    d.rounded_rectangle([176 * s, 380 * s, 336 * s, 398 * s], radius=9 * s, fill=ORANGE)

def make_mark():
    m = Image.new('RGBA', (512 * SS, 512 * SS), (0, 0, 0, 0))
    draw_tv(ImageDraw.Draw(m), SS)
    return m

def make_icon(size, mark):
    img = Image.new('RGBA', (512 * SS, 512 * SS), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    d.rounded_rectangle([0, 0, 512 * SS - 1, 512 * SS - 1], radius=92 * SS, fill=WHITE + (255,))
    img.alpha_composite(mark)
    return img.resize((size, size), Image.LANCZOS)

def main():
    here = os.path.dirname(os.path.abspath(__file__))
    build_res = os.path.expanduser('~/workspace/pranto-tv-anime/build/app/src/main/res')
    mark = make_mark()
    make_icon(512, mark).save(os.path.join(here, 'logo-master-512.png'))
    for name, size in [('mdpi', 48), ('hdpi', 72), ('xhdpi', 96), ('xxhdpi', 144), ('xxxhdpi', 192)]:
        out = os.path.join(build_res, f'mipmap-{name}')
        os.makedirs(out, exist_ok=True)
        make_icon(size, mark).save(os.path.join(out, 'ic_launcher.png'))
    print('logo assets written')

if __name__ == '__main__':
    main()
