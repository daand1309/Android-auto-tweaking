"""Where three spots on the car land in each turntable frame, for the live labels in Drive Mode.

Run with the same Blender (bpy) and model as render.py:
    python anchors.py model.glb ../../app/src/main/assets/car3d/anchors.json
For each frame angle (0, 5, ... 355) it projects the spot through the camera, maps it into the cropped
frame (CROP below - the box the frames were cut to) as 0..1 of the frame's width/height, and checks
whether the car itself hides the spot (a ray from the camera hits the body first)."""
import sys, os, json, math, bpy, mathutils
from bpy_extras.object_utils import world_to_camera_view
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import render

# The box every frame was cropped to, in the 720x405 render (see README: alpha > 70, 10 px margin).
CROP = (17, 83, 703, 405)
# Spots in the model's own coordinates (front of the car towards -y; body 1.09 long, roof at 0.407).
SPOTS = {
    "bonnet": (0.0, -0.38, 0.283),    # middle of the bonnet: engine temperature, battery
    "roof": (0.0, 0.08, 0.407),       # roof: outside temperature
    "rear": (0.0, 0.535, 0.30),       # tailgate: fuel and range
    # Lamps (from the model's hlglass1 / tailight1 / brklight1 parts), lit when the car is powered.
    "head_l": (-0.17, -0.50, 0.221), "head_r": (0.17, -0.50, 0.221),
    "tail_l": (-0.18, 0.512, 0.255), "tail_r": (0.18, 0.512, 0.255),
    "brake_high": (0.0, 0.434, 0.372),
}
# Which way a lamp shines: its glow is brightest when it points at the camera (4th value, 0..1).
FACING = {
    "head_l": (-0.35, -1, 0.1), "head_r": (0.35, -1, 0.1),
    "tail_l": (-0.35, 1, 0.05), "tail_r": (0.35, 1, 0.05), "brake_high": (0, 1, 0.3),
}

def main(glb, out):
    pivot = render.build(glb)
    sc = bpy.context.scene
    cam = sc.camera
    res = {k: [] for k in SPOTS}
    for a in range(0, 360, 5):
        pivot.rotation_euler = (0, 0, math.radians(a))
        bpy.context.view_layer.update()
        deps = bpy.context.evaluated_depsgraph_get()
        eye = cam.matrix_world.translation
        for k, p in SPOTS.items():
            p = mathutils.Vector(p)
            v = world_to_camera_view(sc, cam, p)
            px, py = v.x * sc.render.resolution_x, (1 - v.y) * sc.render.resolution_y
            x = (px - CROP[0]) / (CROP[2] - CROP[0]); y = (py - CROP[1]) / (CROP[3] - CROP[1])
            d = p - eye
            hit, loc, *_ = sc.ray_cast(deps, eye, d.normalized(), distance=d.length + 1)
            seen = (not hit) or (loc - eye).length >= d.length - 0.03
            e = [round(x, 4), round(y, 4), 1 if seen else 0]
            if k in FACING:
                n = mathutils.Vector(FACING[k]).normalized()
                e.append(round(max(0.0, n.dot((eye - p).normalized())), 3))
            res[k].append(e)
    with open(out, "w") as f:
        json.dump({"angles": list(range(0, 360, 5)), "spots": res}, f, separators=(",", ":"))
    print("wrote", out, {k: sum(e[2] for e in v) for k, v in res.items()})

if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
