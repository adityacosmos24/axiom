//! C interface used by the Android, iPhone and server apps. A failure never crashes the caller.
use std::{panic::catch_unwind, ptr, slice};

/// Returns 0 with a JSON report, or 1 with an error message. Free `*out` with `track_core_free`.
/// # Safety
/// The inputs must point to `rec_len` and `track_len` readable bytes; `out` and `out_len` must be writable.
#[no_mangle]
pub unsafe extern "C" fn track_core_process(
    rec: *const u8,
    rec_len: usize,
    track: *const u8,
    track_len: usize,
    out: *mut *mut u8,
    out_len: *mut usize,
) -> i32 {
    if rec.is_null() || track.is_null() || out.is_null() || out_len.is_null() {
        return 2;
    }
    let (r, t) = (slice::from_raw_parts(rec, rec_len), slice::from_raw_parts(track, track_len));
    let (code, text) = match catch_unwind(|| crate::process(r, t)) {
        Ok(Ok(j)) => (0, j),
        Ok(Err(e)) => (1, e),
        Err(_) => (1, "internal error".into()),
    };
    let b = text.into_bytes().into_boxed_slice();
    *out_len = b.len();
    *out = Box::into_raw(b) as *mut u8;
    code
}
/// # Safety
/// `p` and `len` must come from `track_core_process`, once.
#[no_mangle]
pub unsafe extern "C" fn track_core_free(p: *mut u8, len: usize) {
    if !p.is_null() {
        drop(Box::from_raw(ptr::slice_from_raw_parts_mut(p, len)));
    }
}
