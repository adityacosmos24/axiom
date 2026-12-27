//! Session file: a stream of chunks, each "TKC1" | u32 length | u32 CRC-32 | records (little-endian).
//! The recorder appends one chunk about every second. After a crash, everything up to the last whole chunk is readable.
//!
//! Records: u8 kind | i64 time in ns (one monotonic clock for every sensor) | fields
//!   1 accel 3×f32 m/s²   2 gyro 3×f32 rad/s   3 magnetometer 3×f32 µT   4 barometer f32 hPa
//!   5 GPS: f64 lat, f64 lon, f64 alt, f32 speed m/s, f32 bearing °, f32 position accuracy m, f32 speed accuracy m/s
//!   6 metadata: u16 length + JSON (racer_id, session_id, device, ...)
//!   7 clock: i64 GPS time in ms since 1970, to line up several racers
//!   8 raw satellite data: u16 length + one epoch (layout in the app's RawGnss.kt), kept for later correction work
//!   9 mark: u16 length + text, a button pressed during a track survey (see survey.rs)
//!   Every kind from 8 up is u16 length + bytes, so an older engine can skip kinds it does not know.
use nalgebra::Vector3;
use serde::Serialize;

#[derive(Clone, Copy, Debug)]
pub struct Gps {
    pub t: f64,
    pub lat: f64,
    pub lon: f64,
    pub alt: f64,
    pub speed: f64,
    pub bearing: f64,
    pub hacc: f64,
    pub sacc: f64,
}

#[derive(Default, Debug)]
pub struct Session {
    pub accel: Vec<(f64, Vector3<f64>)>,
    pub gyro: Vec<(f64, Vector3<f64>)>,
    pub mag: Vec<(f64, Vector3<f64>)>,
    pub baro: Vec<(f64, f64)>,
    pub gps: Vec<Gps>,
    pub clock: Vec<(f64, i64)>,
    pub raw_gnss: usize,
    pub marks: Vec<(f64, String)>,
    pub meta: Option<serde_json::Value>,
    pub health: Health,
}

#[derive(Default, Debug, Serialize, Clone)]
pub struct Health {
    pub chunks: usize,
    pub damaged_bytes: usize,
    pub rejected_records: usize,
}

struct Cur<'a>(&'a [u8]);
impl<'a> Cur<'a> {
    fn take<const N: usize>(&mut self) -> Option<[u8; N]> {
        let (a, b) = self.0.split_at_checked(N)?;
        self.0 = b;
        a.try_into().ok()
    }
    fn f32(&mut self) -> Option<f64> {
        self.take().map(|b| f32::from_le_bytes(b) as f64)
    }
    fn f64(&mut self) -> Option<f64> {
        self.take().map(f64::from_le_bytes)
    }
    fn i64(&mut self) -> Option<i64> {
        self.take().map(i64::from_le_bytes)
    }
    fn v3(&mut self) -> Option<Vector3<f64>> {
        Some(Vector3::new(self.f32()?, self.f32()?, self.f32()?))
    }
}

impl Session {
    pub fn parse(data: &[u8]) -> Result<Session, String> {
        let mut s = Session::default();
        let mut i = 0;
        while i + 12 <= data.len() {
            let len = u32::from_le_bytes(data[i + 4..i + 8].try_into().unwrap()) as usize;
            let crc = u32::from_le_bytes(data[i + 8..i + 12].try_into().unwrap());
            let end = (i + 12).checked_add(len).filter(|e| *e <= data.len());
            match end {
                Some(e) if &data[i..i + 4] == b"TKC1" && crc32fast::hash(&data[i + 12..e]) == crc => {
                    s.records(&data[i + 12..e]);
                    s.health.chunks += 1;
                    i = e;
                }
                _ => {
                    i += 1;
                    s.health.damaged_bytes += 1;
                } // look for the next good chunk
            }
        }
        s.health.damaged_bytes += data.len() - i;
        // times are seconds on the phone's clock so far; make them start at the first motion reading
        let t0 = s.accel.iter().chain(&s.gyro).map(|r| r.0).min_by(f64::total_cmp).ok_or("no motion data in this recording")?;
        for r in s.accel.iter_mut().chain(&mut s.gyro).chain(&mut s.mag) {
            r.0 -= t0;
        }
        for r in &mut s.baro {
            r.0 -= t0;
        }
        for r in &mut s.gps {
            r.t -= t0;
        }
        for c in &mut s.clock {
            c.0 -= t0;
        }
        for m in &mut s.marks {
            m.0 -= t0;
        }
        s.marks.sort_by(|a, b| a.0.total_cmp(&b.0));
        fn tidy<T>(v: &mut Vec<T>, t: impl Fn(&T) -> f64) {
            v.sort_by(|a, b| t(a).total_cmp(&t(b)));
            v.dedup_by(|b, a| t(b) <= t(a));
        }
        tidy(&mut s.accel, |x| x.0);
        tidy(&mut s.gyro, |x| x.0);
        tidy(&mut s.mag, |x| x.0);
        tidy(&mut s.baro, |x| x.0);
        tidy(&mut s.gps, |x| x.t);
        Ok(s)
    }

    fn records(&mut self, chunk: &[u8]) {
        let mut c = Cur(chunk);
        while !c.0.is_empty() {
            let Some(()) = (|| {
                let [kind] = c.take::<1>()?;
                let t = c.i64()?;
                let mut f = [0.0; 7];
                let ok = match kind {
                    1..=3 => {
                        let v = c.v3()?;
                        f[..3].copy_from_slice(v.as_slice());
                        v.norm()
                            < if kind == 1 {
                                400.0
                            } else if kind == 2 {
                                60.0
                            } else {
                                5000.0
                            }
                    }
                    4 => {
                        f[0] = c.f32()?;
                        (300.0..1200.0).contains(&f[0])
                    }
                    5 => {
                        for x in &mut f[..3] {
                            *x = c.f64()?;
                        }
                        for x in &mut f[3..] {
                            *x = c.f32()?;
                        }
                        f[0].abs() <= 90.0 && f[1].abs() <= 180.0 && (0.0..200.0).contains(&f[3]) && f[5] > 0.0 && f[5] < 50.0
                    }
                    6 => {
                        let n = u16::from_le_bytes(c.take()?) as usize;
                        let (a, b) = c.0.split_at_checked(n)?;
                        c.0 = b;
                        self.meta = serde_json::from_slice(a).ok();
                        return Some(());
                    }
                    7 => {
                        let g = c.i64()?;
                        self.clock.push((t as f64 * 1e-9, g));
                        return Some(());
                    }
                    8.. => {
                        let n = u16::from_le_bytes(c.take()?) as usize;
                        let (a, b) = c.0.split_at_checked(n)?;
                        c.0 = b;
                        match kind {
                            8 => self.raw_gnss += 1,
                            9 => self.marks.push((t as f64 * 1e-9, String::from_utf8_lossy(a).into_owned())),
                            _ => {}
                        }
                        return Some(());
                    }
                    _ => return None,
                };
                if !ok || f.iter().any(|x| !x.is_finite()) {
                    self.health.rejected_records += 1;
                    return Some(());
                }
                let t = t as f64 * 1e-9;
                let v = Vector3::new(f[0], f[1], f[2]);
                match kind {
                    1 => self.accel.push((t, v)),
                    2 => self.gyro.push((t, v)),
                    3 => self.mag.push((t, v)),
                    4 => self.baro.push((t, f[0])),
                    _ => self.gps.push(Gps { t, lat: f[0], lon: f[1], alt: f[2], speed: f[3], bearing: f[4], hacc: f[5], sacc: f[6] }),
                }
                Some(())
            })() else {
                self.health.rejected_records += 1;
                return;
            };
        }
    }
}
