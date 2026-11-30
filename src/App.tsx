/*
 * Design Direction (Crisis Connection: Matte Graphite Field Instrument)
 * - Mode: Operate (humanitarian dispatch, field triage, peer mesh sync, and cloud reconciliation).
 * - Character: Taut, legible, field-rugged.
 * - World: Topographic SAR field maps, handheld emergency radios, and medical dispatch boards (matte mineral graphite ramp, IBM Plex Sans + Mono, off-white primary actions, single radio-steel accent).
 * - Moments: (1) Sector Meridian topographic map with UTM ticks, relief contours, hatched hazard exclusion zones, dual-route comparison, and collision-free labels; (2) Cloud ward CCTV monitor paired with structured reconciliation diff.
 * - Signature: Calibrated 10-tick hairline UncertaintyMeter paired with monospace camp callsigns, Lamport versions, and 6-hour bed depletion history.
 */
import {
  deleteAlertFromFirestore,
  mergeById,
  publishBroadcastToFirestore,
  pushCampToFirestore,
  resetDemoInFirestore,
  saveHazardToFirestore,
  subscribeToFirestoreHazards,
  updateAlertInFirestore,
} from './services/liveSync';
import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { InferenceMode } from 'firebase/ai';
import {
  AidCamp,
  CctvBedAnalysisResult,
  ChatMessage,
  ConflictResolutionResult,
  Coordinates,
  EmergencyAlert,
  FieldPackSnapshot,
  FieldReport,
  HazardZone,
  InferenceTelemetryEntry,
  MeshChatMessage,
  MeshPeer,
  MeshSyncEvent,
  OperatingMode,
  ShortageForecastResult,
  UncertaintyLogEntry,
} from './types/crisis';
import {
  INITIAL_AID_CAMPS,
  INITIAL_ALERTS,
  INITIAL_FIELD_REPORTS,
  INITIAL_HAZARD_ZONES,
  INITIAL_MESH_PEERS,
  INITIAL_PROTOCOLS,
  INITIAL_UNCERTAINTY_LOGS,
} from './data/seedData';
import {
  FirebaseRuntimeState,
  getFirebaseRuntime,
  initFirebaseServices,
} from './services/firebase';
import {
  analyzeCctvImageCloud,
  checkOnDeviceNanoStatus,
  detectPatternsAndForecastCloud,
  OnDeviceCapabilityStatus,
  queryFieldAssistantStream,
  resolveConflictsCloud,
  warmUpOnDeviceNanoModel,
} from './services/hybridAI';
import {
  clearLocalDatabase,
  createFieldDepartureSnapshot,
  loadLocalDatabase,
  mergeCloudCampsIntoLocal,
  persistLocalDatabase,
  pullCampsFromFirestore,
  saveFieldReportToFirestore,
  subscribeToFirestoreAlerts,
  subscribeToFirestoreCamps,
  subscribeToFirestoreReports,
  syncStateToFirestore,
} from './services/localStorageDb';
import {
  computeAdaptiveMeshCycle,
  LocalMeshTransceiver,
  mergeMeshCamps,
  MeshPacket,
} from './services/meshSync';
import {
  applyBleCampUpdate,
  bleBroadcastMsgId,
  bleCodeToSeverity,
  BleBridgeSnapshot,
  BleConnectOptions,
  BleMeshBridge,
  BleMeshPacket,
  BleMeshTextPacket,
  campBleFingerprint,
  generateBleCallsign,
  generateBleMsgId,
  isWebBluetoothSupported,
} from './services/bleMeshClient';
import {
  OfflineModeState,
  WebNetworkMonitor,
  WebNetworkOfflinePolicy,
  WebNetworkSnapshot,
} from './services/networkMonitor';
import {
  generateCctvImageDataUrl,
  SAMPLE_CCTV_PRESETS,
  SampleCctvPreset,
} from './utils/cctvGenerator';
import { ActiveTab, TopCommandBar } from './components/TopCommandBar';
import { TacticalMapView } from './components/TacticalMapView';
import { FieldAssistantView } from './components/FieldAssistantView';
import { LocalMeshView } from './components/LocalMeshView';
import { CloudCommandView } from './components/CloudCommandView';
import { FirebaseDiagnosticsModal } from './components/FirebaseDiagnosticsModal';
import { ClosedLoopBanner } from './components/ClosedLoopBanner';
import { DemoWalkthroughDrawer } from './components/DemoWalkthroughDrawer';
import { DemoPlaybackBar } from './components/DemoPlaybackBar';
import { ExtensionDemoDirective, ExtensionPanelView } from './components/ExtensionPanelView';
import {
  computeDemoProgress,
  DEMO_SEQUENCE_STEPS,
  DEMO_TICK_INTERVAL_MS,
  DEMO_TOTAL_DURATION_MS,
  DemoBeat,
  DemoFocusTarget,
  DemoPlaybackState,
  DemoStepId,
  resolveDemoBeat,
  resolveDemoStepIndex,
} from './data/demoSequence';

interface ToastState {
  message: string;
  actionLabel?: string;
  onAction?: () => void;
}

const INITIAL_WORKER_POS: Coordinates = { x: 450, y: 265 };

const INITIAL_MESSAGES: ChatMessage[] = [
  {
    id: 'welcome-msg',
    role: 'assistant',
    text: `**Field assistant ready**\n\nQueries run against your local aid camp database, danger-weighted map routes, and cached CPR and trauma protocols via Firebase AI Logic (Gemini Nano 4 on-device, with Cloud Gemini fallback when online).\n\nAsk for the closest safe aid camp, CPR or tourniquet steps, attach a ward or injury photo, or use voice input.`,
    timestamp: new Date().toISOString(),
    sourcesCited: ['Local aid camp DB', 'Offline protocols'],
  },
];

function isChromeExtensionPanel(): boolean {
  if (typeof window === 'undefined') return false;
  return (
    window.location.protocol === 'chrome-extension:' ||
    new URLSearchParams(window.location.search).get('mode') === 'extension'
  );
}

function getInitialTab(): ActiveTab {
  if (typeof window === 'undefined') return 'map';
  const param = new URLSearchParams(window.location.search).get('tab');
  if (param === 'map' || param === 'field' || param === 'mesh' || param === 'cloud') {
    return param;
  }
  return 'map';
}

function formatBroadcastText(title: string, message: string): string {
  const cleanTitle = title.trim();
  const cleanMessage = message.trim();
  if (cleanTitle && cleanTitle !== 'Base Camp Broadcast' && cleanTitle !== cleanMessage) {
    return `${cleanTitle}: ${cleanMessage}`;
  }
  return cleanMessage || cleanTitle;
}

export interface DemoConflictCommitSchedule {
  inspectDelayMs: number;
  pressDurationMs: number;
  commitAtElapsedMs: number;
}

/**
 * Computes the Step 3 (`web_firebase_conflict_diff`) inspect -> simulated button press -> commit
 * schedule once `lastResolution` has actually rendered, adapting gracefully if Cloud Gemini took
 * longer than expected so the commit always finishes cleanly before Step 4 starts at `stepEndMs`.
 */
export function computeDemoConflictCommitSchedule(params: {
  elapsedMs: number;
  stepEndMs: number;
  preferredInspectMs?: number;
  preferredPressMs?: number;
  minPostCommitBufferMs?: number;
}): DemoConflictCommitSchedule {
  const preferredInspect = params.preferredInspectMs ?? 2700;
  const preferredPress = params.preferredPressMs ?? 700;
  const postBuffer = params.minPostCommitBufferMs ?? 1500;
  const remainingMs = Math.max(0, params.stepEndMs - params.elapsedMs);

  if (remainingMs >= preferredInspect + preferredPress + postBuffer) {
    return {
      inspectDelayMs: preferredInspect,
      pressDurationMs: preferredPress,
      commitAtElapsedMs: params.elapsedMs + preferredInspect + preferredPress,
    };
  }

  if (remainingMs <= 300) {
    const quickPress = Math.min(200, remainingMs);
    return {
      inspectDelayMs: 0,
      pressDurationMs: quickPress,
      commitAtElapsedMs: params.elapsedMs + quickPress,
    };
  }

  const reservedAfterCommit = Math.min(postBuffer, Math.floor(remainingMs * 0.35));
  const budgetForInspectAndPress = Math.max(0, remainingMs - reservedAfterCommit);
  const pressDurationMs = Math.min(
    preferredPress,
    Math.max(250, Math.floor(budgetForInspectAndPress * 0.4))
  );
  const inspectDelayMs = Math.max(
    0,
    Math.min(preferredInspect, budgetForInspectAndPress - pressDurationMs)
  );
  return {
    inspectDelayMs,
    pressDurationMs,
    commitAtElapsedMs: params.elapsedMs + inspectDelayMs + pressDurationMs,
  };
}

/**
 * Pure state transition for committing a reconciled conflict resolution:
 * updates affected camps, resolves all queued field reports, records audit logs and critical alerts,
 * and clears `lastResolution` to `null` so the diff card and commit button vanish cleanly from view.
 */
export function applyConflictResolutionCommit(params: {
  resolution: ConflictResolutionResult;
  camps: AidCamp[];
  reports: FieldReport[];
  alerts: EmergencyAlert[];
  uncertaintyLogs: UncertaintyLogEntry[];
  cctvReadings: CctvBedAnalysisResult[];
  cloudReportIds?: ReadonlySet<string>;
  nowIso?: string;
}): {
  nextCamps: AidCamp[];
  nextReports: FieldReport[];
  newAlerts: EmergencyAlert[];
  nextAlerts: EmergencyAlert[];
  nextUncertaintyLogs: UncertaintyLogEntry[];
  nextLastResolution: null;
  reconciledCampIds: Set<string>;
  cloudReportsToMarkResolved: FieldReport[];
} {
  const now = params.nowIso ?? new Date().toISOString();
  const reconciledList = Array.isArray(params.resolution.reconciledCamps)
    ? params.resolution.reconciledCamps
    : [];
  const updateMap = new Map(reconciledList.map((u) => [u.campId, u]));
  const reconciledCampIds = new Set(reconciledList.map((u) => u.campId));

  const nextCamps: AidCamp[] = params.camps.map((c) => {
    const u = updateMap.get(c.id);
    if (!u) return c;
    return {
      ...c,
      availableBeds: u.resolvedBeds,
      safetyLevel: u.resolvedSafety,
      dangerLevel: Math.max(1, 11 - u.resolvedSafety),
      status: u.resolvedStatus,
      uncertaintyScore: u.uncertaintyPct,
      uncertaintyNotes: u.uncertaintyReason,
      lastUpdated: now,
      lastUpdatedBy: 'Cloud Gemini Reconciliation',
      version: c.version + 2,
      history: [
        ...c.history,
        {
          timestamp: now,
          availableBeds: u.resolvedBeds,
          safetyLevel: u.resolvedSafety,
          status: u.resolvedStatus,
          note: `Cloud conflict resolution (${u.confidenceLabel} confidence)`,
        },
      ],
    };
  });

  const stamp = Date.now();
  const newAlerts: EmergencyAlert[] = reconciledList
    .filter((u) => u.triggerEmergencyAlert)
    .map((u) => ({
      id: `alert-res-${u.campId}-${stamp}`,
      severity: 'CRITICAL' as const,
      title: `Cloud alert: ${u.campName} (${u.resolvedStatus.toLowerCase()})`,
      message: `${u.conflictSummary} Safety ${u.resolvedSafety}/10 (${u.uncertaintyPct}% uncertainty).`,
      campId: u.campId,
      timestamp: now,
      source: 'Cloud Gemini Reconciliation',
      acknowledged: false,
      propagatedViaMesh: true,
    }));

  const nextUncertaintyLogs: UncertaintyLogEntry[] = [
    ...reconciledList.map((u) => ({
      id: `unc-res-${u.campId}-${stamp}`,
      timestamp: now,
      campId: u.campId,
      campName: u.campName,
      uncertaintyPct: u.uncertaintyPct,
      reason: u.uncertaintyReason,
      sourcesInvolved: [
        'Cloud Gemini',
        'Field Reports',
        ...(params.cctvReadings.some((r) => r.campId === u.campId) ? ['CCTV Sensor'] : []),
      ],
      status: u.uncertaintyPct <= 35 ? ('RESOLVED' as const) : ('OPEN' as const),
      resolutionNote: u.conflictSummary,
    })),
    ...params.uncertaintyLogs.map((entry) =>
      entry.campId && reconciledCampIds.has(entry.campId) && entry.status === 'OPEN'
        ? {
            ...entry,
            status: 'RESOLVED' as const,
            resolutionNote: 'Superseded by Cloud Gemini reconciliation commit.',
          }
        : entry
    ),
  ];

  const cloudReportsToMarkResolved: FieldReport[] = params.reports
    .filter(
      (r) =>
        !r.resolved &&
        (r.syncedToCloud || Boolean(params.cloudReportIds?.has(r.id)))
    )
    .map((r) => ({ ...r, syncedToCloud: true, resolved: true }));

  const nextReports: FieldReport[] = params.reports.map((r) => ({
    ...r,
    syncedToCloud: true,
    resolved: true,
  }));

  return {
    nextCamps,
    nextReports,
    newAlerts,
    nextAlerts: newAlerts.length > 0 ? [...newAlerts, ...params.alerts] : params.alerts,
    nextUncertaintyLogs,
    nextLastResolution: null,
    reconciledCampIds,
    cloudReportsToMarkResolved,
  };
}

export function App() {
  const isExtensionMode = useMemo(() => isChromeExtensionPanel(), []);
  const cached = useMemo(() => loadLocalDatabase(), []);

  const [activeTab, setActiveTab] = useState<ActiveTab>(getInitialTab);
  const initialNavOnline = typeof navigator === 'undefined' ? true : navigator.onLine;
  const [offlineState, setOfflineState] = useState<OfflineModeState>(() => ({
    offlineMode: !initialNavOnline,
    manualOffline: false,
    autoOfflineReason: initialNavOnline ? null : 'Wi-Fi / network is disconnected',
  }));
  const [networkSnapshot, setNetworkSnapshot] = useState<WebNetworkSnapshot>(() => ({
    navigatorOnline: initialNavOnline,
    hasUsableSignal: initialNavOnline,
    signalQuality: initialNavOnline ? 'GOOD' : 'NONE',
    signalDetail: initialNavOnline ? null : 'Wi-Fi / network is disconnected',
    latencyMs: null,
    checkedAt: Date.now(),
  }));
  const [unstableSignalWarning, setUnstableSignalWarning] = useState<string | null>(null);
  const operatingMode: OperatingMode = offlineState.offlineMode
    ? 'FIELD_OFFLINE'
    : 'BASE_CAMP_ONLINE';
  const setOperatingMode = useCallback((mode: OperatingMode) => {
    setOfflineState((prev) =>
      mode === 'FIELD_OFFLINE'
        ? WebNetworkOfflinePolicy.onSwitchToOffline(prev)
        : WebNetworkOfflinePolicy.onConfirmOnline(prev)
    );
  }, []);

  const [camps, setCamps] = useState<AidCamp[]>(cached.camps ?? INITIAL_AID_CAMPS);
  const [hazards, setHazards] = useState<HazardZone[]>(cached.hazards ?? INITIAL_HAZARD_ZONES);
  const [reports, setReports] = useState<FieldReport[]>(cached.reports ?? INITIAL_FIELD_REPORTS);
  const [alerts, setAlerts] = useState<EmergencyAlert[]>(cached.alerts ?? INITIAL_ALERTS);
  const [uncertaintyLogs, setUncertaintyLogs] = useState<UncertaintyLogEntry[]>(
    cached.uncertaintyLogs ?? INITIAL_UNCERTAINTY_LOGS
  );
  const [snapshot, setSnapshot] = useState<FieldPackSnapshot | null>(cached.snapshot ?? null);

  const [workerPos, setWorkerPos] = useState<Coordinates>(INITIAL_WORKER_POS);
  const [dangerWeight, setDangerWeight] = useState<number>(0.45);
  const [defaultReportCampId, setDefaultReportCampId] = useState<string>('camp-east');

  const [messages, setMessages] = useState<ChatMessage[]>(INITIAL_MESSAGES);
  const [cctvReadings, setCctvReadings] = useState<CctvBedAnalysisResult[]>([]);
  const [lastResolution, setLastResolution] = useState<ConflictResolutionResult | null>(null);
  const [lastForecast, setLastForecast] = useState<ShortageForecastResult | null>(null);
  const [resolvingConflicts, setResolvingConflicts] = useState(false);
  const [committingResolution, setCommittingResolution] = useState(false);
  const [demoPressingCommit, setDemoPressingCommit] = useState(false);

  const [peers, setPeers] = useState<MeshPeer[]>(INITIAL_MESH_PEERS);
  const [syncEvents, setSyncEvents] = useState<MeshSyncEvent[]>([]);
  const [meshMessages, setMeshMessages] = useState<MeshChatMessage[]>([]);
  const [telemetry, setTelemetry] = useState<InferenceTelemetryEntry[]>([]);

  const [firebaseState, setFirebaseState] = useState<FirebaseRuntimeState>(getFirebaseRuntime());
  const [nanoStatus, setNanoStatus] = useState<OnDeviceCapabilityStatus>({
    chromePromptApiDetected: false,
    availability: 'unsupported',
    detail: 'Checking Chrome Gemini Nano 4 status...',
  });

  const [downloadingPack, setDownloadingPack] = useState(false);
  const [nanoDownloadProgress, setNanoDownloadProgress] = useState<number | null>(null);
  const [diagnosticsOpen, setDiagnosticsOpen] = useState(false);
  const [demoGuideOpen, setDemoGuideOpen] = useState(false);
  const [demoRunning, setDemoRunning] = useState(false);
  const [demoElapsedMs, setDemoElapsedMs] = useState(0);
  const [demoStepIndex, setDemoStepIndex] = useState(0);
  const [demoBeat, setDemoBeat] = useState<DemoBeat>('action');
  const [demoFocusTarget, setDemoFocusTarget] = useState<DemoFocusTarget | null>(null);
  const [demoMinimizeBroadcasts, setDemoMinimizeBroadcasts] = useState<boolean | undefined>(undefined);
  const [extensionDemoDirective, setExtensionDemoDirective] =
    useState<ExtensionDemoDirective | null>(null);
  const demoStartedAtRef = useRef<number>(0);
  const demoLastExecutedBeatKeyRef = useRef<number>(-1);
  const demoDirectiveSeqRef = useRef<number>(0);
  const demoInspectTimerRef = useRef<number | null>(null);
  const demoCommitTimerRef = useRef<number | null>(null);
  const demoStep3CommitArmedRef = useRef<boolean>(false);
  const demoStep3CommitScheduledRef = useRef<boolean>(false);
  const committingResolutionRef = useRef<boolean>(false);
  const resolutionEpochRef = useRef<number>(0);
  const resetEpochRef = useRef<number>(0);
  const [toast, setToast] = useState<ToastState | null>(null);
  const toastTimerRef = useRef<number | null>(null);

  useEffect(() => {
    return () => {
      if (toastTimerRef.current) {
        window.clearTimeout(toastTimerRef.current);
      }
    };
  }, []);

  const transceiverRef = useRef<LocalMeshTransceiver | null>(null);
  const [deviceCallsign, setDeviceCallsign] = useState<string>('ALPHA-01');
  const bleBridgeRef = useRef<BleMeshBridge | null>(null);
  const bleCallsign = useMemo(
    () => generateBleCallsign(isExtensionMode ? 'EXT' : 'WEB'),
    [isExtensionMode]
  );
  const [bleState, setBleState] = useState<BleBridgeSnapshot>(() => ({
    supported: isWebBluetoothSupported(),
    connecting: false,
    peers: [],
    lastError: null,
    lastEvent: null,
    nativeBridgeConnected: false,
    nativeRadioState: 'disconnected',
    isScanning: false,
    isAdvertising: false,
    reconnectingCount: 0,
  }));

  const networkMonitorRef = useRef<WebNetworkMonitor | null>(null);
  const offlineStateRef = useRef(offlineState);
  const networkSnapshotRef = useRef(networkSnapshot);
  const dirtyOfflineCampIdsRef = useRef<Set<string>>(new Set());

  const campsRef = useRef(camps);
  const alertsRef = useRef(alerts);
  const reportsRef = useRef(reports);
  const uncertaintyLogsRef = useRef(uncertaintyLogs);
  const cctvReadingsRef = useRef(cctvReadings);
  const lastResolutionRef = useRef(lastResolution);
  const operatingModeRef = useRef(operatingMode);
  const demoRunningRef = useRef(demoRunning);
  const lastBleFingerprintByCampRef = useRef<Map<string, string>>(
    new Map(camps.map((c) => [c.id, campBleFingerprint(c)]))
  );
  const firestoreHydratedRef = useRef<boolean>(false);
  const knownCloudAlertIdsRef = useRef<Set<string>>(new Set());
  const cloudReportIdsRef = useRef<Set<string>>(new Set());
  const locallyResolvedReportIdsRef = useRef<Set<string>>(new Set());

  offlineStateRef.current = offlineState;
  networkSnapshotRef.current = networkSnapshot;
  campsRef.current = camps;
  alertsRef.current = alerts;
  reportsRef.current = reports;
  uncertaintyLogsRef.current = uncertaintyLogs;
  cctvReadingsRef.current = cctvReadings;
  lastResolutionRef.current = lastResolution;
  operatingModeRef.current = operatingMode;
  demoRunningRef.current = demoRunning;

  const clearDemoCommitTimers = useCallback(() => {
    if (demoInspectTimerRef.current !== null) {
      window.clearTimeout(demoInspectTimerRef.current);
      demoInspectTimerRef.current = null;
    }
    if (demoCommitTimerRef.current !== null) {
      window.clearTimeout(demoCommitTimerRef.current);
      demoCommitTimerRef.current = null;
    }
    demoStep3CommitScheduledRef.current = false;
    setDemoPressingCommit(false);
  }, []);

  useEffect(() => {
    return () => {
      clearDemoCommitTimers();
    };
  }, [clearDemoCommitTimers]);

  const broadcastCampOverBle = useCallback(
    (camp: AidCamp, opts?: { undoOverride?: boolean }) => {
      lastBleFingerprintByCampRef.current.set(camp.id, campBleFingerprint(camp));
      void bleBridgeRef.current?.broadcastCamp(camp, opts);
    },
    []
  );

  const showToast = useCallback(
    (
      message: string,
      opts?: { actionLabel?: string; onAction?: () => void; durationMs?: number }
    ) => {
      if (toastTimerRef.current) {
        window.clearTimeout(toastTimerRef.current);
      }
      setToast({ message, actionLabel: opts?.actionLabel, onAction: opts?.onAction });
      toastTimerRef.current = window.setTimeout(() => {
        setToast((curr) => (curr?.message === message ? null : curr));
      }, opts?.durationMs ?? 4200);
    },
    []
  );

  // Keyboard shortcuts: 1-4 switch workspace tabs when not typing in an input
  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.metaKey || e.ctrlKey || e.altKey) return;
      const target = e.target as HTMLElement | null;
      if (
        target &&
        (target.tagName === 'INPUT' ||
          target.tagName === 'TEXTAREA' ||
          target.tagName === 'SELECT' ||
          target.isContentEditable)
      ) {
        return;
      }
      if (e.key === '1') setActiveTab('map');
      else if (e.key === '2') setActiveTab('field');
      else if (e.key === '3') setActiveTab('mesh');
      else if (e.key === '4') setActiveTab('cloud');
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, []);

  const recordTelemetry = useCallback((entry: Omit<InferenceTelemetryEntry, 'id' | 'timestamp'>) => {
    setTelemetry((prev) => [
      {
        ...entry,
        id: `tel-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
        timestamp: new Date().toISOString(),
      },
      ...prev.slice(0, 49),
    ]);
  }, []);

  const bootstrapFirebase = useCallback(async () => {
    const state = await initFirebaseServices((updatedRemote) => {
      setFirebaseState((prev) => ({ ...prev, remoteParams: updatedRemote }));
      setDangerWeight(updatedRemote.dangerWeight);
    });
    setFirebaseState(state);
    setDangerWeight(state.remoteParams.dangerWeight);

    if (state.configured) {
      const cloudCamps = await pullCampsFromFirestore();
      if (cloudCamps && cloudCamps.length > 0) {
        setCamps((prev) => mergeCloudCampsIntoLocal(prev, cloudCamps));
      }
    }
  }, []);

  // Real-time Firestore listeners (active strictly in BASE_CAMP_ONLINE; detached in FIELD_OFFLINE).
  // Every collection merges updates, additions, AND deletions so all devices always show the latest state.
  // Reconnecting Online also flushes any newer offline/BLE camp edits and queued field reports up to Firestore.
  useEffect(() => {
    if (!firebaseState.configured || operatingMode !== 'BASE_CAMP_ONLINE') return;
    firestoreHydratedRef.current = false;

    // Push any local/BLE camp changes and offline field reports recorded while Offline
    if (dirtyOfflineCampIdsRef.current.size > 0) {
      const dirtyIds = new Set(dirtyOfflineCampIdsRef.current);
      const campsToPush = campsRef.current.filter((c) => dirtyIds.has(c.id));
      void Promise.all(campsToPush.map((c) => pushCampToFirestore(c))).then(() => {
        for (const id of dirtyIds) {
          dirtyOfflineCampIdsRef.current.delete(id);
        }
      });
    }
    const unsyncedLocalReports = reportsRef.current.filter((r) => !r.syncedToCloud && !r.resolved);
    if (unsyncedLocalReports.length > 0) {
      void Promise.all(unsyncedLocalReports.map((r) => saveFieldReportToFirestore(r))).then(
        (results) => {
          const syncedIds = new Set(
            unsyncedLocalReports.filter((_, i) => results[i]).map((r) => r.id)
          );
          if (syncedIds.size > 0) {
            setReports((prev) =>
              prev.map((r) => (syncedIds.has(r.id) ? { ...r, syncedToCloud: true } : r))
            );
          }
        }
      );
    }

    const seenAlertIds = new Set<string>();
    const seenReportIds = new Set<string>();
    const seenHazardIds = new Set<string>();
    const unsubCamps = subscribeToFirestoreCamps((docs) => {
      const prevCamps = campsRef.current;
      const nextCamps = mergeCloudCampsIntoLocal(prevCamps, docs, {
        dirtyLocalCampIds: dirtyOfflineCampIdsRef.current,
      });
      setCamps(nextCamps);

      const hydrated = firestoreHydratedRef.current;
      firestoreHydratedRef.current = true;

      for (const nextCamp of nextCamps) {
        const fp = campBleFingerprint(nextCamp);
        const lastFp = lastBleFingerprintByCampRef.current.get(nextCamp.id);
        if (fp === lastFp) continue;
        lastBleFingerprintByCampRef.current.set(nextCamp.id, fp);

        if (!hydrated) continue;
        const prevCamp = prevCamps.find((c) => c.id === nextCamp.id);
        if (
          prevCamp &&
          (nextCamp.version > prevCamp.version ||
            nextCamp.status !== prevCamp.status ||
            nextCamp.availableBeds !== prevCamp.availableBeds ||
            nextCamp.safetyLevel !== prevCamp.safetyLevel)
        ) {
          const isUndoRestore =
            prevCamp.status === 'DESTROYED' && nextCamp.status !== 'DESTROYED';
          void bleBridgeRef.current?.broadcastCamp(nextCamp, { undoOverride: isUndoRestore });
        }
      }
    });
    let alertsHydrated = false;
    const unsubAlerts = subscribeToFirestoreAlerts((cloudAlerts) => {
      setAlerts((prev) =>
        mergeById(prev, cloudAlerts, seenAlertIds, 'start').sort((a, b) =>
          b.timestamp.localeCompare(a.timestamp)
        )
      );
      if (!alertsHydrated) {
        for (const a of cloudAlerts) knownCloudAlertIdsRef.current.add(a.id);
        alertsHydrated = true;
        return;
      }
      const brandNew = cloudAlerts.filter((a) => !knownCloudAlertIdsRef.current.has(a.id));
      for (const a of brandNew) {
        knownCloudAlertIdsRef.current.add(a.id);
        const bleMsgId = bleBroadcastMsgId(a.id);
        const compactText = formatBroadcastText(a.title, a.message);
        const entry: MeshChatMessage = {
          id: a.id,
          sender: a.source || 'BASE-HQ',
          text: compactText,
          severity: a.severity,
          isBroadcast: true,
          hops: 2,
          timestamp: a.timestamp,
          channel: 'BASE_CAMP_CLOUD',
          isSelf: false,
        };
        setMeshMessages((prev) =>
          prev.some((m) => m.id === entry.id || m.id === bleMsgId)
            ? prev
            : [entry, ...prev.slice(0, 59)]
        );
        if (!bleBridgeRef.current?.hasSeenMsgId(bleMsgId)) {
          void bleBridgeRef.current?.broadcastTextMessage(compactText, {
            severity: a.severity,
            isBroadcast: true,
            senderOverride: 'BASE-HQ',
            msgId: bleMsgId,
            hopsRemaining: 2,
          });
        }
      }
    });
    const unsubReports = subscribeToFirestoreReports((cloudReports) => {
      cloudReportIdsRef.current = new Set(cloudReports.map((r) => r.id));
      const normalizedCloud = cloudReports.map((r) =>
        locallyResolvedReportIdsRef.current.has(r.id) ? { ...r, resolved: true } : r
      );
      setReports((prev) =>
        mergeById(prev, normalizedCloud, seenReportIds, 'start').sort((a, b) =>
          b.timestamp.localeCompare(a.timestamp)
        )
      );
    });
    const unsubHazards = subscribeToFirestoreHazards((cloudHazards) => {
      setHazards((prev) => mergeById(prev, cloudHazards, seenHazardIds, 'end'));
    });
    return () => {
      unsubCamps();
      unsubAlerts();
      unsubReports();
      unsubHazards();
    };
  }, [firebaseState.configured, operatingMode]);

  // Always-on Web Bluetooth BLE Mesh bridge (runs both Online AND Offline alongside BroadcastChannel + Firestore).
  useEffect(() => {
    const bridge = new BleMeshBridge({
      callsign: bleCallsign,
      onPeerReady: (peer) => {
        // Immediately push current camp states to newly attached BLE peers so offline devices converge fast.
        for (const camp of campsRef.current) {
          void bleBridgeRef.current?.broadcastCamp(camp);
        }
        if (peer.transport === 'native_ble') {
          showToast(`Auto-connected BLE peer ${peer.callsign} via device Bluetooth`);
        }
      },
      onStateChange: (snap) => {
        setBleState(snap);
        setPeers((prev) => {
          const nonBle = prev.filter((p) => !p.isBlePeer);
          const liveBlePeers: MeshPeer[] = snap.peers.map((bp, idx) => ({
            id: `ble-${bp.id}`,
            callsign: bp.callsign,
            role: bp.transport === 'native_ble' ? 'CoreBluetooth peer' : 'BLE phone peer',
            coords: { x: 420 + (idx % 3) * 75, y: 190 + Math.floor(idx / 3) * 85 },
            lastSyncTime: bp.lastPacketAt ?? bp.connectedAt,
            dbVersion: Math.max(...campsRef.current.map((c) => c.version), 14),
            signalStrength: 94,
            batteryPct: 88,
            isBlePeer: true,
            pendingUpdates: 0,
          }));
          return [...liveBlePeers, ...nonBle];
        });
      },
      onTextPacket: (packet: BleMeshTextPacket, peer) => {
        const severity = bleCodeToSeverity(packet.sev);
        const timestampIso = new Date(packet.t).toISOString();
        const chatMsg: MeshChatMessage = {
          id: packet.m,
          sender: packet.s,
          text: packet.txt,
          severity,
          isBroadcast: packet.bc === 1,
          hops: packet.h,
          timestamp: timestampIso,
          channel: 'BLE_MESH',
          isSelf: false,
        };
        setMeshMessages((prev) =>
          prev.some(
            (m) =>
              m.id === chatMsg.id ||
              (packet.bc === 1 && m.isBroadcast && bleBroadcastMsgId(m.id) === packet.m)
          )
            ? prev
            : [chatMsg, ...prev.slice(0, 59)]
        );
        let bcAlert: EmergencyAlert | undefined;
        if (packet.bc === 1) {
          bcAlert = {
            id: `alert-ble-bc-${packet.m}`,
            severity,
            title: 'Base Camp Broadcast (BLE relay)',
            message: packet.txt,
            timestamp: timestampIso,
            source: `BLE Mesh (${packet.s})`,
            acknowledged: false,
            propagatedViaMesh: true,
          };
          setAlerts((prev) =>
            prev.some((a) => a.id === bcAlert!.id || bleBroadcastMsgId(a.id) === packet.m)
              ? prev
              : [bcAlert!, ...prev]
          );
        }
        if (packet.h > 0) {
          void bleBridgeRef.current?.relayTextPacket({ ...packet, h: packet.h - 1 }, peer.id);
        }
        transceiverRef.current?.broadcast({
          type: 'MESH_TEXT_MESSAGE',
          cycleSec: 4,
          meshMessage: chatMsg,
          alerts: bcAlert ? [bcAlert] : undefined,
          viaBle: true,
        });
        showToast(
          packet.bc === 1
            ? `Base Camp Broadcast (BLE): ${packet.txt}`
            : `Mesh msg from ${packet.s}: ${packet.txt}`
        );
      },
      onPacket: (packet: BleMeshPacket, peer) => {
        const mergeRes = applyBleCampUpdate(campsRef.current, packet);
        if (!mergeRes.accepted || !mergeRes.updatedCamp) return;

        // Multi-hop relay only accepted packets (`h - 1`, same `m`) to other BLE peers, excluding sender.
        if (mergeRes.relayPacket) {
          void bleBridgeRef.current?.relayPacket(mergeRes.relayPacket, peer.id);
        }

        const updated = mergeRes.updatedCamp;
        // Record fingerprint before updating state/Firestore so the cloud snapshot echo does not bounce back to BLE.
        lastBleFingerprintByCampRef.current.set(updated.id, campBleFingerprint(updated));
        setCamps(mergeRes.camps);

        let bleAlert: EmergencyAlert | undefined;
        if (mergeRes.newlyDestroyed) {
          bleAlert = {
            id: `alert-ble-${updated.id}-${packet.m}`,
            severity: 'CRITICAL',
            title: `Camp destroyed: ${updated.name} (${updated.code})`,
            message: `Received over BLE mesh from ${packet.s}. Routes diverted to remaining active camps.`,
            campId: updated.id,
            timestamp: updated.lastUpdated,
            source: `BLE Mesh (${packet.s})`,
            acknowledged: false,
            propagatedViaMesh: true,
          };
          setAlerts((prev) =>
            prev.some((a) => a.id === bleAlert!.id) ? prev : [bleAlert!, ...prev]
          );
        }

        // Rebroadcast to same-device tabs over BroadcastChannel (viaBle prevents cross-tab BLE echo).
        transceiverRef.current?.broadcast({
          type: 'MESH_GOSSIP_SYNC',
          cycleSec: mergeRes.newlyDestroyed ? 4 : 15,
          camps: packet.u === 1 ? undefined : mergeRes.camps,
          restoredCamp: packet.u === 1 ? updated : undefined,
          alerts: bleAlert ? [bleAlert] : undefined,
          viaBle: true,
        });

        // Bridge accepted BLE updates to Firestore when online, or queue for upload when offline.
        if (operatingModeRef.current === 'BASE_CAMP_ONLINE') {
          void pushCampToFirestore(updated);
        } else {
          dirtyOfflineCampIdsRef.current.add(updated.id);
        }

        setSyncEvents((prev) => [
          {
            id: `ble-${Date.now()}-${packet.m.slice(0, 6)}`,
            timestamp: new Date().toISOString(),
            fromPeer: packet.s,
            toPeer: bleCallsign,
            cycleIntervalSec: mergeRes.newlyDestroyed ? 4 : 15,
            recordsExchanged: 1,
            summary: mergeRes.newlyDestroyed
              ? `BLE emergency relay: ${updated.name} marked destroyed by ${packet.s}.`
              : packet.u === 1
                ? `BLE undo restore: ${updated.name} set to ${updated.status} (${updated.availableBeds} beds) by ${packet.s}.`
                : `BLE mesh sync: ${updated.name} updated to ${updated.availableBeds} beds (${updated.status}, v${updated.version}).`,
            channel: 'BLE_MESH',
          },
          ...prev.slice(0, 29),
        ]);

        showToast(
          `BLE mesh synced ${updated.name} (${
            updated.status === 'DESTROYED' ? 'DESTROYED' : `${updated.availableBeds} beds`
          }) from ${packet.s}`
        );
      },
    });

    bleBridgeRef.current = bridge;
    setBleState(bridge.getSnapshot());

    return () => {
      bridge.close();
      bleBridgeRef.current = null;
    };
  }, [bleCallsign, showToast]);

  const handleConnectBlePeer = useCallback(
    async (opts?: BleConnectOptions) => {
      const res = await bleBridgeRef.current?.connectPeer(opts);
      if (!res || res.cancelled) return;
      if (res.ok && res.peer) {
        showToast(`Paired BLE phone peer ${res.peer.name} (online and offline sync active)`);
      } else if (res.error) {
        showToast(res.error);
      }
    },
    [showToast]
  );

  const handleDisconnectBlePeer = useCallback(
    (peerId: string) => {
      bleBridgeRef.current?.disconnectPeer(peerId);
      showToast('Disconnected BLE mesh peer');
    },
    [showToast]
  );

  const handleSendNearbyMeshMessage = useCallback(
    (text: string, severity: 'INFO' | 'CRITICAL') => {
      const cleaned = text.trim().slice(0, 96);
      if (!cleaned) return;
      const msgId = generateBleMsgId();
      const nowIso = new Date().toISOString();
      const chatMsg: MeshChatMessage = {
        id: msgId,
        sender: deviceCallsign,
        text: cleaned,
        severity,
        isBroadcast: false,
        hops: 3,
        timestamp: nowIso,
        channel: bleState.peers.length > 0 ? 'BLE_MESH' : 'BROADCAST_CHANNEL',
        isSelf: true,
      };
      setMeshMessages((prev) => [chatMsg, ...prev.slice(0, 59)]);
      transceiverRef.current?.broadcast({
        type: 'MESH_TEXT_MESSAGE',
        cycleSec: severity === 'CRITICAL' ? 4 : 10,
        meshMessage: chatMsg,
      });
      void bleBridgeRef.current?.broadcastTextMessage(cleaned, {
        severity,
        isBroadcast: false,
        senderOverride: deviceCallsign,
        msgId,
        hopsRemaining: 3,
      });
      showToast(
        bleState.peers.length > 0
          ? `Sent nearby mesh message to ${bleState.peers.length} BLE peer(s) and local tabs`
          : 'Sent nearby mesh message to local mesh channel'
      );
    },
    [deviceCallsign, bleState.peers.length, showToast]
  );

  const handleClearMeshMessages = useCallback(() => {
    setMeshMessages([]);
    showToast('Mesh chat cleared on this device');
  }, [showToast]);

  const handleSendBaseCampBroadcast = useCallback(
    async (params: { title: string; message: string; severity: 'INFO' | 'WARNING' | 'CRITICAL' }) => {
      if (operatingModeRef.current !== 'BASE_CAMP_ONLINE') {
        throw new Error('Base Camp broadcasts require Online mode.');
      }
      const epoch = resetEpochRef.current;
      const nowIso = new Date().toISOString();
      const alertId = `bc-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 6)}`;
      const bleMsgId = bleBroadcastMsgId(alertId);
      const alert: EmergencyAlert = {
        id: alertId,
        severity: params.severity,
        title: params.title.trim() || 'Base Camp Broadcast',
        message: params.message.trim().slice(0, 180),
        timestamp: nowIso,
        source: `Base Camp Command (${deviceCallsign})`,
        acknowledged: false,
        propagatedViaMesh: true,
      };
      const compactText = formatBroadcastText(alert.title, alert.message);

      // Mark alertId before Firestore write so local latency-compensated onSnapshot does not echo or double-send over BLE.
      knownCloudAlertIdsRef.current.add(alertId);

      // Push live over Firestore emergencyAlerts to EVERY Android, iOS, and Web user with internet
      const cloudRes = await publishBroadcastToFirestore(alert);
      if (!cloudRes.ok) {
        knownCloudAlertIdsRef.current.delete(alertId);
        throw new Error(
          cloudRes.error ?? 'Could not deliver broadcast over Cloud Firestore. Check connection.'
        );
      }
      if (resetEpochRef.current !== epoch) return;

      setAlerts((prev) => (prev.some((a) => a.id === alert.id) ? prev : [alert, ...prev]));

      const feedEntry: MeshChatMessage = {
        id: alertId,
        sender: 'BASE-HQ',
        text: compactText,
        severity: alert.severity,
        isBroadcast: true,
        hops: 2,
        timestamp: nowIso,
        channel: 'BASE_CAMP_CLOUD',
        isSelf: true,
      };
      setMeshMessages((prev) =>
        prev.some((m) => m.id === alertId || m.id === bleMsgId)
          ? prev
          : [feedEntry, ...prev.slice(0, 59)]
      );

      // Also broadcast over local BroadcastChannel and any directly paired BLE handsets
      transceiverRef.current?.broadcast({
        type: 'MESH_TEXT_MESSAGE',
        cycleSec: 4,
        meshMessage: feedEntry,
        alerts: [alert],
      });
      void bleBridgeRef.current?.broadcastTextMessage(compactText, {
        severity: alert.severity,
        isBroadcast: true,
        senderOverride: 'BASE-HQ',
        msgId: bleMsgId,
        hopsRemaining: 2,
      });

      showToast(
        `Base Camp Broadcast sent live to all online devices (${alert.severity}): ${alert.title}`
      );
    },
    [deviceCallsign, showToast]
  );

  const dismissAlert = useCallback(
    (id: string) => {
      setAlerts((prev) => prev.map((a) => (a.id === id ? { ...a, acknowledged: true } : a)));
      if (operatingMode === 'BASE_CAMP_ONLINE') {
        void updateAlertInFirestore(id, { acknowledged: true });
      }
    },
    [operatingMode]
  );

  const refreshNano = useCallback(async () => {
    const st = await checkOnDeviceNanoStatus();
    setNanoStatus(st);
  }, []);

  useEffect(() => {
    bootstrapFirebase();
    refreshNano();
  }, [bootstrapFirebase, refreshNano]);

  useEffect(() => {
    const monitor = new WebNetworkMonitor((snap) => {
      setNetworkSnapshot(snap);
      const prev = offlineStateRef.current;
      const next = WebNetworkOfflinePolicy.onNetworkChanged(prev, snap);
      if (
        next.offlineMode !== prev.offlineMode ||
        next.autoOfflineReason !== prev.autoOfflineReason
      ) {
        setOfflineState(next);
        if (next.offlineMode && !prev.offlineMode) {
          showToast(
            `${next.autoOfflineReason ?? 'Network lost'}. Switched to Offline mode (on-device AI & BLE mesh active)`
          );
        } else if (!next.offlineMode && prev.offlineMode) {
          showToast('Internet signal restored. Switched back to Online & syncing with Firestore');
        }
      }
    });
    networkMonitorRef.current = monitor;
    monitor.start();
    return () => {
      monitor.stop();
      if (networkMonitorRef.current === monitor) {
        networkMonitorRef.current = null;
      }
    };
  }, [showToast]);

  const handleRequestOperatingMode = useCallback(
    (targetMode: OperatingMode) => {
      if (targetMode === 'FIELD_OFFLINE') {
        setUnstableSignalWarning(null);
        setOfflineState((prev) => WebNetworkOfflinePolicy.onSwitchToOffline(prev));
        showToast(
          bleState.peers.length > 0 || bleState.nativeBridgeConnected
            ? 'Switched to Offline mode: on-device AI & device BLE mesh active'
            : 'Switched to Offline mode: on-device AI active — pair a BLE phone for peer sync'
        );
        return;
      }

      const decision = WebNetworkOfflinePolicy.evaluateSwitchToOnline(
        offlineStateRef.current,
        networkSnapshotRef.current
      );
      if (decision.kind === 'blocked') {
        showToast(decision.reason);
        void networkMonitorRef.current?.checkSignalNow();
        return;
      }
      if (decision.kind === 'warn_unstable') {
        setUnstableSignalWarning(decision.detail);
        return;
      }
      setUnstableSignalWarning(null);
      setOfflineState(decision.nextState);
      showToast('Switched to Base camp online: Cloud Gemini and Firestore sync enabled');
    },
    [bleState.nativeBridgeConnected, bleState.peers.length, showToast]
  );

  const handleConfirmUnstableOnline = useCallback(() => {
    setUnstableSignalWarning(null);
    setOfflineState((prev) => WebNetworkOfflinePolicy.onConfirmOnline(prev));
    showToast('Switched to Online on unstable signal: monitoring connectivity');
  }, [showToast]);

  const handleRetrySignal = useCallback(async () => {
    showToast('Checking live internet signal...');
    const snap = await networkMonitorRef.current?.checkSignalNow();
    if (!snap) return;
    if (snap.hasUsableSignal) {
      showToast(
        snap.signalQuality === 'UNSTABLE'
          ? `Signal detected (${snap.signalDetail ?? 'weak/unstable'}) — click Base camp to reconnect`
          : `Live internet signal detected (${snap.latencyMs ?? '?'}ms)`
      );
    } else {
      showToast('Still no live internet signal. Staying in Offline mode with local AI & BLE mesh.');
    }
  }, [showToast]);

  useEffect(() => {
    persistLocalDatabase({ camps, hazards, reports, alerts, uncertaintyLogs });
  }, [camps, hazards, reports, alerts, uncertaintyLogs]);

  const adaptiveCycle = useMemo(() => {
    const hasCriticalEmergency =
      camps.some((c) => c.status === 'DESTROYED') ||
      alerts.some((a) => !a.acknowledged && a.severity === 'CRITICAL');
    const avgUncertaintyPct =
      camps.reduce((sum, c) => sum + c.uncertaintyScore, 0) / Math.max(1, camps.length);
    const unsyncedReportCount = reports.filter((r) => !r.resolved).length;
    const minPeerBatteryPct = Math.min(...peers.map((p) => p.batteryPct), 100);

    return computeAdaptiveMeshCycle({
      baseCycleSec: firebaseState.remoteParams.meshBaseCycleSec,
      hasCriticalEmergency,
      avgUncertaintyPct,
      unsyncedReportCount,
      minPeerBatteryPct,
    });
  }, [camps, alerts, reports, peers, firebaseState.remoteParams.meshBaseCycleSec]);

  const [secondsToNextCycle, setSecondsToNextCycle] = useState<number>(adaptiveCycle.cycleSec);

  useEffect(() => {
    const handlePacket = (packet: MeshPacket) => {
      if (packet.type === 'MESH_PING') {
        transceiverRef.current?.broadcast({
          type: 'MESH_PONG',
          cycleSec: adaptiveCycle.cycleSec,
          camps: campsRef.current,
          alerts: alertsRef.current,
        });
      }

      setPeers((prev) => {
        const exists = prev.some((p) => p.id === packet.senderId);
        const livePeer: MeshPeer = {
          id: packet.senderId,
          callsign: packet.senderCallsign,
          role: 'Live tab handset',
          coords: { x: 495, y: 295 },
          lastSyncTime: packet.timestamp,
          dbVersion: Math.max(...(packet.camps?.map((c) => c.version) ?? [14])),
          signalStrength: 98,
          batteryPct: 95,
          isLiveTab: true,
          pendingUpdates: packet.reports?.length ?? 0,
        };
        return exists
          ? prev.map((p) => (p.id === packet.senderId ? livePeer : p))
          : [livePeer, ...prev];
      });

      if (packet.type === 'MESH_TEXT_MESSAGE' && packet.meshMessage) {
        const incoming = packet.meshMessage;
        const relayMsgId =
          incoming.isBroadcast && incoming.channel === 'BASE_CAMP_CLOUD'
            ? bleBroadcastMsgId(incoming.id)
            : incoming.id.slice(0, 16);
        setMeshMessages((prev) =>
          prev.some(
            (m) =>
              m.id === incoming.id ||
              m.id === relayMsgId ||
              (incoming.isBroadcast && m.isBroadcast && bleBroadcastMsgId(m.id) === relayMsgId)
          )
            ? prev
            : [
                {
                  ...incoming,
                  isSelf: false,
                  channel: packet.viaBle
                    ? 'BLE_MESH'
                    : incoming.channel === 'BASE_CAMP_CLOUD'
                      ? 'BASE_CAMP_CLOUD'
                      : 'BROADCAST_CHANNEL',
                },
                ...prev.slice(0, 59),
              ]
        );
        if (packet.alerts && packet.alerts.length > 0) {
          for (const a of packet.alerts) {
            knownCloudAlertIdsRef.current.add(a.id);
          }
          setAlerts((prev) => {
            const existingIds = new Set(prev.map((a) => a.id));
            const existingBleIds = new Set(prev.map((a) => bleBroadcastMsgId(a.id)));
            const fresh = packet.alerts!.filter(
              (a) => !existingIds.has(a.id) && !existingBleIds.has(bleBroadcastMsgId(a.id))
            );
            return fresh.length > 0 ? [...fresh, ...prev] : prev;
          });
        }
        if (
          !packet.viaBle &&
          incoming.hops > 0 &&
          !bleBridgeRef.current?.hasSeenMsgId(relayMsgId)
        ) {
          void bleBridgeRef.current?.broadcastTextMessage(incoming.text, {
            severity: incoming.severity,
            isBroadcast: incoming.isBroadcast,
            senderOverride: incoming.sender,
            msgId: relayMsgId,
            hopsRemaining: Math.max(0, incoming.hops - 1),
          });
        }
        showToast(
          incoming.isBroadcast
            ? `Base Camp Broadcast: ${incoming.text}`
            : `Mesh msg from ${incoming.sender}: ${incoming.text}`
        );
        return;
      }

      if (packet.resetDemo && packet.camps && packet.camps.length > 0) {
        resetEpochRef.current += 1;
        resolutionEpochRef.current += 1;
        locallyResolvedReportIdsRef.current.clear();
        clearDemoCommitTimers();
        demoStep3CommitArmedRef.current = false;
        clearLocalDatabase();
        for (const c of packet.camps) {
          lastBleFingerprintByCampRef.current.set(c.id, campBleFingerprint(c));
          if (!packet.viaBle) {
            void bleBridgeRef.current?.broadcastCamp(c, { undoOverride: true });
          }
        }
        setCamps(packet.camps);
        setHazards(INITIAL_HAZARD_ZONES);
        setReports(INITIAL_FIELD_REPORTS);
        setAlerts(INITIAL_ALERTS);
        setUncertaintyLogs(INITIAL_UNCERTAINTY_LOGS);
        setWorkerPos(INITIAL_WORKER_POS);
        setSnapshot(null);
        setCctvReadings([]);
        setLastResolution(null);
        setLastForecast(null);
        setMessages(INITIAL_MESSAGES);
        setMeshMessages([]);
        showToast(`Demo reset synced from ${packet.senderCallsign}`);
        return;
      }

      if (packet.camps && packet.camps.length > 0) {
        const prevById = new Map(campsRef.current.map((c) => [c.id, c]));
        const { merged, updatedCount, newlyDestroyed } = mergeMeshCamps(
          campsRef.current,
          packet.camps
        );
        if (updatedCount > 0) {
          setCamps(merged);
          for (const camp of merged) {
            const before = prevById.get(camp.id);
            const fp = campBleFingerprint(camp);
            const changed =
              before &&
              (before.version !== camp.version ||
                before.status !== camp.status ||
                before.availableBeds !== camp.availableBeds ||
                before.safetyLevel !== camp.safetyLevel);
            if (changed) {
              lastBleFingerprintByCampRef.current.set(camp.id, fp);
              if (!packet.viaBle) {
                void bleBridgeRef.current?.broadcastCamp(camp);
              }
            }
          }
          setSyncEvents((prev) => [
            {
              id: `mesh-${Date.now()}`,
              timestamp: new Date().toISOString(),
              fromPeer: packet.senderCallsign,
              toPeer: transceiverRef.current?.callsign ?? 'THIS',
              cycleIntervalSec: packet.cycleSec,
              recordsExchanged: updatedCount,
              summary:
                newlyDestroyed.length > 0
                  ? `Critical mesh relay: received destroyed status for ${newlyDestroyed.map((c) => c.name).join(', ')}.`
                  : `Merged ${updatedCount} newer camp record(s) from live peer tab.`,
              channel: 'BROADCAST_CHANNEL',
            },
            ...prev.slice(0, 29),
          ]);
          showToast(
            `Local mesh synced ${updatedCount} camp update(s) from ${packet.senderCallsign}`
          );
        }
      }

      if (packet.alerts && packet.alerts.length > 0) {
        setAlerts((prev) => {
          const existingIds = new Set(prev.map((a) => a.id));
          const fresh = packet.alerts!.filter((a) => !existingIds.has(a.id));
          return fresh.length > 0 ? [...fresh, ...prev] : prev;
        });
      }

      if (packet.reports && packet.reports.length > 0) {
        setReports((prev) => {
          const existingIds = new Set(prev.map((r) => r.id));
          const fresh = packet.reports!.filter((r) => !existingIds.has(r.id));
          return fresh.length > 0 ? [...fresh, ...prev] : prev;
        });
      }

      if (packet.hazards && packet.hazards.length > 0) {
        setHazards((prev) => {
          const existingIds = new Set(prev.map((h) => h.id));
          const fresh = packet.hazards!.filter((h) => !existingIds.has(h.id));
          return fresh.length > 0 ? [...prev, ...fresh] : prev;
        });
      }

      if (packet.restoredCamp) {
        const restored = packet.restoredCamp;
        lastBleFingerprintByCampRef.current.set(restored.id, campBleFingerprint(restored));
        setCamps((prev) => prev.map((c) => (c.id === restored.id ? restored : c)));
        if (!packet.viaBle) {
          void bleBridgeRef.current?.broadcastCamp(restored, { undoOverride: true });
        }
      }
    };

    const transceiver = new LocalMeshTransceiver(handlePacket);
    transceiverRef.current = transceiver;
    setDeviceCallsign(transceiver.callsign);

    transceiver.broadcast({
      type: 'MESH_PING',
      cycleSec: 15,
      camps: campsRef.current,
      alerts: alertsRef.current,
    });

    return () => transceiver.close();
  }, [clearDemoCommitTimers, showToast]);

  const triggerMeshGossip = useCallback(
    (manual = false) => {
      transceiverRef.current?.broadcast({
        type: 'MESH_GOSSIP_SYNC',
        cycleSec: adaptiveCycle.cycleSec,
        camps: campsRef.current,
        alerts: alertsRef.current,
        reports: reportsRef.current.filter((r) => !r.resolved),
      });

      const maxVer = Math.max(...campsRef.current.map((c) => c.version), 1);
      setPeers((prev) =>
        prev.map((p) => ({
          ...p,
          lastSyncTime: new Date().toISOString(),
          dbVersion: Math.max(p.dbVersion, maxVer),
          pendingUpdates: 0,
        }))
      );

      setSyncEvents((prev) => [
        {
          id: `mesh-${Date.now()}-${Math.random().toString(36).slice(2, 5)}`,
          timestamp: new Date().toISOString(),
          fromPeer: deviceCallsign,
          toPeer: `${peers.length} nearby handsets`,
          cycleIntervalSec: adaptiveCycle.cycleSec,
          recordsExchanged: campsRef.current.length,
          summary: manual
            ? `Manual gossip broadcast (${campsRef.current.length} camps, ${alertsRef.current.filter((a) => !a.acknowledged).length} active alerts) over local mesh.`
            : `Scheduled ${adaptiveCycle.cycleSec}s (${adaptiveCycle.regime.toLowerCase().replace('_', ' ')}) peer heartbeat completed.`,
          channel: peers.some((p) => p.isLiveTab) ? 'BROADCAST_CHANNEL' : 'SIMULATED_MESH',
        },
        ...prev.slice(0, 29),
      ]);

      const hasBleTransport = bleState.peers.length > 0 || bleState.nativeBridgeConnected;
      if (bleBridgeRef.current && hasBleTransport) {
        if (manual) {
          for (const camp of campsRef.current) {
            broadcastCampOverBle(camp);
          }
        } else if (
          operatingModeRef.current === 'FIELD_OFFLINE' &&
          dirtyOfflineCampIdsRef.current.size > 0
        ) {
          for (const camp of campsRef.current) {
            if (dirtyOfflineCampIdsRef.current.has(camp.id)) {
              broadcastCampOverBle(camp);
            }
          }
        }
      }

      if (manual) {
        showToast(
          bleState.peers.length > 0
            ? `Mesh gossip sent to ${peers.length} peers (${bleState.peers.length} over BLE)`
            : bleState.nativeBridgeConnected
              ? `Mesh gossip cached on Mac BLE radio and sent to ${peers.length} local peers`
              : `Local mesh gossip sent to ${peers.length} peer handsets`
        );
      }
    },
    [
      adaptiveCycle.cycleSec,
      adaptiveCycle.regime,
      bleState.nativeBridgeConnected,
      bleState.peers.length,
      broadcastCampOverBle,
      deviceCallsign,
      peers,
      showToast,
    ]
  );

  useEffect(() => {
    setSecondsToNextCycle(adaptiveCycle.cycleSec);
    const id = setInterval(() => {
      setSecondsToNextCycle((sec) => {
        if (sec <= 1) {
          triggerMeshGossip(false);
          return adaptiveCycle.cycleSec;
        }
        return sec - 1;
      });
    }, 1000);
    return () => clearInterval(id);
  }, [adaptiveCycle.cycleSec, triggerMeshGossip]);

  const handleDownloadFieldPack = async () => {
    setDownloadingPack(true);
    setNanoDownloadProgress(0);
    try {
      const warmRes = await warmUpOnDeviceNanoModel((pct) => setNanoDownloadProgress(pct));
      await refreshNano();
      const snap = createFieldDepartureSnapshot(
        camps,
        hazards,
        INITIAL_PROTOCOLS,
        warmRes.ready
      );
      setSnapshot(snap);
      showToast(
        warmRes.ready
          ? `Field pack ${snap.checksum} ready. Gemini Nano 4 initialized for offline inference`
          : `Offline DB pack ${snap.checksum} cached (${warmRes.message})`
      );
    } finally {
      setDownloadingPack(false);
      setNanoDownloadProgress(null);
    }
  };

  const handleAdjustCampBeds = (campId: string, delta: number) => {
    const target = campsRef.current.find((c) => c.id === campId);
    if (!target || target.status === 'DESTROYED') return;
    const nextBeds = Math.max(0, Math.min(target.totalBeds, target.availableBeds + delta));
    if (nextBeds === target.availableBeds) return;

    const now = new Date().toISOString();
    const nextStatus =
      target.status === 'DAMAGED'
        ? 'DAMAGED'
        : nextBeds <= 4
          ? 'OVERCROWDED'
          : 'ACTIVE';
    const updatedCamp: AidCamp = {
      ...target,
      availableBeds: nextBeds,
      status: nextStatus,
      lastUpdated: now,
      lastUpdatedBy:
        operatingModeRef.current === 'FIELD_OFFLINE'
          ? `${deviceCallsign} (Offline BLE)`
          : `${deviceCallsign} (Base Camp)`,
      version: target.version + 1,
      history: [
        ...target.history,
        {
          timestamp: now,
          availableBeds: nextBeds,
          safetyLevel: target.safetyLevel,
          status: nextStatus,
          note: `Quick bed intake (${delta > 0 ? `+${delta}` : delta})`,
        },
      ],
    };

    const nextCamps = campsRef.current.map((c) => (c.id === campId ? updatedCamp : c));
    setCamps(nextCamps);
    broadcastCampOverBle(updatedCamp);
    transceiverRef.current?.broadcast({
      type: 'MESH_GOSSIP_SYNC',
      cycleSec: adaptiveCycle.cycleSec,
      camps: nextCamps,
    });

    if (operatingModeRef.current === 'BASE_CAMP_ONLINE') {
      void pushCampToFirestore(updatedCamp);
    } else {
      dirtyOfflineCampIdsRef.current.add(updatedCamp.id);
    }

    const bleActive = bleState.peers.length > 0 || bleState.nativeBridgeConnected;
    showToast(
      operatingModeRef.current === 'FIELD_OFFLINE'
        ? bleActive
          ? `${updatedCamp.code} beds -> ${nextBeds} (broadcast over device BLE)`
          : `${updatedCamp.code} beds -> ${nextBeds} (saved offline; pair BLE phone to relay)`
        : `${updatedCamp.code} beds -> ${nextBeds} (synced via Firestore & BLE)`
    );
  };

  const handleMarkCampDestroyed = (campId: string) => {
    const target = camps.find((c) => c.id === campId);
    if (!target) return;

    const priorCamps = camps;
    const now = new Date().toISOString();
    const alertId = `alert-destroyed-${Date.now()}`;
    const reportId = `rep-destroyed-${Date.now()}`;

    const updatedCamps: AidCamp[] = camps.map((c) =>
      c.id === campId
        ? {
            ...c,
            status: 'DESTROYED',
            availableBeds: 0,
            safetyLevel: 1,
            dangerLevel: 10,
            uncertaintyScore: 15,
            uncertaintyNotes: `Confirmed destroyed via field emergency broadcast (${deviceCallsign}). Routes diverted.`,
            lastUpdated: now,
            lastUpdatedBy: `${deviceCallsign} (Emergency Alert)`,
            version: c.version + 3,
            history: [
              ...c.history,
              {
                timestamp: now,
                availableBeds: 0,
                safetyLevel: 1,
                status: 'DESTROYED',
                note: 'Camp destroyed: emergency evacuation broadcast',
              },
            ],
          }
        : c
    );

    const emergencyAlert: EmergencyAlert = {
      id: alertId,
      severity: 'CRITICAL',
      title: `Camp destroyed: ${target.name} (${target.code})`,
      message: `Reported by ${deviceCallsign}. Cloud DB and mesh peers alerted; safest route diverted to remaining active camps.`,
      campId: target.id,
      timestamp: now,
      source:
        operatingMode === 'FIELD_OFFLINE' ? `Local Mesh (${deviceCallsign})` : 'Base Camp Cloud',
      acknowledged: false,
      propagatedViaMesh: true,
    };

    const destructionReport: FieldReport = {
      id: reportId,
      campId: target.id,
      campName: target.name,
      workerId: deviceCallsign,
      workerName: `${deviceCallsign} (Emergency)`,
      timestamp: now,
      reportedBeds: 0,
      reportedSafety: 1,
      reportedStatus: 'DESTROYED',
      notes: 'Camp inoperable. Immediate fleet-wide rerouting activated.',
      source: 'FIELD_WORKER',
      syncedToCloud: operatingMode === 'BASE_CAMP_ONLINE',
    };

    setCamps(updatedCamps);
    setAlerts((prev) => [emergencyAlert, ...prev]);
    setReports((prev) => [destructionReport, ...prev]);

    const destroyedCamp = updatedCamps.find((c) => c.id === campId);
    if (destroyedCamp) {
      broadcastCampOverBle(destroyedCamp);
    }

    transceiverRef.current?.broadcast({
      type: 'MESH_GOSSIP_SYNC',
      cycleSec: 4,
      camps: updatedCamps,
      alerts: [emergencyAlert],
      reports: [destructionReport],
    });

    if (operatingMode === 'BASE_CAMP_ONLINE') {
      syncStateToFirestore({
        camps: updatedCamps,
        alerts: [emergencyAlert, ...alerts],
        uncertaintyLogs,
      });
    } else {
      dirtyOfflineCampIdsRef.current.add(campId);
    }

    showToast(`Emergency alert sent: ${target.name} marked destroyed`, {
      durationMs: 10000,
      actionLabel: 'Undo',
      onAction: () => {
        const restoredCamp: AidCamp = {
          ...target,
          version: target.version + 4,
          lastUpdated: new Date().toISOString(),
          lastUpdatedBy: `${deviceCallsign} (Undo)`,
        };
        setCamps(priorCamps.map((c) => (c.id === target.id ? restoredCamp : c)));
        setAlerts((prev) => prev.filter((a) => a.id !== alertId));
        setReports((prev) => prev.filter((r) => r.id !== reportId));
        transceiverRef.current?.broadcast({
          type: 'MESH_GOSSIP_SYNC',
          cycleSec: adaptiveCycle.cycleSec,
          restoredCamp,
        });
        broadcastCampOverBle(restoredCamp, { undoOverride: true });
        if (operatingModeRef.current === 'BASE_CAMP_ONLINE') {
          void pushCampToFirestore(restoredCamp);
          void deleteAlertFromFirestore(alertId);
        } else {
          dirtyOfflineCampIdsRef.current.add(target.id);
        }
        showToast(`Restored ${target.name} to prior status`);
      },
    });
  };

  const handleAddHazardZone = (coords: Coordinates) => {
    const newHz: HazardZone = {
      id: `haz-custom-${Date.now()}`,
      name: `Field Hazard #${hazards.length + 1}`,
      type: 'AFTERSHOCK',
      coords,
      radius: 65,
      dangerLevel: 8,
      active: true,
      description: `Reported by ${deviceCallsign} at (${coords.x}, ${coords.y}). Safest route updated.`,
      reportedBy: deviceCallsign,
      timestamp: new Date().toISOString(),
    };
    setHazards((prev) => [...prev, newHz]);
    transceiverRef.current?.broadcast({
      type: 'MESH_GOSSIP_SYNC',
      cycleSec: adaptiveCycle.cycleSec,
      hazards: [newHz],
    });
    if (operatingMode === 'BASE_CAMP_ONLINE') {
      void saveHazardToFirestore(newHz);
    }
    showToast('Added danger 8/10 hazard zone and recalculated safest route');
  };

  const handleAskMapLocally = async (query: string) => {
    const res = await queryFieldAssistantStream({
      query,
      operatingMode,
      workerPos,
      camps,
      hazards,
      protocols: INITIAL_PROTOCOLS,
      dangerWeight,
    });
    recordTelemetry({
      taskType: 'MAP_QUERY',
      requestedMode: res.requestedMode,
      actualSource: res.inferenceSource,
      modelName: res.modelName,
      latencyMs: res.latencyMs,
      multimodal: false,
      fallbackReason: res.fallbackReason,
    });
    return res;
  };

  const handleSendFieldMessage = async (params: {
    query: string;
    imageDataUrl?: string;
    voiceUsed?: boolean;
    overrideMode?: InferenceMode;
  }) => {
    const epoch = resetEpochRef.current;
    const userMsg: ChatMessage = {
      id: `msg-u-${Date.now()}`,
      role: 'user',
      text: params.query,
      imageDataUrl: params.imageDataUrl,
      voiceUsed: params.voiceUsed,
      timestamp: new Date().toISOString(),
    };
    const assistantId = `msg-a-${Date.now() + 1}`;
    const placeholder: ChatMessage = {
      id: assistantId,
      role: 'assistant',
      text: '',
      timestamp: new Date().toISOString(),
      streaming: true,
    };

    setMessages((prev) => [...prev, userMsg, placeholder]);

    const res = await queryFieldAssistantStream({
      query: params.query,
      operatingMode: operatingModeRef.current,
      overrideInferenceMode: params.overrideMode,
      workerPos,
      camps,
      hazards,
      protocols: INITIAL_PROTOCOLS,
      dangerWeight,
      imageDataUrl: params.imageDataUrl,
      onChunk: (partial) => {
        if (resetEpochRef.current !== epoch) return;
        setMessages((prev) =>
          prev.map((m) => (m.id === assistantId ? { ...m, text: partial } : m))
        );
      },
    });

    if (resetEpochRef.current !== epoch) return;

    setMessages((prev) =>
      prev.map((m) =>
        m.id === assistantId
          ? {
              ...m,
              text: res.text,
              inferenceSource: res.inferenceSource,
              modelName: res.modelName,
              fallbackReason: res.fallbackReason,
              requestedMode: res.requestedMode,
              latencyMs: res.latencyMs,
              sourcesCited: res.sourcesCited,
              highlightedCampId: res.highlightedCampId,
              streaming: false,
            }
          : m
      )
    );

    recordTelemetry({
      taskType: 'FIELD_ASSISTANT',
      requestedMode: res.requestedMode,
      actualSource: res.inferenceSource,
      modelName: res.modelName,
      latencyMs: res.latencyMs,
      multimodal: Boolean(params.imageDataUrl),
      fallbackReason: res.fallbackReason,
    });
  };

  const handleSubmitFieldReport = (
    payload: Omit<FieldReport, 'id' | 'timestamp' | 'syncedToCloud'>
  ) => {
    if (payload.reportedStatus === 'DESTROYED') {
      handleMarkCampDestroyed(payload.campId);
      return;
    }

    const newReport: FieldReport = {
      ...payload,
      id: `rep-${Date.now()}`,
      timestamp: new Date().toISOString(),
      syncedToCloud: false,
    };

    setReports((prev) => [newReport, ...prev]);

    const existingCamp = camps.find((c) => c.id === payload.campId);
    if (existingCamp && Math.abs(existingCamp.availableBeds - payload.reportedBeds) >= 3) {
      const uncEntry: UncertaintyLogEntry = {
        id: `unc-${Date.now()}`,
        timestamp: new Date().toISOString(),
        campId: existingCamp.id,
        campName: existingCamp.name,
        uncertaintyPct: Math.min(
          80,
          35 + Math.abs(existingCamp.availableBeds - payload.reportedBeds) * 3
        ),
        reason: `New field report (${payload.reportedBeds} beds) conflicts with cached DB (${existingCamp.availableBeds} beds). Queued for Cloud Gemini reconciliation.`,
        sourcesInvolved: [payload.workerName, 'Cached Aid Camp DB'],
        status: 'OPEN',
      };
      setUncertaintyLogs((prev) => [uncEntry, ...prev]);
    }

    transceiverRef.current?.broadcast({
      type: 'MESH_GOSSIP_SYNC',
      cycleSec: adaptiveCycle.cycleSec,
      reports: [newReport],
    });

    // Apply the reported beds/status/safety to the camp immediately so every device sees it now
    if (existingCamp) {
      const now = newReport.timestamp;
      const updatedCamp: AidCamp = {
        ...existingCamp,
        availableBeds: Math.max(0, Math.min(existingCamp.totalBeds, payload.reportedBeds)),
        safetyLevel: payload.reportedSafety,
        dangerLevel: Math.max(1, 11 - payload.reportedSafety),
        status: payload.reportedStatus,
        lastUpdated: now,
        lastUpdatedBy: payload.workerName,
        version: existingCamp.version + 1,
      };
      setCamps((prev) => prev.map((c) => (c.id === updatedCamp.id ? updatedCamp : c)));
      broadcastCampOverBle(updatedCamp);
      transceiverRef.current?.broadcast({
        type: 'MESH_GOSSIP_SYNC',
        cycleSec: adaptiveCycle.cycleSec,
        camps: campsRef.current.map((c) => (c.id === updatedCamp.id ? updatedCamp : c)),
      });
      if (operatingMode === 'BASE_CAMP_ONLINE') {
        void pushCampToFirestore(updatedCamp);
      } else {
        dirtyOfflineCampIdsRef.current.add(updatedCamp.id);
      }
    }

    if (operatingMode === 'BASE_CAMP_ONLINE') {
      saveFieldReportToFirestore(newReport);
    }

    showToast(`Field report logged for ${payload.campName} and shared on local mesh`);
  };

  const handleSimulateIncomingPeerReport = () => {
    const target = camps.find((c) => c.id === 'camp-north') ?? camps[0];
    const simulatedBeds = Math.max(2, target.availableBeds - 4);
    const peerRep: FieldReport = {
      id: `rep-mesh-${Date.now()}`,
      campId: target.id,
      campName: target.name,
      workerId: 'peer-bravo',
      workerName: 'BRAVO-2 (Mesh Peer)',
      timestamp: new Date().toISOString(),
      reportedBeds: simulatedBeds,
      reportedSafety: Math.max(3, target.safetyLevel - 1),
      reportedStatus: simulatedBeds <= 4 ? 'OVERCROWDED' : 'ACTIVE',
      notes: `Peer mesh update: ambulance surge arrived at ${target.name}; ${simulatedBeds} open beds remaining.`,
      source: 'MESH_PEER',
      syncedToCloud: false,
    };

    setReports((prev) => [peerRep, ...prev]);
    setSyncEvents((prev) => [
      {
        id: `mesh-sim-${Date.now()}`,
        timestamp: new Date().toISOString(),
        fromPeer: 'BRAVO-2',
        toPeer: deviceCallsign,
        cycleIntervalSec: adaptiveCycle.cycleSec,
        recordsExchanged: 1,
        summary: `Received offline peer update for ${target.name} (${simulatedBeds} open beds).`,
        channel: 'SIMULATED_MESH',
      },
      ...prev.slice(0, 29),
    ]);
    showToast(`Received offline mesh update from BRAVO-2 for ${target.name}`);
  };

  const handleAnalyzeCctv = async (params: {
    campId: string;
    imageDataUrl: string;
    presetHint?: SampleCctvPreset;
  }) => {
    const camp = camps.find((c) => c.id === params.campId);
    if (!camp) return;
    const epoch = resetEpochRef.current;

    const result = await analyzeCctvImageCloud({
      camp,
      imageDataUrl: params.imageDataUrl,
      hintContext: params.presetHint,
    });
    if (resetEpochRef.current !== epoch) return;

    setCctvReadings((prev) => [result, ...prev.filter((r) => r.campId !== result.campId)]);
    recordTelemetry({
      taskType: 'CCTV_BED_COUNT',
      requestedMode: InferenceMode.ONLY_IN_CLOUD,
      actualSource: result.inferenceSource,
      modelName: firebaseState.remoteParams.cloudModelName,
      latencyMs: result.latencyMs,
      multimodal: true,
    });
    showToast(
      `CCTV count for ${camp.name}: ${result.availableBeds} open beds (${result.uncertaintyPct}% uncertainty)`
    );
  };

  const handleResolveConflicts = async () => {
    const epoch = resetEpochRef.current;
    const resEpoch = resolutionEpochRef.current;
    const currentCamps = campsRef.current;
    const unresolved = reportsRef.current.filter((r) => !r.resolved);
    const currentCctv = cctvReadingsRef.current;
    if (unresolved.length === 0 && currentCctv.length === 0) return;

    setResolvingConflicts(true);
    try {
      const result = await resolveConflictsCloud({
        camps: currentCamps,
        pendingReports: unresolved,
        cctvReadings: currentCctv,
      });
      if (resetEpochRef.current !== epoch || resolutionEpochRef.current !== resEpoch) return;
      if (!result.reconciledCamps || result.reconciledCamps.length === 0) return;
      lastResolutionRef.current = result;
      setLastResolution(result);
      recordTelemetry({
        taskType: 'CONFLICT_RESOLUTION',
        requestedMode: InferenceMode.ONLY_IN_CLOUD,
        actualSource: result.inferenceSource,
        modelName: firebaseState.remoteParams.cloudModelName,
        latencyMs: result.latencyMs,
        multimodal: false,
      });
      showToast(`Reconciled ${result.reconciledCamps.length} aid camp(s). Review and commit`);
    } finally {
      if (resetEpochRef.current === epoch) {
        setResolvingConflicts(false);
      }
    }
  };

  const commitResolutionInternal = async (options?: {
    minVisualFeedbackMs?: number;
    preserveDemoPress?: boolean;
  }): Promise<boolean> => {
    const resolution = lastResolutionRef.current;
    if (!resolution || committingResolutionRef.current) return false;

    const epoch = resetEpochRef.current;
    committingResolutionRef.current = true;
    setCommittingResolution(true);
    // Cancel any pending automated demo timers (e.g. if user clicked Commit manually mid-demo)
    if (options?.preserveDemoPress) {
      if (demoInspectTimerRef.current !== null) {
        window.clearTimeout(demoInspectTimerRef.current);
        demoInspectTimerRef.current = null;
      }
      if (demoCommitTimerRef.current !== null) {
        window.clearTimeout(demoCommitTimerRef.current);
        demoCommitTimerRef.current = null;
      }
      demoStep3CommitScheduledRef.current = false;
    } else {
      clearDemoCommitTimers();
    }
    demoStep3CommitArmedRef.current = false;

    try {
      const currentCamps = campsRef.current;
      const currentReports = reportsRef.current;
      const currentAlerts = alertsRef.current;
      const currentUncertainty = uncertaintyLogsRef.current;
      const currentCctv = cctvReadingsRef.current;

      const committed = applyConflictResolutionCommit({
        resolution,
        camps: currentCamps,
        reports: currentReports,
        alerts: currentAlerts,
        uncertaintyLogs: currentUncertainty,
        cctvReadings: currentCctv,
        cloudReportIds: cloudReportIdsRef.current,
      });

      const feedbackMs = options?.minVisualFeedbackMs ?? 320;
      const syncPromise: Promise<{ synced: boolean; count: number; error?: string }> =
        operatingModeRef.current === 'BASE_CAMP_ONLINE'
          ? syncStateToFirestore({
              camps: committed.nextCamps,
              alerts: committed.nextAlerts,
              uncertaintyLogs: committed.nextUncertaintyLogs,
            })
          : Promise.resolve({ synced: false, count: 0 });

      if (
        operatingModeRef.current === 'BASE_CAMP_ONLINE' &&
        committed.cloudReportsToMarkResolved.length > 0
      ) {
        void Promise.all(
          committed.cloudReportsToMarkResolved.map((rep) => saveFieldReportToFirestore(rep))
        );
      }

      const [, syncRes] = await Promise.all([
        feedbackMs > 0
          ? new Promise<void>((resolve) => window.setTimeout(resolve, feedbackMs))
          : Promise.resolve(),
        Promise.race([
          syncPromise,
          new Promise<{ synced: boolean; count: number }>((resolve) =>
            window.setTimeout(() => resolve({ synced: false, count: 0 }), 1200)
          ),
        ]),
      ]);

      if (resetEpochRef.current !== epoch) return false;

      // Record resolved IDs so in-flight Firestore snapshots cannot resurrect committed reports
      for (const rep of committed.nextReports) {
        locallyResolvedReportIdsRef.current.add(rep.id);
      }
      resolutionEpochRef.current += 1;
      lastResolutionRef.current = null;

      setCamps(committed.nextCamps);
      setReports((prev) => prev.map((r) => ({ ...r, syncedToCloud: true, resolved: true })));
      setUncertaintyLogs(committed.nextUncertaintyLogs);
      if (committed.newAlerts.length > 0) {
        setAlerts((prev) => [...committed.newAlerts, ...prev]);
      }
      setLastResolution(null);

      transceiverRef.current?.broadcast({
        type: 'MESH_GOSSIP_SYNC',
        cycleSec: adaptiveCycle.cycleSec,
        camps: committed.nextCamps,
        alerts: committed.newAlerts,
      });
      for (const c of committed.nextCamps) {
        if (committed.reconciledCampIds.has(c.id)) {
          broadcastCampOverBle(c);
        }
      }

      showToast(
        syncRes.synced
          ? `Committed to Cloud Firestore (${syncRes.count} docs) and broadcast to field devices`
          : 'Committed to Base camp DB and broadcast to local mesh peers'
      );
      return true;
    } finally {
      committingResolutionRef.current = false;
      setCommittingResolution(false);
      setDemoPressingCommit(false);
    }
  };

  const handleCommitResolution = async () => {
    await commitResolutionInternal({ minVisualFeedbackMs: 320 });
  };

  const handleRunPatternForecast = async () => {
    const epoch = resetEpochRef.current;
    const result = await detectPatternsAndForecastCloud({
      camps,
      hazards,
      uncertaintyLogs,
    });
    if (resetEpochRef.current !== epoch) return;
    setLastForecast(result);
    recordTelemetry({
      taskType: 'PATTERN_FORECAST',
      requestedMode: InferenceMode.ONLY_IN_CLOUD,
      actualSource: result.inferenceSource,
      modelName: firebaseState.remoteParams.cloudModelName,
      latencyMs: result.latencyMs,
      multimodal: false,
    });
    showToast('Cloud pattern detection and shortage forecast complete');
  };

  const stopDemoPlayback = useCallback(
    (notify: boolean) => {
      clearDemoCommitTimers();
      demoStep3CommitArmedRef.current = false;
      demoLastExecutedBeatKeyRef.current = -1;
      setDemoRunning(false);
      setDemoElapsedMs(0);
      setDemoStepIndex(0);
      setDemoBeat('action');
      setDemoFocusTarget(null);
      setDemoMinimizeBroadcasts(undefined);
      setExtensionDemoDirective(null);
      if (notify) {
        showToast('Automated demo stopped.');
      }
    },
    [clearDemoCommitTimers, showToast]
  );

  const resetDemoScenario = () => {
    resetEpochRef.current += 1;
    resolutionEpochRef.current += 1;
    locallyResolvedReportIdsRef.current.clear();
    dirtyOfflineCampIdsRef.current.clear();
    clearDemoCommitTimers();
    demoStep3CommitArmedRef.current = false;
    committingResolutionRef.current = false;
    lastResolutionRef.current = null;
    clearLocalDatabase();
    const existingById = new Map(campsRef.current.map((c) => [c.id, c]));
    const now = new Date().toISOString();
    const resetCamps: AidCamp[] = INITIAL_AID_CAMPS.map((initial) => {
      const existing = existingById.get(initial.id);
      const nextVersion = Math.max(existing?.version ?? 0, initial.version) + 1;
      return {
        ...initial,
        version: nextVersion,
        lastUpdated: now,
        lastUpdatedBy: `${deviceCallsign} (Reset)`,
      };
    });

    setCamps(resetCamps);
    setHazards(INITIAL_HAZARD_ZONES);
    setReports(INITIAL_FIELD_REPORTS);
    setAlerts(INITIAL_ALERTS);
    setUncertaintyLogs(INITIAL_UNCERTAINTY_LOGS);
    setWorkerPos(INITIAL_WORKER_POS);
    setSnapshot(null);
    setCctvReadings([]);
    setLastResolution(null);
    setLastForecast(null);
    setResolvingConflicts(false);
    setCommittingResolution(false);
    setMessages(INITIAL_MESSAGES);
    setMeshMessages([]);

    for (const c of resetCamps) {
      broadcastCampOverBle(c, { undoOverride: true });
    }
    transceiverRef.current?.broadcast({
      type: 'MESH_GOSSIP_SYNC',
      cycleSec: adaptiveCycle.cycleSec,
      camps: resetCamps,
      resetDemo: true,
    });
    if (operatingModeRef.current === 'BASE_CAMP_ONLINE') {
      void resetDemoInFirestore({
        camps: resetCamps,
        hazards: INITIAL_HAZARD_ZONES,
        alerts: INITIAL_ALERTS,
        reports: INITIAL_FIELD_REPORTS,
        uncertaintyLogs: INITIAL_UNCERTAINTY_LOGS,
      });
    }
    showToast('Demo scenario reset across local cache, mesh, and cloud');
  };

  const commitResolutionInternalRef = useRef<
    (options?: { minVisualFeedbackMs?: number; preserveDemoPress?: boolean }) => Promise<boolean>
  >(async () => false);
  commitResolutionInternalRef.current = commitResolutionInternal;

  const handleResetDemo = () => {
    if (demoRunning) {
      stopDemoPlayback(false);
    }
    resetDemoScenario();
  };

  const executeDemoBeatRef = useRef<(stepId: DemoStepId, beat: DemoBeat) => void>(() => {});
  executeDemoBeatRef.current = (stepId: DemoStepId, beat: DemoBeat) => {
    const ensureOnlineForDemo = () => {
      operatingModeRef.current = 'BASE_CAMP_ONLINE';
      setOperatingMode('BASE_CAMP_ONLINE');
    };
    const pushExtDirective = (patch: Omit<ExtensionDemoDirective, 'seq'>) => {
      demoDirectiveSeqRef.current += 1;
      setExtensionDemoDirective({ seq: demoDirectiveSeqRef.current, ...patch });
    };

    const stepSpec = DEMO_SEQUENCE_STEPS.find((s) => s.id === stepId);
    let nextFocus = (stepSpec
      ? beat === 'effect'
        ? stepSpec.effectTarget
        : stepSpec.actionTarget
      : null) as DemoFocusTarget | null;

    // Chrome Extension has a focused 3-tab layout (Field AI, Camps, Mesh & Broadcast)
    if (isExtensionMode) {
      if (stepId === 'web_firebase_cctv_vision') {
        nextFocus = beat === 'effect' ? 'field_ai_response' : 'field_ai_input';
      } else if (stepId === 'web_firebase_conflict_diff') {
        nextFocus = beat === 'effect' ? 'protocol_cpr_warnings' : 'protocol_cpr';
      } else if (stepId === 'web_firebase_forecast') {
        nextFocus = beat === 'effect' ? 'field_ai_response' : 'field_ai_input';
      } else if (stepId === 'web_mesh_topology') {
        nextFocus = beat === 'effect' ? 'mesh_chat_feed' : 'mesh_composer';
      }
    }
    setDemoFocusTarget(nextFocus);

    if (beat === 'action') {
      switch (stepId) {
        case 'web_tactical_detour': {
          ensureOnlineForDemo();
          resetDemoScenario();
          setDemoMinimizeBroadcasts(false);
          setActiveTab('map');
          pushExtDirective({
            tab: 'camps',
            selectCampId: 'camp-east',
            expandProtocolId: '',
            minimizeBroadcasts: false,
          });
          break;
        }
        case 'web_firebase_cctv_vision': {
          ensureOnlineForDemo();
          if (isExtensionMode) {
            pushExtDirective({ tab: 'field', expandProtocolId: '' });
            void handleSendFieldMessage({
              query: 'Which camp has the most trauma kits and clean water?',
            });
          } else {
            setActiveTab('cloud');
            const preset = SAMPLE_CCTV_PRESETS[0];
            if (preset) {
              const imageDataUrl = generateCctvImageDataUrl(preset);
              void handleAnalyzeCctv({
                campId: preset.campId,
                imageDataUrl,
                presetHint: preset,
              });
            }
          }
          break;
        }
        case 'web_firebase_conflict_diff': {
          if (isExtensionMode) {
            pushExtDirective({ tab: 'field', expandProtocolId: 'proto-cpr' });
          } else {
            clearDemoCommitTimers();
            demoStep3CommitArmedRef.current = true;
            setActiveTab('cloud');
            void handleResolveConflicts();
          }
          break;
        }
        case 'web_firebase_forecast': {
          if (isExtensionMode) {
            pushExtDirective({ tab: 'field', expandProtocolId: '' });
            void handleSendFieldMessage({
              query: 'Why should I avoid the direct route to Harbor Bridge?',
            });
          } else {
            setActiveTab('cloud');
            void handleRunPatternForecast();
          }
          break;
        }
        case 'web_basecamp_broadcast': {
          ensureOnlineForDemo();
          setDemoMinimizeBroadcasts(false);
          setActiveTab('cloud');
          pushExtDirective({ tab: 'mesh', minimizeBroadcasts: false });
          void handleSendBaseCampBroadcast({
            title: 'Base Camp Priority Directive',
            message: 'Supply convoy arriving at CAMP-01 in 15 min; resume normal intake.',
            severity: 'INFO',
          }).catch(() => {});
          break;
        }
        case 'web_mesh_topology': {
          setActiveTab('mesh');
          pushExtDirective({ tab: 'mesh', minimizeBroadcasts: false });
          if (isExtensionMode) {
            handleSendNearbyMeshMessage('Base Camp convoy confirmed on East corridor', 'INFO');
          } else {
            triggerMeshGossip(true);
          }
          break;
        }
      }
      return;
    }

    // Beat 2 ('effect'): scroll & highlight where Firebase AI Logic / dispatch took effect.
    // Step 3 commit is driven reactively by the `useEffect` below once `lastResolution` actually renders.
  };

  // Reactive Step 3 (`web_firebase_conflict_diff`) inspect -> simulated button press -> commit lifecycle.
  // Never fires a blind timer onto `null`: waits until `lastResolution` renders, gives the viewer
  // ~2.7s to compare before/after truth, visibly depresses the "Commit reconciled truth and broadcast"
  // button for ~700ms, then commits so the diff card + button + queued reports vanish cleanly before Step 4.
  useEffect(() => {
    if (isExtensionMode) return;
    if (!demoRunning) {
      clearDemoCommitTimers();
      demoStep3CommitArmedRef.current = false;
      return;
    }

    const currentStep = DEMO_SEQUENCE_STEPS[demoStepIndex];
    if (!currentStep) return;
    if (!demoStep3CommitArmedRef.current || !lastResolution) return;
    if (demoStep3CommitScheduledRef.current || committingResolutionRef.current) return;

    // During Beat 1 of Step 3, keep the workbench focused while reconciliation runs/displays;
    // begin the inspect -> press -> commit sequence once Beat 2 ('effect') focuses `conflict_diff`.
    if (currentStep.id === 'web_firebase_conflict_diff' && demoBeat !== 'effect') {
      return;
    }

    demoStep3CommitScheduledRef.current = true;

    const triggerCommit = () => {
      demoCommitTimerRef.current = null;
      demoStep3CommitArmedRef.current = false;
      demoStep3CommitScheduledRef.current = false;
      void commitResolutionInternalRef
        .current({ minVisualFeedbackMs: 0, preserveDemoPress: true })
        .then((committed) => {
          if (committed && demoRunningRef.current) {
            const activeIdx = resolveDemoStepIndex(performance.now() - demoStartedAtRef.current);
            if (DEMO_SEQUENCE_STEPS[activeIdx]?.id === 'web_firebase_conflict_diff') {
              setDemoFocusTarget('conflict_workbench');
            }
          }
        });
    };

    // If Cloud Gemini returned late after Step 3 ended, commit immediately so an uncommitted diff never lingers.
    if (currentStep.id !== 'web_firebase_conflict_diff') {
      triggerCommit();
      return;
    }

    const step3Spec = DEMO_SEQUENCE_STEPS.find((s) => s.id === 'web_firebase_conflict_diff');
    const stepEndMs = step3Spec ? step3Spec.offsetMs + step3Spec.durationMs : 33_000;
    const nowElapsedMs = performance.now() - demoStartedAtRef.current;
    const schedule = computeDemoConflictCommitSchedule({
      elapsedMs: nowElapsedMs,
      stepEndMs,
    });

    demoInspectTimerRef.current = window.setTimeout(() => {
      demoInspectTimerRef.current = null;
      if (
        !demoRunningRef.current ||
        !lastResolutionRef.current ||
        committingResolutionRef.current
      ) {
        demoStep3CommitScheduledRef.current = false;
        return;
      }
      // Visibly simulate pressing the "Commit reconciled truth and broadcast" button
      setDemoPressingCommit(true);
      demoCommitTimerRef.current = window.setTimeout(triggerCommit, schedule.pressDurationMs);
    }, schedule.inspectDelayMs);
  }, [
    demoRunning,
    demoStepIndex,
    demoBeat,
    lastResolution,
    isExtensionMode,
    clearDemoCommitTimers,
  ]);

  // Auto-scroll to the active demo target and highlight it cleanly without obscuring top panels
  useEffect(() => {
    const clearRings = () => {
      document
        .querySelectorAll('.demo-focus-ring, .demo-focus-ring-result')
        .forEach((node) => node.classList.remove('demo-focus-ring', 'demo-focus-ring-result'));
    };

    if (!demoRunning || !demoFocusTarget) {
      clearRings();
      return;
    }

    let rafId = 0;
    const timer = window.setTimeout(() => {
      rafId = window.requestAnimationFrame(() => {
        clearRings();
        const el = document.querySelector<HTMLElement>(`[data-demo-target="${demoFocusTarget}"]`);
        if (demoFocusTarget === 'map_overview') {
          const scrollBox = document.querySelector('[data-demo-scroll-container="true"]');
          if (scrollBox) {
            scrollBox.scrollTo({ top: 0, behavior: 'smooth' });
          } else {
            window.scrollTo({ top: 0, behavior: 'smooth' });
          }
          if (el) {
            el.classList.add(demoBeat === 'effect' ? 'demo-focus-ring-result' : 'demo-focus-ring');
          }
          return;
        }
        if (el) {
          el.classList.add(demoBeat === 'effect' ? 'demo-focus-ring-result' : 'demo-focus-ring');
          el.scrollIntoView({ behavior: 'smooth', block: 'center', inline: 'nearest' });
          if (demoFocusTarget === 'field_ai_response') {
            el.scrollTo({ top: el.scrollHeight, behavior: 'smooth' });
          } else if (demoFocusTarget === 'mesh_chat_feed') {
            el.scrollTo({ top: 0, behavior: 'smooth' });
          }
        }
      });
    }, 120);

    return () => {
      window.clearTimeout(timer);
      if (rafId) window.cancelAnimationFrame(rafId);
    };
  }, [
    demoRunning,
    demoFocusTarget,
    demoBeat,
    activeTab,
    extensionDemoDirective,
    messages.length,
    meshMessages.length,
    cctvReadings.length,
    lastResolution,
    lastForecast,
    alerts.length,
  ]);

  useEffect(() => {
    if (!demoRunning) return;
    const timer = window.setInterval(() => {
      const elapsed = performance.now() - demoStartedAtRef.current;
      if (elapsed >= DEMO_TOTAL_DURATION_MS) {
        clearDemoCommitTimers();
        demoStep3CommitArmedRef.current = false;
        demoLastExecutedBeatKeyRef.current = -1;
        setDemoElapsedMs(DEMO_TOTAL_DURATION_MS);
        setDemoRunning(false);
        setDemoFocusTarget(null);
        setDemoMinimizeBroadcasts(undefined);
        setExtensionDemoDirective(null);
        showToast('1:00 Web Command & Firebase AI Logic demo complete.');
        return;
      }
      setDemoElapsedMs(elapsed);
      const nextIdx = resolveDemoStepIndex(elapsed);
      const nextBeat = resolveDemoBeat(elapsed, nextIdx);
      const nextBeatKey = nextIdx * 2 + (nextBeat === 'effect' ? 1 : 0);
      if (nextBeatKey > demoLastExecutedBeatKeyRef.current) {
        for (let key = demoLastExecutedBeatKeyRef.current + 1; key <= nextBeatKey; key++) {
          demoLastExecutedBeatKeyRef.current = key;
          const idx = Math.floor(key / 2);
          const beat: DemoBeat = key % 2 === 0 ? 'action' : 'effect';
          setDemoStepIndex(idx);
          setDemoBeat(beat);
          executeDemoBeatRef.current(DEMO_SEQUENCE_STEPS[idx].id, beat);
        }
      }
    }, DEMO_TICK_INTERVAL_MS);
    return () => {
      window.clearInterval(timer);
      clearDemoCommitTimers();
    };
  }, [clearDemoCommitTimers, demoRunning, showToast]);

  const handleTogglePlayDemo = useCallback(() => {
    if (demoRunning) {
      stopDemoPlayback(true);
      return;
    }
    clearDemoCommitTimers();
    demoStep3CommitArmedRef.current = false;
    demoStartedAtRef.current = performance.now();
    demoLastExecutedBeatKeyRef.current = 0;
    setDemoElapsedMs(0);
    setDemoStepIndex(0);
    setDemoBeat('action');
    setDemoRunning(true);
    executeDemoBeatRef.current(DEMO_SEQUENCE_STEPS[0].id, 'action');
  }, [clearDemoCommitTimers, demoRunning, stopDemoPlayback]);

  const demoPlayback: DemoPlaybackState = {
    running: demoRunning,
    elapsedMs: demoElapsedMs,
    stepIndex: demoStepIndex,
    beat: demoBeat,
    focusTarget: demoFocusTarget,
    step: DEMO_SEQUENCE_STEPS[demoStepIndex] ?? DEMO_SEQUENCE_STEPS[0],
    progress: computeDemoProgress(demoElapsedMs),
  };

  const unsyncedCount = reports.filter((r) => !r.resolved).length;
  const onDeviceCalls = telemetry.filter((t) => t.actualSource === 'ON_DEVICE').length;
  const inCloudCalls = telemetry.filter((t) => t.actualSource === 'IN_CLOUD').length;

  const unstableSignalModal = unstableSignalWarning ? (
    <div
      role="dialog"
      aria-modal="true"
      aria-label="Weak or unstable internet signal"
      className="fixed inset-0 z-50 flex items-center justify-center bg-black/70 p-4 backdrop-blur-xs"
    >
      <div className="w-full max-w-sm rounded-xl border border-caution/50 bg-surface p-4 shadow-overlay">
        <div className="text-sm font-semibold text-ink-primary">
          Weak or unstable internet signal
        </div>
        <p className="mt-1.5 text-xs leading-relaxed text-ink-secondary">
          {unstableSignalWarning}. Staying in Offline mode keeps on-device AI and device BLE mesh
          sync uninterrupted.
        </p>
        <div className="mt-4 flex items-center justify-end gap-2">
          <button
            type="button"
            onClick={() => setUnstableSignalWarning(null)}
            className="btn-secondary rounded-lg px-3 py-1.5 text-xs font-medium"
          >
            Stay Offline
          </button>
          <button
            type="button"
            onClick={handleConfirmUnstableOnline}
            className="btn-primary rounded-lg px-3 py-1.5 text-xs font-medium"
          >
            Go Online anyway
          </button>
        </div>
      </div>
    </div>
  ) : null;

  if (isExtensionMode) {
    return (
      <>
        <ExtensionPanelView
          deviceCallsign={deviceCallsign}
          operatingMode={operatingMode}
          onToggleMode={handleRequestOperatingMode}
          onDownloadFieldPack={handleDownloadFieldPack}
          downloadingPack={downloadingPack}
          nanoDownloadProgress={nanoDownloadProgress}
          snapshot={snapshot}
          camps={camps}
          hazards={hazards}
          workerPos={workerPos}
          onMoveWorker={setWorkerPos}
          onResetDemo={handleResetDemo}
          dangerWeight={dangerWeight}
          protocols={INITIAL_PROTOCOLS}
          messages={messages}
          alerts={alerts}
          meshMessages={meshMessages}
          onDismissAlert={dismissAlert}
          onSendMessage={handleSendFieldMessage}
          onSendMeshMessage={handleSendNearbyMeshMessage}
          onClearMeshMessages={handleClearMeshMessages}
          onSendBaseCampBroadcast={handleSendBaseCampBroadcast}
          onSubmitFieldReport={handleSubmitFieldReport}
          onMarkCampDestroyed={handleMarkCampDestroyed}
          onOpenSetup={() => setDiagnosticsOpen(true)}
          firebaseConfigured={firebaseState.configured}
          bleSupported={bleState.supported}
          bleConnecting={bleState.connecting}
          blePeers={bleState.peers}
          bleLastError={bleState.lastError}
          onConnectBlePeer={() => void handleConnectBlePeer()}
          onDisconnectBlePeer={handleDisconnectBlePeer}
          demoPlayback={demoPlayback}
          onTogglePlayDemo={handleTogglePlayDemo}
          demoDirective={extensionDemoDirective}
        />
        <FirebaseDiagnosticsModal
          open={diagnosticsOpen}
          onClose={() => setDiagnosticsOpen(false)}
          firebaseState={firebaseState}
          nanoStatus={nanoStatus}
          telemetry={telemetry}
          onRefreshNano={refreshNano}
          onReinitFirebase={bootstrapFirebase}
          onResetDemoData={handleResetDemo}
        />
        {unstableSignalModal}
        {toast && (
          <div
            role="status"
            aria-live="polite"
            className={`fixed left-3 right-3 z-50 flex items-center justify-between gap-2 rounded-lg border border-control bg-surface px-3 py-2.5 text-xs font-medium text-ink-primary shadow-overlay ${
              demoRunning ? 'bottom-20' : 'bottom-3'
            }`}
          >
            <span className="leading-snug">{toast.message}</span>
            {toast.actionLabel && toast.onAction && (
              <button
                onClick={toast.onAction}
                className="btn-secondary shrink-0 rounded-md px-2.5 py-1 text-xs font-medium text-ink-primary"
              >
                {toast.actionLabel}
              </button>
            )}
          </div>
        )}
      </>
    );
  }

  return (
    <div className="flex min-h-screen flex-col bg-canvas text-ink-primary">
      <TopCommandBar
        activeTab={activeTab}
        onSelectTab={setActiveTab}
        operatingMode={operatingMode}
        onToggleMode={handleRequestOperatingMode}
        autoOfflineReason={offlineState.autoOfflineReason}
        networkSnapshot={networkSnapshot}
        onRetrySignal={() => void handleRetrySignal()}
        bleState={bleState}
        onConnectBlePeer={() => void handleConnectBlePeer()}
        onDownloadFieldPack={handleDownloadFieldPack}
        downloadingPack={downloadingPack}
        nanoDownloadProgress={nanoDownloadProgress}
        snapshot={snapshot}
        unsyncedReportCount={unsyncedCount}
        onGoToCloudSync={() => {
          if (operatingMode === 'FIELD_OFFLINE') {
            handleRequestOperatingMode('BASE_CAMP_ONLINE');
          }
          setActiveTab('cloud');
        }}
        nanoStatus={nanoStatus}
        firebaseConfigured={firebaseState.configured}
        activeAlerts={alerts}
        onDismissAlert={dismissAlert}
        onOpenDiagnostics={() => setDiagnosticsOpen(true)}
        onToggleDemoGuide={() => setDemoGuideOpen((v) => !v)}
        demoGuideOpen={demoGuideOpen}
        demoPlaying={demoRunning}
        onTogglePlayDemo={handleTogglePlayDemo}
        onResetDemo={handleResetDemo}
      />

      <main
        className={`mx-auto w-full max-w-[1600px] flex-1 px-4 py-4 lg:px-6 ${
          demoRunning ? 'pb-24' : ''
        }`}
      >
        <ClosedLoopBanner
          operatingMode={operatingMode}
          activeTab={activeTab}
          snapshot={snapshot}
          unsyncedReportCount={unsyncedCount}
          nanoStatus={nanoStatus}
          appCheckActive={firebaseState.appCheckActive}
          onDeviceCount={onDeviceCalls}
          inCloudCount={inCloudCalls}
          onSelectTab={setActiveTab}
          onDownloadFieldPack={handleDownloadFieldPack}
        />

        {activeTab === 'map' && (
          <TacticalMapView
            camps={camps}
            hazards={hazards}
            peers={peers}
            workerPos={workerPos}
            onMoveWorker={setWorkerPos}
            dangerWeight={dangerWeight}
            onChangeDangerWeight={setDangerWeight}
            operatingMode={operatingMode}
            onAdjustCampBeds={handleAdjustCampBeds}
            onMarkCampDestroyed={handleMarkCampDestroyed}
            onAddHazardZone={handleAddHazardZone}
            onAskMapLocally={handleAskMapLocally}
            onOpenReportForCamp={(campId) => {
              setDefaultReportCampId(campId);
              setActiveTab('field');
            }}
          />
        )}

        {activeTab === 'field' && (
          <FieldAssistantView
            camps={camps}
            protocols={INITIAL_PROTOCOLS}
            operatingMode={operatingMode}
            snapshot={snapshot}
            messages={messages}
            onSendMessage={handleSendFieldMessage}
            onSubmitFieldReport={handleSubmitFieldReport}
            defaultReportCampId={defaultReportCampId}
          />
        )}

        {activeTab === 'mesh' && (
          <LocalMeshView
            deviceCallsign={deviceCallsign}
            peers={peers}
            syncEvents={syncEvents}
            alerts={alerts}
            meshMessages={meshMessages}
            adaptiveCycle={adaptiveCycle}
            secondsToNextCycle={secondsToNextCycle}
            operatingMode={operatingMode}
            firebaseConfigured={firebaseState.configured}
            camps={camps}
            onTriggerManualGossip={() => triggerMeshGossip(true)}
            onSimulateIncomingPeerReport={handleSimulateIncomingPeerReport}
            onSendMeshMessage={handleSendNearbyMeshMessage}
            onClearMeshMessages={handleClearMeshMessages}
            onSendBaseCampBroadcast={handleSendBaseCampBroadcast}
            onOpenBaseCampBroadcast={() => setActiveTab('cloud')}
            bleState={bleState}
            bleSupported={bleState.supported}
            bleConnecting={bleState.connecting}
            blePeers={bleState.peers}
            bleLastError={bleState.lastError}
            onConnectBlePeer={handleConnectBlePeer}
            onDisconnectBlePeer={handleDisconnectBlePeer}
            demoMinimizeBroadcasts={demoMinimizeBroadcasts}
          />
        )}

        {activeTab === 'cloud' && (
          <CloudCommandView
            operatingMode={operatingMode}
            firebaseConfigured={firebaseState.configured}
            onOpenDiagnostics={() => setDiagnosticsOpen(true)}
            onSwitchToOnline={() => handleRequestOperatingMode('BASE_CAMP_ONLINE')}
            camps={camps}
            alerts={alerts}
            pendingReports={reports}
            cctvReadings={cctvReadings}
            uncertaintyLogs={uncertaintyLogs}
            lastResolution={lastResolution}
            lastForecast={lastForecast}
            resolvingConflicts={resolvingConflicts}
            committingResolution={committingResolution}
            demoPressingCommit={demoPressingCommit}
            onSendBaseCampBroadcast={handleSendBaseCampBroadcast}
            onAnalyzeCctv={handleAnalyzeCctv}
            onResolveConflicts={handleResolveConflicts}
            onCommitResolution={handleCommitResolution}
            onRunPatternForecast={handleRunPatternForecast}
          />
        )}
      </main>

      <DemoPlaybackBar playback={demoPlayback} onStop={handleTogglePlayDemo} />

      <FirebaseDiagnosticsModal
        open={diagnosticsOpen}
        onClose={() => setDiagnosticsOpen(false)}
        firebaseState={firebaseState}
        nanoStatus={nanoStatus}
        telemetry={telemetry}
        onRefreshNano={refreshNano}
        onReinitFirebase={bootstrapFirebase}
        onResetDemoData={handleResetDemo}
      />

      <DemoWalkthroughDrawer
        open={demoGuideOpen}
        onClose={() => setDemoGuideOpen(false)}
        onSelectTab={setActiveTab}
        onSetMode={handleRequestOperatingMode}
        onDownloadPack={handleDownloadFieldPack}
      />

      {unstableSignalModal}

      {toast && (
        <div
          role="status"
          aria-live="polite"
          className={`fixed right-4 z-50 flex max-w-md items-center gap-3 rounded-lg border border-control bg-surface px-4 py-3 text-xs font-medium text-ink-primary shadow-overlay ${
            demoRunning ? 'bottom-24' : 'bottom-4'
          }`}
        >
          <span className="leading-snug">{toast.message}</span>
          {toast.actionLabel && toast.onAction && (
            <button
              onClick={toast.onAction}
              className="btn-secondary shrink-0 rounded-md px-2.5 py-1 text-xs font-medium text-ink-primary"
            >
              {toast.actionLabel}
            </button>
          )}
        </div>
      )}
    </div>
  );
}

export default App;
