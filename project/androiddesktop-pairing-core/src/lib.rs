use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use base64::Engine as _;
use hmac::{Hmac, Mac};
use sha2::Sha256;
use spake2::{Ed25519Group, Identity, Password, Spake2};
use subtle::ConstantTimeEq;

type HmacSha256 = Hmac<Sha256>;

const PROTOCOL_CONTEXT: &[u8] = b"Androiddesktop remote pairing SPAKE2 v1";
const MAX_ID_BYTES: usize = 128;
const MAX_PAIR_FAILURES: u32 = 5;
const PAIR_LOCK_MS: u64 = 60_000;

pub struct ClientHandshake {
    inner: Spake2<Ed25519Group>,
    client_id: String,
    device_id: String,
}

pub struct ServerHandshake {
    inner: Spake2<Ed25519Group>,
    client_id: String,
    device_id: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PairingMaterial {
    pub access_token: String,
    pub client_proof: String,
    pub server_proof: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PairingGuardDecision {
    Allowed,
    Rejected,
    Locked {
        retry_after_ms: u64,
        newly_locked: bool,
    },
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct PairingGuard {
    failure_count: u32,
    locked_until_ms: u64,
}

impl PairingGuard {
    pub fn begin_attempt(&mut self, now_ms: u64) -> PairingGuardDecision {
        if now_ms < self.locked_until_ms {
            return PairingGuardDecision::Locked {
                retry_after_ms: self.locked_until_ms - now_ms,
                newly_locked: false,
            };
        }
        if self.locked_until_ms != 0 {
            self.locked_until_ms = 0;
        }
        self.failure_count = self.failure_count.saturating_add(1);
        if self.failure_count > MAX_PAIR_FAILURES {
            self.lock(now_ms)
        } else {
            PairingGuardDecision::Allowed
        }
    }

    pub fn register_failure(&mut self, now_ms: u64) -> PairingGuardDecision {
        if now_ms < self.locked_until_ms {
            return PairingGuardDecision::Locked {
                retry_after_ms: self.locked_until_ms - now_ms,
                newly_locked: false,
            };
        }
        if self.locked_until_ms != 0 {
            self.locked_until_ms = 0;
        }
        if self.failure_count < MAX_PAIR_FAILURES {
            PairingGuardDecision::Rejected
        } else {
            self.lock(now_ms)
        }
    }

    /// Clears failure/lock state after a successful permanent pairing.
    ///
    /// The returned flag owns the policy decision for whether the Android lifecycle
    /// layer should generate a fresh six-digit pairing code. Kotlin performs the
    /// SecureRandom operation, but it does not decide when rotation is required.
    pub fn register_success(&mut self) -> bool {
        self.failure_count = 0;
        self.locked_until_ms = 0;
        true
    }

    fn lock(&mut self, now_ms: u64) -> PairingGuardDecision {
        self.failure_count = 0;
        self.locked_until_ms = now_ms.saturating_add(PAIR_LOCK_MS);
        PairingGuardDecision::Locked {
            retry_after_ms: PAIR_LOCK_MS,
            newly_locked: true,
        }
    }
}

pub fn validate_pairing_code(code: &str) -> Result<(), String> {
    if code.len() != 6 || !code.bytes().all(|value| value.is_ascii_digit()) {
        return Err("pairing code must contain exactly 6 digits".to_owned());
    }
    Ok(())
}

pub fn validate_identity(value: &str, name: &str) -> Result<(), String> {
    if value.is_empty() || value.len() > MAX_ID_BYTES {
        return Err(format!("{name} length is invalid"));
    }
    if !value
        .bytes()
        .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'-' | b'_' | b'.'))
    {
        return Err(format!("{name} contains invalid characters"));
    }
    Ok(())
}

pub fn client_start(
    code: &str,
    client_id: &str,
    device_id: &str,
) -> Result<(ClientHandshake, String), String> {
    validate_inputs(code, client_id, device_id)?;
    let (inner, outbound) = Spake2::<Ed25519Group>::start_a(
        &Password::new(code.as_bytes()),
        &Identity::new(&client_identity(client_id)),
        &Identity::new(&server_identity(device_id)),
    );
    Ok((
        ClientHandshake {
            inner,
            client_id: client_id.to_owned(),
            device_id: device_id.to_owned(),
        },
        encode_message(&outbound),
    ))
}

pub fn server_start(
    code: &str,
    client_id: &str,
    device_id: &str,
) -> Result<(ServerHandshake, String), String> {
    validate_inputs(code, client_id, device_id)?;
    let (inner, outbound) = Spake2::<Ed25519Group>::start_b(
        &Password::new(code.as_bytes()),
        &Identity::new(&client_identity(client_id)),
        &Identity::new(&server_identity(device_id)),
    );
    Ok((
        ServerHandshake {
            inner,
            client_id: client_id.to_owned(),
            device_id: device_id.to_owned(),
        },
        encode_message(&outbound),
    ))
}

pub fn client_finish(
    state: ClientHandshake,
    server_message: &str,
) -> Result<PairingMaterial, String> {
    finish(
        state.inner,
        &state.client_id,
        &state.device_id,
        server_message,
    )
}

pub fn server_finish(
    state: ServerHandshake,
    client_message: &str,
) -> Result<PairingMaterial, String> {
    finish(
        state.inner,
        &state.client_id,
        &state.device_id,
        client_message,
    )
}

pub fn tls_binding(access_token: &str, certificate_sha256: &str) -> Result<String, String> {
    let token = URL_SAFE_NO_PAD
        .decode(access_token)
        .map_err(|error| format!("invalid access token encoding: {error}"))?;
    if token.len() != 32 {
        return Err(format!("invalid access token length={}", token.len()));
    }
    if certificate_sha256.len() != 64
        || !certificate_sha256
            .bytes()
            .all(|byte| byte.is_ascii_hexdigit() && !byte.is_ascii_uppercase())
    {
        return Err("certificate SHA-256 must be 64 lowercase hexadecimal characters".to_owned());
    }
    let mut mac = HmacSha256::new_from_slice(&token).expect("HMAC accepts arbitrary key length");
    mac.update(b"Androiddesktop remote TLS certificate binding v1\0");
    mac.update(certificate_sha256.as_bytes());
    Ok(URL_SAFE_NO_PAD.encode(mac.finalize().into_bytes()))
}

pub fn verify_proof(expected: &str, actual: &str) -> bool {
    let Ok(expected) = URL_SAFE_NO_PAD.decode(expected) else {
        return false;
    };
    let Ok(actual) = URL_SAFE_NO_PAD.decode(actual) else {
        return false;
    };
    expected.len() == actual.len() && expected.ct_eq(&actual).into()
}

fn finish(
    state: Spake2<Ed25519Group>,
    client_id: &str,
    device_id: &str,
    peer_message: &str,
) -> Result<PairingMaterial, String> {
    let peer = decode_message(peer_message)?;
    let shared = state
        .finish(&peer)
        .map_err(|error| format!("SPAKE2 finish failed: {error:?}"))?;
    let context = proof_context(client_id, device_id);
    Ok(PairingMaterial {
        access_token: derive(&shared, b"permanent-access-token", &context),
        client_proof: derive(&shared, b"client-key-confirmation", &context),
        server_proof: derive(&shared, b"server-key-confirmation", &context),
    })
}

fn validate_inputs(code: &str, client_id: &str, device_id: &str) -> Result<(), String> {
    validate_pairing_code(code)?;
    validate_identity(client_id, "client id")?;
    validate_identity(device_id, "device id")?;
    Ok(())
}

fn client_identity(client_id: &str) -> Vec<u8> {
    let mut output = PROTOCOL_CONTEXT.to_vec();
    output.extend_from_slice(b"|client|");
    output.extend_from_slice(client_id.as_bytes());
    output
}

fn server_identity(device_id: &str) -> Vec<u8> {
    let mut output = PROTOCOL_CONTEXT.to_vec();
    output.extend_from_slice(b"|device|");
    output.extend_from_slice(device_id.as_bytes());
    output
}

fn proof_context(client_id: &str, device_id: &str) -> Vec<u8> {
    let mut output = PROTOCOL_CONTEXT.to_vec();
    output.extend_from_slice(b"|client=");
    output.extend_from_slice(client_id.as_bytes());
    output.extend_from_slice(b"|device=");
    output.extend_from_slice(device_id.as_bytes());
    output
}

fn derive(shared: &[u8], label: &[u8], context: &[u8]) -> String {
    let mut mac = HmacSha256::new_from_slice(shared).expect("HMAC accepts arbitrary key length");
    mac.update(label);
    mac.update(&[0]);
    mac.update(context);
    URL_SAFE_NO_PAD.encode(mac.finalize().into_bytes())
}

fn encode_message(message: &[u8]) -> String {
    URL_SAFE_NO_PAD.encode(message)
}

fn decode_message(message: &str) -> Result<Vec<u8>, String> {
    let decoded = URL_SAFE_NO_PAD
        .decode(message)
        .map_err(|error| format!("invalid SPAKE2 message encoding: {error}"))?;
    if decoded.len() != 33 {
        return Err(format!("invalid SPAKE2 message length={}", decoded.len()));
    }
    Ok(decoded)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn matching_code_derives_identical_material() {
        let (client, client_message) = client_start(
            "482913",
            "client-abcdefghijklmnop",
            "device-abcdefghijklmnop",
        )
        .unwrap();
        let (server, server_message) = server_start(
            "482913",
            "client-abcdefghijklmnop",
            "device-abcdefghijklmnop",
        )
        .unwrap();

        let client_material = client_finish(client, &server_message).unwrap();
        let server_material = server_finish(server, &client_message).unwrap();
        assert_eq!(client_material, server_material);
        assert!(verify_proof(
            &server_material.client_proof,
            &client_material.client_proof
        ));
    }

    #[test]
    fn wrong_code_never_confirms() {
        let (client, client_message) = client_start(
            "111111",
            "client-abcdefghijklmnop",
            "device-abcdefghijklmnop",
        )
        .unwrap();
        let (server, server_message) = server_start(
            "222222",
            "client-abcdefghijklmnop",
            "device-abcdefghijklmnop",
        )
        .unwrap();

        let client_material = client_finish(client, &server_message).unwrap();
        let server_material = server_finish(server, &client_message).unwrap();
        assert_ne!(client_material.access_token, server_material.access_token);
        assert!(!verify_proof(
            &server_material.client_proof,
            &client_material.client_proof
        ));
    }

    #[test]
    fn tls_binding_is_stable_and_fingerprint_bound() {
        let token = URL_SAFE_NO_PAD.encode([7u8; 32]);
        let first = tls_binding(&token, &"ab".repeat(32)).unwrap();
        let same = tls_binding(&token, &"ab".repeat(32)).unwrap();
        let other = tls_binding(&token, &"cd".repeat(32)).unwrap();
        assert_eq!(first, same);
        assert_ne!(first, other);
    }

    #[test]
    fn code_is_exactly_six_digits() {
        for invalid in ["", "12345", "1234567", "12a456", "１２３４５６"] {
            assert!(validate_pairing_code(invalid).is_err(), "{invalid:?}");
        }
        assert!(validate_pairing_code("000000").is_ok());
        assert!(validate_pairing_code("999999").is_ok());
    }

    #[test]
    fn pairing_guard_locks_on_fifth_failed_attempt() {
        let mut guard = PairingGuard::default();
        for attempt in 0..4 {
            assert_eq!(
                guard.begin_attempt(attempt * 1_000),
                PairingGuardDecision::Allowed
            );
            assert_eq!(
                guard.register_failure(attempt * 1_000 + 10),
                PairingGuardDecision::Rejected
            );
        }
        assert_eq!(guard.begin_attempt(4_000), PairingGuardDecision::Allowed);
        assert_eq!(
            guard.register_failure(4_010),
            PairingGuardDecision::Locked {
                retry_after_ms: PAIR_LOCK_MS,
                newly_locked: true,
            }
        );
        assert_eq!(
            guard.begin_attempt(4_510),
            PairingGuardDecision::Locked {
                retry_after_ms: PAIR_LOCK_MS - 500,
                newly_locked: false,
            }
        );
    }

    #[test]
    fn pairing_guard_success_clears_failures_and_lock() {
        let mut guard = PairingGuard::default();
        for attempt in 0..5 {
            assert_eq!(
                guard.begin_attempt(attempt * 1_000),
                PairingGuardDecision::Allowed
            );
            let decision = guard.register_failure(attempt * 1_000 + 10);
            if attempt < 4 {
                assert_eq!(decision, PairingGuardDecision::Rejected);
            }
        }
        assert!(guard.register_success());
        assert_eq!(guard.begin_attempt(5_000), PairingGuardDecision::Allowed);
        assert_eq!(
            guard.register_failure(5_010),
            PairingGuardDecision::Rejected
        );
    }

    #[test]
    fn pairing_guard_stale_attempt_cannot_rotate_code_twice() {
        let mut guard = PairingGuard::default();
        for attempt in 0..4 {
            assert_eq!(
                guard.begin_attempt(attempt * 1_000),
                PairingGuardDecision::Allowed
            );
            assert_eq!(
                guard.register_failure(attempt * 1_000 + 10),
                PairingGuardDecision::Rejected
            );
        }
        assert_eq!(guard.begin_attempt(4_000), PairingGuardDecision::Allowed);
        assert!(matches!(
            guard.register_failure(4_010),
            PairingGuardDecision::Locked {
                newly_locked: true,
                ..
            }
        ));
        assert!(matches!(
            guard.register_failure(4_020),
            PairingGuardDecision::Locked {
                newly_locked: false,
                ..
            }
        ));
    }

    #[test]
    fn pairing_guard_unlocks_after_retry_window() {
        let mut guard = PairingGuard::default();
        for attempt in 0..5 {
            assert_eq!(
                guard.begin_attempt(attempt * 1_000),
                PairingGuardDecision::Allowed
            );
            let decision = guard.register_failure(attempt * 1_000 + 10);
            if attempt < 4 {
                assert_eq!(decision, PairingGuardDecision::Rejected);
            } else {
                assert!(matches!(
                    decision,
                    PairingGuardDecision::Locked {
                        retry_after_ms: PAIR_LOCK_MS,
                        newly_locked: true,
                    }
                ));
            }
        }
        assert_eq!(
            guard.begin_attempt(4_010 + PAIR_LOCK_MS - 1),
            PairingGuardDecision::Locked {
                retry_after_ms: 1,
                newly_locked: false,
            }
        );
        assert_eq!(
            guard.begin_attempt(4_010 + PAIR_LOCK_MS),
            PairingGuardDecision::Allowed
        );
        assert_eq!(
            guard.register_failure(4_011 + PAIR_LOCK_MS),
            PairingGuardDecision::Rejected
        );
    }

    #[test]
    fn pairing_guard_abandoned_starts_lock_the_sixth_attempt() {
        let mut guard = PairingGuard::default();
        for attempt in 0..MAX_PAIR_FAILURES {
            assert_eq!(
                guard.begin_attempt(attempt as u64 * 1_000),
                PairingGuardDecision::Allowed
            );
        }
        assert_eq!(
            guard.begin_attempt(MAX_PAIR_FAILURES as u64 * 1_000),
            PairingGuardDecision::Locked {
                retry_after_ms: PAIR_LOCK_MS,
                newly_locked: true,
            }
        );
    }
}
