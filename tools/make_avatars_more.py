"""More DebridReel profile icons (original artwork): Animals, Vehicles and Sport. 256 px PNGs into assets/avatars/."""
import math, os, sys
import cairocffi as cairo
sys.path.insert(0, os.path.dirname(__file__))
from make_avatars import S, R, OUT, hexrgb, mix, rrect, tile, end_tile

def col(c, h, a=1.0): c.set_source_rgba(*hexrgb(h, a))
def circ(c, x, y, r, h, a=1.0): col(c, h, a); c.arc(x, y, r, 0, 2*math.pi); c.fill()
def ell(c, x, y, rx, ry, h, rot=0, a=1.0):
    c.save(); c.translate(x, y); c.rotate(rot); c.scale(rx, ry); c.arc(0, 0, 1, 0, 2*math.pi); c.restore(); col(c, h, a); c.fill()
def poly(c, pts, h, a=1.0):
    c.move_to(*pts[0]); [c.line_to(*p) for p in pts[1:]]; c.close_path(); col(c, h, a); c.fill()
def rr(c, x, y, w, h_, r, hx, a=1.0): rrect(c, x, y, w, h_, r); col(c, hx, a); c.fill()
def eye(c, x, y, r=11):
    circ(c, x, y, r, "#1B1424"); circ(c, x - r*0.35, y - r*0.35, r*0.36, "#FFFFFF")
def shadow(c, x, y, rx, ry): ell(c, x, y, rx, ry, "#000000", a=0.16)

def new(path, top, bottom, draw):
    surf = cairo.ImageSurface(cairo.FORMAT_ARGB32, S, S); c = cairo.Context(surf)
    c.set_antialias(cairo.ANTIALIAS_BEST); c.set_line_join(cairo.LINE_JOIN_ROUND); c.set_line_cap(cairo.LINE_CAP_ROUND)
    tile(c, top, bottom)
    # soft light circle behind the subject
    g = cairo.RadialGradient(128, 118, 10, 128, 128, 120); g.add_color_stop_rgba(0, 1, 1, 1, 0.22); g.add_color_stop_rgba(1, 1, 1, 1, 0)
    c.set_source(g); c.rectangle(0, 0, S, S); c.fill()
    draw(c)
    end_tile(c)
    surf.write_to_png(path)

# ------------------------------------------------------------ animals (cute faces)
def cat(c):
    poly(c, [(62, 110), (76, 40), (118, 84)], "#F29A3C"); poly(c, [(194, 110), (180, 40), (138, 84)], "#F29A3C")
    poly(c, [(74, 96), (82, 58), (106, 84)], "#FFC8D2"); poly(c, [(182, 96), (174, 58), (150, 84)], "#FFC8D2")
    ell(c, 128, 140, 78, 68, "#F7A94B"); ell(c, 128, 166, 44, 32, "#FFE3C2")
    for dx in (-1, 1): [poly(c, [(128+dx*40, 104), (128+dx*30, 98), (128+dx*30, 112)], "#D9782A")]
    eye(c, 100, 136, 12); eye(c, 156, 136, 12); poly(c, [(120, 158), (136, 158), (128, 168)], "#E8577A")
    c.set_line_width(3); col(c, "#7A4A2A")
    for s in (-1, 1):
        for k in (-8, 4): c.move_to(128+s*44, 166+k*0.6); c.line_to(128+s*82, 160+k); c.stroke()
def dog(c):
    ell(c, 66, 120, 26, 52, "#8A5A34", rot=0.35); ell(c, 190, 120, 26, 52, "#8A5A34", rot=-0.35)
    ell(c, 128, 136, 72, 70, "#D9A066"); ell(c, 128, 172, 46, 34, "#F4DCC0")
    ell(c, 104, 126, 22, 24, "#B57A43")
    eye(c, 104, 128, 11); eye(c, 154, 128, 11); ell(c, 128, 160, 16, 11, "#2A1E1A")
    c.set_line_width(4); col(c, "#2A1E1A"); c.move_to(128, 170); c.line_to(128, 180); c.stroke()
    c.arc(118, 180, 10, 0.2, math.pi-0.4); c.stroke(); c.arc(138, 180, 10, 0.4, math.pi-0.2); c.stroke()
    ell(c, 128, 196, 9, 11, "#F0607E")
def fox(c):
    poly(c, [(54, 70), (92, 50), (100, 110)], "#E4632A"); poly(c, [(202, 70), (164, 50), (156, 110)], "#E4632A")
    poly(c, [(66, 78), (90, 64), (94, 100)], "#3A2A2A"); poly(c, [(190, 78), (166, 64), (162, 100)], "#3A2A2A")
    poly(c, [(48, 120), (128, 86), (208, 120), (128, 214)], "#F07A36")
    poly(c, [(62, 132), (128, 150), (194, 132), (128, 214)], "#FFF1E4")
    eye(c, 100, 132, 11); eye(c, 156, 132, 11); ell(c, 128, 196, 12, 9, "#2A1E1A")
def bear(c):
    circ(c, 70, 78, 28, "#7A4E2E"); circ(c, 186, 78, 28, "#7A4E2E"); circ(c, 70, 78, 15, "#C48A5A"); circ(c, 186, 78, 15, "#C48A5A")
    ell(c, 128, 138, 80, 74, "#8E5C36"); ell(c, 128, 168, 40, 32, "#D9A77A")
    eye(c, 98, 128, 11); eye(c, 158, 128, 11); ell(c, 128, 156, 15, 11, "#2A1E1A")
    c.set_line_width(4); col(c, "#2A1E1A"); c.arc(128, 166, 14, 0.4, math.pi-0.4); c.stroke()
def panda(c):
    circ(c, 70, 78, 27, "#1E1E26"); circ(c, 186, 78, 27, "#1E1E26")
    ell(c, 128, 138, 80, 74, "#FAFAFA")
    ell(c, 98, 132, 22, 28, "#1E1E26", rot=0.5); ell(c, 158, 132, 22, 28, "#1E1E26", rot=-0.5)
    circ(c, 100, 130, 8, "#FFFFFF"); circ(c, 156, 130, 8, "#FFFFFF"); circ(c, 101, 131, 5, "#1E1E26"); circ(c, 155, 131, 5, "#1E1E26")
    ell(c, 128, 166, 13, 9, "#1E1E26"); c.set_line_width(4); col(c, "#1E1E26"); c.arc(128, 174, 12, 0.5, math.pi-0.5); c.stroke()
    ell(c, 84, 168, 12, 7, "#FF9DB5", a=0.7); ell(c, 172, 168, 12, 7, "#FF9DB5", a=0.7)
def owl(c):
    poly(c, [(60, 70), (88, 96), (70, 110)], "#6E4A8E"); poly(c, [(196, 70), (168, 96), (186, 110)], "#6E4A8E")
    ell(c, 128, 142, 78, 82, "#8A5CB0"); ell(c, 128, 176, 46, 42, "#C9A9E6")
    circ(c, 98, 122, 30, "#FFFFFF"); circ(c, 158, 122, 30, "#FFFFFF"); eye(c, 98, 122, 15); eye(c, 158, 122, 15)
    poly(c, [(118, 148), (138, 148), (128, 166)], "#FFB236")
def penguin(c):
    ell(c, 128, 146, 76, 84, "#1F2333"); ell(c, 128, 160, 54, 66, "#FFFFFF")
    ell(c, 104, 120, 22, 24, "#FFFFFF"); ell(c, 152, 120, 22, 24, "#FFFFFF")
    eye(c, 106, 124, 10); eye(c, 150, 124, 10)
    poly(c, [(114, 146), (142, 146), (128, 162)], "#FF9F1C")
    ell(c, 88, 156, 10, 6, "#FF9DB5", a=0.75); ell(c, 168, 156, 10, 6, "#FF9DB5", a=0.75)
def horse(c):
    # a friendly horse head, three-quarter front
    poly(c, [(86, 66), (98, 30), (114, 70)], "#9A5B32"); poly(c, [(170, 66), (158, 30), (142, 70)], "#9A5B32")
    poly(c, [(92, 62), (100, 42), (108, 66)], "#E6B48A"); poly(c, [(164, 62), (156, 42), (148, 66)], "#E6B48A")
    rr(c, 78, 58, 100, 150, 50, "#B8733F")
    ell(c, 128, 190, 46, 32, "#E8C29C")
    circ(c, 112, 192, 6, "#5A3A24"); circ(c, 144, 192, 6, "#5A3A24")
    # mane
    for i, (x, y) in enumerate([(110, 56), (126, 48), (142, 56), (118, 66), (136, 66)]): circ(c, x, y, 14, "#4A2E1E")
    poly(c, [(120, 92), (136, 92), (128, 112)], "#FFFFFF", a=0.9)
    eye(c, 100, 124, 11); eye(c, 156, 124, 11)

# ------------------------------------------------------------ vehicles
def car(c):
    shadow(c, 128, 196, 92, 10)
    c.move_to(44, 170); c.line_to(44, 140); c.curve_to(44, 128, 56, 124, 66, 122); c.line_to(92, 88); c.curve_to(98, 82, 108, 80, 118, 80)
    c.line_to(156, 80); c.curve_to(168, 80, 176, 86, 184, 96); c.line_to(198, 120); c.curve_to(208, 122, 214, 130, 214, 142); c.line_to(214, 170); c.close_path()
    col(c, "#E53945"); c.fill()
    rr(c, 44, 150, 170, 22, 10, "#C42531")
    poly(c, [(100, 92), (124, 92), (124, 122), (78, 122)], "#BFE6FF"); poly(c, [(132, 92), (160, 92), (180, 122), (132, 122)], "#BFE6FF")
    circ(c, 82, 176, 24, "#222630"); circ(c, 82, 176, 11, "#C9CED8"); circ(c, 176, 176, 24, "#222630"); circ(c, 176, 176, 11, "#C9CED8")
    rr(c, 200, 132, 14, 10, 4, "#FFE08A")
def plane(c):
    c.save(); c.translate(128, 128); c.rotate(-0.5)
    rr(c, -96, -16, 192, 32, 16, "#F4F6FA")
    poly(c, [(-14, -10), (34, -10), (-6, -84), (-26, -84)], "#3C8DEB"); poly(c, [(-14, 10), (34, 10), (-6, 84), (-26, 84)], "#2E74C8")
    poly(c, [(-86, -8), (-64, -8), (-80, -44), (-94, -44)], "#3C8DEB")
    for k in range(5): circ(c, 40 - k*20, -3, 5, "#2E74C8")
    ell(c, 86, 0, 14, 12, "#2E74C8")
    c.restore()
def rocket(c):
    c.save(); c.translate(128, 132); c.rotate(0.6)
    poly(c, [(-30, 40), (-54, 70), (-30, 66)], "#E53945"); poly(c, [(30, 40), (54, 70), (30, 66)], "#E53945")
    c.move_to(0, -96); c.curve_to(40, -60, 36, 20, 30, 66); c.line_to(-30, 66); c.curve_to(-36, 20, -40, -60, 0, -96); c.close_path(); col(c, "#F4F6FA"); c.fill()
    c.move_to(0, -96); c.curve_to(22, -76, 30, -56, 32, -44); c.line_to(-32, -44); c.curve_to(-30, -56, -22, -76, 0, -96); c.close_path(); col(c, "#E53945"); c.fill()
    circ(c, 0, -8, 18, "#2E74C8"); circ(c, 0, -8, 11, "#BFE6FF")
    poly(c, [(-20, 66), (20, 66), (0, 104)], "#FFB236"); poly(c, [(-10, 66), (10, 66), (0, 90)], "#FFE08A")
    c.restore()
def boat(c):
    c.move_to(36, 178); c.curve_to(80, 210, 176, 210, 220, 178); c.line_to(36, 178); col(c, "#2B4C7E"); c.fill()
    poly(c, [(40, 160), (216, 160), (198, 184), (58, 184)], "#E53945")
    rr(c, 124, 50, 8, 112, 4, "#6B4A2E")
    poly(c, [(136, 56), (136, 150), (204, 150)], "#FFFFFF"); poly(c, [(120, 70), (120, 150), (66, 150)], "#F2F4F8")
    poly(c, [(132, 46), (164, 54), (132, 62)], "#FFB236")
    c.set_line_width(5); col(c, "#FFFFFF", 0.7)
    for x in (60, 128, 196): c.arc(x, 214, 14, math.pi*1.1, math.pi*1.9); c.stroke()
def balloon(c):
    c.set_line_width(3); col(c, "#6B4A2E")
    for a, b in ((96, 150), (160, 150)): c.move_to(a, b); c.line_to(116 if a < 128 else 140, 190); c.stroke()
    c.move_to(128, 34); c.curve_to(204, 34, 210, 120, 150, 160); c.line_to(106, 160); c.curve_to(46, 120, 52, 34, 128, 34); c.close_path(); col(c, "#E53945"); c.fill()
    c.save(); c.move_to(128, 34); c.curve_to(204, 34, 210, 120, 150, 160); c.line_to(106, 160); c.curve_to(46, 120, 52, 34, 128, 34); c.close_path(); c.clip()
    for x, h in ((92, "#FFB236"), (128, "#FFFFFF"), (164, "#FFB236")): ell(c, x, 96, 12, 80, h)
    c.restore()
    rr(c, 108, 186, 40, 30, 6, "#9A6B3E"); rr(c, 104, 184, 48, 8, 4, "#7A4E2E")
def train(c):
    shadow(c, 128, 204, 90, 9)
    rr(c, 52, 70, 152, 120, 22, "#2E74C8"); rr(c, 52, 150, 152, 26, 8, "#255FA6")
    rr(c, 68, 84, 54, 46, 10, "#BFE6FF"); rr(c, 134, 84, 54, 46, 10, "#BFE6FF")
    rr(c, 96, 56, 64, 18, 8, "#E53945")
    circ(c, 80, 160, 9, "#FFE08A"); circ(c, 176, 160, 9, "#FFE08A")
    circ(c, 86, 192, 16, "#222630"); circ(c, 170, 192, 16, "#222630"); circ(c, 86, 192, 7, "#C9CED8"); circ(c, 170, 192, 7, "#C9CED8")
    c.set_line_width(6); col(c, "#5A6070"); c.move_to(40, 212); c.line_to(216, 212); c.stroke()
def bus(c):
    shadow(c, 128, 200, 96, 9)
    rr(c, 34, 72, 188, 110, 22, "#FFB627")
    for x in (50, 92, 134): rr(c, x, 88, 34, 36, 8, "#BFE6FF")
    rr(c, 176, 88, 30, 60, 8, "#BFE6FF")
    rr(c, 34, 140, 188, 12, 4, "#E08E0B")
    circ(c, 80, 184, 20, "#222630"); circ(c, 180, 184, 20, "#222630"); circ(c, 80, 184, 9, "#C9CED8"); circ(c, 180, 184, 9, "#C9CED8")
    rr(c, 210, 160, 12, 10, 3, "#FFFFFF")
def heli(c):
    c.set_line_width(8); col(c, "#3A3F4C"); c.move_to(48, 70); c.line_to(208, 70); c.stroke()
    rr(c, 124, 70, 8, 22, 3, "#3A3F4C")
    rr(c, 150, 116, 74, 16, 8, "#2BB673"); poly(c, [(212, 100), (226, 100), (226, 132), (214, 132)], "#2BB673")
    ell(c, 120, 132, 62, 44, "#34CC86"); ell(c, 96, 124, 30, 24, "#BFE6FF")
    c.set_line_width(6); col(c, "#3A3F4C"); c.move_to(80, 188); c.line_to(170, 188); c.stroke()
    c.move_to(100, 172); c.line_to(96, 188); c.stroke(); c.move_to(144, 172); c.line_to(148, 188); c.stroke()

# ------------------------------------------------------------ sport
def football(c):
    shadow(c, 128, 210, 60, 8)
    circ(c, 128, 128, 74, "#FFFFFF")
    def pent(cx, cy, r, rot=0):
        pts = [(cx + r*math.cos(rot + k*2*math.pi/5 - math.pi/2), cy + r*math.sin(rot + k*2*math.pi/5 - math.pi/2)) for k in range(5)]
        poly(c, pts, "#1E1E26")
    c.save(); c.arc(128, 128, 74, 0, 2*math.pi); c.clip()
    pent(128, 128, 24)
    for k in range(5):
        a = k*2*math.pi/5 - math.pi/2
        pent(128 + 70*math.cos(a + math.pi/5), 128 + 70*math.sin(a + math.pi/5), 22, a)
    c.set_line_width(3); col(c, "#1E1E26")
    for k in range(5):
        a = k*2*math.pi/5 - math.pi/2
        c.move_to(128 + 24*math.cos(a), 128 + 24*math.sin(a)); c.line_to(128 + 52*math.cos(a), 128 + 52*math.sin(a)); c.stroke()
    c.restore()
    c.set_line_width(3); col(c, "#000000", 0.15); c.arc(128, 128, 74, 0, 2*math.pi); c.stroke()
def basketball(c):
    shadow(c, 128, 210, 60, 8); circ(c, 128, 128, 74, "#F07A26")
    c.set_line_width(5); col(c, "#3A1E10")
    c.arc(128, 128, 74, 0, 2*math.pi); c.stroke()
    c.move_to(54, 128); c.line_to(202, 128); c.stroke(); c.move_to(128, 54); c.line_to(128, 202); c.stroke()
    c.arc(30, 128, 74, -0.95, 0.95); c.stroke(); c.arc(226, 128, 74, math.pi-0.95, math.pi+0.95); c.stroke()
def tennis(c):
    shadow(c, 128, 210, 60, 8); circ(c, 128, 128, 72, "#D7F24A")
    c.set_line_width(7); col(c, "#FFFFFF")
    c.arc(30, 128, 76, -0.9, 0.9); c.stroke(); c.arc(226, 128, 76, math.pi-0.9, math.pi+0.9); c.stroke()
def trophy(c):
    shadow(c, 128, 214, 50, 7)
    c.set_line_width(12); col(c, "#E0A21A"); c.arc(74, 92, 24, math.pi*0.5, math.pi*1.5); c.stroke(); c.arc(182, 92, 24, -math.pi*0.5, math.pi*0.5); c.stroke()
    c.move_to(74, 60); c.line_to(182, 60); c.curve_to(182, 130, 160, 150, 128, 152); c.curve_to(96, 150, 74, 130, 74, 60); c.close_path(); col(c, "#FFC53A"); c.fill()
    rr(c, 118, 150, 20, 30, 4, "#E0A21A"); rr(c, 90, 178, 76, 24, 6, "#6B4A2E"); rr(c, 104, 184, 48, 10, 3, "#FFC53A")
    poly(c, [(128, 84), (136, 102), (156, 104), (140, 116), (146, 136), (128, 124), (110, 136), (116, 116), (100, 104), (120, 102)], "#FFFFFF", a=0.9)
def golf(c):
    ell(c, 128, 196, 82, 20, "#2BB673")
    rr(c, 92, 54, 6, 144, 3, "#F4F6FA")
    poly(c, [(98, 56), (176, 78), (98, 102)], "#E53945")
    circ(c, 158, 186, 14, "#FFFFFF"); circ(c, 154, 182, 3, "#E0E4EC"); circ(c, 162, 188, 3, "#E0E4EC")
def darts(c):
    circ(c, 128, 132, 78, "#1E1E26")
    for k in range(20):
        a0, a1 = k*math.pi/10, (k+1)*math.pi/10
        c.move_to(128, 132); c.arc(128, 132, 70, a0, a1); c.close_path(); col(c, "#F3E5C8" if k % 2 else "#1E1E26"); c.fill()
        c.arc(128, 132, 70, a0, a1); c.arc_negative(128, 132, 62, a1, a0); c.close_path(); col(c, "#E53945" if k % 2 else "#2BB673"); c.fill()
        c.arc(128, 132, 40, a0, a1); c.arc_negative(128, 132, 33, a1, a0); c.close_path(); col(c, "#E53945" if k % 2 else "#2BB673"); c.fill()
    circ(c, 128, 132, 11, "#2BB673"); circ(c, 128, 132, 5, "#E53945")
    c.save(); c.translate(148, 112); c.rotate(-0.8)
    rr(c, 0, -3, 70, 6, 3, "#C9CED8"); poly(c, [(60, 0), (84, -14), (84, 14)], "#2E74C8"); c.restore()
def f1(c):
    shadow(c, 128, 192, 98, 8)
    poly(c, [(40, 150), (60, 128), (190, 128), (224, 150), (224, 166), (40, 166)], "#E53945")
    rr(c, 30, 118, 24, 34, 4, "#1E1E26"); rr(c, 206, 146, 28, 22, 4, "#1E1E26")
    ell(c, 132, 122, 22, 14, "#1E1E26"); circ(c, 132, 116, 10, "#FFB236")
    circ(c, 70, 168, 22, "#1E1E26"); circ(c, 190, 168, 22, "#1E1E26"); circ(c, 70, 168, 8, "#C9CED8"); circ(c, 190, 168, 8, "#C9CED8")
    rr(c, 96, 140, 60, 6, 3, "#FFFFFF")
def cricket(c):
    shadow(c, 128, 212, 70, 8)
    c.save(); c.translate(116, 128); c.rotate(-0.55)
    rr(c, -16, -40, 32, 130, 12, "#E8C58E"); rr(c, -6, -100, 12, 64, 5, "#3A3F4C"); rr(c, -16, -40, 8, 130, 4, "#D4A866")
    c.restore()
    circ(c, 176, 166, 24, "#C8202E"); c.set_line_width(3); col(c, "#FFFFFF"); c.arc(176, 166, 24, -0.9, 0.9); c.stroke()

GROUPS = {
    "animal": (("#7FD8FF", "#3EA6E0"), [cat, dog, fox, bear, panda, owl, penguin, horse]),
    "vehicle": (("#9FE3B8", "#43B97A"), [car, plane, rocket, boat, balloon, train, bus, heli]),
    "sport": (("#FFB3A0", "#F2674C"), [football, basketball, tennis, trophy, golf, darts, f1, cricket]),
}
TINTS = ["#7FD8FF", "#FFD36B", "#B98CFF", "#7FE3A7", "#FF9EC4", "#FFB36B", "#9FB4FF", "#6BE3D6"]

def main():
    os.makedirs(OUT, exist_ok=True)
    for name, (_, fns) in GROUPS.items():
        for i, f in enumerate(fns):
            t = TINTS[i % len(TINTS)]
            new(os.path.join(OUT, f"{name}{i+1}.png"), t, mix(t, "#000000", 0.28), f)
    if "--sheet" in sys.argv:
        out = sys.argv[sys.argv.index("--sheet") + 1]
        cell = 140; rows = list(GROUPS)
        sh = cairo.ImageSurface(cairo.FORMAT_ARGB32, cell*8 + 20, cell*len(rows) + 20); c = cairo.Context(sh)
        c.set_source_rgb(0.08, 0.09, 0.13); c.paint()
        for r, g in enumerate(rows):
            for k in range(8):
                img = cairo.ImageSurface.create_from_png(os.path.join(OUT, f"{g}{k+1}.png"))
                c.save(); c.translate(16 + k*cell, 16 + r*cell); c.scale(128/S, 128/S); c.set_source_surface(img); c.paint(); c.restore()
        sh.write_to_png(out)

if __name__ == "__main__":
    main()
