//! The live traffic jams and garage spaces (`com.daand.drivemusic.traffic.RustTraffic`).

use std::sync::{Mutex, PoisonError};

use engine::traffic::{self, Jam, View, garage};
use jni::errors::ThrowRuntimeExAndDefault;
use jni::objects::{JByteArray, JClass, JDoubleArray, JFloatArray, JIntArray, JLongArray};
use jni::sys::{jint, jlong};
use jni::{Env, EnvUnowned};

use crate::Failed;

/// The queues of the file read last, kept for the looks at them.
static JAMS: Mutex<Vec<Jam>> = Mutex::new(Vec::new());

fn longs<'l>(env: &mut Env<'l>, from: &[i64]) -> Result<JLongArray<'l>, Failed> {
    let to = JLongArray::new(env, from.len())?;
    to.set_region(env, 0, from)?;
    Ok(to)
}

/// Reads and keeps the queues. Back: how many, then each one's kind, delay, length, points, latitudes and longitudes.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_trafficParse<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    file: JByteArray<'l>,
    now_ms: jlong,
) -> JIntArray<'l> {
    env.with_env(|env| -> Result<JIntArray, Failed> {
        let file = env.convert_byte_array(&file)?;
        let jams = traffic::parse(&String::from_utf8_lossy(&file), now_ms);
        let mut out = vec![jams.len() as i32];
        for j in &jams {
            out.extend([j.kind, j.delay_s, j.length_m, j.points.len() as i32]);
            out.extend(j.points.iter().map(|p| p[0]));
            out.extend(j.points.iter().map(|p| p[1]));
        }
        *JAMS.lock().unwrap_or_else(PoisonError::into_inner) = jams;
        let to = JIntArray::new(env, out.len())?;
        to.set_region(env, 0, &out)?;
        Ok(to)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// The jam ahead on the road `numbers` (latitude, longitude, heading, offset, car's index, road class, slip road) and
/// `centre` (x, y ...) describe. Back: ahead, length, delay, kind, from, to; nothing = none.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_trafficAhead<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    numbers: JDoubleArray<'l>,
    centre: JFloatArray<'l>,
) -> JDoubleArray<'l> {
    env.with_env(|env| -> Result<JDoubleArray, Failed> {
        let mut n = [0.0; 7];
        numbers.get_region(env, 0, &mut n)?;
        let [lat, lon, heading, offset, car, class, link] = n;
        let centre = crate::floats(env, &centre)?;
        let view = View {
            centre: centre.as_chunks().0,
            car: car as i32,
            road_class: class as i32,
            link: link != 0.0,
            offset: offset as f32,
            heading,
            lat,
            lon,
        };
        let jams = JAMS.lock().unwrap_or_else(PoisonError::into_inner);
        let out = traffic::ahead(&jams, &view).map(|a| {
            [
                f64::from(a.ahead_m),
                f64::from(a.length_m),
                f64::from(a.delay_s),
                f64::from(a.kind),
                f64::from(a.from_m),
                f64::from(a.to_m),
            ]
        });
        let out = out.as_ref().map_or(&[][..], |a| &a[..]);
        let to = JDoubleArray::new(env, out.len())?;
        to.set_region(env, 0, out)?;
        Ok(to)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// Back: open, full, capacity, free, updated; nothing = not a garage's answer.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_trafficGarage<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    answer: JByteArray<'l>,
) -> JLongArray<'l> {
    env.with_env(|env| -> Result<JLongArray, Failed> {
        let answer = env.convert_byte_array(&answer)?;
        let live = garage::parse(&String::from_utf8_lossy(&answer)).map(|l| {
            [
                l.open.into(),
                l.full.into(),
                l.capacity.into(),
                l.free.into(),
                l.updated_s,
            ]
        });
        longs(env, live.as_ref().map_or(&[][..], |l| &l[..]))
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// `near`: per garage whether it was ever fetched, when, and its own time. Back: the one to show, -1 = none.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_daand_drivemusic_RustEngine_trafficPick<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    near: JLongArray<'l>,
    now_ms: jlong,
    now_s: jlong,
) -> jint {
    env.with_env(|env| -> Result<jint, Failed> {
        let mut all = vec![0; near.len(env)?];
        near.get_region(env, 0, &mut all)?;
        let near: Vec<_> = all
            .chunks_exact(3)
            .map(|g| (g[0] != 0).then_some((g[1], g[2])))
            .collect();
        Ok(garage::pick(&near, now_ms, now_s).map_or(-1, |i| i as jint))
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}
