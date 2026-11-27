import { deleteDoc, doc, onSnapshot, setDoc, collection } from 'firebase/firestore';
import { AidCamp, EmergencyAlert, HazardZone } from '../types/crisis';
import { getFirebaseRuntime } from './firebase';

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
