"""Builds the two small fonts in windows/src/Weave.Windows/Assets.

WeaveIcons.ttf  the line icons Android and macOS draw (WeaveIcons.kt, WeaveIcons.swift), outlined.
WeaveSerif.ttf  a subset of Noto Serif SC SemiBold holding only the characters of page titles and home headlines.

    pip install fonttools brotli shapely
    npm pack @fontsource/noto-serif-sc      (unpack it, then pass its folder)
    python build-fonts.py <fontsource folder>

Run it again after adding an icon or changing one of TITLES. A character missing from the subset is drawn by the
fallback fonts named in App.xaml.
"""
import glob, io, os, re, sys
from fontTools.fontBuilder import FontBuilder
from fontTools.merge import Merger
from fontTools.pens.recordingPen import RecordingPen
from fontTools.pens.ttGlyphPen import TTGlyphPen
from fontTools.subset import Options, Subsetter
from fontTools.svgLib.path import parse_path
from fontTools.ttLib import TTFont
from shapely.geometry import LineString, Point
from shapely.ops import unary_union

ASSETS = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "src", "Weave.Windows", "Assets")
TITLES = ("已连接未连接正在连接正在断开网络待确认首页分流订阅设置网络与隐私设备同步连接检测互传尚未通过需要复核"
          + "".join(chr(c) for c in range(0x20, 0x7F)))

# Code point, line width on the 24 px grid, strokes.
ICONS = [
    (0xE001, 1.8, "home", ["M3.5 10.5Q3.5 9.3 4.4 8.6L10.6 3.5Q12 2.4 13.4 3.5L19.6 8.6Q20.5 9.3 20.5 10.5V18Q20.5 21 17.5 21H6.5Q3.5 21 3.5 18Z", "M9 17.2H15"]),
    (0xE002, 1.8, "routes", ["M5.5 6.8v7.7Q5.5 18 9 18h6.8M5.5 11.8c6.5 0 5.7-6.3 10.3-6.3", "M3 5a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0M15.8 5.5a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0M15.8 18a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0"]),
    (0xE003, 1.8, "subscriptions", ["M12 2.8L22 8L12 13.2L2 8Z", "M2 12.3l10 5.2l10-5.2M2 16.6l10 5.2l10-5.2"]),
    (0xE004, 1.8, "settings", ["M2.5 7h3.6m5 0h10.4M2.5 17h10.4m5 0h3.6", "M6.1 7a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0M12.9 17a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0"]),
    (0xE005, 1.8, "shield", ["M12 3.2l7.3 2.7v5.4c0 4.5-3 7.8-7.3 9.5c-4.3-1.7-7.3-5-7.3-9.5V5.9z", "M8.9 12l2.2 2.2l4-4.2"]),
    (0xE006, 1.8, "transfer", ["M4 8H20L15.5 3.5", "M20 16H4L8.5 20.5"]),
    (0xE007, 2.1, "mark", ["M2 15C6 15 7 6 11 6C15 6 15 18 19 18C20.3 18 21.4 17 22 16", "M2 9C5 9 6 18 10 18C14 18 15 6 19 6C20.3 6 21.4 7 22 8"]),
    (0xE008, 1.8, "search", ["M10.5 4a6.5 6.5 0 1 0 0 13a6.5 6.5 0 1 0 0-13z", "M15.2 15.2L20 20"]),
    (0xE009, 2.0, "plus", ["M12 5v14M5 12h14"]),
    (0xE00A, 1.8, "next", ["M9 5l7 7l-7 7"]),
    (0xE00B, 1.8, "down", ["M6 9.5l6 6l6-6"]),
    (0xE00C, 1.8, "check", ["M4 12l5 5L20 6"]),
    (0xE00D, 2.2, "power", ["M12 3v9", "M6.6 6.8a7.6 7.6 0 1 0 10.8 0"]),
    (0xE00E, 3.0, "more", ["M5.5 12v.01M12 12v.01M18.5 12v.01"]),
    (0xE00F, 1.8, "bolt", ["M13 3L5.5 13.5H11.5L11 21l7.5-10.5H12.5z"]),
    (0xE010, 1.8, "refresh", ["M19.5 9A8 8 0 0 0 5 8M4.5 15A8 8 0 0 0 19 16", "M4.5 3.8V8.2H8.9M19.5 20.2V15.8H15.1"]),
    (0xE011, 1.8, "filter", ["M4 7h16M7 12h10M10 17h4"]),
    (0xE012, 2.0, "proxy", ["M3 12h6M15 12h6", "M9 12a3 3 0 1 0 6 0a3 3 0 1 0-6 0"]),
    (0xE013, 2.0, "direct", ["M4 12h15M13.5 6.5L19 12l-5.5 5.5"]),
    (0xE014, 2.0, "block", ["M12 3.8a8.2 8.2 0 1 0 0 16.4a8.2 8.2 0 1 0 0-16.4z", "M6.2 6.2l11.6 11.6"]),
    (0xE015, 1.8, "globe", ["M12 3.8a8.2 8.2 0 1 0 0 16.4a8.2 8.2 0 1 0 0-16.4z", "M3.8 12h16.4M12 3.8c5 5 5 11.4 0 16.4c-5-5-5-11.4 0-16.4z"]),
    (0xE016, 1.8, "lock", ["M7 10.5h10a2 2 0 0 1 2 2V18a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2v-5.5a2 2 0 0 1 2-2z", "M8 10.5V8a4 4 0 0 1 8 0v2.5M12 14.5v1.5"]),
    (0xE017, 1.8, "pulse", ["M3 12h4l2.6-6.5l4.8 13L17 12h4"]),
    (0xE018, 1.8, "document", ["M7.5 3.5h6.7l4.3 4.3v11.2a1.5 1.5 0 0 1-1.5 1.5H7.5a1.5 1.5 0 0 1-1.5-1.5V5a1.5 1.5 0 0 1 1.5-1.5z", "M14 3.7V8h4.3", "M9.3 12.3h5.4M9.3 15.8h5.4"]),
    (0xE019, 1.8, "rules", ["M9 6.5h11M9 12h11M9 17.5h11", "M4.5 6.5v.01M4.5 12v.01M4.5 17.5v.01"]),
    (0xE01A, 1.8, "link", ["M10 14a4 4 0 0 0 5.7 0l3-3a4 4 0 0 0-5.7-5.7l-1 1", "M14 10a4 4 0 0 0-5.7 0l-3 3a4 4 0 0 0 5.7 5.7l1-1"]),
    (0xE01B, 1.8, "download", ["M12 4v11M7.5 10.7L12 15.2l4.5-4.5", "M5 19.8h14"]),
    (0xE01C, 1.8, "language", ["M4 6h9M8.5 4v2M11 6c-.8 4-3.5 6.5-6.5 8M6 9c1 2.3 3 4 5.5 5", "M12.5 20l4-9.5l4 9.5M13.9 17h5.2"]),
    (0xE01D, 1.8, "window", ["M4.5 5h15a1 1 0 0 1 1 1v12a1 1 0 0 1-1 1h-15a1 1 0 0 1-1-1V6a1 1 0 0 1 1-1z", "M9.5 9.8l5 5M14.5 9.8l-5 5"]),
    (0xE01E, 1.8, "browser", ["M4.5 5h15a1 1 0 0 1 1 1v12a1 1 0 0 1-1 1h-15a1 1 0 0 1-1-1V6a1 1 0 0 1 1-1z", "M3.5 9h17"]),
    (0xE01F, 1.8, "server", ["M5.5 4.5h13a1.5 1.5 0 0 1 1.5 1.5v3a1.5 1.5 0 0 1-1.5 1.5h-13A1.5 1.5 0 0 1 4 9V6a1.5 1.5 0 0 1 1.5-1.5z", "M5.5 13.5h13a1.5 1.5 0 0 1 1.5 1.5v3a1.5 1.5 0 0 1-1.5 1.5h-13A1.5 1.5 0 0 1 4 18v-3a1.5 1.5 0 0 1 1.5-1.5z", "M7.5 7.5v.01M7.5 16.5v.01"]),
    (0xE020, 1.8, "qr", ["M4 4h6v6H4zM14 4h6v6h-6zM4 14h6v6H4z", "M14 14h2.5v2.5M20 14v.01M14 20v.01M17.5 20H20v-2.5"]),
    (0xE021, 1.8, "camera", ["M4 8h3.5l1.5-2.5h6L16.5 8H20v11H4z", "M12 10.5a3 3 0 1 0 0 6a3 3 0 1 0 0-6z"]),
    (0xE022, 1.8, "trash", ["M4.5 6.5h15M9.5 6V4h5v2M6.5 6.5l.8 13.5h9.4l.8-13.5", "M10.3 10.5v5.5M13.7 10.5v5.5"]),
    (0xE023, 1.8, "moon", ["M19.5 14.5A8 8 0 0 1 9.5 4.5a8 8 0 1 0 10 10z"]),
    (0xE024, 1.8, "sun", ["M12 8a4 4 0 1 0 0 8a4 4 0 1 0 0-8z", "M12 3v1.5M12 19.5V21M3 12h1.5M19.5 12H21M5.6 5.6l1.1 1.1M17.3 17.3l1.1 1.1M5.6 18.4l1.1-1.1M17.3 6.7l1.1-1.1"]),
    (0xE025, 1.8, "info", ["M12 3.5a8.5 8.5 0 1 0 0 17a8.5 8.5 0 1 0 0-17z", "M12 11.2v4.8M12 8v.01"]),
    (0xE026, 1.8, "pencil", ["M4 15L15.5 3.5l5 5L9 20l-6 1Z", "M13 6l5 5"]),
    (0xE027, 1.8, "play", ["M8 5l11 7l-11 7z"]),
    (0xE028, 1.8, "file", ["M3.5 7a2 2 0 0 1 2-2h4l2 2.5h7a2 2 0 0 1 2 2V17a2 2 0 0 1-2 2h-13a2 2 0 0 1-2-2z"]),
    (0xE029, 2.0, "close", ["M6 6l12 12M18 6L6 18"]),
    (0xE02A, 0.0, "stop", ["M8 6H16Q18 6 18 8V16Q18 18 16 18H8Q6 18 6 16V8Q6 6 8 6Z"]),
    (0xE02B, 1.8, "chart", ["M4 20V11M10 20V4M16 20v-6M21 20H3"]),
]


def polylines(d):
    pen = RecordingPen()
    parse_path(d, pen)
    lines, here = [], None
    for op, args in pen.value:
        if op == "moveTo":
            lines.append([args[0]]); here = args[0]
        elif op == "lineTo":
            lines[-1].append(args[0]); here = args[0]
        elif op in ("curveTo", "qCurveTo"):
            pts = [here, *args]
            steps = 20
            def bezier(points, t):
                while len(points) > 1:
                    points = [((1 - t) * a[0] + t * b[0], (1 - t) * a[1] + t * b[1]) for a, b in zip(points, points[1:])]
                return points[0]
            lines[-1] += [bezier(pts, i / steps) for i in range(1, steps + 1)]
            here = args[-1]
        elif op == "closePath":
            lines[-1].append(lines[-1][0])
    return lines


def icon_glyph(width, strokes):
    from shapely.geometry import Polygon
    shapes = []
    for d in strokes:
        for line in polylines(d):
            if width == 0: shapes.append(Polygon(line))
            elif len(set(line)) == 1: shapes.append(Point(line[0]).buffer(width / 2, 16))
            else: shapes.append(LineString(line).buffer(width / 2, 12, cap_style="round", join_style="round"))
    shape = unary_union(shapes).simplify(0.006)
    pen = TTGlyphPen(None)
    scale = 2400 / 24
    def ring(coords, clockwise):
        pts = [(round(x * scale), round((24 - y) * scale)) for x, y in coords[:-1]]
        area = sum(a[0] * b[1] - b[0] * a[1] for a, b in zip(pts, pts[1:] + pts[:1]))
        if (area < 0) != clockwise: pts.reverse()
        pen.moveTo(pts[0])
        for p in pts[1:]: pen.lineTo(p)
        pen.closePath()
    for part in getattr(shape, "geoms", [shape]):
        ring(list(part.exterior.coords), True)
        for hole in part.interiors: ring(list(hole.coords), False)
    return pen.glyph()


def build_icons():
    names = [".notdef"] + [name for _, _, name, _ in ICONS]
    glyphs = {".notdef": TTGlyphPen(None).glyph(), **{name: icon_glyph(width, strokes) for _, width, name, strokes in ICONS}}
    fb = FontBuilder(2400, isTTF=True)
    fb.setupGlyphOrder(names)
    fb.setupCharacterMap({code: name for code, _, name, _ in ICONS})
    fb.setupGlyf(glyphs)
    fb.setupHorizontalMetrics({name: (2400, fb.font["glyf"][name].xMin if name != ".notdef" else 0) for name in names})
    fb.setupHorizontalHeader(ascent=2400, descent=0)
    fb.setupNameTable({"familyName": "Weave Icons", "styleName": "Regular", "psName": "WeaveIcons", "version": "1.0"})
    fb.setupOS2(sTypoAscender=2400, sTypoDescender=0, sTypoLineGap=0, usWinAscent=2400, usWinDescent=0)
    fb.setupPost()
    fb.font["head"].created = fb.font["head"].modified = 0
    fb.save(os.path.join(ASSETS, "WeaveIcons.ttf"))


def build_serif(folder):
    wanted, parts = {ord(c) for c in TITLES}, []
    for path in sorted(glob.glob(os.path.join(folder, "files", "*-600-normal.woff2"))):
        font = TTFont(path)
        here = wanted & set(font.getBestCmap())
        if not here: continue
        wanted -= here
        options = Options(); options.layout_features = []; options.hinting = False; options.notdef_outline = True
        subsetter = Subsetter(options); subsetter.populate(unicodes=here); subsetter.subset(font)
        for table in ("GSUB", "GPOS", "GDEF", "BASE", "vhea", "vmtx", "VORG", "STAT", "DSIG"):
            if table in font: del font[table]
        font.flavor = None
        data = io.BytesIO(); font.save(data)
        name = os.path.join("/tmp", f"serif-{len(parts)}.ttf")
        open(name, "wb").write(data.getvalue()); parts.append(name)
    if wanted: raise SystemExit("missing: " + "".join(map(chr, wanted)))
    font = Merger().merge(parts) if len(parts) > 1 else TTFont(parts[0])
    # OFL: a modified font may not carry a reserved name, so the subset has its own.
    for record in list(font["name"].names):
        if record.nameID in (1, 4, 16): record.string = "Weave Serif"
        elif record.nameID == 6: record.string = "WeaveSerif-Regular"
        elif record.nameID in (2, 17): record.string = "Regular"
        elif record.nameID in (3, 21, 22, 25): font["name"].names.remove(record)
    font["OS/2"].usWeightClass = 400
    font["OS/2"].fsSelection = font["OS/2"].fsSelection & ~0x21 | 0x40
    font["head"].macStyle = 0
    font.save(os.path.join(ASSETS, "WeaveSerif.ttf"))


build_icons()
if len(sys.argv) > 1: build_serif(sys.argv[1])
