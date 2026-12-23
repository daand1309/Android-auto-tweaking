//! What Kotlin may call (`com.daand.drivemusic.RustEngine`). Nothing here decides anything: it hands values over.
//! A panic never crosses into Java: `with_env` catches it and it becomes a Java exception, which Kotlin catches.

mod brain;
mod car;
mod traffic;

use std::num::NonZeroU32;

use engine::matcher::Fix;
use engine::memory::Memory;
use engine::pack::SurfacePack;
use engine::surface::Ground;
use engine::tracker::{Car as CarNow, Tracker};
use engine::{Maps, Moved, wire};
use jni::errors::ThrowRuntimeExAndDefault;
use jni::objects::{
    JByteArray, JClass, JDoubleArray, JFloatArray, JIntArray, JObjectArray, JString,
};
use jni::sys::{jboolean, jdouble, jfloat, jint, jlong};
use jni::{Env, EnvUnowned};
use render::camera::{Place, View};
use render::lamps::{Car, Spots};
use render::{Light, Scene, motion::Rigid, picture::Picture};

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_nativeVersion<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
) -> JString<'local> {
    env.with_env(|env| JString::from_str(env, engine::VERSION))
        .resolve::<ThrowRuntimeExAndDefault>()
}

/// Why a call failed; Kotlin gets it as a RuntimeException.
#[derive(Debug)]
struct Failed(String);
impl std::fmt::Display for Failed {
    fn fmt(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
        f.write_str(&self.0)
    }
}
impl std::error::Error for Failed {}
impl From<jni::errors::Error> for Failed {
    fn from(e: jni::errors::Error) -> Self {
        Failed(e.to_string())
    }
}

#[cfg(target_os = "android")]
#[link(name = "EGL")]
unsafe extern "C" {
    fn eglGetProcAddress(name: *const std::ffi::c_char) -> *const std::ffi::c_void;
}
/// The app's tests load this on a computer, for everything but the drawing.
#[allow(non_snake_case)]
#[cfg(not(target_os = "android"))]
unsafe fn eglGetProcAddress(_: *const std::ffi::c_char) -> *const std::ffi::c_void {
    std::ptr::null()
}

/// The scene Kotlin holds as a number.
///
/// SAFETY: `scene` came from `sceneNew`, wasn't freed, and only the drawing thread uses it (RustSceneView sees to it).
unsafe fn at<'a>(scene: jlong) -> Result<&'a mut Scene, Failed> {
    unsafe { (scene as *mut Scene).as_mut() }.ok_or_else(|| Failed("no scene".into()))
}

fn floats(env: &Env, from: &JFloatArray) -> Result<Vec<f32>, Failed> {
    let mut to = vec![0.0; from.len(env)?];
    from.get_region(env, 0, &mut to)?;
    Ok(to)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_sceneNew<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    camera: JFloatArray<'local>,
) -> jlong {
    env.with_env(|env| -> Result<jlong, Failed> {
        let camera = floats(env, &camera)?
            .try_into()
            .map_err(|_| Failed("a camera is 12 numbers".into()))?;
        // SAFETY: GLSurfaceView made its context current on this thread before it called us.
        let gl = unsafe {
            glow::Context::from_loader_function_cstr(|name| eglGetProcAddress(name.as_ptr()))
        };
        Ok(Box::into_raw(Box::new(Scene::new(gl, camera).map_err(Failed)?)) as jlong)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// Only gives the memory back: what was in the drawing context went with it.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_sceneFree(
    _env: EnvUnowned,
    _class: JClass,
    scene: jlong,
) {
    if scene != 0 {
        // SAFETY: as in `at`; Kotlin forgets the number.
        drop(unsafe { Box::from_raw(scene as *mut Scene) });
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_sceneView(
    mut env: EnvUnowned,
    _class: JClass,
    scene: jlong,
    width: jint,
    height: jint,
) {
    env.with_env(|_| -> Result<(), Failed> {
        // SAFETY: see `at`.
        unsafe { at(scene) }?.view(View {
            w: width as f32,
            h: height as f32,
        });
        Ok(())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_sceneLight<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    scene: jlong,
    colours: JIntArray<'local>,
    reach: JFloatArray<'local>,
    background: jint,
    azimuth: jfloat,
    elevation: jfloat,
) {
    env.with_env(|env| -> Result<(), Failed> {
        let mut argb = vec![0; colours.len(env)?];
        colours.get_region(env, 0, &mut argb)?;
        let argb: Vec<u32> = argb.into_iter().map(|c| c as u32).collect();
        let sun = [azimuth.to_radians(), elevation.to_radians()];
        let light = Light::new(&argb, &floats(env, &reach)?, background as u32, sun);
        // SAFETY: see `at`.
        unsafe { at(scene) }?.light(light);
        Ok(())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_sceneEye(
    mut env: EnvUnowned,
    _class: JClass,
    scene: jlong,
    turn: jfloat,
    x: jfloat,
    y: jfloat,
    w: jfloat,
    h: jfloat,
    held: jboolean,
    shown: jfloat,
) {
    env.with_env(|_| -> Result<(), Failed> {
        // SAFETY: see `at`.
        let scene = unsafe { at(scene) }?;
        scene.eye.to(turn, Place { x, y, w, h }, held);
        scene.shown = shown;
        Ok(())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_sceneSpots<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    scene: jlong,
    spots: JFloatArray<'local>,
) {
    env.with_env(|env| -> Result<(), Failed> {
        let spots = Spots::read(&floats(env, &spots)?);
        // SAFETY: see `at`.
        unsafe { at(scene) }?.spots = spots;
        Ok(())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// The drawing of a sign, a traffic light or a name (texture 0: gone).
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_sceneDrawing(
    mut env: EnvUnowned,
    _class: JClass,
    scene: jlong,
    key: jint,
    texture: jint,
) {
    env.with_env(|_| -> Result<(), Failed> {
        // SAFETY: see `at`.
        let drawings = &mut unsafe { at(scene) }?.boards.drawings;
        match NonZeroU32::new(texture as u32) {
            Some(t) => drawings.insert(key as u32, glow::NativeTexture(t)),
            None => drawings.remove(&(key as u32)),
        };
        Ok(())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_sceneCar<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    scene: jlong,
    doing: JFloatArray<'local>,
    marks: JFloatArray<'local>,
    colours: JIntArray<'local>,
) {
    env.with_env(|env| -> Result<(), Failed> {
        let mut n = [0.0; Car::NUMBERS];
        doing.get_region(env, 0, &mut n)?;
        let mut argb = vec![0; colours.len(env)?];
        colours.get_region(env, 0, &mut argb)?;
        let argb: Vec<u32> = argb.into_iter().map(|c| c as u32).collect();
        let marks = floats(env, &marks)?;
        // SAFETY: see `at`.
        let scene = unsafe { at(scene) }?;
        scene.doing = Car::read(&n);
        scene.marks(&marks, &argb);
        Ok(())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// A picture on its way to the scene, which Kotlin holds as a number: made on any thread, then handed on once.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_pictureNew<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    data: JFloatArray<'local>,
    heading: jdouble,
    surfaces: jlong,
    lat: jdouble,
    lon: jdouble,
    shift: jfloat,
) -> jlong {
    env.with_env(|env| -> Result<jlong, Failed> {
        // SAFETY: 0, or from `surfacesNew` and used by the one thread that makes the pictures.
        let map = unsafe { (surfaces as *const SurfacePack).as_ref() }.filter(|_| lat.is_finite());
        let real = map.and_then(|m| Ground::new(m, [lat, lon], heading, shift.into()));
        let data = floats(env, &data)?;
        let picture = Picture::read(&data, heading.to_radians() as f32, real);
        Ok(Box::into_raw(Box::new(picture)) as jlong)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_surfacesNew<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
) -> jlong {
    env.with_env(|env| -> Result<jlong, Failed> {
        let path = path.try_to_string(env)?;
        Ok(SurfacePack::open(path.as_ref()).map_or(0, |m| Box::into_raw(Box::new(m)) as jlong))
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_surfacesFree(
    _env: EnvUnowned,
    _class: JClass,
    surfaces: jlong,
) {
    if surfaces != 0 {
        // SAFETY: it came from `surfacesNew`; Kotlin forgets the number.
        drop(unsafe { Box::from_raw(surfaces as *mut SurfacePack) });
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_pictureFree(
    _env: EnvUnowned,
    _class: JClass,
    picture: jlong,
) {
    if picture != 0 {
        // SAFETY: it came from `pictureNew` and the scene never got it; Kotlin forgets the number.
        drop(unsafe { Box::from_raw(picture as *mut Picture) });
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_scenePose(
    mut env: EnvUnowned,
    _class: JClass,
    scene: jlong,
    picture: jlong,
    ox: jfloat,
    oy: jfloat,
    turn: jfloat,
    now: jdouble,
    speed: jfloat,
) {
    env.with_env(|_| -> Result<(), Failed> {
        // SAFETY: it came from `pictureNew`, and Kotlin forgets the number now.
        let picture = (picture != 0).then(|| unsafe { Box::from_raw(picture as *mut Picture) });
        // SAFETY: see `at`.
        let scene = unsafe { at(scene) }?;
        let pose = Rigid::from_pose(ox, oy, turn);
        match picture {
            None => scene.motion.pose(pose, now, speed),
            Some(p) => scene.picture(*p, pose, now, speed),
        }
        Ok(())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_sceneBegin(
    mut env: EnvUnowned,
    _class: JClass,
    scene: jlong,
    now: jdouble,
) -> jint {
    env.with_env(|_| -> Result<jint, Failed> {
        // SAFETY: see `at`.
        Ok(unsafe { at(scene) }?.begin(now) as jint)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_sceneDraw<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    scene: jlong,
    textures: JIntArray<'local>,
    places: JFloatArray<'local>,
) {
    env.with_env(|env| -> Result<(), Failed> {
        let mut ids = vec![0; textures.len(env)?];
        textures.get_region(env, 0, &mut ids)?;
        let places = floats(env, &places)?;
        // (A texture 0 is one that is not there yet.)
        let car: Vec<_> = ids
            .iter()
            .zip(places.as_chunks::<5>().0)
            .filter_map(|(&id, &p)| Some((glow::NativeTexture(NonZeroU32::new(id as u32)?), p)))
            .collect();
        // SAFETY: see `at`.
        unsafe { at(scene) }?.draw(&car);
        Ok(())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// A road engine on the maps at `paths` (`Maps::open` has the order), which Kotlin holds as a number; 0: no road map.
/// `memory`: what is known of the owner's usual ways, as their file has it; null: not to use them.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_roadsNew<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    paths: JObjectArray<'local, JString<'local>>,
    marks: jboolean,
    memory: JString<'local>,
) -> jlong {
    env.with_env(|env| -> Result<jlong, Failed> {
        let text = |env: &Env, s: JString| -> Result<Option<String>, Failed> {
            Ok(if s.is_null() {
                None
            } else {
                Some(s.try_to_string(env)?)
            })
        };
        let mut names: [Option<String>; 11] = Default::default();
        for (i, name) in names.iter_mut().enumerate() {
            let path = paths.get_element(env, i)?;
            *name = text(env, path)?;
        }
        let maps = Maps::open(&names.each_ref().map(Option::as_deref), marks);
        let memory = text(env, memory)?.map(|t| Memory::read(&t));
        Ok(maps.map_or(0, |m| {
            Box::into_raw(Box::new(Tracker::new(m, memory))) as jlong
        }))
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_roadsFree(
    _env: EnvUnowned,
    _class: JClass,
    roads: jlong,
) {
    if roads != 0 {
        // SAFETY: it came from `roadsNew`; Kotlin forgets the number.
        drop(unsafe { Box::from_raw(roads as *mut Tracker) });
    }
}

/// One GPS fix; the answer as `wire` writes it.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_roadsFix<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    roads: jlong,
    numbers: JDoubleArray<'local>,
) -> JByteArray<'local> {
    env.with_env(|env| -> Result<JByteArray, Failed> {
        let mut n = [0.0; 14];
        numbers.get_region(env, 0, &mut n)?;
        let known = |x: f64| Some(x).filter(|x| !x.is_nan());
        let fix = Fix {
            lat: n[0],
            lon: n[1],
            heading: known(n[2]),
            speed: n[3],
            accuracy: n[4],
            heading_trusted: n[5] != 0.0,
        };
        let car = CarNow {
            heading: known(n[6]),
            hint: n[7] as i32,
            turning: n[8] as i32,
            slowing: n[9] != 0.0,
            moved: Moved {
                by: known(n[10]).zip(known(n[11])).map(|(e, n)| [e, n]),
                ms: n[12] as i64,
            },
            now_ms: n[13] as i64,
        };
        // SAFETY: it came from `roadsNew`, wasn't freed, and only one thread at a time uses it (RustRoads sees to it).
        let roads = unsafe { (roads as *mut Tracker).as_mut() };
        let roads = roads.ok_or_else(|| Failed("no road engine".into()))?;
        Ok(env.byte_array_from_slice(&wire::on_fix(roads, &fix, &car))?)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}
