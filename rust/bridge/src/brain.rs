//! The drive's brain (`com.daand.drivemusic.brain.RustBrain`). Rust decides; what it wants to know it asks Kotlin.

use engine::brain::wire;
use jni::errors::ThrowRuntimeExAndDefault;
use jni::objects::{JByteArray, JClass, JObject, JThrowable, JValue};
use jni::{EnvUnowned, jni_sig, jni_str};

use crate::Failed;

/// See `wire::on`. What a question threw, if that ended it, goes on out.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_brainOn<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    world: JObject<'l>,
    state: JByteArray<'l>,
    event: JByteArray<'l>,
) -> JByteArray<'l> {
    env.with_env(|env| -> Result<JByteArray, Failed> {
        let state = env.convert_byte_array(&state)?;
        let event = env.convert_byte_array(&event)?;
        // Java may not be called on with something thrown still in the air, so it waits here.
        let mut thrown: Option<JThrowable> = None;
        let answer = wire::on(&state, &event, |what, arg| {
            let answer = env.with_local_frame(8, |env| {
                let args = [JValue::Int(what), JValue::Int(arg)];
                let sig = jni_sig!((int, int) -> [byte]);
                let bytes = env
                    .call_method(&world, jni_str!("ask"), sig, &args)?
                    .into_object()?;
                let bytes = env.cast_local::<JByteArray>(bytes)?;
                env.convert_byte_array(&bytes)
            });
            if let Some(t) = env.exception_occurred() {
                env.exception_clear();
                thrown = Some(t);
            }
            answer.ok()
        });
        match (answer, thrown) {
            (Ok(answer), _) => Ok(env.byte_array_from_slice(&answer)?),
            (Err(_), Some(thrown)) => Err(env
                .throw(thrown)
                .map_or_else(Failed::from, |()| Failed("a question threw".into()))),
            (Err(_), None) => Err(Failed("a question got no answer".into())),
        }
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}
