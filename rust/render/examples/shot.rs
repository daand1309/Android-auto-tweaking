//! One frame of the scene as a PNG, without a phone (needs a desktop EGL, Mesa's software one will do):
//! `cargo run --example shot -- <strokes: little-endian f32> <car.png> <out.png> [turn] [zoom] [w h] [bottom]`
#![allow(unsafe_code)]

use glow::HasContext;
use render::{Scene, camera::View, motion::Rigid};

fn main() {
    let a: Vec<String> = std::env::args().collect();
    let num = |i: usize, or: f32| a.get(i).map_or(or, |s| s.parse().expect("a number"));
    let data: Vec<f32> = std::fs::read(&a[1])
        .expect("strokes")
        .chunks_exact(4)
        .map(|b| f32::from_le_bytes(b.try_into().unwrap()))
        .collect();
    let (turn, zoom, w, h) = (
        num(4, 36.0),
        num(5, 0.62),
        num(6, 1080.0) as i32,
        num(7, 1100.0) as i32,
    );

    // SAFETY: one thread, one context, made here.
    unsafe {
        let egl =
            khronos_egl::DynamicInstance::<khronos_egl::EGL1_5>::load_required().expect("libEGL");
        const SURFACELESS: u32 = 0x31DD;
        let d = egl
            .get_platform_display(
                SURFACELESS,
                std::ptr::null_mut(),
                &[khronos_egl::ATTRIB_NONE],
            )
            .expect("display");
        egl.initialize(d).expect("EGL");
        egl.bind_api(khronos_egl::OPENGL_ES_API).unwrap();
        let config = egl
            .choose_first_config(
                d,
                &[
                    khronos_egl::RENDERABLE_TYPE,
                    khronos_egl::OPENGL_ES3_BIT,
                    khronos_egl::SURFACE_TYPE,
                    khronos_egl::PBUFFER_BIT,
                    khronos_egl::NONE,
                ],
            )
            .unwrap()
            .expect("config");
        let context = egl
            .create_context(
                d,
                config,
                None,
                &[khronos_egl::CONTEXT_CLIENT_VERSION, 3, khronos_egl::NONE],
            )
            .unwrap();
        egl.make_current(d, None, None, Some(context)).unwrap();
        let load = || {
            glow::Context::from_loader_function(|s| {
                egl.get_proc_address(s)
                    .map_or(std::ptr::null(), |f| f as *const _)
            })
        };
        let gl = load();
        let (frame, target) = (
            gl.create_framebuffer().unwrap(),
            gl.create_renderbuffer().unwrap(),
        );
        gl.bind_renderbuffer(glow::RENDERBUFFER, Some(target));
        gl.renderbuffer_storage(glow::RENDERBUFFER, glow::RGBA8, w, h);
        gl.bind_framebuffer(glow::FRAMEBUFFER, Some(frame));
        gl.framebuffer_renderbuffer(
            glow::FRAMEBUFFER,
            glow::COLOR_ATTACHMENT0,
            glow::RENDERBUFFER,
            Some(target),
        );

        let mut reader = png::Decoder::new(std::fs::File::open(&a[2]).expect("car"))
            .read_info()
            .unwrap();
        let mut px = vec![0; reader.output_buffer_size()];
        let info = reader.next_frame(&mut px).unwrap();
        assert_eq!(info.color_type, png::ColorType::Rgba);
        for p in px.chunks_exact_mut(4) {
            for k in 0..3 {
                p[k] = (p[k] as u16 * p[3] as u16 / 255) as u8;
            }
        }
        let car = gl.create_texture().unwrap();
        gl.bind_texture(glow::TEXTURE_2D, Some(car));
        gl.tex_image_2d(
            glow::TEXTURE_2D,
            0,
            glow::RGBA8 as i32,
            info.width as i32,
            info.height as i32,
            0,
            glow::RGBA,
            glow::UNSIGNED_BYTE,
            glow::PixelUnpackData::Slice(Some(&px)),
        );
        gl.tex_parameter_i32(
            glow::TEXTURE_2D,
            glow::TEXTURE_MIN_FILTER,
            glow::LINEAR as i32,
        );

        // anchors.json, "camera"[0].
        let first = [
            0.5813176, 0.1749989, -0.0472497, 0.5, 0.0, -0.1929336, -1.2307149, 0.5903649, 0.0,
            0.3499977, -0.0944994, 1.0,
        ];
        let palette = [
            0xFF0B0D10, 0xFF24282E, 0xFF7A808A, 0xFFE6E6E6, 0xFF2A2F36, 0x78E6E6E6,
        ];
        let mut s = Scene::new(load(), first, &palette).expect("scene");
        s.view(View {
            w: w as f32,
            h: h as f32,
            top: 30.0,
            bottom: num(8, 0.16),
            pic: [info.width as f32, info.height as f32],
        });
        s.eye.to(turn, zoom, false);
        s.picture(&data, Rigid::default(), 1.0, 0.0);
        s.begin(1.0);
        let t = std::time::Instant::now();
        s.draw(Some(car));
        let mut out = vec![0u8; (w * h * 4) as usize];
        gl.read_pixels(
            0,
            0,
            w,
            h,
            glow::RGBA,
            glow::UNSIGNED_BYTE,
            glow::PixelPackData::Slice(Some(&mut out)),
        );
        assert_eq!(gl.get_error(), glow::NO_ERROR);
        println!("{:?} (software)", t.elapsed());
        let rows: Vec<u8> = out
            .chunks_exact(w as usize * 4)
            .rev()
            .flatten()
            .copied()
            .collect();
        let mut e = png::Encoder::new(std::fs::File::create(&a[3]).unwrap(), w as u32, h as u32);
        e.set_color(png::ColorType::Rgba);
        e.write_header().unwrap().write_image_data(&rows).unwrap();
    }
}
