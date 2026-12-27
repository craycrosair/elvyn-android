#!/usr/bin/env python3
"""Turns Elvyn Companion's Android vectors and drawn glyphs into SVG/PNG for a Linux desktop app.
Usage: make_assets.py <elvyn-os repo root> <output dir>. Values are copied, not redesigned."""
import math, re, sys
from pathlib import Path
import xml.etree.ElementTree as ET

repo, out = Path(sys.argv[1]), Path(sys.argv[2])
A = '{http://schemas.android.com/apk/res/android}'
res = repo / 'android/app/src/main/res/drawable'

def vector_body(path):
    """Android <vector> groups/paths -> SVG elements (group: scale then translate, as Android does)."""
    root = ET.parse(path).getroot()
    def walk(el):
        s = ''
        for ch in el:
            if ch.tag == 'group':
                sx, sy = ch.get(A+'scaleX', '1'), ch.get(A+'scaleY', '1')
                tx, ty = ch.get(A+'translateX', '0'), ch.get(A+'translateY', '0')
                s += f'<g transform="translate({tx} {ty}) scale({sx} {sy})">{walk(ch)}</g>'
            elif ch.tag == 'path':
                fill = ch.get(A+'fillColor')
                s += f'<path fill="{fill}" d="{ch.get(A+"pathData")}"/>'
        return s
    return walk(root)

bg = ET.parse(res/'ic_launcher_background.xml').getroot()
grad = bg.find('.//gradient')
gcx, gcy, gr = grad.get(A+'centerX'), grad.get(A+'centerY'), grad.get(A+'gradientRadius')
g0, g1 = grad.get(A+'startColor'), grad.get(A+'endColor')
fg = vector_body(res/'ic_launcher_foreground.xml')
defs = (f'<defs><radialGradient id="bg" gradientUnits="userSpaceOnUse" cx="{gcx}" cy="{gcy}" r="{gr}">'
        f'<stop offset="0" stop-color="{g0}"/><stop offset="1" stop-color="{g1}"/></radialGradient></defs>')

def svg(vb, body, extra=''):
    return f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="{vb}" {extra}>{body}</svg>\n'

brand = out/'brand'; brand.mkdir(parents=True, exist_ok=True)
# Full-bleed adaptive layers (108 units, as Android ships them)
(brand/'icon-adaptive-background.svg').write_text(svg('0 0 108 108', defs+'<rect width="108" height="108" fill="url(#bg)"/>'))
(brand/'icon-adaptive-foreground.svg').write_text(svg('0 0 108 108', fg))
# Desktop app icon: the same two layers, clipped to a rounded square or a circle.
for name, clip in [('app-icon-rounded.svg', '<rect x="4" y="4" width="100" height="100" rx="22"/>'),
                   ('app-icon-circle.svg', '<circle cx="54" cy="54" r="50"/>')]:
    body = defs + f'<clipPath id="c">{clip}</clipPath><g clip-path="url(#c)"><rect width="108" height="108" fill="url(#bg)"/>{fg}</g>'
    (brand/name).write_text(svg('0 0 108 108', body))

# Mascot silhouette (64x64), from MascotPath.kt
mp = (repo/'android/app/src/main/kotlin/dev/elvyn/companion/ui/mascot/MascotPath.kt').read_text()
outline = ''.join(re.findall(r'"([^"]*)"', mp.split('const val OUTLINE')[1].split('\n\n')[0]))
(brand/'mascot-outline.svg').write_text(svg('0 0 64 64', f'<path fill="#040406" d="{outline}"/>'))
(brand/'mascot-outline-currentColor.svg').write_text(svg('0 0 64 64', f'<path fill="currentColor" d="{outline}"/>'))

# Glyphs: a straight translation of ui/Glyph.kt (24-unit grid, 1.9 stroke, round caps and joins)
def c(x, y, r, stroke=False):
    return f'<circle cx="{x}" cy="{y}" r="{r}" ' + ('fill="none"/>' if stroke else 'fill="currentColor" stroke="none"/>')
def seg(x1, y1, x2, y2): return f'<path d="M{x1} {y1}L{x2} {y2}"/>'
def box(x, y, w, h, r): return f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="{r}"/>'
def P(d, close=False): return f'<path d="{d}{"Z" if close else ""}"/>'
def corner(cx, cy, x, y): return f'C{cx} {cy} {cx} {cy} {x} {y}'
def arc(cx, cy, r, a0, sweep):
    x1, y1 = cx + r*math.cos(math.radians(a0)), cy + r*math.sin(math.radians(a0))
    x2, y2 = cx + r*math.cos(math.radians(a0+sweep)), cy + r*math.sin(math.radians(a0+sweep))
    return f'<path d="M{x1:.3f} {y1:.3f}A{r} {r} 0 0 1 {x2:.3f} {y2:.3f}"/>'
G = {}
G['remote'] = box(3,6,18,12,2.5) + ''.join(c(x-0.5,10,0.95) for x in (7,10.5,14,17.5)) + seg(8,14,16,14)
G['files'] = P('M3.5 7L3.5 18'+corner(3.5,19.5,5,19.5)+'L19 19.5'+corner(20.5,19.5,20.5,18)+'L20.5 9.5'+corner(20.5,8,19,8)+'L12 8L10 5.5L5 5.5'+corner(3.5,5.5,3.5,7), True)
G['settings'] = ''.join(seg(4,y,x-2.4,y)+seg(x+2.4,y,20,y)+c(x,y,2.4,True) for x,y in ((9,7),(15,12),(7,17)))
G['wifi'] = ''.join(arc(12,18.5,r,225,90) for r in (5.5,10,14.5)) + c(12,18.5,1.3)
G['exit'] = P('M10 4.5L6 4.5'+corner(4.5,4.5,4.5,6)+'L4.5 18'+corner(4.5,19.5,6,19.5)+'L10 19.5') + seg(10,12,20,12) + P('M16.5 8.5L20 12L16.5 15.5')
G['link'] = box(3,9,10,6,3) + box(11,9,10,6,3)
G['plus'] = seg(12,5,12,19) + seg(5,12,19,12)
G['lock'] = box(5,10.5,14,9.5,2.5) + P('M8.5 10.5L8.5 8C8.5 3.5 15.5 3.5 15.5 8L15.5 10.5')
G['check'] = P('M5 12.5L10 17.5L19 7')
G['pulse'] = P('M3 12L7.5 12L9.5 7L13 18L15 12L21 12')
G['backup'] = P('M4 11L4 18.5'+corner(4,20,5.5,20)+'L18.5 20'+corner(20,20,20,18.5)+'L20 11') + seg(12,3.5,12,14) + P('M8.5 10.5L12 14L15.5 10.5')
G['chip'] = box(6.5,6.5,11,11,2.2) + box(10,10,4,4,0.8) + ''.join(seg(a,3,a,6.5)+seg(a,17.5,a,21)+seg(3,a,6.5,a)+seg(17.5,a,21,a) for a in (9.5,14.5))
G['shield'] = P('M12 3L19.5 6L19.5 11.5C19.5 16 16.2 19.3 12 21C7.8 19.3 4.5 16 4.5 11.5L4.5 6', True) + seg(8.8,12,11,14.2) + seg(11,14.2,15.4,9.6)
G['qr'] = ''.join(box(x,y,6,6,1.5)+c(x+3,y+3,0.95) for x,y in ((4,4),(14,4),(4,14))) + ''.join(c(x,y,1.05) for x,y in ((15,15),(19,15),(17,17.5),(15,20),(19.5,20)))
gd = out/'brand/glyphs'; gd.mkdir(parents=True, exist_ok=True)
attrs = 'width="24" height="24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"'
for k, body in G.items():
    (gd/f'elvyn-{k}-symbolic.svg').write_text(svg('0 0 24 24', body, attrs))
# Contact sheet of glyphs in Accent on Surface, for a quick look
sheet = ''.join(f'<g transform="translate({16+i*56} 16) scale(1.6)" color="#9A92FF" {attrs[22:]}>{b}</g>' for i,(k,b) in enumerate(G.items()))
(gd/'_contact-sheet.svg').write_text(svg(f'0 0 {len(G)*56+16} 72', f'<rect width="100%" height="100%" fill="#131419"/>{sheet}'))
print('ok', len(G), 'glyphs')
