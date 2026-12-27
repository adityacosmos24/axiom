//! Entry point for the Android app (app.tracklap.Engine). Works on files, so long recordings never fill the app's memory.
use jni::{
    objects::{JClass, JString},
    sys::jstring,
    JNIEnv,
};
use std::{
    fs,
    panic::{catch_unwind, AssertUnwindSafe},
    ptr,
};

/// Writes a JSON report to `out`. With a track: laps, controls and coaching. Without one: a quality check.
/// Returns null when it worked, otherwise a message.
#[no_mangle]
pub extern "system" fn Java_app_tracklap_Engine_run<'a>(
    mut env: JNIEnv<'a>,
    _: JClass<'a>,
    rec: JString<'a>,
    track: JString<'a>,
    out: JString<'a>,
) -> jstring {
    let r = catch_unwind(AssertUnwindSafe(|| -> Result<(), String> {
        let mut text = |s: &JString| -> Result<String, String> { env.get_string(s).map(Into::into).map_err(|e| e.to_string()) };
        let data = fs::read(text(&rec)?).map_err(|e| format!("cannot read the recording: {e}"))?;
        let report = if track.is_null() {
            crate::check(&data)?
        } else {
            crate::process(&data, &fs::read(text(&track)?).map_err(|e| format!("cannot read the track: {e}"))?)?
        };
        fs::write(text(&out)?, report).map_err(|e| format!("cannot save the report: {e}"))
    }))
    .unwrap_or_else(|_| Err("internal error".into()));
    match r {
        Ok(()) => ptr::null_mut(),
        Err(e) => env.new_string(e).map_or(ptr::null_mut(), |s| s.into_raw()),
    }
}

/// Makes a track map from a survey recording. `width` is in metres, or 0 if nobody measured it. Null when it worked, otherwise a message.
#[no_mangle]
pub extern "system" fn Java_app_tracklap_Engine_map<'a>(
    mut env: JNIEnv<'a>,
    _: JClass<'a>,
    rec: JString<'a>,
    name: JString<'a>,
    width: f64,
    out: JString<'a>,
) -> jstring {
    let r = catch_unwind(AssertUnwindSafe(|| -> Result<(), String> {
        let mut text = |s: &JString| -> Result<String, String> { env.get_string(s).map(Into::into).map_err(|e| e.to_string()) };
        let data = fs::read(text(&rec)?).map_err(|e| format!("cannot read the recording: {e}"))?;
        let map = crate::survey::survey(&data, &text(&name)?, (width > 0.0).then_some(width))?;
        fs::write(text(&out)?, map).map_err(|e| format!("cannot save the map: {e}"))
    }))
    .unwrap_or_else(|_| Err("internal error".into()));
    match r {
        Ok(()) => ptr::null_mut(),
        Err(e) => env.new_string(e).map_or(ptr::null_mut(), |s| s.into_raw()),
    }
}

/// A track's corners and turn calls. Returns JSON, or "!" and a message.
#[no_mangle]
pub extern "system" fn Java_app_tracklap_Engine_corners<'a>(mut env: JNIEnv<'a>, _: JClass<'a>, track: JString<'a>) -> jstring {
    let r = catch_unwind(AssertUnwindSafe(|| -> Result<String, String> {
        let path: String = env.get_string(&track).map_err(|e| e.to_string())?.into();
        crate::corners(&fs::read(path).map_err(|e| format!("cannot read the track: {e}"))?)
    }))
    .unwrap_or_else(|_| Err("internal error".into()));
    env.new_string(r.unwrap_or_else(|e| format!("!{e}"))).map_or(ptr::null_mut(), |s| s.into_raw())
}

/// Laps in a short piece of recording. Returns JSON, or "!" and a message.
#[no_mangle]
pub extern "system" fn Java_app_tracklap_Engine_laps<'a>(
    mut env: JNIEnv<'a>,
    _: JClass<'a>,
    rec: jni::objects::JByteArray<'a>,
    track: JString<'a>,
) -> jstring {
    let r = catch_unwind(AssertUnwindSafe(|| -> Result<String, String> {
        let data = env.convert_byte_array(&rec).map_err(|e| e.to_string())?;
        let path: String = env.get_string(&track).map_err(|e| e.to_string())?.into();
        crate::laps(&data, &fs::read(path).map_err(|e| format!("cannot read the track: {e}"))?)
    }))
    .unwrap_or_else(|_| Err("internal error".into()));
    env.new_string(r.unwrap_or_else(|e| format!("!{e}"))).map_or(ptr::null_mut(), |s| s.into_raw())
}
