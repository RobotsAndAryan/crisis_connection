import {
  collection,
  doc,
  getDocs,
  onSnapshot,
  setDoc,
  writeBatch,
} from 'firebase/firestore';
import {
  AidCamp,
  EmergencyAlert,
  EmergencyProtocol,
  FieldPackSnapshot,
  FieldReport,
  HazardZone,
  UncertaintyLogEntry,
} from '../types/crisis';
import { getFirebaseRuntime } from './firebase';

const STORAGE_KEYS = {
  CAMPS: 'cc_local_camps_v1',
  HAZARDS: 'cc_local_hazards_v1',
  REPORTS: 'cc_local_reports_v1',
  ALERTS: 'cc_local_alerts_v1',
  UNCERTAINTY: 'cc_local_uncertainty_v1',
  SNAPSHOT: 'cc_field_pack_snapshot_v1',
};

export interface LocalDatabaseState {
  camps: AidCamp[];
  hazards: HazardZone[];
  reports: FieldReport[];
  alerts: EmergencyAlert[];
  uncertaintyLogs: UncertaintyLogEntry[];
  snapshot: FieldPackSnapshot | null;
}

function readJson<T>(key: string): T | null {
  try {
    const raw = localStorage.getItem(key);
    return raw ? (JSON.parse(raw) as T) : null;
  } catch {
    return null;
  }
}

function writeJson(key: string, value: unknown): void {
  try {
    localStorage.setItem(key, JSON.stringify(value));
  } catch (err) {
    console.warn('[CrisisConnection] Local storage quota warning:', err);
  }
}

export function loadLocalDatabase(): Partial<LocalDatabaseState> {
  return {
    camps: readJson<AidCamp[]>(STORAGE_KEYS.CAMPS) ?? undefined,
    hazards: readJson<HazardZone[]>(STORAGE_KEYS.HAZARDS) ?? undefined,
    reports: readJson<FieldReport[]>(STORAGE_KEYS.REPORTS) ?? undefined,
    alerts: readJson<EmergencyAlert[]>(STORAGE_KEYS.ALERTS) ?? undefined,
    uncertaintyLogs: readJson<UncertaintyLogEntry[]>(STORAGE_KEYS.UNCERTAINTY) ?? undefined,
    snapshot: readJson<FieldPackSnapshot>(STORAGE_KEYS.SNAPSHOT) ?? null,
  };
}

export function persistLocalDatabase(state: {
  camps: AidCamp[];
  hazards: HazardZone[];
  reports: FieldReport[];
  alerts: EmergencyAlert[];
  uncertaintyLogs: UncertaintyLogEntry[];
}): void {
  writeJson(STORAGE_KEYS.CAMPS, state.camps);
  writeJson(STORAGE_KEYS.HAZARDS, state.hazards);
  writeJson(STORAGE_KEYS.REPORTS, state.reports);
  writeJson(STORAGE_KEYS.ALERTS, state.alerts);
  writeJson(STORAGE_KEYS.UNCERTAINTY, state.uncertaintyLogs);
}

export function createFieldDepartureSnapshot(
  camps: AidCamp[],
  hazards: HazardZone[],
  protocols: EmergencyProtocol[],
  nanoModelWarmed: boolean
): FieldPackSnapshot {
  const payload = JSON.stringify({
    camps: camps.map((c) => `${c.id}:${c.availableBeds}:${c.version}`),
    hazards: hazards.length,
    protocols: protocols.length,
  });
  let hash = 2166136261;
  for (let i = 0; i < payload.length; i++) {
    hash ^= payload.charCodeAt(i);
    hash = Math.imul(hash, 16777619);
  }
  const checksum = `CC-${(hash >>> 0).toString(16).toUpperCase().padStart(8, '0')}`;

  const snapshot: FieldPackSnapshot = {
    downloadedAt: new Date().toISOString(),
    campCount: camps.length,
    protocolCount: protocols.length,
    hazardCount: hazards.filter((h) => h.active).length,
    checksum,
    nanoModelWarmed,
  };
  writeJson(STORAGE_KEYS.SNAPSHOT, snapshot);
  return snapshot;
}

export function clearLocalDatabase(): void {
  Object.values(STORAGE_KEYS).forEach((k) => localStorage.removeItem(k));
}

/**
 * Safely merges partial Firestore aidCamp documents into full AidCamp records so
 * sparse updates from mobile clients can never wipe required nested fields
 * (`coords`, `supplies`, `capabilities`, `history`) or crash the UI.
 */
export function mergeCloudCampsIntoLocal(
  baseCamps: AidCamp[],
  cloudDocs: Array<Partial<AidCamp> & { id: string }>,
  opts?: { dirtyLocalCampIds?: ReadonlySet<string> }
): AidCamp[] {
  if (cloudDocs.length === 0) return baseCamps;
  const cloudById = new Map(cloudDocs.map((d) => [d.id, d]));

  return baseCamps.map((local) => {
    const remote = cloudById.get(local.id);
    if (!remote) return local;

    // Preserve strictly newer local/BLE offline edits when reconnecting online before pushing them up
    if (
      opts?.dirtyLocalCampIds?.has(local.id) &&
      typeof remote.version === 'number' &&
      local.version > remote.version
    ) {
      return local;
    }

    const remoteSafety =
      typeof remote.safetyLevel === 'number' ? remote.safetyLevel : local.safetyLevel;

    return {
      ...local,
      status: remote.status ?? local.status,
      availableBeds:
        typeof remote.availableBeds === 'number' ? remote.availableBeds : local.availableBeds,
      totalBeds: typeof remote.totalBeds === 'number' ? remote.totalBeds : local.totalBeds,
      safetyLevel: remoteSafety,
      dangerLevel:
        typeof remote.dangerLevel === 'number'
          ? remote.dangerLevel
          : Math.max(1, 11 - remoteSafety),
      uncertaintyScore:
        typeof remote.uncertaintyScore === 'number'
          ? remote.uncertaintyScore
          : local.uncertaintyScore,
      uncertaintyNotes: remote.uncertaintyNotes ?? local.uncertaintyNotes,
      lastUpdated: remote.lastUpdated ?? local.lastUpdated,
      lastUpdatedBy: remote.lastUpdatedBy ?? local.lastUpdatedBy,
      version: typeof remote.version === 'number' ? remote.version : local.version,
      coords:
        remote.coords &&
        typeof remote.coords.x === 'number' &&
        typeof remote.coords.y === 'number'
          ? remote.coords
          : local.coords,
      supplies:
        remote.supplies && typeof remote.supplies.waterLiters === 'number'
          ? remote.supplies
          : local.supplies,
      capabilities:
        Array.isArray(remote.capabilities) && remote.capabilities.length > 0
          ? remote.capabilities
          : local.capabilities,
      history:
        Array.isArray(remote.history) && remote.history.length > 0 ? remote.history : local.history,
    };
  });
}

// --- Firestore Cloud Sync (active when Firebase is configured & in BASE_CAMP_ONLINE mode) ---

export async function syncStateToFirestore(state: {
  camps: AidCamp[];
  alerts: EmergencyAlert[];
  uncertaintyLogs: UncertaintyLogEntry[];
}): Promise<{ synced: boolean; count: number; error?: string }> {
  const { db, configured } = getFirebaseRuntime();
  if (!configured || !db) {
    return { synced: false, count: 0 };
  }

  try {
    const batch = writeBatch(db);
    let count = 0;

    for (const camp of state.camps) {
      batch.set(doc(db, 'aidCamps', camp.id), camp, { merge: true });
      count++;
    }
    for (const alert of state.alerts.slice(0, 15)) {
      batch.set(doc(db, 'emergencyAlerts', alert.id), alert, { merge: true });
      count++;
    }
    for (const unc of state.uncertaintyLogs.slice(0, 20)) {
      batch.set(doc(db, 'uncertaintyLogs', unc.id), unc, { merge: true });
      count++;
    }

    await batch.commit();
    return { synced: true, count };
  } catch (err) {
    return {
      synced: false,
      count: 0,
      error: err instanceof Error ? err.message : 'Firestore write error',
    };
  }
}

export async function saveFieldReportToFirestore(report: FieldReport): Promise<boolean> {
  const { db, configured } = getFirebaseRuntime();
  if (!configured || !db) return false;
  try {
    const { photoDataUrl, ...withoutHugePhoto } = report;
    await setDoc(
      doc(db, 'fieldReports', report.id),
      {
        ...withoutHugePhoto,
        hasPhoto: Boolean(photoDataUrl),
        syncedToCloud: true,
      },
      { merge: true }
    );
    return true;
  } catch {
    return false;
  }
}

export async function pullCampsFromFirestore(): Promise<
  Array<Partial<AidCamp> & { id: string }> | null
> {
  const { db, configured } = getFirebaseRuntime();
  if (!configured || !db) return null;
  try {
    const snap = await getDocs(collection(db, 'aidCamps'));
    if (snap.empty) return null;
    return snap.docs.map((d) => ({
      ...(d.data() as Partial<AidCamp>),
      id: d.id,
    }));
  } catch {
    return null;
  }
}

export function subscribeToFirestoreCamps(
  onDocs: (docs: Array<Partial<AidCamp> & { id: string }>) => void
): () => void {
  const { db, configured } = getFirebaseRuntime();
  if (!configured || !db) return () => {};
  try {
    return onSnapshot(
      collection(db, 'aidCamps'),
      (snap) => {
        if (snap.empty) return;
        const docs = snap.docs.map((d) => ({
          ...(d.data() as Partial<AidCamp>),
          id: d.id,
        }));
        onDocs(docs);
      },
      (err) => {
        console.warn('[CrisisConnection] Firestore aidCamps listener warning:', err.message);
      }
    );
  } catch {
    return () => {};
  }
}

export function subscribeToFirestoreAlerts(
  onAlerts: (alerts: EmergencyAlert[]) => void
): () => void {
  const { db, configured } = getFirebaseRuntime();
  if (!configured || !db) return () => {};
  try {
    return onSnapshot(
      collection(db, 'emergencyAlerts'),
      (snap) => {
        const list: EmergencyAlert[] = snap.docs
          .map((d) => {
            const raw = d.data() as Record<string, unknown>;
            const title = typeof raw.title === 'string' ? raw.title.trim() : '';
            const message = typeof raw.message === 'string' ? raw.message.trim() : '';
            if (!title && !message) return null;
            const rawSev = typeof raw.severity === 'string' ? raw.severity.trim().toUpperCase() : 'INFO';
            const severity: EmergencyAlert['severity'] =
              rawSev === 'CRITICAL' || rawSev === 'URGENT'
                ? 'CRITICAL'
                : rawSev === 'WARNING' || rawSev === 'WARN' || rawSev === 'HIGH'
                  ? 'WARNING'
                  : 'INFO';
            const rawTs = raw.timestamp;
            let timestamp = new Date().toISOString();
            if (typeof rawTs === 'string' && rawTs.trim()) {
              timestamp = rawTs;
            } else if (
              rawTs &&
              typeof rawTs === 'object' &&
              'toDate' in rawTs &&
              typeof (rawTs as { toDate?: () => Date }).toDate === 'function'
            ) {
              timestamp = (rawTs as { toDate: () => Date }).toDate().toISOString();
            } else if (typeof rawTs === 'number' && Number.isFinite(rawTs)) {
              timestamp = new Date(rawTs).toISOString();
            }
            return {
              id: d.id,
              severity,
              title: title || 'Base Camp Broadcast',
              message: message || title,
              campId: typeof raw.campId === 'string' ? raw.campId : undefined,
              timestamp,
              source:
                typeof raw.source === 'string' && raw.source.trim()
                  ? raw.source
                  : 'Base Camp Cloud',
              acknowledged: Boolean(raw.acknowledged),
              propagatedViaMesh: Boolean(raw.propagatedViaMesh),
            } as EmergencyAlert;
          })
          .filter((a): a is EmergencyAlert => a !== null)
          .sort((a, b) => b.timestamp.localeCompare(a.timestamp));
        onAlerts(list);
      },
      (err) => {
        console.warn('[CrisisConnection] Firestore alerts listener warning:', err.message);
      }
    );
  } catch {
    return () => {};
  }
}

export function subscribeToFirestoreReports(
  onReports: (reports: FieldReport[]) => void
): () => void {
  const { db, configured } = getFirebaseRuntime();
  if (!configured || !db) return () => {};
  try {
    return onSnapshot(
      collection(db, 'fieldReports'),
      (snap) => {
        const list: FieldReport[] = snap.docs
          .map((d) => {
            const raw = d.data() as Partial<FieldReport>;
            if (!raw.campId || !raw.campName) return null;
            return {
              id: d.id,
              campId: raw.campId,
              campName: raw.campName,
              workerId: raw.workerId ?? 'field-unit',
              workerName: raw.workerName ?? 'Field Handset',
              timestamp: raw.timestamp ?? new Date().toISOString(),
              reportedBeds: typeof raw.reportedBeds === 'number' ? raw.reportedBeds : 0,
              reportedSafety: typeof raw.reportedSafety === 'number' ? raw.reportedSafety : 5,
              reportedStatus: raw.reportedStatus ?? 'ACTIVE',
              notes: raw.notes ?? 'Field update from mobile handset',
              source: raw.source ?? 'FIELD_WORKER',
              syncedToCloud: true,
              resolved: Boolean(raw.resolved),
            } as FieldReport;
          })
          .filter((r): r is FieldReport => r !== null);
        onReports(list);
      },
      (err) => {
        console.warn('[CrisisConnection] Firestore fieldReports listener warning:', err.message);
      }
    );
  } catch {
    return () => {};
  }
}
