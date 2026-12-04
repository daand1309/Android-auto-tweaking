"""Adds a ground-plane mapping per frame to anchors.json, so the app can draw anything on the ground (the
parking bay, the road) at every angle - not only the road lines anchors.py sampled.

    python3 ground.py ../../app/src/main/assets/car3d/anchors.json

The camera is a pinhole, so ground points (x, y, z = 0, model units, front = -y) map to the cropped frame
(0..1) by a 3x3 homography: [u, v, w] = H [x, y, 1], frame point (u/w, v/w), in front of the camera when
w > 0. It is fitted to the road samples anchors.py already projected through Blender's camera (about 100
points a frame); the script prints the worst error so a bad fit can't slip in."""
import json, sys
import numpy as np


def fit(src, dst):
    a = []
    for (x, y), (u, v) in zip(src, dst):
        a.append([x, y, 1, 0, 0, 0, -u * x, -u * y, -u])
        a.append([0, 0, 0, x, y, 1, -v * x, -v * y, -v])
    h = np.linalg.svd(np.array(a))[2][-1].reshape(3, 3)
    return h / h[2, 2]   # w = 1 under the car (the origin is always in front of the camera)


def main(path):
    d = json.load(open(path))
    r = d["road"]
    out, worst = [], 0.0
    for frame in r["frames"]:
        src, dst = [], []
        for li, line in enumerate(frame):
            for yi, p in enumerate(line):
                if p is not None:
                    src.append((r["x"][li], r["y"][yi])); dst.append(p)
        h = fit(src, dst)
        for (x, y), (u, v) in zip(src, dst):
            w = h @ [x, y, 1]
            worst = max(worst, abs(w[0] / w[2] - u), abs(w[1] / w[2] - v))
        out.append([round(float(c), 7) for c in h.flatten()])
    if worst > 0.003:
        sys.exit("ground fit off by %.4f of the frame - not written" % worst)
    d["ground"] = out
    json.dump(d, open(path, "w"), separators=(",", ":"))
    print("ground mapping for %d frames, worst error %.5f of the frame" % (len(out), worst))


if __name__ == "__main__":
    main(sys.argv[1])
