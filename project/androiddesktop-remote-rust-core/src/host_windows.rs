use serde::Serialize;
use std::collections::HashMap;
use std::sync::{
    Arc, Mutex, OnceLock,
    atomic::{AtomicBool, AtomicU64, Ordering},
};

#[derive(Clone, Serialize)]
pub struct HostWindow {
    pub id: u64,
    pub title: String,
    pub width: u32,
    pub height: u32,
}
#[derive(Clone, Serialize)]
pub struct HostWindowStatus {
    pub share_id: String,
    pub running: bool,
    pub device_id: String,
    pub window_id: u64,
    pub error: String,
}
struct Share {
    status: HostWindowStatus,
    stop: Arc<AtomicBool>,
}
static SHARES: OnceLock<Mutex<HashMap<String, Share>>> = OnceLock::new();
static NEXT_ID: AtomicU64 = AtomicU64::new(1);

#[cfg(any(target_os = "windows", target_os = "linux", target_os = "macos"))]
#[path = "host_capture.rs"]
mod host_capture;

fn shares() -> &'static Mutex<HashMap<String, Share>> {
    SHARES.get_or_init(|| Mutex::new(HashMap::new()))
}

#[cfg(any(target_os = "windows", target_os = "linux", target_os = "macos"))]
fn find_window(id: u64) -> Result<xcap::Window, String> {
    xcap::Window::all()
        .map_err(|e| e.to_string())?
        .into_iter()
        .find(|w| w.id().ok().map(u64::from) == Some(id))
        .ok_or_else(|| format!("window {id} is no longer available"))
}
#[cfg(any(target_os = "windows", target_os = "linux", target_os = "macos"))]
pub fn list_host_windows() -> Result<Vec<HostWindow>, String> {
    let mut result = Vec::new();
    for w in xcap::Window::all().map_err(|e| e.to_string())? {
        if w.is_minimized().unwrap_or(true) {
            continue;
        }
        if let (Ok(id), Ok(title), Ok(width), Ok(height)) =
            (w.id(), w.title(), w.width(), w.height())
        {
            if !title.trim().is_empty() && width > 0 && height > 0 {
                result.push(HostWindow {
                    id: id.into(),
                    title,
                    width,
                    height,
                });
            }
        }
    }
    Ok(result)
}
#[cfg(not(any(target_os = "windows", target_os = "linux", target_os = "macos")))]
pub fn list_host_windows() -> Result<Vec<HostWindow>, String> {
    Err("host window sharing is unavailable on this platform".into())
}

pub fn host_window_status() -> Vec<HostWindowStatus> {
    shares()
        .lock()
        .unwrap()
        .values()
        .map(|s| s.status.clone())
        .collect()
}
pub fn stop_host_window(share_id: &str) -> Result<HostWindowStatus, String> {
    let mut guard = shares()
        .lock()
        .map_err(|_| "host window state unavailable".to_string())?;
    let share = guard
        .get_mut(share_id)
        .ok_or_else(|| "host window share not found".to_string())?;
    share.stop.store(true, Ordering::Relaxed);
    share.status.running = false;
    Ok(share.status.clone())
}
pub fn start_host_window(device_id: &str, window_id: u64) -> Result<HostWindowStatus, String> {
    let window = list_host_windows()?
        .into_iter()
        .find(|w| w.id == window_id)
        .ok_or_else(|| "host window not found".to_string())?;
    let device = super::discovered_device(device_id)?;
    let paired =
        super::paired_device_for(device_id)?.ok_or_else(|| "pairing required".to_string())?;
    let mut guard = shares()
        .lock()
        .map_err(|_| "host window state unavailable".to_string())?;
    if guard.values().any(|s| {
        s.status.running && s.status.device_id == device_id && s.status.window_id == window_id
    }) {
        return Err("window is already shared with this device".into());
    }
    let share_id = format!(
        "host-{}-{}",
        std::process::id(),
        NEXT_ID.fetch_add(1, Ordering::Relaxed)
    );
    let status = HostWindowStatus {
        share_id: share_id.clone(),
        running: true,
        device_id: device_id.into(),
        window_id,
        error: String::new(),
    };
    let stop = Arc::new(AtomicBool::new(false));
    guard.insert(
        share_id.clone(),
        Share {
            status: status.clone(),
            stop: stop.clone(),
        },
    );
    drop(guard);
    std::thread::spawn(move || {
        let result = run_share(&device, &paired, &window, &share_id, &stop);
        if let Ok(mut guard) = shares().lock() {
            if let Some(share) = guard.get_mut(&share_id) {
                share.status.running = false;
                if let Err(error) = result {
                    if !stop.load(Ordering::Relaxed) {
                        share.status.error = error;
                    }
                }
            }
        }
    });
    Ok(status)
}

#[cfg(any(target_os = "windows", target_os = "linux", target_os = "macos"))]
fn run_share(
    device: &super::RemoteDevice,
    paired: &super::PairedDevice,
    window: &HostWindow,
    share_id: &str,
    stop: &AtomicBool,
) -> Result<(), String> {
    use base64::Engine;
    use std::io::Write;
    let (mut stream, _) = super::connect_tls_host(device, device.port, Some(&paired.tls_sha256))?;
    let title = base64::engine::general_purpose::URL_SAFE_NO_PAD.encode(window.title.as_bytes());
    writeln!(
        stream,
        "ADREMOTE/5|{}|host-window|{}|{}|{}|{}",
        paired.access_token, share_id, title, window.width, window.height
    )
    .map_err(|e| e.to_string())?;
    stream.flush().map_err(|e| e.to_string())?;
    let response = super::read_line_limited(&mut stream, 4096)?;
    if response != "OK host-window" {
        return Err(format!("host window request rejected: {response}"));
    }
    let mut capture = host_capture::Capture::new(window.id)?;
    let mut poll_command = "poll|cpu";
    let mut frame_size = (window.width, window.height);
    let mut logical_size = frame_size;
    while !stop.load(Ordering::Relaxed) {
        let started = std::time::Instant::now();
        writeln!(stream, "{poll_command}").map_err(|e| e.to_string())?;
        stream.flush().map_err(|e| e.to_string())?;
        let command = super::read_line_limited(&mut stream, 4096)?;
        if poll_command == "poll|cpu" && command == "ERR usage poll" {
            poll_command = "poll";
            continue;
        }
        if let Some(rate) = command.strip_prefix("rate|") {
            capture.set_rate(host_capture::Rate::parse(rate)?);
        } else if command != "idle" {
            platform::event(window.id, &command, frame_size, logical_size)?;
        }
        if let Some(frame) = capture.poll()? {
            let (width, height) = frame.pixels;
            frame_size = frame.pixels;
            logical_size = frame.logical;
            let bytes = frame.jpeg;
            writeln!(stream, "image|{width}|{height}|{}", bytes.len())
                .map_err(|e| e.to_string())?;
            stream
                .write_all(&bytes)
                .and_then(|_| stream.flush())
                .map_err(|e| e.to_string())?;
            let reply = super::read_line_limited(&mut stream, 4096)?;
            if reply != "OK" {
                return Err(format!("host window frame rejected: {reply}"));
            }
        }
        if let Some(wait) = std::time::Duration::from_millis(16).checked_sub(started.elapsed()) {
            std::thread::sleep(wait);
        }
    }
    Ok(())
}
#[cfg(not(any(target_os = "windows", target_os = "linux", target_os = "macos")))]
fn run_share(
    _: &super::RemoteDevice,
    _: &super::PairedDevice,
    _: &HostWindow,
    _: &str,
    _: &AtomicBool,
) -> Result<(), String> {
    Err("host window sharing is unavailable on this platform".into())
}

#[cfg(target_os = "windows")]
#[path = "host_windows_win.rs"]
mod platform;
#[cfg(target_os = "linux")]
#[path = "host_windows_x11.rs"]
mod platform;
#[cfg(target_os = "macos")]
#[path = "host_windows_mac.rs"]
mod platform;
