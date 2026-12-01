//! Requirement 18: real pseudo-terminal backend for the NEKO terminal app.
//!
//! `top` / `vi` / `less` only work when the child owns a tty: they query the
//! window size, switch to the alternate screen and read single keystrokes.
//! A `ProcessBuilder` pipe cannot provide that, so the interactive shell is
//! started with `libc::forkpty` and runs `execvp`.
//!
//! JNI surface (Kotlin side: `io.github.androiddesktop.TerminalPty`):
//!  - `nativeOpen(argv, cwd, env, cols, rows)` -> packed `(pid << 32) | masterFd`,
//!    or -1 on failure (throws `IllegalStateException` with the reason).
//!  - `nativeRead` / `nativeWrite` / `nativeResize` / `nativeWaitPid` / `nativeClose`
//!  - `nativeForegroundPgrp` -> foreground process group of the pty, used to
//!    detect that a child (TUI) currently owns the terminal.

use crate::{jni_string_arg, jni_string_array_arg};
use jni::objects::{JByteArray, JClass, JObjectArray, JString};
use jni::sys::{jboolean, jint, jlong, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use std::ffi::CString;
use std::os::raw::{c_char, c_int, c_void};

pub struct PtyChild {
    pub master: c_int,
    pub pid: c_int,
}

/// Forks a child on a new pseudo terminal and execs `args`.
///
/// Everything the child needs (argv/envp strings) is allocated before the fork
/// so the child only performs `chdir` / `setenv` / `execvp`.
pub fn open(
    args: &[String],
    cwd: &str,
    env: &[String],
    cols: u16,
    rows: u16,
) -> Result<PtyChild, String> {
    if args.is_empty() {
        return Err("pty argv is empty".to_string());
    }
    let cwd = if cwd.is_empty() {
        None
    } else {
        Some(CString::new(cwd).map_err(|error| format!("pty cwd invalid: {error}"))?)
    };
    let env_pairs: Vec<(CString, CString)> = env
        .iter()
        .filter_map(|entry| entry.split_once('='))
        .filter_map(|(key, value)| {
            Some((CString::new(key).ok()?, CString::new(value).ok()?))
        })
        .collect();
    let envp: Vec<CString> = env_pairs
        .iter()
        .map(|(key, value)| {
            let mut entry = key.to_bytes().to_vec();
            entry.push(b'=');
            entry.extend_from_slice(value.to_bytes());
            CString::new(entry).unwrap_or_default()
        })
        .collect();
    let argv: Vec<CString> = args
        .iter()
        .map(|arg| CString::new(arg.as_str()))
        .collect::<Result<Vec<_>, _>>()
        .map_err(|error| format!("pty argv invalid: {error}"))?;
    let mut argv_ptrs: Vec<*const c_char> = argv.iter().map(|arg| arg.as_ptr()).collect();
    argv_ptrs.push(std::ptr::null());
    let mut envp_ptrs: Vec<*const c_char> = envp.iter().map(|entry| entry.as_ptr()).collect();
    envp_ptrs.push(std::ptr::null());
    // 绝对路径（我们的 sh / proot 都是绝对路径）走 execve：fork 之后不再分配内存，
    // 避免在多线程 JVM 里碰上 malloc 锁。相对命令名才回退 execvp + setenv。
    let absolute = args[0].starts_with('/');

    let winsize = libc::winsize {
        ws_row: rows.max(1),
        ws_col: cols.max(1),
        ws_xpixel: 0,
        ws_ypixel: 0,
    };
    let mut master: c_int = -1;
    let pid = unsafe {
        libc::forkpty(
            &mut master,
            std::ptr::null_mut(),
            std::ptr::null(),
            &winsize,
        )
    };
    if pid < 0 {
        return Err(format!("forkpty failed: {}", std::io::Error::last_os_error()));
    }
    if pid == 0 {
        // Child: the pty is already our controlling terminal (login_tty inside forkpty).
        unsafe {
            if let Some(dir) = cwd.as_ref() {
                libc::chdir(dir.as_ptr());
            }
            if absolute {
                libc::execve(argv_ptrs[0], argv_ptrs.as_ptr(), envp_ptrs.as_ptr());
            } else {
                for (key, value) in &env_pairs {
                    libc::setenv(key.as_ptr(), value.as_ptr(), 1);
                }
                libc::execvp(argv_ptrs[0], argv_ptrs.as_ptr());
            }
            libc::_exit(127);
        }
    }
    Ok(PtyChild { master, pid })
}

/// Blocking read from the pty master; retries on EINTR.
pub fn read_fd(fd: c_int, buffer: &mut [u8]) -> isize {
    loop {
        let read = unsafe {
            libc::read(
                fd,
                buffer.as_mut_ptr() as *mut c_void,
                buffer.len(),
            )
        };
        if read < 0 && std::io::Error::last_os_error().raw_os_error() == Some(libc::EINTR) {
            continue;
        }
        return read;
    }
}

/// Blocking write to the pty master; retries on EINTR.
pub fn write_fd(fd: c_int, buffer: &[u8]) -> isize {
    loop {
        let written = unsafe { libc::write(fd, buffer.as_ptr() as *const c_void, buffer.len()) };
        if written < 0 && std::io::Error::last_os_error().raw_os_error() == Some(libc::EINTR) {
            continue;
        }
        return written;
    }
}

/// Applies `TIOCSWINSZ`; the kernel then sends SIGWINCH to the foreground group.
pub fn resize(fd: c_int, cols: u16, rows: u16) -> bool {
    let winsize = libc::winsize {
        ws_row: rows.max(1),
        ws_col: cols.max(1),
        ws_xpixel: 0,
        ws_ypixel: 0,
    };
    unsafe { libc::ioctl(fd, libc::TIOCSWINSZ, &winsize) == 0 }
}

/// Waits for the pty child and returns a shell-style exit code (128 + signal when killed).
pub fn wait_pid(pid: c_int) -> c_int {
    let mut status: c_int = 0;
    loop {
        let result = unsafe { libc::waitpid(pid, &mut status, 0) };
        if result < 0 {
            if std::io::Error::last_os_error().raw_os_error() == Some(libc::EINTR) {
                continue;
            }
            return -1;
        }
        if libc::WIFEXITED(status) {
            return libc::WEXITSTATUS(status);
        }
        if libc::WIFSIGNALED(status) {
            return 128 + libc::WTERMSIG(status);
        }
        return 0;
    }
}

fn throw(env: &mut JNIEnv, message: String) {
    let _ = env.throw_new("java/lang/IllegalStateException", message);
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_TerminalPty_nativeOpen(
    mut env: JNIEnv,
    _class: JClass,
    argv: JObjectArray,
    cwd: JString,
    env_array: JObjectArray,
    cols: jint,
    rows: jint,
) -> jlong {
    let result = (|| {
        let argv = jni_string_array_arg(&mut env, &argv, "pty argv")?;
        let cwd = jni_string_arg(&mut env, &cwd, "pty cwd")?;
        let env = jni_string_array_arg(&mut env, &env_array, "pty env")?;
        open(
            &argv,
            &cwd,
            &env,
            cols.clamp(1, 2000) as u16,
            rows.clamp(1, 2000) as u16,
        )
    })();
    match result {
        Ok(child) => ((child.pid as i64) << 32) | (child.master as i64 & 0xFFFF_FFFF),
        Err(error) => {
            throw(&mut env, error);
            -1
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_TerminalPty_nativeRead(
    env: JNIEnv,
    _class: JClass,
    fd: jint,
    buffer: JByteArray,
    len: jint,
) -> jint {
    if len <= 0 {
        return 0;
    }
    let mut scratch = vec![0u8; len as usize];
    let read = read_fd(fd, &mut scratch);
    if read <= 0 {
        return read as jint;
    }
    let read = read as usize;
    let signed: Vec<i8> = scratch[..read].iter().map(|byte| *byte as i8).collect();
    match env.set_byte_array_region(&buffer, 0, &signed) {
        Ok(()) => read as jint,
        Err(_) => -1,
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_TerminalPty_nativeWrite(
    mut env: JNIEnv,
    _class: JClass,
    fd: jint,
    buffer: JByteArray,
    len: jint,
) -> jint {
    if len <= 0 {
        return 0;
    }
    let data = match env.convert_byte_array(&buffer) {
        Ok(data) => data,
        Err(error) => {
            throw(&mut env, format!("pty write buffer read failed: {error}"));
            return -1;
        }
    };
    let len = (len as usize).min(data.len());
    write_fd(fd, &data[..len]) as jint
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_TerminalPty_nativeResize(
    _env: JNIEnv,
    _class: JClass,
    fd: jint,
    cols: jint,
    rows: jint,
) -> jboolean {
    if fd < 0 || cols <= 0 || rows <= 0 {
        return JNI_FALSE;
    }
    if resize(
        fd,
        cols.clamp(1, 2000) as u16,
        rows.clamp(1, 2000) as u16,
    ) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_TerminalPty_nativeWaitPid(
    _env: JNIEnv,
    _class: JClass,
    pid: jint,
) -> jint {
    if pid <= 0 {
        return -1;
    }
    wait_pid(pid)
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_TerminalPty_nativeClose(
    _env: JNIEnv,
    _class: JClass,
    fd: jint,
) {
    if fd >= 0 {
        unsafe {
            libc::close(fd);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_TerminalPty_nativeForegroundPgrp(
    _env: JNIEnv,
    _class: JClass,
    fd: jint,
) -> jint {
    if fd < 0 {
        return -1;
    }
    unsafe { libc::tcgetpgrp(fd) }
}
