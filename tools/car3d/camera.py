"""The full camera of every turntable frame, so the app can draw things with height (buildings) round the car.

    python camera.py model.glb ../../app/src/main/assets/car3d/anchors.json

Run with the same Blender (bpy) and model as render.py. For each frame angle it projects a 3D grid of points
(model units, the car's frame: front = -y, left = +x, up = z, ground z = 0) through Blender's camera into the
cropped frame (0..1, like anchors.py) and fits a 3x4 projection: [u, v, w] = P [x, y, z, 1], frame point
(u / w, v / w), in front of the camera when w > 0; scaled so w = 1 at the car's centre on the ground (the
same scale as "ground"). Adds it to anchors.json as "camera": [[12 floats] x 72] and prints the worst error,
and checks it agrees with "ground" (ground.py) at z = 0."""
import json, math, sys, os
import numpy as np
import bpy, mathutils
from bpy_extras.object_utils import world_to_camera_view
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import render

CROP = (17, 83, 703, 405)


def fit(src, dst):
    a = []
    for (x, y, z), (u, v) in zip(src, dst):
        a.append([x, y, z, 1, 0, 0, 0, 0, -u * x, -u * y, -u * z, -u])
        a.append([0, 0, 0, 0, x, y, z, 1, -v * x, -v * y, -v * z, -v])
    p = np.linalg.svd(np.array(a))[2][-1].reshape(3, 4)
    return p / p[2, 3]          # w = 1 at the origin (the car's centre on the ground)


def main(glb, path):
    pivot = render.build(glb)
    sc = bpy.context.scene
    cam = sc.camera
    d = json.load(open(path))
    out, worst, worst_ground = [], 0.0, 0.0
    grid = [(x, y, z) for x in np.linspace(-3, 3, 7) for y in np.linspace(-3, 3, 7) for z in (0.0, 0.5, 1.5, 3.0)]
    for i, a in enumerate(range(0, 360, 5)):
        pivot.rotation_euler = (0, 0, math.radians(a))
        bpy.context.view_layer.update()
        src, dst = [], []
        for p in grid:
            v = world_to_camera_view(sc, cam, mathutils.Vector(p))
            if v.z <= 0.3: continue                      # behind or right at the camera
            px, py = v.x * sc.render.resolution_x, (1 - v.y) * sc.render.resolution_y
            src.append(p); dst.append(((px - CROP[0]) / (CROP[2] - CROP[0]), (py - CROP[1]) / (CROP[3] - CROP[1])))
        P = fit(src, dst)
        for (x, y, z), (u, v) in zip(src, dst):
            q = P @ [x, y, z, 1]
            worst = max(worst, abs(q[0] / q[2] - u), abs(q[1] / q[2] - v))
        H = np.array(d["ground"][i]).reshape(3, 3)
        for x, y in ((0.4, -0.6), (-0.4, 0.6), (1.0, -1.5), (-1.2, 0.3)):
            g = H @ [x, y, 1]; q = P @ [x, y, 0, 1]
            worst_ground = max(worst_ground, abs(g[0] / g[2] - q[0] / q[2]), abs(g[1] / g[2] - q[1] / q[2]))
        out.append([round(float(c), 7) for c in P.flatten()])
    print("camera for %d frames, worst error %.5f, against ground %.5f (of the frame)" % (len(out), worst, worst_ground))
    if worst > 0.002 or worst_ground > 0.004:
        sys.exit("camera fit off - not written")
    d["camera"] = out
    json.dump(d, open(path, "w"), separators=(",", ":"))


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
