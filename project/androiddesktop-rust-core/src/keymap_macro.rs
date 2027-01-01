use crate::{jni_int_array, jni_string_arg};
use jni::objects::{JClass, JString};
use jni::sys::{jint, jintArray};
use jni::JNIEnv;

// MotionEvent actions followed by their operands. Wait and slide are scheduler operations.
const DOWN: i32 = 0;
const UP: i32 = 1;
const MOVE: i32 = 2;
const WAIT: i32 = 3;
const SLIDE: i32 = 4;

fn compile(commands: &str, width: i32, height: i32) -> Result<Vec<i32>, String> {
    let mut code = Vec::new();
    let mut held = false;
    for (i, line) in commands.lines().enumerate() {
        let fields: Vec<_> = line.split_whitespace().collect();
        let error = |message: &str| format!("第 {} 行，{message}", i + 1);
        let number = |s: &str| {
            s.parse::<i32>()
                .ok()
                .filter(|v| *v >= 0)
                .ok_or_else(|| error("参数必须是非负整数"))
        };
        let point = |x: &str, y: &str| {
            let (x, y) = (number(x)?, number(y)?);
            if x >= width || y >= height {
                return Err(error("坐标超出绑定的分辨率"));
            }
            Ok((x, y))
        };
        match fields.as_slice() {
            [] => continue,
            ["wait", ms] => code.extend([WAIT, number(ms)?]),
            ["move", x, y] if held => {
                let (x, y) = point(x, y)?;
                code.extend([MOVE, x, y]);
            }
            ["up"] if held => {
                code.push(UP);
                held = false;
            }
            ["move", ..] | ["up"] if !held => return Err(error("请先用 down 按下")),
            ["tap" | "down" | "swipe", ..] if held => return Err(error("请先用 up 松开")),
            ["tap" | "down", x, y] => {
                let (x, y) = point(x, y)?;
                code.extend([DOWN, x, y]);
                held = fields[0] == "down";
                if !held {
                    code.push(UP);
                }
            }
            ["swipe", x, y, tx, ty, ms] => {
                let (x, y) = point(x, y)?;
                let (tx, ty) = point(tx, ty)?;
                let duration = number(ms)?;
                if duration == 0 {
                    return Err(error("滑动时间必须大于 0 毫秒"));
                }
                code.extend([DOWN, x, y, SLIDE, tx, ty, duration, UP]);
            }
            _ => return Err(error("命令或参数数量不正确")),
        }
    }
    if held {
        return Err("请在宏结束前用 up 松开".into());
    }
    if code.is_empty() {
        return Err("请输入宏命令".into());
    }
    Ok(code)
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_keymapCompile(
    mut env: JNIEnv,
    _class: JClass,
    commands: JString,
    width: jint,
    height: jint,
) -> jintArray {
    let result = jni_string_arg(&mut env, &commands, "keymap commands")
        .and_then(|text| compile(&text, width, height));
    match result {
        Ok(code) => jni_int_array(&mut env, &code, "Keymap macro"),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}
