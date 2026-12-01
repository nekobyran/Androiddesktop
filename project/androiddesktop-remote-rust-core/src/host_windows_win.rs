use std::ffi::c_void;
#[repr(C)]
#[derive(Default)]
struct Rect {
    left: i32,
    top: i32,
    right: i32,
    bottom: i32,
}
#[link(name = "user32")]
unsafe extern "system" {
    fn GetWindowRect(hwnd: isize, rect: *mut Rect) -> i32;
    fn SetWindowPos(hwnd: isize, after: isize, x: i32, y: i32, w: i32, h: i32, flags: u32) -> i32;
    fn SetCursorPos(x: i32, y: i32) -> i32;
    fn SetForegroundWindow(hwnd: isize) -> i32;
    fn mouse_event(flags: u32, dx: u32, dy: u32, data: u32, extra: usize);
    fn keybd_event(key: u8, scan: u8, flags: u32, extra: usize);
}
#[link(name = "dwmapi")]
unsafe extern "system" {
    fn DwmGetWindowAttribute(hwnd: isize, attr: u32, value: *mut c_void, size: u32) -> i32;
}
fn vk(code: i32) -> Option<u8> {
    match code {
        7..=16 => Some((code - 7 + b'0' as i32) as u8),
        29..=54 => Some((code - 29 + b'A' as i32) as u8),
        19 => Some(0x26),
        20 => Some(0x28),
        21 => Some(0x25),
        22 => Some(0x27),
        23 => Some(0x0d),
        55 => Some(0xbc),
        56 => Some(0xbe),
        57 | 58 => Some(0x12),
        59 | 60 => Some(0x10),
        61 => Some(0x09),
        62 => Some(0x20),
        66 => Some(0x0d),
        67 => Some(0x08),
        68 => Some(0xc0),
        69 => Some(0xbd),
        70 => Some(0xbb),
        71 => Some(0xdb),
        72 => Some(0xdd),
        73 => Some(0xdc),
        74 => Some(0xba),
        75 => Some(0xde),
        76 => Some(0xbf),
        92 => Some(0x21),
        93 => Some(0x22),
        111 => Some(0x1b),
        112 => Some(0x2e),
        113 | 114 => Some(0x11),
        115 => Some(0x14),
        117 | 118 => Some(0x5b),
        122 => Some(0x24),
        123 => Some(0x23),
        124 => Some(0x2d),
        131..=142 => Some((code - 131 + 0x70) as u8),
        _ => None,
    }
}
pub fn event(
    id: u64,
    command: &str,
    frame_size: (u32, u32),
    logical_size: (u32, u32),
) -> Result<(), String> {
    let sx = |v: i32| ((v as i64 * logical_size.0 as i64) / frame_size.0.max(1) as i64) as i32;
    let sy = |v: i32| ((v as i64 * logical_size.1 as i64) / frame_size.1.max(1) as i64) as i32;
    let p: Vec<&str> = command.split('|').collect();
    let n = |i: usize| -> Result<i32, String> {
        p.get(i)
            .ok_or("missing event field")?
            .parse()
            .map_err(|_| "invalid event field".to_string())
    };
    let f = |i: usize| -> Result<f32, String> {
        p.get(i)
            .ok_or("missing event field")?
            .parse()
            .map_err(|_| "invalid event field".to_string())
    };
    let hwnd = id as isize;
    unsafe {
        let mut rect = Rect::default();
        if GetWindowRect(hwnd, &mut rect) == 0 {
            return Err("window is no longer available".into());
        }
        let mut bounds = Rect::default();
        if DwmGetWindowAttribute(
            hwnd,
            9,
            &mut bounds as *mut _ as *mut c_void,
            std::mem::size_of::<Rect>() as u32,
        ) != 0
        {
            bounds = Rect {
                left: rect.left,
                top: rect.top,
                right: rect.right,
                bottom: rect.bottom,
            };
        }
        match p.first().copied() {
            Some("resize") if p.len() == 3 => {
                let (w, h) = (n(1)?, n(2)?);
                if !(1..=8192).contains(&w) || !(1..=8192).contains(&h) {
                    return Err("invalid window size".into());
                }
                let actual_w = sx(w) + (rect.right - rect.left) - (bounds.right - bounds.left);
                let actual_h = sy(h) + (rect.bottom - rect.top) - (bounds.bottom - bounds.top);
                if SetWindowPos(hwnd, 0, 0, 0, actual_w, actual_h, 0x0002 | 0x0004 | 0x0010) == 0 {
                    return Err("window resize failed".into());
                }
            }
            Some("pointer") if p.len() == 7 => {
                let action = n(1)?;
                let button = n(5)?;
                SetCursorPos(bounds.left + sx(n(2)?), bounds.top + sy(n(3)?));
                let down = action == 0 || action == 11;
                let up = action == 1 || action == 3 || action == 12;
                if down {
                    SetForegroundWindow(hwnd);
                }
                let flags = match (button, down, up) {
                    (2, true, _) => 0x8,
                    (2, _, true) => 0x10,
                    (4, true, _) => 0x20,
                    (4, _, true) => 0x40,
                    (_, true, _) => 0x2,
                    (_, _, true) => 0x4,
                    _ => 0,
                };
                if flags != 0 {
                    mouse_event(flags, 0, 0, 0, 0);
                }
            }
            Some("scroll") if p.len() == 7 => {
                SetCursorPos(bounds.left + sx(n(1)?), bounds.top + sy(n(2)?));
                let h = f(3)?;
                let v = f(4)?;
                if v != 0.0 {
                    mouse_event(0x800, 0, 0, (v * 120.0) as i32 as u32, 0);
                }
                if h != 0.0 {
                    mouse_event(0x1000, 0, 0, (h * 120.0) as i32 as u32, 0);
                }
            }
            Some("keyboard") if p.len() == 5 => {
                if let Some(key) = vk(n(2)?) {
                    let flags = if n(1)? == 1 { 2 } else { 0 };
                    keybd_event(key, 0, flags, 0);
                }
            }
            _ => return Err("invalid host window event".into()),
        }
    }
    Ok(())
}
