//! Drive Mode's scene in OpenGL ES 3: the sky, the flat ground, the houses and trees, then the car's picture. Everything
//! that needs thought is in [`motion`], [`picture`], [`strokes`], [`houses`] and [`camera`], which are plain and tested;
//! here is only the drawing.
//!
//! Every method needs the context that was current in [`Scene::new`] to be current (one thread: the app's GL thread).
#![allow(unsafe_code)] // every call to OpenGL is

pub mod boards;
pub mod camera;
pub mod houses;
pub mod lamps;
pub mod motion;
pub mod picture;
pub mod strokes;

use std::collections::HashMap;

use boards::Boards;
use camera::{Eye, HORIZON, Place, View};
use engine::surface::Ground;
use glow::HasContext;
use houses::{CarBox, House};
use lamps::{Car, Spots};
use motion::{FrameClock, Motion, Rigid};
use picture::Picture;

/// How many colours there are at most. The first eight have a fixed meaning, the app chooses the rest: the sky (top, middle,
/// horizon, where it is also the haze), the open ground, walls, roofs, trunks, crowns.
pub const COLOURS: usize = 32;
/// The first colour of what is paved, so shines when it's wet (Ink.PARKING in the app).
const PAVED: f32 = 12.0;
/// The depth of shadows: behind all that stands.
const BEHIND: f32 = 0.9999;

pub struct Scene {
    gl: glow::Context,
    sky: Program,
    veil: Program,
    ground: Program,
    house: Program,
    tree: Program,
    shadow: Program,
    car: Program,
    lamplight: Program,
    glow: Program,
    board: Program,
    strokes: Mesh,
    marks: Mesh,
    walls: Mesh,
    crowns: Mesh,
    /// All of them, four corners each: their shadows.
    spots_below: Mesh,
    empty: glow::VertexArray,
    camera: [f32; 12],
    light: Light,
    view: View,
    pub eye: Eye,
    pub motion: Motion,
    /// The real ground of the picture, and how far to its left the car drives on it ([`Ground::steer`]).
    real: Option<Ground>,
    aside: f32,
    clock: FrameClock,
    /// What the car had driven when the picture came (m): the dashes' phase.
    driven: f64,
    houses: Vec<House>,
    trees: Vec<[f32; 2]>,
    heading: f32,
    /// How much of the world shows (0: only the background's colour).
    pub shown: f32,
    /// What the car itself is doing, where its lamps are, and the colours of what lies round it.
    pub doing: Car,
    pub spots: Spots,
    /// Signs, traffic lights and names; whose drawings the app hands in and takes back.
    pub boards: Boards,
    /// Since the frame before (s).
    dt: f32,
    marked: Light,
    /// This frame: its time, and how the camera stands.
    now: f64,
    stands: (f32, Place),
}

/// The light outside: what everything is coloured in, how far off each kind of thing on the ground goes into the haze (m),
/// and where the sun stands (radians: clockwise from north, above the horizon).
#[derive(Clone)]
pub struct Light {
    colours: [[f32; 4]; COLOURS],
    reach: [f32; COLOURS],
    background: [f32; 4],
    azimuth: f32,
    elevation: f32,
}

impl Light {
    /// Colours are ARGB.
    pub fn new(colours: &[u32], reach: &[f32], background: u32, sun: [f32; 2]) -> Light {
        let rgba = |c: u32| [16, 8, 0, 24].map(|s| ((c >> s) & 255) as f32 / 255.0);
        let mut l = Light {
            colours: [[0.0; 4]; COLOURS],
            reach: [1.0; COLOURS],
            background: rgba(background),
            azimuth: sun[0],
            elevation: sun[1],
        };
        for (to, &c) in l.colours.iter_mut().zip(colours) {
            *to = rgba(c);
        }
        for (to, &m) in l.reach.iter_mut().zip(reach) {
            *to = m;
        }
        l
    }
}

struct Program {
    id: glow::Program,
    uniforms: HashMap<String, glow::UniformLocation>,
}

impl Program {
    /// None when the shader has no use for it: OpenGL then ignores the value.
    fn at(&self, name: &str) -> Option<&glow::UniformLocation> {
        self.uniforms.get(name)
    }
}

struct Mesh {
    array: glow::VertexArray,
    points: glow::Buffer,
    order: glow::Buffer,
    count: i32,
}

/// Corner by corner: how many numbers each attribute has.
const STROKE: &[i32] = &[4, 2, 2, 4];
const CORNER: &[i32] = &[3, 2, 3];
const TREE: &[i32] = &[2];

impl Mesh {
    /// SAFETY: a context is current.
    unsafe fn new(gl: &glow::Context, attributes: &[i32]) -> Result<Mesh, String> {
        unsafe {
            let m = Mesh {
                array: gl.create_vertex_array()?,
                points: gl.create_buffer()?,
                order: gl.create_buffer()?,
                count: 0,
            };
            gl.bind_vertex_array(Some(m.array));
            gl.bind_buffer(glow::ARRAY_BUFFER, Some(m.points));
            gl.bind_buffer(glow::ELEMENT_ARRAY_BUFFER, Some(m.order));
            let (stride, mut from) = (4 * attributes.iter().sum::<i32>(), 0);
            for (i, &n) in attributes.iter().enumerate() {
                gl.enable_vertex_attrib_array(i as u32);
                gl.vertex_attrib_pointer_f32(i as u32, n, glow::FLOAT, false, stride, from);
                from += 4 * n;
            }
            gl.bind_vertex_array(None);
            Ok(m)
        }
    }

    /// SAFETY: a context is current; `T` is plain numbers without gaps.
    unsafe fn points<T>(&self, gl: &glow::Context, points: &[T]) {
        unsafe {
            gl.bind_buffer(glow::ARRAY_BUFFER, Some(self.points));
            let bytes = points.align_to::<u8>().1;
            gl.buffer_data_u8_slice(glow::ARRAY_BUFFER, bytes, glow::DYNAMIC_DRAW);
        }
    }

    /// SAFETY: a context is current.
    unsafe fn order(&mut self, gl: &glow::Context, order: &[u32]) {
        unsafe {
            // (Which order buffer is bound belongs to the vertex array.)
            gl.bind_vertex_array(Some(self.array));
            let bytes = order.align_to::<u8>().1;
            gl.buffer_data_u8_slice(glow::ELEMENT_ARRAY_BUFFER, bytes, glow::DYNAMIC_DRAW);
        }
        self.count = order.len() as i32;
    }

    /// SAFETY: a context is current.
    unsafe fn draw(&self, gl: &glow::Context, part: std::ops::Range<u32>) {
        unsafe {
            gl.bind_vertex_array(Some(self.array));
            let (count, from) = ((part.end - part.start) as i32, part.start as i32 * 4);
            gl.draw_elements(glow::TRIANGLES, count, glow::UNSIGNED_INT, from);
        }
    }
}

impl Scene {
    /// `camera`: see [`camera::matrix`].
    pub fn new(gl: glow::Context, camera: [f32; 12]) -> Result<Scene, String> {
        // SAFETY: the context is current (see the module's text).
        unsafe {
            let sky = include_str!("sky.vert");
            Ok(Scene {
                sky: program(&gl, sky, include_str!("sky.frag"))?,
                veil: program(&gl, sky, include_str!("veil.frag"))?,
                ground: program(
                    &gl,
                    include_str!("ground.vert"),
                    include_str!("ground.frag"),
                )?,
                house: program(&gl, include_str!("house.vert"), include_str!("house.frag"))?,
                tree: program(&gl, include_str!("tree.vert"), include_str!("tree.frag"))?,
                shadow: program(
                    &gl,
                    include_str!("shadow.vert"),
                    include_str!("shadow.frag"),
                )?,
                car: program(&gl, include_str!("car.vert"), include_str!("car.frag"))?,
                lamplight: program(&gl, include_str!("light.vert"), include_str!("light.frag"))?,
                glow: program(&gl, include_str!("glow.vert"), include_str!("glow.frag"))?,
                board: program(&gl, include_str!("board.vert"), include_str!("board.frag"))?,
                strokes: Mesh::new(&gl, STROKE)?,
                marks: Mesh::new(&gl, STROKE)?,
                walls: Mesh::new(&gl, CORNER)?,
                crowns: Mesh::new(&gl, TREE)?,
                spots_below: Mesh::new(&gl, TREE)?,
                empty: gl.create_vertex_array()?,
                camera,
                light: Light::new(&[], &[], 0xFF000000, [0.0, -1.0]),
                view: View::default(),
                eye: Eye::default(),
                motion: Motion::default(),
                real: None,
                aside: 0.0,
                clock: FrameClock::default(),
                driven: 0.0,
                houses: Vec::new(),
                trees: Vec::new(),
                heading: 0.0,
                shown: 1.0,
                doing: Car::default(),
                spots: Spots::default(),
                boards: Boards::default(),
                dt: 0.0,
                marked: Light::new(&[], &[], 0, [0.0; 2]),
                now: 0.0,
                stands: (0.0, Place::default()),
                gl,
            })
        }
    }

    pub fn view(&mut self, view: View) {
        self.view = view;
        self.eye.jump();
    }

    pub fn light(&mut self, light: Light) {
        self.light = light;
    }

    /// A new picture, lying at `pose` at `now` (s) with the car doing `speed` m/s.
    pub fn picture(&mut self, p: Picture, pose: Rigid, now: f64, speed: f32) {
        let before = self.lies();
        self.motion.new_picture(pose, now, speed);
        self.boards.replace(p.boards, before, self.lies());
        self.driven = self.motion.travelled(now);
        // Eight corners a tree.
        let crowns: Vec<[f32; 2]> = p.trees.iter().flat_map(|&t| [t; 8]).collect();
        let below: Vec<[f32; 2]> = p.trees.iter().flat_map(|&t| [t; 4]).collect();
        let order: Vec<u32> = (0..p.trees.len() as u32)
            .flat_map(|i| [0, 1, 2, 2, 1, 3].map(|k| 4 * i + k))
            .collect();
        // SAFETY: as in `new`; `Vertex` and `Corner` are plain f32s.
        unsafe {
            self.strokes.points(&self.gl, &p.ground);
            self.strokes.order(&self.gl, &p.order);
            self.walls.points(&self.gl, &p.houses.corners);
            self.walls.order(&self.gl, &p.houses.order);
            self.crowns.points(&self.gl, &crowns);
            self.spots_below.points(&self.gl, &below);
            self.spots_below.order(&self.gl, &order);
            self.gl.bind_vertex_array(None);
        }
        self.houses = p.houses.all;
        self.trees = p.trees;
        self.heading = p.heading;
        let first = self.real.is_none();
        self.real = p.real;
        let place = pose.inverse();
        if let (true, Some(real)) = (first, &self.real) {
            self.aside = real.aside(0.0, |x, y| place.apply(x, y)).unwrap_or(0.0);
        }
    }

    /// Where the picture lies under the car in this frame.
    fn lies(&self) -> Rigid {
        let p = self.motion.shown(self.now);
        Rigid {
            x: p.x - self.aside,
            ..p
        }
    }

    /// What lies on the ground round the car itself (the road without a map, the parking bay, the indicator's hint): records
    /// as a picture's, in the car's own frame, in these colours (ARGB).
    pub fn marks(&mut self, data: &[f32], colours: &[u32]) {
        let p = Picture::read(data, 0.0, None);
        self.marked = Light::new(colours, &[150.0; COLOURS], 0, [0.0; 2]);
        // SAFETY: as in `picture`.
        unsafe {
            self.marks.points(&self.gl, &p.ground);
            self.marks.order(&self.gl, &p.order);
            self.gl.bind_vertex_array(None);
        }
    }

    /// Starts the frame of `now` (s). Which of the car's pictures it needs.
    pub fn begin(&mut self, now: f64) -> usize {
        let before = self.now;
        self.now = self.clock.tick(now);
        self.dt = (self.now - before).clamp(0.0, 1.0) as f32;
        // Never sideways while it stands still.
        let most = (self.motion.speed() * 0.2).min(1.0) * self.dt;
        let place = self.motion.shown(self.now).inverse();
        self.aside = match &self.real {
            Some(real) => real.steer(self.aside, most, self.dt, |x, y| place.apply(x, y)),
            None => self.aside - self.aside.clamp(-most, most),
        };
        self.stands = self.eye.at(self.now);
        (self.stands.0.round() as i64).rem_euclid(camera::FRAMES as i64) as usize
    }

    /// Draws it, with the car's pictures over each other: a texture, its place in the car's own picture (left, top, width,
    /// height, 0..1) and how solid it is. The car itself first, then its open doors.
    pub fn draw(&mut self, car: &[(glow::Texture, [f32; 5])]) {
        let (turn, place) = self.stands;
        let camera = camera::matrix(&self.camera, turn, place, &self.view);
        let ground = camera::moved(&camera, self.lies());
        let horizon = [self.view.h - (place.y + HORIZON * place.h), place.h];
        // SAFETY: as in `new`.
        unsafe {
            let gl = &self.gl;
            gl.viewport(0, 0, self.view.w as i32, self.view.h as i32);
            // The sky covers all of it, but clearing tells the chip that it needs nothing of the frame before.
            gl.clear_color(0.0, 0.0, 0.0, 1.0);
            gl.depth_mask(true);
            gl.clear(glow::COLOR_BUFFER_BIT | glow::DEPTH_BUFFER_BIT);
            gl.disable(glow::DEPTH_TEST);
            gl.disable(glow::CULL_FACE);
            gl.disable(glow::BLEND);
            gl.blend_func(glow::ONE, glow::ONE_MINUS_SRC_ALPHA);
            self.sky(&ground, place, horizon);
            gl.enable(glow::BLEND);
            let map = self.motion.known() && self.doing.map > 0.5;
            if map {
                self.ground(&self.strokes, &self.light, &ground, place, horizon, PAVED);
            }
            self.ground(&self.marks, &self.marked, &camera, place, horizon, 0.0);
            if map {
                self.shadows(&ground);
            }
            self.lamplight(&camera);
            if map {
                self.standing(&camera, &ground, place);
                self.upright(&camera, place);
            }
            let gl = &self.gl;
            gl.disable(glow::DEPTH_TEST);
            gl.disable(glow::CULL_FACE);
            gl.bind_vertex_array(Some(self.empty));
            if self.shown < 1.0 {
                let [r, g, b, _] = self.light.background;
                let a = 1.0 - self.shown.max(0.0);
                gl.use_program(Some(self.veil.id));
                gl.uniform_4_f32(self.veil.at("u_colour"), r * a, g * a, b * a, a);
                gl.draw_arrays(glow::TRIANGLES, 0, 3);
            }
            let [r, g, b, strong] = self.doing.glow;
            if strong > 0.0 {
                let (x, y) = (place.x + 0.5 * place.w, place.y + 0.8 * place.h);
                gl.use_program(Some(self.glow.id));
                self.glow(
                    x,
                    y,
                    [0.42 * place.w, 0.12 * place.h],
                    [r, g, b, strong],
                    [0.0, 0.0, 0.0, 1.0],
                );
            }
            let lamps = self.spots.glows(&self.doing, turn, place);
            if self.doing.wet > 0.01 {
                // On a wet road each lamp has its streak: down the ground from under the car's end.
                gl.use_program(Some(self.glow.id));
                let foot = place.y + 0.84 * place.h;
                for l in &lamps {
                    let ([r, g, b], [hr, hg, hb]) = (l.core, l.halo);
                    self.glow(
                        l.x,
                        foot,
                        [0.8 * l.radius, 6.0 * l.radius],
                        [r, g, b, 0.6 * self.doing.wet * l.level],
                        [hr, hg, hb, 0.0],
                    );
                }
            }
            let shake = self.doing.trembles(self.now);
            let place = Place {
                y: place.y + shake,
                ..place
            };
            gl.use_program(Some(self.car.id));
            gl.active_texture(glow::TEXTURE0);
            gl.uniform_1_i32(self.car.at("u_car"), 0);
            for &(picture, [x, y, w, h, solid]) in car {
                gl.uniform_4_f32(
                    self.car.at("u_place"),
                    (place.x + x * place.w) / self.view.w,
                    (place.y + y * place.h) / self.view.h,
                    w * place.w / self.view.w,
                    h * place.h / self.view.h,
                );
                gl.uniform_1_f32(self.car.at("u_solid"), solid);
                gl.bind_texture(glow::TEXTURE_2D, Some(picture));
                gl.draw_arrays(glow::TRIANGLE_STRIP, 0, 4);
            }
            gl.use_program(Some(self.glow.id));
            for l in lamps {
                let ([r, g, b], [hr, hg, hb]) = (l.core, l.halo);
                self.glow(
                    l.x,
                    l.y + shake,
                    [l.radius; 2],
                    [r, g, b, l.level],
                    [hr, hg, hb, 0.0],
                );
            }
            gl.bind_vertex_array(None);
        }
    }

    /// SAFETY: a context is current, with the glow's program and the empty array in use.
    unsafe fn glow(&self, x: f32, y: f32, [rx, ry]: [f32; 2], core: [f32; 4], halo: [f32; 4]) {
        let (gl, p, v) = (&self.gl, &self.glow, &self.view);
        unsafe {
            gl.uniform_4_f32(p.at("u_box"), x / v.w, y / v.h, rx / v.w, ry / v.h);
            gl.uniform_4_f32_slice(p.at("u_core"), &core);
            gl.uniform_4_f32_slice(p.at("u_halo"), &halo);
            gl.draw_arrays(glow::TRIANGLE_STRIP, 0, 4);
        }
    }

    /// The shadows of houses and trees, while the sun is up. SAFETY: a context is current.
    unsafe fn shadows(&self, ground: &[f32; 16]) {
        let dark = 0.26 * ((self.light.elevation.to_degrees() - 1.0) / 7.0).clamp(0.0, 1.0);
        if dark <= 0.0 {
            return;
        }
        let [x, y, up] = self.sun();
        // (A low sun's would lie across half the town.)
        let long = (1.0 / up).min(2.6);
        let (gl, p) = (&self.gl, &self.shadow);
        unsafe {
            gl.use_program(Some(p.id));
            gl.uniform_matrix_4_f32_slice(p.at("u_view"), false, ground);
            gl.uniform_2_f32(p.at("u_cast"), -x * long, -y * long);
            gl.uniform_1_f32(p.at("u_dark"), dark);
            gl.enable(glow::DEPTH_TEST);
            gl.depth_func(glow::LESS);
            gl.depth_range_f32(BEHIND, BEHIND);
            for (mesh, tree) in [(&self.walls, 0.0), (&self.spots_below, 1.0)] {
                if mesh.count > 0 {
                    gl.uniform_1_f32(p.at("u_tree"), tree);
                    mesh.draw(gl, 0..mesh.count as u32);
                }
            }
            gl.depth_range_f32(0.0, 1.0);
            gl.disable(glow::DEPTH_TEST);
        }
    }

    /// The boards: behind the houses that hide them, names over everything. SAFETY: a context is current.
    unsafe fn upright(&mut self, camera: &[f32; 16], place: Place) {
        let at = self.lies();
        let seen = self.boards.step(camera, at, &self.view, self.dt);
        let (gl, p, v) = (&self.gl, &self.board, &self.view);
        let lit = |away: f32| {
            // As light as the day; at night a sign throws the headlights back.
            let [r, g, b, _] = self.light.colours[2];
            let day = ((r + g + b) / 2.0).clamp(0.45, 1.0);
            let [low, high, ..] = self.doing.road;
            (day + low * (1.0 - away / 70.0).max(0.0) + high * (1.0 - away / 150.0).max(0.0))
                .min(1.0)
        };
        // The thinnest pole: about a pixel and a half of the car's picture as it was drawn.
        let thin = place.w / 600.0 * 1.5;
        unsafe {
            gl.use_program(Some(p.id));
            gl.uniform_1_i32(p.at("u_drawing"), 0);
            gl.active_texture(glow::TEXTURE0);
            gl.bind_vertex_array(Some(self.empty));
            gl.disable(glow::CULL_FACE);
            gl.enable(glow::DEPTH_TEST);
            gl.depth_mask(false);
            let rectangle = |[x, y]: [f32; 2], [w, h]: [f32; 2], plain: [f32; 4]| {
                gl.uniform_4_f32(p.at("u_box"), x / v.w, y / v.h, w / v.w, h / v.h);
                gl.uniform_4_f32_slice(p.at("u_plain"), &plain);
                gl.draw_arrays(glow::TRIANGLE_STRIP, 0, 4);
            };
            for s in seen {
                if s.words {
                    gl.disable(glow::DEPTH_TEST);
                }
                gl.uniform_1_f32(p.at("u_depth"), s.depth);
                gl.uniform_2_f32(
                    p.at("u_level"),
                    s.alpha,
                    if s.words { 1.0 } else { lit(s.away) },
                );
                if s.pole {
                    let up = (s.foot[1] - s.middle[1]) / 2.0;
                    rectangle(
                        [s.foot[0], s.foot[1] - up],
                        [(0.035 * s.scale).max(thin / 2.0), up],
                        [0.55, 0.58, 0.61, 1.0],
                    );
                }
                gl.bind_texture(glow::TEXTURE_2D, self.boards.drawings.get(&s.key).copied());
                rectangle(s.middle, s.half, [0.0; 4]);
            }
            gl.depth_mask(true);
        }
    }

    /// What the car's lamps light up on the ground. SAFETY: a context is current.
    unsafe fn lamplight(&self, camera: &[f32; 16]) {
        let (gl, p) = (&self.gl, &self.lamplight);
        let [low, high, fog, back] = self.doing.road;
        if low + high + fog + back < 0.02 {
            return;
        }
        // No further than the light goes.
        let ahead = if high > 0.0 {
            130.0
        } else if low > 0.0 {
            62.0
        } else {
            16.0
        };
        unsafe {
            gl.use_program(Some(p.id));
            gl.uniform_matrix_4_f32_slice(p.at("u_view"), false, camera);
            gl.uniform_4_f32(p.at("u_box"), -40.0, -2.12 - ahead, 40.0, 10.5);
            gl.uniform_4_f32_slice(p.at("u_road"), &self.doing.road);
            gl.bind_vertex_array(Some(self.empty));
            gl.blend_func(glow::DST_COLOR, glow::ONE);
            for _ in 0..3 {
                gl.draw_arrays(glow::TRIANGLE_STRIP, 0, 4);
            }
            gl.blend_func(glow::ONE, glow::ONE_MINUS_SRC_ALPHA);
        }
    }

    /// SAFETY: a context is current.
    unsafe fn painted(&self, p: &Program) {
        unsafe { self.painted_in(p, &self.light.colours) }
    }

    /// SAFETY: a context is current.
    unsafe fn painted_in(&self, p: &Program, colours: &[[f32; 4]; COLOURS]) {
        unsafe {
            self.gl.use_program(Some(p.id));
            let c = colours.as_flattened();
            self.gl.uniform_4_f32_slice(p.at("u_palette"), c);
        }
    }

    /// Where the sun stands in the picture (x, y on the ground, up), not yet of length one.
    fn sun(&self) -> [f32; 3] {
        // Ahead is -y, the left +x.
        let (s, c) = (self.light.azimuth - self.heading).sin_cos();
        [-s, -c, self.light.elevation.tan()]
    }

    /// SAFETY: a context is current.
    unsafe fn sky(&self, ground: &[f32; 16], place: Place, horizon: [f32; 2]) {
        let gl = &self.gl;
        let up = self.light.elevation.to_degrees();
        let [x, y, z] = self.sun();
        let to = |r: usize| ground[r] * x + ground[4 + r] * y + ground[8 + r] * z;
        let far = to(3);
        // As long as the picture's way round is known; from below the horizon up it gets brighter.
        let bright = if self.motion.known() && far > 0.02 {
            0.9 * ((up + 6.0) / 6.0).clamp(0.0, 1.0)
        } else {
            0.0
        };
        unsafe {
            self.painted(&self.sky);
            gl.uniform_2_f32_slice(self.sky.at("u_horizon"), &horizon);
            gl.uniform_1_f32(self.sky.at("u_top"), self.view.h);
            gl.uniform_2_f32(self.sky.at("u_size"), self.view.w, self.view.h);
            gl.uniform_matrix_3_f32_slice(self.sky.at("u_ray"), false, &camera::looks(ground));
            let stars = if self.motion.known() {
                0.8 * ((-up - 5.0) / 7.0).clamp(0.0, 1.0)
            } else {
                0.0
            };
            gl.uniform_2_f32(self.sky.at("u_stars"), stars, self.heading);
            gl.uniform_4_f32(
                self.sky.at("u_sun"),
                (to(0) / far.max(0.02) + 1.0) / 2.0 * self.view.w,
                (to(1) / far.max(0.02) + 1.0) / 2.0 * self.view.h,
                0.45 * place.w,
                bright,
            );
            gl.bind_vertex_array(Some(self.empty));
            gl.draw_arrays(glow::TRIANGLES, 0, 3);
        }
    }

    /// SAFETY: a context is current.
    unsafe fn ground(
        &self,
        strokes: &Mesh,
        light: &Light,
        ground: &[f32; 16],
        place: Place,
        horizon: [f32; 2],
        paved: f32,
    ) {
        if strokes.count == 0 {
            return;
        }
        let (gl, p) = (&self.gl, &self.ground);
        // Metres across a pixel, one unit of depth away: how far to reach outside a stroke for its soft edge.
        let pixel =
            camera::METRES_PER_UNIT / (self.camera[0].hypot(self.camera[1]) * place.w).max(1.0);
        unsafe {
            self.painted_in(p, &light.colours);
            gl.uniform_1_f32_slice(p.at("u_reach"), &light.reach);
            gl.uniform_2_f32(p.at("u_wet"), self.doing.wet, paved);
            gl.uniform_4_f32_slice(p.at("u_sky"), &self.light.colours[2]);
            gl.uniform_matrix_4_f32_slice(p.at("u_view"), false, ground);
            gl.uniform_2_f32_slice(p.at("u_horizon"), &horizon);
            gl.uniform_1_f32(p.at("u_pixel"), pixel);
            gl.uniform_1_f32(p.at("u_driven"), (self.driven % 12_000.0) as f32);
            strokes.draw(gl, 0..strokes.count as u32);
        }
    }

    /// The houses and trees. SAFETY: a context is current.
    unsafe fn standing(&mut self, camera: &[f32; 16], ground: &[f32; 16], place: Place) {
        let car = CarBox::new(camera, place, &self.view);
        let mut fading = Vec::new();
        let mut whole: Vec<std::ops::Range<u32>> = Vec::new();
        for h in &self.houses {
            let a = h.shows(ground, &car);
            if a >= 1.0 {
                match whole.last_mut() {
                    Some(l) if l.end == h.part.start => l.end = h.part.end,
                    _ => whole.push(h.part.clone()),
                }
            } else if a > 0.01 {
                fading.push((a, h.part.clone()));
            }
        }
        // Far to near: their edges are soft.
        let mut trees: Vec<(f32, u32)> = self
            .trees
            .iter()
            .enumerate()
            .map(|(i, t)| (ground[3] * t[0] + ground[7] * t[1] + ground[15], i as u32))
            .filter(|t| t.0 > 0.6 && t.0 < 7.2)
            .collect();
        trees.sort_by(|a, b| b.0.total_cmp(&a.0));
        let order: Vec<u32> = trees
            .iter()
            .flat_map(|&(_, i)| [0, 1, 2, 2, 1, 3, 4, 5, 6, 6, 5, 7].map(|k| 8 * i + k))
            .collect();
        let [x, y, _] = self.sun();
        let gl = &self.gl;
        unsafe {
            gl.enable(glow::DEPTH_TEST);
            gl.depth_func(glow::LEQUAL);
            gl.enable(glow::CULL_FACE);
            self.painted(&self.house);
            gl.uniform_matrix_4_f32_slice(self.house.at("u_view"), false, ground);
            gl.uniform_2_f32(self.house.at("u_light"), x, y);
            gl.uniform_1_f32(self.house.at("u_shows"), 1.0);
            let up = self.light.elevation.to_degrees();
            gl.uniform_1_f32(self.house.at("u_dark"), ((3.0 - up) / 7.0).clamp(0.0, 1.0));
            for part in whole {
                self.walls.draw(gl, part);
            }
            if !order.is_empty() {
                self.crowns.order(gl, &order);
                gl.depth_mask(false);
                self.painted(&self.tree);
                gl.uniform_matrix_4_f32_slice(self.tree.at("u_view"), false, ground);
                gl.uniform_1_f32(self.tree.at("u_aspect"), self.view.h / self.view.w.max(1.0));
                self.crowns.draw(gl, 0..order.len() as u32);
                gl.depth_mask(true);
            }
            gl.use_program(Some(self.house.id));
            for (a, part) in fading {
                gl.uniform_1_f32(self.house.at("u_shows"), a);
                self.walls.draw(gl, part);
            }
        }
    }
}

/// SAFETY: a context is current.
unsafe fn program(gl: &glow::Context, vertex: &str, fragment: &str) -> Result<Program, String> {
    unsafe {
        let p = gl.create_program()?;
        for (kind, text) in [
            (glow::VERTEX_SHADER, vertex),
            (glow::FRAGMENT_SHADER, fragment),
        ] {
            let s = gl.create_shader(kind)?;
            gl.shader_source(s, text);
            gl.compile_shader(s);
            if !gl.get_shader_compile_status(s) {
                return Err(gl.get_shader_info_log(s));
            }
            gl.attach_shader(p, s);
            gl.delete_shader(s);
        }
        gl.link_program(p);
        if !gl.get_program_link_status(p) {
            return Err(gl.get_program_info_log(p));
        }
        let mut uniforms = HashMap::new();
        for i in 0..gl.get_active_uniforms(p) {
            let Some(u) = gl.get_active_uniform(p, i) else {
                continue;
            };
            // An array is called "name[0]".
            let name = u.name.trim_end_matches("[0]").to_string();
            if let Some(l) = gl.get_uniform_location(p, &name) {
                uniforms.insert(name, l);
            }
        }
        Ok(Program { id: p, uniforms })
    }
}
