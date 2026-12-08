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

/// Nearby: dial `npub` at `address` only when [`rules::nearby_v4`] says the
/// address is on the local link (private or link-local IPv4 with a port).
/// Same answer shape as `control`. The Nearby module calls this, never a raw
/// `control("connect")`, so no Kotlin bug can make it dial a public address.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_havenapp_fipsnode_FipsNative_connectLocal(
    mut env: JNIEnv,
    _: JClass,
    npub: JString,
    address: JString,
    timeout_ms: jlong,
) -> jstring {
    let npub = get(&mut env, &npub).unwrap_or_default();
    let address = get(&mut env, &address).unwrap_or_default();
    let v = guarded(serde_json::json!({"ok": false, "error": "internal error"}), move || {
        if let Some(e) = connect_local_refusal(&npub, &address) {
            return serde_json::json!({"ok": false, "error": e});
        }
        let slot = node();
        let Some(n) = slot.as_ref() else { return serde_json::json!({"ok": false, "error": "not running"}) };
        let params = serde_json::json!({"npub": npub, "address": address, "transport": "udp"});
        match n.node().control("connect", params, Duration::from_millis(timeout_ms.max(0) as u64)) {
            Ok(data) => serde_json::json!({"ok": true, "data": data}),
            Err(e) => serde_json::json!({"ok": false, "error": format!("{e:#}")}),
        }
    });
    put(&mut env, Some(v.to_string()))
}

/// Why `connectLocal` refuses, or None. Never echoes the address back.
fn connect_local_refusal(npub: &str, address: &str) -> Option<&'static str> {
    if !npub.starts_with("npub1") || npub.len() != 63 {
        return Some("not an npub");
    }
    if !rules::nearby_v4(address) {
        return Some("not a local-link address");
    }
    None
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

#[cfg(test)]
mod tests {
    use super::connect_local_refusal;

    #[test]
    fn connect_local_gate() {
        let npub = format!("npub1{}", "q".repeat(58));
        #[allow(non_snake_case)]
        let NPUB = npub.as_str();
        assert_eq!(connect_local_refusal(NPUB, "192.168.49.1:4000"), None);
        assert_eq!(connect_local_refusal(NPUB, "8.8.8.8:2121"), Some("not a local-link address"));
        assert_eq!(connect_local_refusal(NPUB, "100.64.1.1:2121"), Some("not a local-link address"));
        assert_eq!(connect_local_refusal("nsec1abc", "192.168.49.1:4000"), Some("not an npub"));
    }
}
