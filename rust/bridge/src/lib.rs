//! What Kotlin may call (`com.daand.drivemusic.RustEngine`). Nothing here decides anything: it hands values over.
//! A panic never crosses into Java: `with_env` catches it and it becomes a Java exception, which Kotlin catches.

use jni::EnvUnowned;
use jni::errors::ThrowRuntimeExAndDefault;
use jni::objects::{JClass, JString};

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_nativeVersion<'local>(
    mut env: EnvUnowned<'local>,
    _class: JClass<'local>,
) -> JString<'local> {
    env.with_env(|env| JString::from_str(env, engine::VERSION))
        .resolve::<ThrowRuntimeExAndDefault>()
}
