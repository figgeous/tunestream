//! JNI surface for `app.tunestream.Detector`. Hops cross the boundary as JSON
//! so the Kotlin side needs no struct mirroring.
use crate::{Config, Detector};
use jni::objects::{JClass, JFloatArray, JString};
use jni::sys::{jfloat, jint, jlong};
use jni::JNIEnv;

fn detector<'a>(handle: jlong) -> &'a mut Detector {
    assert!(handle != 0, "null detector handle");
    unsafe { &mut *(handle as *mut Detector) }
}

fn to_jstring<'a>(env: &JNIEnv<'a>, s: String) -> JString<'a> {
    env.new_string(s).expect("new_string")
}

#[no_mangle]
pub extern "system" fn Java_app_tunestream_Detector_nativeCreate<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    index_json: JString<'a>,
    window_s: jfloat,
    hop_s: jfloat,
    confirm: jint,
    min_score: jfloat,
) -> jlong {
    let json: String = env.get_string(&index_json).expect("index json").into();
    let cfg = Config { window_s, hop_s, confirm: confirm.max(1) as usize, min_score, ..Config::default() };
    match std::panic::catch_unwind(|| Detector::new(json, cfg)) {
        Ok(det) => Box::into_raw(Box::new(det)) as jlong,
        Err(_) => 0,
    }
}

/// Returns a JSON array of hops (possibly empty) produced by this chunk of 48 kHz mono PCM.
#[no_mangle]
pub extern "system" fn Java_app_tunestream_Detector_nativePush<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
    pcm: JFloatArray<'a>,
) -> JString<'a> {
    let len = env.get_array_length(&pcm).expect("array length") as usize;
    let mut buf = vec![0f32; len];
    env.get_float_array_region(&pcm, 0, &mut buf).expect("array region");
    let hops = detector(handle).push(&buf);
    to_jstring(&env, serde_json::to_string(&hops).expect("hops json"))
}

#[no_mangle]
pub extern "system" fn Java_app_tunestream_Detector_nativeAliases<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
    tune_id: JString<'a>,
) -> JString<'a> {
    let id: String = env.get_string(&tune_id).expect("tune id").into();
    to_jstring(&env, serde_json::to_string(&detector(handle).aliases(&id)).expect("aliases json"))
}

#[no_mangle]
pub extern "system" fn Java_app_tunestream_Detector_nativeVersion<'a>(env: JNIEnv<'a>, _class: JClass<'a>, handle: jlong) -> JString<'a> {
    to_jstring(&env, detector(handle).version())
}

#[no_mangle]
pub extern "system" fn Java_app_tunestream_Detector_nativeDestroy(_env: JNIEnv, _class: JClass, handle: jlong) {
    if handle != 0 {
        drop(unsafe { Box::from_raw(handle as *mut Detector) });
    }
}

#[cfg(test)]
mod tests {
    use crate::{Candidate, Hop};

    #[test]
    fn hop_json_shape() {
        let hop = Hop {
            t: 4.0,
            top: vec![Candidate { score: 0.8, tune_id: "176".into(), setting_id: "25476".into(), name: "sandymount, the".into(), dance: "reel".into(), mode: "Gmajor".into() }],
            contour: "CEL".into(),
            announced: Some(("176".into(), "sandymount, the".into())),
            stale_hops: 0,
            pending: None,
            shift: 0,
            tune_cents: 0.0,
            tonality: 0.0,
            tempo_bpm: Some(108.0),
            tempo_ms: 0.5,
            decode_ms: 3.0,
            query_ms: 250.0,
        };
        let json = serde_json::to_string(&vec![hop]).unwrap();
        assert!(json.starts_with(r#"[{"t":4.0,"top":[{"score":0.8,"tune_id":"176""#), "{json}");
        assert!(json.contains(r#""announced":["176","sandymount, the"]"#), "{json}");
    }
}
