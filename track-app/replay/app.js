// Axiom replay: every racer of a session on one clock, with broadcast-style cameras and a calm, readable overlay.
import * as THREE from 'three';
import { OrbitControls } from 'three/addons/controls/OrbitControls.js';
import { buildWorld, V } from './world.js';
import { makeKart } from './kart.js';

const $ = (id) => document.getElementById(id),
  clamp = (v, a, b) => Math.min(b, Math.max(a, v));
const fmt = (s) => (s == null || !isFinite(s) ? '–' : `${Math.floor(s / 60)}:${(s % 60).toFixed(2).padStart(5, '0')}`);
const fmtGap = (s) => (s == null ? '' : s < 0.005 ? 'Leader' : `+${s.toFixed(2)}`);
const params = new URLSearchParams(location.search),
  mobile = matchMedia('(pointer: coarse)').matches || innerWidth < 900;
const quality = mobile
  ? { shadow: 1024, trees: 220, clouds: 18, rain: 2500, ratio: Math.min(devicePixelRatio, 1.75) }
  : { shadow: 2048, trees: 520, clouds: 30, rain: 5000, ratio: Math.min(devicePixelRatio, 2) };

// --- data: from the app (window.AXIOM_REPLAY), a URL (?data=), or the bundled sample ---
const data = window.AXIOM_REPLAY || (await (await fetch(params.get('data') || 'samples/saturday-sprint.json')).json());
for (const r of data.racers) {
  const t = r.trace;
  r.n = t.t.length;
  r.dmax = Float64Array.from(t.distance);
  for (let i = 1; i < r.n; i++) r.dmax[i] = Math.max(r.dmax[i], r.dmax[i - 1]);
  r.laps.sort((a, b) => a.start - b.start);
  r.best = r.laps.length ? Math.min(...r.laps.map((l) => l.time)) : null;
  r.bestLap = r.laps.find((l) => l.time === r.best);
}
const T0 = Math.min(...data.racers.map((r) => r.trace.t[0])),
  T1 = Math.max(...data.racers.map((r) => r.trace.t[r.n - 1])),
  DUR = T1 - T0;
const idx = (r, t) => {
  const a = r.trace.t;
  let lo = 0,
    hi = r.n - 1;
  if (t <= a[0]) return [0, 0];
  if (t >= a[hi]) return [hi - 1, 1];
  while (hi - lo > 1) {
    const m = (lo + hi) >> 1;
    if (a[m] <= t) lo = m;
    else hi = m;
  }
  return [lo, (t - a[lo]) / (a[lo + 1] - a[lo])];
};
const val = (r, k, t) => {
  const [i, f] = idx(r, t),
    a = r.trace[k];
  return a[i] + (a[i + 1] - a[i]) * f;
};
const ang = (r, t) => {
  const [i, f] = idx(r, t),
    a = r.trace.course;
  let d = a[i + 1] - a[i];
  d -= Math.round(d / (2 * Math.PI)) * 2 * Math.PI;
  return a[i] + d * f;
};
const lapAt = (r, t) => {
  let cur = null;
  for (const l of r.laps) if (l.start <= t) cur = l;
  return cur;
};
const timeAtDist = (r, d) => {
  const a = r.dmax;
  let lo = 0,
    hi = r.n - 1;
  if (d <= a[0]) return r.trace.t[0];
  if (d >= a[hi]) return null;
  while (hi - lo > 1) {
    const m = (lo + hi) >> 1;
    if (a[m] <= d) lo = m;
    else hi = m;
  }
  const f = (d - a[lo]) / Math.max(1e-6, a[lo + 1] - a[lo]);
  return r.trace.t[lo] + (r.trace.t[lo + 1] - r.trace.t[lo]) * f;
};

// --- scene ---
const canvas = $('scene'),
  ren = new THREE.WebGLRenderer({ canvas, antialias: true, preserveDrawingBuffer: true, powerPreference: 'high-performance' });
ren.setPixelRatio(quality.ratio);
// a phone GPU that cannot build a shader gets the simple graphics instead of missing ground and karts
ren.debug.onShaderError = (gl, program, vs, fs) => {
  console.error('shader error:', gl.getProgramInfoLog(program), gl.getShaderInfoLog(vs), gl.getShaderInfoLog(fs));
  setTimeout(() => simpleGraphics('a shader did not compile'));
};
ren.outputColorSpace = THREE.SRGBColorSpace;
ren.toneMapping = THREE.ACESFilmicToneMapping;
ren.shadowMap.enabled = true;
ren.shadowMap.type = THREE.PCFSoftShadowMap;
const scene = new THREE.Scene(),
  cam = new THREE.PerspectiveCamera(50, 16 / 9, 0.1, 6000);
const world = buildWorld(scene, ren, data, quality),
  G = world.G;
const karts = data.racers.map((r, i) => {
  const k = makeKart(r.color, r.kart.match(/\d+/)?.[0] || i + 1);
  scene.add(k.root);
  return k;
});
let focus = 0,
  ghostOn = true,
  dataOn = false,
  cameraMode = params.get('camera') || 'tv',
  t = T0,
  playing = false,
  rate = 1,
  last = performance.now(),
  introUntil = 0;
const ghost = makeKart(data.racers[0].color, '', { ghost: true });
scene.add(ghost.root);
const orbit = new OrbitControls(cam, canvas);
orbit.enabled = false;
orbit.enableDamping = true;
orbit.maxPolarAngle = Math.PI * 0.48;

// broadcast camera posts round the track: outside the corners where possible, a little high
const posts = [];
for (let d = 0; d < G.length; d += 48) {
  const i = G.at(d),
    c = (data.track.corners || []).find((c) => d >= c.start - 20 && d <= c.start + c.length + 10);
  const nearStand = d < 40 || d > G.length - 40; // the grandstand stands on the -1 side of the start/finish straight
  const side = nearStand ? 1 : c ? (c.side === 'Left' ? -1 : 1) : posts.length % 2 ? 1 : -1;
  const p = G.edge(i, side, 14 + (posts.length % 3) * 5);
  posts.push({ d, pos: V(p[0], p[1], G.z(i) + 3.5 + (posts.length % 4) * 1.5) });
}

function placeKart(k, r, time, dt) {
  const x = val(r, 'x', time),
    y = val(r, 'y', time),
    h = ang(r, time),
    i = G.at(val(r, 'distance', time));
  k.root.position.copy(V(x, y, G.z(i)));
  k.root.rotation.y = h;
  k.pose({ speed: val(r, 'speed', time), steer: val(r, 'steer', time), glat: val(r, 'glat', time), glong: val(r, 'glong', time), dt });
  k.root.visible = time >= r.trace.t[0] - 0.5 && time <= r.trace.t[r.n - 1] + 0.5;
}
const camPos = new THREE.Vector3(),
  camLook = new THREE.Vector3();
function aim(time) {
  const r = data.racers[focus],
    k = karts[focus],
    p = k.root.position,
    h = ang(r, time),
    fwd = new THREE.Vector3(Math.cos(h), 0, -Math.sin(h));
  let hs = 0;
  for (let j = 0; j < 9; j++) hs += ang(r, time - 0.4 + j * 0.1) / 9;
  const sf = new THREE.Vector3(Math.cos(hs), 0, -Math.sin(hs)); // smoothed: no jitter, same in playback and export
  let fov = 50;
  if (cameraMode === 'chase') {
    camPos
      .copy(p)
      .addScaledVector(sf, -5.4)
      .add(new THREE.Vector3(0, 1.9, 0));
    camLook
      .copy(p)
      .addScaledVector(sf, 4)
      .add(new THREE.Vector3(0, 0.5, 0));
    fov = 58;
  } else if (cameraMode === 'onboard') {
    k.head.getWorldPosition(camPos);
    camPos.y += 0.16;
    camPos.addScaledVector(fwd, 0.05);
    camLook
      .copy(camPos)
      .addScaledVector(sf, 10)
      .add(new THREE.Vector3(0, -0.6, 0));
    fov = 74;
  } else if (cameraMode === 'heli') {
    camPos
      .copy(p)
      .addScaledVector(sf, -26)
      .add(new THREE.Vector3(0, 22, 0));
    camLook.copy(p).addScaledVector(sf, 10);
    fov = 45;
  } else if (cameraMode === 'tv') {
    const d = ((val(r, 'distance', time) % G.length) + G.length) % G.length;
    let best = posts[0],
      bd = 1e9;
    for (const q of posts) {
      let a = q.d - d;
      a -= Math.round(a / G.length) * G.length;
      const score = a > -30 && a < 60 ? Math.abs(a - 10) : 1e6;
      if (score < bd) {
        bd = score;
        best = q;
      }
    }
    camPos.copy(best.pos);
    camLook.copy(p).add(new THREE.Vector3(0, 0.4, 0));
    fov = clamp(2 * THREE.MathUtils.radToDeg(Math.atan(3.6 / camPos.distanceTo(p))), 7, 55);
  }
  if (cameraMode === 'free') {
    orbit.target.lerp(p, 0.2);
    orbit.update();
    return;
  }
  if (performance.now() < introUntil) {
    const u = 1 - (introUntil - performance.now()) / 3200,
      e = u * u * (3 - 2 * u),
      hi = p.clone().add(new THREE.Vector3(60, 90, 60));
    camPos.lerpVectors(hi, camPos, e);
    fov = 50 + (fov - 50) * e;
  }
  cam.position.copy(camPos);
  cam.lookAt(camLook);
  cam.fov = fov;
  cam.updateProjectionMatrix();
}

function standings(time) {
  const rows = data.racers.map((r, i) => ({ i, r, d: val(r, 'distance', time), lap: lapAt(r, time) })).sort((a, b) => b.d - a.d);
  const lead = rows[0];
  rows.forEach((x) => {
    const tl = timeAtDist(lead.r, x.d);
    x.gap = x === lead ? 0 : tl == null ? null : Math.max(0, time - tl);
  });
  return rows;
}

// --- overlay ---
const tower = $('tower'),
  weatherChip = $('weather');
function weatherText() {
  const w = data.weather;
  if (!w) return '';
  const icon = /rain|drizzle|thunder/.test(w.condition)
    ? '🌧'
    : w.condition === 'overcast'
      ? '☁️'
      : w.condition === 'fog'
        ? '🌫'
        : (w.sun?.elevation ?? 45) < -2
          ? '🌙'
          : w.cloud > 0.4
            ? '⛅'
            : '☀️';
  return `${icon} ${Math.round(w.temp_c)}°C · ${w.condition}`;
}
weatherChip.textContent = weatherText();
$('title').textContent = data.title || 'Session';
$('track').textContent = data.track.name;
function renderTower(rows) {
  tower.innerHTML = rows
    .map(
      (x, p) =>
        `<button class="row ${x.i === focus ? 'on' : ''}" data-i="${x.i}"><span class="pos">${p + 1}</span><span class="dot" style="background:${x.r.color}"></span><span class="name">${x.r.name}</span><span class="gap">${p === 0 ? (x.lap ? 'L' + x.lap.number : '') : fmtGap(x.gap)}</span></button>`,
    )
    .join('');
}
tower.onclick = (e) => {
  const b = e.target.closest('button');
  if (b) {
    focus = +b.dataset.i;
    updateGhost();
    go(t);
  }
};
let lastCall = null,
  callUntil = 0;
function overlay(time, rows) {
  const r = data.racers[focus],
    lap = lapAt(r, time),
    spd = val(r, 'speed', time) * 3.6;
  $('speed').textContent = Math.round(spd);
  $('who').textContent = r.name;
  $('who').style.color = r.color;
  const done = r.laps.filter((l) => l.start + l.time <= time),
    prev = done.length ? done[done.length - 1] : null;
  $('lapno').textContent = lap ? `Lap ${lap.number}` : 'Out lap';
  $('laptime').textContent = lap ? fmt(time - lap.start) : '–';
  const bestSoFar = done.length ? Math.min(...done.map((l) => l.time)) : null;
  $('last').textContent = prev ? fmt(prev.time) : '–';
  $('best').textContent = bestSoFar ? fmt(bestSoFar) : '–';
  // live delta against this racer's best lap, at the same distance into the lap
  let delta = null;
  if (lap && r.bestLap && lap !== r.bestLap) {
    const into = val(r, 'distance', time) - val(r, 'distance', lap.start),
      tb = timeAtDist(r, val(r, 'distance', r.bestLap.start) + into);
    if (tb != null) delta = time - lap.start - (tb - r.bestLap.start);
  }
  const dEl = $('delta');
  dEl.textContent = delta == null ? '' : (delta < 0 ? '−' : '+') + Math.abs(delta).toFixed(2);
  dEl.className = delta == null ? '' : delta < 0 ? 'good' : 'bad';
  // estimated controls, only in the data view
  const th = clamp(val(r, 'throttle', time), 0, 1),
    br = clamp(val(r, 'brake', time), 0, 1),
    gl = val(r, 'glat', time) / 9.81,
    gf = val(r, 'glong', time) / 9.81;
  $('thr').style.transform = `scaleY(${th})`;
  $('brk').style.transform = `scaleY(${br})`;
  $('gdot').style.transform = `translate(${clamp(-gl, -2, 2) * 22}px, ${clamp(-gf, -2, 2) * 22}px)`;
  $('gval').textContent = Math.hypot(gl, gf).toFixed(1) + ' g';
  $('wheel').style.transform = `rotate(${clamp(-val(r, 'steer', time) * 6 * 57.3, -150, 150) * -1}deg)`;
  const call = r.calls.filter((c) => c.t <= time && c.t > time - 2.6).pop();
  if (call && call !== lastCall) {
    lastCall = call;
    callUntil = time + 2.6;
    $('call').textContent = call.text;
  }
  $('call').classList.toggle('show', !!call && time < callUntil);
  $('clock').textContent = `${fmt(time - T0)} / ${fmt(DUR)}`;
  if (!seeking) $('seek').value = ((time - T0) / DUR) * 1000;
  renderTower(rows);
}

// --- loop ---
function updateGhost() {
  const r = data.racers[focus];
  ghost.root.traverse((o) => {
    if (o.isMesh) o.material.color.set(r.color);
  });
}
function frame(time, dt) {
  data.racers.forEach((r, i) => placeKart(karts[i], r, time, dt));
  const r = data.racers[focus],
    lap = lapAt(r, time);
  ghost.root.visible = ghostOn && !!(lap && r.bestLap && lap !== r.bestLap);
  if (ghost.root.visible) placeKart(ghost, r, r.bestLap.start + (time - lap.start), dt);
  world.update(time, karts[focus].root.position);
  aim(time);
  const rows = standings(time);
  return rows;
}
function draw(time, dt = 0) {
  const rows = frame(time, dt);
  ren.render(scene, cam);
  return rows;
}
function resize() {
  const w = canvas.clientWidth,
    h = canvas.clientHeight;
  ren.setSize(w, h, false);
  cam.aspect = w / h;
  cam.updateProjectionMatrix();
}
addEventListener('resize', resize);
resize();
function go(time) {
  t = clamp(time, T0, T1);
  overlay(t, draw(t));
}
function loop(now) {
  const dt = Math.min(0.1, (now - last) / 1000);
  last = now;
  if (playing && !exporting) {
    t += dt * rate;
    if (t >= T1) {
      t = T1;
      playing = false;
      setPlay();
    }
    overlay(t, draw(t, dt * rate));
  } else if (!exporting && (cameraMode === 'free' || performance.now() < introUntil + 100)) overlay(t, draw(t)); // a last frame once the fly-in ends
  requestAnimationFrame(loop);
}

// --- controls ---
let seeking = false,
  exporting = false;
const setPlay = () => {
  $('play').innerHTML = playing
    ? '<svg viewBox="0 0 24 24"><rect x="6" y="5" width="4" height="14" rx="1"/><rect x="14" y="5" width="4" height="14" rx="1"/></svg>'
    : '<svg viewBox="0 0 24 24"><path d="M8 5l11 7-11 7z"/></svg>';
  $('play').setAttribute('aria-label', playing ? 'Pause' : 'Play');
};
$('play').onclick = () => {
  if (t >= T1) t = T0;
  playing = !playing;
  setPlay();
};
$('seek').oninput = (e) => {
  seeking = true;
  go(T0 + (e.target.value / 1000) * DUR);
};
$('seek').onchange = () => (seeking = false);
document.querySelectorAll('[data-cam]').forEach(
  (b) =>
    (b.onclick = () => {
      cameraMode = b.dataset.cam;
      orbit.enabled = cameraMode === 'free';
      if (orbit.enabled) {
        cam.position.copy(karts[focus].root.position).add(new THREE.Vector3(18, 12, 18));
      }
      document.querySelectorAll('[data-cam]').forEach((x) => x.setAttribute('aria-pressed', x === b));
      go(t);
    }),
);
document.querySelector(`[data-cam="${cameraMode}"]`)?.setAttribute('aria-pressed', 'true');
$('rate').onclick = () => {
  const r = [0.5, 1, 2, 4];
  rate = r[(r.indexOf(rate) + 1) % r.length];
  $('rate').textContent = rate + '×';
};
$('ghost').onclick = () => {
  ghostOn = !ghostOn;
  $('ghost').setAttribute('aria-pressed', ghostOn);
  go(t);
};
if (world.idealLine) {
  $('line').hidden = false;
  $('line').onclick = () => {
    world.idealLine.visible = !world.idealLine.visible;
    $('line').setAttribute('aria-pressed', world.idealLine.visible);
    go(t);
  };
}
$('data').onclick = () => {
  dataOn = !dataOn;
  document.body.classList.toggle('data', dataOn);
  $('data').setAttribute('aria-pressed', dataOn);
};
addEventListener('keydown', (e) => {
  if (e.key === ' ') {
    e.preventDefault();
    $('play').click();
  }
  if (e.key === 'ArrowRight') go(t + 5);
  if (e.key === 'ArrowLeft') go(t - 5);
});

// key moments on the timeline: each racer's best lap, and the biggest time losses
const marks = $('marks');
const moments = [];
for (const r of data.racers) {
  if (r.bestLap) moments.push({ t: r.bestLap.start, label: `${r.name}: best lap ${fmt(r.best)}`, color: r.color, kind: 'best' });
  for (const tip of (r.tips || []).slice(0, 2)) {
    const l = r.laps.find((l) => l.number === tip.lap);
    if (l)
      moments.push({
        t: l.start + l.time * 0.3,
        label: `${r.name}, lap ${tip.lap}: ${tip.loss.toFixed(2)} s lost at turn ${tip.corner}`,
        color: r.color,
        kind: 'loss',
      });
  }
}
marks.innerHTML = moments
  .map(
    (m, i) =>
      `<button class="mark ${m.kind}" style="left:${((m.t - T0) / DUR) * 100}%;--c:${m.color}" data-i="${i}" title="${m.label}" aria-label="${m.label}"></button>`,
  )
  .join('');
marks.onclick = (e) => {
  const b = e.target.closest('.mark');
  if (!b) return;
  const m = moments[+b.dataset.i];
  go(m.t - 2);
  toast(m.label);
};
$('moments').innerHTML = moments
  .slice(0, 6)
  .map((m, i) => `<button data-i="${i}"><span class="dot" style="background:${m.color}"></span>${m.label}</button>`)
  .join('');
$('moments').onclick = (e) => {
  const b = e.target.closest('button');
  if (b) {
    const m = moments[+b.dataset.i];
    go(m.t - 2);
  }
};
function toast(s) {
  const el = $('toast');
  el.textContent = s;
  el.classList.add('show');
  clearTimeout(toast.h);
  toast.h = setTimeout(() => el.classList.remove('show'), 2600);
}

// --- video export: every frame rendered and drawn with the overlay, however slow the device ---
const comp = document.createElement('canvas');
comp.width = 1920;
comp.height = 1080;
const cg = comp.getContext('2d');
function paintOverlay(time, rows) {
  const r = data.racers[focus],
    lap = lapAt(r, time),
    W = comp.width,
    H = comp.height;
  cg.font = '600 30px system-ui';
  const panel = (x, y, w, h) => {
    cg.fillStyle = 'rgba(11,14,19,.72)';
    cg.beginPath();
    cg.roundRect(x, y, w, h, 18);
    cg.fill();
  };
  panel(40, 40, 380, 70 + rows.length * 46);
  cg.fillStyle = '#e4002b';
  cg.font = '700 26px system-ui';
  cg.fillText('AXIOM', 64, 84);
  cg.fillStyle = '#ECEFF4';
  cg.font = '500 24px system-ui';
  cg.fillText(data.title || '', 170, 84);
  rows.forEach((x, p) => {
    const y = 132 + p * 46;
    cg.fillStyle = x.i === focus ? '#ECEFF4' : '#AAB3C0';
    cg.font = '600 26px system-ui';
    cg.fillText(String(p + 1), 64, y);
    cg.fillStyle = x.r.color;
    cg.beginPath();
    cg.arc(104, y - 9, 8, 0, 7);
    cg.fill();
    cg.fillStyle = x.i === focus ? '#ECEFF4' : '#AAB3C0';
    cg.fillText(x.r.name, 124, y);
    cg.textAlign = 'right';
    cg.fillText(p === 0 ? (x.lap ? 'L' + x.lap.number : '') : fmtGap(x.gap), 396, y);
    cg.textAlign = 'left';
  });
  panel(40, H - 170, 300, 130);
  cg.fillStyle = '#ECEFF4';
  cg.font = '700 72px system-ui';
  cg.fillText(Math.round(val(r, 'speed', time) * 3.6), 64, H - 78);
  cg.font = '500 24px system-ui';
  cg.fillStyle = '#8C96A5';
  cg.fillText('km/h', 214, H - 80);
  cg.fillText(r.name, 64, H - 132);
  panel(W / 2 - 220, H - 150, 440, 110);
  cg.textAlign = 'center';
  cg.fillStyle = '#8C96A5';
  cg.font = '500 24px system-ui';
  cg.fillText(lap ? `Lap ${lap.number}` : 'Out lap', W / 2, H - 110);
  cg.fillStyle = '#ECEFF4';
  cg.font = '700 52px system-ui';
  cg.fillText(lap ? fmt(time - lap.start) : '–', W / 2, H - 58);
  cg.textAlign = 'left';
  const call = r.calls.filter((c) => c.t <= time && c.t > time - 2.6).pop();
  if (call) {
    cg.font = '600 34px system-ui';
    const w = cg.measureText(call.text).width + 60;
    panel(W / 2 - w / 2, 60, w, 64);
    cg.fillStyle = '#ffc906';
    cg.textAlign = 'center';
    cg.fillText(call.text, W / 2, 104);
    cg.textAlign = 'left';
  }
}
async function exportVideo(from, to, fps = 60, onProgress = () => {}) {
  const { Output, Mp4OutputFormat, BufferTarget, CanvasSource } = await import('mediabunny');
  const w0 = canvas.clientWidth,
    h0 = canvas.clientHeight;
  ren.setPixelRatio(1);
  ren.setSize(1920, 1080, false);
  cam.aspect = 16 / 9;
  cam.updateProjectionMatrix();
  const output = new Output({ format: new Mp4OutputFormat({ fastStart: 'in-memory' }), target: new BufferTarget() }),
    src = new CanvasSource(comp, { codec: 'avc', bitrate: 12e6 });
  output.addVideoTrack(src, { frameRate: fps });
  await output.start();
  const n = Math.round((to - from) * fps);
  try {
    for (let i = 0; i < n; i++) {
      const time = from + i / fps,
        rows = draw(time, 1 / fps);
      cg.drawImage(canvas, 0, 0, 1920, 1080);
      paintOverlay(time, rows);
      await src.add(i / fps, 1 / fps);
      if (i % 10 === 0) {
        onProgress(i / n);
        await new Promise((r) => setTimeout(r));
      }
    }
    await output.finalize();
  } finally {
    ren.setPixelRatio(quality.ratio);
    ren.setSize(w0, h0, false);
    resize();
  }
  return new Blob([output.target.buffer], { type: 'video/mp4' });
}
$('export').onclick = async () => {
  if (exporting) return;
  const r = data.racers[focus];
  if (!r.bestLap) return toast('No full lap to export yet.');
  exporting = true;
  playing = false;
  setPlay();
  const back = t;
  $('export').disabled = true;
  const bar = $('progress');
  try {
    const blob = await exportVideo(
      r.bestLap.start - 1,
      r.bestLap.start + r.bestLap.time + 1,
      mobile ? 30 : 60,
      (p) => (bar.style.transform = `scaleX(${p})`),
    );
    const name = `axiom-${(data.title || 'replay').toLowerCase().replace(/\W+/g, '-')}-${r.name.toLowerCase()}-best-lap.mp4`;
    if (window.AxiomApp?.saveVideo) {
      const b64 = await new Promise((res) => {
        const fr = new FileReader();
        fr.onload = () => res(fr.result.split(',')[1]);
        fr.readAsDataURL(blob);
      });
      const step = 512 * 1024;
      window.AxiomApp.startVideo(name);
      for (let i = 0; i < b64.length; i += step) window.AxiomApp.saveVideo(b64.slice(i, i + step));
      window.AxiomApp.endVideo();
    } else {
      const a = document.createElement('a');
      a.href = URL.createObjectURL(blob);
      a.download = name;
      a.click();
    }
    toast(`Video saved: ${r.name}'s best lap, ${(blob.size / 1e6).toFixed(1)} MB`);
  } catch (e) {
    toast(`Could not make the video: ${e.message}`);
  } finally {
    exporting = false;
    $('export').disabled = false;
    bar.style.transform = 'scaleX(0)';
    go(back);
  }
};

// start: fly in from above onto the leader's best lap
const startAt = params.get('t') ? +params.get('t') : (data.racers[0].bestLap?.start ?? T0) - 3;
updateGhost();
setPlay();
introUntil = performance.now() + 3200;
go(startAt);
requestAnimationFrame((t0) => {
  last = t0;
  requestAnimationFrame(loop);
});
document.body.classList.add('ready');
if (params.get('app')) document.body.classList.add('app');
if (params.get('autoplay') !== '0')
  setTimeout(() => {
    playing = true;
    setPlay();
  }, 900);
/**
 * Some phone GPUs draw the sky but not the lit ground, road and karts (the sky's own light and soft shadows need render targets and
 * shader features not every phone has), leaving black below the horizon. Then: plain lighting every GPU can do, no shadows, and the
 * same colours and textures.
 */
function simpleGraphics(why) {
  if (simpleGraphics.on) return;
  simpleGraphics.on = true;
  console.warn('simple graphics:', why);
  scene.environment = null;
  ren.shadowMap.enabled = false;
  scene.add(new THREE.AmbientLight(0xffffff, 1.4));
  ren.toneMappingExposure = Math.min(1.2, ren.toneMappingExposure * 2.3); // the full lighting's exposure was set for the sky's own light too
  const swap = (m) =>
    m && m.isMeshStandardMaterial
      ? new THREE.MeshLambertMaterial({
          color: m.color,
          map: m.map,
          emissive: m.emissive,
          emissiveIntensity: m.emissiveIntensity,
          transparent: m.transparent,
          opacity: m.opacity,
          depthWrite: m.depthWrite,
          flatShading: m.flatShading,
          side: m.side,
          vertexColors: m.vertexColors,
        })
      : m;
  scene.traverse((o) => {
    if (!o.isMesh) return;
    o.material = Array.isArray(o.material) ? o.material.map(swap) : swap(o.material);
    o.castShadow = o.receiveShadow = false;
  });
  draw(t);
}
/** True when the picture has a bright sky over a black ground: the full graphics did not draw on this GPU. */
function looksBroken() {
  const c = document.createElement('canvas');
  c.width = 32;
  c.height = 18;
  const g = c.getContext('2d', { willReadFrequently: true });
  g.drawImage(canvas, 0, 0, 32, 18);
  const px = g.getImageData(0, 0, 32, 18).data;
  let top = 0,
    low = 0,
    nt = 0,
    nl = 0;
  for (let y = 0; y < 18; y++)
    for (let x = 0; x < 32; x++) {
      const i = (y * 32 + x) * 4,
        l = (px[i] + px[i + 1] + px[i + 2]) / 3;
      if (y < 4) (top += l), nt++;
      else if (y >= 10 && y < 15) (low += l), nl++;
    }
  return top / nt > 70 && low / nl < 16;
}
/** Draws the track once from straight above with the sky hidden: how bright the ground comes out, 0–255 (0 = not drawn). */
function probe() {
  const skies = scene.children.filter((o) => o.material?.uniforms?.sunPosition);
  skies.forEach((o) => (o.visible = false));
  const was = ren.getClearColor(new THREE.Color()),
    alpha = ren.getClearAlpha();
  ren.setClearColor(0x000000, 1);
  const c = new THREE.PerspectiveCamera(40, canvas.width / canvas.height || 1.6, 0.5, 400),
    [x, y] = G.c[0];
  c.position.copy(V(x, y, 40));
  c.lookAt(V(x, y, 0));
  c.updateMatrixWorld();
  ren.render(scene, c);
  const k = document.createElement('canvas');
  k.width = k.height = 16;
  const g = k.getContext('2d', { willReadFrequently: true });
  g.drawImage(canvas, canvas.width * 0.3, canvas.height * 0.3, canvas.width * 0.4, canvas.height * 0.4, 0, 0, 16, 16);
  const px = g.getImageData(0, 0, 16, 16).data;
  let l = 0;
  for (let i = 0; i < px.length; i += 4) l += (px[i] + px[i + 1] + px[i + 2]) / 3;
  skies.forEach((o) => (o.visible = true));
  ren.setClearColor(was, alpha);
  return l / 256;
}
// test only: ?_break=1 makes the lit materials draw black, as on the phones that need the simple graphics
if (params.get('_break'))
  scene.traverse((o) => {
    if (o.isMesh && o.material?.isMeshStandardMaterial) {
      o.material.onBeforeCompile = (sh) => (sh.fragmentShader = sh.fragmentShader.replace(/}\s*$/, ' gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0); }'));
      o.material.customProgramCacheKey = () => 'broken';
      o.material.needsUpdate = true;
    }
  });
{
  const seen = probe();
  console.log('ground check:', seen.toFixed(0));
  if (params.get('simple')) simpleGraphics('asked for');
  else if (seen < 12) {
    simpleGraphics('the ground did not draw (' + seen.toFixed(0) + ')');
    console.log('ground check, simple:', probe().toFixed(0));
  }
}
if (!simpleGraphics.on)
  for (const ms of [4500, 9000])
    setTimeout(() => {
      if (!simpleGraphics.on && !exporting && looksBroken()) simpleGraphics('black ground under a bright sky');
    }, ms);

window.axiom = {
  simple: () => simpleGraphics('asked for'),
  looksBroken,
  probe,
  isSimple: () => !!simpleGraphics.on,
  go,
  exportVideo,
  data,
  scene,
  cam,
  setCamera: (m) => document.querySelector(`[data-cam="${m}"]`)?.click(),
  focus: (i) => {
    focus = i;
    updateGhost();
    go(t);
  },
};
