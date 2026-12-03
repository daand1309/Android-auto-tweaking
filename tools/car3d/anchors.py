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
            res[k].append([round(x, 4), round(y, 4), 1 if seen else 0])
    with open(out, "w") as f:
        json.dump({"angles": list(range(0, 360, 5)), "spots": res}, f, separators=(",", ":"))
    print("wrote", out, {k: sum(e[2] for e in v) for k, v in res.items()})

if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
