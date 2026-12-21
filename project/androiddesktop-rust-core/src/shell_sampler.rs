use std::fs;
use std::time::{SystemTime, UNIX_EPOCH};

use jni::objects::{JClass, JDoubleArray};
use jni::sys::{jdoubleArray, jlong};
use jni::JNIEnv;

const USER_HZ: f64 = 100.0;
const MAX_CPU_PERCENT: f64 = 10_000.0;

fn parse_vm_rss_kb(status: &str) -> i64 {
    for line in status.lines() {
        let Some(rest) = line.strip_prefix("VmRSS:") else {
            continue;
        };
        if !rest.chars().next().is_some_and(|value| value.is_whitespace()) {
            continue;
        }
        let mut fields = rest.split_whitespace();
        let Some(value) = fields.next() else {
            continue;
        };
        if fields.next() != Some("kB") {
            continue;
        }
        return value
            .parse::<i64>()
            .ok()
            .filter(|value| *value >= 0)
            .unwrap_or(-1);
    }
    -1
}

fn parse_cpu_ticks(stat: &str) -> i64 {
    let Some(separator) = stat.rfind(')') else {
        return -1;
    };
    let tail: Vec<&str> = stat[separator + 1..].split_whitespace().collect();
    if tail.len() < 14 {
        return -1;
    }
    let Ok(utime) = tail[11].parse::<i64>() else {
        return -1;
    };
    let Ok(stime) = tail[12].parse::<i64>() else {
        return -1;
    };
    if utime < 0 || stime < 0 {
        return -1;
    }
    utime.checked_add(stime).unwrap_or(-1)
}

fn percent_from_ticks(current_ticks: i64, previous_ticks: i64, elapsed_ms: i64) -> f64 {
    if current_ticks < 0 || previous_ticks < 0 || elapsed_ms <= 0 {
        return -1.0;
    }
    let Some(delta) = current_ticks.checked_sub(previous_ticks) else {
        return -1.0;
    };
    if delta < 0 {
        return -1.0;
    }
    let percent =
        (delta as f64 / USER_HZ) / (elapsed_ms as f64 / 1_000.0) * 100.0;
    if !percent.is_finite() || percent < 0.0 {
        -1.0
    } else {
        percent.min(MAX_CPU_PERCENT)
    }
}

fn sample_values(
    previous_ticks: i64,
    previous_ms: i64,
    status: Option<&str>,
    stat: Option<&str>,
    unix_ms: i64,
) -> [f64; 4] {
    let rss_kb = status.map(parse_vm_rss_kb).unwrap_or(-1);
    let ticks = stat.map(parse_cpu_ticks).unwrap_or(-1);
    let elapsed_ms = unix_ms.checked_sub(previous_ms).unwrap_or(-1);
    let cpu_percent = percent_from_ticks(ticks, previous_ticks, elapsed_ms);
    [
        cpu_percent,
        rss_kb as f64,
        ticks as f64,
        unix_ms as f64,
    ]
}

fn unix_ms_now() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .ok()
        .and_then(|duration| i64::try_from(duration.as_millis()).ok())
        .unwrap_or(-1)
}

fn read_sample(previous_ticks: i64, previous_ms: i64) -> [f64; 4] {
    let status = fs::read_to_string("/proc/self/status").ok();
    let stat = fs::read_to_string("/proc/self/stat").ok();
    let unix_ms = unix_ms_now();
    sample_values(
        previous_ticks,
        previous_ms,
        status.as_deref(),
        stat.as_deref(),
        unix_ms,
    )
}

fn jni_double_array(env: &mut JNIEnv, values: &[f64], label: &str) -> jdoubleArray {
    let array: JDoubleArray = match env.new_double_array(values.len() as i32) {
        Ok(array) => array,
        Err(error) => {
            let _ = env.throw_new(
                "java/lang/IllegalStateException",
                format!("{label} allocation failed: {error}"),
            );
            return std::ptr::null_mut();
        }
    };
    if let Err(error) = env.set_double_array_region(&array, 0, values) {
        let _ = env.throw_new(
            "java/lang/IllegalStateException",
            format!("{label} write failed: {error}"),
        );
        return std::ptr::null_mut();
    }
    array.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_shellSample(
    mut env: JNIEnv,
    _class: JClass,
    previous_ticks: jlong,
    previous_ms: jlong,
) -> jdoubleArray {
    let values = read_sample(previous_ticks, previous_ms);
    jni_double_array(&mut env, &values, "shell sample")
}

#[cfg(test)]
mod tests {
    use super::*;

    const STATUS: &str = "Name:\tqs\nVmRSS:\t  2048 kB\nVmPeak:\t 4096 kB\n";
    const STAT: &str =
        "1234 (shell (self)) S 1 1 1 1 1 0 0 0 0 0 120 30 999 999\n";

    #[test]
    fn parses_vm_rss_and_main_process_ticks() {
        assert_eq!(parse_vm_rss_kb(STATUS), 2048);
        assert_eq!(parse_vm_rss_kb("VmRSS: 2048 MB"), -1);
        assert_eq!(parse_vm_rss_kb("Name: qs"), -1);
        assert_eq!(parse_cpu_ticks(STAT), 150);
        assert_eq!(parse_cpu_ticks("1234 (qs) S 1 2 3"), -1);
        assert_eq!(parse_cpu_ticks("1234 qs S 1 1 1 1 1 0 0 0 0 0 1 2"), -1);
    }

    #[test]
    fn calculates_cpu_percent_with_first_sample_and_cap() {
        assert_eq!(percent_from_ticks(150, -1, 5000), -1.0);
        assert_eq!(percent_from_ticks(150, 100, 5000), 10.0);
        assert_eq!(percent_from_ticks(1000, 0, 5000), 200.0);
        assert_eq!(percent_from_ticks(60_000, 0, 1000), 10_000.0);
        assert_eq!(percent_from_ticks(100, 150, 5000), -1.0);
        assert_eq!(percent_from_ticks(150, 100, 0), -1.0);
    }

    #[test]
    fn returns_partial_samples_and_sentinels() {
        let first = sample_values(-1, 0, Some(STATUS), Some(STAT), 10_000);
        assert_eq!(first, [-1.0, 2048.0, 150.0, 10_000.0]);

        let next_stat =
            "1234 (shell (self)) S 1 1 1 1 1 0 0 0 0 0 170 30 999 999\n";
        let next = sample_values(150, 10_000, Some(STATUS), Some(next_stat), 15_000);
        assert_eq!(next, [10.0, 2048.0, 200.0, 15_000.0]);

        let missing_rss = sample_values(150, 10_000, None, Some(STAT), 15_000);
        assert_eq!(missing_rss, [0.0, -1.0, 150.0, 15_000.0]);
        let missing_stat = sample_values(150, 10_000, Some(STATUS), None, 15_000);
        assert_eq!(missing_stat, [-1.0, 2048.0, -1.0, 15_000.0]);
    }
}
