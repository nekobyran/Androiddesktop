use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use base64::Engine as _;
use hmac::{Hmac, Mac};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use spake2::{Ed25519Group, Identity, Password, Spake2};
use std::collections::HashSet;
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

fn validate_urlsafe_field(
    value: &str,
    min_len: usize,
    max_len: usize,
    label: &str,
) -> Result<(), String> {
    if !(min_len..=max_len).contains(&value.len()) {
        return Err(format!("{label} length is invalid"));
    }
    if !value
        .bytes()
        .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'-' | b'_'))
    {
        return Err(format!("{label} contains invalid characters"));
    }
    Ok(())
}

pub fn validate_remote_client_id(value: &str) -> Result<(), String> {
    validate_urlsafe_field(value, 16, 80, "remote client id")
}

pub fn validate_remote_device_id(value: &str) -> Result<(), String> {
    validate_urlsafe_field(value, 20, 64, "remote device id")
}

pub fn validate_remote_access_token(value: &str) -> Result<(), String> {
    validate_urlsafe_field(value, 40, 64, "remote access token")
}

pub fn validate_remote_token_hash(value: &str) -> Result<(), String> {
    if value.len() == 64
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        Ok(())
    } else {
        Err("remote token hash must be 64 lowercase hexadecimal characters".to_owned())
    }
}

pub fn validate_spake2_message(value: &str) -> Result<(), String> {
    decode_message(value).map(|_| ())
}

pub fn remote_access_token_sha256(value: &str) -> Result<String, String> {
    validate_remote_access_token(value)?;
    let digest = Sha256::digest(value.as_bytes());
    Ok(digest.iter().map(|byte| format!("{byte:02x}")).collect())
}

pub fn remote_access_token_matches(stored_hash: &str, access_token: &str) -> bool {
    if validate_remote_token_hash(stored_hash).is_err() {
        return false;
    }
    let Ok(computed) = remote_access_token_sha256(access_token) else {
        return false;
    };
    stored_hash.as_bytes().ct_eq(computed.as_bytes()).into()
}

const REMOTE_PAIRING_STORE_SCHEMA: u32 = 1;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
struct RemotePairingState {
    schema: u32,
    clients: Vec<RemotePairingRecord>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
struct RemotePairingRecord {
    #[serde(rename = "clientId")]
    client_id: String,
    #[serde(rename = "tokenSha256")]
    token_sha256: String,
}

impl RemotePairingState {
    fn empty() -> Self {
        Self {
            schema: REMOTE_PAIRING_STORE_SCHEMA,
            clients: Vec::new(),
        }
    }

    fn parse(json: &str) -> Result<Self, String> {
        let state: Self = serde_json::from_str(json)
            .map_err(|error| format!("invalid remote pairing store JSON: {error}"))?;
        if state.schema != REMOTE_PAIRING_STORE_SCHEMA {
            return Err(format!(
                "unsupported remote pairing schema={}",
                state.schema
            ));
        }
        let mut ids = HashSet::with_capacity(state.clients.len());
        for record in &state.clients {
            validate_remote_client_id(&record.client_id)?;
            validate_remote_token_hash(&record.token_sha256)?;
            if !ids.insert(record.client_id.as_str()) {
                return Err(format!(
                    "duplicate remote pairing client id: {}",
                    record.client_id
                ));
            }
        }
        Ok(state)
    }

    fn encode(&self) -> Result<String, String> {
        serde_json::to_string(self)
            .map_err(|error| format!("remote pairing store encode failed: {error}"))
    }
}

pub fn remote_pairing_state_empty() -> String {
    RemotePairingState::empty()
        .encode()
        .expect("empty remote pairing state is serializable")
}

pub fn remote_pairing_state_normalize(json: &str) -> Result<String, String> {
    RemotePairingState::parse(json)?.encode()
}

pub fn remote_pairing_state_pair(
    json: &str,
    client_id: &str,
    access_token: &str,
) -> Result<String, String> {
    validate_remote_client_id(client_id)?;
    let token_sha256 = remote_access_token_sha256(access_token)?;
    let mut state = RemotePairingState::parse(json)?;
    if let Some(record) = state
        .clients
        .iter_mut()
        .find(|record| record.client_id == client_id)
    {
        record.token_sha256 = token_sha256;
    } else {
        state.clients.push(RemotePairingRecord {
            client_id: client_id.to_owned(),
            token_sha256,
        });
    }
    state.encode()
}

pub fn remote_pairing_state_authenticate(
    json: &str,
    access_token: &str,
) -> Result<Option<String>, String> {
    if validate_remote_access_token(access_token).is_err() {
        return Ok(None);
    }
    let state = RemotePairingState::parse(json)?;
    Ok(state
        .clients
        .iter()
        .find(|record| remote_access_token_matches(&record.token_sha256, access_token))
        .map(|record| record.client_id.clone()))
}

pub fn remote_pairing_state_count(json: &str) -> Result<usize, String> {
    Ok(RemotePairingState::parse(json)?.clients.len())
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
    fn remote_pairing_store_rules_are_rust_owned() {
        let token = URL_SAFE_NO_PAD.encode([9u8; 32]);
        assert!(validate_remote_client_id("client-abcdefghijkl").is_ok());
        assert!(validate_remote_client_id("short").is_err());
        assert!(validate_remote_device_id("device-abcdefghijklmnop").is_ok());
        assert!(validate_remote_access_token(&token).is_ok());
        let hash = remote_access_token_sha256(&token).unwrap();
        assert!(validate_remote_token_hash(&hash).is_ok());
        assert!(remote_access_token_matches(&hash, &token));
        assert!(!remote_access_token_matches(&hash, "invalid"));

        let (_, message) = client_start(
            "482913",
            "client-abcdefghijklmnop",
            "device-abcdefghijklmnop",
        )
        .unwrap();
        assert!(validate_spake2_message(&message).is_ok());
        assert!(validate_spake2_message("invalid").is_err());
    }

    #[test]
    fn remote_pairing_json_state_is_rust_owned() {
        let first_token = URL_SAFE_NO_PAD.encode([9u8; 32]);
        let replacement_token = URL_SAFE_NO_PAD.encode([8u8; 32]);
        let empty = remote_pairing_state_empty();
        assert_eq!(remote_pairing_state_count(&empty).unwrap(), 0);

        let paired =
            remote_pairing_state_pair(&empty, "client-abcdefghijkl", &first_token).unwrap();
        assert_eq!(remote_pairing_state_count(&paired).unwrap(), 1);
        assert_eq!(
            remote_pairing_state_authenticate(&paired, &first_token).unwrap(),
            Some("client-abcdefghijkl".to_string()),
        );

        let replaced =
            remote_pairing_state_pair(&paired, "client-abcdefghijkl", &replacement_token).unwrap();
        assert_eq!(remote_pairing_state_count(&replaced).unwrap(), 1);
        assert_eq!(
            remote_pairing_state_authenticate(&replaced, &first_token).unwrap(),
            None
        );
        assert_eq!(
            remote_pairing_state_authenticate(&replaced, &replacement_token).unwrap(),
            Some("client-abcdefghijkl".to_string()),
        );
        assert_eq!(remote_pairing_state_normalize(&replaced).unwrap(), replaced);

        let duplicate = format!(
            "{{\"schema\":1,\"clients\":[{{\"clientId\":\"client-abcdefghijkl\",\"tokenSha256\":\"{}\"}},{{\"clientId\":\"client-abcdefghijkl\",\"tokenSha256\":\"{}\"}}]}}",
            remote_access_token_sha256(&first_token).unwrap(),
            remote_access_token_sha256(&replacement_token).unwrap(),
        );
        assert!(remote_pairing_state_normalize(&duplicate).is_err());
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
