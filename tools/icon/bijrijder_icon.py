#!/usr/bin/env python3
"""
The Bijrijder app icon (the owner's design, 8 Dec 2026): a car seen from the front with the driver and the
co-driver (bijrijder) in it, a blue arc over it and the road beneath. Redrawn as vectors from the owner's picture
(its 1536 x 1024 pixel space is kept below; one transform maps it into each drawable). Written out as:

    app/src/main/res/drawable/ic_launcher_foreground.xml   adaptive icon foreground (108 x 108)
    app/src/main/res/drawable/ic_launcher_mono.xml         themed icons: one colour, the cut-outs are holes
    app/src/main/res/drawable/ic_launcher_background.xml   near-black with a soft glow behind the car
    app/src/main/res/drawable/splash_icon.xml              launch animation (see TIMELINE)
    app/src/main/java/com/daand/drivemusic/LogoArt.kt      the same shapes + timeline for the app's own drawing
    app/src/main/res/drawable/ic_stat_note.xml             status-bar icon (24 x 24, one colour)

    python3 tools/icon/bijrijder_icon.py [--svg preview.svg]
"""
import argparse
import math
import os

BG = "#05070B"
BLUE = "#2276F0"
RES = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "app", "src", "main", "res", "drawable")

# ---- The drawing, in the source picture's pixels ----
CENTRE = (765.0, 456.0)          # the middle of the logo
ARC = dict(cx=765, cy=478, ry=300, rx=316, a0=166, a1=-3, w=24)
BODY = ("M600,318 L930,318 C952,318 962,326 970,338 L1022,430 C1040,452 1062,462 1078,470 "
        "C1092,490 1092,520 1090,560 L1084,612 C1080,636 1070,646 1050,646 L960,646 "
        "C944,646 936,640 926,628 L912,610 C906,604 900,602 890,602 L640,602 C630,602 624,604 618,610 L604,628 "
        "C594,640 586,646 570,646 L480,646 C460,646 450,636 446,612 L440,560 C438,520 438,490 452,470 "
        "C468,462 490,452 508,430 L560,338 C568,326 578,318 600,318 Z")
MIRRORS = ["M452,412 L500,416 C508,418 510,424 508,432 L500,452 L456,454 C444,454 440,446 441,436 C442,422 444,412 452,412 Z",
           "M1078,412 L1030,416 C1022,418 1020,424 1022,432 L1030,452 L1074,454 C1086,454 1090,446 1089,436 C1088,422 1086,412 1078,412 Z"]
# Cut out of the body (holes): the windscreen, the headlights, the line under them.
HOLES = ["M604,338 L926,338 C934,338 940,342 944,350 L1000,458 L530,458 L586,350 C590,342 596,338 604,338 Z",
         "M468,512 L582,528 C592,530 598,536 604,544 L590,552 L494,556 C484,556 478,548 474,538 Z",
         "M1062,512 L948,528 C938,530 932,536 926,544 L940,552 L1036,556 C1046,556 1052,548 1056,538 Z",
         "M462,568 C520,578 560,582 610,582 L920,582 C970,582 1010,578 1068,568 L1066,576 C1010,588 970,592 920,592 "
         "L610,592 C560,592 520,588 464,576 Z"]
HEADS = [(658, 382, 34), (868, 382, 34)]
SHOULDERS = ["M594,458 C596,438 612,426 636,426 L680,426 C704,426 720,438 722,458 Z",
             "M806,458 C808,438 824,426 848,426 L892,426 C916,426 932,438 934,458 Z"]
WHEEL = dict(cx=870, cy=470, r=42, a0=158, a1=22)     # in front of the driver (seen from the front: on the right)
ROAD = ["M698,640 L718,640 L500,746 L448,746 Z", "M832,640 L812,640 L1030,746 L1082,746 Z",
        "M758,640 L772,640 L778,664 L752,664 Z", "M745,684 L785,684 L798,730 L732,730 Z"]


def arc_d(cx, cy, ry, a0, a1, rx=None):
    rx = rx or ry
    p = lambda a: (cx + rx * math.cos(math.radians(a)), cy - ry * math.sin(math.radians(a)))
    (x0, y0), (x1, y1) = p(a0), p(a1)
    return f"M{x0:.1f},{y0:.1f} A{rx},{ry} 0 0,1 {x1:.1f},{y1:.1f}"


def circle_d(x, y, r):
    return f"M{x - r},{y} a{r},{r} 0 1,0 {2 * r},0 a{r},{r} 0 1,0 {-2 * r},0 Z"


def group(size, visible, scale_of_visible):
    """The transform that puts the logo's centre in the middle of a [size] canvas, [visible] across it."""
    s = scale_of_visible * visible / 860.0      # the logo is ~860 px across, arc and road included
    return s, size / 2 - CENTRE[0] * s, size / 2 - CENTRE[1] * s


def paths(white, mono=False, names=False, hidden=False):
    """The logo as VectorDrawable paths. [mono]: everything one colour (no wheel outline, which needs a 2nd colour)."""
    nm = (lambda n: f' android:name="{n}"') if names else (lambda n: "")
    alpha = ' android:fillAlpha="0"' if hidden else ""
    salpha = ' android:strokeAlpha="0"' if hidden else ""
    out = [f'<path{nm("arc")} android:strokeColor="{white if mono else BLUE}" android:strokeWidth="{ARC["w"]}" '
           f'android:strokeLineCap="round" android:trimPathEnd="{0 if names else 1}" '
           f'android:pathData="{arc_d(ARC["cx"], ARC["cy"], ARC["ry"], ARC["a0"], ARC["a1"], ARC["rx"])}"/>']
    car = " ".join([BODY] + HOLES)
    out.append(f'<path{nm("body")} android:fillColor="{white}" android:fillType="evenOdd"{alpha} android:pathData="{car}"/>')
    for i, m in enumerate(MIRRORS):
        out.append(f'<path{nm(f"mirror{i}")} android:fillColor="{white}"{alpha} android:pathData="{m}"/>')
    people = " ".join([circle_d(*h) for h in HEADS] + SHOULDERS)
    w = WHEEL
    wheel = arc_d(w["cx"], w["cy"], w["r"], w["a0"], w["a1"])
    if not mono:
        out.append(f'<path{nm("people")} android:fillColor="{white}"{alpha} android:pathData="{people}"/>')
        out.append(f'<path{nm("wheelgap")} android:strokeColor="{BG}" android:strokeWidth="22"{salpha} android:pathData="{wheel}"/>')
        out.append(f'<path{nm("wheel")} android:strokeColor="{white}" android:strokeWidth="8" android:strokeLineCap="round"{salpha} android:pathData="{wheel}"/>')
    else:
        out.append(f'<path android:fillColor="{white}" android:pathData="{people}"/>')
    out.append(f'<path{nm("road")} android:fillColor="{white}"{alpha} android:pathData="{" ".join(ROAD)}"/>')
    return out


def vector(size, s, tx, ty, body, extra_ns=False, comment=""):
    ns = '\n    xmlns:aapt="http://schemas.android.com/aapt"' if extra_ns else ""
    inner = "\n        ".join(body)
    return f'''<?xml version="1.0" encoding="utf-8"?>
<!-- Generated by tools/icon/bijrijder_icon.py{comment}. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"{ns}
    android:width="{size}dp" android:height="{size}dp"
    android:viewportWidth="{size}" android:viewportHeight="{size}">
    <group android:scaleX="{s:.5f}" android:scaleY="{s:.5f}" android:translateX="{tx:.3f}" android:translateY="{ty:.3f}">
        {inner}
    </group>
</vector>
'''


def background():
    return f'''<?xml version="1.0" encoding="utf-8"?>
<!-- Generated by tools/icon/bijrijder_icon.py: near-black, a soft glow behind the car. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt"
    android:width="108dp" android:height="108dp"
    android:viewportWidth="108" android:viewportHeight="108">
    <path android:fillColor="{BG}" android:pathData="M0,0 H108 V108 H0 Z"/>
    <path android:pathData="M0,0 H108 V108 H0 Z">
        <aapt:attr name="android:fillColor">
            <gradient android:type="radial" android:centerX="54" android:centerY="56" android:gradientRadius="40">
                <item android:offset="0" android:color="#2BFFFFFF"/>
                <item android:offset="0.55" android:color="#0DFFFFFF"/>
                <item android:offset="1" android:color="#00FFFFFF"/>
            </gradient>
        </aapt:attr>
    </path>
</vector>
'''


# The launch animation (ms): the road rolls in, the car comes up the road towards you, the driver and then the co-driver
# get in, the arc sweeps over and the headlights flash once. Played by Android's launch screen (splash_icon.xml)
# and, when the phone's animations are off, by the app itself (LaunchIntroView, from LogoArt.kt).
SPLASH_MS = 1000
CAR_PIVOT = (765, 480)
TIMELINE = [  # target, property, start, duration, from, to, interpolator
    ("road", "fillAlpha", 0, 320, 0, 1, "linear_out_slow_in"),
    ("roadg", "translateY", 0, 520, -40, 0, "fast_out_slow_in"),
    ("carg", "translateY", 80, 600, -60, 0, "fast_out_slow_in"),
    ("carg", "scaleX", 80, 600, 0.8, 1, "fast_out_slow_in"),
    ("carg", "scaleY", 80, 600, 0.8, 1, "fast_out_slow_in"),
    ("body", "fillAlpha", 80, 300, 0, 1, "linear_out_slow_in"),
    ("mirrors", "fillAlpha", 80, 300, 0, 1, "linear_out_slow_in"),
    ("driver", "fillAlpha", 420, 240, 0, 1, "linear_out_slow_in"),
    ("codriver", "fillAlpha", 560, 240, 0, 1, "linear_out_slow_in"),
    ("wheelgap", "strokeAlpha", 480, 240, 0, 1, "linear_out_slow_in"),
    ("wheel", "strokeAlpha", 480, 240, 0, 1, "linear_out_slow_in"),
    ("arc", "trimPathEnd", 300, 600, 0, 1, "fast_out_slow_in"),
    ("lamps", "fillAlpha", 660, 110, 0, 1, "linear_out_slow_in"),
    ("lamps", "fillAlpha", 800, 200, 1, 0, "fast_out_slow_in"),
]
LAMP = "#5C9DFF"


def splash():
    s, tx, ty = group(240, 160, 0.98)
    a, w = ARC, WHEEL
    wheel = arc_d(w["cx"], w["cy"], w["r"], w["a0"], w["a1"])
    first = {}
    for t, prop, *_rest in TIMELINE:
        first.setdefault((t, prop), _rest[2])
    fa = lambda n: f' android:fillAlpha="{first[(n, "fillAlpha")]:g}"'
    sa = lambda n: f' android:strokeAlpha="{first[(n, "strokeAlpha")]:g}"'
    car_attrs = (f'android:pivotX="{CAR_PIVOT[0]}" android:pivotY="{CAR_PIVOT[1]}" android:scaleX="{first[("carg", "scaleX")]:g}" '
                 f'android:scaleY="{first[("carg", "scaleY")]:g}" android:translateY="{first[("carg", "translateY")]:g}"')
    driver = " ".join([circle_d(*HEADS[0]), SHOULDERS[0]])
    codriver = " ".join([circle_d(*HEADS[1]), SHOULDERS[1]])
    body = f"""<group android:name="roadg" android:translateY="{first[("roadg", "translateY")]:g}">
                <path android:name="road" android:fillColor="#FFFFFF"{fa("road")} android:pathData="{" ".join(ROAD)}"/>
            </group>
            <path android:name="arc" android:strokeColor="{BLUE}" android:strokeWidth="{a["w"]}" android:strokeLineCap="round" android:trimPathEnd="0"
                android:pathData="{arc_d(a["cx"], a["cy"], a["ry"], a["a0"], a["a1"], a["rx"])}"/>
            <group android:name="carg" {car_attrs}>
                <path android:name="body" android:fillColor="#FFFFFF" android:fillType="evenOdd"{fa("body")} android:pathData="{" ".join([BODY] + HOLES)}"/>
                <path android:name="mirrors" android:fillColor="#FFFFFF"{fa("mirrors")} android:pathData="{" ".join(MIRRORS)}"/>
                <path android:name="lamps" android:fillColor="{LAMP}"{fa("lamps")} android:pathData="{HOLES[1]} {HOLES[2]}"/>
                <path android:name="driver" android:fillColor="#FFFFFF"{fa("driver")} android:pathData="{driver}"/>
                <path android:name="codriver" android:fillColor="#FFFFFF"{fa("codriver")} android:pathData="{codriver}"/>
                <path android:name="wheelgap" android:strokeColor="{BG}" android:strokeWidth="22"{sa("wheelgap")} android:pathData="{wheel}"/>
                <path android:name="wheel" android:strokeColor="#FFFFFF" android:strokeWidth="8" android:strokeLineCap="round"{sa("wheel")} android:pathData="{wheel}"/>
            </group>"""
    by = {}
    for t, prop, st, d, v0, v1, i in TIMELINE:
        by.setdefault(t, []).append(
            f'<objectAnimator android:propertyName="{prop}" android:startOffset="{st}" android:duration="{d}" '
            f'android:valueFrom="{v0:g}" android:valueTo="{v1:g}" android:valueType="floatType" '
            f'android:interpolator="@android:interpolator/{i}"/>')
    targets = "\n".join(f'''    <target android:name="{n}">
        <aapt:attr name="android:animation">
            <set android:ordering="together">
                {"\n                ".join(anims)}
            </set>
        </aapt:attr>
    </target>''' for n, anims in by.items())
    return f'''<?xml version="1.0" encoding="utf-8"?>
<!--
  Generated by tools/icon/bijrijder_icon.py. Launch animation ({SPLASH_MS} ms): the road rolls in, the car comes
  up the road towards you, the driver and then the co-driver get in, the blue arc sweeps over, the headlights flash once.
  240dp canvas, the splash icon's 160dp circle. The same timeline plays in LaunchIntroView (LogoArt.kt).
-->
<animated-vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt">
    <aapt:attr name="android:drawable">
        <vector android:width="240dp" android:height="240dp"
            android:viewportWidth="240" android:viewportHeight="240">
            <group android:scaleX="{s:.5f}" android:scaleY="{s:.5f}" android:translateX="{tx:.3f}" android:translateY="{ty:.3f}">
            {body}
            </group>
        </vector>
    </aapt:attr>
{targets}
</animated-vector>
'''


def kotlin():
    """LogoArt.kt: the same shapes and timeline for the app's own drawing of the launch animation."""
    a, w = ARC, WHEEL
    q = lambda x: '"' + x + '"'
    steps = ",\n        ".join(
        f'Step({q(t)}, {q(p)}, {st}, {d}, {v0:g}f, {v1:g}f, {"true" if i == "fast_out_slow_in" else "false"})'
        for t, p, st, d, v0, v1, i in TIMELINE)
    return f'''package com.daand.drivemusic

// Generated by tools/icon/bijrijder_icon.py - edit the shapes and timeline there and re-run.

/** The Bijrijder logo (the owner's design) in its source picture's pixels, and the launch animation's timeline. */
object LogoArt {{
    const val CX = {CENTRE[0]:g}f
    const val CY = {CENTRE[1]:g}f
    /** The logo's width, arc and road included, in its own pixels. */
    const val SPAN = 860f
    /** On the launch screen the logo is this wide (dp), as in splash_icon.xml. */
    const val SPLASH_DP = {0.98 * 160:g}f
    const val SPLASH_MS = {SPLASH_MS}L
    const val CAR_PIVOT_X = {CAR_PIVOT[0]}f
    const val CAR_PIVOT_Y = {CAR_PIVOT[1]}f
    const val BG = 0xFF{BG[1:]}.toInt()
    const val BLUE = 0xFF{BLUE[1:]}.toInt()
    const val LAMP = 0xFF{LAMP[1:]}.toInt()
    const val ARC_WIDTH = {a["w"]}f
    const val ARC = {q(arc_d(a["cx"], a["cy"], a["ry"], a["a0"], a["a1"], a["rx"]))}
    /** Body with the windscreen, lamps and the line under them cut out (even-odd). */
    const val BODY = {q(" ".join([BODY] + HOLES))}
    const val MIRRORS = {q(" ".join(MIRRORS))}
    const val LAMPS = {q(HOLES[1] + " " + HOLES[2])}
    const val DRIVER = {q(circle_d(*HEADS[0]) + " " + SHOULDERS[0])}
    const val CODRIVER = {q(circle_d(*HEADS[1]) + " " + SHOULDERS[1])}
    const val WHEEL = {q(arc_d(w["cx"], w["cy"], w["r"], w["a0"], w["a1"]))}
    const val ROAD = {q(" ".join(ROAD))}

    /** One animated property: [from] to [to] between [start] and start + [dur] ms; [smooth] = fast-out-slow-in. */
    class Step(val target: String, val prop: String, val start: Int, val dur: Int, val from: Float, val to: Float, val smooth: Boolean)

    val STEPS = listOf(
        {steps},
    )
}}
'''


def svg():
    a = ARC; w = WHEEL
    wheel = arc_d(w["cx"], w["cy"], w["r"], w["a0"], w["a1"])
    return (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1536 1024"><defs><radialGradient id="g" cx="765" cy="500" r="420" '
            f'gradientUnits="userSpaceOnUse"><stop offset="0" stop-color="#fff" stop-opacity="0.17"/><stop offset="0.55" '
            f'stop-color="#fff" stop-opacity="0.05"/><stop offset="1" stop-color="#fff" stop-opacity="0"/></radialGradient></defs>'
            f'<rect width="1536" height="1024" fill="{BG}"/><circle cx="765" cy="500" r="420" fill="url(#g)"/>'
            f'<path d="{arc_d(a["cx"], a["cy"], a["ry"], a["a0"], a["a1"], a["rx"])}" stroke="{BLUE}" stroke-width="{a["w"]}" fill="none" stroke-linecap="round"/>'
            f'<path d="{" ".join([BODY] + HOLES)}" fill="#fff" fill-rule="evenodd"/>'
            + "".join(f'<path d="{m}" fill="#fff"/>' for m in MIRRORS)
            + f'<path d="{" ".join([circle_d(*h) for h in HEADS] + SHOULDERS)}" fill="#fff"/>'
            f'<path d="{wheel}" stroke="{BG}" stroke-width="22" fill="none"/><path d="{wheel}" stroke="#fff" stroke-width="8" fill="none" stroke-linecap="round"/>'
            f'<path d="{" ".join(ROAD)}" fill="#fff"/></svg>')


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--svg")
    a = ap.parse_args()
    s, tx, ty = group(108, 72, 0.9)          # the launcher shows the middle 72 of 108; a little margin inside it
    files = {
        "ic_launcher_foreground.xml": vector(108, s, tx, ty, paths("#FFFFFF"), comment=": the owner's car-with-co-driver logo"),
        "ic_launcher_mono.xml": vector(108, s, tx, ty, paths("#FFFFFF", mono=True), comment=": one colour, for themed icons"),
        "ic_launcher_background.xml": background(),
        "splash_icon.xml": splash(),
    }
    ss, stx, sty = group(24, 24, 1.0)
    files["ic_stat_note.xml"] = vector(24, ss, stx, sty, paths("#FFFFFF", mono=True), comment=": status-bar icon, one colour")
    for name, text in files.items():
        with open(os.path.join(RES, name), "w") as f:
            f.write(text)
    with open(os.path.join(RES, "..", "..", "java", "com", "daand", "drivemusic", "LogoArt.kt"), "w") as f:
        f.write(kotlin())
    if a.svg:
        with open(a.svg, "w") as f:
            f.write(svg())


if __name__ == "__main__":
    main()
