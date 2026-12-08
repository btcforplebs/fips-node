//! JNI for `com.havenapp.fipsnode.FipsNative` (a Kotlin `object` whose
//! `external` functions are `@JvmStatic`). One node per process. Nothing
//! here panics into the JVM: each call catches it.
//!
//! The mesh key passed to `start` is the node's own key, made by the app on
//! first run. It is never a Nostr account key.

pub mod fd_tun;
pub mod rules;

use std::sync::Mutex;
use std::time::Duration;

use jni::JNIEnv;
use jni::objects::{JClass, JString};
use jni::sys::{jint, jlong, jstring};

use fd_tun::FdNode;
use zeroize::Zeroizing;

static NODE: Mutex<Option<FdNode>> = Mutex::new(None);

fn node() -> std::sync::MutexGuard<'static, Option<FdNode>> {
    NODE.lock().unwrap_or_else(|e| e.into_inner())
}

fn get(env: &mut JNIEnv, s: &JString) -> Option<String> {
    if s.is_null() {
        return None;
    }
    env.get_string(s).ok().map(Into::into)
}

fn put(env: &mut JNIEnv, s: Option<String>) -> jstring {
    match s {
        Some(s) => env.new_string(s).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut()),
        None => std::ptr::null_mut(),
    }
}

fn guarded<T>(fallback: T, f: impl FnOnce() -> T + std::panic::UnwindSafe) -> T {
    std::panic::catch_unwind(f).unwrap_or(fallback)
}

/// Logs to logcat (tag FipsNode) on Android; stderr elsewhere.
fn init_logging() {
    static ONCE: std::sync::Once = std::sync::Once::new();
    ONCE.call_once(|| {
        #[cfg(target_os = "android")]
        {
            unsafe extern "C" {
                fn __android_log_write(prio: i32, tag: *const std::ffi::c_char, text: *const std::ffi::c_char) -> i32;
            }
            fipsnode::set_log_sink(
                Some(Box::new(|line: &str| {
                    if let Ok(text) = std::ffi::CString::new(line.replace('\0', "")) {
                        // 4 = ANDROID_LOG_INFO.
                        unsafe { __android_log_write(4, c"FipsNode".as_ptr(), text.as_ptr()) };
                    }
                })),
                "info",
            );
        }
        #[cfg(not(target_os = "android"))]
        fipsnode::set_log_sink(None, "info");
    });
}

/// A fresh mesh key (nsec), or null.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_havenapp_fipsnode_FipsNative_generateNsec(mut env: JNIEnv, _: JClass) -> jstring {
    let k = guarded(None, || Some(fipsnode::generate_nsec()));
    put(&mut env, k)
}

/// The npub for a key, or null if it is not a valid nsec.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_havenapp_fipsnode_FipsNative_npub(mut env: JNIEnv, _: JClass, nsec: JString) -> jstring {
    let nsec = Zeroizing::new(get(&mut env, &nsec).unwrap_or_default());
    let v = guarded(None, move || fipsnode::npub_of(&nsec).ok());
    put(&mut env, v)
}

/// The node's mesh address (fd…) for a key: the VPN's own address, known
/// before the node starts. Null if not a valid nsec.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_havenapp_fipsnode_FipsNative_address(mut env: JNIEnv, _: JClass, nsec: JString) -> jstring {
    let nsec = Zeroizing::new(get(&mut env, &nsec).unwrap_or_default());
    let v = guarded(None, move || fipsnode::address_of(&nsec).ok().map(|a| a.to_string()));
    put(&mut env, v)
}

/// Null if `yaml` would start, or the message for the user.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_havenapp_fipsnode_FipsNative_validateConfig(mut env: JNIEnv, _: JClass, yaml: JString) -> jstring {
    let yaml = get(&mut env, &yaml).unwrap_or_default();
    let v = guarded(Some("internal error".into()), move || {
        rules::problem(&yaml).or_else(|| fipsnode::config::parse(&yaml).err().map(|e| format!("{e:#}")))
    });
    put(&mut env, v)
}

/// Start on the VpnService TUN `fd` (detached: Rust closes it). Null on
/// success, or the error message. Blocks until the node is up (<= ~30 s):
/// call it off the main thread.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_havenapp_fipsnode_FipsNative_start(
    mut env: JNIEnv,
    _: JClass,
    nsec: JString,
    yaml: JString,
    fd: jint,
    help_route: jni::sys::jboolean,
) -> jstring {
    init_logging();
    // Our copy is wiped on drop; the JVM's String is the caller's to drop.
    let nsec = Zeroizing::new(get(&mut env, &nsec).unwrap_or_default());
    let yaml = get(&mut env, &yaml).unwrap_or_default();
    let v = guarded(Some("internal error".into()), move || {
        let mut slot = node();
        if slot.is_some() {
            // The fd was handed to us; do not leak it.
            if fd >= 0 {
                unsafe { libc::close(fd) };
            }
            return Some("already running".into());
        }
        // "Help route for others" (Advanced) is the only way leaf_only goes off.
        let yaml = match rules::for_start(&yaml, help_route != 0) {
            Ok(y) => y,
            Err(p) => {
                if fd >= 0 {
                    unsafe { libc::close(fd) };
                }
                return Some(p);
            }
        };
        match FdNode::start(&nsec, &yaml, fd) {
            Ok(n) => {
                *slot = Some(n);
                None
            }
            Err(e) => Some(format!("{e:#}")),
        }
    });
    put(&mut env, v)
}

/// Stop the node and close its TUN fd. Idempotent.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_havenapp_fipsnode_FipsNative_stop(_env: JNIEnv, _: JClass) {
    guarded((), || {
        let n = node().take();
        drop(n);
    })
}

/// Status JSON. `{"running":false,...}` when stopped.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_havenapp_fipsnode_FipsNative_statusJson(mut env: JNIEnv, _: JClass) -> jstring {
    let v = guarded(fipsnode::Status::stopped().to_json(), || {
        // try_lock: a status poll never waits behind a start.
        match NODE.try_lock() {
            Ok(n) => n.as_ref().map_or_else(|| fipsnode::Status::stopped().to_json(), FdNode::status_json),
            Err(_) => "{\"running\":false,\"busy\":true}".into(),
        }
    });
    put(&mut env, Some(v))
}

/// `show_*` or `connect` with JSON params (or null). Returns
/// `{"ok":true,"data":…}` or `{"ok":false,"error":"…"}`. Blocks up to
/// `timeout_ms`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_havenapp_fipsnode_FipsNative_control(
    mut env: JNIEnv,
    _: JClass,
    command: JString,
    params: JString,
    timeout_ms: jlong,
) -> jstring {
    let command = get(&mut env, &command).unwrap_or_default();
    let params = get(&mut env, &params);
    let v = guarded(serde_json::json!({"ok": false, "error": "internal error"}), move || {
        let params = match params.filter(|p| !p.trim().is_empty()) {
            None => serde_json::Value::Null,
            Some(p) => match serde_json::from_str(&p) {
                Ok(v) => v,
                Err(e) => return serde_json::json!({"ok": false, "error": format!("params: {e}")}),
            },
        };
        let slot = node();
        let Some(n) = slot.as_ref() else { return serde_json::json!({"ok": false, "error": "not running"}) };
        match n.node().control(&command, params, Duration::from_millis(timeout_ms.max(0) as u64)) {
            Ok(data) => serde_json::json!({"ok": true, "data": data}),
            Err(e) => serde_json::json!({"ok": false, "error": format!("{e:#}")}),
        }
    });
    put(&mut env, Some(v.to_string()))
}

/// The default network changed (ConnectivityManager onAvailable / onLost /
/// onLinkPropertiesChanged): re-check paths now.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_havenapp_fipsnode_FipsNative_networkChanged(_env: JNIEnv, _: JClass) {
    guarded((), || {
        if let Some(n) = node().as_ref() {
            n.node().network_changed();
        }
    })
}
