use androiddesktop_pairing_core::{
    server_finish, server_start, tls_binding, verify_proof, PairingGuard, PairingGuardDecision,
};
use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use std::sync::{Mutex, OnceLock};

static PAIRING_GUARD: OnceLock<Mutex<PairingGuard>> = OnceLock::new();

fn pairing_guard() -> &'static Mutex<PairingGuard> {
    PAIRING_GUARD.get_or_init(|| Mutex::new(PairingGuard::default()))
}

fn with_pairing_guard<T>(action: impl FnOnce(&mut PairingGuard) -> T) -> T {
    let mut guard = pairing_guard()
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner());
    action(&mut guard)
}

fn encode_pairing_guard_decision(decision: PairingGuardDecision) -> jlong {
    match decision {
        PairingGuardDecision::Allowed | PairingGuardDecision::Rejected => 0,
        PairingGuardDecision::Locked {
            retry_after_ms,
            newly_locked,
        } => {
            let retry_after_ms = retry_after_ms.min(i64::MAX as u64).max(1) as i64;
            if newly_locked {
                -retry_after_ms
            } else {
                retry_after_ms
            }
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_RemotePairingNative_pairingGuardBeginAttempt(
    _env: JNIEnv,
    _class: JClass,
    now_ms: jlong,
) -> jlong {
    with_pairing_guard(|guard| {
        encode_pairing_guard_decision(guard.begin_attempt(now_ms.max(0) as u64))
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_RemotePairingNative_pairingGuardRegisterFailure(
    _env: JNIEnv,
    _class: JClass,
    now_ms: jlong,
) -> jlong {
    with_pairing_guard(|guard| {
        encode_pairing_guard_decision(guard.register_failure(now_ms.max(0) as u64))
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_RemotePairingNative_pairingGuardRegisterSuccess(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    if with_pairing_guard(PairingGuard::register_success) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_RemotePairingNative_verifyProof(
    mut env: JNIEnv,
    _class: JClass,
    expected: JString,
    actual: JString,
) -> jboolean {
    let result = (|| -> Result<bool, String> {
        let expected = read_string(&mut env, &expected, "expected proof")?;
        let actual = read_string(&mut env, &actual, "actual proof")?;
        Ok(verify_proof(&expected, &actual))
    })();
    match result {
        Ok(true) => JNI_TRUE,
        Ok(false) => JNI_FALSE,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalStateException", error);
            JNI_FALSE
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_RemotePairingNative_serverExchange(
    mut env: JNIEnv,
    _class: JClass,
    code: JString,
    client_id: JString,
    device_id: JString,
    client_message: JString,
    certificate_sha256: JString,
) -> jstring {
    let result = server_exchange_from_jni(
        &mut env,
        code,
        client_id,
        device_id,
        client_message,
        certificate_sha256,
    )
    .unwrap_or_else(|error| format!("ERR|{}", sanitize_error(&error)));

    match env.new_string(result) {
        Ok(value) => value.into_raw(),
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalStateException",
                format!("pairing JNI response allocation failed: {error}"),
            );
            std::ptr::null_mut()
        }
    }
}

fn server_exchange_from_jni(
    env: &mut JNIEnv,
    code: JString,
    client_id: JString,
    device_id: JString,
    client_message: JString,
    certificate_sha256: JString,
) -> Result<String, String> {
    let code = read_string(env, &code, "pairing code")?;
    let client_id = read_string(env, &client_id, "client id")?;
    let device_id = read_string(env, &device_id, "device id")?;
    let client_message = read_string(env, &client_message, "client message")?;
    let certificate_sha256 = read_string(env, &certificate_sha256, "certificate fingerprint")?;
    server_exchange(
        &code,
        &client_id,
        &device_id,
        &client_message,
        &certificate_sha256,
    )
}

fn read_string(env: &mut JNIEnv, value: &JString, name: &str) -> Result<String, String> {
    env.get_string(value)
        .map(Into::into)
        .map_err(|error| format!("{name} JNI read failed: {error}"))
}

fn server_exchange(
    code: &str,
    client_id: &str,
    device_id: &str,
    client_message: &str,
    certificate_sha256: &str,
) -> Result<String, String> {
    let (server, server_message) = server_start(code, client_id, device_id)?;
    let material = server_finish(server, client_message)?;
    let binding = tls_binding(&material.access_token, certificate_sha256)?;
    Ok(format!(
        "OK|{}|{}|{}|{}|{}",
        server_message,
        material.server_proof,
        material.client_proof,
        material.access_token,
        binding
    ))
}

fn sanitize_error(error: &str) -> String {
    error.replace('|', "/").replace(['\r', '\n'], " ")
}

#[cfg(test)]
mod tests {
    use super::*;
    use androiddesktop_pairing_core::{client_finish, client_start};

    #[test]
    fn server_exchange_matches_client_material_and_tls_binding() {
        let client_id = "client-abcdefghijklmnop";
        let device_id = "device-abcdefghijklmnop";
        let certificate = "ab".repeat(32);
        let (client, client_message) = client_start("482913", client_id, device_id).unwrap();
        let response = server_exchange(
            "482913",
            client_id,
            device_id,
            &client_message,
            &certificate,
        )
        .unwrap();
        let fields = response.split('|').collect::<Vec<_>>();
        assert_eq!(fields.len(), 6);
        assert_eq!(fields[0], "OK");

        let client_material = client_finish(client, fields[1]).unwrap();
        assert!(verify_proof(&client_material.server_proof, fields[2]));
        assert_eq!(client_material.client_proof, fields[3]);
        assert_eq!(client_material.access_token, fields[4]);
        assert_eq!(
            tls_binding(&client_material.access_token, &certificate).unwrap(),
            fields[5]
        );
    }

    #[test]
    fn pairing_guard_jni_encoding_distinguishes_new_and_existing_lock() {
        assert_eq!(
            encode_pairing_guard_decision(PairingGuardDecision::Allowed),
            0
        );
        assert_eq!(
            encode_pairing_guard_decision(PairingGuardDecision::Rejected),
            0
        );
        assert_eq!(
            encode_pairing_guard_decision(PairingGuardDecision::Locked {
                retry_after_ms: 42_000,
                newly_locked: false,
            }),
            42_000
        );
        assert_eq!(
            encode_pairing_guard_decision(PairingGuardDecision::Locked {
                retry_after_ms: 60_000,
                newly_locked: true,
            }),
            -60_000
        );
    }

    #[test]
    fn proof_verification_rejects_invalid_or_different_values() {
        let token = "A".repeat(43);
        assert!(verify_proof(&token, &token));
        assert!(!verify_proof(&token, &"B".repeat(43)));
        assert!(!verify_proof("not-base64!", "not-base64!"));
    }

    #[test]
    fn error_payload_never_breaks_pipe_framing() {
        assert_eq!(sanitize_error("a|b\nc"), "a/b c");
    }
}
