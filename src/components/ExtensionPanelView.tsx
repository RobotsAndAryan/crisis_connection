import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  AlertOctagonIcon,
  BluetoothIcon,
  CheckIcon,
  ChevronDownIcon,
  ChevronUpIcon,
  CrisisMark,
  DownloadIcon,
  ExternalLinkIcon,
  ImageIcon,
  MessageSquareIcon,
  MicIcon,
  MicOffIcon,
  PlayIcon,
  RadioIcon,
  RotateCcwIcon,
  SendIcon,
  SettingsIcon,
  XIcon,
} from './icons';
import {
  AidCamp,
  CampStatus,
  ChatMessage,
  Coordinates,
  EmergencyAlert,
  EmergencyProtocol,
  FieldPackSnapshot,
  FieldReport,
  HazardZone,
  InferenceSourceLabel,
  MeshChatMessage,
  OperatingMode,
} from '../types/crisis';
import { BLE_MESH_MAX_TEXT_CHARS, BleConnectedPeer } from '../services/bleMeshClient';
import { findBestCampRoutes } from '../services/pathfinding';
import { TACTICAL_MAP_EDGES, TACTICAL_MAP_NODES } from '../data/seedData';
import { DemoPlaybackState } from '../data/demoSequence';
import { DemoPlaybackBar } from './DemoPlaybackBar';
import { FormattedText } from './FormattedText';

export type ExtensionTab = 'field' | 'camps' | 'mesh';

export interface ExtensionDemoDirective {
  seq: number;
  tab?: ExtensionTab;
  selectCampId?: string;
  expandProtocolId?: string;
  minimizeBroadcasts?: boolean;
}

interface ExtensionPanelViewProps {
  deviceCallsign: string;
  operatingMode: OperatingMode;
  onToggleMode: (mode: OperatingMode) => void;
  onDownloadFieldPack: () => void;
  downloadingPack: boolean;
  nanoDownloadProgress: number | null;
  snapshot: FieldPackSnapshot | null;
  camps: AidCamp[];
  hazards: HazardZone[];
  workerPos: Coordinates;
  onMoveWorker: (pos: Coordinates) => void;
  onResetDemo: () => void;
  dangerWeight: number;
  protocols: EmergencyProtocol[];
  messages: ChatMessage[];
  alerts: EmergencyAlert[];
  meshMessages: MeshChatMessage[];
  onDismissAlert: (id: string) => void;
  onSendMessage: (params: {
    query: string;
    imageDataUrl?: string;
    voiceUsed?: boolean;
  }) => Promise<void>;
  onSendMeshMessage: (text: string, severity: 'INFO' | 'CRITICAL') => void;
  onClearMeshMessages: () => void;
  onSendBaseCampBroadcast: (params: {
    title: string;
    message: string;
    severity: 'INFO' | 'WARNING' | 'CRITICAL';
  }) => Promise<void>;
  onSubmitFieldReport: (report: Omit<FieldReport, 'id' | 'timestamp' | 'syncedToCloud'>) => void;
  onMarkCampDestroyed: (campId: string) => void;
  onOpenSetup: () => void;
  firebaseConfigured: boolean;
  bleSupported: boolean;
  bleConnecting: boolean;
  blePeers: BleConnectedPeer[];
  bleLastError: string | null;
  onConnectBlePeer: () => void;
  onDisconnectBlePeer: (peerId: string) => void;
  demoPlayback: DemoPlaybackState;
  onTogglePlayDemo: () => void;
  demoDirective?: ExtensionDemoDirective | null;
}

interface SpeechRecognitionEventLike {
  results: ArrayLike<ArrayLike<{ transcript: string }>>;
}

interface SpeechRecognitionLike {
  lang: string;
  interimResults: boolean;
  maxAlternatives: number;
  start: () => void;
  stop: () => void;
  onresult: ((e: SpeechRecognitionEventLike) => void) | null;
  onerror: (() => void) | null;
  onend: (() => void) | null;
}

const FULL_COMMAND_SITE_URL = 'https://crisis-connection.web.app';

const statusMeta: Record<
  AidCamp['status'],
  { dot: string; label: string; tone: string; stroke: string; fill: string }
> = {
  ACTIVE: {
    dot: 'bg-safe',
    label: 'Active',
    tone: 'text-safe',
    stroke: '#4cc38a',
    fill: '#14241c',
  },
  OVERCROWDED: {
    dot: 'bg-caution',
    label: 'Overcrowded',
    tone: 'text-caution',
    stroke: '#e2a43b',
    fill: '#261e12',
  },
  DAMAGED: {
    dot: 'bg-caution',
    label: 'Damaged',
    tone: 'text-caution',
    stroke: '#e2a43b',
    fill: '#291c12',
  },
  DESTROYED: {
    dot: 'bg-hazard',
    label: 'Destroyed',
    tone: 'text-hazard',
    stroke: '#e5484d',
    fill: '#2b1416',
  },
};

function cleanSourceLabel(source?: InferenceSourceLabel): { label: string; dot: string } | null {
  if (!source) return null;
  if (source === 'ON_DEVICE') return { label: 'On-device · Nano 4', dot: 'bg-safe' };
  if (source === 'IN_CLOUD') return { label: 'Cloud · Gemini', dot: 'bg-accent' };
  return { label: 'Offline rules', dot: 'bg-caution' };
}

export const ExtensionPanelView: React.FC<ExtensionPanelViewProps> = ({
  deviceCallsign,
  operatingMode,
  onToggleMode,
  onDownloadFieldPack,
  downloadingPack,
  nanoDownloadProgress,
  snapshot,
  camps,
  hazards,
  workerPos,
  onMoveWorker,
  onResetDemo,
  dangerWeight,
  protocols,
  messages,
  alerts,
  meshMessages,
  onDismissAlert,
  onSendMessage,
  onSendMeshMessage,
  onClearMeshMessages,
  onSendBaseCampBroadcast,
  onSubmitFieldReport,
  onMarkCampDestroyed,
  onOpenSetup,
  firebaseConfigured,
  bleSupported,
  bleConnecting,
  blePeers,
  bleLastError,
  onConnectBlePeer,
  onDisconnectBlePeer,
  demoPlayback,
  onTogglePlayDemo,
  demoDirective,
}) => {
  const [tab, setTab] = useState<ExtensionTab>('field');
  const [broadcastTitle, setBroadcastTitle] = useState('Base Camp Announcement');
  const [broadcastBody, setBroadcastBody] = useState('');
  const [broadcastSeverity, setBroadcastSeverity] = useState<'INFO' | 'WARNING' | 'CRITICAL'>('WARNING');
  const [broadcasting, setBroadcasting] = useState(false);
  const [broadcastError, setBroadcastError] = useState<string | null>(null);
  const [broadcastsMinimized, setBroadcastsMinimized] = useState(false);
  const [meshDraft, setMeshDraft] = useState('');
  const [meshUrgent, setMeshUrgent] = useState(false);
  const [input, setInput] = useState('');
  const [attachedImage, setAttachedImage] = useState<string | null>(null);
  const [voiceUsed, setVoiceUsed] = useState(false);
  const [listening, setListening] = useState(false);
  const [sending, setSending] = useState(false);
  const [expandedProtocolId, setExpandedProtocolId] = useState<string>('');

  useEffect(() => {
    if (!demoDirective) return;
    if (demoDirective.tab) setTab(demoDirective.tab);
    if (demoDirective.selectCampId) setSelectedCampId(demoDirective.selectCampId);
    if (demoDirective.expandProtocolId !== undefined) {
      setExpandedProtocolId(demoDirective.expandProtocolId);
    }
    if (demoDirective.minimizeBroadcasts !== undefined) {
      setBroadcastsMinimized(demoDirective.minimizeBroadcasts);
    }
  }, [demoDirective]);
  const [selectedCampId, setSelectedCampId] = useState<string>('camp-east');
  const [confirmDestroyId, setConfirmDestroyId] = useState<string | null>(null);
  const [updateBeds, setUpdateBeds] = useState<number>(6);
  const [updateStatus, setUpdateStatus] = useState<CampStatus>('ACTIVE');
  const [updateNote, setUpdateNote] = useState<string>('');
  const [editingCampId, setEditingCampId] = useState<string | null>(null);
  const [confirmReset, setConfirmReset] = useState<boolean>(false);
  const [draggingWorker, setDraggingWorker] = useState<boolean>(false);

  const fileInputRef = useRef<HTMLInputElement>(null);
  const recognitionRef = useRef<SpeechRecognitionLike | null>(null);
  const transcriptEndRef = useRef<HTMLDivElement>(null);
  const campRowRefs = useRef<Record<string, HTMLDivElement | null>>({});
  const draggingWorkerRef = useRef<boolean>(false);
  const lastPointerDownTsRef = useRef<number>(0);

  useEffect(() => {
    if (!confirmReset) return;
    const timer = window.setTimeout(() => setConfirmReset(false), 4000);
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape') setConfirmReset(false);
    };
    window.addEventListener('keydown', onKeyDown);
    return () => {
      window.clearTimeout(timer);
      window.removeEventListener('keydown', onKeyDown);
    };
  }, [confirmReset]);

  const handleResetClick = () => {
    if (confirmReset) {
      setConfirmReset(false);
      onResetDemo();
    } else {
      setConfirmReset(true);
    }
  };

  const clientToMiniMapCoords = (
    svg: SVGSVGElement,
    clientX: number,
    clientY: number
  ): Coordinates => {
    const ctm = svg.getScreenCTM();
    let rawX: number;
    let rawY: number;
    if (ctm) {
      const pt = svg.createSVGPoint();
      pt.x = clientX;
      pt.y = clientY;
      const transformed = pt.matrixTransform(ctm.inverse());
      rawX = transformed.x;
      rawY = transformed.y;
    } else {
      const rect = svg.getBoundingClientRect();
      rawX = ((clientX - rect.left) / Math.max(1, rect.width)) * 1000;
      rawY = ((clientY - rect.top) / Math.max(1, rect.height)) * 580;
    }
    return {
      x: Math.round(Math.max(24, Math.min(976, rawX))),
      y: Math.round(Math.max(24, Math.min(556, rawY))),
    };
  };

  const handleMiniMapPointerDown = (e: React.PointerEvent<SVGSVGElement>) => {
    if (e.pointerType === 'mouse' && e.button !== 0) return;
    if ((e.target as Element | null)?.closest?.('[role="button"]')) return;
    lastPointerDownTsRef.current = Date.now();
    draggingWorkerRef.current = true;
    setDraggingWorker(true);
    e.currentTarget.setPointerCapture?.(e.pointerId);
    onMoveWorker(clientToMiniMapCoords(e.currentTarget, e.clientX, e.clientY));
  };

  const handleMiniMapPointerMove = (e: React.PointerEvent<SVGSVGElement>) => {
    if (!draggingWorkerRef.current) return;
    onMoveWorker(clientToMiniMapCoords(e.currentTarget, e.clientX, e.clientY));
  };

  const handleMiniMapPointerEnd = (e: React.PointerEvent<SVGSVGElement>) => {
    if (!draggingWorkerRef.current) return;
    draggingWorkerRef.current = false;
    setDraggingWorker(false);
    if (e.currentTarget.hasPointerCapture?.(e.pointerId)) {
      e.currentTarget.releasePointerCapture(e.pointerId);
    }
  };

  const handleMiniMapClick = (e: React.MouseEvent<SVGSVGElement>) => {
    if (Date.now() - lastPointerDownTsRef.current < 400) return;
    if ((e.target as Element | null)?.closest?.('[role="button"]')) return;
    onMoveWorker(clientToMiniMapCoords(e.currentTarget, e.clientX, e.clientY));
  };

  const isOffline = operatingMode === 'FIELD_OFFLINE';

  const routing = useMemo(
    () => findBestCampRoutes(workerPos, camps, hazards, dangerWeight, 1),
    [workerPos, camps, hazards, dangerWeight]
  );

  const mapNodeById = useMemo(
    () => new Map(TACTICAL_MAP_NODES.map((n) => [n.id, n])),
    []
  );

  const activeHazards = useMemo(() => hazards.filter((h) => h.active), [hazards]);

  const safestRoutePolyline = useMemo(
    () =>
      routing.safestOptimalRoute
        ? routing.safestOptimalRoute.points.map((p) => `${p.x},${p.y}`).join(' ')
        : '',
    [routing.safestOptimalRoute]
  );

  const mapOrderedCamps = useMemo(
    () =>
      [...camps].sort(
        (a, b) => Number(a.id === selectedCampId) - Number(b.id === selectedCampId)
      ),
    [camps, selectedCampId]
  );

  const handleSelectCampFromMap = (campId: string) => {
    setSelectedCampId(campId);
    setConfirmDestroyId(null);
    campRowRefs.current[campId]?.scrollIntoView?.({ behavior: 'smooth', block: 'nearest' });
  };

  const unackAlerts = useMemo(
    () => [
      ...alerts.filter((a) => !a.acknowledged && a.severity === 'CRITICAL'),
      ...alerts.filter((a) => !a.acknowledged && a.severity !== 'CRITICAL'),
    ],
    [alerts]
  );
  const topAlert = unackAlerts[0];

  useEffect(() => {
    if (messages.length <= 1) return;
    transcriptEndRef.current?.scrollIntoView({ behavior: 'smooth' });
  }, [messages]);

  const handleSend = async (customText?: string) => {
    const query = (customText ?? input).trim();
    if (!query || sending) return;
    setSending(true);
    const imgToSend = attachedImage ?? undefined;
    const usedVoice = voiceUsed;
    setInput('');
    setAttachedImage(null);
    setVoiceUsed(false);
    try {
      await onSendMessage({ query, imageDataUrl: imgToSend, voiceUsed: usedVoice });
    } finally {
      setSending(false);
    }
  };

  const toggleVoice = () => {
    const w = window as unknown as {
      SpeechRecognition?: new () => SpeechRecognitionLike;
      webkitSpeechRecognition?: new () => SpeechRecognitionLike;
    };
    const SpeechRec = w.SpeechRecognition ?? w.webkitSpeechRecognition;
    if (!SpeechRec) return;

    if (listening && recognitionRef.current) {
      recognitionRef.current.stop();
      setListening(false);
      return;
    }

    const rec = new SpeechRec();
    rec.lang = 'en-US';
    rec.interimResults = false;
    rec.maxAlternatives = 1;
    rec.onresult = (event) => {
      const transcript = event.results[0]?.[0]?.transcript ?? '';
      if (transcript) {
        setInput((prev) => (prev ? `${prev} ${transcript}` : transcript));
        setVoiceUsed(true);
      }
    };
    rec.onerror = () => setListening(false);
    rec.onend = () => setListening(false);
    recognitionRef.current = rec;
    setListening(true);
    rec.start();
  };

  const handlePhotoUpload = (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (!file) return;
    const reader = new FileReader();
    reader.onload = () => {
      if (typeof reader.result === 'string') setAttachedImage(reader.result);
    };
    reader.readAsDataURL(file);
    e.target.value = '';
  };

  const startCampEdit = (camp: AidCamp) => {
    if (editingCampId === camp.id) {
      setEditingCampId(null);
      return;
    }
    setEditingCampId(camp.id);
    setUpdateBeds(camp.availableBeds);
    setUpdateStatus(camp.status);
    setUpdateNote('');
  };

  const submitCampUpdate = (camp: AidCamp, e: React.FormEvent) => {
    e.preventDefault();
    onSubmitFieldReport({
      campId: camp.id,
      campName: camp.name,
      workerId: 'extension-field',
      workerName: 'Side Panel Field Unit',
      reportedBeds: updateStatus === 'DESTROYED' ? 0 : Math.max(0, Math.min(200, updateBeds)),
      reportedSafety: updateStatus === 'DESTROYED' ? 1 : camp.safetyLevel,
      reportedStatus: updateStatus,
      notes: updateNote.trim() || `Field update logged for ${camp.name}.`,
      source: 'FIELD_WORKER',
    });
    setEditingCampId(null);
    setUpdateNote('');
  };

  return (
    <div className="flex h-screen flex-col overflow-hidden bg-canvas text-ink-primary">
      {/* Compact Extension Header: Zero Website/Demo Clutter */}
      <header
        className={`sticky top-0 z-40 border-b backdrop-blur-sm transition-colors duration-150 ${
          isOffline ? 'border-caution/45 bg-[#191713]/95' : 'border-hairline bg-surface/95'
        }`}
      >
        <div className="space-y-2 px-3 py-2.5">
          <div className="flex items-center justify-between gap-2">
            <div className="flex items-center gap-2">
              <CrisisMark
                className={`h-[17px] w-[17px] shrink-0 ${
                  isOffline ? 'text-caution' : 'text-ink-primary'
                }`}
              />
              <h1 className="text-[14px] font-semibold tracking-tight text-ink-primary">
                Crisis Connection
              </h1>
            </div>
            <div className="flex items-center gap-1">
              <button
                onClick={onTogglePlayDemo}
                aria-pressed={demoPlayback.running}
                title={
                  demoPlayback.running
                    ? 'Stop synchronized 1:30 feature demo'
                    : 'Play synchronized 1:30 automated feature demo'
                }
                className={`inline-flex h-7 items-center gap-1 rounded-md border px-2 text-[11px] font-semibold transition-colors ${
                  demoPlayback.running
                    ? 'border-hazard/60 bg-hazard/15 text-hazard'
                    : 'border-accent/55 bg-accent/15 text-accent hover:bg-accent/25'
                }`}
              >
                {demoPlayback.running ? <XIcon size={12} /> : <PlayIcon size={12} />}
                <span>{demoPlayback.running ? 'Stop' : 'Play demo'}</span>
              </button>
              <a
                href={FULL_COMMAND_SITE_URL}
                target="_blank"
                rel="noopener noreferrer"
                className="inline-flex items-center gap-1 rounded-md px-2 py-1 text-[11px] font-medium text-ink-secondary transition-colors hover:bg-raised hover:text-ink-primary"
                title="Open full command center website with map, mesh topology, and cloud CCTV"
              >
                <span>Full site</span>
                <ExternalLinkIcon size={12} className="text-ink-muted" />
              </a>
              <button
                onClick={handleResetClick}
                aria-label={confirmReset ? 'Confirm reset demo' : 'Reset demo'}
                title={confirmReset ? 'Click again to reset demo scenario' : 'Reset demo scenario'}
                className={`inline-flex h-7 items-center gap-1 rounded-md px-1.5 text-[11px] font-medium transition-colors ${
                  confirmReset
                    ? 'border border-caution/50 bg-caution-dim text-ink-primary'
                    : 'text-ink-secondary hover:bg-raised hover:text-ink-primary'
                }`}
              >
                <RotateCcwIcon
                  size={13}
                  className={confirmReset ? 'text-caution' : 'text-ink-muted'}
                />
                {confirmReset && <span>Reset?</span>}
              </button>
              <button
                onClick={onOpenSetup}
                aria-label="Configure Firebase and AI access"
                title="Configure Firebase credentials and check AI status"
                className="inline-flex h-7 items-center gap-1 rounded-md px-1.5 text-ink-secondary transition-colors hover:bg-raised hover:text-ink-primary"
              >
                <SettingsIcon size={13} className="text-ink-muted" />
                <span
                  className={`h-1.5 w-1.5 rounded-full ${
                    firebaseConfigured ? 'bg-safe' : 'bg-caution'
                  }`}
                />
              </button>
            </div>
          </div>

          <div className="flex items-center gap-1.5">
            <div
              data-demo-target="offline_status"
              role="group"
              aria-label="Operating mode"
              className="flex h-8 shrink-0 items-center rounded-lg border border-hairline bg-recessed p-0.5"
            >
              <button
                aria-pressed={!isOffline}
                onClick={() => onToggleMode('BASE_CAMP_ONLINE')}
                className={`flex h-7 items-center gap-1 rounded-md px-2 text-xs font-medium transition-colors ${
                  !isOffline ? 'bg-raised text-ink-primary' : 'text-ink-muted hover:text-ink-secondary'
                }`}
              >
                <span className={`h-1.5 w-1.5 rounded-full ${!isOffline ? 'bg-safe' : 'bg-ink-muted/40'}`} />
                <span>Online</span>
              </button>
              <button
                aria-pressed={isOffline}
                onClick={() => onToggleMode('FIELD_OFFLINE')}
                className={`flex h-7 items-center gap-1 rounded-md px-2 text-xs font-medium transition-colors ${
                  isOffline
                    ? 'bg-caution-dim text-ink-primary'
                    : 'text-ink-muted hover:text-ink-secondary'
                }`}
              >
                <span className={`h-1.5 w-1.5 rounded-full ${isOffline ? 'bg-caution' : 'bg-ink-muted/40'}`} />
                <span>Offline</span>
              </button>
            </div>

            <button
              onClick={onConnectBlePeer}
              disabled={bleConnecting || !bleSupported}
              title={
                !bleSupported
                  ? 'Web Bluetooth requires Chrome, Brave, or Edge'
                  : bleLastError
                    ? `Pair BLE phone peer (${bleLastError})`
                    : blePeers.length > 0
                      ? `BLE mesh active with ${blePeers.map((p) => p.callsign).join(', ')}. Click to pair another phone.`
                      : 'Pair a nearby Android or iOS phone over BLE mesh (works online and offline)'
              }
              className={`flex h-8 shrink-0 items-center gap-1 rounded-lg border px-2 text-xs font-medium transition-colors disabled:opacity-50 ${
                blePeers.length > 0
                  ? 'border-safe/40 bg-safe-dim/55 text-ink-primary hover:bg-safe-dim/75'
                  : 'border-control bg-raised text-ink-secondary hover:bg-raised-hover hover:text-ink-primary'
              }`}
            >
              <BluetoothIcon
                size={13}
                className={blePeers.length > 0 ? 'text-safe' : 'text-ink-muted'}
              />
              <span className="tabular font-mono text-[11px]">
                {bleConnecting
                  ? 'Pairing...'
                  : blePeers.length > 0
                    ? `BLE ${blePeers.length}`
                    : 'Pair BLE'}
              </span>
            </button>

            <button
              onClick={onDownloadFieldPack}
              disabled={downloadingPack}
              className="btn-primary flex h-8 min-w-0 flex-1 items-center justify-center gap-1 rounded-lg px-2 text-xs font-medium disabled:opacity-60"
            >
              {snapshot && !downloadingPack ? <CheckIcon size={13} /> : <DownloadIcon size={13} />}
              <span className="truncate">
                {downloadingPack
                  ? nanoDownloadProgress !== null
                    ? `Pack ${nanoDownloadProgress}%`
                    : 'Caching...'
                  : snapshot
                    ? 'Pack ready'
                    : 'Cache pack'}
              </span>
            </button>
          </div>
        </div>

        {/* Focused 3-Tab Navigation */}
        <nav
          aria-label="Extension workspace"
          role="tablist"
          className="grid grid-cols-3 border-t border-hairline px-3 py-1.5"
        >
          {(
            [
              { id: 'field', label: 'Field AI' },
              {
                id: 'camps',
                label: `Camps (${camps.filter((c) => c.status !== 'DESTROYED').length}/${camps.length})`,
              },
              { id: 'mesh', label: 'Mesh & Broadcast' },
            ] as Array<{ id: ExtensionTab; label: string }>
          ).map((item) => {
            const active = tab === item.id;
            return (
              <button
                key={item.id}
                role="tab"
                aria-selected={active}
                onClick={() => setTab(item.id)}
                className={`h-8 rounded-md text-xs font-medium transition-colors ${
                  active ? 'bg-raised text-ink-primary' : 'text-ink-secondary hover:text-ink-primary'
                }`}
              >
                {item.label}
              </button>
            );
          })}
        </nav>

        {/* Single-Line Emergency Alert Bar */}
        {topAlert && (
          <div
            role="alert"
            className="flex items-center justify-between gap-2 border-t border-hazard/30 bg-hazard-dim/85 px-3 py-1.5 text-xs"
          >
            <div className="flex min-w-0 items-center gap-1.5">
              <span className="h-1.5 w-1.5 shrink-0 rounded-full bg-hazard" />
              <span className="truncate font-medium text-ink-primary">{topAlert.title}</span>
            </div>
            <button
              onClick={() => onDismissAlert(topAlert.id)}
              aria-label="Dismiss alert"
              className="rounded p-1 text-ink-secondary hover:bg-ink-primary/10 hover:text-ink-primary"
            >
              <XIcon size={13} />
            </button>
          </div>
        )}
      </header>

      {/* Main Lean Side Panel Content (scrollable cleanly above bottom-docked demo bar) */}
      <main data-demo-scroll-container="true" className="flex-1 space-y-3 overflow-y-auto p-3">
        {tab === 'field' && (
          <>
            {/* Compact Triage Chat */}
            <section
              data-demo-target="offline_ai_engine"
              className="overflow-hidden rounded-xl border border-hairline bg-surface"
            >
              <div
                data-demo-target="field_ai_response"
                className="h-[290px] space-y-2.5 overflow-y-auto p-3"
                aria-live="polite"
              >
                {messages.map((msg) => {
                  const src = msg.role === 'assistant' ? cleanSourceLabel(msg.inferenceSource) : null;
                  return (
                    <div
                      key={msg.id}
                      className={`flex flex-col ${msg.role === 'user' ? 'items-end' : 'items-start'}`}
                    >
                      <div
                        className={`max-w-[92%] rounded-lg border px-3 py-2 text-xs leading-relaxed ${
                          msg.role === 'user'
                            ? 'border-accent/35 bg-raised text-ink-primary'
                            : 'border-hairline bg-recessed text-ink-primary'
                        }`}
                      >
                        {msg.imageDataUrl && (
                          <img
                            src={msg.imageDataUrl}
                            alt="Attached field photo"
                            className="mb-2 max-h-36 rounded object-cover"
                          />
                        )}
                        {msg.role === 'assistant' ? (
                          msg.text ? (
                            <FormattedText text={msg.text} />
                          ) : (
                            <span className="text-ink-muted">Generating response...</span>
                          )
                        ) : (
                          <div className="whitespace-pre-line">{msg.text}</div>
                        )}
                        {src && (
                          <div className="mt-2 border-t border-hairline pt-1.5 text-[11px] text-ink-muted">
                            <div className="flex items-center gap-1.5">
                              <span className={`h-1.5 w-1.5 shrink-0 rounded-full ${src.dot}`} />
                              <span className="font-medium text-ink-secondary">{src.label}</span>
                            </div>
                            {msg.inferenceSource === 'LOCAL_FALLBACK_ENGINE' && msg.fallbackReason && (
                              <div className="mt-0.5 text-[10px] leading-snug text-ink-muted">
                                {msg.fallbackReason}
                              </div>
                            )}
                          </div>
                        )}
                      </div>
                    </div>
                  );
                })}
                <div ref={transcriptEndRef} />
              </div>

              <div className="space-y-2 border-t border-hairline bg-recessed/70 p-2.5">
                <div className="flex flex-wrap gap-1.5">
                  {[
                    'Safest camp with open beds right now',
                    'Adult unresponsive, give CPR steps',
                    'Severe leg bleeding, tourniquet steps',
                  ].map((q) => (
                    <button
                      key={q}
                      onClick={() => handleSend(q)}
                      className="rounded-md border border-hairline bg-surface px-2 py-1 text-[11px] text-ink-secondary transition-colors hover:border-control hover:text-ink-primary"
                    >
                      {q}
                    </button>
                  ))}
                </div>

                {attachedImage && (
                  <div className="inline-flex items-center gap-2 rounded-md border border-control bg-surface p-1 pr-2">
                    <img src={attachedImage} alt="Preview" className="h-7 w-7 rounded object-cover" />
                    <span className="text-[11px] text-ink-secondary">Photo attached</span>
                    <button
                      onClick={() => setAttachedImage(null)}
                      aria-label="Remove photo"
                      className="text-ink-muted hover:text-ink-primary"
                    >
                      <XIcon size={12} />
                    </button>
                  </div>
                )}

                <div className="flex items-center gap-1.5">
                  <input
                    ref={fileInputRef}
                    type="file"
                    accept="image/*"
                    className="hidden"
                    onChange={handlePhotoUpload}
                  />
                  <button
                    onClick={() => fileInputRef.current?.click()}
                    aria-label="Attach photo"
                    className="btn-secondary flex h-9 w-9 shrink-0 items-center justify-center rounded-lg text-ink-secondary"
                  >
                    <ImageIcon size={15} />
                  </button>
                  <button
                    onClick={toggleVoice}
                    aria-label={listening ? 'Stop voice input' : 'Start voice input'}
                    className={`flex h-9 w-9 shrink-0 items-center justify-center rounded-lg border ${
                      listening
                        ? 'border-hazard bg-hazard-dim text-hazard'
                        : 'border-control bg-raised text-ink-secondary'
                    }`}
                  >
                    {listening ? <MicOffIcon size={15} /> : <MicIcon size={15} />}
                  </button>
                  <input
                    data-demo-target="field_ai_input"
                    type="text"
                    aria-label="Ask Field AI"
                    value={input}
                    onChange={(e) => setInput(e.target.value)}
                    onKeyDown={(e) => e.key === 'Enter' && handleSend()}
                    placeholder="Ask camps, beds, CPR, trauma..."
                    className="h-9 min-w-0 flex-1 rounded-lg border border-control bg-surface px-2.5 text-xs text-ink-primary placeholder:text-ink-muted"
                  />
                  <button
                    onClick={() => handleSend()}
                    disabled={sending || !input.trim()}
                    aria-label="Send query"
                    className="btn-primary flex h-9 w-9 shrink-0 items-center justify-center rounded-lg disabled:opacity-50"
                  >
                    <SendIcon size={14} />
                  </button>
                </div>
              </div>
            </section>

            {/* Offline Protocols Accordion */}
            <section
              data-demo-target="protocol_cpr"
              className="rounded-xl border border-hairline bg-surface p-3"
            >
              <div className="mb-2 flex items-center justify-between">
                <h2 className="text-xs font-semibold text-ink-primary">Offline protocols</h2>
                <span className="font-mono text-[11px] text-ink-muted">{protocols.length}</span>
              </div>
              <div className="divide-y divide-hairline overflow-hidden rounded-lg border border-hairline bg-recessed">
                {protocols.map((proto) => {
                  const expanded = expandedProtocolId === proto.id;
                  return (
                    <div key={proto.id}>
                      <button
                        aria-expanded={expanded}
                        onClick={() => setExpandedProtocolId(expanded ? '' : proto.id)}
                        className="flex w-full items-center justify-between gap-2 px-3 py-2.5 text-left text-xs hover:bg-raised/60"
                      >
                        <span className="truncate font-medium text-ink-primary">{proto.title}</span>
                        {expanded ? (
                          <ChevronUpIcon size={14} className="shrink-0 text-ink-muted" />
                        ) : (
                          <ChevronDownIcon size={14} className="shrink-0 text-ink-muted" />
                        )}
                      </button>
                      {expanded && (
                        <div className="space-y-2 border-t border-hairline bg-surface/60 px-3 py-2.5 text-xs">
                          <ol className="list-decimal space-y-1 pl-4 text-ink-primary">
                            {proto.steps.map((step, idx) => (
                              <li key={idx} className="leading-relaxed">
                                {step}
                              </li>
                            ))}
                          </ol>
                          {proto.warnings.length > 0 && (
                            <div
                              data-demo-target={
                                proto.id === 'proto-cpr' ? 'protocol_cpr_warnings' : undefined
                              }
                              className="rounded-md border border-caution/30 bg-caution-dim/60 p-2 text-[11px] text-ink-secondary"
                            >
                              {proto.warnings.join(' · ')}
                            </div>
                          )}
                        </div>
                      )}
                    </div>
                  );
                })}
              </div>
            </section>
          </>
        )}

        {tab === 'camps' && (
          <>
            {/* Compact Sector Meridian Tactical Mini-Map */}
            <section
              data-demo-target="map_overview"
              aria-label="Sector Meridian tactical mini-map"
              className="overflow-hidden rounded-xl border border-hairline bg-surface p-2"
            >
              <div className="mb-1.5 flex items-center justify-between px-1">
                <h2 className="text-xs font-semibold text-ink-primary">Sector Meridian</h2>
                <span className="tabular font-mono text-[10px] text-ink-muted">
                  Tap/drag to move · {activeHazards.length}{' '}
                  {activeHazards.length === 1 ? 'hazard' : 'hazards'}
                </span>
              </div>
              <div className="overflow-hidden rounded-lg border border-hairline bg-[#0e100f]">
                <svg
                  viewBox="0 0 1000 580"
                  onPointerDown={handleMiniMapPointerDown}
                  onPointerMove={handleMiniMapPointerMove}
                  onPointerUp={handleMiniMapPointerEnd}
                  onPointerCancel={handleMiniMapPointerEnd}
                  onClick={handleMiniMapClick}
                  role="group"
                  aria-label="Sector Meridian live tactical mini-map"
                  className={`block aspect-[1000/580] w-full touch-none select-none ${
                    draggingWorker ? 'cursor-grabbing' : 'cursor-crosshair'
                  }`}
                >
                  <defs>
                    <pattern id="extMiniGrid" width="80" height="80" patternUnits="userSpaceOnUse">
                      <path
                        d="M 80 0 L 0 0 0 80"
                        fill="none"
                        stroke="#ededeb"
                        strokeOpacity="0.035"
                        strokeWidth="1.5"
                      />
                    </pattern>
                  </defs>

                  <rect x="0" y="0" width="1000" height="580" fill="url(#extMiniGrid)" />

                  {/* Canal Hydrography */}
                  <path
                    d="M 380,558 C 440,455 465,395 500,320 C 535,245 605,170 695,22"
                    fill="none"
                    stroke="#182e3b"
                    strokeWidth="14"
                    strokeLinecap="round"
                  />

                  {/* Road Network Corridors */}
                  {TACTICAL_MAP_EDGES.map((edge) => {
                    const a = mapNodeById.get(edge.from);
                    const b = mapNodeById.get(edge.to);
                    if (!a || !b) return null;
                    const stroke =
                      edge.roadCondition === 'COMPROMISED'
                        ? '#843438'
                        : edge.roadCondition === 'FLOODED'
                          ? '#2e5d78'
                          : edge.roadCondition === 'DEBRIS'
                            ? '#806433'
                            : '#3d413d';
                    return (
                      <line
                        key={`${edge.from}-${edge.to}`}
                        x1={a.coords.x}
                        y1={a.coords.y}
                        x2={b.coords.x}
                        y2={b.coords.y}
                        stroke={stroke}
                        strokeWidth={edge.roadCondition === 'CLEAR' ? 4.5 : 4}
                        strokeDasharray={edge.roadCondition === 'CLEAR' ? undefined : '10 8'}
                        strokeLinecap="round"
                      />
                    );
                  })}

                  {/* Live Active Hazard Zones */}
                  {activeHazards.map((hz) => (
                    <g key={hz.id}>
                      <title>{`${hz.name} (Danger ${hz.dangerLevel}/10)`}</title>
                      <circle
                        cx={hz.coords.x}
                        cy={hz.coords.y}
                        r={hz.radius}
                        fill="#e5484d"
                        fillOpacity="0.14"
                        stroke="#e5484d"
                        strokeOpacity="0.58"
                        strokeWidth="2.5"
                        strokeDasharray="10 7"
                      />
                      <line
                        x1={hz.coords.x - 13}
                        y1={hz.coords.y - 13}
                        x2={hz.coords.x + 13}
                        y2={hz.coords.y + 13}
                        stroke="#e5484d"
                        strokeWidth="4.5"
                        strokeLinecap="round"
                      />
                      <line
                        x1={hz.coords.x + 13}
                        y1={hz.coords.y - 13}
                        x2={hz.coords.x - 13}
                        y2={hz.coords.y + 13}
                        stroke="#e5484d"
                        strokeWidth="4.5"
                        strokeLinecap="round"
                      />
                    </g>
                  ))}

                  {/* Live Green Safest Evacuation Path */}
                  {routing.safestOptimalRoute && safestRoutePolyline && (
                    <g>
                      <polyline
                        points={safestRoutePolyline}
                        fill="none"
                        stroke="#4cc38a"
                        strokeWidth="7"
                        strokeLinecap="round"
                        strokeLinejoin="round"
                      />
                      {routing.safestOptimalRoute.points.slice(1, -1).map((pt, idx) => (
                        <circle
                          key={`route-wp-${idx}`}
                          cx={pt.x}
                          cy={pt.y}
                          r={5.5}
                          fill="#0e100f"
                          stroke="#4cc38a"
                          strokeWidth="3"
                        />
                      ))}
                    </g>
                  )}

                  {/* Field Worker Pin */}
                  <g>
                    <title>{`Field unit (${workerPos.x}, ${workerPos.y})`}</title>
                    <circle
                      cx={workerPos.x}
                      cy={workerPos.y}
                      r={22}
                      fill="#4ea1f3"
                      fillOpacity="0.18"
                      stroke="#4ea1f3"
                      strokeOpacity="0.8"
                      strokeWidth="2.5"
                    />
                    <circle
                      cx={workerPos.x}
                      cy={workerPos.y}
                      r={10}
                      fill="#4ea1f3"
                      stroke="#ededeb"
                      strokeWidth="3.5"
                    />
                  </g>

                  {/* Clickable Live Aid Camps */}
                  {mapOrderedCamps.map((camp) => {
                    const meta = statusMeta[camp.status];
                    const isSelected = selectedCampId === camp.id;
                    const isRecommended = routing.safestOptimalRoute?.campId === camp.id;
                    const isDestroyed = camp.status === 'DESTROYED';
                    const labelText = isDestroyed
                      ? `${camp.code} OUT`
                      : `${camp.code} · ${camp.availableBeds}b`;
                    const pillW = Math.max(156, Math.round(labelText.length * 14.5 + 24));
                    const pillH = 38;
                    const labelBelow = camp.coords.y > 400;
                    const anchorX = camp.id === 'camp-east' ? camp.coords.x + 30 : camp.coords.x;
                    const pillX = Math.max(16, Math.min(984 - pillW, anchorX - pillW / 2));
                    const pillY = labelBelow ? camp.coords.y + 30 : camp.coords.y - 30 - pillH;

                    return (
                      <g
                        key={camp.id}
                        role="button"
                        tabIndex={0}
                        aria-pressed={isSelected}
                        aria-label={`${camp.name} (${camp.code}), ${
                          isDestroyed
                            ? 'Destroyed'
                            : `${camp.availableBeds} open beds, ${meta.label.toLowerCase()}`
                        }`}
                        onPointerDown={(e) => e.stopPropagation()}
                        onClick={(e) => {
                          e.stopPropagation();
                          handleSelectCampFromMap(camp.id);
                        }}
                        onKeyDown={(e) => {
                          if (e.key === 'Enter' || e.key === ' ') {
                            e.preventDefault();
                            handleSelectCampFromMap(camp.id);
                          }
                        }}
                        className="cursor-pointer"
                      >
                        <circle cx={camp.coords.x} cy={camp.coords.y} r={44} fill="transparent" />

                        {isRecommended && !isSelected && (
                          <circle
                            cx={camp.coords.x}
                            cy={camp.coords.y}
                            r={24}
                            fill="none"
                            stroke="#4cc38a"
                            strokeOpacity="0.65"
                            strokeWidth="3"
                          />
                        )}

                        {isSelected && (
                          <circle
                            cx={camp.coords.x}
                            cy={camp.coords.y}
                            r={26}
                            fill="none"
                            stroke="#4ea1f3"
                            strokeWidth="4"
                          />
                        )}

                        {isDestroyed ? (
                          <>
                            <circle
                              cx={camp.coords.x}
                              cy={camp.coords.y}
                              r={17}
                              fill={meta.fill}
                              stroke={meta.stroke}
                              strokeWidth="3.5"
                            />
                            <line
                              x1={camp.coords.x - 8}
                              y1={camp.coords.y - 8}
                              x2={camp.coords.x + 8}
                              y2={camp.coords.y + 8}
                              stroke="#e5484d"
                              strokeWidth="4.5"
                              strokeLinecap="round"
                            />
                            <line
                              x1={camp.coords.x + 8}
                              y1={camp.coords.y - 8}
                              x2={camp.coords.x - 8}
                              y2={camp.coords.y + 8}
                              stroke="#e5484d"
                              strokeWidth="4.5"
                              strokeLinecap="round"
                            />
                          </>
                        ) : (
                          <>
                            <circle
                              cx={camp.coords.x}
                              cy={camp.coords.y}
                              r={16}
                              fill={meta.fill}
                              stroke={meta.stroke}
                              strokeWidth="4.5"
                            />
                            <circle cx={camp.coords.x} cy={camp.coords.y} r={6} fill={meta.stroke} />
                          </>
                        )}

                        <rect
                          x={pillX}
                          y={pillY}
                          width={pillW}
                          height={pillH}
                          rx="8"
                          fill="#141514"
                          fillOpacity="0.94"
                          stroke={isSelected ? '#4ea1f3' : isRecommended ? '#4cc38a' : '#323532'}
                          strokeWidth={isSelected ? 2.5 : 1.75}
                        />
                        <text
                          x={pillX + pillW / 2}
                          y={pillY + 27}
                          fill={isDestroyed ? '#f3a6a8' : '#ededeb'}
                          fontSize="23"
                          fontWeight="600"
                          fontFamily="'IBM Plex Mono', monospace"
                          textAnchor="middle"
                        >
                          {labelText}
                        </text>
                      </g>
                    );
                  })}
                </svg>
              </div>
            </section>

            {/* Connected BLE Mesh Peers Strip (shown only when paired) */}
            {blePeers.length > 0 && (
              <section className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-safe/30 bg-surface px-3 py-2 text-xs">
                <div className="flex min-w-0 items-center gap-2">
                  <BluetoothIcon size={13} className="shrink-0 text-safe" />
                  <span className="truncate font-mono text-[11px] text-ink-primary">
                    BLE mesh: {blePeers.map((p) => p.callsign).join(', ')}
                  </span>
                </div>
                <div className="flex items-center gap-1.5">
                  {blePeers.map((peer) => (
                    <button
                      key={peer.id}
                      onClick={() => onDisconnectBlePeer(peer.id)}
                      title={`Disconnect ${peer.callsign}`}
                      className="rounded border border-hairline bg-recessed px-1.5 py-0.5 font-mono text-[10px] text-ink-muted hover:text-ink-primary"
                    >
                      Drop {peer.callsign}
                    </button>
                  ))}
                </div>
              </section>
            )}

            {/* Best Evacuation Route Summary */}
            <section
              data-demo-target="optimal_route"
              className="rounded-xl border border-hairline bg-surface p-3.5"
            >
              <div className="text-[11px] font-medium text-ink-muted">Best evacuation camp</div>
              {routing.safestOptimalRoute ? (
                <div className="mt-1.5 space-y-2">
                  <div className="flex items-baseline justify-between gap-2">
                    <div className="text-sm font-semibold text-ink-primary">
                      {routing.safestOptimalRoute.campName}
                    </div>
                    <span className="tabular font-mono text-xs font-medium text-safe">
                      {routing.safestOptimalRoute.etaMinutes} min
                    </span>
                  </div>
                  <div className="flex items-center gap-3 font-mono text-xs text-ink-secondary">
                    <span className="tabular">{routing.safestOptimalRoute.totalDistanceKm} km</span>
                    <span className="text-ink-muted">·</span>
                    <span className="tabular text-safe">
                      Danger {routing.safestOptimalRoute.avgDangerLevel}/10
                    </span>
                  </div>
                </div>
              ) : (
                <p className="mt-1.5 text-xs text-hazard">No operational camps with open beds.</p>
              )}
            </section>

            {/* Compact Sector Camps List with Inline Quick Actions */}
            <section
              data-demo-target="camps_list"
              className="rounded-xl border border-hairline bg-surface p-3"
            >
              <div className="mb-2 flex items-center justify-between">
                <h2 className="text-xs font-semibold text-ink-primary">Sector aid camps</h2>
                <span className="font-mono text-[11px] text-ink-muted">
                  Tap to update or report
                </span>
              </div>

              <div className="divide-y divide-hairline overflow-hidden rounded-lg border border-hairline bg-recessed">
                {camps.map((camp) => {
                  const selected = selectedCampId === camp.id;
                  const meta = statusMeta[camp.status];
                  return (
                    <div
                      key={camp.id}
                      ref={(el) => {
                        campRowRefs.current[camp.id] = el;
                      }}
                      className={selected ? 'bg-raised/60' : ''}
                    >
                      <button
                        onClick={() => {
                          setSelectedCampId(camp.id);
                          setConfirmDestroyId(null);
                        }}
                        className="flex w-full items-center justify-between gap-2 px-3 py-2.5 text-left text-xs hover:bg-raised/50"
                      >
                        <div className="min-w-0">
                          <div className="flex items-center gap-2">
                            <span className={`h-1.5 w-1.5 shrink-0 rounded-full ${meta.dot}`} />
                            <span className="truncate font-medium text-ink-primary">{camp.name}</span>
                          </div>
                          <div className="mt-0.5 pl-3.5 font-mono text-[11px] text-ink-muted">
                            {camp.code} · Safety {camp.safetyLevel}/10
                          </div>
                        </div>
                        <span
                          className={`tabular shrink-0 font-mono text-xs font-medium ${
                            camp.status === 'DESTROYED'
                              ? 'text-hazard'
                              : camp.availableBeds <= 5
                                ? 'text-caution'
                                : 'text-safe'
                          }`}
                        >
                          {camp.status === 'DESTROYED' ? 'Destroyed' : `${camp.availableBeds} beds`}
                        </span>
                      </button>

                      {selected && (
                        <div
                          data-demo-target="selected_camp_controls"
                          className="space-y-2 border-t border-hairline bg-surface/70 px-3 py-2.5 text-xs"
                        >
                          <div className="flex items-center justify-between text-[11px] text-ink-secondary">
                            <span>{camp.sector}</span>
                            <span className={meta.tone}>{meta.label}</span>
                          </div>

                          <div
                            data-demo-target="camp_destroy_control"
                            className="flex flex-wrap gap-2 rounded-md"
                          >
                            <button
                              onClick={() => startCampEdit(camp)}
                              className="btn-secondary h-8 flex-1 rounded-md px-2.5 text-xs font-medium"
                            >
                              {editingCampId === camp.id ? 'Close update' : 'Update beds'}
                            </button>

                            {camp.status !== 'DESTROYED' && !camp.isMainBase && (
                              confirmDestroyId === camp.id ? (
                                <button
                                  onClick={() => {
                                    onMarkCampDestroyed(camp.id);
                                    setConfirmDestroyId(null);
                                  }}
                                  className="btn-danger flex h-8 flex-1 items-center justify-center gap-1 rounded-md px-2.5 text-xs font-medium"
                                >
                                  <AlertOctagonIcon size={13} />
                                  <span>Confirm destroy</span>
                                </button>
                              ) : (
                                <button
                                  onClick={() => setConfirmDestroyId(camp.id)}
                                  className="btn-danger flex h-8 flex-1 items-center justify-center gap-1 rounded-md px-2.5 text-xs font-medium"
                                >
                                  <AlertOctagonIcon size={13} />
                                  <span>Report destroyed</span>
                                </button>
                              )
                            )}
                          </div>

                          {editingCampId === camp.id && (
                            <form
                              onSubmit={(e) => submitCampUpdate(camp, e)}
                              className="space-y-2 rounded-lg border border-hairline bg-recessed p-2.5"
                            >
                              <div className="grid grid-cols-2 gap-2">
                                <label className="block">
                                  <span className="mb-1 block text-[11px] text-ink-muted">
                                    Open beds
                                  </span>
                                  <input
                                    type="number"
                                    min={0}
                                    max={200}
                                    value={updateStatus === 'DESTROYED' ? 0 : updateBeds}
                                    disabled={updateStatus === 'DESTROYED'}
                                    onChange={(e) => setUpdateBeds(Number(e.target.value))}
                                    className="tabular h-8 w-full rounded border border-control bg-surface px-2 font-mono text-xs text-ink-primary"
                                  />
                                </label>
                                <label className="block">
                                  <span className="mb-1 block text-[11px] text-ink-muted">Status</span>
                                  <select
                                    value={updateStatus}
                                    onChange={(e) => setUpdateStatus(e.target.value as CampStatus)}
                                    className="h-8 w-full rounded border border-control bg-surface px-2 text-xs text-ink-primary"
                                  >
                                    <option value="ACTIVE">Active</option>
                                    <option value="OVERCROWDED">Overcrowded</option>
                                    <option value="DAMAGED">Damaged</option>
                                    <option value="DESTROYED">Destroyed</option>
                                  </select>
                                </label>
                              </div>
                              <input
                                type="text"
                                value={updateNote}
                                onChange={(e) => setUpdateNote(e.target.value)}
                                placeholder="Short field note (optional)"
                                className="h-8 w-full rounded border border-control bg-surface px-2 text-xs text-ink-primary placeholder:text-ink-muted"
                              />
                              <button
                                type="submit"
                                className="btn-primary h-8 w-full rounded-md text-xs font-medium"
                              >
                                {isOffline ? 'Save offline' : 'Save & sync'}
                              </button>
                            </form>
                          )}
                        </div>
                      )}
                    </div>
                  );
                })}
              </div>
            </section>
          </>
        )}

        {tab === 'mesh' && (
          <>
            {/* Base Camp Custom Broadcast Dispatch */}
            <section
              data-demo-target="broadcast_dispatch"
              className="rounded-xl border border-hairline bg-surface p-3"
            >
              <div className="flex items-center justify-between gap-2">
                <div className="flex items-center gap-1.5">
                  <RadioIcon size={14} className="text-accent" />
                  <h2 className="text-xs font-semibold text-ink-primary">
                    Custom Base Camp Broadcast
                  </h2>
                </div>
                <span
                  className={`font-mono text-[10px] ${
                    isOffline || !firebaseConfigured ? 'text-caution' : 'text-safe'
                  }`}
                >
                  {isOffline ? 'Online required' : firebaseConfigured ? 'Cloud live' : 'Setup Firebase'}
                </span>
              </div>
              <p className="mt-1 text-[11px] text-ink-muted">
                Sends live over the internet to all Online Android, iOS &amp; Web devices (and relays
                over BLE to nearby Offline phones).
              </p>

              {broadcastError && (
                <div className="mt-2 rounded-md border border-hazard/40 bg-hazard-dim/60 px-2.5 py-1.5 text-[11px] text-hazard">
                  {broadcastError}
                </div>
              )}

              <form
                onSubmit={async (e) => {
                  e.preventDefault();
                  const cleaned = broadcastBody.trim().slice(0, 180);
                  if (!cleaned || isOffline || broadcasting) return;
                  setBroadcastError(null);
                  setBroadcasting(true);
                  try {
                    await onSendBaseCampBroadcast({
                      title: broadcastTitle.trim() || 'Base Camp Announcement',
                      message: cleaned,
                      severity: broadcastSeverity,
                    });
                    setBroadcastBody('');
                  } catch (err) {
                    setBroadcastError(
                      err instanceof Error ? err.message : 'Unable to send broadcast.'
                    );
                  } finally {
                    setBroadcasting(false);
                  }
                }}
                className="mt-2 space-y-2"
              >
                <div className="flex items-center gap-1.5">
                  {(['INFO', 'WARNING', 'CRITICAL'] as const).map((sev) => (
                    <button
                      key={sev}
                      type="button"
                      disabled={isOffline}
                      onClick={() => setBroadcastSeverity(sev)}
                      className={`rounded border px-2 py-0.5 font-mono text-[10px] font-medium disabled:opacity-45 ${
                        broadcastSeverity === sev
                          ? sev === 'CRITICAL'
                            ? 'border-hazard/60 bg-hazard-dim/80 text-hazard'
                            : sev === 'WARNING'
                              ? 'border-caution/60 bg-caution-dim/80 text-caution'
                              : 'border-accent/60 bg-accent/15 text-accent'
                          : 'border-hairline bg-recessed text-ink-secondary'
                      }`}
                    >
                      {sev}
                    </button>
                  ))}
                </div>
                <input
                  type="text"
                  value={broadcastTitle}
                  onChange={(e) => setBroadcastTitle(e.target.value.slice(0, 48))}
                  disabled={isOffline}
                  placeholder="Announcement title"
                  className="h-8 w-full rounded-md border border-control bg-recessed px-2.5 text-xs text-ink-primary placeholder:text-ink-muted focus:border-accent focus:outline-none disabled:opacity-50"
                />
                <textarea
                  rows={2}
                  value={broadcastBody}
                  onChange={(e) => setBroadcastBody(e.target.value.slice(0, 180))}
                  disabled={isOffline}
                  placeholder="Type custom broadcast announcement..."
                  className="w-full rounded-md border border-control bg-recessed px-2.5 py-1.5 text-xs text-ink-primary placeholder:text-ink-muted focus:border-accent focus:outline-none disabled:opacity-50"
                />
                <div className="flex items-center justify-between gap-2">
                  <span className="tabular font-mono text-[10px] text-ink-muted">
                    {broadcastBody.length}/180
                  </span>
                  <button
                    type="submit"
                    disabled={isOffline || broadcasting || !broadcastBody.trim()}
                    className="btn-primary flex h-8 items-center gap-1.5 rounded-md px-3 text-xs font-medium disabled:opacity-50"
                  >
                    <SendIcon size={12} />
                    <span>{broadcasting ? 'Sending...' : 'Send broadcast'}</span>
                  </button>
                </div>
              </form>
            </section>

            {/* Collapsible Broadcast History */}
            <section
              data-demo-target="broadcast_history"
              className="rounded-xl border border-hairline bg-surface p-3"
            >
              <div
                data-demo-target="mesh_cleanup_controls"
                className="flex items-center justify-between gap-2 rounded-md"
              >
                <button
                  type="button"
                  onClick={() => setBroadcastsMinimized((v) => !v)}
                  className="flex items-center gap-1.5 text-left text-xs font-semibold text-ink-primary"
                >
                  <span>Broadcast history ({alerts.length})</span>
                </button>
                <button
                  type="button"
                  onClick={() => setBroadcastsMinimized((v) => !v)}
                  className="inline-flex items-center gap-1 rounded border border-hairline bg-recessed px-2 py-0.5 text-[10px] text-ink-secondary"
                >
                  <span>{broadcastsMinimized ? 'Expand' : 'Minimize'}</span>
                  {broadcastsMinimized ? <ChevronDownIcon size={11} /> : <ChevronUpIcon size={11} />}
                </button>
              </div>
              {broadcastsMinimized ? (
                <p className="mt-1.5 truncate text-[11px] text-ink-muted">
                  {alerts[0] ? `${alerts[0].title}: ${alerts[0].message}` : 'Minimized'}
                </p>
              ) : alerts.length === 0 ? (
                <p className="mt-1.5 text-[11px] text-ink-muted">No active broadcasts.</p>
              ) : (
                <div className="mt-2 space-y-1.5">
                  {alerts.slice(0, 4).map((al) => (
                    <div
                      key={al.id}
                      className="rounded-lg border border-hairline bg-recessed p-2 text-[11px]"
                    >
                      <div className="flex items-center justify-between gap-2">
                        <span
                          className={`font-mono text-[10px] font-semibold ${
                            al.severity === 'CRITICAL'
                              ? 'text-hazard'
                              : al.severity === 'WARNING'
                                ? 'text-caution'
                                : 'text-accent'
                          }`}
                        >
                          {al.severity}
                        </span>
                        <span className="font-mono text-[10px] text-ink-muted">
                          {new Date(al.timestamp).toLocaleTimeString()}
                        </span>
                      </div>
                      <div className="mt-0.5 font-medium text-ink-primary">{al.title}</div>
                      <div className="text-ink-secondary">{al.message}</div>
                    </div>
                  ))}
                </div>
              )}
            </section>

            {/* Nearby Mesh Chat */}
            <section className="rounded-xl border border-hairline bg-surface p-3">
              <div className="flex items-center justify-between gap-2">
                <div className="flex items-center gap-1.5">
                  <MessageSquareIcon size={14} className="text-accent" />
                  <h2 className="text-xs font-semibold text-ink-primary">Nearby mesh chat</h2>
                </div>
                {meshMessages.length > 0 && (
                  <button
                    type="button"
                    onClick={onClearMeshMessages}
                    className="rounded border border-hazard/50 bg-hazard/15 px-2 py-0.5 text-[10px] font-semibold text-hazard hover:bg-hazard/25"
                  >
                    Clear chat
                  </button>
                )}
              </div>
              <form
                data-demo-target="mesh_composer"
                onSubmit={(e) => {
                  e.preventDefault();
                  const cleaned = meshDraft.trim().slice(0, BLE_MESH_MAX_TEXT_CHARS);
                  if (!cleaned) return;
                  onSendMeshMessage(cleaned, meshUrgent ? 'CRITICAL' : 'INFO');
                  setMeshDraft('');
                  setMeshUrgent(false);
                }}
                className="mt-2 flex items-center gap-1.5"
              >
                <button
                  type="button"
                  onClick={() => setMeshUrgent((v) => !v)}
                  className={`h-8 shrink-0 rounded border px-2 font-mono text-[10px] font-semibold ${
                    meshUrgent
                      ? 'border-hazard/60 bg-hazard-dim/80 text-hazard'
                      : 'border-control bg-recessed text-ink-secondary'
                  }`}
                >
                  {meshUrgent ? 'URG' : 'INFO'}
                </button>
                <input
                  type="text"
                  value={meshDraft}
                  onChange={(e) => setMeshDraft(e.target.value.slice(0, BLE_MESH_MAX_TEXT_CHARS))}
                  placeholder={`Message nearby (${deviceCallsign})...`}
                  className="h-8 min-w-0 flex-1 rounded-md border border-control bg-recessed px-2 text-xs text-ink-primary placeholder:text-ink-muted focus:border-accent focus:outline-none"
                />
                <button
                  type="submit"
                  disabled={!meshDraft.trim()}
                  className="btn-primary flex h-8 shrink-0 items-center gap-1 rounded-md px-2.5 text-xs font-medium disabled:opacity-50"
                >
                  <SendIcon size={12} />
                </button>
              </form>
              <div
                data-demo-target="mesh_chat_feed"
                className="mt-2 max-h-[200px] space-y-1.5 overflow-y-auto rounded-lg"
              >
                {meshMessages.length === 0 ? (
                  <p className="text-[11px] text-ink-muted">No nearby mesh messages yet.</p>
                ) : (
                  meshMessages.map((msg) => (
                    <div
                      key={msg.id}
                      className="rounded-lg border border-hairline bg-recessed p-2 text-[11px]"
                    >
                      <div className="flex items-center justify-between gap-2">
                        <div className="flex items-center gap-1.5">
                          {msg.isSelf && !msg.isBroadcast && (
                            <span className="rounded bg-safe/20 px-1.5 py-0.5 font-mono text-[9px] font-bold text-safe">
                              YOU
                            </span>
                          )}
                          <span className="font-mono text-[10px] font-medium text-ink-primary">
                            {msg.sender}
                          </span>
                        </div>
                        <span className="font-mono text-[10px] text-ink-muted">
                          {new Date(msg.timestamp).toLocaleTimeString()}
                        </span>
                      </div>
                      <p className="mt-0.5 text-ink-secondary">{msg.text}</p>
                    </div>
                  ))
                )}
              </div>
            </section>
          </>
        )}
      </main>

      <DemoPlaybackBar playback={demoPlayback} onStop={onTogglePlayDemo} compact />
    </div>
  );
};
