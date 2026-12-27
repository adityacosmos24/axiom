import * as THREE from 'three';
const D = await (await fetch('session.json')).json();
const $ = id => document.getElementById(id), E = D.est, TR = D.track, N = E.x.length, RATE = D.meta.rate, T0 = D.meta.t0;
const DUR = (N - 1) / RATE, LAPS = D.laps.slice(1).map((t, i) => t - D.laps[i]), BEST = LAPS.indexOf(Math.min(...LAPS));
const W = 1920, H = 1080, clamp = (v, a, b) => Math.min(b, Math.max(a, v));
const at = (a, t) => { const u = clamp((t - T0) * RATE, 0, N - 1.001), i = u | 0; return a[i] + (a[i + 1] - a[i]) * (u - i); };
const V = (x, y, z) => new THREE.Vector3(x, z, -y);
const fmt = s => `${Math.floor(s / 60)}:${(s % 60).toFixed(2).padStart(5, '0')}`;

// ---------- world ----------
const gl = document.createElement('canvas');
const ren = new THREE.WebGLRenderer({ canvas: gl, antialias: true, preserveDrawingBuffer: true });
ren.setSize(W, H, false); ren.shadowMap.enabled = true; ren.shadowMap.type = THREE.PCFShadowMap;
const scene = new THREE.Scene(); scene.background = new THREE.Color(0x9fc3d8); scene.fog = new THREE.Fog(0x9fc3d8, 180, 620);
scene.add(new THREE.HemisphereLight(0xdcefff, 0x5b6a3c, 1.7));
const sun = new THREE.DirectionalLight(0xfff0d8, 2.6); sun.castShadow = true; sun.shadow.mapSize.set(2048, 2048);
Object.assign(sun.shadow.camera, { left: -30, right: 30, top: 30, bottom: -30, near: 1, far: 160 }); scene.add(sun, sun.target);
const mat = (c, o = {}) => new THREE.MeshStandardMaterial({ color: c, roughness: .85, ...o });

const M = TR.left.length;
function ribbon(a, b, za, zb, color) {               // closed strip between two edge lines
  const pos = [], idx = [];
  for (let i = 0; i <= M; i++) { const k = i % M, A = a(k), B = b(k); pos.push(A[0], TR.z[k] + za, -A[1], B[0], TR.z[k] + zb, -B[1]); }
  for (let i = 0; i < M; i++) { const p = 2 * i; idx.push(p, p + 1, p + 2, p + 1, p + 3, p + 2); }
  const g = new THREE.BufferGeometry(); g.setAttribute('position', new THREE.Float32BufferAttribute(pos, 3)); g.setIndex(idx); g.computeVertexNormals();
  const m = new THREE.Mesh(g, mat(color, { side: THREE.DoubleSide })); m.receiveShadow = true; scene.add(m); return m;
}
const out = (side, d) => k => { const l = TR.left[k], r = TR.right[k], w = 2 * TR.half_width, s = side > 0 ? 1 : -1, p = side > 0 ? l : r; return [p[0] + s * (l[0] - r[0]) / w * d, p[1] + s * (l[1] - r[1]) / w * d]; };
// one smooth ground surface that follows the track height nearby
function groundZ(x, y) {
  let w = 0, z = 0, d2 = 1e12;
  for (let k = 0; k < M; k += 5) { const a = TR.left[k], b = TR.right[k], q = (x - (a[0] + b[0]) / 2) ** 2 + (y - (a[1] + b[1]) / 2) ** 2 + 1, v = 1 / (q * q); w += v; z += v * TR.z[k]; if (q < d2) d2 = q; }
  const f = clamp((Math.sqrt(d2) - 16) / 60, 0, 1), e = f * f * (3 - 2 * f); return (z / w - .45) * (1 - e) - 2.6 * e;
}
{
  const g = new THREE.PlaneGeometry(1500, 1500, 300, 300); g.rotateX(-Math.PI / 2); g.translate(50, 0, -90); const p = g.attributes.position;
  for (let i = 0; i < p.count; i++) p.setY(i, groundZ(p.getX(i), -p.getZ(i)));
  g.computeVertexNormals(); const m = new THREE.Mesh(g, mat(0x7d9a53)); m.receiveShadow = true; scene.add(m);
}
ribbon(out(1, 9), out(1, 0), -.5, -.02, 0x7d9a53); ribbon(out(-1, 0), out(-1, 9), -.02, -.5, 0x7d9a53);
ribbon(out(1, 0), out(-1, 0), 0, 0, 0x3d4144);
ribbon(out(1, 0), out(1, -.12), .012, .012, 0xe9ebe6); ribbon(out(-1, -.12), out(-1, 0), .012, .012, 0xe9ebe6);
{ // kerbs on corners
  const g = new THREE.BoxGeometry(1.05, .07, .7), items = [];
  for (let k = 0; k < M; k++) if (Math.abs(TR.k[k]) > 1 / 60) for (const s of [1, -1]) items.push([k, s]);
  const m = new THREE.InstancedMesh(g, mat(0xffffff), items.length), o = new THREE.Object3D();
  items.forEach(([k, s], i) => { const p = out(s, .35)(k), q = out(s, .35)((k + 1) % M); o.position.set(p[0], TR.z[k] + .01, -p[1]); o.rotation.y = Math.atan2(q[1] - p[1], q[0] - p[0]); o.updateMatrix(); m.setMatrixAt(i, o.matrix); m.setColorAt(i, new THREE.Color((k >> 1) % 2 ? 0xc93528 : 0xf1f1ec)); });
  m.receiveShadow = true; scene.add(m);
}
{ // trees away from the track, tyre stacks at corners
  let seed = 7; const rnd = () => (seed = seed * 16807 % 2147483647) / 2147483647;
  const spots = []; for (let i = 0; i < 1500 && spots.length < 170; i++) { const x = -190 + rnd() * 480, y = -110 + rnd() * 410; let d = 1e9; for (let k = 0; k < M; k += 4) d = Math.min(d, Math.hypot(TR.left[k][0] - x, TR.left[k][1] - y)); if (d > 26) spots.push([x, y, .8 + rnd() * .7]); }
  const crown = new THREE.InstancedMesh(new THREE.IcosahedronGeometry(2.4, 1), mat(0x4c6b35, { flatShading: true }), spots.length), stem = new THREE.InstancedMesh(new THREE.CylinderGeometry(.22, .3, 3, 6), mat(0x5f4b38), spots.length), o = new THREE.Object3D();
  spots.forEach(([x, y, s], i) => { o.scale.setScalar(s); const z = groundZ(x, y); o.position.set(x, z + 1.5 * s, -y); o.updateMatrix(); stem.setMatrixAt(i, o.matrix); o.position.y = z + 4.4 * s; o.updateMatrix(); crown.setMatrixAt(i, o.matrix); });
  scene.add(crown, stem);
  const tg = new THREE.CylinderGeometry(.42, .42, .9, 14), tyres = []; D.corners.forEach(c => { for (let q = 0; q < c.length; q += 1) tyres.push([Math.round(c.start + q) % M, c.side === 'Left' ? -1 : 1]); });
  const tm = new THREE.InstancedMesh(tg, mat(0x222426), tyres.length); o.scale.setScalar(1);
  tyres.forEach(([k, s], i) => { const p = out(s, 8.5)(k); o.position.set(p[0], TR.z[k] - .02, -p[1]); o.updateMatrix(); tm.setMatrixAt(i, o.matrix); }); scene.add(tm);
}
{ // chequered finish line and gantry
  const c = document.createElement('canvas'); c.width = 128; c.height = 32; const x = c.getContext('2d'); for (let i = 0; i < 16; i++) for (let j = 0; j < 4; j++) { x.fillStyle = (i + j) % 2 ? '#111' : '#f4f4f0'; x.fillRect(i * 8, j * 8, 8, 8); }
  const tx = new THREE.CanvasTexture(c), a = TR.left[0], b = TR.right[0], ang = Math.atan2(a[1] - b[1], a[0] - b[0]), mid = V((a[0] + b[0]) / 2, (a[1] + b[1]) / 2, TR.z[0]);
  const line = new THREE.Mesh(new THREE.BoxGeometry(8, .01, 1.4), mat(0xffffff, { map: tx })); line.position.copy(mid).y += .015; line.rotation.y = ang; scene.add(line);
  const bar = new THREE.Mesh(new THREE.BoxGeometry(11, .9, .3), mat(0xffffff, { map: tx })); bar.position.copy(mid).y += 5; bar.rotation.y = ang; bar.castShadow = true; scene.add(bar);
  for (const s of [-1, 1]) { const p = new THREE.Mesh(new THREE.CylinderGeometry(.13, .13, 5.4), mat(0x2b2f33)); p.position.copy(mid).add(new THREE.Vector3(Math.cos(ang) * 5.4 * s, 2.6, -Math.sin(ang) * 5.4 * s)); scene.add(p); }
}

// ---------- kart (faces +x) ----------
function makeKart(color, ghost) {
  const G = new THREE.Group(), mm = (c, o = {}) => mat(c, ghost ? { transparent: true, opacity: .32, depthWrite: false, color: ghost } : o);
  const add = (g, m, x, y, z, p = G) => { const o = new THREE.Mesh(g, m); o.position.set(x, y, z); o.castShadow = !ghost; p.add(o); return o; };
  const body = mm(color, { roughness: .45 }), dark = mm(0x1c1f21), steel = mm(0x8d9599, { metalness: .6, roughness: .4 }), suit = mm(0x26344a), white = mm(0xf0f0ea, { roughness: .4 });
  const box = (a, b, c) => new THREE.BoxGeometry(a, b, c), cyl = (r, h, n = 20) => new THREE.CylinderGeometry(r, r, h, n);
  add(box(1.5, .05, .62), steel, 0, .11, 0); add(box(.28, .17, 1.0), body, .83, .19, 0); add(box(.1, .13, 1.1), body, .99, .16, 0);
  add(box(.72, .2, .2), body, .02, .19, .6); add(box(.72, .2, .2), body, .02, .19, -.6); add(box(.14, .2, 1.2), dark, -.88, .2, 0);
  add(box(.32, .3, .3), dark, -.42, .28, .42); add(box(.4, .42, .42), dark, -.3, .3, 0).rotation.z = .25;
  const panel = add(box(.05, .36, .28), white, .62, .42, 0); panel.rotation.z = .5;
  const wheel = (x, z, w) => { const p = new THREE.Group(); p.position.set(x, .135, z); const t = add(cyl(.135, w), dark, 0, 0, 0, p); t.rotation.x = Math.PI / 2; const h = add(cyl(.065, w + .01, 12), steel, 0, 0, 0, p); h.rotation.x = Math.PI / 2; G.add(p); return p; };
  const fl = wheel(.55, -.56, .14), fr = wheel(.55, .56, .14); wheel(-.5, -.58, .22); wheel(-.5, .58, .22);
  // driver
  const torso = new THREE.Group(); torso.position.set(-.22, .28, 0); G.add(torso);
  const chest = add(new THREE.CapsuleGeometry(.17, .3, 6, 14), suit, 0, .3, 0, torso); chest.scale.set(.85, 1, 1.15);
  const head = new THREE.Group(); head.position.set(.03, .74, 0); torso.add(head);
  add(new THREE.SphereGeometry(.155, 24, 18), body, 0, 0, 0, head); add(new THREE.SphereGeometry(.145, 20, 12, -.9, 1.8, 1.2, .75), dark, .02, .005, 0, head).rotation.y = Math.PI;
  const limb = (r, m) => { const o = new THREE.Mesh(new THREE.CylinderGeometry(r, r, 1, 10), m); o.castShadow = !ghost; G.add(o); return (a, b) => { o.position.copy(a).add(b).multiplyScalar(.5); o.scale.y = a.distanceTo(b); o.quaternion.setFromUnitVectors(new THREE.Vector3(0, 1, 0), b.clone().sub(a).normalize()); }; };
  const sw = new THREE.Group(); sw.position.set(.3, .56, 0); sw.rotation.z = -.95; G.add(sw);     // column leans to the driver
  const rim = new THREE.Group(); sw.add(rim); add(new THREE.TorusGeometry(.15, .017, 10, 28), dark, 0, 0, 0, rim).rotation.x = Math.PI / 2; add(box(.05, .02, .28), steel, 0, 0, 0, rim); add(box(.03, .03, .03), body, .15, .01, 0, rim);
  const hands = [-1, 1].map(s => add(new THREE.SphereGeometry(.043, 10, 8), dark, 0, .02, .15 * s, rim));
  const arms = [0, 1].map(() => [limb(.05, suit), limb(.042, suit)]);
  const legs = [-1, 1].map(() => [limb(.075, suit), limb(.058, suit)]);
  const pedal = [-1, 1].map(s => { const p = new THREE.Group(); p.position.set(.72, .13, .17 * s); add(box(.025, .17, .07), steel, 0, .09, 0, p); G.add(p); return p; });
  const shoe = [-1, 1].map(() => add(box(.2, .07, .08), dark, 0, 0, 0));
  return {
    G, eye: head, hide: v => { head.visible = v; },
    pose(steer, thr, brk, glat, glong) {
      fl.rotation.y = fr.rotation.y = steer; rim.rotation.y = steer * 1.6;
      torso.rotation.x = clamp(glat * .10, -.16, .16); torso.rotation.z = clamp(glong * .10, -.12, .12); G.updateMatrixWorld(true);
      const loc = (o, v) => G.worldToLocal(o.localToWorld(v));
      [-1, 1].forEach((s, i) => {
        const sh = loc(torso, new THREE.Vector3(.02, .5, .21 * s)), ha = loc(hands[i], new THREE.Vector3()), el = sh.clone().lerp(ha, .5).add(new THREE.Vector3(-.03, -.12, .1 * s)); arms[i][0](sh, el); arms[i][1](el, ha);
        const p = s < 0 ? brk : thr; pedal[i].rotation.z = -.35 * p + .15;                          // left foot brakes, right foot accelerates
        const hip = new THREE.Vector3(-.16, .27, .1 * s), foot = new THREE.Vector3(.64 + .055 * p, .2, .17 * s), knee = new THREE.Vector3(.26 + .02 * p, .43, .22 * s); legs[i][0](hip, knee); legs[i][1](knee, foot);
        shoe[i].position.copy(foot).add(new THREE.Vector3(.0, .02, 0)); shoe[i].rotation.z = 1.0 - .35 * p;
      });
    }
  };
}
const kart = makeKart(0xd8412f), ghost = makeKart(0, 0x2458c9), real = makeKart(0, 0xffffff); scene.add(kart.G, ghost.G, real.G);
function place(k, src, t, z) {
  const h = at(src.head, t), d = at(E.dist, t), g = (at(E.z, t + .1) - at(E.z, t - .1)) / Math.max(1, Math.hypot(at(E.x, t + .1) - at(E.x, t - .1), at(E.y, t + .1) - at(E.y, t - .1)));
  k.G.position.copy(V(at(src.x, t), at(src.y, t), z)); k.G.rotation.set(0, h, Math.atan(g), 'YZX'); k.pose(at(src.steer, t), at(src.throttle, t), at(src.brake, t), at(E.glat, t), at(E.glong, t));
}
// uncertainty band: the kart is probably inside this strip
const BN = 46, bandG = new THREE.BufferGeometry(); bandG.setAttribute('position', new THREE.BufferAttribute(new Float32Array(BN * 6), 3));
{ const ix = []; for (let i = 0; i < BN - 1; i++) { const p = 2 * i; ix.push(p, p + 2, p + 1, p + 1, p + 2, p + 3); } bandG.setIndex(ix); }
const band = new THREE.Mesh(bandG, new THREE.MeshBasicMaterial({ color: 0xffb02e, transparent: true, opacity: .3, side: THREE.DoubleSide, depthWrite: false })); band.frustumCulled = false; scene.add(band);

// ---------- timing ----------
const lapAt = t => { let i = -1; while (i + 1 < D.laps.length && D.laps[i + 1] <= t) i++; return i; };
function timeAtDist(target) { let a = 0, b = N - 1; while (b - a > 1) { const m = (a + b) >> 1; E.dist[m] < target ? a = m : b = m; } const q = E.dist[b] - E.dist[a] || 1; return T0 + (a + clamp((target - E.dist[a]) / q, 0, 1)) / RATE; }
const D0 = at(E.dist, D.laps[0]), startDist = i => D0 + i * TR.length;
const inLap = i => i >= 0 && i < LAPS.length;

// ---------- drawing ----------
const cam = new THREE.PerspectiveCamera(58, W / H, .05, 1200), screen = $('screen'), cx = screen.getContext('2d', { alpha: false });
const opt = { cam: 'chase', ghost: true, truth: false, voice: false };
const mini = (() => { const xs = TR.left.map(p => p[0]), ys = TR.left.map(p => p[1]), x0 = Math.min(...xs), y0 = Math.min(...ys), s = 300 / Math.max(Math.max(...xs) - x0, Math.max(...ys) - y0); return p => [W - 360 + (p[0] - x0) * s, 330 - (p[1] - y0) * s]; })();
const text = (s, x, y, size, color = '#fff', align = 'left', weight = 600) => { cx.font = `${weight} ${size}px system-ui, sans-serif`; cx.textAlign = align; cx.fillStyle = color; cx.fillText(s, x, y); };
const plate = (x, y, w, h) => { cx.fillStyle = 'rgba(16,20,23,.74)'; cx.beginPath(); cx.roundRect(x, y, w, h, 10); cx.fill(); };
function hud(t) {
  const L = lapAt(t), sp = at(E.speed, t), st = at(E.steer, t), th = at(E.throttle, t), br = at(E.brake, t);
  plate(40, 40, 400, inLap(L) && L !== BEST ? 178 : 128);
  text(inLap(L) ? `Lap ${L + 1} of ${LAPS.length}` : L < 0 ? 'Out lap' : 'Finished', 64, 84, 28, '#c4cdcf'); text(inLap(L) ? fmt(t - D.laps[L]) : '–', 64, 146, 58);
  if (inLap(L) && L !== BEST) { const d = at(E.dist, t) - startDist(L), delta = (t - D.laps[L]) - (timeAtDist(startDist(BEST) + d) - D.laps[BEST]); text(`${delta >= 0 ? '+' : '−'}${Math.abs(delta).toFixed(2)} s to best lap`, 64, 196, 28, delta > .02 ? '#ff9b85' : '#8fe0a4'); } else if (L === BEST) text('Best lap', 420, 84, 28, '#ffb02e', 'right');
  plate(W - 390, 40, 350, 320); cx.lineJoin = 'round'; cx.strokeStyle = '#dfe5e4'; cx.lineWidth = 9; cx.beginPath();
  for (let k = 0; k <= M; k += 3) { const a = TR.left[k % M], b = TR.right[k % M], p = mini([(a[0] + b[0]) / 2, (a[1] + b[1]) / 2]); k ? cx.lineTo(...p) : cx.moveTo(...p); } cx.closePath(); cx.stroke();
  const dot = (x, y, c) => { const p = mini([x, y]); cx.fillStyle = c; cx.beginPath(); cx.arc(...p, 11, 0, 7); cx.fill(); cx.lineWidth = 3; cx.strokeStyle = '#14171a'; cx.stroke(); };
  if (ghost.G.visible) dot(ghost.G.position.x, -ghost.G.position.z, '#5c8cff'); dot(at(E.x, t), at(E.y, t), '#ff5a45');
  plate(40, H - 210, 330, 170); text(Math.round(sp).toString(), 200, H - 92, 112, '#fff', 'right', 700); text('km/h', 216, H - 92, 32, '#c4cdcf');
  cx.save(); if (opt.cam === 'driver') cx.translate(370 - W / 2, -190);
  plate(W / 2 - 330, H - 210, 660, 170);
  cx.save(); cx.translate(W / 2 - 220, H - 122); cx.rotate(-st * 1.6); cx.lineWidth = 11; cx.strokeStyle = '#eef1ee'; cx.beginPath(); cx.arc(0, 0, 54, 0, 7); cx.moveTo(-54, 0); cx.lineTo(54, 0); cx.stroke(); cx.fillStyle = '#ffb02e'; cx.fillRect(-6, -62, 12, 16); cx.restore();
  text(`${Math.abs(st * 57.3).toFixed(1)}° ${Math.abs(st) < .003 ? '' : st > 0 ? 'left' : 'right'}`, W / 2 - 140, H - 112, 30);
  const bar = (y, v, c, n) => { text(n, W / 2 + 20, y + 20, 24, '#c4cdcf'); cx.fillStyle = '#3a4247'; cx.fillRect(W / 2 + 130, y, 170, 24); cx.fillStyle = c; cx.fillRect(W / 2 + 130, y, 170 * v, 24); };
  bar(H - 172, th, '#63cf83', 'Throttle'); bar(H - 128, br, '#ff5a45', 'Brake'); text('Estimated, not measured', W / 2, H - 58, 22, '#ffcf80', 'center'); cx.restore();
  plate(W - 390, H - 210, 350, 170); const gx = W - 300, gy = H - 125; cx.strokeStyle = '#59646a'; cx.lineWidth = 3; for (const r of [30, 62]) { cx.beginPath(); cx.arc(gx, gy, r, 0, 7); cx.stroke(); }
  const gl_ = at(E.glat, t), gn = at(E.glong, t); cx.fillStyle = '#ffb02e'; cx.beginPath(); cx.arc(gx + clamp(gl_, -1.3, 1.3) * 50, gy + clamp(gn, -1.3, 1.3) * 50, 11, 0, 7); cx.fill();
  text(`${Math.hypot(gl_, gn).toFixed(1)} g`, W - 215, H - 128, 44); text(`Line ±${(at(E.sigma, t)).toFixed(1)} m`, W - 215, H - 82, 26, '#ffcf80');
  if (Math.abs(at(E.n, t)) > TR.half_width) { plate(W / 2 - 130, 160, 260, 62); text('Off track', W / 2, 202, 34, '#ff9b85', 'center'); }
  const c = D.calls.findLast(c => c.t <= t && t - c.t < 3.2); if (c) { cx.font = '700 48px system-ui, sans-serif'; const w = cx.measureText(c.text).width + 80; plate(W / 2 - w / 2, 48, w, 92); text(c.text, W / 2, 110, 48, '#fff', 'center', 700); }
}
const chase = new THREE.Vector3(), look = new THREE.Vector3();
function draw(t) {
  place(kart, E, t, at(E.z, t)); const L = lapAt(t), P = kart.G.position;
  ghost.G.visible = opt.ghost && inLap(L) && L !== BEST; if (ghost.G.visible) { const g = Math.min(D.laps[BEST] + t - D.laps[L], D.laps[BEST + 1]); place(ghost, E, g, at(E.z, g)); }
  real.G.visible = opt.truth; if (opt.truth) place(real, D.truth, t, at(E.z, t));
  const bp = bandG.attributes.position; for (let i = 0; i < BN; i++) { const q = t - i * .04, h = at(E.head, q), s = at(E.sigma, q), x = at(E.x, q), y = at(E.y, q), z = at(E.z, q) + .03; bp.setXYZ(2 * i, x - Math.sin(h) * s, z, -(y + Math.cos(h) * s)); bp.setXYZ(2 * i + 1, x + Math.sin(h) * s, z, -(y - Math.cos(h) * s)); } bp.needsUpdate = true;
  let h = 0; for (let i = 0; i < 9; i++) h += at(E.head, t - .32 + i * .06) / 9;       // camera depends only on time, so exports match playback
  const f = new THREE.Vector3(Math.cos(h), 0, -Math.sin(h)); kart.hide(opt.cam !== 'driver');
  if (opt.cam === 'chase') { chase.copy(P).addScaledVector(f, -4.6).y += 2.0; look.copy(P).addScaledVector(f, 5).y += .5; cam.fov = 58; }
  else if (opt.cam === 'heli') { chase.copy(P).addScaledVector(f, -16).y += 30; look.copy(P).addScaledVector(f, 7); cam.fov = 45; }
  else { kart.eye.getWorldPosition(chase); const F = new THREE.Vector3(1, 0, 0).applyQuaternion(kart.G.quaternion); chase.addScaledVector(F, -.12).y += .1; look.copy(chase).addScaledVector(F, 5).y -= 2.1; cam.fov = 80; }
  cam.position.copy(chase); cam.up.set(0, 1, 0); cam.updateProjectionMatrix(); cam.lookAt(look);
  sun.position.copy(P).add(new THREE.Vector3(35, 60, 25)); sun.target.position.copy(P);
  ren.render(scene, cam); cx.drawImage(gl, 0, 0); hud(t);
}

// ---------- controls ----------
let t = Math.max(T0, D.laps[0] - 4), playing = false, prev = 0, busy = false, said = null;
const seek = $('seek'); seek.min = T0; seek.max = T0 + DUR;
const ui = () => { seek.value = t; $('clock').textContent = `${fmt(t - T0)} / ${fmt(DUR)}`; $('play').textContent = playing ? 'Pause' : 'Play'; };
const go = v => { t = clamp(v, T0, T0 + DUR); said = null; if (!busy) draw(t); ui(); };
function speak() { const c = D.calls.findLast(c => c.t <= t && t - c.t < .5); if (c && c !== said) { said = c; if (opt.voice) { speechSynthesis.cancel(); const u = new SpeechSynthesisUtterance(c.text); u.rate = 1.15; speechSynthesis.speak(u); } } }
function loop(now) { if (playing && !busy) { t += Math.min(.1, (now - prev) / 1000) * +$('rate').value; if (t >= T0 + DUR) { t = T0 + DUR; playing = false; } draw(t); speak(); ui(); } prev = now; requestAnimationFrame(loop); }
$('play').onclick = () => { playing = !playing; ui(); }; seek.oninput = () => go(+seek.value); $('cam').onchange = e => { opt.cam = e.target.value; go(t); };
for (const k of ['ghost', 'truth', 'voice']) $(k).onclick = e => { opt[k] = !opt[k]; e.target.setAttribute('aria-pressed', opt[k]); if (k === 'voice' && !opt.voice) speechSynthesis.cancel(); go(t); };
LAPS.forEach((l, i) => { const r = $('laps').insertRow(); r.insertCell().textContent = `Lap ${i + 1}${i === BEST ? ', best' : ''}`; r.insertCell().textContent = fmt(l); if (i === BEST) r.className = 'best'; });
D.coach.rows.slice(0, 6).forEach(r => { const li = document.createElement('li'), b = document.createElement('button'); b.textContent = `Lap ${r.lap}, turn ${r.corner}: ${r.loss.toFixed(2)} s lost. ${r.text[0].toUpperCase() + r.text.slice(1)}.`; b.onclick = () => go(timeAtDist(startDist(r.lap - 1) + D.corners[r.corner - 1].start - 40)); li.append(b); $('coach').append(li); });
[['best', 'Best lap'], ['all', 'Whole session'], ['clip', 'Next 5 seconds']].forEach(([v, n]) => $('what').add(new Option(n, v)));

// Frame-by-frame export: every frame is rendered, however slow the computer is.
export async function exportVideo(from, to, fps = 60, onProgress = () => { }) {
  const { Output, Mp4OutputFormat, BufferTarget, CanvasSource } = await import('mediabunny');
  const output = new Output({ format: new Mp4OutputFormat(), target: new BufferTarget() }), src = new CanvasSource(screen, { codec: 'avc', bitrate: 16e6 });
  output.addVideoTrack(src, { frameRate: fps }); await output.start(); const n = Math.round((to - from) * fps);
  for (let i = 0; i < n; i++) { draw(from + i / fps); await src.add(i / fps, 1 / fps); if (i % 15 === 0) { onProgress(i / n); await new Promise(r => setTimeout(r)); } }
  await output.finalize(); return new Blob([output.target.buffer], { type: 'video/mp4' });
}
$('export').onclick = async () => {
  if (busy) return; busy = true; playing = false; $('export').disabled = true; const w = $('what').value, back = t;
  const [a, b] = w === 'best' ? [D.laps[BEST], D.laps[BEST + 1]] : w === 'all' ? [T0, T0 + DUR] : [t, Math.min(t + 5, T0 + DUR)];
  try { const blob = await exportVideo(a, b, 60, p => $('status').textContent = `Rendering ${Math.round(p * 100)}%`); const l = document.createElement('a'); l.href = URL.createObjectURL(blob); l.download = `replay-${w}.mp4`; l.click(); $('status').textContent = `Saved ${(blob.size / 1e6).toFixed(1)} MB, 1080p at 60 fps`; }
  catch (e) { $('status').textContent = `Export failed: ${e.message}. Try the latest Chrome.`; } finally { busy = false; $('export').disabled = false; go(back); }
};
window.replay = { go, opt, exportVideo, D, LAPS, BEST };
go(t); requestAnimationFrame(loop);
