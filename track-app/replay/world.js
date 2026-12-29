// The circuit and its surroundings, built from the track map and the weather at the time of the session.
// Everything is generated here (no downloaded models or photos), so a replay works offline inside the app.
import * as THREE from 'three';
import { Sky } from 'three/addons/objects/Sky.js';

export const V = (x, y, z = 0) => new THREE.Vector3(x, z, -y); // engine metres (east, north, up) -> scene
const rand = (
  (s) => () =>
    (s = (s * 16807) % 2147483647) / 2147483647
)(7); // same scenery every time

function canvasTexture(w, h, draw, repeat = [1, 1]) {
  const c = document.createElement('canvas');
  c.width = w;
  c.height = h;
  draw(c.getContext('2d'), w, h);
  const t = new THREE.CanvasTexture(c);
  t.wrapS = t.wrapT = THREE.RepeatWrapping;
  t.repeat.set(...repeat);
  t.colorSpace = THREE.SRGBColorSpace;
  t.anisotropy = 8;
  return t;
}
function noise(g, w, h, n, colors, size = [1, 2]) {
  for (let i = 0; i < n; i++) {
    g.fillStyle = colors[(rand() * colors.length) | 0];
    const s = size[0] + rand() * (size[1] - size[0]);
    g.fillRect(rand() * w, rand() * h, s, s);
  }
}

export const textures = {
  asphalt: (wet) =>
    canvasTexture(512, 512, (g, w, h) => {
      g.fillStyle = wet ? '#2a2d31' : '#43464b';
      g.fillRect(0, 0, w, h);
      noise(g, w, h, 26000, wet ? ['#24272b', '#33363b', '#3b3f44'] : ['#3a3d42', '#4d5055', '#565a5f', '#2f3236', '#5f6267'], [1, 2.4]);
      g.globalAlpha = 0.022;
      for (let i = 0; i < 40; i++) {
        g.fillStyle = rand() < 0.5 ? '#000' : '#fff';
        g.beginPath();
        g.ellipse(rand() * w, rand() * h, 20 + rand() * 60, 10 + rand() * 30, rand() * 3, 0, 7);
        g.fill();
      }
    }),
  grass: () =>
    canvasTexture(512, 512, (g, w, h) => {
      for (let i = 0; i < 8; i++) {
        g.fillStyle = i % 2 ? '#4f7a32' : '#5a8638';
        g.fillRect(0, (i * h) / 8, w, h / 8);
      } // mowing stripes
      noise(g, w, h, 30000, ['#3f6a27', '#6a9a43', '#4b762e', '#77a64c', '#36591f'], [1, 2]);
    }),
  kerb: () =>
    canvasTexture(256, 64, (g, w, h) => {
      for (let i = 0; i < 4; i++) {
        g.fillStyle = i % 2 ? '#f2f2f2' : '#d1262b';
        g.fillRect((i * w) / 4, 0, w / 4, h);
      }
      g.fillStyle = 'rgba(0,0,0,.18)';
      g.fillRect(0, h * 0.8, w, h * 0.2);
    }),
  board: (text, bg, fg) =>
    canvasTexture(1024, 128, (g, w, h) => {
      g.fillStyle = bg;
      g.fillRect(0, 0, w, h);
      g.fillStyle = fg;
      g.font = '700 84px system-ui, sans-serif';
      g.textAlign = 'center';
      g.textBaseline = 'middle';
      g.letterSpacing = '18px';
      g.fillText(text, w / 2, h / 2 + 4);
    }),
  cloud: () =>
    canvasTexture(256, 256, (g, w, h) => {
      for (let i = 0; i < 14; i++) {
        const x = 60 + rand() * 136,
          y = 90 + rand() * 76,
          r = 30 + rand() * 50,
          gr = g.createRadialGradient(x, y, 0, x, y, r);
        gr.addColorStop(0, 'rgba(255,255,255,.55)');
        gr.addColorStop(1, 'rgba(255,255,255,0)');
        g.fillStyle = gr;
        g.fillRect(0, 0, w, h);
      }
    }),
};

/** Track geometry: centre line, edges, normals and distance round the lap, all as plain arrays. */
export function geometry(track) {
  const c = track.centre,
    h = track.half,
    n = c.length,
    s = new Float64Array(n + 1),
    nx = new Float64Array(n),
    ny = new Float64Array(n);
  for (let i = 0; i < n; i++) {
    const a = c[i],
      b = c[(i + 1) % n];
    s[i + 1] = s[i] + Math.hypot(b[0] - a[0], b[1] - a[1]);
  }
  for (let i = 0; i < n; i++) {
    const a = c[(i + n - 2) % n],
      b = c[(i + 2) % n],
      l = Math.hypot(b[0] - a[0], b[1] - a[1]) || 1;
    nx[i] = -(b[1] - a[1]) / l;
    ny[i] = (b[0] - a[0]) / l;
  } // left normal
  const z = (i) => (track.z ? track.z[i % n] : 0);
  const at = (d) => {
    d = ((d % s[n]) + s[n]) % s[n];
    let lo = 0,
      hi = n;
    while (hi - lo > 1) {
      const m = (lo + hi) >> 1;
      if (s[m] <= d) lo = m;
      else hi = m;
    }
    return lo;
  };
  const edge = (i, side, extra = 0) => [c[i][0] + nx[i] * side * (h[i] + extra), c[i][1] + ny[i] * side * (h[i] + extra)];
  return { c, h, n, s, nx, ny, z, at, edge, length: s[n] };
}

/** A strip along the track between two offsets from the centre (positive = left), with texture running along it. */
function strip(G, from, to, y, material, opts = {}) {
  const { i0 = 0, i1 = G.n, closed = true, vScale = 0.25, side = 0 } = opts,
    pos = [],
    uv = [],
    idx = [];
  const count = i1 - i0 + (closed ? 1 : 0);
  for (let k = 0; k < count; k++) {
    const i = (i0 + k) % G.n,
      off = (o) => (typeof o === 'function' ? o(i) : side ? side * (G.h[i] + o) : o);
    const a = from === 'edge' ? null : off(from),
      b = off(to);
    for (const [o, u] of [
      [a, 0],
      [b, 1],
    ]) {
      pos.push(G.c[i][0] + G.nx[i] * o, G.z(i) + y, -(G.c[i][1] + G.ny[i] * o));
      uv.push(u, G.s[i] * vScale);
    }
  }
  for (let k = 0; k < count - 1; k++) {
    const p = 2 * k;
    idx.push(p, p + 1, p + 2, p + 1, p + 3, p + 2);
  } // facing up: the scene flips north to -z
  const g = new THREE.BufferGeometry();
  g.setAttribute('position', new THREE.Float32BufferAttribute(pos, 3));
  g.setAttribute('uv', new THREE.Float32BufferAttribute(uv, 2));
  g.setIndex(idx);
  g.computeVertexNormals();
  let up = 0;
  for (let i = 0; i < g.attributes.normal.count; i += 7) up += g.attributes.normal.getY(i);
  if (up < 0) {
    for (let k = 0; k < idx.length; k += 3) [idx[k + 1], idx[k + 2]] = [idx[k + 2], idx[k + 1]];
    g.setIndex(idx);
    g.computeVertexNormals();
  } // which way round depends on the offsets' order
  const m = new THREE.Mesh(g, material);
  m.receiveShadow = true;
  return m;
}

export function buildWorld(scene, renderer, data, quality) {
  const W = data.weather || {
    cloud: 0.15,
    rain_mm: 0,
    wind_ms: 2,
    wind_dir: 240,
    condition: 'clear',
    sun: { elevation: 45, azimuth: 200 },
    temp_c: 28,
  };
  const G = geometry(data.track),
    wet = (W.rain_mm || 0) > 0.1 || /rain|drizzle|thunder/.test(W.condition || ''),
    cloud = Math.min(1, W.cloud ?? 0.15);
  const el = THREE.MathUtils.degToRad(Math.max(-8, W.sun?.elevation ?? 45)),
    az = THREE.MathUtils.degToRad(W.sun?.azimuth ?? 200);
  const sunDir = new THREE.Vector3(Math.sin(az) * Math.cos(el), Math.sin(el), -Math.cos(az) * Math.cos(el)).normalize();
  const night = (W.sun?.elevation ?? 45) < -2,
    dusk = !night && (W.sun?.elevation ?? 45) < 8;

  // sky, and the light it gives
  const sky = new Sky();
  sky.scale.setScalar(5000);
  const u = sky.material.uniforms;
  u.turbidity.value = 2 + cloud * 9 + (wet ? 4 : 0);
  u.rayleigh.value = night ? 0.2 : 1.2 + cloud * 1.5 + (dusk ? 1.5 : 0);
  u.mieCoefficient.value = 0.004 + cloud * 0.01;
  u.mieDirectionalG.value = 0.82;
  u.sunPosition.value.copy(sunDir);
  scene.add(sky);
  const pm = new THREE.PMREMGenerator(renderer),
    env = new THREE.Scene();
  env.add(sky.clone());
  scene.environment = pm.fromScene(env, 0.04).texture;
  pm.dispose();
  renderer.toneMappingExposure = night ? 0.32 : dusk ? 0.46 : 0.5 - cloud * 0.08;
  const haze = new THREE.Color().setHSL(0.58, night ? 0.25 : 0.3 - cloud * 0.2, night ? 0.06 : wet ? 0.62 : 0.72 - cloud * 0.05);
  scene.fog = new THREE.FogExp2(haze, (W.condition === 'fog' ? 0.012 : wet ? 0.0045 : 0.0016) * (night ? 1.5 : 1));

  const hemi = new THREE.HemisphereLight(night ? 0x2a3550 : 0xcfe3ff, night ? 0x0b0d10 : 0x4a5a33, night ? 0.4 : 0.62 - cloud * 0.15);
  scene.add(hemi);
  const sun = new THREE.DirectionalLight(
    dusk ? 0xffc48a : 0xfff1dc,
    night ? 0.0 : Math.max(0.3, 3.2 * Math.sin(Math.max(el, 0.05)) * (1 - cloud * 0.7) + 0.4),
  );
  sun.castShadow = !night && cloud < 0.9;
  sun.shadow.mapSize.setScalar(quality.shadow);
  Object.assign(sun.shadow.camera, { left: -26, right: 26, top: 26, bottom: -26, near: 1, far: 220 });
  sun.shadow.bias = -0.0004;
  sun.shadow.normalBias = 0.04;
  scene.add(sun, sun.target);

  // ground and track surfaces
  const grassTex = textures.grass();
  grassTex.repeat.set(90, 90);
  // the ground follows the track's own height nearby and settles to a plain further out
  const samples = [];
  for (let i = 0; i < G.n; i += 6) samples.push([G.c[i][0], G.c[i][1], G.z(i)]);
  const meanZ = samples.reduce((a, p) => a + p[2], 0) / samples.length;
  const groundZ = (x, y) => {
    let w = 0,
      z = 0,
      d2 = 1e18;
    for (const p of samples) {
      const q = (x - p[0]) ** 2 + (y - p[1]) ** 2 + 1,
        v = 1 / (q * q);
      w += v;
      z += v * p[2];
      if (q < d2) d2 = q;
    }
    const f = Math.min(1, Math.max(0, (Math.sqrt(d2) - 14) / 70)),
      e = f * f * (3 - 2 * f);
    return (z / w - 0.1) * (1 - e) + (meanZ - 0.6) * e;
  };
  const gg = new THREE.PlaneGeometry(1400, 1400, 140, 140);
  gg.rotateX(-Math.PI / 2);
  const cx = G.c.reduce((a, p) => a + p[0], 0) / G.n,
    cy = G.c.reduce((a, p) => a + p[1], 0) / G.n;
  gg.translate(cx, 0, -cy);
  {
    const p = gg.attributes.position;
    for (let i = 0; i < p.count; i++) p.setY(i, groundZ(p.getX(i), -p.getZ(i)));
    gg.computeVertexNormals();
  }
  const ground = new THREE.Mesh(
    gg,
    new THREE.MeshStandardMaterial({
      map: grassTex,
      roughness: wet ? 0.55 : 0.95,
      color: wet ? 0xa9b9a2 : 0xe6ece0,
      envMapIntensity: 0.35,
    }),
  );
  ground.receiveShadow = true;
  scene.add(ground);
  const horizon = new THREE.Mesh(
    new THREE.CircleGeometry(4000, 48).rotateX(-Math.PI / 2),
    new THREE.MeshStandardMaterial({ map: grassTex, roughness: 1 }),
  );
  horizon.position.set(cx, meanZ - 0.8, -cy);
  scene.add(horizon);
  const asphalt = textures.asphalt(wet);
  asphalt.repeat.set(1.6, 1);
  const tarmac = new THREE.MeshStandardMaterial({
    map: asphalt,
    roughness: wet ? 0.18 : 0.88,
    metalness: 0,
    envMapIntensity: wet ? 1.4 : 0.5,
    color: wet ? 0xb9bec6 : 0xffffff,
  });
  scene.add(
    strip(
      G,
      (i) => -G.h[i],
      (i) => G.h[i],
      0.01,
      tarmac,
      { vScale: 0.12 },
    ),
  );
  const runoff = new THREE.MeshStandardMaterial({ color: 0x8f8a7c, roughness: 1 }); // gravel and dust past the edges
  scene.add(
    strip(
      G,
      (i) => G.h[i],
      (i) => G.h[i] + 2.2,
      -0.005,
      runoff,
    ),
    strip(
      G,
      (i) => -G.h[i] - 2.2,
      (i) => -G.h[i],
      -0.005,
      runoff,
    ),
  );
  const white = new THREE.MeshStandardMaterial({ color: 0xf3f3ee, roughness: 0.6 });
  scene.add(
    strip(
      G,
      (i) => G.h[i] - 0.45,
      (i) => G.h[i] - 0.3,
      0.02,
      white,
    ),
    strip(
      G,
      (i) => -G.h[i] + 0.3,
      (i) => -G.h[i] + 0.45,
      0.02,
      white,
    ),
  );
  // the ideal line the engine worked out (metres left of the centre), painted on the road; shown with the Line button
  let idealLine = null;
  const ideal = data.track.ideal;
  if (ideal && ideal.length === G.n) {
    idealLine = strip(
      G,
      (i) => ideal[i] - 0.15,
      (i) => ideal[i] + 0.15,
      0.03,
      new THREE.MeshStandardMaterial({ color: 0x35e08a, emissive: 0x1d9c5c, emissiveIntensity: 0.8, roughness: 0.5 }),
    );
    idealLine.visible = false;
    scene.add(idealLine);
  }
  // start/finish line and grid boxes
  {
    const fin = strip(
      G,
      (i) => -G.h[i],
      (i) => G.h[i],
      0.025,
      new THREE.MeshStandardMaterial({
        map: canvasTexture(256, 32, (g, w, h) => {
          for (let i = 0; i < 16; i++)
            for (let j = 0; j < 2; j++) {
              g.fillStyle = (i + j) % 2 ? '#111' : '#f5f5f5';
              g.fillRect((i * w) / 16, (j * h) / 2, w / 16, h / 2);
            }
        }),
        roughness: 0.6,
      }),
      { i0: 0, i1: 3, closed: false, vScale: 1 },
    );
    scene.add(fin);
  }

  // kerbs on the inside and the exit of every corner
  const kerbMat = new THREE.MeshStandardMaterial({ map: textures.kerb(), roughness: 0.55 });
  for (const c of data.track.corners || []) {
    const i0 = G.at(c.start - 4),
      i1 = G.at(c.start + c.length + 4),
      side = c.side === 'Left' ? 1 : -1,
      span = (i1 - i0 + G.n) % G.n;
    if (span < 4) continue;
    const kerb = strip(
      G,
      (i) => side * (G.h[i] - 0.1),
      (i) => side * (G.h[i] + 1.1),
      0.045,
      kerbMat,
      { i0, i1: i0 + span, closed: false, vScale: 0.5 },
    );
    kerb.castShadow = false;
    scene.add(kerb);
    const out = strip(
      G,
      (i) => -side * (G.h[i] + 1.1),
      (i) => -side * (G.h[i] - 0.1),
      0.045,
      kerbMat,
      {
        i0: G.at(c.start + c.length * 0.6),
        i1: G.at(c.start + c.length * 0.6) + Math.max(4, Math.round(span * 0.5)),
        closed: false,
        vScale: 0.5,
      },
    );
    scene.add(out);
  }

  // tyre walls on the outside of corners, a pit wall and a grandstand on the main straight, a start gantry
  const tyre = new THREE.InstancedMesh(
    new THREE.TorusGeometry(0.32, 0.14, 8, 14).rotateX(Math.PI / 2),
    new THREE.MeshStandardMaterial({ color: 0x15171a, roughness: 0.95 }),
    6000,
  );
  const tm = new THREE.Matrix4(),
    tc = new THREE.Color();
  let tn = 0;
  const wall = (i0, count, side, extra) => {
    for (let k = 0; k < count && tn < 5990; k++) {
      const i = (i0 + k * 2) % G.n,
        p = G.edge(i, side, extra);
      for (let lvl = 0; lvl < 3; lvl++) {
        tm.makeTranslation(p[0], G.z(i) + 0.14 + lvl * 0.27, -p[1]);
        tyre.setMatrixAt(tn, tm);
        tyre.setColorAt(tn, tc.set(lvl === 1 && k % 6 < 3 ? 0xf2f2f2 : 0x16181b));
        tn++;
      }
    }
  };
  for (const c of data.track.corners || []) {
    const side = c.side === 'Left' ? -1 : 1;
    wall(G.at(c.start - 6), Math.round((c.length + 22) / 1), side, 4.2);
  }
  tyre.count = tn;
  tyre.castShadow = tyre.receiveShadow = true;
  scene.add(tyre);

  const place = (obj, d, off, y = 0, face = 0) => {
    const i = G.at(d),
      p = [G.c[i][0] + G.nx[i] * off, G.c[i][1] + G.ny[i] * off];
    obj.position.copy(V(p[0], p[1], G.z(i) + y));
    obj.rotation.y = Math.atan2(G.ny[i], G.nx[i]) + face;
    scene.add(obj);
    return obj;
  };
  const concrete = new THREE.MeshStandardMaterial({ color: 0xc9cbc8, roughness: 0.9 }),
    steel = new THREE.MeshStandardMaterial({ color: 0x3a4048, roughness: 0.4, metalness: 0.7 });
  const ember = 0xff5f2e;
  // pit wall with Axiom boards along the main straight
  for (let d = -40; d < 50; d += 6) {
    const w = new THREE.Mesh(new THREE.BoxGeometry(0.4, 1.1, 6), concrete);
    w.castShadow = w.receiveShadow = true;
    place(w, d, -(G.h[G.at(d)] + 3.2), 0.55);
  }
  const boardTex = textures.board('AXIOM', '#0b0e13', '#ff5f2e'),
    boardTex2 = textures.board('AXIOM', '#ff5f2e', '#0b0e13');
  for (let d = -36; d < 48; d += 12) {
    const b = new THREE.Mesh(
      new THREE.PlaneGeometry(6, 0.75),
      new THREE.MeshStandardMaterial({ map: ((d / 12) | 0) % 2 ? boardTex : boardTex2, roughness: 0.5 }),
    );
    place(b, d, -(G.h[G.at(d)] + 2.98), 0.58, -Math.PI / 2);
  }
  // grandstand
  {
    const g = new THREE.Group();
    for (let r = 0; r < 8; r++) {
      const step = new THREE.Mesh(new THREE.BoxGeometry(5, 0.5, 60), concrete);
      step.position.set(r * 1.0, 0.25 + r * 0.5, 0);
      step.castShadow = step.receiveShadow = true;
      g.add(step);
      const seats = new THREE.Mesh(
        new THREE.BoxGeometry(0.5, 0.35, 58),
        new THREE.MeshStandardMaterial({ color: r % 3 === 0 ? ember : 0x2b3440, roughness: 0.6 }),
      );
      seats.position.set(r * 1.0 - 1.8, 0.7 + r * 0.5, 0);
      g.add(seats);
    }
    const roof = new THREE.Mesh(new THREE.BoxGeometry(11, 0.25, 62), steel);
    roof.position.set(4.2, 7.6, 0);
    roof.rotation.z = -0.08;
    roof.castShadow = true;
    g.add(roof);
    for (const z of [-29, -10, 10, 29]) {
      const post = new THREE.Mesh(new THREE.CylinderGeometry(0.12, 0.12, 7.6), steel);
      post.position.set(8.8, 3.8, z);
      g.add(post);
    }
    place(g, 5, -(G.h[G.at(5)] + 9), 0, Math.PI);
  }
  // pit building behind the wall
  {
    const pit = new THREE.Mesh(new THREE.BoxGeometry(9, 4.5, 46), new THREE.MeshStandardMaterial({ color: 0xe8e9ea, roughness: 0.7 }));
    pit.castShadow = pit.receiveShadow = true;
    place(pit, -60, -(G.h[G.at(-60)] + 12), 2.25, 0);
    const glass = new THREE.Mesh(
      new THREE.BoxGeometry(9.05, 1.4, 44),
      new THREE.MeshStandardMaterial({ color: 0x1b2530, roughness: 0.05, metalness: 0.6, envMapIntensity: 1.5 }),
    );
    place(glass, -60, -(G.h[G.at(-60)] + 12), 3.2, 0);
  }
  // start gantry with lights
  {
    const g = new THREE.Group(),
      span = G.h[0] * 2 + 3;
    for (const z of [-span / 2, span / 2]) {
      const p = new THREE.Mesh(new THREE.BoxGeometry(0.35, 6.5, 0.35), steel);
      p.position.set(0, 3.25, z);
      p.castShadow = true;
      g.add(p);
    }
    const beam = new THREE.Mesh(
      new THREE.BoxGeometry(0.6, 1.1, span + 0.4),
      new THREE.MeshStandardMaterial({ color: 0x0b0e13, roughness: 0.5 }),
    );
    beam.position.y = 6.2;
    beam.castShadow = true;
    g.add(beam);
    const logo = new THREE.Mesh(
      new THREE.PlaneGeometry(span * 0.6, 0.7),
      new THREE.MeshBasicMaterial({ map: textures.board('AXIOM', '#0b0e13', '#ff5f2e') }),
    );
    logo.position.set(-0.31, 6.2, 0);
    logo.rotation.y = -Math.PI / 2;
    g.add(logo);
    const logo2 = logo.clone();
    logo2.position.x = 0.31;
    logo2.rotation.y = Math.PI / 2;
    g.add(logo2);
    for (let k = 0; k < 5; k++) {
      const l = new THREE.Mesh(
        new THREE.SphereGeometry(0.13, 12, 8),
        new THREE.MeshStandardMaterial({ color: 0x220000, emissive: 0x00ff66, emissiveIntensity: 0.6 }),
      );
      l.position.set(-0.35, 5.55, (k - 2) * 0.55);
      g.add(l);
    }
    place(g, 0, 0, 0, 0);
  }

  // trees and bushes, kept clear of the track
  const far = (p, clear) => {
    for (let i = 0; i < G.n; i += 4) {
      const d = Math.hypot(p[0] - G.c[i][0], p[1] - G.c[i][1]);
      if (d < G.h[i] + clear) return false;
    }
    return true;
  };
  let minX = 1e9,
    maxX = -1e9,
    minY = 1e9,
    maxY = -1e9;
  for (const p of G.c) {
    minX = Math.min(minX, p[0]);
    maxX = Math.max(maxX, p[0]);
    minY = Math.min(minY, p[1]);
    maxY = Math.max(maxY, p[1]);
  }
  const N = quality.trees,
    trunk = new THREE.InstancedMesh(
      new THREE.CylinderGeometry(0.16, 0.26, 2.2, 6).translate(0, 1.1, 0),
      new THREE.MeshStandardMaterial({ color: 0x5a4632, roughness: 1 }),
      N,
    );
  const crownGeo = new THREE.IcosahedronGeometry(1.9, 1).scale(1, 1.15, 1).translate(0, 3.6, 0),
    crown = new THREE.InstancedMesh(
      crownGeo,
      new THREE.MeshStandardMaterial({ roughness: 0.9, flatShading: true, envMapIntensity: 0.2 }),
      N,
    );
  const trees = [];
  let k = 0,
    tries = 0;
  while (k < N && tries++ < N * 40) {
    const p = [minX - 90 + rand() * (maxX - minX + 180), minY - 90 + rand() * (maxY - minY + 180)];
    if (!far(p, 22)) continue;
    const s = 1.6 + rand() * 1.8,
      m = new THREE.Matrix4().compose(
        V(p[0], p[1], groundZ(p[0], p[1]) - 0.1),
        new THREE.Quaternion().setFromAxisAngle(new THREE.Vector3(0, 1, 0), rand() * 6),
        new THREE.Vector3(s * 0.9, s, s * 0.9),
      );
    trunk.setMatrixAt(k, m);
    crown.setMatrixAt(k, m);
    crown.setColorAt(k, new THREE.Color().setHSL(0.25 + rand() * 0.07, 0.38 + rand() * 0.2, (wet ? 0.1 : 0.12) + rand() * 0.07));
    trees.push({ m, s, phase: rand() * 6 });
    k++;
  }
  trunk.count = crown.count = k;
  trunk.castShadow = crown.castShadow = true;
  crown.receiveShadow = true;
  scene.add(trunk, crown);

  // clouds drifting with the wind
  const clouds = new THREE.Group(),
    cTex = textures.cloud();
  const nc = Math.round(cloud * quality.clouds);
  for (let i = 0; i < nc; i++) {
    const sp = new THREE.Sprite(
      new THREE.SpriteMaterial({
        map: cTex,
        transparent: true,
        depthWrite: false,
        opacity: 0.55 + cloud * 0.4,
        color: wet ? 0x9aa3ad : 0xffffff,
        fog: false,
      }),
    );
    const s = 220 + rand() * 380;
    sp.scale.set(s, s * 0.45, 1);
    sp.position.set((rand() - 0.5) * 2400, 260 + rand() * 260, (rand() - 0.5) * 2400);
    clouds.add(sp);
  }
  scene.add(clouds);

  // rain
  let rain = null;
  if (wet) {
    const n = quality.rain,
      pos = new Float32Array(n * 6);
    for (let i = 0; i < n; i++) {
      const x = (rand() - 0.5) * 80,
        y = rand() * 40,
        z = (rand() - 0.5) * 80;
      pos.set([x, y, z, x, y - 0.7, z], i * 6);
    }
    const g = new THREE.BufferGeometry();
    g.setAttribute('position', new THREE.BufferAttribute(pos, 3));
    rain = new THREE.LineSegments(g, new THREE.LineBasicMaterial({ color: 0xaab4c0, transparent: true, opacity: 0.35 }));
    rain.frustumCulled = false;
    scene.add(rain);
  }

  // floodlights after dark
  if (night)
    for (let d = 0; d < G.length; d += 90) {
      const i = G.at(d),
        p = G.edge(i, -1, 6);
      const l = new THREE.PointLight(0xfff2dd, 120, 70, 1.6);
      l.position.copy(V(p[0], p[1], 12));
      scene.add(l);
      const pole = new THREE.Mesh(new THREE.CylinderGeometry(0.15, 0.2, 12), steel);
      pole.position.copy(V(p[0], p[1], 6));
      scene.add(pole);
    }

  const wind = new THREE.Vector2(
    Math.sin(THREE.MathUtils.degToRad(W.wind_dir ?? 240)),
    Math.cos(THREE.MathUtils.degToRad(W.wind_dir ?? 240)),
  ).multiplyScalar(-(W.wind_ms ?? 2));
  function update(t, focus) {
    sun.position.copy(focus).addScaledVector(sunDir, 120);
    sun.target.position.copy(focus);
    clouds.children.forEach((c, i) => {
      c.position.x += wind.x * 0.02;
      c.position.z -= wind.y * 0.02;
      if (Math.abs(c.position.x) > 1300) c.position.x *= -0.98;
      if (Math.abs(c.position.z) > 1300) c.position.z *= -0.98;
    });
    if (rain) {
      rain.position.set(focus.x, focus.y, focus.z);
      const p = rain.geometry.attributes.position;
      for (let i = 0; i < p.count; i += 2) {
        let y = p.getY(i) - 0.9;
        if (y < 0) y += 40;
        p.setY(i, y);
        p.setY(i + 1, y - 0.7);
        p.setX(i + 1, p.getX(i) + wind.x * 0.05);
      }
      p.needsUpdate = true;
    }
  }
  return { G, update, weather: W, wet, night, sunDir, idealLine };
}
