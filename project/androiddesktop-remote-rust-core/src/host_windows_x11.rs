use std::ffi::{c_char, c_int, c_uint, c_ulong, c_void};
#[link(name = "X11")]
unsafe extern "C" {
    fn XOpenDisplay(name: *const c_char) -> *mut c_void;
    fn XCloseDisplay(d: *mut c_void) -> c_int;
    fn XResizeWindow(d: *mut c_void, w: c_ulong, width: c_uint, height: c_uint) -> c_int;
    fn XRaiseWindow(d: *mut c_void, w: c_ulong) -> c_int;
    fn XSetInputFocus(d: *mut c_void, w: c_ulong, revert: c_int, time: c_ulong) -> c_int;
    fn XKeysymToKeycode(d: *mut c_void, sym: c_ulong) -> u8;
    fn XFlush(d: *mut c_void) -> c_int;
}
#[link(name = "Xtst")]
unsafe extern "C" {
    fn XTestFakeMotionEvent(
        d: *mut c_void,
        screen: c_int,
        x: c_int,
        y: c_int,
        delay: c_ulong,
    ) -> c_int;
    fn XTestFakeButtonEvent(d: *mut c_void, button: c_uint, press: c_int, delay: c_ulong) -> c_int;
    fn XTestFakeKeyEvent(d: *mut c_void, key: c_uint, press: c_int, delay: c_ulong) -> c_int;
}
fn keysym(code: i32) -> Option<c_ulong> {
    match code {
        7..=16 => Some((code - 7 + 48) as _),
        29..=54 => Some((code - 29 + 97) as _),
        19 => Some(0xff52),
        20 => Some(0xff54),
        21 => Some(0xff51),
        22 => Some(0xff53),
        23 | 66 => Some(0xff0d),
        55 => Some(44),
        56 => Some(46),
        57 | 58 => Some(0xffe9),
        59 | 60 => Some(0xffe1),
        61 => Some(0xff09),
        62 => Some(32),
        67 => Some(0xff08),
        68 => Some(96),
        69 => Some(45),
        70 => Some(61),
        71 => Some(91),
        72 => Some(93),
        73 => Some(92),
        74 => Some(59),
        75 => Some(39),
        76 => Some(47),
        92 => Some(0xff55),
        93 => Some(0xff56),
        111 => Some(0xff1b),
        112 => Some(0xffff),
        113 | 114 => Some(0xffe3),
        115 => Some(0xffe5),
        117 | 118 => Some(0xffeb),
        122 => Some(0xff50),
        123 => Some(0xff57),
        124 => Some(0xff63),
        131..=142 => Some((0xffbe + code - 131) as _),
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
    let window = super::find_window(id)?;
    let d = unsafe { XOpenDisplay(std::ptr::null()) };
    if d.is_null() {
        return Err("X11 display is unavailable".into());
    }
    let result = (|| unsafe {
        match p.first().copied() {
            Some("resize") if p.len() == 3 => {
                let (w, h) = (n(1)?, n(2)?);
                if !(1..=8192).contains(&w) || !(1..=8192).contains(&h) {
                    return Err("invalid window size".into());
                }
                XResizeWindow(d, id as _, sx(w) as _, sy(h) as _);
            }
            Some("pointer") if p.len() == 7 => {
                let action = n(1)?;
                let button = n(5)?;
                XTestFakeMotionEvent(
                    d,
                    -1,
                    window.x().map_err(|e| e.to_string())? + sx(n(2)?),
                    window.y().map_err(|e| e.to_string())? + sy(n(3)?),
                    0,
                );
                let down = action == 0 || action == 11;
                let up = action == 1 || action == 3 || action == 12;
                if down {
                    XRaiseWindow(d, id as _);
                    XSetInputFocus(d, id as _, 1, 0);
                }
                if down || up {
                    XTestFakeButtonEvent(
                        d,
                        match button {
                            2 => 3,
                            4 => 2,
                            _ => 1,
                        },
                        down as _,
                        0,
                    );
                }
            }
            Some("scroll") if p.len() == 7 => {
                XTestFakeMotionEvent(
                    d,
                    -1,
                    window.x().map_err(|e| e.to_string())? + sx(n(1)?),
                    window.y().map_err(|e| e.to_string())? + sy(n(2)?),
                    0,
                );
                for (v, positive, negative) in [(f(3)?, 7, 6), (f(4)?, 4, 5)] {
                    if v != 0.0 {
                        let b = if v > 0.0 { positive } else { negative };
                        XTestFakeButtonEvent(d, b, 1, 0);
                        XTestFakeButtonEvent(d, b, 0, 0);
                    }
                }
            }
            Some("keyboard") if p.len() == 5 => {
                if let Some(sym) = keysym(n(2)?) {
                    let key = XKeysymToKeycode(d, sym);
                    if key != 0 {
                        XTestFakeKeyEvent(d, key as _, (n(1)? == 0) as _, 0);
                    }
                }
            }
            _ => return Err("invalid host window event".into()),
        }
        XFlush(d);
        Ok(())
    })();
    unsafe {
        XCloseDisplay(d);
    };
    result
}
