//! Files that are damaged, cut short or nonsense must give a clear error or a sane answer. Never a crash or a hang.
use std::time::{Duration, Instant};
const REC: &[u8] = include_bytes!("data/two_laps.trk");
const TRACK: &[u8] = include_bytes!("data/two_laps.json");
fn json(r: &[u8]) -> Result<serde_json::Value, String> {
    track_core::process(r, TRACK).map(|j| serde_json::from_str(&j).unwrap())
}
struct Rng(u64);
impl Rng {
    fn next(&mut self, n: usize) -> usize {
        self.0 ^= self.0 << 13;
        self.0 ^= self.0 >> 7;
        self.0 ^= self.0 << 17;
        (self.0 % n as u64) as usize
    }
}

#[test]
fn good_file_gives_two_laps() {
    let j = json(REC).unwrap();
    let laps = j["laps"].as_array().unwrap();
    assert_eq!(laps.len(), 2);
    assert!(j["quality"]["converged"].as_bool().unwrap());
    for l in laps {
        let s: f64 = l["sectors"].as_array().unwrap().iter().map(|x| x.as_f64().unwrap()).sum();
        assert_eq!(l["sectors"].as_array().unwrap().len(), 3);
        assert!((s - l["time"].as_f64().unwrap()).abs() < 1e-6);
    }
    assert_eq!(j["meta"]["racer_id"], "demo-racer");
}
#[test]
fn cut_files_never_crash() {
    for k in 0..12 {
        let _ = json(&REC[..REC.len() * k / 12]);
    }
}
#[test]
fn damaged_chunks_are_skipped() {
    let mut r = Rng(7);
    for _ in 0..4 {
        let mut b = REC.to_vec();
        for _ in 0..3 {
            let i = b.len() / 3 + r.next(b.len() / 2);
            b[i] ^= 0x55;
        }
        let j = json(&b).unwrap();
        assert!(j["quality"]["file"]["damaged_bytes"].as_u64().unwrap() > 0);
        assert_eq!(j["laps"].as_array().unwrap().len(), 2);
    }
}
#[test]
fn valid_chunks_with_wild_values_never_crash_or_hang() {
    let mut r = Rng(99);
    for round in 0..12 {
        let mut out = vec![];
        let mut i = 0;
        while i < REC.len() {
            let n = u32::from_le_bytes(REC[i + 4..i + 8].try_into().unwrap()) as usize;
            let mut c = REC[i + 12..i + 12 + n].to_vec();
            for _ in 0..(round + 1) {
                let k = r.next(c.len());
                c[k] = r.next(256) as u8;
            }
            out.extend(b"TKC1");
            out.extend((n as u32).to_le_bytes());
            out.extend(crc32fast::hash(&c).to_le_bytes());
            out.extend(c);
            i += 12 + n;
        }
        let t = Instant::now();
        let _ = json(&out);
        assert!(t.elapsed() < Duration::from_secs(30), "too slow: {:?}", t.elapsed());
    }
}
#[test]
fn bad_inputs_are_explained() {
    assert!(json(b"").unwrap_err().contains("no motion data"));
    assert!(json(&[0xff; 5000]).is_err());
    assert!(track_core::process(REC, b"{}").unwrap_err().contains("track file"));
    assert!(track_core::process(REC, br#"{"name":"x","origin":[0,0],"centre":[[0,0]],"half_width":[4]}"#).is_err());
}
#[test]
fn c_interface_round_trip() {
    unsafe {
        let (mut p, mut n) = (std::ptr::null_mut(), 0usize);
        assert_eq!(track_core::ffi::track_core_process(REC.as_ptr(), REC.len(), TRACK.as_ptr(), TRACK.len(), &mut p, &mut n), 0);
        assert!(n > 1000);
        track_core::ffi::track_core_free(p, n);
        assert_eq!(track_core::ffi::track_core_process(REC.as_ptr(), 10, TRACK.as_ptr(), TRACK.len(), &mut p, &mut n), 1);
        track_core::ffi::track_core_free(p, n);
    }
}

fn chunk(b: &[u8]) -> Vec<u8> {
    let mut o = b"TKC1".to_vec();
    o.extend((b.len() as u32).to_le_bytes());
    o.extend(crc32fast::hash(b).to_le_bytes());
    o.extend(b);
    o
}
#[test]
fn unknown_record_kinds_are_skipped() {
    let mut extra = vec![];
    for kind in [8u8, 200] {
        extra.push(kind);
        extra.extend(5i64.to_le_bytes());
        extra.extend(3u16.to_le_bytes());
        extra.extend([1, 2, 3]);
    }
    let mut f = chunk(&extra);
    f.extend(REC);
    let j = json(&f).unwrap();
    assert_eq!(j["laps"].as_array().unwrap().len(), 2);
    assert_eq!(j["quality"]["file"]["rejected_records"], json(REC).unwrap()["quality"]["file"]["rejected_records"]);
}
#[test]
fn check_works_without_a_track() {
    let j: serde_json::Value = serde_json::from_str(&track_core::check(REC).unwrap()).unwrap();
    assert!((j["accelerometer"]["per_second"].as_f64().unwrap() - 200.0).abs() < 2.0);
    assert!(j["path"]["distance_m"].as_f64().unwrap() > 1000.0);
}
#[test]
fn wrong_track_is_explained() {
    let mut t: serde_json::Value = serde_json::from_slice(TRACK).unwrap();
    t["origin"][0] = (t["origin"][0].as_f64().unwrap() + 0.05).into();
    assert!(track_core::process(REC, t.to_string().as_bytes()).unwrap_err().contains("not made at"));
}
#[test]
fn corners_for_live_calls_match_the_report() {
    let c: serde_json::Value = serde_json::from_str(&track_core::corners(TRACK).unwrap()).unwrap();
    let r = json(REC).unwrap();
    assert_eq!(c["corners"], r["corners"]);
    assert!(c["length"].as_f64().unwrap() > 50.0);
    assert!(track_core::corners(b"{}").unwrap_err().contains("track file"));
}
