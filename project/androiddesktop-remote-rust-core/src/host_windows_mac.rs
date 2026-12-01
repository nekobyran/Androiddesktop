use std::ffi::{CString, c_char, c_int, c_long, c_void};
type Ref = *const c_void;
#[repr(C)]
struct Point {
    x: f64,
    y: f64,
}
#[repr(C)]
struct Size {
    width: f64,
    height: f64,
}
#[link(name = "ApplicationServices", kind = "framework")]
unsafe extern "C" {
    fn AXUIElementCreateApplication(pid: c_int) -> Ref;
    fn AXUIElementCopyAttributeValue(el: Ref, name: Ref, value: *mut Ref) -> c_int;
    fn AXUIElementSetAttributeValue(el: Ref, name: Ref, value: Ref) -> c_int;
    fn AXValueCreate(kind: c_int, value: *const c_void) -> Ref;
    fn AXValueGetValue(value: Ref, kind: c_int, out: *mut c_void) -> bool;
    fn CGEventCreateMouseEvent(source: Ref, kind: u32, point: Point, button: u32) -> Ref;
    fn CGEventCreateKeyboardEvent(source: Ref, key: u16, down: bool) -> Ref;
    fn CGEventCreateScrollWheelEvent(source: Ref, units: u32, wheels: u32, ...) -> Ref;
    fn CGEventPost(tap: u32, event: Ref);
}
#[link(name = "CoreFoundation", kind = "framework")]
unsafe extern "C" {
    fn CFStringCreateWithCString(alloc: Ref, s: *const c_char, encoding: u32) -> Ref;
    fn CFStringGetCString(s: Ref, buffer: *mut c_char, size: c_long, encoding: u32) -> bool;
    fn CFArrayGetCount(a: Ref) -> c_long;
    fn CFArrayGetValueAtIndex(a: Ref, i: c_long) -> Ref;
    fn CFRelease(r: Ref);
}
const UTF8: u32 = 0x08000100;
const AX_VALUE_CG_POINT: c_int = 1;
const AX_VALUE_CG_SIZE: c_int = 2;
unsafe fn cf(s: &str) -> Ref {
    let s = CString::new(s).unwrap();
    unsafe { CFStringCreateWithCString(std::ptr::null(), s.as_ptr(), UTF8) }
}
fn key(code: i32) -> Option<u16> {
    match code {
        29..=54 => Some(
            [
                0, 11, 8, 2, 14, 3, 5, 4, 34, 38, 40, 37, 46, 45, 31, 35, 12, 15, 1, 17, 32, 9, 13,
                7, 16, 6,
            ][(code - 29) as usize],
        ),
        7..=16 => Some([29, 18, 19, 20, 21, 23, 22, 26, 28, 25][(code - 7) as usize]),
        19 => Some(126),
        20 => Some(125),
        21 => Some(123),
        22 => Some(124),
        23 | 66 => Some(36),
        55 => Some(43),
        56 => Some(47),
        57 => Some(58),
        58 => Some(61),
        59 => Some(56),
        60 => Some(60),
        61 => Some(48),
        62 => Some(49),
        67 => Some(51),
        68 => Some(50),
        69 => Some(27),
        70 => Some(24),
        71 => Some(33),
        72 => Some(30),
        73 => Some(42),
        74 => Some(41),
        75 => Some(39),
        76 => Some(44),
        92 => Some(116),
        93 => Some(121),
        111 => Some(53),
        112 => Some(117),
        113 => Some(59),
        114 => Some(62),
        115 => Some(57),
        117 => Some(55),
        118 => Some(54),
        122 => Some(115),
        123 => Some(119),
        124 => Some(114),
        _ => None,
    }
}
unsafe fn ax_point(el: Ref, name: Ref) -> Option<Point> {
    let mut value: Ref = std::ptr::null();
    if unsafe { AXUIElementCopyAttributeValue(el, name, &mut value) } != 0 || value.is_null() {
        return None;
    }
    let mut point = Point { x: 0.0, y: 0.0 };
    let ok = unsafe {
        AXValueGetValue(
            value,
            AX_VALUE_CG_POINT,
            &mut point as *mut Point as *mut c_void,
        )
    };
    unsafe { CFRelease(value) };
    ok.then_some(point)
}
unsafe fn ax_size(el: Ref, name: Ref) -> Option<Size> {
    let mut value: Ref = std::ptr::null();
    if unsafe { AXUIElementCopyAttributeValue(el, name, &mut value) } != 0 || value.is_null() {
        return None;
    }
    let mut size = Size {
        width: 0.0,
        height: 0.0,
    };
    let ok = unsafe {
        AXValueGetValue(
            value,
            AX_VALUE_CG_SIZE,
            &mut size as *mut Size as *mut c_void,
        )
    };
    unsafe { CFRelease(value) };
    ok.then_some(size)
}
// Xcap reports kCGWindowBounds in logical screen points, truncated to integers;
// AXPosition/AXSize use the same point space, so a small tolerance covers that.
fn bounds_match(pos: Point, size: Size, x: i32, y: i32, width: u32, height: u32) -> bool {
    let close = |a: f64, b: f64| (a - b).abs() <= 2.0;
    close(pos.x, x as f64)
        && close(pos.y, y as f64)
        && close(size.width, width as f64)
        && close(size.height, height as f64)
}
unsafe fn set_size(el: Ref, width: i32, height: i32, size_name: Ref) -> Result<(), String> {
    let size = Size {
        width: width as f64,
        height: height as f64,
    };
    let value = unsafe { AXValueCreate(AX_VALUE_CG_SIZE, &size as *const Size as *const c_void) };
    if value.is_null() {
        return Err("window size value creation failed".to_string());
    }
    let rc = unsafe { AXUIElementSetAttributeValue(el, size_name, value) };
    unsafe { CFRelease(value) };
    if rc == 0 {
        Ok(())
    } else {
        Err(format!("window resize failed: {rc}"))
    }
}
unsafe fn resize(id: u64, w: i32, h: i32) -> Result<(), String> {
    unsafe {
        let window = super::find_window(id)?;
        let pid = window.pid().map_err(|e| e.to_string())?;
        let title = window.title().map_err(|e| e.to_string())?;
        let x = window.x().map_err(|e| e.to_string())?;
        let y = window.y().map_err(|e| e.to_string())?;
        let width = window.width().map_err(|e| e.to_string())?;
        let height = window.height().map_err(|e| e.to_string())?;
        let app = AXUIElementCreateApplication(pid as _);
        let windows_name = cf("AXWindows");
        let title_name = cf("AXTitle");
        let position_name = cf("AXPosition");
        let size_name = cf("AXSize");
        let mut windows: Ref = std::ptr::null();
        let mut result = Err("accessibility permission or window unavailable".to_string());
        if AXUIElementCopyAttributeValue(app, windows_name, &mut windows) == 0 && !windows.is_null()
        {
            let mut titled = 0usize;
            let mut titled_only: Option<Ref> = None;
            let mut matched: Option<Ref> = None;
            let mut matched_count = 0usize;
            for i in 0..CFArrayGetCount(windows) {
                let el = CFArrayGetValueAtIndex(windows, i);
                if el.is_null() {
                    continue;
                }
                let mut value: Ref = std::ptr::null();
                if AXUIElementCopyAttributeValue(el, title_name, &mut value) != 0 || value.is_null()
                {
                    continue;
                }
                let mut buf = [0i8; 4096];
                let ok = CFStringGetCString(value, buf.as_mut_ptr(), buf.len() as _, UTF8);
                CFRelease(value);
                if ok && std::ffi::CStr::from_ptr(buf.as_ptr()).to_string_lossy() == title {
                    titled += 1;
                    titled_only = Some(el);
                    if let (Some(pos), Some(size)) =
                        (ax_point(el, position_name), ax_size(el, size_name))
                    {
                        if bounds_match(pos, size, x, y, width, height) {
                            matched_count += 1;
                            matched = Some(el);
                        }
                    }
                }
            }
            result = match (matched_count, titled) {
                (1, _) => set_size(matched.unwrap(), w, h, size_name),
                (n, _) if n > 1 => Err(format!(
                    "ambiguous window: {n} windows match the same title and bounds"
                )),
                // Title-only fallback stays for uniquely titled windows whose
                // accessibility bounds are unavailable or differ from Xcap.
                (0, 1) => set_size(titled_only.unwrap(), w, h, size_name),
                (0, n) if n > 1 => Err(format!(
                    "ambiguous window: {n} windows share this title and none matched the selected bounds"
                )),
                (0, _) => Err("window not found in accessibility tree".to_string()),
            };
            CFRelease(windows);
        }
        CFRelease(windows_name);
        CFRelease(title_name);
        CFRelease(position_name);
        CFRelease(size_name);
        CFRelease(app);
        result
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
    let p: Vec<_> = command.split('|').collect();
    let n = |i: usize| -> Result<i32, String> {
        p.get(i)
            .ok_or("missing event field")?
            .parse()
            .map_err(|_| "invalid event field".into())
    };
    let f = |i: usize| -> Result<f32, String> {
        p.get(i)
            .ok_or("missing event field")?
            .parse()
            .map_err(|_| "invalid event field".into())
    };
    unsafe {
        match p.first().copied() {
            Some("resize") if p.len() == 3 => {
                let (w, h) = (n(1)?, n(2)?);
                if !(1..=8192).contains(&w) || !(1..=8192).contains(&h) {
                    return Err("invalid window size".into());
                }
                resize(id, sx(w), sy(h))?;
            }
            Some("pointer") if p.len() == 7 => {
                let win = super::find_window(id)?;
                let point = Point {
                    x: (win.x().map_err(|e| e.to_string())? + sx(n(2)?)) as _,
                    y: (win.y().map_err(|e| e.to_string())? + sy(n(3)?)) as _,
                };
                let action = n(1)?;
                let button = n(5)?;
                let b = match button {
                    2 => 1,
                    4 => 2,
                    _ => 0,
                };
                let kind = match (action, b) {
                    (0 | 11, 0) => 1,
                    (1 | 3 | 12, 0) => 2,
                    (0 | 11, 1) => 3,
                    (1 | 3 | 12, 1) => 4,
                    (0 | 11, _) => 25,
                    (1 | 3 | 12, _) => 26,
                    (2, 0) => 6,
                    (2, 1) => 7,
                    (2, _) => 27,
                    _ => 5,
                };
                let e = CGEventCreateMouseEvent(std::ptr::null(), kind, point, b);
                if e.is_null() {
                    return Err("mouse event creation failed".into());
                }
                CGEventPost(0, e);
                CFRelease(e);
            }
            Some("scroll") if p.len() == 7 => {
                let v = f(4)? as i32;
                let h = f(3)? as i32;
                let e = CGEventCreateScrollWheelEvent(std::ptr::null(), 1, 2, v, h);
                if !e.is_null() {
                    CGEventPost(0, e);
                    CFRelease(e);
                }
            }
            Some("keyboard") if p.len() == 5 => {
                if let Some(k) = key(n(2)?) {
                    let e = CGEventCreateKeyboardEvent(std::ptr::null(), k, n(1)? == 0);
                    if !e.is_null() {
                        CGEventPost(0, e);
                        CFRelease(e);
                    }
                }
            }
            _ => return Err("invalid host window event".into()),
        }
    }
    Ok(())
}
