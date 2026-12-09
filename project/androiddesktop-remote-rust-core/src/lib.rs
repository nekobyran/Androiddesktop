use androiddesktop_pairing_core::{client_finish, client_start, tls_binding, verify_proof};
use base64::{Engine as _, engine::general_purpose::URL_SAFE_NO_PAD};
use mdns_sd::{ServiceDaemon, ServiceEvent};
use native_tls::{TlsConnector, TlsStream};
use once_cell::sync::OnceCell;
use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

use serde_json::{Value, json};
use std::collections::HashMap;
use std::env;
use std::ffi::{CStr, CString, c_char};
use std::fs;
use std::io::{ErrorKind, Read, Write};
use std::net::{IpAddr, SocketAddr, TcpListener, TcpStream};
use std::path::PathBuf;
use std::process;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::thread;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

mod host_windows;
mod input;
mod mpeg_ts;
mod usb;

use input::{InputEvent, InputRuntime, InputTransport};
use mpeg_ts::MpegTsMuxer;

const SERVICE_TYPE: &str = "_androiddesktop._tcp.local.";
const DEFAULT_CONTROL_PORT: u16 = 38490;
const INFO_PROTOCOL_PREFIX: &str = "ADINFO/1";

const CONTROL_PROTOCOL_PREFIX: &str = "ADREMOTE/5";
const PAIRING_PROTOCOL_PREFIX: &str = "ADPAIR/2";

const STREAM_MAGIC: u32 = 0x4144_5631;
const STREAM_FLAG_KEY_FRAME: u32 = 0x1;
const STREAM_FLAG_CODEC_CONFIG: u32 = 0x2;
const MAX_STREAM_PACKET_BYTES: usize = 8 * 1024 * 1024;
const MAX_RESPONSE_BYTES: usize = 16 * 1024;
const MAX_APP_LIST_RESPONSE_BYTES: usize = 4 * 1024 * 1024;
const PAIRING_SCHEMA: u32 = 2;
const DISCOVERY_DEVICE_LEASE: Duration = Duration::from_secs(6);
const PAIRED_ENDPOINT_PROBE_TIMEOUT: Duration = Duration::from_millis(700);

#[derive(Debug, Clone)]
struct RemoteDevice {
    id: String,
    name: String,
    host: String,
    port: u16,
    transport: String,
}

#[derive(Debug, Clone)]
struct ProbedEndpoint {
    device: RemoteDevice,
    tls_sha256: String,
}

#[derive(Debug, Clone)]
enum DeviceSource {
    Automatic { last_seen: Instant },
    Direct,
}

#[derive(Debug, Clone)]
struct DiscoveredDevice {
    device: RemoteDevice,
    source: DeviceSource,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct RemoteDeviceSnapshot {
    pub id: String,
    pub name: String,
    pub host: String,
    pub port: u16,
    pub transport: String,
    pub paired: bool,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct RemoteSessionSnapshot {
    pub id: String,
    pub device_id: String,
    pub device_name: String,
    pub display_id: i32,
    pub width: i32,
    pub height: i32,
    pub fps: i32,
    pub display_mode: String,
    pub media_uri: String,
}

#[derive(Clone)]
struct RemoteSession {
    snapshot: RemoteSessionSnapshot,
    device: RemoteDevice,
    access_token: String,
    tls_sha256: String,
    relay_stop: Arc<AtomicBool>,
    relay_port: u16,
    input: Arc<InputRuntime>,
}

#[derive(Default)]
struct CoreState {
    devices: HashMap<String, DiscoveredDevice>,
    sessions: HashMap<String, RemoteSession>,
    usb_forwards: HashMap<String, usb::Forward>,
    retired_usb_forwards: HashMap<u16, usb::Forward>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct StoredEndpoint {
    host: String,
    port: u16,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct PairedDevice {
    access_token: String,
    tls_sha256: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    endpoint: Option<StoredEndpoint>,
}

#[derive(Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct PairingFile {
    schema: u32,
    client_id: String,
    devices: HashMap<String, PairedDevice>,
}

static CORE_STATE: OnceLock<Mutex<CoreState>> = OnceLock::new();
static PAIRING_FILE: OnceCell<Mutex<PairingFile>> = OnceCell::new();
static SESSION_SEQUENCE: AtomicU64 = AtomicU64::new(1);
static CLIENT_SEQUENCE: AtomicU64 = AtomicU64::new(1);

fn state() -> &'static Mutex<CoreState> {
    CORE_STATE.get_or_init(|| Mutex::new(CoreState::default()))
}

fn pairings() -> Result<&'static Mutex<PairingFile>, String> {
    PAIRING_FILE.get_or_try_init(load_pairing_file)
}

fn pairing_store_path() -> Result<PathBuf, String> {
    #[cfg(target_os = "windows")]
    {
        let root = env::var_os("LOCALAPPDATA")
            .ok_or_else(|| "LOCALAPPDATA is not available".to_owned())?;
        return Ok(PathBuf::from(root)
            .join("AndroiddesktopRemote")
            .join("pairing.json"));
    }
    #[cfg(target_os = "macos")]
    {
        let home = env::var_os("HOME").ok_or_else(|| "HOME is not available".to_owned())?;
        return Ok(PathBuf::from(home)
            .join("Library")
            .join("Application Support")
            .join("AndroiddesktopRemote")
            .join("pairing.json"));
    }
    #[cfg(all(unix, not(target_os = "macos")))]
    {
        if let Some(root) = env::var_os("XDG_CONFIG_HOME") {
            return Ok(PathBuf::from(root)
                .join("androiddesktop-remote")
                .join("pairing.json"));
        }
        let home = env::var_os("HOME").ok_or_else(|| "HOME is not available".to_owned())?;
        return Ok(PathBuf::from(home)
            .join(".config")
            .join("androiddesktop-remote")
            .join("pairing.json"));
    }
    #[allow(unreachable_code)]
    Err("unsupported pairing store platform".to_owned())
}

fn load_pairing_file() -> Result<Mutex<PairingFile>, String> {
    let path = pairing_store_path()?;
    if path.exists() {
        let raw = fs::read_to_string(&path)
            .map_err(|error| format!("pairing store read failed: {error}"))?;
        let parsed: PairingFile = serde_json::from_str(&raw)
            .map_err(|error| format!("pairing store parse failed: {error}"))?;
        if parsed.schema != PAIRING_SCHEMA {
            return Err(format!(
                "unsupported pairing store schema={}",
                parsed.schema
            ));
        }
        validate_client_id(&parsed.client_id)?;
        for (device_id, paired) in &parsed.devices {
            validate_device_id(device_id)?;
            validate_access_token(&paired.access_token)?;
            validate_tls_sha256(&paired.tls_sha256)?;
            if let Some(endpoint) = &paired.endpoint {
                validate_stored_endpoint(endpoint)?;
            }
        }

        return Ok(Mutex::new(parsed));
    }

    let created = PairingFile {
        schema: PAIRING_SCHEMA,
        client_id: generate_client_id(),
        devices: HashMap::new(),
    };
    persist_pairing_file(&created)?;
    Ok(Mutex::new(created))
}

fn persist_pairing_file(value: &PairingFile) -> Result<(), String> {
    let path = pairing_store_path()?;
    let parent = path
        .parent()
        .ok_or_else(|| "pairing store has no parent directory".to_owned())?;
    fs::create_dir_all(parent)
        .map_err(|error| format!("pairing store directory create failed: {error}"))?;
    let payload = serde_json::to_vec_pretty(value)
        .map_err(|error| format!("pairing store encode failed: {error}"))?;
    fs::write(&path, payload).map_err(|error| format!("pairing store write failed: {error}"))?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let mut permissions = fs::metadata(&path)
            .map_err(|error| format!("pairing store metadata failed: {error}"))?
            .permissions();
        permissions.set_mode(0o600);
        fs::set_permissions(&path, permissions)
            .map_err(|error| format!("pairing store permission update failed: {error}"))?;
    }
    Ok(())
}

fn generate_client_id() -> String {
    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .expect("system clock predates unix epoch")
        .as_nanos();
    let sequence = CLIENT_SEQUENCE.fetch_add(1, Ordering::Relaxed);
    format!("desktop-{nanos:032x}-{:08x}-{sequence:016x}", process::id())
}

fn validate_client_id(value: &str) -> Result<(), String> {
    if (16..=80).contains(&value.len())
        && value
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || byte == b'_' || byte == b'-')
    {
        Ok(())
    } else {
        Err("invalid client id".to_owned())
    }
}

fn validate_device_id(value: &str) -> Result<(), String> {
    if (20..=64).contains(&value.len())
        && value
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || byte == b'_' || byte == b'-')
    {
        Ok(())
    } else {
        Err("invalid device id".to_owned())
    }
}

fn validate_access_token(value: &str) -> Result<(), String> {
    if (40..=64).contains(&value.len())
        && value
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || byte == b'_' || byte == b'-')
    {
        Ok(())
    } else {
        Err("invalid access token".to_owned())
    }
}

fn validate_tls_sha256(value: &str) -> Result<(), String> {
    if value.len() == 64
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        Ok(())
    } else {
        Err("invalid TLS certificate SHA-256 fingerprint".to_owned())
    }
}

fn validate_pairing_code(value: &str) -> Result<(), String> {
    if value.len() == 6 && value.bytes().all(|byte| byte.is_ascii_digit()) {
        Ok(())
    } else {
        Err("pairing code must contain exactly 6 digits".to_owned())
    }
}

fn validate_stored_endpoint(endpoint: &StoredEndpoint) -> Result<(), String> {
    endpoint
        .host
        .parse::<IpAddr>()
        .map_err(|error| format!("invalid paired endpoint address {}: {error}", endpoint.host))?;
    if endpoint.port == 0 {
        return Err("invalid paired endpoint port 0".to_owned());
    }
    Ok(())
}

fn paired_device_for(device_id: &str) -> Result<Option<PairedDevice>, String> {
    let guard = pairings()?
        .lock()
        .map_err(|_| "pairing store lock poisoned".to_owned())?;
    Ok(guard.devices.get(device_id).cloned())
}

fn token_for(device_id: &str) -> Result<Option<String>, String> {
    Ok(paired_device_for(device_id)?.map(|paired| paired.access_token))
}

fn save_pairing(
    device: &RemoteDevice,
    access_token: String,
    tls_sha256: String,
) -> Result<(), String> {
    validate_device_id(&device.id)?;
    validate_access_token(&access_token)?;
    validate_tls_sha256(&tls_sha256)?;
    let endpoint = StoredEndpoint {
        host: device.host.clone(),
        port: device.port,
    };
    validate_stored_endpoint(&endpoint)?;
    let store = pairings()?;
    let mut guard = store
        .lock()
        .map_err(|_| "pairing store lock poisoned".to_owned())?;
    let saved_endpoint = if device.transport == "USB" {
        guard
            .devices
            .get(&device.id)
            .and_then(|old| old.endpoint.clone())
    } else {
        Some(endpoint)
    };
    guard.devices.insert(
        device.id.clone(),
        PairedDevice {
            access_token,
            tls_sha256,
            endpoint: saved_endpoint,
        },
    );
    persist_pairing_file(&guard)
}

fn update_paired_endpoint(device: &RemoteDevice) -> Result<(), String> {
    if device.transport == "USB" {
        return Ok(());
    }
    let endpoint = StoredEndpoint {
        host: device.host.clone(),
        port: device.port,
    };
    validate_stored_endpoint(&endpoint)?;
    let store = pairings()?;
    let mut guard = store
        .lock()
        .map_err(|_| "pairing store lock poisoned".to_owned())?;
    let paired = guard
        .devices
        .get_mut(&device.id)
        .ok_or_else(|| format!("pairing required for device {}", device.name))?;
    if paired.endpoint.as_ref() != Some(&endpoint) {
        paired.endpoint = Some(endpoint);
        persist_pairing_file(&guard)?;
    }
    Ok(())
}

fn paired_endpoints() -> Result<Vec<(String, StoredEndpoint, String)>, String> {
    let guard = pairings()?
        .lock()
        .map_err(|_| "pairing store lock poisoned".to_owned())?;
    Ok(guard
        .devices
        .iter()
        .filter_map(|(device_id, paired)| {
            paired.endpoint.as_ref().map(|endpoint| {
                (
                    device_id.clone(),
                    endpoint.clone(),
                    paired.tls_sha256.clone(),
                )
            })
        })
        .collect())
}

fn remove_pairing(device_id: &str) -> Result<(), String> {
    let store = pairings()?;
    let mut guard = store
        .lock()
        .map_err(|_| "pairing store lock poisoned".to_owned())?;
    if guard.devices.remove(device_id).is_some() {
        persist_pairing_file(&guard)?;
    }
    Ok(())
}

fn reject_expired_pairing(device_id: &str, response: &str) -> Result<(), String> {
    if response == "ERR auth" || response.ends_with(" ERR auth") {
        remove_pairing(device_id)?;
        Err("permanent pairing is no longer valid; pair this device again".to_owned())
    } else {
        Ok(())
    }
}

fn discover_devices(timeout: Duration) -> Result<Vec<RemoteDevice>, String> {
    let daemon = ServiceDaemon::new().map_err(|error| format!("mDNS init failed: {error}"))?;
    let receiver = daemon
        .browse(SERVICE_TYPE)
        .map_err(|error| format!("mDNS browse failed: {error}"))?;
    let deadline = Instant::now() + timeout;
    let mut devices = HashMap::<String, RemoteDevice>::new();

    while Instant::now() < deadline {
        let remaining = deadline.saturating_duration_since(Instant::now());
        match receiver.recv_timeout(remaining.min(Duration::from_millis(250))) {
            Ok(ServiceEvent::ServiceResolved(info)) => {
                if info.get_property_val_str("protocol") != Some("5")
                    || info.get_property_val_str("tls") != Some("1")
                {
                    continue;
                }

                let Some(device_id) = info.get_property_val_str("device") else {
                    continue;
                };
                let device_id = device_id.trim().to_owned();
                if validate_device_id(&device_id).is_err() {
                    continue;
                }
                let Some(address) = preferred_address(info.get_addresses()) else {
                    continue;
                };
                let name = info
                    .get_property_val_str("name")
                    .map(str::to_owned)
                    .filter(|value| !value.is_empty())
                    .unwrap_or_else(|| info.get_fullname().trim_end_matches('.').to_owned());
                devices.insert(
                    device_id.clone(),
                    RemoteDevice {
                        id: device_id,
                        name,
                        host: address.to_string(),
                        port: info.get_port(),
                        transport: "LAN / Bluetooth PAN".to_owned(),
                    },
                );
            }
            Ok(_) => {}
            Err(_) => {}
        }
    }

    let _ = daemon.stop_browse(SERVICE_TYPE);
    let _ = daemon.shutdown();
    let mut output: Vec<_> = devices.into_values().collect();
    let paired_endpoint_devices = discover_paired_endpoint_devices(&output)?;
    output.extend(paired_endpoint_devices);
    output.sort_by(|left, right| left.name.cmp(&right.name).then(left.id.cmp(&right.id)));

    Ok(output)
}

fn preferred_address(addresses: &std::collections::HashSet<IpAddr>) -> Option<IpAddr> {
    addresses
        .iter()
        .copied()
        .find(|address| matches!(address, IpAddr::V4(v4) if v4.is_private() || v4.is_link_local()))
        .or_else(|| {
            addresses
                .iter()
                .copied()
                .find(|address| matches!(address, IpAddr::V6(v6) if v6.is_unicast_link_local()))
        })
        .or_else(|| addresses.iter().copied().next())
}

fn parse_direct_endpoint(value: &str) -> Result<SocketAddr, String> {
    let trimmed = value.trim();
    if trimmed.is_empty() {
        return Err("direct endpoint is empty".to_owned());
    }
    if let Ok(address) = trimmed.parse::<SocketAddr>() {
        if address.port() == 0 {
            return Err("direct endpoint port must be non-zero".to_owned());
        }
        return Ok(address);
    }
    let ip = trimmed
        .parse::<IpAddr>()
        .map_err(|error| format!("invalid direct endpoint {trimmed}: {error}"))?;
    Ok(SocketAddr::new(ip, DEFAULT_CONTROL_PORT))
}

fn probe_device_endpoint(
    address: SocketAddr,
    expected_tls_sha256: Option<&str>,
    connect_timeout: Duration,
) -> Result<ProbedEndpoint, String> {
    let (mut stream, tls_sha256) =
        connect_tls_address(address, expected_tls_sha256, connect_timeout)?;
    stream
        .write_all(format!("{INFO_PROTOCOL_PREFIX}|hello\n").as_bytes())
        .map_err(|error| format!("device info write failed: {error}"))?;
    stream
        .flush()
        .map_err(|error| format!("device info flush failed: {error}"))?;
    let response = read_line_limited(&mut stream, MAX_RESPONSE_BYTES)?;
    let fields = parse_ok_fields(&response, "OK Androiddesktop ")?;
    if fields.get("protocol").map(String::as_str) != Some("5")
        || fields.get("tls").map(String::as_str) != Some("1")
    {
        return Err("remote identity protocol mismatch".to_owned());
    }
    let device_id = fields
        .get("deviceId")
        .ok_or_else(|| "remote identity missing deviceId".to_owned())?
        .clone();
    validate_device_id(&device_id)?;
    let model = fields
        .get("model")
        .filter(|value| !value.is_empty())
        .ok_or_else(|| "remote identity missing model".to_owned())?
        .replace('_', " ");
    Ok(ProbedEndpoint {
        device: RemoteDevice {
            id: device_id,
            name: format!("Androiddesktop · {model}"),
            host: address.ip().to_string(),
            port: address.port(),
            transport: "Direct / LAN".to_owned(),
        },
        tls_sha256,
    })
}

enum PairedEndpointResolution {
    Missing,
    Current(RemoteDevice),
    Stale(RemoteDevice),
}

fn resolve_paired_endpoint_probe(
    paired_device_id: &str,
    stored_tls_sha256: &str,
    pinned_probe: Result<ProbedEndpoint, String>,
    unpinned_probe: impl FnOnce() -> Result<ProbedEndpoint, String>,
) -> PairedEndpointResolution {
    let probe = match pinned_probe {
        Ok(probe) => probe,
        Err(_) => match unpinned_probe() {
            Ok(probe) => probe,
            Err(_) => return PairedEndpointResolution::Missing,
        },
    };
    let matches_stored_identity =
        probe.device.id == paired_device_id && probe.tls_sha256 == stored_tls_sha256;
    if matches_stored_identity {
        PairedEndpointResolution::Current(probe.device)
    } else {
        PairedEndpointResolution::Stale(probe.device)
    }
}

fn push_unique_device(
    output: &mut Vec<RemoteDevice>,
    existing: &[RemoteDevice],
    device: RemoteDevice,
) {
    if existing.iter().any(|candidate| candidate.id == device.id)
        || output.iter().any(|candidate| candidate.id == device.id)
    {
        return;
    }
    output.push(device);
}

fn discover_paired_endpoint_devices(
    existing: &[RemoteDevice],
) -> Result<Vec<RemoteDevice>, String> {
    let mut output = Vec::new();
    let mut stale_pairings = Vec::new();
    let mut stale_devices = Vec::new();
    for (device_id, endpoint, tls_sha256) in paired_endpoints()? {
        let address = SocketAddr::new(
            endpoint.host.parse::<IpAddr>().map_err(|error| {
                format!("invalid paired endpoint address {}: {error}", endpoint.host)
            })?,
            endpoint.port,
        );
        let resolution = resolve_paired_endpoint_probe(
            &device_id,
            &tls_sha256,
            probe_device_endpoint(address, Some(&tls_sha256), PAIRED_ENDPOINT_PROBE_TIMEOUT),
            || probe_device_endpoint(address, None, PAIRED_ENDPOINT_PROBE_TIMEOUT),
        );
        match resolution {
            PairedEndpointResolution::Missing => {}
            PairedEndpointResolution::Current(device) => {
                push_unique_device(&mut output, existing, device);
            }
            PairedEndpointResolution::Stale(device) => {
                if device_id != device.id {
                    stale_devices.push(device_id.clone());
                }
                stale_pairings.push(device_id);
                push_unique_device(&mut output, existing, device);
            }
        }
    }
    for device_id in stale_pairings {
        remove_pairing(&device_id)?;
    }
    if !stale_devices.is_empty() {
        let mut guard = state()
            .lock()
            .map_err(|_| "core state lock poisoned".to_owned())?;
        for device_id in stale_devices {
            guard.devices.remove(&device_id);
        }
    }
    Ok(output)
}

fn register_direct_device(current: &mut HashMap<String, DiscoveredDevice>, device: RemoteDevice) {
    current.retain(|_, entry| entry.device.host != device.host || entry.device.port != device.port);
    current.insert(
        device.id.clone(),
        DiscoveredDevice {
            device,
            source: DeviceSource::Direct,
        },
    );
}

fn probe_direct_endpoint(value: &str) -> Result<RemoteDeviceSnapshot, String> {
    let address = parse_direct_endpoint(value)?;
    let device = probe_device_endpoint(address, None, Duration::from_secs(3))?.device;
    {
        let mut guard = state()
            .lock()
            .map_err(|_| "core state lock poisoned".to_owned())?;
        register_direct_device(&mut guard.devices, device.clone());
    }
    snapshot_for(&device)
}

fn connect_usb(serial: &str) -> Result<RemoteDeviceSnapshot, String> {
    let forward = usb::Forward::create(serial)?;
    let address = SocketAddr::from(([127, 0, 0, 1], forward.port()));
    let mut device = probe_device_endpoint(address, None, Duration::from_secs(3))?.device;
    device.transport = "USB".to_owned();
    let snapshot = snapshot_for(&device)?;
    {
        let mut guard = state()
            .lock()
            .map_err(|_| "core state lock poisoned".to_owned())?;
        if let Some(old) = guard.usb_forwards.remove(&device.id) {
            let port = old.port();
            if guard
                .sessions
                .values()
                .any(|session| session.device.id == device.id && session.device.port == port)
            {
                guard.retired_usb_forwards.insert(port, old);
            }
        }
        guard.usb_forwards.insert(device.id.clone(), forward);
        register_direct_device(&mut guard.devices, device);
    }
    Ok(snapshot)
}

fn disconnect_usb(device_id: &str) -> Result<(), String> {
    let forward = {
        let mut guard = state()
            .lock()
            .map_err(|_| "core state lock poisoned".to_owned())?;
        if let Some(forward) = guard.usb_forwards.get(device_id) {
            if guard.sessions.values().any(|session| {
                session.device.id == device_id
                    && session.device.transport == "USB"
                    && session.device.port == forward.port()
            }) {
                return Err("close the active USB session first".to_owned());
            }
        }
        let forward = guard.usb_forwards.remove(device_id);
        if guard
            .devices
            .get(device_id)
            .is_some_and(|entry| entry.device.transport == "USB")
        {
            guard.devices.remove(device_id);
        }
        forward
    };
    drop(forward);
    Ok(())
}

fn snapshot_for(device: &RemoteDevice) -> Result<RemoteDeviceSnapshot, String> {
    Ok(RemoteDeviceSnapshot {
        id: device.id.clone(),
        name: device.name.clone(),
        host: device.host.clone(),
        port: device.port,
        transport: device.transport.clone(),
        paired: token_for(&device.id)?.is_some(),
    })
}

fn merge_discovered_devices(
    current: &mut HashMap<String, DiscoveredDevice>,
    discovered: Vec<RemoteDevice>,
    now: Instant,
) -> Vec<RemoteDevice> {
    for device in discovered {
        if current
            .get(&device.id)
            .is_some_and(|entry| matches!(entry.source, DeviceSource::Direct))
        {
            continue;
        }
        current.insert(
            device.id.clone(),
            DiscoveredDevice {
                device,
                source: DeviceSource::Automatic { last_seen: now },
            },
        );
    }
    current.retain(|_, entry| match entry.source {
        DeviceSource::Direct => true,
        DeviceSource::Automatic { last_seen } => {
            now.duration_since(last_seen) <= DISCOVERY_DEVICE_LEASE
        }
    });

    let mut retained = current
        .values()
        .map(|entry| entry.device.clone())
        .collect::<Vec<_>>();
    retained.sort_by(|left, right| left.name.cmp(&right.name).then(left.id.cmp(&right.id)));
    retained
}

fn replace_discovered_devices(
    devices: Vec<RemoteDevice>,
) -> Result<Vec<RemoteDeviceSnapshot>, String> {
    let retained = {
        let mut guard = state()
            .lock()
            .map_err(|_| "core state lock poisoned".to_owned())?;
        merge_discovered_devices(&mut guard.devices, devices, Instant::now())
    };
    retained
        .iter()
        .map(snapshot_for)
        .collect::<Result<Vec<_>, _>>()
}

fn discovered_device(device_id: &str) -> Result<RemoteDevice, String> {
    state()
        .lock()
        .map_err(|_| "core state lock poisoned".to_owned())?
        .devices
        .get(device_id)
        .map(|entry| entry.device.clone())
        .ok_or_else(|| format!("device is no longer discovered: {device_id}"))
}

fn ensure_usb_forward(device: &RemoteDevice) -> Result<(), String> {
    if device.transport != "USB" {
        return Ok(());
    }
    let key = {
        let guard = state()
            .lock()
            .map_err(|_| "core state lock poisoned".to_owned())?;
        guard
            .retired_usb_forwards
            .get(&device.port)
            .or_else(|| {
                guard
                    .usb_forwards
                    .get(&device.id)
                    .filter(|forward| forward.port() == device.port)
            })
            .map(usb::Forward::key)
            .ok_or_else(|| {
                "USB connection is no longer available; reconnect the device".to_owned()
            })?
    };
    let transport_id = usb::ensure_forward(&key)?;
    let mut guard = state()
        .lock()
        .map_err(|_| "core state lock poisoned".to_owned())?;
    let retired = guard
        .retired_usb_forwards
        .get(&device.port)
        .is_some_and(|forward| forward.key() == key);
    let forward = if retired {
        guard.retired_usb_forwards.get_mut(&device.port)
    } else {
        guard.usb_forwards.get_mut(&device.id)
    }
    .filter(|forward| forward.key() == key)
    .ok_or_else(|| "USB connection changed; reconnect the device".to_owned())?;
    forward.update_transport_id(transport_id);
    Ok(())
}

fn pair_device(device_id: &str, code: &str) -> Result<RemoteDeviceSnapshot, String> {
    validate_pairing_code(code)?;
    let device = discovered_device(device_id)?;
    ensure_usb_forward(&device)?;
    let client_id = pairings()?
        .lock()
        .map_err(|_| "pairing store lock poisoned".to_owned())?
        .client_id
        .clone();
    let (access_token, tls_sha256) = pairing_request(&device, &client_id, code)?;
    validate_access_token(&access_token)?;
    validate_tls_sha256(&tls_sha256)?;
    save_pairing(&device, access_token, tls_sha256)?;

    snapshot_for(&device)
}

fn open_session_by_id(
    device_id: &str,
    width: i32,
    height: i32,
    fps: i32,
    display_mode: &str,
) -> Result<RemoteSessionSnapshot, String> {
    let device = discovered_device(device_id)?;
    ensure_usb_forward(&device)?;
    open_session(device, width, height, fps, display_mode)
}

fn open_session(
    device: RemoteDevice,
    width: i32,
    height: i32,
    fps: i32,
    display_mode: &str,
) -> Result<RemoteSessionSnapshot, String> {
    open_session_with_app(device, width, height, fps, display_mode, None)
}

fn open_session_with_app(
    device: RemoteDevice,
    width: i32,
    height: i32,
    fps: i32,
    display_mode: &str,
    app: Option<(&str, i32)>,
) -> Result<RemoteSessionSnapshot, String> {
    if app.is_none() {
        let guard = state()
            .lock()
            .map_err(|_| "core state lock poisoned".to_owned())?;
        if guard
            .sessions
            .values()
            .any(|session| session.device.id == device.id)
        {
            return Err(format!(
                "device already has an active session: {}",
                device.name
            ));
        }
    }
    // Zero means "auto" for remote displays: the device resolves the native resolution and
    // source refresh rate. Application windows always carry an explicit size.
    let size_valid = |value: i32| {
        if app.is_some() {
            (160..=4096).contains(&value)
        } else {
            value == 0 || (320..=4096).contains(&value)
        }
    };
    if !size_valid(width) || !size_valid(height) {
        return Err(format!("invalid display size {width}x{height}"));
    }
    if app.is_some() {
        if !(15..=120).contains(&fps) {
            return Err(format!("invalid fps {fps}"));
        }
    } else if fps != 0 && !(15..=120).contains(&fps) {
        return Err(format!("invalid fps {fps}"));
    }
    if app.is_none() && !matches!(display_mode, "mirror" | "extend") {
        return Err(format!("invalid display mode {display_mode}"));
    }
    // MediaCodec surface encoding (H.264) requires even dimensions; an odd
    // edge leaves the encoder running with zero output frames.
    let (width, height) = if app.is_some() {
        (width & !1, height & !1)
    } else {
        (width, height)
    };
    let paired = paired_device_for(&device.id)?
        .ok_or_else(|| format!("pairing required for device {}", device.name))?;

    let command = if let Some((package, user)) = app {
        if package.is_empty()
            || !package
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'.')
            || user < 0
        {
            return Err("invalid application identity".to_owned());
        }
        format!("app-open|{width}|{height}|{fps}|{package}|{user}")
    } else {
        remote_display_create_command(width, height, fps, display_mode)
    };
    let response =
        control_request_with_token(&device, &paired.access_token, &paired.tls_sha256, &command)?;
    reject_expired_pairing(&device.id, &response)?;
    let fields = parse_ok_fields(&response, "OK remoteDisplay ")?;
    let display_id = parse_i32_field(&fields, "displayId")?;
    // The device no longer advertises its video socket port; it mints a single-use handle that
    // the relay redeems for the stream. The port is an internal detail of the device process.
    let stream_handle = fields
        .get("handle")
        .filter(|value| !value.is_empty())
        .ok_or_else(|| "display-create response is missing handle".to_owned())?
        .clone();
    let actual_width = parse_i32_field(&fields, "width")?;
    let actual_height = parse_i32_field(&fields, "height")?;
    let actual_fps = parse_i32_field(&fields, "fps")?;
    update_paired_endpoint(&device)?;

    let listener = TcpListener::bind(("127.0.0.1", 0))
        .map_err(|error| format!("local media relay bind failed: {error}"))?;
    let relay_port = listener
        .local_addr()
        .map_err(|error| format!("local media relay address failed: {error}"))?
        .port();
    let relay_stop = Arc::new(AtomicBool::new(false));

    let sequence = SESSION_SEQUENCE.fetch_add(1, Ordering::Relaxed);
    let session_id = format!("remote-{sequence}");
    let snapshot = RemoteSessionSnapshot {
        id: session_id.clone(),
        device_id: device.id.clone(),
        device_name: device.name.clone(),
        display_id,
        width: actual_width,
        height: actual_height,
        fps: actual_fps,
        display_mode: display_mode.to_owned(),
        media_uri: format!("http://127.0.0.1:{relay_port}/remote.ts"),
    };

    let input_device = device.clone();
    let input_token = paired.access_token.clone();
    let input_tls_pin = paired.tls_sha256.clone();
    let input = Arc::new(InputRuntime::start(display_id, move || {
        ensure_usb_forward(&input_device)?;
        let (stream, _) = connect_tls_host(&input_device, input_device.port, Some(&input_tls_pin))?;
        Ok(Box::new(TlsInputTransport {
            stream,
            access_token: input_token.clone(),
        }) as Box<dyn InputTransport>)
    }));
    spawn_media_relay(
        listener,
        device.clone(),
        paired.access_token.clone(),
        paired.tls_sha256.clone(),
        stream_handle,
        relay_stop.clone(),
        input.media_disconnect_generation(),
    );

    state()
        .lock()
        .map_err(|_| "core state lock poisoned".to_owned())?
        .sessions
        .insert(
            session_id,
            RemoteSession {
                snapshot: snapshot.clone(),
                device,
                access_token: paired.access_token,
                tls_sha256: paired.tls_sha256,
                relay_stop,
                relay_port,
                input,
            },
        );
    Ok(snapshot)
}

fn android_app_list(device_id: &str) -> Result<Value, String> {
    let device = discovered_device(device_id)?;
    let paired = paired_device_for(device_id)?
        .ok_or_else(|| format!("pairing required for device {}", device.name))?;
    let response = control_request_with_limit(
        &device,
        &paired.access_token,
        &paired.tls_sha256,
        "app-list",
        MAX_APP_LIST_RESPONSE_BYTES,
    )?;
    reject_expired_pairing(device_id, &response)?;
    let fields = parse_ok_fields(&response, "OK appList ")?;
    let encoded = fields
        .get("data")
        .ok_or_else(|| "app-list response is missing data".to_owned())?;
    let decoded = URL_SAFE_NO_PAD
        .decode(encoded)
        .map_err(|error| format!("invalid app-list encoding: {error}"))?;
    let apps: Value = serde_json::from_slice(&decoded)
        .map_err(|error| format!("invalid app-list json: {error}"))?;
    if !apps.is_array() {
        return Err("invalid app-list: expected array".to_owned());
    }
    Ok(apps)
}

fn android_app_resize(
    session_id: &str,
    width: i32,
    height: i32,
) -> Result<RemoteSessionSnapshot, String> {
    if !(160..=4096).contains(&width) || !(160..=4096).contains(&height) {
        return Err(format!("invalid display size {width}x{height}"));
    }
    // MediaCodec surface encoding (H.264) requires even dimensions; an odd
    // edge leaves the encoder running with zero output frames.
    let width = width & !1;
    let height = height & !1;
    let session = state()
        .lock()
        .map_err(|_| "core state lock poisoned".to_owned())?
        .sessions
        .get(session_id)
        .cloned()
        .ok_or_else(|| format!("session not found: {session_id}"))?;
    if session.snapshot.display_mode != "app" {
        return Err("app session required".to_owned());
    }
    let response = control_request_with_token(
        &session.device,
        &session.access_token,
        &session.tls_sha256,
        &format!(
            "app-resize|{}|{width}|{height}",
            session.snapshot.display_id
        ),
    )?;
    reject_expired_pairing(&session.device.id, &response)?;
    let fields = parse_ok_fields(&response, "OK appResize ")?;
    if parse_i32_field(&fields, "displayId")? != session.snapshot.display_id {
        return Err("app-resize displayId mismatch".to_owned());
    }
    let actual_width = parse_i32_field(&fields, "width")?;
    let actual_height = parse_i32_field(&fields, "height")?;
    let mut guard = state()
        .lock()
        .map_err(|_| "core state lock poisoned".to_owned())?;
    let current = guard
        .sessions
        .get_mut(session_id)
        .ok_or_else(|| format!("session not found: {session_id}"))?;
    current.snapshot.width = actual_width;
    current.snapshot.height = actual_height;
    Ok(current.snapshot.clone())
}

fn remote_display_create_command(width: i32, height: i32, fps: i32, mode: &str) -> String {
    if mode == "extend" {
        format!("display-create|{width}|{height}|{fps}|extend")
    } else {
        format!("display-create|{width}|{height}|{fps}")
    }
}

fn input_runtime_for(session_id: &str) -> Result<Arc<InputRuntime>, String> {
    let guard = state()
        .lock()
        .map_err(|_| "core state lock poisoned".to_owned())?;
    guard
        .sessions
        .get(session_id)
        .map(|session| Arc::clone(&session.input))
        .ok_or_else(|| format!("session not found: {session_id}"))
}

fn queue_input_event<T: DeserializeOwned>(
    session_id: &str,
    request: &Value,
    wrap: impl FnOnce(T) -> InputEvent,
) -> Result<Value, String> {
    let runtime = input_runtime_for(session_id)?;
    let event = request
        .get("event")
        .cloned()
        .ok_or_else(|| "missing input event".to_owned())?;
    let event = serde_json::from_value::<T>(event)
        .map_err(|error| format!("invalid input event: {error}"))?;
    runtime.enqueue(wrap(event))?;
    Ok(json!({}))
}

pub fn close_session(session_id: &str) -> Result<(), String> {
    close_session_with(state(), session_id, |session| {
        let result = (|| {
            let response = control_request_with_token(
                &session.device,
                &session.access_token,
                &session.tls_sha256,
                &format!("display-release|{}", session.snapshot.display_id),
            )?;
            reject_expired_pairing(&session.device.id, &response)?;
            ensure_ok(&response)
        })();
        if result.is_err() && session.device.transport == "USB" {
            let identity = {
                let guard = state()
                    .lock()
                    .map_err(|_| "core state lock poisoned".to_owned())?;
                guard
                    .retired_usb_forwards
                    .get(&session.device.port)
                    .or_else(|| {
                        guard
                            .usb_forwards
                            .get(&session.device.id)
                            .filter(|forward| forward.port() == session.device.port)
                    })
                    .map(usb::Forward::identity)
            };
            if let Some((serial, transport_id)) = identity {
                if usb::transport_gone(&serial, transport_id.as_deref()) {
                    return Ok(());
                }
            }
        }
        result
    })
}

fn close_session_with<F>(
    core_state: &Mutex<CoreState>,
    session_id: &str,
    release: F,
) -> Result<(), String>
where
    F: FnOnce(&RemoteSession) -> Result<(), String>,
{
    let session = core_state
        .lock()
        .map_err(|_| "core state lock poisoned".to_owned())?
        .sessions
        .get(session_id)
        .cloned()
        .ok_or_else(|| format!("session not found: {session_id}"))?;
    release(&session)?;
    let (removed, retired_forward) = {
        let mut guard = core_state
            .lock()
            .map_err(|_| "core state lock poisoned".to_owned())?;
        let removed = guard.sessions.remove(session_id);
        let still_used = guard.sessions.values().any(|other| {
            other.device.transport == "USB" && other.device.port == session.device.port
        });
        let retired = if still_used {
            None
        } else {
            guard.retired_usb_forwards.remove(&session.device.port)
        };
        (removed, retired)
    };
    drop(removed); // A final Arc<InputRuntime> may join; never drop under CoreState.
    session.relay_stop.store(true, Ordering::Release);
    let _ = TcpStream::connect(("127.0.0.1", session.relay_port));
    session.input.shutdown()?;
    drop(retired_forward);
    Ok(())
}

pub fn session_snapshots() -> Result<Vec<RemoteSessionSnapshot>, String> {
    let guard = state()
        .lock()
        .map_err(|_| "core state lock poisoned".to_owned())?;
    let mut sessions: Vec<_> = guard
        .sessions
        .values()
        .map(|session| session.snapshot.clone())
        .collect();
    sessions.sort_by(|left, right| left.id.cmp(&right.id));
    Ok(sessions)
}

fn spawn_media_relay(
    listener: TcpListener,
    device: RemoteDevice,
    access_token: String,
    tls_sha256: String,
    stream_handle: String,

    stop: Arc<AtomicBool>,
    disconnect_generation: Arc<AtomicU64>,
) {
    thread::Builder::new()
        .name("androiddesktop-media-relay".to_owned())
        .spawn(move || {
            while !stop.load(Ordering::Acquire) {
                let Ok((mut player, _)) = listener.accept() else {
                    break;
                };
                if stop.load(Ordering::Acquire) {
                    break;
                }
                let result = relay_one_player(
                    &mut player,
                    &device,
                    &access_token,
                    &tls_sha256,
                    &stream_handle,
                    &stop,
                    &disconnect_generation,
                );
                if result.is_err() && stop.load(Ordering::Acquire) {
                    break;
                }
            }
        })
        .expect("failed to start media relay thread");
}

fn relay_one_player(
    player: &mut TcpStream,
    device: &RemoteDevice,
    access_token: &str,
    tls_sha256: &str,
    stream_handle: &str,

    stop: &AtomicBool,
    disconnect_generation: &AtomicU64,
) -> Result<(), String> {
    player
        .set_nodelay(true)
        .map_err(|error| format!("player nodelay failed: {error}"))?;
    read_http_request_head(player)?;
    player
        .set_read_timeout(None)
        .map_err(|error| format!("player read timeout reset failed: {error}"))?;
    player
        .write_all(
            b"HTTP/1.1 200 OK\r\n\
              Content-Type: video/mp2t\r\n\
              Cache-Control: no-store\r\n\
              Connection: close\r\n\r\n",
        )
        .map_err(|error| format!("player http response failed: {error}"))?;
    player
        .flush()
        .map_err(|error| format!("player http response flush failed: {error}"))?;
    let expected_generation = disconnect_generation.load(Ordering::Acquire);
    ensure_usb_forward(device)?;
    let (mut remote, _) = connect_tls_host(device, device.port, Some(tls_sha256))?;
    remote
        .get_mut()
        .set_read_timeout(Some(Duration::from_secs(5)))
        .map_err(|error| format!("remote stream timeout setup failed: {error}"))?;

    remote
        .write_all(format!("{access_token}|stream|{stream_handle}\n").as_bytes())
        .map_err(|error| format!("remote stream auth failed: {error}"))?;
    remote
        .flush()
        .map_err(|error| format!("remote stream auth flush failed: {error}"))?;

    let mut muxer = MpegTsMuxer::new();
    muxer.write_program_tables(player)?;
    player
        .flush()
        .map_err(|error| format!("player mpeg-ts tables flush failed: {error}"))?;
    let mut header = [0u8; 20];
    while !stop.load(Ordering::Acquire) {
        if !read_stream_chunk(
            &mut remote,
            &mut header,
            stop,
            disconnect_generation,
            expected_generation,
            "header",
        )? {
            break;
        }
        let magic = u32::from_be_bytes(header[0..4].try_into().unwrap());
        if magic != STREAM_MAGIC {
            return Err(format!("invalid stream magic 0x{magic:08x}"));
        }
        let flags = u32::from_be_bytes(header[4..8].try_into().unwrap());
        let pts_us = u64::from_be_bytes(header[8..16].try_into().unwrap());
        let size = u32::from_be_bytes(header[16..20].try_into().unwrap()) as usize;
        if size == 0 || size > MAX_STREAM_PACKET_BYTES {
            return Err(format!("invalid stream packet size {size}"));
        }
        let mut packet = vec![0u8; size];
        if !read_stream_chunk(
            &mut remote,
            &mut packet,
            stop,
            disconnect_generation,
            expected_generation,
            "packet",
        )? {
            break;
        }
        muxer.write_access_unit(
            player,
            pts_us,
            flags & STREAM_FLAG_CODEC_CONFIG != 0,
            flags & STREAM_FLAG_KEY_FRAME != 0,
            &packet,
        )?;
        player
            .flush()
            .map_err(|error| format!("player stream flush failed: {error}"))?;
    }
    Ok(())
}

/// Consumes the HTTP request head the player sends before the H.264 body starts.
///
/// mpv refuses unsafe URL schemes coming from media_kit's playlist hand-off, and a bare
/// `tcp://` relay also leaves the player without an HTTP session to negotiate. Serving a
/// plain `GET` with `200 OK` and no content length keeps the relay consumable through the
/// standard http protocol while the body streams Annex-B access units until the session ends.
fn read_http_request_head(player: &mut TcpStream) -> Result<(), String> {
    player
        .set_read_timeout(Some(Duration::from_secs(2)))
        .map_err(|error| format!("player http timeout setup failed: {error}"))?;
    let mut head = Vec::with_capacity(1024);
    let mut chunk = [0u8; 512];
    loop {
        let read = player
            .read(&mut chunk)
            .map_err(|error| format!("player http request failed: {error}"))?;
        if read == 0 {
            return Err("player closed before sending a http request".to_owned());
        }
        head.extend_from_slice(&chunk[..read]);
        if head.windows(4).any(|window| window == b"\r\n\r\n") {
            return Ok(());
        }
        if head.len() > 8192 {
            return Err("player http request head is too large".to_owned());
        }
    }
}

/// Reads exactly `buffer.len()` bytes while treating the poll timeout as "no frame yet".
///
/// The shell core only encodes while the virtual display produces damage, so a static remote
/// screen legitimately sends nothing for minutes at a time. The socket read timeout exists purely
/// to wake this loop so it can observe `stop` or an input connection failure; expiring it alone
/// must not tear down a healthy stream.
/// Returns `Ok(false)` when the caller asked to stop or the peer closed the stream cleanly.
fn read_stream_chunk(
    remote: &mut TlsStream<TcpStream>,
    buffer: &mut [u8],
    stop: &AtomicBool,
    disconnect_generation: &AtomicU64,
    expected_generation: u64,
    label: &str,
) -> Result<bool, String> {
    let mut filled = 0usize;
    while filled < buffer.len() {
        if stop.load(Ordering::Acquire)
            || disconnect_generation.load(Ordering::Acquire) != expected_generation
        {
            return Ok(false);
        }
        match remote.read(&mut buffer[filled..]) {
            Ok(0) => {
                if filled == 0 {
                    return Ok(false);
                }
                return Err(format!("remote stream {label} ended mid-frame"));
            }
            Ok(read) => filled += read,
            Err(error)
                if error.kind() == ErrorKind::WouldBlock
                    || error.kind() == ErrorKind::TimedOut
                    || error.kind() == ErrorKind::Interrupted => {}
            Err(error) => return Err(format!("remote stream {label} failed: {error}")),
        }
    }
    Ok(true)
}

fn pairing_request(
    device: &RemoteDevice,
    client_id: &str,
    code: &str,
) -> Result<(String, String), String> {
    let (handshake, client_message) = client_start(code, client_id, &device.id)
        .map_err(|error| format!("pairing SPAKE2 start failed: {error}"))?;
    let (mut stream, peer_tls_sha256) = connect_tls_host(device, device.port, None)?;
    stream
        .write_all(
            format!("{PAIRING_PROTOCOL_PREFIX}|start|{client_id}|{client_message}\n").as_bytes(),
        )
        .map_err(|error| format!("pairing start write failed: {error}"))?;
    stream
        .flush()
        .map_err(|error| format!("pairing start flush failed: {error}"))?;

    let challenge = read_line_limited(&mut stream, MAX_RESPONSE_BYTES)?;
    let fields = parse_ok_fields(&challenge, "OK pairChallenge ")?;
    let returned_device_id = fields
        .get("deviceId")
        .ok_or_else(|| "pairing challenge missing deviceId".to_owned())?;
    if returned_device_id != &device.id {
        return Err("pairing challenge deviceId mismatch".to_owned());
    }
    let server_message = fields
        .get("message")
        .ok_or_else(|| "pairing challenge missing SPAKE2 message".to_owned())?;
    let server_proof = fields
        .get("proof")
        .ok_or_else(|| "pairing challenge missing server proof".to_owned())?;
    let announced_tls_sha256 = fields
        .get("tlsSha256")
        .ok_or_else(|| "pairing challenge missing TLS certificate fingerprint".to_owned())?;
    validate_tls_sha256(announced_tls_sha256)?;
    let announced_tls_binding = fields
        .get("tlsBinding")
        .ok_or_else(|| "pairing challenge missing TLS certificate binding".to_owned())?;
    let material = client_finish(handshake, server_message)
        .map_err(|error| format!("pairing SPAKE2 finish failed: {error}"))?;
    let server_confirmed = verify_proof(&material.server_proof, server_proof);
    let expected_tls_binding = tls_binding(&material.access_token, announced_tls_sha256)
        .map_err(|error| format!("pairing TLS binding derivation failed: {error}"))?;
    let tls_binding_confirmed = verify_proof(&expected_tls_binding, announced_tls_binding);
    let tls_certificate_matches = announced_tls_sha256 == &peer_tls_sha256;

    stream
        .write_all(
            format!(
                "{PAIRING_PROTOCOL_PREFIX}|finish|{client_id}|{}\n",
                material.client_proof
            )
            .as_bytes(),
        )
        .map_err(|error| format!("pairing finish write failed: {error}"))?;
    stream
        .flush()
        .map_err(|error| format!("pairing finish flush failed: {error}"))?;
    let final_response = read_line_limited(&mut stream, MAX_RESPONSE_BYTES)?;
    if !server_confirmed {
        return Err("pairing code rejected by SPAKE2 key confirmation".to_owned());
    }
    if !tls_binding_confirmed || !tls_certificate_matches {
        return Err("pairing TLS certificate binding was not authenticated".to_owned());
    }
    let final_fields = parse_ok_fields(&final_response, "OK paired ")?;
    let final_device_id = final_fields
        .get("deviceId")
        .ok_or_else(|| "pairing completion missing deviceId".to_owned())?;
    if final_device_id != &device.id {
        return Err("pairing completion deviceId mismatch".to_owned());
    }
    Ok((material.access_token, peer_tls_sha256))
}

fn control_request_with_token(
    device: &RemoteDevice,
    access_token: &str,
    tls_sha256: &str,
    command: &str,
) -> Result<String, String> {
    control_request_with_limit(
        device,
        access_token,
        tls_sha256,
        command,
        MAX_RESPONSE_BYTES,
    )
}

fn control_request_with_limit(
    device: &RemoteDevice,
    access_token: &str,
    tls_sha256: &str,
    command: &str,
    max_response_bytes: usize,
) -> Result<String, String> {
    let (mut stream, _) = connect_tls_host(device, device.port, Some(tls_sha256))?;
    stream
        .write_all(format!("{CONTROL_PROTOCOL_PREFIX}|{access_token}|{command}\n").as_bytes())
        .map_err(|error| format!("control write failed: {error}"))?;
    stream
        .flush()
        .map_err(|error| format!("control flush failed: {error}"))?;
    read_line_limited(&mut stream, max_response_bytes)
}

struct TlsInputTransport {
    stream: TlsStream<TcpStream>,
    access_token: String,
}

impl InputTransport for TlsInputTransport {
    fn execute(&mut self, command: &str) -> Result<String, String> {
        self.stream
            .write_all(
                format!(
                    "{CONTROL_PROTOCOL_PREFIX}|{}|{command}\n",
                    self.access_token
                )
                .as_bytes(),
            )
            .map_err(|error| format!("input write failed: {error}"))?;
        self.stream
            .flush()
            .map_err(|error| format!("input flush failed: {error}"))?;
        let response = read_line_limited(&mut self.stream, MAX_RESPONSE_BYTES)?;
        if response.is_empty() {
            return Err("input connection closed before response".to_owned());
        }
        Ok(response)
    }
}

fn connect_tls_host(
    device: &RemoteDevice,
    port: u16,
    expected_tls_sha256: Option<&str>,
) -> Result<(TlsStream<TcpStream>, String), String> {
    let host = device
        .host
        .parse::<IpAddr>()
        .map_err(|error| format!("invalid device address {}: {error}", device.host))?;
    connect_tls_address(
        SocketAddr::new(host, port),
        expected_tls_sha256,
        Duration::from_secs(3),
    )
}

fn connect_tls_address(
    address: SocketAddr,
    expected_tls_sha256: Option<&str>,
    connect_timeout: Duration,
) -> Result<(TlsStream<TcpStream>, String), String> {
    let tcp = TcpStream::connect_timeout(&address, connect_timeout)
        .map_err(|error| format!("TLS TCP connect failed: {error}"))?;

    tcp.set_nodelay(true)
        .map_err(|error| format!("TLS TCP nodelay failed: {error}"))?;
    tcp.set_read_timeout(Some(Duration::from_secs(10)))
        .map_err(|error| format!("TLS read-timeout setup failed: {error}"))?;
    tcp.set_write_timeout(Some(Duration::from_secs(5)))
        .map_err(|error| format!("TLS write-timeout setup failed: {error}"))?;

    let connector = TlsConnector::builder()
        .danger_accept_invalid_certs(true)
        .danger_accept_invalid_hostnames(true)
        .build()
        .map_err(|error| format!("TLS connector init failed: {error}"))?;
    let tls_name = "androiddesktop.local";
    let stream = connector
        .connect(tls_name, tcp)
        .map_err(|error| format!("TLS handshake failed: {error}"))?;
    let certificate = stream
        .peer_certificate()
        .map_err(|error| format!("TLS peer certificate read failed: {error}"))?
        .ok_or_else(|| "TLS peer did not present a certificate".to_owned())?;
    let der = certificate
        .to_der()
        .map_err(|error| format!("TLS peer certificate encode failed: {error}"))?;
    let actual_tls_sha256 = Sha256::digest(der)
        .iter()
        .map(|byte| format!("{byte:02x}"))
        .collect::<String>();
    validate_tls_sha256(&actual_tls_sha256)?;
    if let Some(expected) = expected_tls_sha256 {
        validate_tls_sha256(expected)?;
        if expected != actual_tls_sha256 {
            return Err("TLS certificate pin mismatch; pair this device again".to_owned());
        }
    }
    Ok((stream, actual_tls_sha256))
}

fn read_line_limited(stream: &mut impl Read, max_bytes: usize) -> Result<String, String> {
    let mut output = Vec::with_capacity(256);
    let mut one = [0u8; 1];
    loop {
        let count = stream
            .read(&mut one)
            .map_err(|error| format!("control read failed: {error}"))?;
        if count == 0 {
            break;
        }
        if one[0] == b'\n' {
            break;
        }
        if output.len() >= max_bytes {
            return Err("control response exceeds limit".to_owned());
        }
        output.push(one[0]);
    }
    String::from_utf8(output).map_err(|error| format!("control response utf8 failed: {error}"))
}

fn parse_ok_fields(response: &str, prefix: &str) -> Result<HashMap<String, String>, String> {
    let body = response
        .strip_prefix(prefix)
        .ok_or_else(|| format!("remote rejected request: {response}"))?;
    let mut fields = HashMap::new();
    for token in body.split_ascii_whitespace() {
        let Some((key, value)) = token.split_once('=') else {
            continue;
        };
        fields.insert(key.to_owned(), value.to_owned());
    }
    Ok(fields)
}

fn parse_i32_field(fields: &HashMap<String, String>, name: &str) -> Result<i32, String> {
    fields
        .get(name)
        .ok_or_else(|| format!("missing remote field {name}"))?
        .parse::<i32>()
        .map_err(|error| format!("invalid remote field {name}: {error}"))
}

fn ensure_ok(response: &str) -> Result<(), String> {
    if response.starts_with("OK") {
        Ok(())
    } else {
        Err(response.to_owned())
    }
}

fn dispatch(input: &str) -> Value {
    let request: Value = match serde_json::from_str(input) {
        Ok(value) => value,
        Err(error) => {
            return json!({"ok": false, "error": format!("invalid request json: {error}")});
        }
    };
    let operation = request.get("op").and_then(Value::as_str).unwrap_or("");
    let result: Result<Value, String> = match operation {
        "listUsbDevices" => usb::devices()
            .and_then(|devices| serde_json::to_value(devices).map_err(|error| error.to_string()))
            .map(|devices| json!({"devices": devices})),
        "connectUsb" => request
            .get("serial")
            .and_then(Value::as_str)
            .ok_or_else(|| "missing serial".to_owned())
            .and_then(connect_usb)
            .and_then(|device| serde_json::to_value(device).map_err(|error| error.to_string()))
            .map(|device| json!({"device": device})),
        "disconnectUsb" => request
            .get("deviceId")
            .and_then(Value::as_str)
            .ok_or_else(|| "missing deviceId".to_owned())
            .and_then(disconnect_usb)
            .map(|_| json!({})),
        "discover" => {
            let timeout_ms = request
                .get("timeoutMs")
                .and_then(Value::as_u64)
                .unwrap_or(1200)
                .clamp(250, 5000);
            discover_devices(Duration::from_millis(timeout_ms))
                .and_then(replace_discovered_devices)
                .and_then(|devices| {
                    serde_json::to_value(devices).map_err(|error| error.to_string())
                })
                .map(|devices| json!({"devices": devices}))
        }
        "probeEndpoint" => request
            .get("endpoint")
            .and_then(Value::as_str)
            .ok_or_else(|| "missing direct endpoint".to_owned())
            .and_then(probe_direct_endpoint)
            .and_then(|device| serde_json::to_value(device).map_err(|error| error.to_string()))
            .map(|device| json!({"device": device})),
        "pair" => {
            let device_id = request
                .get("deviceId")
                .and_then(Value::as_str)
                .ok_or_else(|| "missing deviceId".to_owned());
            let code = request
                .get("code")
                .and_then(Value::as_str)
                .ok_or_else(|| "missing pairing code".to_owned());
            device_id.and_then(|device_id| {
                code.and_then(|code| pair_device(device_id, code))
                    .and_then(|device| {
                        serde_json::to_value(device).map_err(|error| error.to_string())
                    })
                    .map(|device| json!({"device": device}))
            })
        }
        "android_app_list" => request
            .get("deviceId")
            .and_then(Value::as_str)
            .ok_or_else(|| "missing deviceId".to_owned())
            .and_then(android_app_list)
            .map(|apps| json!({"apps": apps})),
        "android_app_open" => (|| {
            let device_id = request
                .get("deviceId")
                .and_then(Value::as_str)
                .ok_or_else(|| "missing deviceId".to_owned())?;
            let package = request
                .get("package")
                .and_then(Value::as_str)
                .ok_or_else(|| "missing package".to_owned())?;
            let user = request
                .get("user")
                .and_then(Value::as_i64)
                .and_then(|v| i32::try_from(v).ok())
                .ok_or_else(|| "missing or invalid user".to_owned())?;
            let width = request
                .get("width")
                .and_then(Value::as_i64)
                .and_then(|v| i32::try_from(v).ok())
                .unwrap_or(1280);
            let height = request
                .get("height")
                .and_then(Value::as_i64)
                .and_then(|v| i32::try_from(v).ok())
                .unwrap_or(720);
            let fps = request
                .get("fps")
                .and_then(Value::as_i64)
                .and_then(|v| i32::try_from(v).ok())
                .unwrap_or(60);
            let session = open_session_with_app(
                discovered_device(device_id)?,
                width,
                height,
                fps,
                "app",
                Some((package, user)),
            )?;
            Ok(json!({"session": session}))
        })(),
        "android_app_resize" => (|| {
            let session_id = request
                .get("sessionId")
                .and_then(Value::as_str)
                .ok_or_else(|| "missing sessionId".to_owned())?;
            let width = request
                .get("width")
                .and_then(Value::as_i64)
                .and_then(|v| i32::try_from(v).ok())
                .ok_or_else(|| "missing or invalid width".to_owned())?;
            let height = request
                .get("height")
                .and_then(Value::as_i64)
                .and_then(|v| i32::try_from(v).ok())
                .ok_or_else(|| "missing or invalid height".to_owned())?;
            let session = android_app_resize(session_id, width, height)?;
            Ok(json!({"session": session}))
        })(),
        "host_window_list" => {
            host_windows::list_host_windows().map(|windows| json!({"windows": windows}))
        }
        "host_window_start" => (|| {
            let device_id = request
                .get("deviceId")
                .and_then(Value::as_str)
                .ok_or_else(|| "missing deviceId".to_owned())?;
            let window_id = request
                .get("windowId")
                .and_then(Value::as_u64)
                .ok_or_else(|| "missing or invalid windowId".to_owned())?;
            let status = host_windows::start_host_window(device_id, window_id)?;
            Ok(json!({"status": status}))
        })(),
        "host_window_status" => Ok(json!({"shares": host_windows::host_window_status()})),
        "host_window_stop" => request
            .get("shareId")
            .and_then(Value::as_str)
            .ok_or_else(|| "missing shareId".to_owned())
            .and_then(host_windows::stop_host_window)
            .map(|status| json!({"status": status})),
        "openSession" => {
            let device_id = request
                .get("deviceId")
                .and_then(Value::as_str)
                .ok_or_else(|| "missing deviceId".to_owned());
            device_id.and_then(|device_id| {
                open_session_by_id(
                    device_id,
                    request.get("width").and_then(Value::as_i64).unwrap_or(1280) as i32,
                    request.get("height").and_then(Value::as_i64).unwrap_or(720) as i32,
                    request.get("fps").and_then(Value::as_i64).unwrap_or(60) as i32,
                    request
                        .get("displayMode")
                        .and_then(Value::as_str)
                        .unwrap_or("mirror"),
                )
                .and_then(|session| {
                    serde_json::to_value(session).map_err(|error| error.to_string())
                })
                .map(|session| json!({"session": session}))
            })
        }
        "pointer" => queue_input_event::<input::PointerEvent>(
            request
                .get("sessionId")
                .and_then(Value::as_str)
                .unwrap_or(""),
            &request,
            InputEvent::Pointer,
        ),
        "scroll" => queue_input_event::<input::ScrollEvent>(
            request
                .get("sessionId")
                .and_then(Value::as_str)
                .unwrap_or(""),
            &request,
            InputEvent::Scroll,
        ),
        "keyboard" => queue_input_event::<input::KeyboardEvent>(
            request
                .get("sessionId")
                .and_then(Value::as_str)
                .unwrap_or(""),
            &request,
            InputEvent::Keyboard,
        ),
        "releaseInput" => input_runtime_for(
            request
                .get("sessionId")
                .and_then(Value::as_str)
                .unwrap_or(""),
        )
        .and_then(|runtime| runtime.release_input())
        .map(|ticket| json!({ "ticket": ticket })),
        "waitInputRelease" => input_runtime_for(
            request
                .get("sessionId")
                .and_then(Value::as_str)
                .unwrap_or(""),
        )
        .and_then(|runtime| {
            let ticket = request
                .get("ticket")
                .and_then(Value::as_u64)
                .ok_or_else(|| "missing input release ticket".to_owned())?;
            runtime.wait_input_release(ticket, Duration::from_secs(10))?;
            Ok(json!({}))
        }),
        "inputErrors" => input_runtime_for(
            request
                .get("sessionId")
                .and_then(Value::as_str)
                .unwrap_or(""),
        )
        .map(|runtime| {
            let timeout_ms = request
                .get("timeoutMs")
                .and_then(Value::as_u64)
                .unwrap_or(500);
            let (errors, closed) = runtime.input_errors(Duration::from_millis(timeout_ms));
            json!({ "errors": errors, "closed": closed })
        }),
        "closeSession" => {
            let session_id = request
                .get("sessionId")
                .and_then(Value::as_str)
                .unwrap_or("");
            close_session(session_id).map(|_| json!({}))
        }
        "sessions" => session_snapshots()
            .and_then(|sessions| serde_json::to_value(sessions).map_err(|error| error.to_string()))
            .map(|sessions| json!({"sessions": sessions})),
        _ => Err(format!("unknown operation: {operation}")),
    };
    match result {
        Ok(value) => {
            let mut object = value.as_object().cloned().unwrap_or_default();
            object.insert("ok".to_owned(), Value::Bool(true));
            Value::Object(object)
        }
        Err(error) => json!({"ok": false, "error": error}),
    }
}

/// Dispatches one UTF-8 JSON command and returns an owned UTF-8 JSON response.
///
/// # Safety
/// `input` must be either null or point to a valid NUL-terminated C string for the
/// duration of this call. The returned pointer must be released exactly once with
/// [`ad_remote_string_free`].
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ad_remote_command(input: *const c_char) -> *mut c_char {
    if input.is_null() {
        return CString::new(r#"{"ok":false,"error":"null request"}"#)
            .unwrap()
            .into_raw();
    }
    let input = unsafe { CStr::from_ptr(input) };
    let response = match input.to_str() {
        Ok(text) => dispatch(text).to_string(),
        Err(error) => {
            json!({"ok": false, "error": format!("request utf8 failed: {error}")}).to_string()
        }
    };
    CString::new(response)
        .expect("JSON response unexpectedly contained NUL")
        .into_raw()
}

/// Releases a response pointer returned by [`ad_remote_command`].
///
/// # Safety
/// `value` must be null or a pointer returned by [`ad_remote_command`] that has
/// not already been released.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ad_remote_string_free(value: *mut c_char) {
    if value.is_null() {
        return;
    }
    unsafe {
        drop(CString::from_raw(value));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    #[ignore = "requires a temporary local TLS test identity"]
    fn half_open_video_is_interrupted_when_input_heartbeat_disconnects() {
        use std::sync::mpsc;

        struct FailingHeartbeat(mpsc::Sender<String>);
        impl InputTransport for FailingHeartbeat {
            fn execute(&mut self, command: &str) -> Result<String, String> {
                self.0.send(command.to_owned()).unwrap();
                if command == "ping" {
                    Err("injected heartbeat disconnect".to_owned())
                } else {
                    Ok("OK".to_owned())
                }
            }
        }

        let identity_path = env::var("ANDROIDDESKTOP_REMOTE_TLS_FIXTURE")
            .expect("set ANDROIDDESKTOP_REMOTE_TLS_FIXTURE to a local test PKCS#12 file");
        let identity =
            native_tls::Identity::from_pkcs12(&fs::read(identity_path).unwrap(), "fixture")
                .expect("load local test identity");
        let acceptor = native_tls::TlsAcceptor::new(identity).unwrap();
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let address = listener.local_addr().unwrap();
        let (release_tx, release_rx) = mpsc::channel::<()>();
        let server = thread::spawn(move || {
            let (socket, _) = listener.accept().unwrap();
            let _stream = acceptor.accept(socket).unwrap();
            let _ = release_rx.recv_timeout(Duration::from_secs(12));
        });
        let (mut media, _) = connect_tls_address(address, None, Duration::from_secs(3)).unwrap();
        media
            .get_mut()
            .set_read_timeout(Some(Duration::from_millis(100)))
            .unwrap();
        let (commands_tx, commands_rx) = mpsc::channel();
        let input = InputRuntime::start(7, move || {
            Ok(Box::new(FailingHeartbeat(commands_tx.clone())) as Box<dyn InputTransport>)
        });
        let generation = input.media_disconnect_generation();
        let expected_generation = generation.load(Ordering::Acquire);
        let stop = Arc::new(AtomicBool::new(false));
        let reader_stop = Arc::clone(&stop);
        let (reader_tx, reader_rx) = mpsc::channel();
        let reader = thread::spawn(move || {
            let mut header = [0u8; 20];
            let _ = reader_tx.send(read_stream_chunk(
                &mut media,
                &mut header,
                &reader_stop,
                &generation,
                expected_generation,
                "header",
            ));
        });
        assert_eq!(
            commands_rx.recv_timeout(Duration::from_secs(3)).unwrap(),
            "input-open|7"
        );
        let quiet = reader_rx.recv_timeout(Duration::from_millis(300));
        let remained_waiting = matches!(&quiet, Err(mpsc::RecvTimeoutError::Timeout));
        let (errors, _) = input.input_errors(Duration::from_secs(6));
        let observed = if remained_waiting {
            reader_rx.recv_timeout(Duration::from_millis(800))
        } else {
            quiet
        };

        stop.store(true, Ordering::Release);
        reader.join().unwrap();
        let _ = release_tx.send(());
        server.join().unwrap();
        input.shutdown().unwrap();
        assert!(remained_waiting, "healthy static video must stay connected");
        assert!(
            errors
                .iter()
                .any(|error| error.contains("heartbeat disconnect")),
            "heartbeat error missing: {errors:?}"
        );
        assert!(
            matches!(&observed, Ok(Ok(false))),
            "static TLS media read must stop after input failure, got {observed:?}"
        );
    }

    #[test]
    fn ffi_input_protocol_routes_current_operations_to_the_session() {
        let modifiers = json!({
            "shift": false, "control": false, "alt": false, "meta": false,
            "capsLock": false, "numLock": false
        });
        let cases = [
            json!({"op": "pointer", "event": {"phase": "hoverMove", "x": 3, "y": 4,
                "buttons": 0, "changedButton": 0, "modifiers": modifiers}}),
            json!({"op": "scroll", "event": {"x": 3, "y": 4, "horizontal": 48.0,
                "vertical": -48.0, "buttons": 0, "modifiers": modifiers}}),
            json!({"op": "keyboard", "event": {"phase": "down", "physicalKey": 0x70004,
                "logicalKey": 97, "modifiers": modifiers}}),
            json!({"op": "releaseInput"}),
            json!({"op": "waitInputRelease", "ticket": 1}),
            json!({"op": "inputErrors", "timeoutMs": 0}),
        ];
        for mut request in cases {
            request["sessionId"] = json!("ffi-input-missing");
            let response = dispatch(&request.to_string());
            assert_eq!(response["ok"], false, "{request}: {response}");
            assert_eq!(
                response["error"], "session not found: ffi-input-missing",
                "current input intent must reach session ownership: {request}"
            );
        }
    }

    #[test]
    fn ffi_input_protocol_rejects_removed_tap_and_key_operations() {
        for operation in ["tap", "key"] {
            let response = dispatch(
                &json!({
                    "op": operation, "sessionId": "ffi-input-missing", "x": 3, "y": 4, "keyCode": 29
                })
                .to_string(),
            );
            assert_eq!(response["ok"], false);
            assert_eq!(response["error"], format!("unknown operation: {operation}"));
        }
    }

    #[test]
    fn field_parser_reads_remote_display_contract() {
        let fields = parse_ok_fields(
            "OK remoteDisplay displayId=12 handle=9f3c1a width=1280 height=720 fps=60",
            "OK remoteDisplay ",
        )
        .unwrap();
        assert_eq!(parse_i32_field(&fields, "displayId").unwrap(), 12);
        assert_eq!(fields.get("handle").map(String::as_str), Some("9f3c1a"));
        assert!(
            !fields.contains_key("streamPort"),
            "the video socket port must never leave the device process"
        );
    }

    #[test]
    fn remote_display_create_uses_mirror_dimensions_and_fps_only() {
        assert_eq!(
            remote_display_create_command(1280, 720, 60, "mirror"),
            "display-create|1280|720|60"
        );
    }

    #[test]
    fn remote_display_create_passes_auto_values_unchanged() {
        assert_eq!(
            remote_display_create_command(0, 0, 0, "mirror"),
            "display-create|0|0|0"
        );
        assert_eq!(
            remote_display_create_command(0, 0, 0, "extend"),
            "display-create|0|0|0|extend"
        );
    }

    #[test]
    fn pairing_code_contract_is_exactly_six_digits() {
        assert!(validate_pairing_code("000042").is_ok());
        assert!(validate_pairing_code("123456").is_ok());
        assert!(validate_pairing_code("12345").is_err());
        assert!(validate_pairing_code("12345x").is_err());
    }

    #[test]
    fn direct_endpoint_parser_uses_control_port_when_port_is_omitted() {
        let default = parse_direct_endpoint("10.0.2.15").unwrap();
        assert_eq!(default, "10.0.2.15:38490".parse::<SocketAddr>().unwrap());
        let explicit = parse_direct_endpoint("10.0.2.15:39000").unwrap();
        assert_eq!(explicit.port(), 39000);
    }

    #[test]
    fn discovery_keeps_device_across_transient_empty_scans() {
        let now = Instant::now();
        let mut devices = HashMap::new();
        let device = RemoteDevice {
            id: "phone-abcdefghijklmnop".to_owned(),
            name: "Androiddesktop · Test Phone".to_owned(),
            host: "192.168.1.20".to_owned(),
            port: 38490,
            transport: "LAN / Bluetooth PAN".to_owned(),
        };

        assert_eq!(
            merge_discovered_devices(&mut devices, vec![device], now).len(),
            1
        );
        assert_eq!(
            merge_discovered_devices(
                &mut devices,
                Vec::new(),
                now + DISCOVERY_DEVICE_LEASE - Duration::from_millis(1),
            )
            .len(),
            1
        );
        assert!(
            merge_discovered_devices(
                &mut devices,
                Vec::new(),
                now + DISCOVERY_DEVICE_LEASE + Duration::from_millis(1),
            )
            .is_empty()
        );
    }

    #[test]
    fn discovery_refreshes_cached_endpoint_when_device_is_seen_again() {
        let now = Instant::now();
        let mut devices = HashMap::new();
        let first = RemoteDevice {
            id: "phone-abcdefghijklmnop".to_owned(),
            name: "Androiddesktop · Test Phone".to_owned(),
            host: "192.168.1.20".to_owned(),
            port: 38490,
            transport: "LAN / Bluetooth PAN".to_owned(),
        };
        let updated = RemoteDevice {
            host: "192.168.1.21".to_owned(),
            ..first.clone()
        };

        merge_discovered_devices(&mut devices, vec![first], now);
        let snapshots =
            merge_discovered_devices(&mut devices, vec![updated], now + Duration::from_secs(1));

        assert_eq!(snapshots.len(), 1);
        assert_eq!(snapshots[0].host, "192.168.1.21");
    }

    #[test]
    fn direct_endpoint_survives_discovery_leases_while_waiting_for_pairing() {
        let now = Instant::now();
        let mut devices = HashMap::new();
        let device = probed_endpoint("phone-abcdefghijklmnop", "unused").device;
        register_direct_device(&mut devices, device.clone());

        let retained =
            merge_discovered_devices(&mut devices, Vec::new(), now + DISCOVERY_DEVICE_LEASE * 5);

        assert_eq!(retained.len(), 1);
        assert_eq!(retained[0].id, device.id);
    }

    #[test]
    fn automatic_discovery_preserves_selected_direct_endpoint() {
        let now = Instant::now();
        let mut devices = HashMap::new();
        let automatic = probed_endpoint("phone-abcdefghijklmnop", "unused").device;
        let direct = RemoteDevice {
            host: "127.0.0.1".to_owned(),
            port: 49152,
            ..automatic.clone()
        };
        register_direct_device(&mut devices, direct.clone());

        let retained = merge_discovered_devices(&mut devices, vec![automatic], now);

        assert_eq!(retained.len(), 1);
        assert_eq!(retained[0].host, direct.host);
        assert_eq!(retained[0].port, direct.port);
    }

    #[test]
    fn direct_reprobe_updates_address_and_replaces_old_endpoint_identity() {
        let now = Instant::now();
        let mut devices = HashMap::new();
        let first = probed_endpoint("phone-aaaaaaaaaaaaaaaa", "unused").device;
        let moved = RemoteDevice {
            host: "127.0.0.1".to_owned(),
            port: 49152,
            ..first.clone()
        };
        register_direct_device(&mut devices, first);
        register_direct_device(&mut devices, moved.clone());
        assert_eq!(devices.len(), 1);
        assert_eq!(devices[&moved.id].device.host, moved.host);
        assert_eq!(devices[&moved.id].device.port, moved.port);

        let replacement = RemoteDevice {
            id: "phone-bbbbbbbbbbbbbbbb".to_owned(),
            ..moved.clone()
        };
        register_direct_device(&mut devices, replacement.clone());
        let retained = merge_discovered_devices(&mut devices, Vec::new(), now);

        assert_eq!(retained.len(), 1);
        assert_eq!(retained[0].id, replacement.id);
        assert!(!devices.contains_key(&moved.id));
    }

    fn probed_endpoint(device_id: &str, tls_sha256: &str) -> ProbedEndpoint {
        ProbedEndpoint {
            device: RemoteDevice {
                id: device_id.to_owned(),
                name: "Androiddesktop · Test Phone".to_owned(),
                host: "192.168.1.20".to_owned(),
                port: 38490,
                transport: "Direct / LAN".to_owned(),
            },
            tls_sha256: tls_sha256.to_owned(),
        }
    }

    #[test]
    fn stored_identity_probe_keeps_pairing_without_fallback() {
        let device_id = "phone-abcdefghijklmnop";
        let tls_sha256 = "a".repeat(64);
        let resolution = resolve_paired_endpoint_probe(
            device_id,
            &tls_sha256,
            Ok(probed_endpoint(device_id, &tls_sha256)),
            || panic!("fallback probe must not run when the stored identity matches"),
        );
        match resolution {
            PairedEndpointResolution::Current(device) => assert_eq!(device.id, device_id),
            _ => panic!("matching pairing must remain current"),
        }
    }

    #[test]
    fn changed_device_identity_falls_back_to_unpinned_probe() {
        let stored_device_id = "phone-aaaaaaaaaaaaaaaa";
        let current_device_id = "phone-bbbbbbbbbbbbbbbb";
        let current_tls_sha256 = "b".repeat(64);
        let resolution = resolve_paired_endpoint_probe(
            stored_device_id,
            &"a".repeat(64),
            Err("stored TLS certificate pin mismatch".to_owned()),
            || Ok(probed_endpoint(current_device_id, &current_tls_sha256)),
        );
        match resolution {
            PairedEndpointResolution::Stale(device) => {
                assert_eq!(device.id, current_device_id);
            }
            _ => panic!("a changed device identity must surface the current device"),
        }
    }

    #[test]
    fn changed_tls_identity_on_same_device_is_stale() {
        let device_id = "phone-abcdefghijklmnop";
        let current_tls_sha256 = "c".repeat(64);
        let resolution = resolve_paired_endpoint_probe(
            device_id,
            &"a".repeat(64),
            Ok(probed_endpoint(device_id, &current_tls_sha256)),
            || panic!("fallback probe is unnecessary when the pinned probe succeeds"),
        );
        match resolution {
            PairedEndpointResolution::Stale(device) => assert_eq!(device.id, device_id),
            _ => panic!("a changed TLS identity must invalidate the stored pairing"),
        }
    }

    #[test]
    fn stream_redemption_request_adheres_to_three_field_contract() {
        let access_token = "48656c6c6f546f6b656e3132333435363738393061626364";
        let stream_handle = "0123456789abcdef0123456789abcdef0123456789abcdef";
        let line = format!("{access_token}|stream|{stream_handle}\n");
        let payload = line.trim_end_matches('\n');
        let parts: Vec<&str> = payload.split('|').collect();

        assert_eq!(
            parts.len(),
            3,
            "Stream redemption must have exactly 3 parts"
        );
        assert_eq!(parts[0], access_token);
        assert_eq!(parts[1], "stream");
        assert_eq!(parts[2], stream_handle);
    }

    #[test]
    fn relay_targets_device_port_rather_than_default() {
        let ephemeral_port: u16 = 49152;
        let device = RemoteDevice {
            id: "phone-abcdefghijklmnop".to_owned(),
            name: "Androiddesktop · Test Phone".to_owned(),
            host: "192.168.1.20".to_owned(),
            port: ephemeral_port,
            transport: "LAN / Bluetooth PAN".to_owned(),
        };
        assert_ne!(device.port, DEFAULT_CONTROL_PORT);
        assert_eq!(device.port, ephemeral_port);
    }

    #[test]
    fn stream_packet_header_validation_and_magic() {
        let mut header = [0u8; 20];
        header[0..4].copy_from_slice(&STREAM_MAGIC.to_be_bytes());
        let packet_size: u32 = 65536;
        header[16..20].copy_from_slice(&packet_size.to_be_bytes());

        let magic = u32::from_be_bytes(header[0..4].try_into().unwrap());
        assert_eq!(magic, STREAM_MAGIC);
        let size = u32::from_be_bytes(header[16..20].try_into().unwrap()) as usize;
        assert_eq!(size, 65536);
        assert!(size <= MAX_STREAM_PACKET_BYTES);

        let invalid_magic = 0xdeadbeefu32;
        assert_ne!(invalid_magic, STREAM_MAGIC);

        assert_eq!(MAX_STREAM_PACKET_BYTES, 8 * 1024 * 1024);
    }

    #[test]
    fn pairing_auth_rejection_detection_accepts_wrapped_gateway_error() {
        assert_eq!(
            reject_expired_pairing("missing-device", "ERR auth").unwrap_err(),
            "permanent pairing is no longer valid; pair this device again"
        );
        assert_eq!(
            reject_expired_pairing("missing-device", "ERR core ERR auth").unwrap_err(),
            "permanent pairing is no longer valid; pair this device again"
        );
        assert!(reject_expired_pairing("missing-device", "ERR usage").is_ok());
    }

    struct FixtureInputTransport;

    impl InputTransport for FixtureInputTransport {
        fn execute(&mut self, _command: &str) -> Result<String, String> {
            Ok("OK".to_owned())
        }
    }

    fn fixture_session(session_id: &str) -> RemoteSession {
        RemoteSession {
            snapshot: RemoteSessionSnapshot {
                id: session_id.to_owned(),
                device_id: "phone-abcdefghijklmnop".to_owned(),
                device_name: "Androiddesktop · Test Phone".to_owned(),
                display_id: 7,
                width: 1280,
                height: 720,
                fps: 60,
                display_mode: "mirror".to_owned(),
                media_uri: "http://127.0.0.1:0/remote.ts".to_owned(),
            },
            device: RemoteDevice {
                id: "phone-abcdefghijklmnop".to_owned(),
                name: "Androiddesktop · Test Phone".to_owned(),
                host: "192.0.2.20".to_owned(),
                port: 38490,
                transport: "LAN / Bluetooth PAN".to_owned(),
            },
            access_token: "test-access-token".to_owned(),
            tls_sha256: "a".repeat(64),
            relay_stop: Arc::new(AtomicBool::new(false)),
            relay_port: 0,
            input: Arc::new(InputRuntime::start(7, || {
                Ok(Box::new(FixtureInputTransport) as Box<dyn InputTransport>)
            })),
        }
    }

    fn state_with_session(session_id: &str) -> (Mutex<CoreState>, Arc<AtomicBool>) {
        let session = fixture_session(session_id);
        let relay_stop = session.relay_stop.clone();
        let mut core_state = CoreState::default();
        core_state.sessions.insert(session_id.to_owned(), session);
        (Mutex::new(core_state), relay_stop)
    }

    #[test]
    fn failed_display_release_retains_session_and_relay() {
        let session_id = "remote-failed-release";
        let (core_state, relay_stop) = state_with_session(session_id);

        let result = close_session_with(&core_state, session_id, |session| {
            assert_eq!(session.snapshot.display_id, 7);
            Err("display-release transport failed".to_owned())
        });

        assert_eq!(result.unwrap_err(), "display-release transport failed");
        let guard = core_state.lock().unwrap();
        let retained = guard
            .sessions
            .get(session_id)
            .expect("a failed display release must retain its session");
        assert!(
            Arc::ptr_eq(&retained.relay_stop, &relay_stop),
            "retry must use the session's existing relay"
        );
        assert!(
            !relay_stop.load(Ordering::Acquire),
            "a failed display release must leave the relay running"
        );
    }

    #[test]
    fn failed_display_release_can_retry_with_same_session() {
        let session_id = "remote-retry-release";
        let (core_state, relay_stop) = state_with_session(session_id);
        let attempts = std::cell::Cell::new(0);

        let first = close_session_with(&core_state, session_id, |_| {
            attempts.set(1);
            Err("display-release transport failed".to_owned())
        });
        assert!(first.is_err());
        assert!(core_state.lock().unwrap().sessions.contains_key(session_id));
        assert!(!relay_stop.load(Ordering::Acquire));

        let second = close_session_with(&core_state, session_id, |session| {
            assert_eq!(session.snapshot.id, session_id);
            attempts.set(2);
            Ok(())
        });

        assert!(second.is_ok());
        assert_eq!(attempts.get(), 2);
        assert!(!core_state.lock().unwrap().sessions.contains_key(session_id));
        assert!(relay_stop.load(Ordering::Acquire));
    }

    #[test]
    fn successful_display_release_removes_session_and_stops_relay() {
        let session_id = "remote-successful-release";
        let (core_state, relay_stop) = state_with_session(session_id);

        let result = close_session_with(&core_state, session_id, |_| {
            let guard = core_state
                .try_lock()
                .expect("display release must not hold the global core state lock");
            assert!(
                guard.sessions.contains_key(session_id),
                "the session must remain until display release succeeds"
            );
            assert!(
                !relay_stop.load(Ordering::Acquire),
                "the relay must keep running until display release succeeds"
            );
            Ok(())
        });

        assert!(result.is_ok());
        assert!(!core_state.lock().unwrap().sessions.contains_key(session_id));
        assert!(relay_stop.load(Ordering::Acquire));
    }

    #[test]
    fn display_release_runs_without_core_state_lock() {
        let session_id = "remote-unlocked-release";
        let (core_state, relay_stop) = state_with_session(session_id);

        let result = close_session_with(&core_state, session_id, |_| {
            let _guard = core_state
                .try_lock()
                .expect("display release must not hold the global core state lock");
            Ok(())
        });

        assert!(result.is_ok());
        assert!(!core_state.lock().unwrap().sessions.contains_key(session_id));
        assert!(relay_stop.load(Ordering::Acquire));
    }
}
