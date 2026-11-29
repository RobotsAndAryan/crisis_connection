import { signInAnonymously } from 'firebase/auth';
import {
  collection,
  deleteDoc,
  doc,
  getDocs,
  onSnapshot,
  setDoc,
  writeBatch,
} from 'firebase/firestore';
import { AidCamp, EmergencyAlert, FieldReport, HazardZone, UncertaintyLogEntry } from '../types/crisis';
import { getFirebaseRuntime, initFirebaseServices } from './firebase';

/**
 * Ensures Web Firebase runtime + anonymous authentication are ready before writing to Firestore
 * (prevents silent PERMISSION_DENIED failures when the browser started offline and came online later).
 */
async function ensureFirestoreReady(): Promise<{
  db: NonNullable<ReturnType<typeof getFirebaseRuntime>['db']>;
} | { error: string }> {
  let runtime = getFirebaseRuntime();
  if (!runtime.configured || !runtime.db) {
    runtime = await initFirebaseServices();
  }
  if (!runtime.configured || !runtime.db) {
    return {
      error:
        'Cloud Firestore is not configured on this Web app. Open Settings/Diagnostics (gear icon) or set VITE_FIREBASE_* env vars to broadcast to internet-connected devices.',
    };
  }
  if (runtime.auth && !runtime.auth.currentUser) {
    try {
      await signInAnonymously(runtime.auth);
    } catch (err) {
      return {
        error:
          err instanceof Error
            ? `Firebase Auth failed: ${err.message}`
            : 'Unable to authenticate with Firebase.',
      };
    }
  }
  return { db: runtime.db };
}

/**
 * Publishes a Base Camp Broadcast to Firestore `emergencyAlerts`, delivering it in real time
 * (~150-250 ms) to every Android, iOS, and Web device connected to the internet.
 */
export async function publishBroadcastToFirestore(
  alert: EmergencyAlert
): Promise<{ ok: boolean; error?: string }> {
  const ready = await ensureFirestoreReady();
  if ('error' in ready) {
    return { ok: false, error: ready.error };
  }
  try {
    await setDoc(doc(ready.db, 'emergencyAlerts', alert.id), alert, { merge: true });
    return { ok: true };
  } catch (err) {
    return {
      ok: false,
      error: err instanceof Error ? err.message : 'Firestore broadcast write failed.',
    };
  }
}

/**
 * Instant cross-device writes. Firestore applies each write to the local cache first
 * (latency compensation) and pushes it to every other listening device in ~150-250 ms.
 */

export async function pushCampToFirestore(camp: AidCamp): Promise<boolean> {
  const { db, configured } = getFirebaseRuntime();
  if (!configured || !db) return false;
  try {
    await setDoc(doc(db, 'aidCamps', camp.id), camp, { merge: true });
    return true;
  } catch {
    return false;
  }
}

export async function updateAlertInFirestore(
  alertId: string,
  patch: Partial<EmergencyAlert>
): Promise<boolean> {
  const { db, configured } = getFirebaseRuntime();
  if (!configured || !db) return false;
  try {
    await setDoc(doc(db, 'emergencyAlerts', alertId), patch, { merge: true });
    return true;
  } catch {
    return false;
  }
}

export async function deleteAlertFromFirestore(alertId: string): Promise<boolean> {
  const { db, configured } = getFirebaseRuntime();
  if (!configured || !db) return false;
  try {
    await deleteDoc(doc(db, 'emergencyAlerts', alertId));
    return true;
  } catch {
    return false;
  }
}

export async function saveHazardToFirestore(hazard: HazardZone): Promise<boolean> {
  const { db, configured } = getFirebaseRuntime();
  if (!configured || !db) return false;
  try {
    await setDoc(doc(db, 'hazardZones', hazard.id), hazard, { merge: true });
    return true;
  } catch {
    return false;
  }
}

export function subscribeToFirestoreHazards(onHazards: (hazards: HazardZone[]) => void): () => void {
  const { db, configured } = getFirebaseRuntime();
  if (!configured || !db) return () => {};
  try {
    return onSnapshot(
      collection(db, 'hazardZones'),
      (snap) => {
        const list = snap.docs
          .map((d) => ({ ...(d.data() as HazardZone), id: d.id }))
          .filter(
            (h) =>
              h.coords && typeof h.coords.x === 'number' && typeof h.coords.y === 'number'
          );
        onHazards(list);
      },
      (err) => {
        console.warn('[CrisisConnection] Firestore hazardZones listener warning:', err.message);
      }
    );
  } catch {
    return () => {};
  }
}

/**
 * Resets demo collections in Firestore cleanly: writes bumped seed camps, seed alerts,
 * seed uncertainty logs, and seed hazards, and removes stale non-seed alerts, hazards,
 * and field reports created during prior demo runs.
 */
export async function resetDemoInFirestore(state: {
  camps: AidCamp[];
  hazards: HazardZone[];
  alerts: EmergencyAlert[];
  reports: FieldReport[];
  uncertaintyLogs: UncertaintyLogEntry[];
}): Promise<boolean> {
  const { db, configured } = getFirebaseRuntime();
  if (!configured || !db) return false;
  try {
    const [alertSnap, hazardSnap, reportSnap] = await Promise.all([
      getDocs(collection(db, 'emergencyAlerts')),
      getDocs(collection(db, 'hazardZones')),
      getDocs(collection(db, 'fieldReports')),
    ]);

    const seedAlertIds = new Set(state.alerts.map((a) => a.id));
    const seedHazardIds = new Set(state.hazards.map((h) => h.id));
    const seedReportIds = new Set(state.reports.map((r) => r.id));

    const batch = writeBatch(db);
    for (const camp of state.camps) {
      batch.set(doc(db, 'aidCamps', camp.id), camp);
    }
    for (const alert of state.alerts) {
      batch.set(doc(db, 'emergencyAlerts', alert.id), alert);
    }
    for (const hazard of state.hazards) {
      batch.set(doc(db, 'hazardZones', hazard.id), hazard);
    }
    for (const unc of state.uncertaintyLogs) {
      batch.set(doc(db, 'uncertaintyLogs', unc.id), unc);
    }
    for (const d of alertSnap.docs) {
      if (!seedAlertIds.has(d.id)) batch.delete(d.ref);
    }
    for (const d of hazardSnap.docs) {
      if (!seedHazardIds.has(d.id)) batch.delete(d.ref);
    }
    for (const d of reportSnap.docs) {
      if (!seedReportIds.has(d.id)) batch.delete(d.ref);
    }

    await batch.commit();
    return true;
  } catch {
    return false;
  }
}

/**
 * Merges a full cloud snapshot into local state by id: updates changed records, adds new
 * ones, and drops records that were previously seen in the cloud but have since been deleted
 * on another device. Local-only records (never synced) are kept.
 */
export function mergeById<T extends { id: string }>(
  local: T[],
  cloud: T[],
  seenCloudIds: Set<string>,
  placeNew: 'start' | 'end' = 'start'
): T[] {
  const cloudById = new Map(cloud.map((c) => [c.id, c]));
  const kept: T[] = [];
  for (const item of local) {
    const remote = cloudById.get(item.id);
    if (remote) {
      kept.push({ ...item, ...remote });
      cloudById.delete(item.id);
    } else if (!seenCloudIds.has(item.id)) {
      kept.push(item);
    }
  }
  seenCloudIds.clear();
  cloud.forEach((c) => seenCloudIds.add(c.id));
  const fresh = Array.from(cloudById.values());
  return placeNew === 'start' ? [...fresh, ...kept] : [...kept, ...fresh];
}
