#!/usr/bin/env python3
"""Genera el icono de Nébula (galaxia de tres brazos con punto de grabación) para Android, Windows y vista previa.

Uso: python3 tools/make_icon.py [carpeta_de_vista_previa]
Escribe: app/src/main/res/{drawable,values}/..., windows/IconGeometry.cs y windows/app.ico
"""
import math, os, sys, io

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
C = 54.0                     # centro del lienzo de 108
ARMS = [("#8B5CF6", 0), ("#38BDF8", 120), ("#F472B6", 240)]   # violeta, celeste, rosa
STARS = [(22, 30, 1.2), (87, 25, 1.0), (81, 83, 1.3), (27, 81, 0.9), (93, 58, 0.8), (15, 56, 0.9), (60, 14, 0.8), (46, 94, 0.9)]
GLOW = [(11.5, 0.20, "#FFE4F1")]
CORE = (9.5, "#7C5CF0")   # disco bajo los brazos: tapa el hueco del centro
DOT = ("#FF4D6A", 5.2)
BG_IN, BG_OUT = "#2E1D6B", "#0C0A20"


def arm(phase_deg, n=90):
    """Contorno (polígono) de un brazo en espiral que se afina hacia afuera."""
    r0, r1, sweep = 2.0, 32.0, math.radians(300)
    left, right = [], []
    for i in range(n + 1):
        t = i / n
        a = math.radians(phase_deg) + sweep * t
        r = r0 + (r1 - r0) * (t ** 0.82)
        # tangente numérica
        t2 = min(1.0, t + 1e-3)
        a2 = math.radians(phase_deg) + sweep * t2
        r2 = r0 + (r1 - r0) * (t2 ** 0.82)
        x, y = C + r * math.cos(a), C + r * math.sin(a)
        dx, dy = (C + r2 * math.cos(a2)) - x, (C + r2 * math.sin(a2)) - y
        if t >= 1.0:
            dx, dy = x - px, y - py
        px, py = x, y
        L = math.hypot(dx, dy) or 1
        nx, ny = -dy / L, dx / L
        w = 9.0 * (1 - t) ** 0.85 + 0.9
        left.append((x + nx * w / 2, y + ny * w / 2))
        right.append((x - nx * w / 2, y - ny * w / 2))
    return left + right[::-1]


POLYS = [(col, arm(ph)) for col, ph in ARMS]


def path_d(pts, prec=2):
    f = lambda v: f"{v:.{prec}f}".rstrip("0").rstrip(".")
    return "M" + " L".join(f"{f(x)},{f(y)}" for x, y in pts) + "Z"


def circle_d(cx, cy, r):
    return f"M{cx - r:g},{cy:g} a{r:g},{r:g} 0 1,0 {2 * r:g},0 a{r:g},{r:g} 0 1,0 {-2 * r:g},0z"


# ---------------------------------------------------------------- Android
def android():
    res = os.path.join(ROOT, "app/src/main/res")
    ns = 'xmlns:android="http://schemas.android.com/apk/res/android"'
    head = f'<?xml version="1.0" encoding="utf-8"?>\n<vector {ns}\n    xmlns:aapt="http://schemas.android.com/aapt"\n    android:width="108dp"\n    android:height="108dp"\n    android:viewportWidth="108"\n    android:viewportHeight="108">\n'
    bg = head + f'''    <path android:pathData="M0,0h108v108h-108z">
        <aapt:attr name="android:fillColor">
            <gradient android:type="radial" android:centerX="54" android:centerY="54" android:gradientRadius="78">
                <item android:offset="0" android:color="{BG_IN}" />
                <item android:offset="1" android:color="{BG_OUT}" />
            </gradient>
        </aapt:attr>
    </path>
'''
    for x, y, r in STARS:
        bg += f'    <path android:fillColor="#FFFFFF" android:fillAlpha="0.7" android:pathData="{circle_d(x, y, r)}" />\n'
    bg += "</vector>\n"

    fg = head
    fg += f'    <path android:fillColor="{CORE[1]}" android:pathData="{circle_d(C, C, CORE[0])}" />\n'
    for col, pts in POLYS:
        fg += f'    <path android:fillColor="{col}" android:pathData="{path_d(pts)}" />\n'
    for r, a, col in GLOW:
        fg += f'    <path android:fillColor="{col}" android:fillAlpha="{a}" android:pathData="{circle_d(C, C, r)}" />\n'
    fg += f'    <path android:fillColor="{DOT[0]}" android:pathData="{circle_d(C, C, DOT[1])}" />\n'
    fg += f'    <path android:fillColor="#FFFFFF" android:fillAlpha="0.85" android:pathData="{circle_d(C - 1.7, C - 1.7, 1.5)}" />\n</vector>\n'

    mono = head
    for col, pts in POLYS:
        mono += f'    <path android:fillColor="#000000" android:pathData="{path_d(pts)}" />\n'
    mono += f'    <path android:fillColor="#000000" android:pathData="{circle_d(C, C, 5.6)}" />\n</vector>\n'

    for name, text in (("ic_launcher_background", bg), ("ic_launcher_foreground", fg), ("ic_launcher_monochrome", mono)):
        with open(os.path.join(res, "drawable", name + ".xml"), "w", encoding="utf-8") as f:
            f.write(text)
    # el fondo ahora es un dibujo, no un color
    p = os.path.join(res, "mipmap-anydpi", "ic_launcher.xml")
    s = open(p, encoding="utf-8").read().replace("@color/ic_launcher_background", "@drawable/ic_launcher_background")
    open(p, "w", encoding="utf-8").write(s)
    p = os.path.join(res, "mipmap-anydpi", "ic_launcher_round.xml")
    s = open(p, encoding="utf-8").read().replace("@color/ic_launcher_background", "@drawable/ic_launcher_background")
    open(p, "w", encoding="utf-8").write(s)


# ---------------------------------------------------------------- SVG (vista previa e .ico)
def svg(size=512, shape="square"):
    k = size / 108
    rx = {"square": 24, "circle": 54, "none": 0}[shape]
    s = [f'<svg xmlns="http://www.w3.org/2000/svg" width="{size}" height="{size}" viewBox="0 0 108 108">',
         f'<defs><radialGradient id="b" cx="54" cy="54" r="78" gradientUnits="userSpaceOnUse"><stop offset="0" stop-color="{BG_IN}"/><stop offset="1" stop-color="{BG_OUT}"/></radialGradient>'
         f'<clipPath id="m"><rect width="108" height="108" rx="{rx}"/></clipPath></defs>',
         '<g clip-path="url(#m)"><rect width="108" height="108" fill="url(#b)"/>']
    for x, y, r in STARS:
        s.append(f'<circle cx="{x}" cy="{y}" r="{r}" fill="#fff" fill-opacity=".7"/>')
    s.append(f'<circle cx="{C}" cy="{C}" r="{CORE[0]}" fill="{CORE[1]}"/>')
    for col, pts in POLYS:
        s.append(f'<path d="{path_d(pts)}" fill="{col}"/>')
    for r, a, col in GLOW:
        s.append(f'<circle cx="{C}" cy="{C}" r="{r}" fill="{col}" fill-opacity="{a}"/>')
    s.append(f'<circle cx="{C}" cy="{C}" r="{DOT[1]}" fill="{DOT[0]}"/><circle cx="{C - 1.7}" cy="{C - 1.7}" r="1.5" fill="#fff" fill-opacity=".85"/></g></svg>')
    return "".join(s)


def render_png(size, shape, path_svg):
    from playwright.sync_api import sync_playwright
    html = f'<html><body style="margin:0;background:transparent">{svg(size, shape)}</body></html>'
    with sync_playwright() as p:
        b = p.chromium.launch()
        pg = b.new_page(viewport={"width": size, "height": size})
        pg.set_content(html)
        data = pg.screenshot(omit_background=True, clip={"x": 0, "y": 0, "width": size, "height": size})
        b.close()
    return data


# ---------------------------------------------------------------- Windows
def windows():
    from PIL import Image
    # Geometría para dibujar con GDI+ (Art.cs)
    lines = ["// Generado por tools/make_icon.py: no se edita a mano.", "namespace Vortice", "{", "    internal static class IconGeometry", "    {"]
    lines.append("        /// <summary>Brazos de la espiral, en un lienzo de 108 x 108. Cada uno: color y puntos x,y.</summary>")
    lines.append("        public static readonly string[] ArmColors = { " + ", ".join(f'"{c}"' for c, _ in POLYS) + " };")
    lines.append("        public static readonly float[][] Arms =")
    lines.append("        {")
    for _, pts in POLYS:
        lines.append("            new float[] { " + ", ".join(f"{x:.2f}f, {y:.2f}f" for x, y in pts) + " },")
    lines.append("        };")
    lines.append(f"        public const float CoreRadius = {CORE[0]}f;")
    lines.append(f'        public const string CoreColor = "{CORE[1]}";')
    lines.append("        public static readonly float[][] Stars = { " + ", ".join(f"new float[] {{ {x}f, {y}f, {r}f }}" for x, y, r in STARS) + " };")
    lines.append("        public static readonly float[][] Glow = { " + ", ".join(f"new float[] {{ {r}f, {a}f }}" for r, a, _ in GLOW) + " };")
    lines += ["    }", "}", ""]
    open(os.path.join(ROOT, "windows", "IconGeometry.cs"), "w", encoding="utf-8").write("\n".join(lines))

    sizes = [16, 24, 32, 48, 64, 128, 256]
    imgs = []
    for s in sizes:
        big = render_png(s * 4 if s < 64 else s * 2, "square", None)   # se reduce para suavizar
        im = Image.open(io.BytesIO(big)).convert("RGBA").resize((s, s), Image.LANCZOS)
        imgs.append(im)
    imgs[-1].save(os.path.join(ROOT, "windows", "app.ico"), format="ICO", sizes=[(s, s) for s in sizes], append_images=imgs[:-1])


if __name__ == "__main__":
    android()
    windows()
    out = sys.argv[1] if len(sys.argv) > 1 else None
    if out:
        os.makedirs(out, exist_ok=True)
        open(os.path.join(out, "icon_square.png"), "wb").write(render_png(512, "square", None))
        open(os.path.join(out, "icon_circle.png"), "wb").write(render_png(512, "circle", None))
        open(os.path.join(out, "icon_small.png"), "wb").write(render_png(48, "circle", None))
    print("ok")
