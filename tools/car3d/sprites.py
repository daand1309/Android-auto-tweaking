"""Turns doors.py's renders into the app's door overlays: for every part and angle, only what changed against
the shut car (the frame the app already shows), cropped tight, as a small WebP with alpha.

    python3 sprites.py renders_dir ../../app/src/main/assets/car3d

Reads renders_dir/<part>_100/f_<angle>.png (open, all 72 angles) and renders_dir/<part>_<step>/f_<angle>.png
(the opening steps at the part's show angle), compares them with car3d/f_<angle>.webp after the same crop and
scale as the base frames (README: CROP, 600 px wide), and writes car3d/doors/<part>_<frame>.webp,
car3d/doors/<part>_s<percent>.webp and car3d/doors.json:

    {"w": 600, "h": 282, "parts": {"fl": {"show": 6, "open": [[x, y, w, h] | null, ...72],
                                          "steps": [[step, x, y, w, h], ...]}, ...}}

x, y, w, h are 0..1 of the frame; null = nothing changed at that angle (the part is out of sight)."""
import json, os, sys
import numpy as np
from PIL import Image, ImageFilter

CROP = (17, 83, 703, 405)
PARTS = ["fl", "fr", "rl", "rr", "bonnet", "tailgate"]
# A pixel counts as changed above this (0..255, colour premultiplied, or alpha): over the WebP and render noise.
THRESHOLD = 14
# Changed regions smaller than this many pixels (in the 600 px frame) are noise, not the part.
MIN_PIXELS = 40


def load_base(car3d, angle):
    return Image.open(os.path.join(car3d, "f_%03d.webp" % angle)).convert("RGBA")


def to_frame(png, size):
    return Image.open(png).convert("RGBA").crop(CROP).resize(size, Image.LANCZOS)


def sprite(open_img, base):
    """The changed pixels of open_img over base: (RGBA image cropped, box in px) or None."""
    o = np.asarray(open_img).astype(np.float32); b = np.asarray(base).astype(np.float32)
    # The render only covers a region round the part (doors.py's border): outside what it drew, nothing changed.
    drawn = o[..., 3] > 0
    if not drawn.any(): return None
    ys, xs = np.where(drawn)
    # Less a few pixels: at the region's edge the render blends with nothing (a faint line otherwise).
    e = 4
    region = np.zeros(drawn.shape, bool); region[ys.min() + e:ys.max() + 1 - e, xs.min() + e:xs.max() + 1 - e] = True
    po = o[..., :3] * o[..., 3:4] / 255; pb = b[..., :3] * b[..., 3:4] / 255
    diff = np.maximum(np.abs(po - pb).max(axis=2), np.abs(o[..., 3] - b[..., 3]))
    # The car itself, not its shadow: a shadow that changes shape would be cut off at the region's edge.
    solid = np.maximum(o[..., 3], b[..., 3]) > 235
    mask = (diff > THRESHOLD) & region & solid
    if mask.sum() < MIN_PIXELS: return None
    # Grow it a little and soften the edge, so the overlay blends into the frame underneath.
    m = Image.fromarray((mask * 255).astype(np.uint8)).filter(ImageFilter.MaxFilter(5)).filter(ImageFilter.GaussianBlur(1.2))
    m = np.asarray(m).astype(np.float32) / 255 * region
    # Where the render is see-through but the shut car wasn't (nothing behind a moved panel), show the shut
    # car's colour darkened instead of a hole: the overlay can only paint over the frame, not erase it.
    hole = (o[..., 3] < b[..., 3] - 40) & mask
    rgb = o[..., :3].copy(); a = o[..., 3].copy()
    rgb[hole] = b[..., :3][hole] * 0.35; a[hole] = b[..., 3][hole]
    alpha = a * m
    out = np.dstack([rgb, alpha]).clip(0, 255).astype(np.uint8)
    ys, xs = np.where(alpha > 2)
    if len(xs) == 0: return None
    box = (int(xs.min()), int(ys.min()), int(xs.max()) + 1, int(ys.max()) + 1)
    return Image.fromarray(out, "RGBA").crop(box), box, int(hole.sum())


def main(renders, car3d):
    size = load_base(car3d, 0).size
    os.makedirs(os.path.join(car3d, "doors"), exist_ok=True)
    norm = lambda box: [round(box[0] / size[0], 5), round(box[1] / size[1], 5),
                        round((box[2] - box[0]) / size[0], 5), round((box[3] - box[1]) / size[1], 5)]
    data = {"w": size[0], "h": size[1], "parts": {}}
    total, holes = 0, 0
    for part in PARTS:
        entry = {"open": [], "steps": []}
        for frame in range(72):
            png = os.path.join(renders, "%s_100" % part, "f_%03d.png" % (frame * 5))
            r = sprite(to_frame(png, size), load_base(car3d, frame * 5)) if os.path.exists(png) else None
            if r is None: entry["open"].append(None); continue
            img, box, hole = r; holes += hole
            f = os.path.join(car3d, "doors", "%s_%02d.webp" % (part, frame))
            img.save(f, "WEBP", quality=82, method=6); total += os.path.getsize(f)
            entry["open"].append(norm(box))
        steps = sorted(d for d in os.listdir(renders) if d.startswith(part + "_") and d != part + "_100")
        for k, d in enumerate(steps, 1):
            pngs = [p for p in os.listdir(os.path.join(renders, d)) if p.endswith(".png")]
            if len(pngs) != 1: continue
            angle = int(pngs[0][2:5]); entry["show"] = angle // 5
            r = sprite(to_frame(os.path.join(renders, d, pngs[0]), size), load_base(car3d, angle))
            if r is None: continue
            img, box, _ = r
            f = os.path.join(car3d, "doors", "%s_s%s.webp" % (part, d.split("_")[1]))   # fl_s045.webp = 45 % open
            img.save(f, "WEBP", quality=82, method=6); total += os.path.getsize(f)
            entry["steps"].append([int(d.split("_")[1]) / 100.0] + norm(box))
        data["parts"][part] = entry
        print(part, "open at", sum(1 for e in entry["open"] if e), "angles,", len(entry["steps"]), "steps, show frame", entry.get("show"))
    json.dump(data, open(os.path.join(car3d, "doors.json"), "w"), separators=(",", ":"))
    print("sprites %.0f KB, see-through pixels patched: %d" % (total / 1024, holes))


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
