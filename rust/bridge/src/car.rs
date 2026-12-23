//! The car reading (`com.daand.drivemusic.obd.RustCar`). Rust decides what to ask; the asking itself is Kotlin's, whose
//! read-only gate stands before the adapter.

use engine::car::gate::ReadOnlyCommand;
use engine::car::gears::Advisor;
use engine::car::session::{Gone, Got, Link, Session};
use engine::car::wire::{self, Drive};
use jni::errors::ThrowRuntimeExAndDefault;
use jni::objects::{JByteArray, JClass, JObject, JString, JThrowable, JValue};
use jni::sys::{jdouble, jint, jlong};
use jni::{Env, EnvUnowned, jni_sig, jni_str};

use crate::Failed;

/// Kotlin's end of the line (`RustCar.Line`).
struct Line<'a, 'l> {
    env: &'a mut Env<'l>,
    line: &'a JObject<'l>,
    /// The last thing it threw. Java may not be called on with that still in the air, so it waits here.
    thrown: Option<JThrowable<'l>>,
    /// The last one for each `Gone::stop`: what ended a question is not what was thrown at the tidying up after it.
    gone: [Option<JThrowable<'l>>; 2],
}

impl Line<'_, '_> {
    /// None: it threw.
    fn call<T>(
        &mut self,
        f: impl FnOnce(&mut Env, &JObject) -> jni::errors::Result<T>,
    ) -> Option<T> {
        let line = self.line;
        let answer = self.env.with_local_frame(8, |env| f(env, line));
        if let Some(t) = self.env.exception_occurred() {
            self.env.exception_clear();
            self.thrown = Some(t);
        }
        answer.ok()
    }
}

impl Link for Line<'_, '_> {
    fn send(&mut self, cmd: &ReadOnlyCommand, timeout_ms: i64) -> Result<String, Gone> {
        self.thrown = None;
        let answer = self.call(|env, line| {
            let cmd = JString::from_str(env, cmd.text())?;
            let args = [JValue::Object(cmd.as_ref()), JValue::Long(timeout_ms)];
            let sig = jni_sig!((java.lang.String, long) -> java.lang.String);
            let answer = env
                .call_method(line, jni_str!("send"), sig, &args)?
                .into_object()?;
            env.cast_local::<JString>(answer)?.try_to_string(env)
        });
        answer.ok_or_else(|| {
            let interrupted = jni_str!("java/lang/InterruptedException");
            let stop = self
                .thrown
                .as_ref()
                .is_some_and(|t| self.env.is_instance_of(t, interrupted).unwrap_or(false));
            self.gone[usize::from(stop)] = self.thrown.take();
            Gone { stop }
        })
    }
    fn now(&mut self) -> i64 {
        self.call(|env, line| {
            env.call_method(line, jni_str!("now"), jni_sig!(() -> long), &[])?
                .into_long()
        })
        .unwrap_or(0)
    }
    fn heard(&mut self) {
        self.call(|env, line| {
            env.call_method(line, jni_str!("heard"), jni_sig!(() -> void), &[])
                .map(drop)
        });
    }
    fn log(&mut self, text: &str) {
        self.call(|env, line| {
            let text = JString::from_str(env, text)?;
            env.call_method(
                line,
                jni_str!("log"),
                jni_sig!((java.lang.String) -> void),
                &[JValue::Object(text.as_ref())],
            )
            .map(drop)
        });
    }
    fn got(&mut self, from: Got, blocks: &[(u8, Vec<u8>)]) {
        self.call(|env, line| {
            let blocks = env.byte_array_from_slice(&wire::blocks(blocks))?;
            let args = [JValue::Int(from as i32), JValue::Object(blocks.as_ref())];
            env.call_method(
                line,
                jni_str!("got"),
                jni_sig!((int, [byte]) -> void),
                &args,
            )
            .map(drop)
        });
    }
    fn more(&mut self, ms: i64) -> bool {
        let args = [JValue::Long(ms)];
        self.call(|env, line| {
            env.call_method(line, jni_str!("more"), jni_sig!((long) -> boolean), &args)?
                .into_bool()
        })
        .unwrap_or(false)
    }
}

/// A conversation with an adapter, for an engine of so many litres.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_carNew(
    _env: EnvUnowned,
    _class: JClass,
    litres: jdouble,
) -> jlong {
    Box::into_raw(Box::new(Session::new(litres))) as jlong
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_carFree(
    _env: EnvUnowned,
    _class: JClass,
    car: jlong,
) {
    if car != 0 {
        // SAFETY: it came from `carNew`; Kotlin forgets the number.
        drop(unsafe { Box::from_raw(car as *mut Session) });
    }
}

/// See `wire::ask`. What the line threw, if that ended it, goes on out.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_carAsk<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    car: jlong,
    line: JObject<'l>,
    what: jint,
    question: JByteArray<'l>,
) -> JByteArray<'l> {
    env.with_env(|env| -> Result<JByteArray, Failed> {
        let question = env.convert_byte_array(&question)?;
        // SAFETY: it came from `carNew`, wasn't freed, and only one thread at a time uses it (RustCar sees to it).
        let car = unsafe { (car as *mut Session).as_mut() }
            .ok_or_else(|| Failed("no conversation".into()))?;
        let mut link = Line {
            env,
            line: &line,
            thrown: None,
            gone: [None, None],
        };
        let answer = wire::ask(car, &mut link, what, &question);
        let mut gone = link.gone;
        match answer {
            Ok(answer) => Ok(env.byte_array_from_slice(&answer)?),
            Err(Gone { stop }) => Err(match gone[usize::from(stop)].take() {
                Some(thrown) => env
                    .throw(thrown)
                    .map_or_else(Failed::from, |()| Failed("the line threw".into())),
                None => Failed("not a question for the car".into()),
            }),
        }
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// What a drive keeps; see `Drive::new`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_driveNew<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    question: JByteArray<'l>,
) -> jlong {
    env.with_env(|env| -> Result<jlong, Failed> {
        Ok(Box::into_raw(Box::new(Drive::new(&env.convert_byte_array(&question)?))) as jlong)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_driveFree(
    _env: EnvUnowned,
    _class: JClass,
    drive: jlong,
) {
    if drive != 0 {
        // SAFETY: it came from `driveNew`; Kotlin forgets the number.
        drop(unsafe { Box::from_raw(drive as *mut Drive) });
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_driveAdd<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    drive: jlong,
    reading: JByteArray<'l>,
) -> JByteArray<'l> {
    env.with_env(|env| -> Result<JByteArray, Failed> {
        let reading = env.convert_byte_array(&reading)?;
        // SAFETY: it came from `driveNew`, wasn't freed, and only one thread at a time uses it (RustCar sees to it).
        let drive =
            unsafe { (drive as *mut Drive).as_mut() }.ok_or_else(|| Failed("no drive".into()))?;
        Ok(env.byte_array_from_slice(&drive.add(&reading))?)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// The gear advice's memory; see `wire::advise`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_gearsNew(
    _env: EnvUnowned,
    _class: JClass,
) -> jlong {
    Box::into_raw(Box::new(Advisor::default())) as jlong
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_gearsFree(
    _env: EnvUnowned,
    _class: JClass,
    gears: jlong,
) {
    if gears != 0 {
        // SAFETY: it came from `gearsNew`; Kotlin forgets the number.
        drop(unsafe { Box::from_raw(gears as *mut Advisor) });
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_gearsAdvise<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    gears: jlong,
    question: JByteArray<'l>,
) -> JByteArray<'l> {
    env.with_env(|env| -> Result<JByteArray, Failed> {
        let question = env.convert_byte_array(&question)?;
        // SAFETY: it came from `gearsNew`, wasn't freed, and only one thread at a time uses it (RustGears sees to it).
        let gears = unsafe { (gears as *mut Advisor).as_mut() }
            .ok_or_else(|| Failed("no advisor".into()))?;
        Ok(env.byte_array_from_slice(&wire::advise(gears, &question))?)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// See `wire::body`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_bodyDecode<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    blocks: JByteArray<'l>,
) -> JByteArray<'l> {
    env.with_env(|env| -> Result<JByteArray, Failed> {
        let blocks = env.convert_byte_array(&blocks)?;
        Ok(env.byte_array_from_slice(&wire::body(&blocks))?)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}
