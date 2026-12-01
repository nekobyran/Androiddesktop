use androiddesktop_pairing_core::{
    remote_access_token_matches, remote_access_token_sha256, remote_pairing_state_authenticate,
    remote_pairing_state_count, remote_pairing_state_empty, remote_pairing_state_normalize,
    remote_pairing_state_pair, server_finish, server_start, tls_binding, validate_remote_access_token,
    validate_remote_client_id, validate_remote_device_id, validate_remote_token_hash,
    validate_spake2_message, verify_proof,
};
use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jint, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

fn validation_result(
    env: &mut JNIEnv,
    value: JString,
    label: &str,
    validator: fn(&str) -> Result<(), String>,
) -> jboolean {
    match read_string(env, &value, label) {
        Ok(value) => {
            if validator(&value).is_ok() {
                JNI_TRUE
            } else {
                JNI_FALSE
            }
        }
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalStateException", error);
            JNI_FALSE
        }
    }
}

fn string_result(env: &mut JNIEnv, result: Result<String, String>, label: &str) -> jstring {
    match result {
        Ok(value) => match env.new_string(value) {
            Ok(value) => value.into_raw(),
            Err(error) => {
                let _ = env.throw_new(
                    "java/lang/IllegalStateException",
                    format!("{label} allocation failed: {error}"),
                );
                std::ptr::null_mut()
            }
        },
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}


#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_RemotePairingNative_validClientId(
    mut env: JNIEnv,
    _class: JClass,
    value: JString,
) -> jboolean {
    validation_result(
        &mut env,
        value,
        "remote client id",
        validate_remote_client_id,
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_RemotePairingNative_validDeviceId(
    mut env: JNIEnv,
    _class: JClass,
    value: JString,
) -> jboolean {
    validation_result(
        &mut env,
        value,
        "remote device id",
        validate_remote_device_id,
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_RemotePairingNative_validAccessToken(
    mut env: JNIEnv,
    _class: JClass,
    value: JString,
) -> jboolean {
    validation_result(
        &mut env,
        value,
        "remote access token",
        validate_remote_access_token,
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_RemotePairingNative_validTokenHash(
    mut env: JNIEnv,
    _class: JClass,
    value: JString,
) -> jboolean {
    validation_result(
        &mut env,
        value,
        "remote token hash",
        validate_remote_token_hash,
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_RemotePairingNative_validMessage(
    mut env: JNIEnv,
    _class: JClass,
    value: JString,
) -> jboolean {
    validation_result(&mut env, value, "SPAKE2 message", validate_spake2_message)
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_RemotePairingNative_tokenHash(
    mut env: JNIEnv,
    _class: JClass,
    access_token: JString,
) -> jstring {
    let result = read_string(&mut env, &access_token, "remote access token")
        .and_then(|value| remote_access_token_sha256(&value));
    match result {
        Ok(value) => match env.new_string(value) {
            Ok(value) => value.into_raw(),
            Err(error) => {
                let _ = env.throw_new(
                    "java/lang/IllegalStateException",
                    format!("remote token hash allocation failed: {error}"),
                );
                std::ptr::null_mut()
            }
        },
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_RemotePairingNative_accessTokenMatches(
    mut env: JNIEnv,
    _class: JClass,
    stored_hash: JString,
    access_token: JString,
) -> jboolean {
    let stored_hash = match read_string(&mut env, &stored_hash, "remote token hash") {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalStateException", error);
            return JNI_FALSE;
        }
    };
    let access_token = match read_string(&mut env, &access_token, "remote access token") {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalStateException", error);
            return JNI_FALSE;
        }
    };
    if remote_access_token_matches(&stored_hash, &access_token) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_RemotePairingNative_pairingStateEmpty(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    string_result(
        &mut env,
        Ok(remote_pairing_state_empty()),
        "remote pairing state",
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_RemotePairingNative_pairingStateNormalize(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jstring {
    let result = read_string(&mut env, &state_json, "remote pairing state")
        .and_then(|state| remote_pairing_state_normalize(&state));
    string_result(&mut env, result, "remote pairing state")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_RemotePairingNative_pairingStatePair(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
    client_id: JString,
    access_token: JString,
) -> jstring {
    let result = read_string(&mut env, &state_json, "remote pairing state").and_then(|state| {
        let client_id = read_string(&mut env, &client_id, "remote client id")?;
        let access_token = read_string(&mut env, &access_token, "remote access token")?;
        remote_pairing_state_pair(&state, &client_id, &access_token)
    });
    string_result(&mut env, result, "remote pairing state")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_RemotePairingNative_pairingStateAuthenticate(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
    access_token: JString,
) -> jstring {
    let result = read_string(&mut env, &state_json, "remote pairing state").and_then(|state| {
        let access_token = read_string(&mut env, &access_token, "remote access token")?;
        remote_pairing_state_authenticate(&state, &access_token)
            .map(|client_id| client_id.unwrap_or_default())
    });
    string_result(&mut env, result, "remote pairing authentication")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_RemotePairingNative_pairingStateCount(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jint {
    let result = read_string(&mut env, &state_json, "remote pairing state")
        .and_then(|state| remote_pairing_state_count(&state).map(|count| count as jint));
    match result {
        Ok(count) => count,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_RemotePairingNative_verifyProof(
    mut env: JNIEnv,
    _class: JClass,
    expected: JString,
    actual: JString,
) -> jboolean {
    let expected = match read_string(&mut env, &expected, "expected pairing proof") {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalStateException", error);
            return JNI_FALSE;
        }
    };
    let actual = match read_string(&mut env, &actual, "supplied pairing proof") {
        Ok(value) => value,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalStateException", error);
            return JNI_FALSE;
        }
    };
    if verify_proof(&expected, &actual) {
        JNI_TRUE
    } else {
        JNI_FALSE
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
    use androiddesktop_pairing_core::{client_finish, client_start, verify_proof};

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
    fn error_payload_never_breaks_pipe_framing() {
        assert_eq!(sanitize_error("a|b\nc"), "a/b c");
    }
}
