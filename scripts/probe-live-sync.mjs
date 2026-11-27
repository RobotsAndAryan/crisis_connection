// Two independent Firebase clients (separate anonymous sessions) measure cross-device latency
// for every live-synced collection: aidCamps, emergencyAlerts (update + delete), fieldReports, hazardZones.
import { initializeApp } from 'firebase/app';
import { getAuth, signInAnonymously } from 'firebase/auth';
import { getFirestore, doc, setDoc, deleteDoc, onSnapshot, collection } from 'firebase/firestore';
import fs from 'node:fs';

const env = Object.fromEntries(
  fs.readFileSync(new URL('../.env', import.meta.url), 'utf8')
    .split('\n').filter((l) => l.includes('=') && !l.startsWith('#')).map((l) => [l.slice(0, l.indexOf('=')), l.slice(l.indexOf('=') + 1).trim()])
);
const cfg = { apiKey: env.VITE_FIREBASE_API_KEY, authDomain: env.VITE_FIREBASE_AUTH_DOMAIN, projectId: env.VITE_FIREBASE_PROJECT_ID, appId: env.VITE_FIREBASE_APP_ID };

const phone = initializeApp(cfg, 'phone');
const laptop = initializeApp(cfg, 'laptop');
await signInAnonymously(getAuth(phone));
await signInAnonymously(getAuth(laptop));
const dbP = getFirestore(phone);
const dbL = getFirestore(laptop);

const tag = `probe-${Date.now()}`;
const results = {};

function waitFor(coll, predicate) {
  return new Promise((resolve) => {
    const unsub = onSnapshot(collection(dbL, coll), (snap) => {
      if (predicate(snap)) { unsub(); resolve(performance.now()); }
    });
  });
}
async function measure(name, coll, predicate, write) {
  const listening = waitFor(coll, predicate);
  await new Promise((r) => setTimeout(r, 800)); // let initial snapshot settle
  const t0 = performance.now();
  await write();
  results[name] = Math.round((await listening) - t0);
}

await measure('hazard added', 'hazardZones', (s) => s.docs.some((d) => d.id === tag),
  () => setDoc(doc(dbP, 'hazardZones', tag), { id: tag, name: 'probe', coords: { x: 1, y: 1 }, radius: 1, dangerLevel: 1, active: false }));
await measure('alert created', 'emergencyAlerts', (s) => s.docs.some((d) => d.id === tag),
  () => setDoc(doc(dbP, 'emergencyAlerts', tag), { id: tag, title: 'probe', message: 'probe', acknowledged: false }));
await measure('alert acknowledged', 'emergencyAlerts', (s) => s.docs.some((d) => d.id === tag && d.data().acknowledged === true),
  () => setDoc(doc(dbP, 'emergencyAlerts', tag), { acknowledged: true }, { merge: true }));
await measure('alert deleted (undo)', 'emergencyAlerts', (s) => !s.docs.some((d) => d.id === tag),
  () => deleteDoc(doc(dbP, 'emergencyAlerts', tag)));
await measure('field report', 'fieldReports', (s) => s.docs.some((d) => d.id === tag),
  () => setDoc(doc(dbP, 'fieldReports', tag), { id: tag, campId: 'probe', campName: 'probe', resolved: true }));

await deleteDoc(doc(dbP, 'hazardZones', tag));
await deleteDoc(doc(dbP, 'fieldReports', tag));
console.log('CROSS_DEVICE_LATENCY_MS', JSON.stringify(results));
process.exit(0);
