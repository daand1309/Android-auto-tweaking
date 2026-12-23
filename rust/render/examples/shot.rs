//! One frame of the scene as a PNG, without a phone (needs a desktop EGL, Mesa's software one will do):
//! `cargo run --release --example shot -- <moment> <car.png> <out.png>`. A moment is what LookPreview saves with
//! `-Pmoment`: all numbers of 4 bytes, little-endian, in the order they are read here.
#![allow(unsafe_code)]

use engine::pack::SurfacePack;
use engine::surface::Ground;
use glow::HasContext;
use render::camera::{FRAMES, Place, View};
use render::lamps::{Car, LAMPS, Spots};
use render::{Light, Scene, motion::Rigid, picture::Picture};

fn main() {
    let a: Vec<String> = std::env::args().collect();
    let bytes = std::fs::read(&a[1]).expect("moment");
    let mut all = bytes
        .chunks_exact(4)
        .map(|b| u32::from_le_bytes(b.try_into().unwrap()));
    let mut int = || all.next().expect("cut short");
    let n = int() as usize;
    let colours: Vec<u32> = (0..n).map(|_| int()).collect();
    let mut num = || f32::from_bits(int());
    let reach: Vec<f32> = (0..n).map(|_| num()).collect();
    let background = num().to_bits();
    let sun = [num(), num()];
    let light = Light::new(&colours, &reach, background, sun);
    let first: [f32; 12] = std::array::from_fn(|_| num());
    let view = View { w: num(), h: num() };
    let turn = num();
    let place = Place {
        x: num(),
        y: num(),
        w: num(),
        h: num(),
    };
    let shown = num();
    let spots: Vec<f32> = (0..4 * LAMPS * FRAMES as usize).map(|_| num()).collect();
    let doing = Car::read(&std::array::from_fn(|_| num()));
    let n = num().to_bits() as usize;
    let mark_colours: Vec<u32> = (0..n).map(|_| num().to_bits()).collect();
    let n = num().to_bits() as usize;
    let marks: Vec<f32> = (0..n).map(|_| num()).collect();
    let n = num().to_bits();
    let drawings: Vec<(u32, i32, i32, Vec<u8>)> = (0..n)
        .map(|_| {
            let [key, w, h] = [(); 3].map(|_| num().to_bits());
            let argb = (0..w * h).map(|_| num().to_bits());
            let px = argb.flat_map(|c| [16, 8, 0, 24].map(|s| (c >> s) as u8));
            (key, w as i32, h as i32, px.collect())
        })
        .collect();
    let pose = Rigid::from_pose(num(), num(), num());
    let heading = num();
    let at = [(); 2].map(|_| f64::from(num().to_bits() as i32) / 1e7);
    let shift = f64::from(num());
    let data: Vec<f32> = all.map(f32::from_bits).collect();
    let (w, h) = (view.w as i32, view.h as i32);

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
        // Four samples a pixel, as on the phone; then put together into the second one, to read.
        let target = |samples: i32| {
            let f = gl.create_framebuffer().unwrap();
            gl.bind_framebuffer(glow::FRAMEBUFFER, Some(f));
            for (what, format) in [
                (glow::COLOR_ATTACHMENT0, glow::RGBA8),
                (glow::DEPTH_ATTACHMENT, glow::DEPTH_COMPONENT24),
            ] {
                let b = gl.create_renderbuffer().unwrap();
                gl.bind_renderbuffer(glow::RENDERBUFFER, Some(b));
                gl.renderbuffer_storage_multisample(glow::RENDERBUFFER, samples, format, w, h);
                gl.framebuffer_renderbuffer(glow::FRAMEBUFFER, what, glow::RENDERBUFFER, Some(b));
            }
            f
        };
        let (flat, frame) = (target(0), target(4));

        // Without the see-through part mixed in, as rows of red, green, blue, solid.
        let texture = |w: i32, h: i32, mut px: Vec<u8>| {
            for p in px.chunks_exact_mut(4) {
                for k in 0..3 {
                    p[k] = (p[k] as u16 * p[3] as u16 / 255) as u8;
                }
            }
            let t = gl.create_texture().unwrap();
            gl.bind_texture(glow::TEXTURE_2D, Some(t));
            let px = glow::PixelUnpackData::Slice(Some(&px));
            let format = (glow::RGBA8 as i32, glow::RGBA, glow::UNSIGNED_BYTE);
            gl.tex_image_2d(
                glow::TEXTURE_2D,
                0,
                format.0,
                w,
                h,
                0,
                format.1,
                format.2,
                px,
            );
            gl.generate_mipmap(glow::TEXTURE_2D);
            t
        };
        let picture = |file: &str| {
            let mut reader = png::Decoder::new(std::fs::File::open(file).expect("picture"))
                .read_info()
                .unwrap();
            let mut px = vec![0; reader.output_buffer_size()];
            let info = reader.next_frame(&mut px).unwrap();
            assert_eq!(info.color_type, png::ColorType::Rgba);
            texture(info.width as i32, info.height as i32, px)
        };
        let mut car = vec![(picture(&a[2]), [0.0, 0.0, 1.0, 1.0, 1.0])];
        for part in a[4..].chunks_exact(6) {
            car.push((
                picture(&part[0]),
                std::array::from_fn(|i| part[i + 1].parse().unwrap()),
            ));
        }

        let mut s = Scene::new(load(), first).expect("scene");
        s.view(view);
        s.light(light);
        s.shown = shown;
        s.doing = doing;
        s.spots = Spots::read(&spots);
        s.marks(&marks, &mark_colours);
        for (key, w, h, px) in drawings {
            s.boards.drawings.insert(key, texture(w, h, px));
        }
        s.eye.to(turn, place, false);
        let t = std::time::Instant::now();
        // With a fourth argument: the real surfaces from that map.
        let map = a.get(4).and_then(|p| SurfacePack::open(p.as_ref()));
        let degrees = f64::from(heading).to_degrees();
        let real = map.and_then(|m| Ground::new(&m, at, degrees, shift));
        let picture = Picture::read(&data, heading, real);
        println!(
            "{} corners on the ground, {} houses, {} trees, made ready in {:?}",
            picture.ground.len(),
            picture.houses.all.len(),
            picture.trees.len(),
            t.elapsed()
        );
        s.picture(picture, pose, 1.0, 0.0);
        s.begin(1.0);
        let t = std::time::Instant::now();
        s.draw(&car);
        // Signs come up in the first quarter of a second.
        s.begin(2.0);
        s.draw(&car);
        gl.bind_framebuffer(glow::READ_FRAMEBUFFER, Some(frame));
        gl.bind_framebuffer(glow::DRAW_FRAMEBUFFER, Some(flat));
        gl.blit_framebuffer(
            0,
            0,
            w,
            h,
            0,
            0,
            w,
            h,
            glow::COLOR_BUFFER_BIT,
            glow::NEAREST,
        );
        gl.bind_framebuffer(glow::READ_FRAMEBUFFER, Some(flat));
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
