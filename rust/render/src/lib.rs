//! Drive Mode's scene in OpenGL ES 3: the ground's strokes in one draw, then the car's picture. Everything that needs
//! thought is in [`motion`], [`strokes`] and [`camera`], which are plain and tested; here is only the drawing.
//!
//! Every method needs the context that was current in [`Scene::new`] to be current (one thread: the app's GL thread).
#![allow(unsafe_code)] // every call to OpenGL is

pub mod camera;
pub mod motion;
pub mod strokes;

use camera::{Eye, View};
use glow::HasContext;
use motion::{FrameClock, Motion, Rigid};

pub const COLOURS: usize = 16;

pub struct Scene {
    gl: glow::Context,
    ground: glow::Program,
    car: glow::Program,
    strokes: Strokes,
    empty: glow::VertexArray,
    camera: [f32; 12],
    palette: [[f32; 4]; COLOURS],
    view: View,
    pub eye: Eye,
    pub motion: Motion,
    clock: FrameClock,
    /// What the car had driven when the picture came (m): the dashes' phase.
    driven: f64,
    /// This frame: its time, and how the camera stands.
    now: f64,
    stands: (f32, f32),
}

struct Strokes {
    array: glow::VertexArray,
    points: glow::Buffer,
    order: glow::Buffer,
    count: i32,
}

impl Scene {
    /// `camera`: see [`camera::matrix`]. `palette`: ARGB; the first is the background.
    pub fn new(gl: glow::Context, camera: [f32; 12], palette: &[u32]) -> Result<Scene, String> {
        let mut colours = [[0.0; 4]; COLOURS];
        for (to, c) in colours.iter_mut().zip(palette) {
            *to = [16, 8, 0, 24].map(|s| ((c >> s) & 255) as f32 / 255.0);
        }
        // SAFETY: the context is current (see the module's text), and the buffers outlive the calls that read them.
        unsafe {
            let ground = program(
                &gl,
                include_str!("ground.vert"),
                include_str!("ground.frag"),
            )?;
            let car = program(&gl, include_str!("car.vert"), include_str!("car.frag"))?;
            let strokes = Strokes {
                array: gl.create_vertex_array()?,
                points: gl.create_buffer()?,
                order: gl.create_buffer()?,
                count: 0,
            };
            gl.bind_vertex_array(Some(strokes.array));
            gl.bind_buffer(glow::ARRAY_BUFFER, Some(strokes.points));
            gl.bind_buffer(glow::ELEMENT_ARRAY_BUFFER, Some(strokes.order));
            let stride = size_of::<strokes::Vertex>() as i32;
            for (i, (floats, from)) in [(4, 0), (2, 16), (2, 24), (4, 32)].into_iter().enumerate() {
                gl.enable_vertex_attrib_array(i as u32);
                gl.vertex_attrib_pointer_f32(i as u32, floats, glow::FLOAT, false, stride, from);
            }
            let empty = gl.create_vertex_array()?;
            gl.bind_vertex_array(None);
            Ok(Scene {
                ground,
                car,
                strokes,
                empty,
                camera,
                palette: colours,
                view: View::default(),
                eye: Eye::default(),
                motion: Motion::default(),
                clock: FrameClock::default(),
                driven: 0.0,
                now: 0.0,
                stands: (0.0, 1.0),
                gl,
            })
        }
    }

    pub fn view(&mut self, view: View) {
        self.view = view;
    }

    /// A new picture of the ground (see [`strokes::mesh`]), lying at `pose` at `now` (s) with the car doing `speed` m/s.
    pub fn picture(&mut self, data: &[f32], pose: Rigid, now: f64, speed: f32) {
        let (points, order) = strokes::mesh(data);
        self.motion.new_picture(pose, now, speed);
        self.driven = self.motion.travelled(now);
        self.strokes.count = order.len() as i32;
        // SAFETY: as in `new`; `Vertex` and u32 are plain numbers without gaps.
        unsafe {
            self.gl.bind_vertex_array(None);
            self.gl
                .bind_buffer(glow::ARRAY_BUFFER, Some(self.strokes.points));
            self.gl.buffer_data_u8_slice(
                glow::ARRAY_BUFFER,
                points.align_to::<u8>().1,
                glow::DYNAMIC_DRAW,
            );
            self.gl
                .bind_buffer(glow::ELEMENT_ARRAY_BUFFER, Some(self.strokes.order));
            self.gl.buffer_data_u8_slice(
                glow::ELEMENT_ARRAY_BUFFER,
                order.align_to::<u8>().1,
                glow::DYNAMIC_DRAW,
            );
        }
    }

    /// Starts the frame of `now` (s). Which of the car's pictures it needs.
    pub fn begin(&mut self, now: f64) -> usize {
        self.now = self.clock.tick(now);
        self.stands = self.eye.at(self.now);
        (self.stands.0.round() as i64).rem_euclid(camera::FRAMES as i64) as usize
    }

    /// Draws it, with the car's picture in `car` (a texture; None: not there yet).
    pub fn draw(&mut self, car: Option<glow::Texture>) {
        let gl = &self.gl;
        let place = self.view.place(self.stands.1);
        let camera = camera::matrix(&self.camera, self.stands.0, place, &self.view);
        let [r, g, b, _] = self.palette[0];
        // SAFETY: as in `new`.
        unsafe {
            gl.viewport(0, 0, self.view.w as i32, self.view.h as i32);
            gl.clear_color(r, g, b, 1.0);
            gl.clear(glow::COLOR_BUFFER_BIT);
            gl.disable(glow::DEPTH_TEST);
            gl.disable(glow::CULL_FACE);
            gl.enable(glow::BLEND);
            gl.blend_func(glow::ONE, glow::ONE_MINUS_SRC_ALPHA);
            if self.motion.known() && self.strokes.count > 0 {
                let at = self.motion.shown(self.now);
                gl.use_program(Some(self.ground));
                let u = |name| gl.get_uniform_location(self.ground, name);
                gl.uniform_matrix_4_f32_slice(
                    u("u_view").as_ref(),
                    false,
                    &camera::moved(&camera, at),
                );
                let car_at = at.inverse();
                gl.uniform_2_f32(u("u_car").as_ref(), car_at.x, car_at.y);
                // Metres across a pixel, one unit of depth away: how far to reach outside a stroke for its soft edge.
                let pixel = camera::METRES_PER_UNIT
                    / (self.camera[0].hypot(self.camera[1]) * place.w).max(1.0);
                gl.uniform_1_f32(u("u_pixel").as_ref(), pixel);
                gl.uniform_1_f32(u("u_driven").as_ref(), (self.driven % 12_000.0) as f32);
                gl.uniform_4_f32_slice(u("u_palette").as_ref(), self.palette.as_flattened());
                gl.bind_vertex_array(Some(self.strokes.array));
                gl.draw_elements(glow::TRIANGLES, self.strokes.count, glow::UNSIGNED_INT, 0);
            }
            if car.is_some() {
                gl.use_program(Some(self.car));
                let u = |name| gl.get_uniform_location(self.car, name);
                gl.uniform_4_f32(
                    u("u_place").as_ref(),
                    place.x / self.view.w,
                    place.y / self.view.h,
                    place.w / self.view.w,
                    place.h / self.view.h,
                );
                gl.active_texture(glow::TEXTURE0);
                gl.bind_texture(glow::TEXTURE_2D, car);
                gl.uniform_1_i32(u("u_car").as_ref(), 0);
                gl.bind_vertex_array(Some(self.empty));
                gl.draw_arrays(glow::TRIANGLE_STRIP, 0, 4);
            }
            gl.bind_vertex_array(None);
        }
    }
}

/// SAFETY: a context is current.
unsafe fn program(
    gl: &glow::Context,
    vertex: &str,
    fragment: &str,
) -> Result<glow::Program, String> {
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
        if gl.get_program_link_status(p) {
            Ok(p)
        } else {
            Err(gl.get_program_info_log(p))
        }
    }
}
