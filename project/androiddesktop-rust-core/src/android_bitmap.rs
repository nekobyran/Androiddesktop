//! Locks a mutable Android software bitmap for one synchronous render pass.
//! The view owns both buffers; no pointer survives AndroidBitmap_unlockPixels.

use jni::objects::JObject;
use jni::sys::{jint, jobject};
use jni::JNIEnv;
use std::{ffi::c_void, ptr, slice};

#[repr(C)]
#[derive(Default)]
struct Info {
    width: u32,
    height: u32,
    stride: u32,
    format: i32,
    flags: u32,
}

#[link(name = "jnigraphics")]
extern "C" {
    fn AndroidBitmap_getInfo(env: *mut jni::sys::JNIEnv, bitmap: jobject, info: *mut Info) -> jint;
    fn AndroidBitmap_lockPixels(
        env: *mut jni::sys::JNIEnv,
        bitmap: jobject,
        pixels: *mut *mut c_void,
    ) -> jint;
    fn AndroidBitmap_unlockPixels(env: *mut jni::sys::JNIEnv, bitmap: jobject) -> jint;
}

pub(super) type Rgba = [u8; 4];

pub(super) struct Pixels<'a> {
    pub width: usize,
    pub height: usize,
    pub data: &'a mut [Rgba],
}

pub(super) fn with_pixels<T>(
    env: &JNIEnv,
    object: &JObject,
    render: impl FnOnce(Pixels<'_>) -> T,
) -> Result<T, &'static str> {
    let mut info = Info::default();
    let jni = env.get_raw();
    let bitmap = object.as_raw();
    // SAFETY: the local reference belongs to this JNI call. Both image buffers
    // are ARGB_8888 bitmaps created by CanvasWallpaperMask on the UI thread.
    if unsafe { AndroidBitmap_getInfo(jni, bitmap, &mut info) } != 0 {
        return Err("Could not inspect wallpaper bitmap");
    }
    const RGBA_8888: i32 = 1;
    if info.format != RGBA_8888 || info.stride != info.width * 4 {
        return Err("Expected a packed four-channel wallpaper bitmap");
    }
    let mut address = ptr::null_mut();
    // SAFETY: the NDK holds this buffer in place until the matching unlock.
    if unsafe { AndroidBitmap_lockPixels(jni, bitmap, &mut address) } != 0 {
        return Err("Could not lock wallpaper pixels");
    }
    let width = info.width as usize;
    let height = info.height as usize;
    // SAFETY: NDK reports the size and stride above. Buffers are private,
    // distinct and never used by Kotlin during this synchronous callback.
    let data = unsafe { slice::from_raw_parts_mut(address.cast::<Rgba>(), width * height) };
    let result = render(Pixels {
        width,
        height,
        data,
    });
    // SAFETY: the closure cannot retain a reference to the locked slice.
    if unsafe { AndroidBitmap_unlockPixels(jni, bitmap) } != 0 {
        return Err("Could not unlock wallpaper pixels");
    }
    Ok(result)
}
