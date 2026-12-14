"""
Draws DebridReel's profile icons (original artwork) as 256 px PNGs into app/src/main/assets/avatars/.
Run: python3 tools/make_avatars.py [--sheet out.png]
"""
import math, os, sys, random
import cairocffi as cairo

S = 256
R = 58  # corner radius
OUT = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets", "avatars")

def hexrgb(h, a=1.0):
    h = h.lstrip("#")
    return tuple(int(h[i:i + 2], 16) / 255 for i in (0, 2, 4)) + (a,)

def mix(a, b, t):
    a, b = hexrgb(a), hexrgb(b)
    return "#%02x%02x%02x" % tuple(int(255 * (a[i] * (1 - t) + b[i] * t)) for i in range(3))

def rrect(c, x, y, w, h, r):
    c.new_sub_path()
    c.arc(x + w - r, y + r, r, -math.pi / 2, 0)
    c.arc(x + w - r, y + h - r, r, 0, math.pi / 2)
    c.arc(x + r, y + h - r, r, math.pi / 2, math.pi)
    c.arc(x + r, y + r, r, math.pi, 3 * math.pi / 2)
    c.close_path()

def tile(c, top, bottom):
    rrect(c, 0, 0, S, S, R)
    g = cairo.LinearGradient(0, 0, 0, S)
    g.add_color_stop_rgba(0, *hexrgb(top))
    g.add_color_stop_rgba(1, *hexrgb(bottom))
    c.set_source(g)
    c.fill_preserve()
    c.save()
    c.clip()

def end_tile(c):
    # soft top sheen and a fine inner edge
    g = cairo.LinearGradient(0, 0, 0, S * 0.55)
    g.add_color_stop_rgba(0, 1, 1, 1, 0.16)
    g.add_color_stop_rgba(1, 1, 1, 1, 0)
    c.set_source(g)
    c.rectangle(0, 0, S, S)
    c.fill()
    c.restore()
    rrect(c, 1.5, 1.5, S - 3, S - 3, R - 1.5)
    c.set_source_rgba(1, 1, 1, 0.18)
    c.set_line_width(3)
    c.stroke()

# ------------------------------------------------------------------ monster faces

COLOURS = {
    "yellow": ("#FFD54A", "#F2B21B", "#7A5200"),
    "green": ("#5BE38A", "#25B858", "#0E5A2A"),
    "pink": ("#FF6FC8", "#E0339F", "#6E0F4F"),
    "purple": ("#B184FF", "#7C48E8", "#331279"),
    "blue": ("#62BDFF", "#2C8BE8", "#0B3C78"),
    "orange": ("#FFA552", "#F2741C", "#7A3205"),
    "red": ("#FF7276", "#E5414B", "#6E1218"),
    "teal": ("#4FE0D4", "#1EB3AA", "#0A5550"),
}

def spots(c, dark, seed):
    rnd = random.Random(seed)
    c.set_source_rgba(*hexrgb(dark, 0.075))
    for _ in range(8):
        x, y, r = rnd.uniform(10, S - 10), rnd.uniform(10, S - 10), rnd.uniform(12, 26)
        c.arc(x, y, r, 0, 2 * math.pi)
        c.fill()

def eye(c, x, y, r, dark, look=(0.18, 0.12)):
    # white with a soft rim, coloured iris, pupil, light
    c.set_source_rgba(*hexrgb(dark, 0.22))
    c.arc(x, y + r * 0.08, r * 1.08, 0, 2 * math.pi); c.fill()
    g = cairo.RadialGradient(x - r * 0.3, y - r * 0.35, r * 0.1, x, y, r)
    g.add_color_stop_rgb(0, 1, 1, 1)
    g.add_color_stop_rgb(1, 0.88, 0.90, 0.94)
    c.set_source(g)
    c.arc(x, y, r, 0, 2 * math.pi); c.fill()
    ix, iy = x + r * look[0], y + r * look[1]
    c.set_source_rgba(*hexrgb(mix(dark, "#ffffff", 0.18)))
    c.arc(ix, iy, r * 0.58, 0, 2 * math.pi); c.fill()
    c.set_source_rgba(*hexrgb("#14101c"))
    c.arc(ix, iy, r * 0.30, 0, 2 * math.pi); c.fill()
    c.set_source_rgba(1, 1, 1, 0.95)
    c.arc(ix - r * 0.18, iy - r * 0.2, r * 0.13, 0, 2 * math.pi); c.fill()

def mouth_open(c, cx, cy, w, h, dark, fangs=True, tongue=True, teeth=0, top_flat=True):
    """A rounded open mouth (flat top, round bottom) with optional fangs, a row of teeth and a tongue."""
    c.save()
    c.new_path()
    c.move_to(cx - w / 2, cy)
    c.curve_to(cx - w / 2, cy + h * 1.25, cx + w / 2, cy + h * 1.25, cx + w / 2, cy)
    if top_flat:
        c.curve_to(cx + w * 0.2, cy - h * 0.08, cx - w * 0.2, cy - h * 0.08, cx - w / 2, cy)
    c.close_path()
    c.set_source_rgba(*hexrgb(mix(dark, "#000000", 0.25)))
    c.fill_preserve()
    c.clip()
    if tongue:
        c.set_source_rgba(*hexrgb("#FF4FA0"))
        c.arc(cx + w * 0.04, cy + h * 1.05, w * 0.3, 0, 2 * math.pi); c.fill()
        c.set_source_rgba(*hexrgb("#FF86C1"))
        c.arc(cx - w * 0.05, cy + h * 0.98, w * 0.13, 0, 2 * math.pi); c.fill()
    c.set_source_rgb(1, 1, 1)
    if teeth:
        tw = w / (teeth + 1)
        for i in range(teeth):
            x = cx - w / 2 + tw * (i + 0.5) + tw * 0.25
            c.move_to(x - tw * 0.42, cy - 2); c.line_to(x + tw * 0.42, cy - 2); c.line_to(x, cy + h * 0.32); c.close_path(); c.fill()
    if fangs:
        for sx in (-1, 1):
            x = cx + sx * w * 0.3
            c.move_to(x - w * 0.08, cy - 2); c.line_to(x + w * 0.08, cy - 2); c.line_to(x, cy + h * 0.42); c.close_path(); c.fill()
    c.restore()

def smile_line(c, cx, cy, w, dark, fangs=True):
    c.set_line_cap(cairo.LINE_CAP_ROUND)
    c.set_line_width(9)
    c.set_source_rgba(*hexrgb(mix(dark, "#000000", 0.15)))
    c.move_to(cx - w / 2, cy)
    c.curve_to(cx - w / 4, cy + w * 0.26, cx + w / 4, cy + w * 0.26, cx + w / 2, cy)
    c.stroke()
    if fangs:
        c.set_source_rgb(1, 1, 1)
        for sx in (-1, 1):
            x = cx + sx * w * 0.34
            y = cy + w * 0.12
            c.move_to(x - 11, y - 3); c.line_to(x + 11, y - 3); c.line_to(x + sx * 2, y + 20); c.close_path(); c.fill()

def buck_tongue(c, cx, cy, w, dark):
    mouth_open(c, cx, cy, w, w * 0.42, dark, fangs=False, tongue=False)
    c.set_source_rgb(1, 1, 1)
    for dx in (-11, 11):
        rrect(c, cx + dx - 10, cy - 2, 20, 24, 5); c.fill()
    # tongue hanging out to one side
    c.set_source_rgba(*hexrgb("#FF4FA0"))
    c.save(); c.translate(cx + w * 0.16, cy + w * 0.36); c.rotate(-0.35)
    rrect(c, -15, -12, 30, 40, 14); c.fill()
    c.set_source_rgba(*hexrgb("#C21E72")); c.set_line_width(3)
    c.move_to(0, -2); c.line_to(0, 18); c.stroke()
    c.restore()

def face(c, kind, dark):
    c.save()
    c.translate(128, 132); c.scale(1.22, 1.22); c.translate(-128, -132)
    _face(c, kind, dark)
    c.restore()

def _face(c, kind, dark):
    if kind == 1:  # cyclops
        eye(c, 128, 104, 44, dark, (0.12, 0.10))
        mouth_open(c, 128, 172, 88, 30, dark)
    elif kind == 2:  # small smile, fangs
        eye(c, 92, 104, 27, dark); eye(c, 164, 104, 27, dark)
        mouth_open(c, 128, 166, 74, 30, dark)
    elif kind == 3:  # toothy grin
        eye(c, 92, 100, 27, dark); eye(c, 164, 100, 27, dark)
        mouth_open(c, 128, 160, 110, 38, dark, fangs=False, teeth=5)
    elif kind == 4:  # big D smile
        eye(c, 90, 102, 25, dark, (0.0, 0.18)); eye(c, 166, 102, 25, dark, (0.0, 0.18))
        mouth_open(c, 128, 158, 70, 46, dark, fangs=False)
    elif kind == 5:  # buck teeth, tongue out
        eye(c, 90, 98, 26, dark, (0.2, 0.0)); eye(c, 166, 98, 26, dark, (-0.1, 0.0))
        buck_tongue(c, 128, 160, 84, dark)
    elif kind == 6:  # three eyes
        eye(c, 78, 100, 20, dark); eye(c, 178, 100, 20, dark); eye(c, 128, 90, 30, dark)
        mouth_open(c, 128, 160, 112, 46, dark)
    elif kind == 7:  # grin with teeth
        eye(c, 94, 100, 22, dark); eye(c, 162, 100, 22, dark)
        mouth_open(c, 128, 158, 96, 34, dark, fangs=False, teeth=4)
    elif kind == 8:  # closed smile, two fangs
        eye(c, 90, 104, 28, dark); eye(c, 166, 104, 28, dark)
        smile_line(c, 128, 160, 120, dark)

def monster(path, colour, kind):
    top, bottom, dark = COLOURS[colour]
    surf = cairo.ImageSurface(cairo.FORMAT_ARGB32, S, S)
    c = cairo.Context(surf)
    c.set_antialias(cairo.ANTIALIAS_BEST)
    tile(c, top, bottom)
    spots(c, dark, hash((colour, kind)) & 0xffff)
    face(c, kind, dark)
    end_tile(c)
    surf.write_to_png(path)

# ------------------------------------------------------------------ the classics (person on a gradient)

CLASSICS = [("#FF6A6A", "#E8436F"), ("#C04CFF", "#FFB23E"), ("#46E3C9", "#28B7D9"),
            ("#F7E15A", "#E9B820"), ("#4C8DFF", "#3353D6"), ("#FF8BB5", "#9C5CFF")]

def classic(path, i):
    a, b = CLASSICS[i]
    surf = cairo.ImageSurface(cairo.FORMAT_ARGB32, S, S)
    c = cairo.Context(surf)
    rrect(c, 0, 0, S, S, R)
    g = cairo.LinearGradient(0, 0, S, S)
    g.add_color_stop_rgba(0, *hexrgb(a)); g.add_color_stop_rgba(1, *hexrgb(b))
    c.set_source(g); c.fill_preserve(); c.save(); c.clip()
    c.set_source_rgb(1, 1, 1); c.set_line_width(15); c.set_line_cap(cairo.LINE_CAP_ROUND)
    c.arc(128, 98, 34, 0, 2 * math.pi); c.stroke()
    c.arc(128, 214, 70, math.pi * 1.08, math.pi * 1.92); c.stroke()
    end_tile(c)
    surf.write_to_png(path)

# ------------------------------------------------------------------

def ids():
    out = [("classic", f"c{i + 1}") for i in range(len(CLASSICS))]
    for col in COLOURS:
        out += [(col, f"{col}{k}") for k in range(1, 9)]
    return out

def main():
    os.makedirs(OUT, exist_ok=True)
    for i in range(len(CLASSICS)):
        classic(os.path.join(OUT, f"c{i + 1}.png"), i)
    for col in COLOURS:
        for k in range(1, 9):
            monster(os.path.join(OUT, f"{col}{k}.png"), col, k)
    if "--sheet" in sys.argv:
        out = sys.argv[sys.argv.index("--sheet") + 1]
        rows = [[f"c{i + 1}" for i in range(len(CLASSICS))]] + [[f"{col}{k}" for k in range(1, 9)] for col in COLOURS]
        cell = 140
        sheet = cairo.ImageSurface(cairo.FORMAT_ARGB32, cell * 8 + 20, cell * len(rows) + 20)
        c = cairo.Context(sheet)
        c.set_source_rgb(0.08, 0.09, 0.13); c.paint()
        for r, row in enumerate(rows):
            for k, name in enumerate(row):
                img = cairo.ImageSurface.create_from_png(os.path.join(OUT, name + ".png"))
                c.save(); c.translate(10 + k * cell + 6, 10 + r * cell + 6); c.scale(128 / S, 128 / S)
                c.set_source_surface(img); c.paint(); c.restore()
        sheet.write_to_png(out)

if __name__ == "__main__":
    main()
