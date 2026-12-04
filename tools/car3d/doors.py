"""Opening doors for the turntable: each door, the bonnet and the tailgate hinged and rendered open.

Run with the same Blender (bpy) and model as render.py:
    python doors.py model.glb out_dir parts angles [steps]
e.g. python doors.py asx.glb out fl,fr 0,5,10 1.0       (fully open, at those angles)
     python doors.py asx.glb out fl 300 0.25,0.5,0.75   (the opening steps at the door's show angle)
     python doors.py asx.glb out none 0,5,10            (everything shut: the base frames, same scene)

Writes out_dir/<part>_<step*100>/f_<angle>.png (or out_dir/shut/f_<angle>.png). sprites.py then keeps only
what changed against the shut frame and writes the app's overlay sprites.

The model's front is -y with z up, so the car's own left (the driver's side, left-hand drive) is +x.
Mesh names are the model's own (see the README's model id); each group moves around one hinge."""
import sys, os, math, bpy, mathutils
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import render

# part -> meshes (door skin, window frame trim, glass, handle; the front doors carry the mirror).
PARTS = {
    "fl": ["Geom3D.005", "Geom3D.006", "Geom3D.007", "Geom3D.008", "Geom3D.009",
           "Geom3D", "Geom3D.001", "Geom3D.002", "Geom3D.003", "Geom3D.004"],
    "rl": ["Geom3D.010", "Geom3D.011", "Geom3D.012", "Geom3D.013", "Geom3D.014"],
    "fr": ["Geom3D.080", "Geom3D.081", "Geom3D.082", "Geom3D.083", "Geom3D.084",
           "Geom3D.075", "Geom3D.076", "Geom3D.077", "Geom3D.078", "Geom3D.079"],
    "rr": ["Geom3D.085", "Geom3D.086", "Geom3D.087", "Geom3D.088", "Geom3D.089"],
    "bonnet": ["Geom3D.015", "Geom3D.090"],
    "tailgate": ["Geom3D.052", "Geom3D.127", "Geom3D.054", "Geom3D.129", "Geom3D.053", "Geom3D.128",
                 "Geom3D.055", "Geom3D.130", "Geom3D.056", "Geom3D.131", "Geom3D.074"],
}
# How far each opens (degrees) and around which axis; the hinge point comes from the group's bounding box.
OPEN = {"fl": -62, "rl": -62, "fr": 62, "rr": 62, "bonnet": -42, "tailgate": 72}


def bbox(objs):
    mn = mathutils.Vector((1e9,) * 3); mx = -mn
    for o in objs:
        for v in o.bound_box:
            w = o.matrix_world @ mathutils.Vector(v)
            mn = mathutils.Vector(map(min, mn, w)); mx = mathutils.Vector(map(max, mx, w))
    return mn, mx


def cabin():
    """A dark cabin behind the doors: the low-poly model is hollow, an open door would show straight through."""
    m = bpy.data.materials.new("cabin"); m.use_nodes = True
    p = next(n for n in m.node_tree.nodes if n.type == 'BSDF_PRINCIPLED')
    p.inputs['Base Color'].default_value = (0.025, 0.025, 0.028, 1); p.inputs['Roughness'].default_value = 0.8
    # Inside the glass everywhere (the windows lean in, the windscreen starts at y -0.27): x +-0.16,
    # y -0.12..0.38, z 0.09..0.30.
    bpy.ops.mesh.primitive_cube_add(size=1, location=(0, 0.13, 0.195))
    c = bpy.context.object; c.name = "cabin"; c.scale = (0.32, 0.50, 0.21); c.data.materials.append(m); c["inside"] = "cabin"
    # The engine bay under the bonnet, and the boot behind the rear seats: dark, not hollow.
    # Below the bonnet line and behind the headlights (y -0.53..-0.43, z 0.20-0.25): x +-0.15, y -0.44..-0.28.
    bpy.ops.mesh.primitive_cube_add(size=1, location=(0, -0.36, 0.155))
    o = bpy.context.object; o.name = "engine_bay"; o.scale = (0.30, 0.16, 0.11); o.data.materials.append(m); o["inside"] = "engine_bay"
    bpy.ops.mesh.primitive_cube_add(size=1, location=(0, 0.37, 0.17))
    o = bpy.context.object; o.name = "boot"; o.scale = (0.30, 0.12, 0.16); o.data.materials.append(m); o["inside"] = "boot"
    # Seat-ish shapes so it doesn't read as a black box: two front seats and a rear bench, a touch lighter.
    s = bpy.data.materials.new("seat"); s.use_nodes = True
    ps = next(n for n in s.node_tree.nodes if n.type == 'BSDF_PRINCIPLED')
    ps.inputs['Base Color'].default_value = (0.06, 0.06, 0.065, 1); ps.inputs['Roughness'].default_value = 0.7
    for loc, sc in (((0.08, -0.02, 0.17), (0.11, 0.12, 0.04)), ((-0.08, -0.02, 0.17), (0.11, 0.12, 0.04)),
                    ((0.08, 0.05, 0.23), (0.11, 0.03, 0.13)), ((-0.08, 0.05, 0.23), (0.11, 0.03, 0.13)),
                    ((0, 0.22, 0.17), (0.30, 0.12, 0.04)), ((0, 0.29, 0.23), (0.30, 0.03, 0.12))):
        bpy.ops.mesh.primitive_cube_add(size=1, location=loc)
        o = bpy.context.object; o.scale = sc; o.data.materials.append(s); o["inside"] = "cabin"


def hinges():
    """One empty per part at its hinge; the part's meshes parented to it. Returns part -> (empty, axis index)."""
    sc = bpy.context.scene
    out = {}
    for part, names in PARTS.items():
        objs = [sc.objects[n] for n in names if n in sc.objects]
        mn, mx = bbox(objs)
        if part in ("fl", "rl"): at, axis = (mx.x - 0.01, mn.y + 0.01, (mn.z + mx.z) / 2), 2    # front edge, outer side
        elif part in ("fr", "rr"): at, axis = (mn.x + 0.01, mn.y + 0.01, (mn.z + mx.z) / 2), 2
        elif part == "bonnet": at, axis = (0.0, mx.y, mx.z), 0                                  # by the windscreen
        else: at, axis = (0.0, mn.y + 0.01, mx.z), 0                                             # tailgate: roof edge
        e = bpy.data.objects.new("hinge_" + part, None); sc.collection.objects.link(e)
        e.location = at
        bpy.context.view_layer.update()
        for o in objs:
            o.parent = e
            o.matrix_parent_inverse = e.matrix_world.inverted()
        out[part] = (e, axis)
    return out


def border(sc, part, hs):
    """Sets the render region to the part's box, shut and open, and that box dropped to the ground."""
    from bpy_extras.object_utils import world_to_camera_view
    e, axis = hs[part]
    objs = [o for o in sc.objects if o.parent == e]
    bpy.context.view_layer.update()
    corners = []
    keep = tuple(e.rotation_euler)
    for r in (0.0, OPEN[part]):
        rot = [0.0, 0.0, 0.0]; rot[axis] = math.radians(r); e.rotation_euler = rot
        bpy.context.view_layer.update()
        mn, mx = bbox(objs)
        for x in (mn.x, mx.x):
            for y in (mn.y, mx.y):
                for z in (mn.z, mx.z, 0.0):
                    corners.append(mathutils.Vector((x, y, z)))
    e.rotation_euler = keep
    bpy.context.view_layer.update()
    vs = [world_to_camera_view(sc, sc.camera, c) for c in corners]
    m = 0.05
    sc.render.border_min_x = max(0.0, min(v.x for v in vs) - m); sc.render.border_max_x = min(1.0, max(v.x for v in vs) + m)
    sc.render.border_min_y = max(0.0, min(v.y for v in vs) - m); sc.render.border_max_y = min(1.0, max(v.y for v in vs) + m)


def main(glb, out, parts, angles, steps):
    pivot = render.build(glb)
    cabin()
    hs = hinges()
    sc = bpy.context.scene
    sc.cycles.samples = int(os.environ.get("SAMPLES", sc.cycles.samples))
    todo = [("shut", None, 0.0)] if parts == ["none"] else [(p, p, s) for p in parts for s in steps]
    for name, part, step in todo:
        for p, (e, axis) in hs.items():
            r = [0.0, 0.0, 0.0]
            if p == part: r[axis] = math.radians(OPEN[p] * step)
            e.rotation_euler = r
        # Only the inside this part opens onto: through the low-poly model's gaps the boxes would change how
        # the rest of the (shut) car looks, and the overlay would then repaint more than the part.
        inside = {"bonnet": "engine_bay", "tailgate": "boot"}.get(part, "cabin" if part else None)
        for o in sc.objects:
            if o.get("inside"): o.hide_render = o.get("inside") != inside
        d = os.path.join(out, name if part is None else "%s_%03d" % (part, round(step * 100)))
        os.makedirs(d, exist_ok=True)
        for a in angles:
            f = os.path.join(d, "f_%03d.png" % int(a))
            if os.path.exists(f): continue      # resumable
            pivot.rotation_euler = (0, 0, math.radians(a))
            # Only the part, where it was and where it is, and its shadow on the ground: the rest of the frame
            # stays as the shut car (sprites.py only keeps what changed) - about 4x quicker than a whole frame.
            sc.render.use_border = part is not None
            sc.render.use_crop_to_border = False
            if part is not None: border(sc, part, hs)
            sc.render.filepath = f
            bpy.ops.render.render(write_still=True)
            print("rendered", name, part, step, a, flush=True)


if __name__ == "__main__":
    glb, out, parts, angles = sys.argv[1], sys.argv[2], sys.argv[3].split(","), [float(a) for a in sys.argv[4].split(",")]
    steps = [float(s) for s in sys.argv[5].split(",")] if len(sys.argv) > 5 else [1.0]
    main(glb, out, parts, angles, steps)
