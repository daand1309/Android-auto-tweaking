//! What Kotlin may call (`com.daand.drivemusic.RustEngine`). Nothing here decides anything: it hands values over.
//! A panic never crosses into Java: `with_env` catches it and it becomes a Java exception, which Kotlin catches.

use std::num::NonZeroU32;

use jni::errors::ThrowRuntimeExAndDefault;
use jni::objects::{JClass, JFloatArray, JIntArray, JString};
use jni::sys::{jboolean, jdouble, jfloat, jint, jlong};
use jni::{Env, EnvUnowned};
use render::{Scene, camera::View, motion::Rigid};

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
    palette: JIntArray<'local>,
) -> jlong {
    env.with_env(|env| -> Result<jlong, Failed> {
        let camera = floats(env, &camera)?
            .try_into()
            .map_err(|_| Failed("a camera is 12 numbers".into()))?;
        let mut colours = vec![0; palette.len(env)?];
        palette.get_region(env, 0, &mut colours)?;
        let colours: Vec<u32> = colours.into_iter().map(|c| c as u32).collect();
        // SAFETY: GLSurfaceView made its context current on this thread before it called us.
        let gl = unsafe {
            glow::Context::from_loader_function_cstr(|name| eglGetProcAddress(name.as_ptr()))
        };
        Ok(Box::into_raw(Box::new(Scene::new(gl, camera, &colours).map_err(Failed)?)) as jlong)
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
    top: jint,
    bottom: jfloat,
    pic_w: jfloat,
    pic_h: jfloat,
) {
    env.with_env(|_| -> Result<(), Failed> {
        let view = View {
            w: width as f32,
            h: height as f32,
            top: top as f32,
            bottom,
            pic: [pic_w, pic_h],
        };
        // SAFETY: see `at`.
        unsafe { at(scene) }?.view(view);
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
    zoom: jfloat,
    held: jboolean,
) {
    env.with_env(|_| -> Result<(), Failed> {
        // SAFETY: see `at`.
        unsafe { at(scene) }?.eye.to(turn, zoom, held);
        Ok(())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_scenePose<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
    scene: jlong,
    strokes: JFloatArray<'local>,
    ox: jfloat,
    oy: jfloat,
    turn: jfloat,
    now: jdouble,
    speed: jfloat,
) {
    env.with_env(|env| -> Result<(), Failed> {
        // SAFETY: see `at`.
        let scene = unsafe { at(scene) }?;
        let pose = Rigid::from_pose(ox, oy, turn);
        if strokes.is_null() {
            scene.motion.pose(pose, now, speed);
        } else {
            scene.picture(&floats(env, &strokes)?, pose, now, speed);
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
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_sceneDraw(
    mut env: EnvUnowned,
    _class: JClass,
    scene: jlong,
    texture: jint,
) {
    env.with_env(|_| -> Result<(), Failed> {
        // SAFETY: see `at`.
        unsafe { at(scene) }?.draw(NonZeroU32::new(texture as u32).map(glow::NativeTexture));
        Ok(())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}
