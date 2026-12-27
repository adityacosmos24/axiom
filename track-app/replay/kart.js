// A racing kart and its driver, built from shapes so it loads instantly. Front wheels steer, wheels spin with speed,
// the hands turn the steering wheel, and the body and head lean with cornering and braking force.
import * as THREE from 'three';
import { RoundedBoxGeometry } from 'three/addons/geometries/RoundedBoxGeometry.js';

const plastic = c => new THREE.MeshPhysicalMaterial({ color: c, roughness: .32, clearcoat: 1, clearcoatRoughness: .12 });
const dark = new THREE.MeshStandardMaterial({ color: 0x15181c, roughness: .55, metalness: .3 });
const chrome = new THREE.MeshStandardMaterial({ color: 0xb8bec6, roughness: .22, metalness: 1 });
const rubber = new THREE.MeshStandardMaterial({ color: 0x0f1012, roughness: .92 });
const suitDark = new THREE.MeshStandardMaterial({ color: 0x1b2028, roughness: .8 });

function tyre(r, w) { // rounded tyre profile, turned round the axle
  const pts = []; for (let i = 0; i <= 12; i++) { const a = -Math.PI / 2 + i / 12 * Math.PI; pts.push(new THREE.Vector2(r - .045 + Math.cos(a) * .045, Math.sin(a) * w / 2)); }
  pts.unshift(new THREE.Vector2(r * .62, -w / 2)); pts.push(new THREE.Vector2(r * .62, w / 2));
  return new THREE.LatheGeometry(pts, 28).rotateX(Math.PI / 2);
}
function wheel(r, w, color) {
  const g = new THREE.Group(), t = new THREE.Mesh(tyre(r, w), rubber), rim = new THREE.Mesh(new THREE.CylinderGeometry(r * .62, r * .62, w * .8, 20).rotateX(Math.PI / 2), chrome);
  const hub = new THREE.Mesh(new THREE.CylinderGeometry(r * .22, r * .22, w * .9, 12).rotateX(Math.PI / 2), plastic(color));
  t.castShadow = true; g.add(t, rim, hub);
  for (let k = 0; k < 5; k++) { const s = new THREE.Mesh(new THREE.BoxGeometry(.03, r * 1.1, .02), chrome); s.rotation.z = k / 5 * Math.PI; s.position.z = w * .41; g.add(s); } // spokes show the spin
  return g;
}
function limb(a, b, r, mat) { const m = new THREE.Mesh(new THREE.CapsuleGeometry(r, 1, 4, 10), mat); m.castShadow = true; m.userData = { a, b }; return m; }
function stretch(m, a, b) { const d = new THREE.Vector3().subVectors(b, a), len = d.length(); m.position.copy(a).addScaledVector(d, .5); m.scale.set(1, Math.max(.01, (len - 2 * m.geometry.parameters.radius) / 1), 1); m.quaternion.setFromUnitVectors(new THREE.Vector3(0, 1, 0), d.normalize()); }

/** Kart (x forward, y up, z left) with driver. `color`: the racer's colour; `number` on the nose. */
export function makeKart(color, number, { ghost = false } = {}) {
  const root = new THREE.Group(), body = new THREE.Group(); root.add(body);
  const paint = plastic(color), white = plastic(0xf4f5f7);
  const add = (m, x, y, z, parent = body) => { m.position.set(x, y, z); m.castShadow = true; m.receiveShadow = true; parent.add(m); return m; };
  // chassis: floor tray, frame rails, side pods, nose, front panel, rear bumper
  add(new THREE.Mesh(new THREE.BoxGeometry(1.35, .03, .62), dark), .05, .07, 0);
  for (const z of [-.33, .33]) add(new THREE.Mesh(new THREE.CylinderGeometry(.016, .016, 1.4).rotateZ(Math.PI / 2), chrome), .05, .1, z);
  for (const z of [-.5, .5]) add(new THREE.Mesh(new RoundedBoxGeometry(.78, .16, .18, 4, .07), paint), -.05, .14, z);
  add(new THREE.Mesh(new RoundedBoxGeometry(.5, .14, 1.1, 4, .07), paint), .86, .13, 0);
  const panel = add(new THREE.Mesh(new RoundedBoxGeometry(.12, .32, .46, 3, .05), white), .5, .3, 0); panel.rotation.z = -.35;
  { const c = document.createElement('canvas'); c.width = c.height = 128; const g = c.getContext('2d'); g.fillStyle = '#fff'; g.fillRect(0, 0, 128, 128); g.fillStyle = '#0b0e13'; g.font = '700 84px system-ui'; g.textAlign = 'center'; g.textBaseline = 'middle'; g.fillText(String(number), 64, 70);
    const plate = new THREE.Mesh(new THREE.PlaneGeometry(.26, .26), new THREE.MeshStandardMaterial({ map: new THREE.CanvasTexture(c), roughness: .5 })); plate.position.set(.068, 0, 0); plate.rotation.y = Math.PI / 2; panel.add(plate); }
  add(new THREE.Mesh(new RoundedBoxGeometry(.16, .14, 1.15, 3, .06), dark), -.78, .14, 0);
  add(new THREE.Mesh(new RoundedBoxGeometry(.42, .5, .44, 4, .08), new THREE.MeshStandardMaterial({ color: 0x20252c, roughness: .6 })), -.32, .3, 0).rotation.z = .22; // seat
  // engine and exhaust on the right
  add(new THREE.Mesh(new RoundedBoxGeometry(.28, .3, .22, 3, .04), new THREE.MeshStandardMaterial({ color: 0x8a9099, roughness: .4, metalness: .8 })), -.45, .28, -.42);
  add(new THREE.Mesh(new THREE.CylinderGeometry(.045, .045, .5).rotateZ(Math.PI / 2), chrome), -.68, .22, -.52);
  // steering column and wheel
  const column = add(new THREE.Mesh(new THREE.CylinderGeometry(.018, .018, .5), chrome), .3, .32, 0); column.rotation.z = 1.05;
  const wheelHub = new THREE.Group(); wheelHub.position.set(.12, .47, 0); wheelHub.rotation.order = 'ZXY'; wheelHub.rotation.z = -1.0; body.add(wheelHub); // turns about its own column
  const ring = new THREE.Mesh(new THREE.TorusGeometry(.15, .018, 8, 24).rotateY(Math.PI / 2), dark); wheelHub.add(ring);
  const spoke = new THREE.Mesh(new THREE.BoxGeometry(.01, .02, .28), dark); wheelHub.add(spoke);
  // wheels: front ones steer
  const fr = [], all = [];
  for (const [x, z, r, w] of [[.52, .58, .13, .14], [.52, -.58, .13, .14], [-.55, .62, .14, .2], [-.55, -.62, .14, .2]]) {
    const pivot = new THREE.Group(); pivot.position.set(x, r, z); body.add(pivot); const wh = wheel(r, w, color); pivot.add(wh); all.push(wh); if (x > 0) fr.push(pivot);
  }
  // driver
  const driver = new THREE.Group(); driver.position.set(-.3, .3, 0); body.add(driver);
  const suit = new THREE.MeshStandardMaterial({ color, roughness: .75 });
  const torso = new THREE.Mesh(new THREE.CapsuleGeometry(.17, .32, 6, 14), suit); torso.position.set(-.02, .3, 0); torso.rotation.z = .42; torso.castShadow = true; driver.add(torso);
  const stripe = new THREE.Mesh(new THREE.CapsuleGeometry(.172, .3, 6, 14, 1), suitDark); stripe.scale.set(.35, 1, 1.01); stripe.position.copy(torso.position); stripe.rotation.copy(torso.rotation); driver.add(stripe);
  const neck = new THREE.Group(); neck.position.set(-.06, .6, 0); driver.add(neck);
  const helmet = new THREE.Mesh(new THREE.SphereGeometry(.15, 24, 18), plastic(color)); helmet.scale.set(1.08, 1, .96); helmet.position.y = .12; helmet.castShadow = true; neck.add(helmet);
  const lid = new THREE.Mesh(new THREE.SphereGeometry(.152, 24, 18, 0, Math.PI * 2, 0, Math.PI * .42), white); lid.position.y = .12; lid.scale.set(1.08, 1, .96); neck.add(lid);
  const visor = new THREE.Mesh(new THREE.SphereGeometry(.153, 24, 12, -Math.PI * .32, Math.PI * .64, Math.PI * .38, Math.PI * .2), new THREE.MeshPhysicalMaterial({ color: 0x0b0d12, roughness: .05, metalness: .5, clearcoat: 1, envMapIntensity: 2 }));
  visor.position.y = .12; visor.scale.set(1.08, 1, .96); visor.rotation.y = Math.PI / 2; visor.rotation.z = Math.PI; neck.add(visor);
  const legs = [-.1, .1].map(z => { const thigh = limb(null, null, .07, suitDark), shin = limb(null, null, .06, suitDark); driver.add(thigh, shin);
    stretch(thigh, new THREE.Vector3(.05, .12, z), new THREE.Vector3(.42, .22, z * 1.3)); stretch(shin, new THREE.Vector3(.42, .22, z * 1.3), new THREE.Vector3(.86, .05, z * .9)); return thigh; });
  const arms = [1, -1].map(side => { const up = limb(null, null, .055, suit), lo = limb(null, null, .05, suit), hand = new THREE.Mesh(new THREE.SphereGeometry(.045, 10, 8), suitDark); driver.add(up, lo, hand); return { side, up, lo, hand }; });

  if (ghost) root.traverse(o => { if (o.isMesh) { o.material = new THREE.MeshBasicMaterial({ color, transparent: true, opacity: .22, depthWrite: false }); o.castShadow = false; } });

  let spin = 0;
  const q = new THREE.Vector3(), elbowOut = new THREE.Vector3();
  /** Pose for one moment: speed m/s, steer (front wheel angle, rad, left +), throttle/brake 0–1, side and forward force (m/s²), dt for wheel spin. */
  function pose({ speed = 0, steer = 0, glat = 0, glong = 0, dt = 0 }) {
    spin = (spin - speed * dt / .135) % (Math.PI * 2); all.forEach(w => w.rotation.z = spin);
    fr.forEach(p => p.rotation.y = THREE.MathUtils.clamp(steer, -.5, .5));
    // local axes: x forward, y up, z to the right; a left turn has steer and glat positive
    const wheelTurn = THREE.MathUtils.clamp(-steer * 6, -2.2, 2.2); wheelHub.rotation.x = wheelTurn;                                           // anticlockwise for a left turn
    body.rotation.x = THREE.MathUtils.clamp(glat * .006, -.05, .05); body.rotation.z = THREE.MathUtils.clamp(glong * .004, -.03, .03);      // chassis rolls out, nose dips under braking
    driver.rotation.x = THREE.MathUtils.clamp(glat * .035, -.35, .35); driver.rotation.z = THREE.MathUtils.clamp(glong * .012, -.12, .12); // body thrown out of the corner, forward under braking
    neck.rotation.x = -THREE.MathUtils.clamp(glat * .02, -.2, .2) - THREE.MathUtils.clamp(steer * .6, -.3, .3);                         // head into the corner
    // hands at a quarter to three on the turned wheel: a point on the rim, carried into the driver's own space
    root.updateMatrixWorld(true);
    for (const a of arms) {
      const ang = a.side * Math.PI / 2 * .85; q.set(0, Math.cos(ang) * .15, Math.sin(ang) * .15);
      const hand = driver.worldToLocal(wheelHub.localToWorld(q.clone()));
      const shoulder = new THREE.Vector3(.08, .5, a.side * .17); elbowOut.set((shoulder.x + hand.x) / 2 - .02, (shoulder.y + hand.y) / 2 - .1, a.side * .24);
      stretch(a.up, shoulder, elbowOut); stretch(a.lo, elbowOut, hand); a.hand.position.copy(hand);
    }
  }
  pose({});
  return { root, pose, head: neck };
}
