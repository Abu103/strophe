//! Process start time helpers for the first-frame milestone.

#[cfg(windows)]
fn file_time_to_u64(ft: &FileTime) -> u64 {
    ((ft.high as u64) << 32) | ft.low as u64
}

#[cfg(windows)]
#[repr(C)]
struct FileTime {
    low: u32,
    high: u32,
}

#[cfg(windows)]
unsafe extern "system" {
    fn GetProcessTimes(
        process: *mut std::ffi::c_void,
        creation: *mut FileTime,
        exit: *mut FileTime,
        kernel: *mut FileTime,
        user: *mut FileTime,
    ) -> i32;
    fn GetCurrentProcess() -> *mut std::ffi::c_void;
    fn GetSystemTimeAsFileTime(time: *mut FileTime);
}

/// Milliseconds since this process started, where the platform exposes it.
#[cfg(windows)]
pub fn millis_since_process_start() -> Option<u64> {
    // SAFETY: plain Win32 calls with valid pointers to local storage.
    unsafe {
        let mut creation = FileTime { low: 0, high: 0 };
        let mut exit = FileTime { low: 0, high: 0 };
        let mut kernel = FileTime { low: 0, high: 0 };
        let mut user = FileTime { low: 0, high: 0 };
        if GetProcessTimes(
            GetCurrentProcess(),
            &mut creation,
            &mut exit,
            &mut kernel,
            &mut user,
        ) == 0
        {
            return None;
        }
        let mut now = FileTime { low: 0, high: 0 };
        GetSystemTimeAsFileTime(&mut now);
        let created = file_time_to_u64(&creation);
        let current = file_time_to_u64(&now);
        let delta = current.saturating_sub(created);
        Some(delta / 10_000)
    }
}

#[cfg(any(target_os = "android", target_os = "linux"))]
pub fn millis_since_process_start() -> Option<u64> {
    let stat = std::fs::read_to_string("/proc/self/stat").ok()?;
    let rest = &stat[stat.rfind(')')? + 2..];
    let start_ticks: f64 = rest.split(' ').nth(19)?.parse().ok()?;
    let uptime = std::fs::read_to_string("/proc/uptime").ok()?;
    let uptime: f64 = uptime.split(' ').next()?.parse().ok()?;
    Some((((uptime - start_ticks / 100.0) * 1000.0).max(0.0)) as u64)
}

#[cfg(not(any(windows, target_os = "android", target_os = "linux")))]
pub fn millis_since_process_start() -> Option<u64> {
    None
}
