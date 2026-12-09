use serde::Serialize;
use std::path::PathBuf;
use std::process::{Command, Output, Stdio};
use std::thread;
use std::time::{Duration, Instant};

#[cfg(windows)]
use std::os::windows::process::CommandExt;

const REMOTE_PORT_FILE: &str =
    "/sdcard/Android/data/io.github.androiddesktop/files/androiddesktop-remote.port";
const ANDROID_PACKAGE: &str = "io.github.androiddesktop";
const MAIN_ACTIVITY: &str = "io.github.androiddesktop/.MainActivity";

#[derive(Serialize)]
pub struct UsbDevice {
    pub serial: String,
    pub name: String,
    pub state: String,
    #[serde(skip)]
    transport_id: Option<String>,
}

fn adb_path() -> PathBuf {
    let name = if cfg!(windows) { "adb.exe" } else { "adb" };
    if let Ok(exe) = std::env::current_exe() {
        if let Some(dir) = exe.parent() {
            let bundled = dir.join("platform-tools").join(name);
            if bundled.is_file() {
                return bundled;
            }
        }
    }
    PathBuf::from(name)
}

fn adb_command(args: &[&str]) -> Command {
    let mut command = Command::new(adb_path());
    command.args(args);
    #[cfg(windows)]
    command.creation_flags(0x08000000);
    command
}

fn adb_output(args: &[&str]) -> Result<Output, String> {
    adb_command(args)
        .output()
        .map_err(|error| format!("ADB launch failed: {error}"))
}

fn adb_output_with_timeout(args: &[&str], timeout: Duration) -> Result<Output, String> {
    let mut child = adb_command(args)
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .map_err(|error| format!("ADB launch failed: {error}"))?;
    let deadline = Instant::now() + timeout;
    loop {
        if child
            .try_wait()
            .map_err(|error| format!("ADB wait failed: {error}"))?
            .is_some()
        {
            return child
                .wait_with_output()
                .map_err(|error| format!("ADB output failed: {error}"));
        }
        if Instant::now() >= deadline {
            child
                .kill()
                .map_err(|error| format!("ADB timeout cleanup failed: {error}"))?;
            child
                .wait()
                .map_err(|error| format!("ADB timeout wait failed: {error}"))?;
            return Err("ADB command timed out".to_owned());
        }
        thread::sleep(Duration::from_millis(50));
    }
}

fn adb_stdout(output: Output) -> Result<String, String> {
    if !output.status.success() {
        return Err(format!(
            "ADB failed: {}",
            String::from_utf8_lossy(&output.stderr).trim()
        ));
    }
    Ok(String::from_utf8_lossy(&output.stdout).trim().to_owned())
}

fn adb(args: &[&str]) -> Result<String, String> {
    adb_stdout(adb_output(args)?)
}

fn parse_pidof(status: Option<i32>, stdout: &str, stderr: &str) -> Result<bool, String> {
    let stdout = stdout.trim();
    let stderr = stderr.trim();
    match status {
        Some(0)
            if !stdout.is_empty()
                && stdout
                    .split_whitespace()
                    .all(|pid| pid.parse::<u32>().is_ok_and(|pid| pid > 0)) =>
        {
            Ok(true)
        }
        Some(1) if stdout.is_empty() && stderr.is_empty() => Ok(false),
        _ => Err(format!(
            "ADB pidof failed (status {status:?}): {}",
            if stderr.is_empty() { stdout } else { stderr }
        )),
    }
}

fn androiddesktop_running(serial: &str) -> Result<bool, String> {
    let output = adb_output_with_timeout(
        &["-s", serial, "shell", "pidof", ANDROID_PACKAGE],
        Duration::from_secs(5),
    )?;
    parse_pidof(
        output.status.code(),
        &String::from_utf8_lossy(&output.stdout),
        &String::from_utf8_lossy(&output.stderr),
    )
}

fn start_androiddesktop(serial: &str) -> Result<(), String> {
    let output = adb_output_with_timeout(
        &[
            "-s",
            serial,
            "shell",
            "am",
            "start",
            "-W",
            "--user",
            "current",
            "-n",
            MAIN_ACTIVITY,
        ],
        Duration::from_secs(20),
    )?;
    parse_activity_start(
        output.status.success(),
        &String::from_utf8_lossy(&output.stdout),
        &String::from_utf8_lossy(&output.stderr),
    )
}

fn parse_activity_start(success: bool, stdout: &str, stderr: &str) -> Result<(), String> {
    let reported_error = stdout.lines().map(str::trim).any(|line| {
        line.starts_with("Error") || line == "Status: timeout" || line == "Status: error"
    });
    if success && !reported_error {
        return Ok(());
    }
    let detail = match (stdout.trim(), stderr.trim()) {
        ("", "") => "ADB command failed".to_owned(),
        ("", stderr) => stderr.to_owned(),
        (stdout, "") => stdout.to_owned(),
        (stdout, stderr) => format!("{stdout}\n{stderr}"),
    };
    Err(format!("Androiddesktop start failed: {detail}"))
}

fn ensure_selected_app_running(
    serial: &str,
    state: &str,
    process_running: impl FnOnce(&str) -> Result<bool, String>,
    start: impl FnOnce(&str) -> Result<(), String>,
) -> Result<bool, String> {
    if state != "device" {
        return Err(format!("USB device is {state}"));
    }
    if process_running(serial)? {
        return Ok(false);
    }
    start(serial)?;
    Ok(true)
}

pub fn devices() -> Result<Vec<UsbDevice>, String> {
    let output = adb(&["devices", "-l"])?;
    Ok(output
        .lines()
        .skip(1)
        .filter_map(|line| {
            let fields: Vec<_> = line.split_whitespace().collect();
            if fields.len() < 2
                || fields[0].starts_with("emulator-")
                || fields[0].contains("adb-tls-connect")
            {
                return None;
            }
            // Wireless debugging serials are IP:port; they forward and shell
            // exactly like a USB serial, so the same native-resolution session
            // works over Wi-Fi.
            let name = fields
                .iter()
                .find_map(|field| field.strip_prefix("model:"))
                .unwrap_or(fields[0])
                .replace('_', " ");
            Some(UsbDevice {
                serial: fields[0].to_owned(),
                name,
                state: fields[1].to_owned(),
                transport_id: fields
                    .iter()
                    .find_map(|field| field.strip_prefix("transport_id:"))
                    .map(str::to_owned),
            })
        })
        .collect())
}

pub struct Forward {
    serial: String,
    port: u16,
    remote_port: u16,
    transport_id: Option<String>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ForwardKey {
    serial: String,
    port: u16,
    remote_port: u16,
    transport_id: Option<String>,
}

impl Forward {
    pub fn create(serial: &str) -> Result<Self, String> {
        let device = devices()?
            .into_iter()
            .find(|device| device.serial == serial)
            .ok_or_else(|| "USB device not found".to_owned())?;
        ensure_selected_app_running(
            serial,
            &device.state,
            androiddesktop_running,
            start_androiddesktop,
        )?;
        let remote_port = match adb(&["-s", serial, "shell", "cat", REMOTE_PORT_FILE]) {
            Ok(value) => value
                .trim()
                .parse::<u16>()
                .ok()
                .filter(|port| *port != 0)
                .ok_or_else(|| "invalid Androiddesktop remote port".to_owned())?,
            Err(_) => super::DEFAULT_CONTROL_PORT,
        };
        let remote = format!("tcp:{remote_port}");
        let result = adb(&["-s", serial, "forward", "tcp:0", &remote])?;
        let port = result
            .trim()
            .parse::<u16>()
            .ok()
            .filter(|port| *port != 0)
            .ok_or_else(|| "ADB did not return a local forward port".to_owned())?;
        Ok(Self {
            serial: serial.to_owned(),
            port,
            remote_port,
            transport_id: device.transport_id,
        })
    }

    pub fn port(&self) -> u16 {
        self.port
    }

    pub fn identity(&self) -> (String, Option<String>) {
        (self.serial.clone(), self.transport_id.clone())
    }

    pub fn key(&self) -> ForwardKey {
        ForwardKey {
            serial: self.serial.clone(),
            port: self.port,
            remote_port: self.remote_port,
            transport_id: self.transport_id.clone(),
        }
    }

    pub fn update_transport_id(&mut self, transport_id: Option<String>) {
        self.transport_id = transport_id;
    }
}

fn ensure_forward_with(
    key: &ForwardKey,
    device: &UsbDevice,
    listing: &str,
    restore: impl FnOnce(&str, &str, &str) -> Result<(), String>,
) -> Result<Option<String>, String> {
    if device.serial != key.serial {
        return Err("USB device not found".to_owned());
    }
    if device.state != "device" {
        return Err(format!("USB device is {}", device.state));
    }
    let local = format!("tcp:{}", key.port);
    let remote = format!("tcp:{}", key.remote_port);
    if !forward_is_listed(key, listing) {
        restore(&key.serial, &local, &remote)?;
    }
    Ok(device.transport_id.clone())
}

fn forward_is_listed(key: &ForwardKey, listing: &str) -> bool {
    let local = format!("tcp:{}", key.port);
    let remote = format!("tcp:{}", key.remote_port);
    listing.lines().any(|line| {
        let mut fields = line.split_whitespace();
        fields.next() == Some(key.serial.as_str())
            && fields.next() == Some(local.as_str())
            && fields.next() == Some(remote.as_str())
            && fields.next().is_none()
    })
}

pub fn ensure_forward(key: &ForwardKey) -> Result<Option<String>, String> {
    let device = devices()?
        .into_iter()
        .find(|device| device.serial == key.serial)
        .ok_or_else(|| "USB device not found".to_owned())?;
    let listing = adb(&["forward", "--list"])?;
    ensure_forward_with(key, &device, &listing, |serial, local, remote| {
        adb(&["-s", serial, "forward", "--no-rebind", local, remote]).map(|_| ())
    })
}

pub fn transport_gone(serial: &str, transport_id: Option<&str>) -> bool {
    let Ok(devices) = devices() else { return false };
    match devices.into_iter().find(|device| device.serial == serial) {
        None => true,
        Some(device) => {
            device.state == "offline"
                || matches!(
                    (transport_id, device.transport_id.as_deref()),
                    (Some(previous), Some(current)) if previous != current
                )
        }
    }
}

impl Drop for Forward {
    fn drop(&mut self) {
        let key = self.key();
        if adb(&["forward", "--list"]).is_ok_and(|listing| forward_is_listed(&key, &listing)) {
            let local = format!("tcp:{}", self.port);
            let _ = adb(&["-s", &self.serial, "forward", "--remove", &local]);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::RefCell;

    #[test]
    fn selected_authorized_usb_device_starts_only_a_missing_main_process() {
        let calls = RefCell::new(Vec::new());
        let started = ensure_selected_app_running(
            "selected-serial",
            "device",
            |serial| {
                calls.borrow_mut().push(format!("pidof:{serial}"));
                Ok(false)
            },
            |serial| {
                calls.borrow_mut().push(format!("start:{serial}"));
                Ok(())
            },
        )
        .unwrap();
        assert!(started);
        assert_eq!(
            calls.into_inner(),
            ["pidof:selected-serial", "start:selected-serial"]
        );

        let started = ensure_selected_app_running(
            "selected-serial",
            "device",
            |_| Ok(true),
            |_| panic!("a running app must not be started again"),
        )
        .unwrap();
        assert!(!started);
    }

    #[test]
    fn unauthorized_or_indeterminate_process_state_never_starts_the_app() {
        for state in ["unauthorized", "offline"] {
            let error = ensure_selected_app_running(
                "selected-serial",
                state,
                |_| panic!("unusable device must not be queried"),
                |_| panic!("unusable device must not be started"),
            )
            .unwrap_err();
            assert_eq!(error, format!("USB device is {state}"));
        }
        let error = ensure_selected_app_running(
            "selected-serial",
            "device",
            |_| Err("pidof failed".to_owned()),
            |_| panic!("unknown process state must not be started"),
        )
        .unwrap_err();
        assert_eq!(error, "pidof failed");
    }

    #[test]
    fn pidof_requires_positive_pids_or_a_clean_not_running_exit() {
        assert_eq!(parse_pidof(Some(0), "123 456\n", ""), Ok(true));
        assert_eq!(parse_pidof(Some(1), "", ""), Ok(false));
        assert!(parse_pidof(Some(1), "", "device offline").is_err());
        assert!(parse_pidof(Some(0), "", "").is_err());
        assert!(parse_pidof(Some(0), "not-a-pid", "").is_err());
    }

    #[test]
    fn activity_start_surfaces_android_errors_even_when_written_to_stdout() {
        assert!(parse_activity_start(true, "Status: ok\n", "").is_ok());
        assert!(
            parse_activity_start(
                false,
                "Error type 3\nError: Activity class does not exist",
                ""
            )
            .unwrap_err()
            .contains("Activity class does not exist")
        );
        assert!(parse_activity_start(true, "Status: timeout\n", "").is_err());
    }

    #[test]
    fn pairing_restores_only_a_missing_forward_for_the_selected_usb_device() {
        let key = ForwardKey {
            serial: "selected-serial".to_owned(),
            port: 63766,
            remote_port: 38490,
            transport_id: Some("1".to_owned()),
        };
        let device = UsbDevice {
            serial: "selected-serial".to_owned(),
            name: "phone".to_owned(),
            state: "device".to_owned(),
            transport_id: Some("2".to_owned()),
        };

        let current = ensure_forward_with(
            &key,
            &device,
            "selected-serial tcp:63766 tcp:38490\n",
            |_, _, _| panic!("a live forward must be retained"),
        )
        .unwrap();
        assert_eq!(current.as_deref(), Some("2"));

        let calls = RefCell::new(Vec::new());
        let current = ensure_forward_with(&key, &device, "", |serial, local, remote| {
            calls
                .borrow_mut()
                .push((serial.to_owned(), local.to_owned(), remote.to_owned()));
            Ok(())
        })
        .unwrap();
        assert_eq!(current.as_deref(), Some("2"));
        assert_eq!(
            calls.into_inner(),
            [(
                "selected-serial".to_owned(),
                "tcp:63766".to_owned(),
                "tcp:38490".to_owned()
            )]
        );

        let conflict = ensure_forward_with(
            &key,
            &device,
            "selected-serial tcp:63766 tcp:9999\n",
            |_, _, _| Err("cannot rebind existing socket".to_owned()),
        )
        .unwrap_err();
        assert_eq!(conflict, "cannot rebind existing socket");
        assert!(!forward_is_listed(
            &key,
            "selected-serial tcp:63766 tcp:9999\n"
        ));

        let offline = UsbDevice {
            state: "offline".to_owned(),
            ..device
        };
        assert!(
            ensure_forward_with(&key, &offline, "", |_, _, _| {
                panic!("an offline device must not be forwarded")
            })
            .is_err()
        );
    }
}
