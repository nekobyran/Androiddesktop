//! Ordered remote pointer, scroll, and keyboard input on one owned connection.

use serde::{Deserialize, Serialize};
use std::collections::{HashMap, VecDeque};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Condvar, Mutex};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

#[derive(Clone, Copy, Debug, Default, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct InputModifiers {
    pub shift: bool,
    pub control: bool,
    pub alt: bool,
    pub meta: bool,
    pub caps_lock: bool,
    pub num_lock: bool,
}

#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub enum PointerPhase {
    Down,
    Up,
    Move,
    Cancel,
    HoverEnter,
    HoverMove,
    HoverExit,
}

impl PointerPhase {
    fn wire_action(self) -> &'static str {
        match self {
            Self::Down => "DOWN",
            Self::Up => "UP",
            Self::Move => "MOVE",
            Self::Cancel => "CANCEL",
            Self::HoverEnter => "HOVER_ENTER",
            Self::HoverMove => "HOVER_MOVE",
            Self::HoverExit => "HOVER_EXIT",
        }
    }
}

#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PointerEvent {
    pub phase: PointerPhase,
    pub x: i32,
    pub y: i32,
    pub buttons: i32,
    #[serde(rename = "changedButton")]
    pub action_button: i32,
    pub modifiers: InputModifiers,
}

#[derive(Clone, Copy, Debug, Deserialize, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ScrollEvent {
    pub x: i32,
    pub y: i32,
    pub horizontal: f64,
    pub vertical: f64,
    pub buttons: i32,
    pub modifiers: InputModifiers,
}

#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub enum KeyboardPhase {
    Down,
    Up,
    Repeat,
}

#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct KeyboardEvent {
    pub phase: KeyboardPhase,
    pub physical_key: u32,
    pub logical_key: u64,
    pub modifiers: InputModifiers,
}

#[derive(Clone, Copy, Debug, Deserialize, PartialEq, Serialize)]
#[serde(tag = "type", content = "event", rename_all = "camelCase")]
pub enum InputEvent {
    Pointer(PointerEvent),
    Scroll(ScrollEvent),
    Keyboard(KeyboardEvent),
}

pub fn android_meta_state(modifiers: &InputModifiers) -> i32 {
    (i32::from(modifiers.shift))
        | (i32::from(modifiers.alt) << 1)
        | (i32::from(modifiers.control) << 12)
        | (i32::from(modifiers.meta) << 16)
        | (i32::from(modifiers.caps_lock) << 20)
        | (i32::from(modifiers.num_lock) << 21)
}

pub fn scroll_axes(horizontal: f64, vertical: f64) -> (f64, f64) {
    (-horizontal / 48.0, -vertical / 48.0)
}

fn keyboard_hid_keycode(usage: u32) -> Option<i32> {
    let keycode = match usage {
        0x04..=0x1d => (usage - 0x04) as i32 + 29,
        0x1e..=0x26 => (usage - 0x1e) as i32 + 8,
        0x27 => 7,
        0x28 => 66,
        0x29 => 111,
        0x2a => 67,
        0x2b => 61,
        0x2c => 62,
        0x2d => 69,
        0x2e => 70,
        0x2f => 71,
        0x30 => 72,
        0x31 => 73,
        0x33 => 74,
        0x34 => 75,
        0x35 => 68,
        0x36 => 55,
        0x37 => 56,
        0x38 => 76,
        0x39 => 115,
        0x3a..=0x45 => (usage - 0x3a) as i32 + 131,
        0x46 => 120,
        0x47 => 116,
        0x48 => 121,
        0x49 => 124,
        0x4a => 122, // Android MOVE_HOME, never the Android launcher HOME.
        0x4b => 92,
        0x4c => 112,
        0x4d => 123,
        0x4e => 93,
        0x4f => 22,
        0x50 => 21,
        0x51 => 20,
        0x52 => 19,
        0x53 => 143,
        0x54 => 154,
        0x55 => 155,
        0x56 => 156,
        0x57 => 157,
        0x58 => 160,
        0x59..=0x61 => (usage - 0x59) as i32 + 145,
        0x62 => 144,
        0x63 => 158,
        0x65 => 82,
        0x66 => 26,
        0x67 => 161,
        0xe0 => 113,
        0xe1 => 59,
        0xe2 => 57,
        0xe3 => 117,
        0xe4 => 114,
        0xe5 => 60,
        0xe6 => 58,
        0xe7 => 118,
        _ => return None,
    };
    Some(keycode)
}

fn consumer_hid_keycode(usage: u32) -> Option<i32> {
    Some(match usage {
        0x30 => 26,
        0xb0 => 126,
        0xb1 => 127,
        0xb2 => 130,
        0xb3 => 90,
        0xb4 => 89,
        0xb5 => 87,
        0xb6 => 88,
        0xb7 => 86,
        0xb8 => 129,
        0xcd => 85,
        0xe2 => 164,
        0xe9 => 24,
        0xea => 25,
        _ => return None,
    })
}

fn ascii_keycode(logical: u64) -> Option<i32> {
    let ascii = u8::try_from(logical).ok()?;
    Some(match ascii {
        b'a'..=b'z' => (ascii - b'a') as i32 + 29,
        b'A'..=b'Z' => (ascii - b'A') as i32 + 29,
        b'1'..=b'9' => (ascii - b'1') as i32 + 8,
        b'0' => 7,
        b'!' => 8,
        b'@' => 9,
        b'#' => 10,
        b'$' => 11,
        b'%' => 12,
        b'^' => 13,
        b'&' => 14,
        b'*' => 15,
        b'(' => 16,
        b')' => 7,
        b' ' => 62,
        b',' | b'<' => 55,
        b'.' | b'>' => 56,
        b'/' | b'?' => 76,
        b';' | b':' => 74,
        b'\'' | b'"' => 75,
        b'[' | b'{' => 71,
        b']' | b'}' => 72,
        b'\\' | b'|' => 73,
        b'-' | b'_' => 69,
        b'=' | b'+' => 70,
        b'`' | b'~' => 68,
        _ => return None,
    })
}

/// Convert a USB HID physical usage into an Android KeyEvent key code.
/// ASCII logical keys are supported when physical identification is absent.
/// Unicode text (including CJK) needs a separate text protocol and is unsupported.
pub fn android_keycode(physical_key: u32, logical_key: u64) -> Result<i32, String> {
    let mapped = match physical_key >> 16 {
        0x0007 => keyboard_hid_keycode(physical_key & 0xffff),
        0x000c => consumer_hid_keycode(physical_key & 0xffff),
        0 if physical_key == 0 => ascii_keycode(logical_key),
        _ => None,
    };
    mapped.ok_or_else(|| {
        format!(
            "unsupported key physicalKey={physical_key:#x} logicalKey={logical_key:#x}; Unicode text injection is unsupported"
        )
    })
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
struct KeyboardWireEvent {
    action: i32,
    key_code: i32,
    meta_state: i32,
    repeat_count: u32,
}

#[derive(Default)]
struct KeyboardRepeatTracker {
    counts: HashMap<i32, u32>,
}

impl KeyboardRepeatTracker {
    fn new() -> Self {
        Self::default()
    }

    fn track(&mut self, event: &KeyboardEvent) -> Result<KeyboardWireEvent, String> {
        let key_code = android_keycode(event.physical_key, event.logical_key)?;
        let (action, repeat_count) = match event.phase {
            KeyboardPhase::Down => {
                self.counts.insert(key_code, 0);
                (0, 0)
            }
            KeyboardPhase::Repeat => {
                let count = self.counts.entry(key_code).or_insert(0);
                *count = count.saturating_add(1);
                (0, *count)
            }
            KeyboardPhase::Up => {
                self.counts.remove(&key_code);
                (1, 0)
            }
        };
        Ok(KeyboardWireEvent {
            action,
            key_code,
            meta_state: android_meta_state(&event.modifiers),
            repeat_count,
        })
    }

    fn clear(&mut self) {
        self.counts.clear();
    }
}

#[derive(Clone, Debug, PartialEq)]
enum InputCommand {
    Event(InputEvent),
    Release { ticket: u64 },
}

fn append_command(commands: &mut VecDeque<InputCommand>, command: InputCommand) {
    let InputCommand::Event(InputEvent::Pointer(incoming)) = &command else {
        commands.push_back(command);
        return;
    };
    if !matches!(incoming.phase, PointerPhase::Move | PointerPhase::HoverMove) {
        commands.push_back(command);
        return;
    }
    if let Some(InputCommand::Event(InputEvent::Pointer(previous))) = commands.back_mut()
        && previous.phase == incoming.phase
        && previous.buttons == incoming.buttons
        && previous.action_button == incoming.action_button
        && previous.modifiers == incoming.modifiers
    {
        *previous = *incoming;
        return;
    }
    commands.push_back(command);
}

#[cfg(test)]
struct InputQueue {
    commands: Mutex<VecDeque<InputCommand>>,
}

#[cfg(test)]
impl InputQueue {
    fn new() -> Self {
        Self {
            commands: Mutex::new(VecDeque::new()),
        }
    }

    fn enqueue(&self, command: InputCommand) {
        append_command(&mut self.commands.lock().unwrap(), command);
    }
}

const INPUT_HEARTBEAT_INTERVAL: Duration = Duration::from_secs(4);

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum InputWake {
    Idle,
    Command,
    Heartbeat,
}

struct InputScheduler {
    next_heartbeat: Instant,
}

impl InputScheduler {
    fn new(now: Instant) -> Self {
        Self {
            next_heartbeat: now + INPUT_HEARTBEAT_INTERVAL,
        }
    }

    fn select(&self, has_commands: bool, now: Instant) -> InputWake {
        if now >= self.next_heartbeat {
            InputWake::Heartbeat
        } else if has_commands {
            InputWake::Command
        } else {
            InputWake::Idle
        }
    }

    fn heartbeat_sent(&mut self, now: Instant) {
        self.next_heartbeat = now + INPUT_HEARTBEAT_INTERVAL;
    }
}

/// One authenticated connection owned by the calling remote display session.
/// Network framing, TLS, pairing credentials and control prefixes belong to
/// the transport implementation, not this input queue.
pub trait InputTransport: Send {
    fn execute(&mut self, command: &str) -> Result<String, String>;
}

enum ReleaseStatus {
    Pending,
    Finished(Result<(), String>),
}

struct RuntimeState {
    commands: VecDeque<InputCommand>,
    releases: HashMap<u64, ReleaseStatus>,
    errors: VecDeque<String>,
    next_ticket: u64,
    closed: bool,
    shutdown: bool,
    reconnecting: bool,
}

impl RuntimeState {
    fn new() -> Self {
        Self {
            commands: VecDeque::new(),
            releases: HashMap::new(),
            errors: VecDeque::new(),
            next_ticket: 1,
            closed: false,
            shutdown: false,
            reconnecting: false,
        }
    }

    fn close(&mut self, reason: &str) {
        self.closed = true;
        self.fail_pending(reason);
    }

    fn fail_pending(&mut self, reason: &str) {
        self.commands.clear();
        for release in self.releases.values_mut() {
            if matches!(release, ReleaseStatus::Pending) {
                *release = ReleaseStatus::Finished(Err(reason.to_owned()));
            }
        }
    }
}

struct RuntimeShared {
    state: Mutex<RuntimeState>,
    changed: Condvar,
    media_disconnect_generation: Arc<AtomicU64>,
}

/// Input commands are accepted synchronously and delivered by one serial
/// worker. An enqueue result reports queue admission only, not remote ACK.
pub struct InputRuntime {
    shared: Arc<RuntimeShared>,
    worker: Mutex<Option<JoinHandle<()>>>,
}

impl InputRuntime {
    pub fn start<F>(display_id: i32, connector: F) -> Self
    where
        F: FnMut() -> Result<Box<dyn InputTransport>, String> + Send + 'static,
    {
        let shared = Arc::new(RuntimeShared {
            state: Mutex::new(RuntimeState::new()),
            changed: Condvar::new(),
            media_disconnect_generation: Arc::new(AtomicU64::new(0)),
        });
        let worker_shared = Arc::clone(&shared);
        let worker = thread::spawn(move || input_worker(display_id, worker_shared, connector));
        Self {
            shared,
            worker: Mutex::new(Some(worker)),
        }
    }

    pub fn enqueue(&self, event: InputEvent) -> Result<(), String> {
        if let InputEvent::Keyboard(keyboard) = &event {
            android_keycode(keyboard.physical_key, keyboard.logical_key)?;
        }
        let mut state = self.shared.state.lock().unwrap();
        if state.closed {
            return Err("input session closed".to_owned());
        }
        if state.reconnecting {
            return Err("input session reconnecting".to_owned());
        }
        append_command(&mut state.commands, InputCommand::Event(event));
        self.shared.changed.notify_all();
        Ok(())
    }

    pub fn release_input(&self) -> Result<u64, String> {
        let mut state = self.shared.state.lock().unwrap();
        if state.closed {
            return Err("input session closed".to_owned());
        }
        if state.reconnecting {
            return Err("input session reconnecting".to_owned());
        }
        let ticket = state.next_ticket;
        state.next_ticket += 1;
        state.releases.insert(ticket, ReleaseStatus::Pending);
        state.commands.push_back(InputCommand::Release { ticket });
        self.shared.changed.notify_all();
        Ok(ticket)
    }

    /// Block the caller's background waiting thread until a specific release
    /// has its own ACK, fails, or reaches the given timeout.
    pub fn wait_input_release(&self, ticket: u64, timeout: Duration) -> Result<(), String> {
        let deadline = Instant::now() + timeout;
        let mut state = self.shared.state.lock().unwrap();
        loop {
            match state.releases.get(&ticket) {
                Some(ReleaseStatus::Finished(result)) => {
                    let result = result.clone();
                    state.releases.remove(&ticket);
                    return result;
                }
                None => return Err(format!("unknown input release ticket {ticket}")),
                Some(ReleaseStatus::Pending) if state.closed => {
                    return Err("input session closed before release ACK".to_owned());
                }
                Some(ReleaseStatus::Pending) => {}
            }
            let remaining = deadline.saturating_duration_since(Instant::now());
            if remaining.is_zero() {
                return Err(format!("timed out waiting for release ticket {ticket}"));
            }
            let (next, _) = self.shared.changed.wait_timeout(state, remaining).unwrap();
            state = next;
        }
    }

    /// Wait until a worker error or closure is observable, then drain errors.
    pub fn input_errors(&self, timeout: Duration) -> (Vec<String>, bool) {
        let state = self.shared.state.lock().unwrap();
        let (mut state, _) = self
            .shared
            .changed
            .wait_timeout_while(state, timeout, |state| {
                state.errors.is_empty() && !state.closed
            })
            .unwrap();
        (state.errors.drain(..).collect(), state.closed)
    }

    pub(crate) fn media_disconnect_generation(&self) -> Arc<AtomicU64> {
        Arc::clone(&self.shared.media_disconnect_generation)
    }

    pub fn shutdown(&self) -> Result<(), String> {
        {
            let mut state = self.shared.state.lock().unwrap();
            state.shutdown = true;
            state.close("input runtime shut down before release ACK");
            self.shared.changed.notify_all();
        }
        let worker = self.worker.lock().unwrap().take();
        if let Some(worker) = worker {
            worker
                .join()
                .map_err(|_| "input worker thread panicked".to_owned())?;
        }
        Ok(())
    }
}

impl Drop for InputRuntime {
    fn drop(&mut self) {
        let _ = self.shutdown();
    }
}

fn wire_command(
    display_id: i32,
    event: InputEvent,
    keyboard: &mut KeyboardRepeatTracker,
) -> Result<String, String> {
    match event {
        InputEvent::Pointer(event) => Ok(format!(
            "pointer|{display_id}|{}|{}|{}|{}|{}|{}",
            event.phase.wire_action(),
            event.x,
            event.y,
            event.buttons,
            event.action_button,
            android_meta_state(&event.modifiers)
        )),
        InputEvent::Scroll(event) => {
            let (horizontal, vertical) = scroll_axes(event.horizontal, event.vertical);
            Ok(format!(
                "scroll|{display_id}|{}|{}|{horizontal}|{vertical}|{}|{}",
                event.x,
                event.y,
                event.buttons,
                android_meta_state(&event.modifiers)
            ))
        }
        InputEvent::Keyboard(event) => {
            let event = keyboard.track(&event)?;
            Ok(format!(
                "keyboard|{display_id}|{}|{}|{}|{}",
                event.action, event.key_code, event.meta_state, event.repeat_count
            ))
        }
    }
}

enum InputFailure {
    Connection(String),
    Rejected(String),
}

fn execute_checked(transport: &mut dyn InputTransport, command: &str) -> Result<(), InputFailure> {
    let response = transport
        .execute(command)
        .map_err(InputFailure::Connection)?;
    let response = response.trim();
    if response == "OK" || response.starts_with("OK ") {
        Ok(())
    } else {
        Err(InputFailure::Rejected(format!(
            "remote rejected {command}: {response}"
        )))
    }
}

fn publish_input_failure(shared: &RuntimeShared, error: String) {
    let mut state = shared.state.lock().unwrap();
    if !state.closed {
        state.errors.push_back(error.clone());
        state.close(&error);
    }
    shared.changed.notify_all();
}

fn publish_input_disconnect(shared: &RuntimeShared, error: String) {
    let mut state = shared.state.lock().unwrap();
    if !state.closed {
        if !state.reconnecting {
            state.errors.push_back(error.clone());
            shared
                .media_disconnect_generation
                .fetch_add(1, Ordering::AcqRel);
        }
        state.reconnecting = true;
        state.fail_pending(&error);
    }
    shared.changed.notify_all();
}

fn wait_to_reconnect(shared: &RuntimeShared) -> bool {
    let state = shared.state.lock().unwrap();
    let (state, _) = shared
        .changed
        .wait_timeout_while(state, Duration::from_secs(1), |state| !state.closed)
        .unwrap();
    !state.closed
}

enum WorkerAction {
    Command(InputCommand),
    Heartbeat,
}

fn input_worker<F>(display_id: i32, shared: Arc<RuntimeShared>, mut connector: F)
where
    F: FnMut() -> Result<Box<dyn InputTransport>, String>,
{
    'connect: loop {
        if shared.state.lock().unwrap().shutdown {
            return;
        }
        let mut transport = match connector() {
            Ok(transport) => transport,
            Err(error) => {
                publish_input_disconnect(&shared, error);
                if wait_to_reconnect(&shared) {
                    continue;
                }
                return;
            }
        };
        if shared.state.lock().unwrap().shutdown {
            return;
        }
        match execute_checked(transport.as_mut(), &format!("input-open|{display_id}")) {
            Ok(()) => {
                let mut state = shared.state.lock().unwrap();
                if state.closed {
                    return;
                }
                state.reconnecting = false;
                shared.changed.notify_all();
            }
            Err(InputFailure::Connection(error)) => {
                publish_input_disconnect(&shared, error);
                if wait_to_reconnect(&shared) {
                    continue;
                }
                return;
            }
            Err(InputFailure::Rejected(error)) => {
                publish_input_failure(&shared, error);
                return;
            }
        }

        let mut scheduler = InputScheduler::new(Instant::now());
        let mut keyboard = KeyboardRepeatTracker::new();
        loop {
            let action = {
                let mut state = shared.state.lock().unwrap();
                loop {
                    if state.closed {
                        return;
                    }
                    match scheduler.select(!state.commands.is_empty(), Instant::now()) {
                        InputWake::Heartbeat => break WorkerAction::Heartbeat,
                        InputWake::Command => {
                            break WorkerAction::Command(state.commands.pop_front().unwrap());
                        }
                        InputWake::Idle => {
                            let remaining = scheduler
                                .next_heartbeat
                                .saturating_duration_since(Instant::now());
                            let (next, _) = shared.changed.wait_timeout(state, remaining).unwrap();
                            state = next;
                        }
                    }
                }
            };

            let result = match action {
                WorkerAction::Heartbeat => {
                    let result = execute_checked(transport.as_mut(), "ping");
                    if result.is_ok() {
                        scheduler.heartbeat_sent(Instant::now());
                    }
                    result
                }
                WorkerAction::Command(InputCommand::Event(event)) => {
                    wire_command(display_id, event, &mut keyboard)
                        .map_err(InputFailure::Rejected)
                        .and_then(|command| execute_checked(transport.as_mut(), &command))
                }
                WorkerAction::Command(InputCommand::Release { ticket }) => {
                    let result =
                        execute_checked(transport.as_mut(), &format!("release-input|{display_id}"));
                    if result.is_ok() {
                        keyboard.clear();
                        let mut state = shared.state.lock().unwrap();
                        if !state.closed {
                            state
                                .releases
                                .insert(ticket, ReleaseStatus::Finished(Ok(())));
                            shared.changed.notify_all();
                        }
                    }
                    result
                }
            };
            match result {
                Ok(()) => {}
                Err(InputFailure::Connection(error)) => {
                    publish_input_disconnect(&shared, error);
                    drop(transport);
                    if wait_to_reconnect(&shared) {
                        continue 'connect;
                    }
                    return;
                }
                Err(InputFailure::Rejected(error)) => {
                    publish_input_failure(&shared, error);
                    return;
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicUsize, Ordering};
    use std::sync::mpsc::{self, Receiver};
    use std::sync::{Arc, Condvar, Mutex};
    use std::thread;
    use std::time::{Duration, Instant};

    const HID_KEYBOARD: u32 = 0x0007_0000;
    const HID_CONSUMER: u32 = 0x000c_0000;

    fn modifiers() -> InputModifiers {
        InputModifiers::default()
    }

    fn pointer_event(
        phase: PointerPhase,
        x: i32,
        y: i32,
        buttons: i32,
        action_button: i32,
        modifiers: InputModifiers,
    ) -> InputEvent {
        InputEvent::Pointer(PointerEvent {
            phase,
            x,
            y,
            buttons,
            action_button,
            modifiers,
        })
    }

    fn keyboard_event(
        phase: KeyboardPhase,
        physical_key: u32,
        logical_key: u64,
        modifiers: InputModifiers,
    ) -> KeyboardEvent {
        KeyboardEvent {
            phase,
            physical_key,
            logical_key,
            modifiers,
        }
    }

    fn scroll_event(horizontal: f64, vertical: f64) -> InputEvent {
        InputEvent::Scroll(ScrollEvent {
            x: 40,
            y: 50,
            horizontal,
            vertical,
            buttons: 0,
            modifiers: modifiers(),
        })
    }

    #[test]
    fn event_fields_round_trip_the_flutter_camel_case_contract() {
        let pointer: PointerEvent = serde_json::from_value(serde_json::json!({
            "phase": "hoverMove",
            "x": 11,
            "y": 22,
            "buttons": 0,
            "changedButton": 0,
            "modifiers": {
                "shift": true,
                "control": false,
                "alt": false,
                "meta": false,
                "capsLock": true,
                "numLock": false
            }
        }))
        .unwrap();
        assert_eq!(pointer.phase, PointerPhase::HoverMove);
        assert!(pointer.modifiers.shift && pointer.modifiers.caps_lock);
        let pointer_json = serde_json::to_value(pointer).unwrap();
        assert_eq!(pointer_json["changedButton"], 0);
        assert_eq!(pointer_json["phase"], "hoverMove");
        assert_eq!(pointer_json["modifiers"]["capsLock"], true);
        assert!(pointer_json.get("action_button").is_none());

        let keyboard: KeyboardEvent = serde_json::from_value(serde_json::json!({
            "phase": "repeat",
            "physicalKey": 0x70004,
            "logicalKey": 97,
            "modifiers": {
                "shift": false,
                "control": false,
                "alt": false,
                "meta": false,
                "capsLock": false,
                "numLock": true
            }
        }))
        .unwrap();
        assert_eq!(keyboard.phase, KeyboardPhase::Repeat);
        assert_eq!(keyboard.physical_key, 0x70004);
        assert_eq!(serde_json::to_value(keyboard).unwrap()["logicalKey"], 97);
        assert!(keyboard.modifiers.num_lock);
    }

    #[test]
    fn typed_events_generate_exact_gateway_command_fields() {
        let mut keyboard = KeyboardRepeatTracker::new();
        assert_eq!(
            wire_command(
                7,
                pointer_event(PointerPhase::HoverExit, 12, 34, 0, 0, modifiers()),
                &mut keyboard
            )
            .unwrap(),
            "pointer|7|HOVER_EXIT|12|34|0|0|0"
        );
        assert_eq!(
            wire_command(7, scroll_event(96.0, -48.0), &mut keyboard).unwrap(),
            "scroll|7|40|50|-2|1|0|0"
        );
        assert_eq!(
            wire_command(
                7,
                InputEvent::Keyboard(keyboard_event(
                    KeyboardPhase::Down,
                    HID_KEYBOARD | 0x04,
                    u64::from(b'a'),
                    modifiers()
                )),
                &mut keyboard
            )
            .unwrap(),
            "keyboard|7|0|29|0|0"
        );
    }

    fn queued_commands(queue: &InputQueue) -> Vec<InputCommand> {
        let mut commands = queue.commands.lock().unwrap();
        commands.drain(..).collect()
    }

    #[test]
    fn hid_home_maps_to_move_home_not_the_home_button() {
        let key_code = android_keycode(HID_KEYBOARD | 0x4a, 0).unwrap();

        assert_eq!(key_code, 122, "physical Home must edit to line start");
        assert_ne!(
            key_code, 3,
            "KEYCODE_HOME would leave the current Android app"
        );
    }

    #[test]
    fn common_usb_hid_keyboard_keys_have_exact_android_keycodes() {
        for (usage, key_code) in (0x04u32..=0x1du32).zip(29i32..=54) {
            assert_eq!(android_keycode(HID_KEYBOARD | usage, 0).unwrap(), key_code);
        }

        let digits = [
            (0x1e, 8),
            (0x1f, 9),
            (0x20, 10),
            (0x21, 11),
            (0x22, 12),
            (0x23, 13),
            (0x24, 14),
            (0x25, 15),
            (0x26, 16),
            (0x27, 7),
        ];
        for (usage, key_code) in digits {
            assert_eq!(android_keycode(HID_KEYBOARD | usage, 0).unwrap(), key_code);
        }

        let punctuation_and_editing = [
            (0x28, 66),  // Enter
            (0x29, 111), // Escape
            (0x2a, 67),  // Backspace
            (0x2b, 61),  // Tab
            (0x2c, 62),  // Space
            (0x2d, 69),  // Minus
            (0x2e, 70),  // Equals
            (0x2f, 71),  // Left bracket
            (0x30, 72),  // Right bracket
            (0x31, 73),  // Backslash
            (0x33, 74),  // Semicolon
            (0x34, 75),  // Apostrophe
            (0x35, 68),  // Grave
            (0x36, 55),  // Comma
            (0x37, 56),  // Period
            (0x38, 76),  // Slash
            (0x39, 115), // Caps Lock
            (0x46, 120), // Print Screen / System Request
            (0x47, 116), // Scroll Lock
            (0x48, 121), // Pause / Break
            (0x49, 124), // Insert
            (0x4a, 122), // Move Home
            (0x4b, 92),  // Page Up
            (0x4c, 112), // Forward Delete
            (0x4d, 123), // Move End
            (0x4e, 93),  // Page Down
            (0x4f, 22),  // Right
            (0x50, 21),  // Left
            (0x51, 20),  // Down
            (0x52, 19),  // Up
            (0x53, 143), // Num Lock
            (0x65, 82),  // Application / Menu
            (0x66, 26),  // Power
        ];
        for (usage, key_code) in punctuation_and_editing {
            assert_eq!(android_keycode(HID_KEYBOARD | usage, 0).unwrap(), key_code);
        }

        for (usage, key_code) in (0x3au32..=0x45u32).zip(131i32..=142) {
            assert_eq!(android_keycode(HID_KEYBOARD | usage, 0).unwrap(), key_code);
        }

        let modifiers = [
            (0xe0, 113), // Left Ctrl
            (0xe1, 59),  // Left Shift
            (0xe2, 57),  // Left Alt
            (0xe3, 117), // Left Meta
            (0xe4, 114), // Right Ctrl
            (0xe5, 60),  // Right Shift
            (0xe6, 58),  // Right Alt
            (0xe7, 118), // Right Meta
        ];
        for (usage, key_code) in modifiers {
            assert_eq!(android_keycode(HID_KEYBOARD | usage, 0).unwrap(), key_code);
        }
    }

    #[test]
    fn physical_numpad_keys_map_to_num_pad_keycodes() {
        let numpad = [
            (0x54, 154), // Divide
            (0x55, 155), // Multiply
            (0x56, 156), // Subtract
            (0x57, 157), // Add
            (0x58, 160), // Enter
            (0x59, 145), // 1
            (0x5a, 146), // 2
            (0x5b, 147), // 3
            (0x5c, 148), // 4
            (0x5d, 149), // 5
            (0x5e, 150), // 6
            (0x5f, 151), // 7
            (0x60, 152), // 8
            (0x61, 153), // 9
            (0x62, 144), // 0
            (0x63, 158), // Decimal
            (0x67, 161), // Equals
        ];

        for (usage, key_code) in numpad {
            assert_eq!(android_keycode(HID_KEYBOARD | usage, 0).unwrap(), key_code);
        }
    }

    #[test]
    fn consumer_volume_media_and_power_keys_have_android_targets() {
        let consumer_keys = [
            (0x30, 26),  // Power
            (0xb0, 126), // Play
            (0xb1, 127), // Pause
            (0xb2, 130), // Record
            (0xb3, 90),  // Fast forward
            (0xb4, 89),  // Rewind
            (0xb5, 87),  // Next track
            (0xb6, 88),  // Previous track
            (0xb7, 86),  // Stop
            (0xb8, 129), // Eject
            (0xcd, 85),  // Play/pause
            (0xe2, 164), // Volume mute
            (0xe9, 24),  // Volume up
            (0xea, 25),  // Volume down
        ];

        for (usage, key_code) in consumer_keys {
            assert_eq!(android_keycode(HID_CONSUMER | usage, 0).unwrap(), key_code);
        }
    }

    #[test]
    fn printable_ascii_logical_keys_are_a_fallback_when_physical_is_missing() {
        for (ascii, key_code) in (b'A'..=b'Z').zip(29i32..=54) {
            assert_eq!(android_keycode(0, u64::from(ascii)).unwrap(), key_code);
            assert_eq!(
                android_keycode(0, u64::from(ascii.to_ascii_lowercase())).unwrap(),
                key_code
            );
        }

        let digits = [
            (b'0', 7),
            (b'1', 8),
            (b'2', 9),
            (b'3', 10),
            (b'4', 11),
            (b'5', 12),
            (b'6', 13),
            (b'7', 14),
            (b'8', 15),
            (b'9', 16),
        ];
        for (ascii, key_code) in digits {
            assert_eq!(android_keycode(0, u64::from(ascii)).unwrap(), key_code);
        }

        let punctuation = [
            (b' ', 62),
            (b',', 55),
            (b'.', 56),
            (b'/', 76),
            (b';', 74),
            (b'\'', 75),
            (b'[', 71),
            (b']', 72),
            (b'\\', 73),
            (b'-', 69),
            (b'=', 70),
            (b'`', 68),
        ];
        for (ascii, key_code) in punctuation {
            assert_eq!(android_keycode(0, u64::from(ascii)).unwrap(), key_code);
        }
    }

    #[test]
    fn physical_mapping_wins_when_logical_fallback_disagrees() {
        assert_eq!(
            android_keycode(HID_KEYBOARD | 0x4a, u64::from(b'a')).unwrap(),
            122
        );
    }

    #[test]
    fn cjk_unicode_is_explicitly_unsupported_without_fabricating_a_keycode() {
        for logical_key in [0x4f60u64, 0x597du64, 0x6587u64] {
            let error = android_keycode(0, logical_key)
                .expect_err("CJK text has no Android KeyEvent mapping in this contract");
            assert!(
                error.contains("unsupported"),
                "unexpected CJK mapping error: {error}"
            );
        }
    }

    #[test]
    fn six_input_modifiers_map_to_exact_android_meta_bits() {
        assert_eq!(android_meta_state(&modifiers()), 0);

        let flags = [
            (
                InputModifiers {
                    shift: true,
                    ..InputModifiers::default()
                },
                0x0000_0001,
            ),
            (
                InputModifiers {
                    alt: true,
                    ..InputModifiers::default()
                },
                0x0000_0002,
            ),
            (
                InputModifiers {
                    control: true,
                    ..InputModifiers::default()
                },
                0x0000_1000,
            ),
            (
                InputModifiers {
                    meta: true,
                    ..InputModifiers::default()
                },
                0x0001_0000,
            ),
            (
                InputModifiers {
                    caps_lock: true,
                    ..InputModifiers::default()
                },
                0x0010_0000,
            ),
            (
                InputModifiers {
                    num_lock: true,
                    ..InputModifiers::default()
                },
                0x0020_0000,
            ),
        ];
        for (modifiers, expected) in flags {
            assert_eq!(android_meta_state(&modifiers), expected);
        }

        assert_eq!(
            android_meta_state(&InputModifiers {
                shift: true,
                control: true,
                alt: true,
                meta: true,
                caps_lock: true,
                num_lock: true,
            }),
            0x0031_1003
        );
    }

    #[test]
    fn logical_pixel_scroll_is_converted_to_android_axes() {
        assert_eq!(scroll_axes(96.0, -48.0), (-2.0, 1.0));
        assert_eq!(scroll_axes(-24.0, 24.0), (0.5, -0.5));
        assert_eq!(scroll_axes(0.0, 0.0), (0.0, 0.0));
    }

    #[test]
    fn keyboard_repeat_tracker_uses_zero_for_down_and_up_and_counts_repeats() {
        let physical_key = HID_KEYBOARD | 0x04;
        let modified = InputModifiers {
            shift: true,
            control: true,
            ..InputModifiers::default()
        };
        let mut tracker = KeyboardRepeatTracker::new();

        let down = tracker
            .track(&keyboard_event(
                KeyboardPhase::Down,
                physical_key,
                u64::from(b'a'),
                modified,
            ))
            .unwrap();
        assert_eq!(
            down,
            KeyboardWireEvent {
                action: 0,
                key_code: 29,
                meta_state: 0x1001,
                repeat_count: 0,
            }
        );

        let first_repeat = tracker
            .track(&keyboard_event(
                KeyboardPhase::Repeat,
                physical_key,
                u64::from(b'a'),
                modified,
            ))
            .unwrap();
        let second_repeat = tracker
            .track(&keyboard_event(
                KeyboardPhase::Repeat,
                physical_key,
                u64::from(b'a'),
                modified,
            ))
            .unwrap();
        assert_eq!(first_repeat.repeat_count, 1);
        assert_eq!(second_repeat.repeat_count, 2);

        let up = tracker
            .track(&keyboard_event(
                KeyboardPhase::Up,
                physical_key,
                u64::from(b'a'),
                modifiers(),
            ))
            .unwrap();
        assert_eq!(up.action, 1);
        assert_eq!(up.key_code, 29);
        assert_eq!(up.repeat_count, 0);

        let down_again = tracker
            .track(&keyboard_event(
                KeyboardPhase::Down,
                physical_key,
                u64::from(b'a'),
                modified,
            ))
            .unwrap();
        assert_eq!(down_again.repeat_count, 0);
    }

    #[test]
    fn adjacent_semantically_identical_moves_keep_only_the_latest_position() {
        let queue = InputQueue::new();
        queue.enqueue(InputCommand::Event(pointer_event(
            PointerPhase::Move,
            1,
            2,
            1,
            0,
            modifiers(),
        )));
        queue.enqueue(InputCommand::Event(pointer_event(
            PointerPhase::Move,
            3,
            4,
            1,
            0,
            modifiers(),
        )));
        queue.enqueue(InputCommand::Event(pointer_event(
            PointerPhase::Move,
            5,
            6,
            1,
            0,
            modifiers(),
        )));

        assert_eq!(
            queued_commands(&queue),
            vec![InputCommand::Event(pointer_event(
                PointerPhase::Move,
                5,
                6,
                1,
                0,
                modifiers(),
            ))]
        );

        queue.enqueue(InputCommand::Event(pointer_event(
            PointerPhase::HoverMove,
            7,
            8,
            0,
            0,
            modifiers(),
        )));
        queue.enqueue(InputCommand::Event(pointer_event(
            PointerPhase::HoverMove,
            9,
            10,
            0,
            0,
            modifiers(),
        )));

        assert_eq!(
            queued_commands(&queue),
            vec![InputCommand::Event(pointer_event(
                PointerPhase::HoverMove,
                9,
                10,
                0,
                0,
                modifiers(),
            ))]
        );
    }

    #[test]
    fn move_merge_stops_at_semantic_pointer_changes() {
        let shifted = InputModifiers {
            shift: true,
            ..InputModifiers::default()
        };
        let queue = InputQueue::new();

        queue.enqueue(InputCommand::Event(pointer_event(
            PointerPhase::Move,
            10,
            10,
            1,
            0,
            modifiers(),
        )));
        queue.enqueue(InputCommand::Event(pointer_event(
            PointerPhase::Move,
            11,
            11,
            2,
            0,
            modifiers(),
        )));
        queue.enqueue(InputCommand::Event(pointer_event(
            PointerPhase::Move,
            12,
            12,
            2,
            0,
            shifted,
        )));
        queue.enqueue(InputCommand::Event(pointer_event(
            PointerPhase::Move,
            13,
            13,
            2,
            1,
            shifted,
        )));

        assert_eq!(queued_commands(&queue).len(), 4);
    }

    #[test]
    fn move_merge_never_crosses_down_up_keyboard_wheel_or_release_boundaries() {
        let queue = InputQueue::new();
        queue.enqueue(InputCommand::Event(pointer_event(
            PointerPhase::Move,
            1,
            1,
            1,
            0,
            modifiers(),
        )));
        queue.enqueue(InputCommand::Event(pointer_event(
            PointerPhase::Down,
            2,
            2,
            1,
            1,
            modifiers(),
        )));
        queue.enqueue(InputCommand::Event(pointer_event(
            PointerPhase::Move,
            3,
            3,
            1,
            0,
            modifiers(),
        )));
        queue.enqueue(InputCommand::Event(pointer_event(
            PointerPhase::Move,
            4,
            4,
            1,
            0,
            modifiers(),
        )));
        queue.enqueue(InputCommand::Event(pointer_event(
            PointerPhase::Up,
            5,
            5,
            0,
            1,
            modifiers(),
        )));
        queue.enqueue(InputCommand::Event(scroll_event(48.0, -96.0)));
        queue.enqueue(InputCommand::Event(InputEvent::Keyboard(keyboard_event(
            KeyboardPhase::Down,
            HID_KEYBOARD | 0x04,
            u64::from(b'a'),
            modifiers(),
        ))));
        queue.enqueue(InputCommand::Release { ticket: 42 });
        queue.enqueue(InputCommand::Event(pointer_event(
            PointerPhase::Move,
            6,
            6,
            0,
            0,
            modifiers(),
        )));

        let commands = queued_commands(&queue);
        assert_eq!(commands.len(), 8);
        assert!(matches!(
            &commands[1],
            InputCommand::Event(InputEvent::Pointer(event))
                if event.phase == PointerPhase::Down
        ));
        assert!(matches!(
            &commands[2],
            InputCommand::Event(InputEvent::Pointer(event))
                if event.phase == PointerPhase::Move && event.x == 4 && event.y == 4
        ));
        assert!(matches!(
            &commands[3],
            InputCommand::Event(InputEvent::Pointer(event))
                if event.phase == PointerPhase::Up
        ));
        assert!(matches!(
            &commands[4],
            InputCommand::Event(InputEvent::Scroll(_))
        ));
        assert!(matches!(
            &commands[5],
            InputCommand::Event(InputEvent::Keyboard(_))
        ));
        assert_eq!(commands[6], InputCommand::Release { ticket: 42 });
        assert!(matches!(
            &commands[7],
            InputCommand::Event(InputEvent::Pointer(event))
                if event.phase == PointerPhase::Move && event.x == 6 && event.y == 6
        ));
    }

    #[test]
    fn heartbeat_interval_is_four_seconds() {
        assert_eq!(INPUT_HEARTBEAT_INTERVAL, Duration::from_secs(4));
    }

    #[test]
    fn heartbeat_deadline_wins_over_a_continuously_ready_input_queue() {
        let start = Instant::now();
        let mut scheduler = InputScheduler::new(start);

        assert_eq!(scheduler.select(false, start), InputWake::Idle);
        assert_eq!(
            scheduler.select(
                true,
                start + Duration::from_secs(4) - Duration::from_nanos(1)
            ),
            InputWake::Command
        );
        assert_eq!(
            scheduler.select(true, start + Duration::from_secs(4)),
            InputWake::Heartbeat
        );

        scheduler.heartbeat_sent(start + Duration::from_secs(4));
        assert_eq!(
            scheduler.select(true, start + Duration::from_secs(4)),
            InputWake::Command
        );
        assert_eq!(
            scheduler.select(true, start + Duration::from_secs(8)),
            InputWake::Heartbeat
        );
    }

    #[derive(Default)]
    struct ReleaseGate {
        open: Mutex<bool>,
        changed: Condvar,
    }

    impl ReleaseGate {
        fn wait(&self) {
            let mut open = self.open.lock().unwrap();
            while !*open {
                open = self.changed.wait(open).unwrap();
            }
        }

        fn release(&self) {
            *self.open.lock().unwrap() = true;
            self.changed.notify_all();
        }
    }

    #[derive(Clone, Copy)]
    enum FakeFailure {
        RemoteRejection(&'static str),
    }

    struct FakeTransportState {
        requests: Mutex<Vec<String>>,
        observed: mpsc::Sender<String>,
        failure: Option<FakeFailure>,
        release_gate: Option<Arc<ReleaseGate>>,
    }

    struct FakeTransport {
        state: Arc<FakeTransportState>,
    }

    impl InputTransport for FakeTransport {
        fn execute(&mut self, command: &str) -> Result<String, String> {
            self.state.requests.lock().unwrap().push(command.to_owned());
            let _ = self.state.observed.send(command.to_owned());

            if command.starts_with("release-input|")
                && let Some(gate) = &self.state.release_gate
            {
                gate.wait();
            }
            match self.state.failure {
                Some(FakeFailure::RemoteRejection(prefix)) if command.starts_with(prefix) => {
                    return Ok(format!("ERR injected remote rejection: {command}"));
                }
                _ => {}
            }
            Ok("OK".to_owned())
        }
    }

    fn fake_runtime(
        failure: Option<FakeFailure>,
        release_gate: Option<Arc<ReleaseGate>>,
    ) -> (
        Arc<InputRuntime>,
        Arc<FakeTransportState>,
        Receiver<String>,
        Arc<AtomicUsize>,
    ) {
        let (observed, observed_rx) = mpsc::channel();
        let state = Arc::new(FakeTransportState {
            requests: Mutex::new(Vec::new()),
            observed,
            failure,
            release_gate,
        });
        let opens = Arc::new(AtomicUsize::new(0));
        let open_count = opens.clone();
        let transport_state = state.clone();
        let runtime = InputRuntime::start(7, move || {
            open_count.fetch_add(1, Ordering::AcqRel);
            Ok(Box::new(FakeTransport {
                state: transport_state.clone(),
            }) as Box<dyn InputTransport>)
        });
        (Arc::new(runtime), state, observed_rx, opens)
    }

    fn wait_for_prefix(observed: &Receiver<String>, prefix: &str) -> String {
        loop {
            let command = observed
                .recv_timeout(Duration::from_secs(1))
                .unwrap_or_else(|_| panic!("timed out waiting for input command {prefix}"));
            if command.starts_with(prefix) {
                return command;
            }
        }
    }

    fn requests(state: &FakeTransportState) -> Vec<String> {
        state.requests.lock().unwrap().clone()
    }

    #[test]
    fn one_session_opens_one_input_connection_before_sending_events() {
        let (runtime, state, observed, opens) = fake_runtime(None, None);

        assert_eq!(wait_for_prefix(&observed, "input-open|"), "input-open|7");
        runtime
            .enqueue(pointer_event(
                PointerPhase::Down,
                100,
                200,
                1,
                1,
                modifiers(),
            ))
            .unwrap();
        assert_eq!(
            wait_for_prefix(&observed, "pointer|"),
            "pointer|7|DOWN|100|200|1|1|0"
        );

        let recorded = requests(&state);
        assert_eq!(recorded.len(), 2, "unexpected extra commands: {recorded:?}");
        assert_eq!(
            recorded
                .iter()
                .filter(|command| command.starts_with("input-open|"))
                .count(),
            1
        );
        assert_eq!(opens.load(Ordering::Acquire), 1);
        runtime.shutdown().unwrap();
    }

    #[test]
    fn release_ticket_returns_before_ack_and_preserves_release_before_new_down() {
        let gate = Arc::new(ReleaseGate::default());
        let (runtime, state, observed, _) = fake_runtime(None, Some(gate.clone()));
        wait_for_prefix(&observed, "input-open|");

        let release_runtime = runtime.clone();
        let (ticket_tx, ticket_rx) = mpsc::channel();
        thread::spawn(move || {
            let _ = ticket_tx.send(release_runtime.release_input());
        });

        let ticket = match ticket_rx.recv_timeout(Duration::from_millis(750)) {
            Ok(result) => result.expect("release ticket enqueue failed"),
            Err(error) => {
                gate.release();
                panic!("releaseInput did not return before its ACK: {error}");
            }
        };
        assert!(ticket > 0, "tickets are opaque positive integers");

        assert_eq!(
            wait_for_prefix(&observed, "release-input|"),
            "release-input|7"
        );
        runtime
            .enqueue(pointer_event(PointerPhase::Down, 10, 20, 1, 1, modifiers()))
            .unwrap();

        let timeout_error = runtime
            .wait_input_release(ticket, Duration::from_millis(30))
            .expect_err("the release must remain pending until a real ACK");
        assert!(timeout_error.contains("timed out"));
        gate.release();
        assert_eq!(
            wait_for_prefix(&observed, "pointer|"),
            "pointer|7|DOWN|10|20|1|1|0"
        );
        runtime
            .wait_input_release(ticket, Duration::from_secs(1))
            .unwrap();

        let recorded = requests(&state);
        let release_index = recorded
            .iter()
            .position(|command| command == "release-input|7")
            .expect("release-input must be delivered");
        let down_index = recorded
            .iter()
            .position(|command| command.starts_with("pointer|"))
            .expect("new pointer down must be delivered");
        assert!(
            release_index < down_index,
            "a release barrier must precede a later DOWN: {recorded:?}"
        );
        runtime.shutdown().unwrap();
    }

    #[test]
    fn release_ack_failure_is_reported_to_the_waiting_ticket() {
        let (runtime, _, observed, _) =
            fake_runtime(Some(FakeFailure::RemoteRejection("release-input|")), None);
        wait_for_prefix(&observed, "input-open|");

        let ticket = runtime.release_input().unwrap();
        wait_for_prefix(&observed, "release-input|");
        let error = runtime
            .wait_input_release(ticket, Duration::from_secs(1))
            .expect_err("a rejected release ACK must fail its ticket");
        assert!(error.contains("injected"), "unexpected error: {error}");

        let (errors, closed) = runtime.input_errors(Duration::from_secs(1));
        assert!(closed);
        assert!(
            errors.iter().any(|error| error.contains("injected")),
            "worker errors must include the release failure: {errors:?}"
        );
        runtime.shutdown().unwrap();
    }

    #[test]
    fn tcp_input_recovers_after_disconnect_without_replaying_events() {
        use std::io::{BufRead, BufReader, Write};
        use std::net::{TcpListener, TcpStream};

        struct TcpInput(BufReader<TcpStream>);
        impl InputTransport for TcpInput {
            fn execute(&mut self, command: &str) -> Result<String, String> {
                self.0
                    .get_mut()
                    .write_all(format!("{command}\n").as_bytes())
                    .map_err(|error| error.to_string())?;
                let mut response = String::new();
                if self
                    .0
                    .read_line(&mut response)
                    .map_err(|error| error.to_string())?
                    == 0
                {
                    return Err("input connection closed".to_owned());
                }
                Ok(response)
            }
        }

        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let address = listener.local_addr().unwrap();
        listener.set_nonblocking(true).unwrap();
        let (events_tx, events_rx) = mpsc::channel();
        let (disconnect_tx, disconnect_rx) = mpsc::channel();
        let server = thread::spawn(move || {
            let accept = || {
                let deadline = Instant::now() + Duration::from_secs(6);
                loop {
                    match listener.accept() {
                        Ok((socket, _)) => {
                            socket.set_nonblocking(false).unwrap();
                            return Some(socket);
                        }
                        Err(error) if error.kind() == std::io::ErrorKind::WouldBlock => {
                            if Instant::now() >= deadline {
                                return None;
                            }
                            thread::sleep(Duration::from_millis(20));
                        }
                        Err(error) => panic!("accept failed: {error}"),
                    }
                }
            };
            let first = accept().unwrap();
            first
                .set_read_timeout(Some(Duration::from_secs(5)))
                .unwrap();
            let mut first = BufReader::new(first);
            let mut line = String::new();
            first.read_line(&mut line).unwrap();
            assert_eq!(line.trim(), "input-open|7");
            first.get_mut().write_all(b"OK\n").unwrap();
            events_tx.send("opened".to_owned()).unwrap();
            line.clear();
            first.read_line(&mut line).unwrap();
            events_tx.send(line.trim().to_owned()).unwrap();
            disconnect_rx.recv_timeout(Duration::from_secs(3)).unwrap();
            drop(first);
            let Some(second) = accept() else { return };
            second
                .set_read_timeout(Some(Duration::from_secs(5)))
                .unwrap();
            let mut second = BufReader::new(second);
            line.clear();
            second.read_line(&mut line).unwrap();
            assert_eq!(line.trim(), "input-open|7");
            second.get_mut().write_all(b"OK\n").unwrap();
            events_tx.send("reopened".to_owned()).unwrap();
            line.clear();
            second.read_line(&mut line).unwrap();
            events_tx.send(line.trim().to_owned()).unwrap();
            second.get_mut().write_all(b"OK\n").unwrap();
        });
        let runtime = InputRuntime::start(7, move || {
            let socket = TcpStream::connect(address).map_err(|error| error.to_string())?;
            socket
                .set_read_timeout(Some(Duration::from_secs(3)))
                .unwrap();
            Ok(Box::new(TcpInput(BufReader::new(socket))) as Box<dyn InputTransport>)
        });
        assert_eq!(
            events_rx.recv_timeout(Duration::from_secs(3)).unwrap(),
            "opened"
        );
        runtime
            .enqueue(pointer_event(PointerPhase::Down, 1, 2, 1, 1, modifiers()))
            .unwrap();
        assert!(
            events_rx
                .recv_timeout(Duration::from_secs(3))
                .unwrap()
                .contains("|DOWN|")
        );
        runtime
            .enqueue(pointer_event(PointerPhase::Move, 3, 4, 1, 0, modifiers()))
            .unwrap();
        let ticket = runtime.release_input().unwrap();
        disconnect_tx.send(()).unwrap();

        let (errors, closed) = runtime.input_errors(Duration::from_secs(3));
        assert!(
            !closed,
            "a dropped socket must leave the input session recoverable: {errors:?}"
        );
        assert!(!errors.is_empty(), "the failed input must be reported");
        assert!(
            runtime
                .wait_input_release(ticket, Duration::from_secs(1))
                .is_err()
        );
        assert_eq!(
            events_rx.recv_timeout(Duration::from_secs(6)).unwrap(),
            "reopened"
        );
        let deadline = Instant::now() + Duration::from_secs(3);
        loop {
            if runtime
                .enqueue(InputEvent::Keyboard(keyboard_event(
                    KeyboardPhase::Down,
                    0x0007_0004,
                    97,
                    modifiers(),
                )))
                .is_ok()
            {
                break;
            }
            assert!(
                Instant::now() < deadline,
                "reconnected input did not become available"
            );
            thread::sleep(Duration::from_millis(20));
        }
        let next = events_rx.recv_timeout(Duration::from_secs(3)).unwrap();
        assert!(
            next.starts_with("keyboard|"),
            "queued input was replayed: {next}"
        );
        runtime.shutdown().unwrap();
        server.join().unwrap();
    }
}
