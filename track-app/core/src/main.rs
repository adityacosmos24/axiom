fn main() {
    let a: Vec<String> = std::env::args().collect();
    if a.len() >= 4 && a[1] == "--survey" {
        let r = std::fs::read(&a[2])
            .map_err(|e| e.to_string())
            .and_then(|r| track_core::survey::survey(&r, &a[3], a.get(4).and_then(|w| w.parse().ok())));
        match r {
            Ok(j) => println!("{j}"),
            Err(e) => {
                eprintln!("{e}");
                std::process::exit(1)
            }
        }
        return;
    }
    if a.len() >= 4 && a[1] == "--import" {
        // track-core --import FILE NAME [--width M] [--clockwise | --anticlockwise] [--accuracy M]
        let flag = |f: &str| a.iter().position(|x| x == f).and_then(|i| a.get(i + 1)).and_then(|v| v.parse().ok());
        let o = track_core::import::Options {
            width: flag("--width"),
            clockwise: if a.iter().any(|x| x == "--clockwise") {
                Some(true)
            } else if a.iter().any(|x| x == "--anticlockwise") {
                Some(false)
            } else {
                None
            },
            accuracy: flag("--accuracy"),
        };
        let r = std::fs::read(&a[2]).map_err(|e| e.to_string()).and_then(|d| track_core::import::import(&d, &a[3], &o));
        match r {
            Ok(j) => println!("{j}"),
            Err(e) => {
                eprintln!("{e}");
                std::process::exit(1)
            }
        }
        return;
    }
    if a.len() < 2 || a.len() > 3 {
        eprintln!("use: track-core RECORDING.trk [TRACK.json] > report.json   (without a track: quality check)\n     track-core --survey WALK.trk NAME [WIDTH] > track.json\n     track-core --import FILE.kml|gpx|geojson|csv NAME [--width M] [--clockwise|--anticlockwise] > track.json");
        std::process::exit(2)
    }
    let read = |p: &str| {
        std::fs::read(p).unwrap_or_else(|e| {
            eprintln!("{p}: {e}");
            std::process::exit(2)
        })
    };
    let r = read(&a[1]);
    let out = if a.len() == 3 { track_core::process(&r, &read(&a[2])) } else { track_core::check(&r) };
    match out {
        Ok(j) => println!("{j}"),
        Err(e) => {
            eprintln!("{e}");
            std::process::exit(1)
        }
    }
}
