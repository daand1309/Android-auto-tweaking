"""Blender scene for the ASX turntable: the 3D Warehouse 2011 ASX/RVR/Outlander Sport low-poly model,
tuned to the owner's car (titanium grey, no roof rails, dark glass), studio lit, transparent background."""
import bpy, math, mathutils, sys, os

def build(glb):
    bpy.ops.wm.read_factory_settings(use_empty=True)
    bpy.ops.import_scene.gltf(filepath=glb)
    sc = bpy.context.scene
    # Bake every part's placement (incl. the mirrored half's negative scale) into its own mesh, then point
    # all faces outward - SketchUp exports and mirrored halves otherwise render black from one side.
    import bmesh
    bpy.context.view_layer.update()
    for o in [o for o in sc.objects if o.type == 'MESH']:
        mw = o.matrix_world.copy()
        if o.data.users > 1: o.data = o.data.copy()
        o.parent = None
        o.data.transform(mw)
        if mw.determinant() < 0: o.data.flip_normals()
        o.matrix_world = mathutils.Matrix.Identity(4)
        # Drop the imported custom normals (they stay inverted on the mirrored half), then recompute.
        if o.data.has_custom_normals:
            with bpy.context.temp_override(object=o, active_object=o, selected_objects=[o]):
                bpy.ops.mesh.customdata_custom_splitnormals_clear()
        bm = bmesh.new(); bm.from_mesh(o.data)
        bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
        # Smooth the panels, keep edges sharper than 35 degrees crisp (door lines, lights, grille).
        sharp = math.radians(35)
        for f in bm.faces: f.smooth = True
        for e in bm.edges:
            if not e.is_manifold or e.calc_face_angle(0.0) > sharp: e.smooth = False
        bm.to_mesh(o.data); bm.free(); o.data.update()
    for o in [o for o in sc.objects if o.type != 'MESH']: bpy.data.objects.remove(o, do_unlink=True)
    bpy.context.view_layer.update()
    # The owner's car has no roof rails.
    for name in ("Geom3D.071", "Geom3D.146"):
        o = bpy.data.objects.get(name)
        if o: bpy.data.objects.remove(o, do_unlink=True)
    def principled(m):
        for n in m.node_tree.nodes:
            if n.type == 'BSDF_PRINCIPLED': return n
    def setm(name, color=None, metal=None, rough=None, coat=None):
        m = bpy.data.materials.get(name)
        if not m: return
        p = principled(m)
        if not p: return
        if color: p.inputs['Base Color'].default_value = (*color, 1)
        if metal is not None: p.inputs['Metallic'].default_value = metal
        if rough is not None: p.inputs['Roughness'].default_value = rough
        p.inputs['Alpha'].default_value = 1.0   # solid: glass in the model was see-through to white faces
        if coat is not None and 'Coat Weight' in p.inputs: p.inputs['Coat Weight'].default_value = coat; p.inputs['Coat Roughness'].default_value = 0.03
    # Titanium grey metallic (photos: ~#8B8E92) - linear values. The model's paint is light blue, and more
    # materials than "body1" carry it: repaint every material of that blue.
    PAINT = dict(color=(0.135, 0.14, 0.148), metal=0.65, rough=0.34, coat=0.6)
    for m in bpy.data.materials:
        p = principled(m) if m.node_tree else None
        if not p: continue
        r, g, b, _ = p.inputs['Base Color'].default_value
        if b > 0.45 and b > r + 0.25 and g > r + 0.15:   # the model's light blue (0.22, 0.56, 0.74)
            print("repainted", m.name, flush=True)
            setm(m.name, **PAINT)
    setm("window1", (0.012, 0.013, 0.016), metal=0.0, rough=0.04, coat=1.0)
    for m in bpy.data.materials:
        if hasattr(m, "surface_render_method"): m.surface_render_method = 'DITHERED'
        if hasattr(m, "blend_method"): m.blend_method = 'OPAQUE'
    for m in bpy.data.materials:   # every material opaque (the model's glass had alpha < 1)
        p = principled(m) if m.node_tree else None
        if p:
            p.inputs['Alpha'].default_value = 1.0
            # The import set IOR 1000 (a mirror) and a tinted specular on every material: the car mostly
            # reflected its surroundings, in the model's blue. Real-world values instead.
            p.inputs['IOR'].default_value = 1.5
            p.inputs['Specular Tint'].default_value = (1, 1, 1, 1)
    setm("hlglass1", (0.05, 0.05, 0.06), metal=0.2, rough=0.05)
    setm("rim1", (0.62, 0.63, 0.65), metal=1.0, rough=0.22)
    setm("*5", (0.018, 0.018, 0.02), metal=0.0, rough=0.6)          # black trim, tyres
    setm("black1", (0.012, 0.012, 0.014), metal=0.0, rough=0.55)
    setm("tailight1", (0.45, 0.01, 0.01), rough=0.12, coat=1.0)
    setm("tlglass1", (0.5, 0.02, 0.02), rough=0.08, coat=1.0)
    # Centre the car on the origin, on the ground.
    meshes = [o for o in sc.objects if o.type == 'MESH']
    mn = mathutils.Vector((1e9,)*3); mx = -mn
    for o in meshes:
        for v in o.bound_box:
            w = o.matrix_world @ mathutils.Vector(v); mn = mathutils.Vector(map(min, mn, w)); mx = mathutils.Vector(map(max, mx, w))
    c = (mn + mx) / 2
    shift = mathutils.Matrix.Translation((-c.x, -c.y, -mn.z))
    for o in meshes: o.data.transform(shift); o.data.update()
    bpy.context.view_layer.update()
    size = mx - mn
    # Ground: shadow only.
    bpy.ops.mesh.primitive_plane_add(size=6)
    g = bpy.context.object; g.is_shadow_catcher = True
    # Studio light: big soft key, fill, rim, and a light grey world for reflections.
    def area(name, loc, energy, size_, rot):
        bpy.ops.object.light_add(type='AREA', location=loc)
        l = bpy.context.object; l.name = name; l.data.energy = energy; l.data.size = size_
        l.rotation_euler = rot
    area("key", (1.2, -1.2, 1.6), 75, 1.6, (math.radians(45), 0, math.radians(45)))
    area("fill", (-1.4, -0.4, 1.0), 45, 2.0, (math.radians(60), 0, math.radians(-75)))
    area("top", (0, 0, 2.2), 14, 2.5, (0, 0, 0))
    area("rim", (0, 1.6, 0.9), 60, 1.5, (math.radians(-60), 0, math.radians(180)))
    w = bpy.data.worlds.new("w"); sc.world = w
    bg = w.node_tree.nodes["Background"]; bg.inputs[0].default_value = (0.5, 0.5, 0.5, 1); bg.inputs[1].default_value = 0.22
    # Camera orbiting the car: slightly above, 3/4 lens.
    cam_data = bpy.data.cameras.new("cam"); cam_data.lens = 55
    cam = bpy.data.objects.new("cam", cam_data); sc.collection.objects.link(cam); sc.camera = cam
    pivot = bpy.data.objects.new("pivot", None); sc.collection.objects.link(pivot)
    pivot.location = (0, 0, size.z * 0.45)
    cam.parent = pivot
    dist = max(size.x, size.y) * 2.4
    cam.location = (0, -dist, dist * 0.27)
    cam.rotation_euler = (math.radians(90 - math.degrees(math.atan(0.27))), 0, 0)
    # Render settings.
    sc.render.engine = 'CYCLES'
    sc.cycles.device = 'CPU'; sc.cycles.samples = 48; sc.cycles.use_denoising = True
    sc.render.film_transparent = True
    sc.render.resolution_x, sc.render.resolution_y = 720, 405
    sc.render.image_settings.file_format = 'PNG'; sc.render.image_settings.color_mode = 'RGBA'
    sc.view_settings.view_transform = 'AgX'; sc.view_settings.look = 'AgX - Medium High Contrast'
    polish(sc)
    return pivot

def polish(sc):
    """Second pass, after the owner saw the first frames ("the windshield looks off"): the glass mirrored the
    studio lights as white panels, roof and bonnet mirrored the fill and rim lights, and the low-poly paint
    showed facets."""
    import bmesh
    def principled(m): return next(n for n in m.node_tree.nodes if n.type == 'BSDF_PRINCIPLED')
    def users(mat): return [o for o in sc.objects if o.type == 'MESH' and any(s.material == mat for s in o.material_slots)]
    def smooth(objs, max_deg):
        for o in objs:
            bm = bmesh.new(); bm.from_mesh(o.data)
            for e in bm.edges:
                if e.is_manifold and e.calc_face_angle(0.0) < math.radians(max_deg): e.smooth = True
            bm.to_mesh(o.data); bm.free()
    win, body = bpy.data.materials["window1"], bpy.data.materials["body1"]
    smooth(users(win), 180)    # glass: one smooth sheet
    smooth(users(body), 55)    # paint: smooth panels, door lines and creases stay crisp
    p = principled(win)
    p.inputs['Base Color'].default_value = (0.02, 0.022, 0.026, 1)
    p.inputs['Roughness'].default_value = 0.12
    p.inputs['Coat Weight'].default_value = 0.0
    g = principled(bpy.data.materials["grille1"])   # the grille surround is chrome
    g.inputs['Metallic'].default_value = 1.0; g.inputs['Roughness'].default_value = 0.18
    # Light linking: the studio lights don't light the glass at all; it only reflects the soft "sky".
    glass = bpy.data.collections.new("glass")
    for o in users(win): glass.objects.link(o)
    for o in sc.objects:
        if o.type == 'LIGHT':
            o.light_linking.receiver_collection = glass
            for co in glass.collection_objects: co.light_linking.link_state = 'EXCLUDE'
    for name in ("top", "fill", "rim"): sc.objects[name].visible_glossy = False   # white sheets on roof/bonnet
    # A soft studio sky for reflections: light above, dark at the horizon.
    nt = sc.world.node_tree
    tc = nt.nodes.new('ShaderNodeTexCoord'); sep = nt.nodes.new('ShaderNodeSeparateXYZ'); ramp = nt.nodes.new('ShaderNodeValToRGB')
    nt.links.new(tc.outputs['Generated'], sep.inputs[0]); nt.links.new(sep.outputs['Z'], ramp.inputs[0])
    ramp.color_ramp.elements[0].position = 0.5; ramp.color_ramp.elements[0].color = (0.05, 0.05, 0.055, 1)
    ramp.color_ramp.elements[1].position = 0.75; ramp.color_ramp.elements[1].color = (0.45, 0.45, 0.47, 1)
    bg = nt.nodes["Background"]; nt.links.new(ramp.outputs[0], bg.inputs[0]); bg.inputs[1].default_value = 0.3

if __name__ == "__main__":
    glb, out, angles = sys.argv[1], sys.argv[2], [float(a) for a in sys.argv[3].split(",")]
    pivot = build(glb)
    os.makedirs(out, exist_ok=True)
    for a in angles:
        pivot.rotation_euler = (0, 0, math.radians(a))
        bpy.context.scene.render.filepath = os.path.join(out, "f_%03d.png" % int(a))
        bpy.ops.render.render(write_still=True)
        print("rendered", a, flush=True)
