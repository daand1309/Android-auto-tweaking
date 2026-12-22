//! What Kotlin may call (`com.daand.drivemusic.RustEngine`). Nothing here decides anything: it hands values over.
//! A panic never crosses into Java: `with_env` catches it and it becomes a Java exception, which Kotlin catches.

use std::num::NonZeroU32;

use jni::errors::ThrowRuntimeExAndDefault;
use jni::objects::{JClass, JFloatArray, JIntArray, JString};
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

#[cfg_attr(target_os = "android", link(name = "EGL"))]
unsafe extern "C" {
    fn eglGetProcAddress(name: *const std::ffi::c_char) -> *const std::ffi::c_void;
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
) -> jlong {
    env.with_env(|env| -> Result<jlong, Failed> {
        let picture = Picture::read(&floats(env, &data)?, heading.to_radians() as f32);
        Ok(Box::into_raw(Box::new(picture)) as jlong)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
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
