# The 3D car (assets/car3d)

72 frames, 5 degrees apart, of the owner's car for the car screen (`Car3DView`). Rendered here, not in the
app: the app only ships the images (~1.8 MB), no 3D engine and no model file.

**Model:** "2011 Mitsubishi Outlander Sport/RVR/ASX (Low Poly)" by Humberto Añez, SketchUp 3D Warehouse
(id `318cd080dba5dc4a94db926ad0cd7381`, GLB download). Not stored in this repository - download it again:

    curl -L -o asx.glb "https://3dwarehouse.sketchup.com/warehouse/v1.0/entities/318cd080dba5dc4a94db926ad0cd7381/binaries/glb?download=true"

**Tuned to the owner's car** (2010-2012 ASX, titanium grey, no roof rails) by `render.py`:
- every face pointed outward (the mirrored half and SketchUp faces rendered black), placements baked in,
  imported custom normals dropped, panels smoothed with edges over 35 degrees kept sharp;
- the import's IOR 1000 and blue specular tint replaced by real values (the car was a blue mirror);
- paint titanium grey metallic with clear coat, dark solid glass, silver rims, roof rails removed;
- studio light (key, fill, top, rim), neutral grey world, shadow catcher, transparent background.

**Render** (Blender as a Python module, `pip install bpy`; ~10-30 s a frame on CPU):

    python render.py asx.glb frames "$(python3 -c 'print(",".join(str(a) for a in range(0,360,5)))')"

Then crop all frames to one box (car + darker shadow, alpha > 70, 10 px margin), scale to 600 px wide and
save as WebP q80 to `app/src/main/assets/car3d/f_<angle>.webp`. Frame 30 degrees = the front three-quarter
view the screen starts on (`Car3D.START_FRAME = 6`).

**Second pass (`polish()` in render.py), after the owner's "the windshield looks off":** the glass mirrored
the studio lights as white panels, so the lights are light-linked away from the glass (it only reflects a
soft gradient "sky"), the glass is one smooth dark tinted sheet; the top, fill and rim lights still light the
car but no longer mirror on roof and bonnet; paint panels are smoothed up to 55 degrees (facets showed as
patches); the grille surround is chrome. A frame takes about 15 s alone, about 1 min with four renders at once.

**Ideas to fine-tune:** tow bar (a small cylinder + ball under the rear bumper), the camera height, the
colour (`PAINT` in render.py), or a better model with the same file names.

**Live-label spots (`anchors.py`).** Drive Mode pins live values to the bonnet, roof and tailgate. After
rendering, run `python anchors.py model.glb ../../app/src/main/assets/car3d/anchors.json` with the same bpy:
it projects each spot through the same camera for every angle into the cropped frame (0..1), and casts a ray
from the camera to mark spots the car hides. Re-run it whenever the camera, crop or model changes.

**Ground under the car (`ground.py`).** `python3 ground.py ../../app/src/main/assets/car3d/anchors.json` fits a
3x3 ground-plane mapping per frame to the road samples anchors.py wrote and adds it as `"ground"`. The app
uses it to draw anything flat on the ground at every angle (the parking bay, `DriveCar.Ground`). Re-run after
anchors.py.

**Whole camera per frame (`camera.py`).** `./bvenv/bin/python -I camera.py model/asx.glb ../../app/src/main/assets/car3d/anchors.json`
(Blender + the same model as `render.py`) fits each frame's 3x4 projection from a 3D grid of points and writes it as
`"camera"`: [u, v, w] = P [x, y, z, 1] in model units (z up), w = 1 at the car. It must agree with `"ground"` at
z = 0 (checked; it refuses to write if not). Drive Mode draws the 3D buildings with it (`drive/Buildings3D`).

**Opening doors (`doors.py` + `sprites.py`, 4 Dec).** Each door, the bonnet and the tailgate are hinged in
Blender (mesh groups and hinge edges in doors.py; the low-poly model is hollow, so a dark cabin, engine bay and
boot are added behind them, each visible only for its own part) and rendered open:

    python doors.py asx.glb frames fl,rl,bonnet,fr,rr,tailgate 0,5,...,355            # fully open, 72 angles
    python doors.py asx.glb frames fl,bonnet 30 0.15,0.3,0.45,0.6,0.75,0.9             # opening steps at the
    python doors.py asx.glb frames rl 90 ...; fr 330; rr 270; tailgate 200             # part's show angle

Only the part's region is rendered (about 5 s a frame instead of 20). Then

    python3 sprites.py frames ../../app/src/main/assets/car3d

keeps only what changed against the shipped frame (solid pixels only, so no shadow edges), feathers it and
writes `car3d/doors/<part>_<frame>.webp`, `car3d/doors/<part>_s<percent>.webp` and `car3d/doors.json`
(boxes 0..1 of the frame; null = out of sight). The app (`CarDoors`, `DriveCar3DView.drawOnCar`) draws them
over the frame: at the show angle the steps play as the door swings, elsewhere the open part fades in.
