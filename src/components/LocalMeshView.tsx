import React, { useState } from 'react';
import {
  BatteryIcon,
  BluetoothIcon,
  ChevronDownIcon,
  ChevronUpIcon,
  ClockIcon,
  ExternalLinkIcon,
  MessageSquareIcon,
  RadioIcon,
  RefreshIcon,
  SendIcon,
  SignalIcon,
  ZapIcon,
} from './icons';
import {
  AidCamp,
  EmergencyAlert,
  MeshChatMessage,
  MeshPeer,
  MeshSyncEvent,
  OperatingMode,
} from '../types/crisis';
import {
  BLE_MESH_MAX_TEXT_CHARS,
  BleBridgeSnapshot,
  BleConnectOptions,
  BleConnectedPeer,
} from '../services/bleMeshClient';
import { AdaptiveCycleResult } from '../services/meshSync';
import { UncertaintyMeter } from './UncertaintyMeter';

interface LocalMeshViewProps {
  deviceCallsign: string;
  peers: MeshPeer[];
  syncEvents: MeshSyncEvent[];
  alerts: EmergencyAlert[];
  meshMessages: MeshChatMessage[];
  adaptiveCycle: AdaptiveCycleResult;
  secondsToNextCycle: number;
  operatingMode: OperatingMode;
  firebaseConfigured: boolean;
  camps: AidCamp[];
  onTriggerManualGossip: () => void;
  onSimulateIncomingPeerReport: () => void;
  onSendMeshMessage: (text: string, severity: 'INFO' | 'CRITICAL') => void;
  onClearMeshMessages: () => void;
  onSendBaseCampBroadcast: (params: {
    title: string;
    message: string;
    severity: 'INFO' | 'WARNING' | 'CRITICAL';
  }) => Promise<void>;
  onOpenBaseCampBroadcast: () => void;
  bleState: BleBridgeSnapshot;
  bleSupported: boolean;
  bleConnecting: boolean;
  blePeers: BleConnectedPeer[];
  bleLastError: string | null;
  onConnectBlePeer: (opts?: BleConnectOptions) => void;
  onDisconnectBlePeer: (peerId: string) => void;
  demoMinimizeBroadcasts?: boolean;
}

const regimeMeta: Record<
  AdaptiveCycleResult['regime'],
  { label: string; dot: string; tone: string }
> = {
  EMERGENCY_BURST: { label: 'Emergency burst', dot: 'bg-hazard', tone: 'text-hazard' },
  DIVERGENCE_CATCHUP: { label: 'Divergence catchup', dot: 'bg-caution', tone: 'text-caution' },
  NORMAL_PATROL: { label: 'Normal patrol', dot: 'bg-accent', tone: 'text-accent' },
  BATTERY_SAVER: { label: 'Battery saver', dot: 'bg-safe', tone: 'text-safe' },
};

export const LocalMeshView: React.FC<LocalMeshViewProps> = ({
  deviceCallsign,
  peers,
  syncEvents,
  alerts,
  meshMessages,
  adaptiveCycle,
  secondsToNextCycle,
  operatingMode,
  firebaseConfigured,
  camps,
  onTriggerManualGossip,
  onSimulateIncomingPeerReport,
  onSendMeshMessage,
  onClearMeshMessages,
  onSendBaseCampBroadcast,
  onOpenBaseCampBroadcast,
  bleState,
  bleSupported,
  bleConnecting,
  blePeers,
  bleLastError,
  onConnectBlePeer,
  onDisconnectBlePeer,
  demoMinimizeBroadcasts,
}) => {
  const [draft, setDraft] = useState('');
  const [urgent, setUrgent] = useState(false);
  const [broadcastsMinimized, setBroadcastsMinimized] = useState(false);
  const [bcTitle, setBcTitle] = useState('Base Camp Announcement');
  const [bcBody, setBcBody] = useState('');

  React.useEffect(() => {
    if (demoMinimizeBroadcasts !== undefined) {
      setBroadcastsMinimized(demoMinimizeBroadcasts);
    }
  }, [demoMinimizeBroadcasts]);
  const [bcSeverity, setBcSeverity] = useState<'INFO' | 'WARNING' | 'CRITICAL'>('WARNING');
  const [bcSending, setBcSending] = useState(false);
  const [bcError, setBcError] = useState<string | null>(null);
  const regime = regimeMeta[adaptiveCycle.regime];

  const handleSend = (text: string) => {
    const cleaned = text.trim().slice(0, BLE_MESH_MAX_TEXT_CHARS);
    if (!cleaned) return;
    onSendMeshMessage(cleaned, urgent ? 'CRITICAL' : 'INFO');
    setDraft('');
    setUrgent(false);
  };

  const openSecondDeviceTab = () => {
    window.open(window.location.href, '_blank', 'noopener');
  };

  return (
    <div className="grid grid-cols-1 gap-4 xl:grid-cols-12">
      {/* Left 7 Columns: Adaptive Cycle Engine, Peer Topology Schematic, Handsets */}
      <div className="flex flex-col gap-4 xl:col-span-7">
        {/* Adaptive X-Cycle Engine */}
        <section className="rounded-xl border border-hairline bg-surface p-4">
          <div className="flex flex-wrap items-start justify-between gap-4">
            <div className="min-w-0 flex-1">
              <div className="flex flex-wrap items-center gap-2.5">
                <h2 className="text-sm font-semibold text-ink-primary">
                  Adaptive peer mesh sync
                </h2>
                <span className="inline-flex items-center gap-1.5 text-xs font-medium">
                  <span className={`h-1.5 w-1.5 rounded-full ${regime.dot}`} />
                  <span className={regime.tone}>{regime.label}</span>
                </span>
              </div>
              <p className="mt-1 text-xs leading-relaxed text-ink-secondary">
                {adaptiveCycle.reason}
              </p>
            </div>

            <div className="grid grid-cols-2 divide-x divide-hairline rounded-lg border border-hairline bg-recessed">
              <div className="px-3.5 py-2 text-right">
                <div className="text-[11px] text-ink-muted">Cycle X</div>
                <div className="tabular mt-0.5 font-mono text-base font-medium text-ink-primary">
                  {adaptiveCycle.cycleSec} s
                </div>
              </div>
              <div className="px-3.5 py-2 text-right">
                <div className="text-[11px] text-ink-muted">Next sync</div>
                <div className="tabular mt-0.5 font-mono text-base font-medium text-safe">
                  {secondsToNextCycle} s
                </div>
              </div>
            </div>
          </div>

          <div className="mt-4 flex flex-wrap items-center gap-2">
            <button
              onClick={onTriggerManualGossip}
              className="btn-primary flex h-10 w-full items-center justify-center gap-1.5 rounded-lg px-3.5 text-xs font-medium sm:h-9 sm:w-auto"
            >
              <RefreshIcon size={14} />
              <span>Run mesh gossip</span>
            </button>
            <button
              onClick={onSimulateIncomingPeerReport}
              className="btn-secondary flex h-10 w-full items-center justify-center gap-1.5 rounded-lg px-3.5 text-xs font-medium sm:h-9 sm:w-auto"
            >
              <ZapIcon size={14} className="text-ink-muted" />
              <span>Simulate peer update</span>
            </button>
            <button
              onClick={openSecondDeviceTab}
              className="btn-secondary flex h-10 w-full items-center justify-center gap-1.5 rounded-lg px-3.5 text-xs font-medium sm:h-9 sm:w-auto"
              title="Opens a second browser tab linked over BroadcastChannel for live multi-handset offline sync"
            >
              <ExternalLinkIcon size={14} className="text-ink-muted" />
              <span>Open 2nd handset tab</span>
            </button>
            <button
              onClick={() => onConnectBlePeer()}
              disabled={bleConnecting || !bleSupported}
              className={`flex h-10 w-full items-center justify-center gap-1.5 rounded-lg border px-3.5 text-xs font-medium transition-colors disabled:opacity-50 sm:h-9 sm:w-auto ${
                blePeers.length > 0 || (bleState.nativeBridgeConnected && bleState.nativeRadioState === 'poweredOn')
                  ? 'border-safe/40 bg-safe-dim/55 text-ink-primary hover:bg-safe-dim/75'
                  : 'border-control bg-raised text-ink-secondary hover:bg-raised-hover hover:text-ink-primary'
              }`}
              title={
                !bleSupported
                  ? 'Web Bluetooth is unavailable in this browser (use Chrome, Brave, or Edge)'
                  : 'Pair a nearby Android or iOS handset running Crisis Connection BLE Mesh'
              }
            >
              <BluetoothIcon
                size={14}
                className={
                  blePeers.length > 0 || (bleState.nativeBridgeConnected && bleState.nativeRadioState === 'poweredOn')
                    ? 'text-safe'
                    : 'text-ink-muted'
                }
              />
              <span>
                {bleConnecting
                  ? 'Pairing BLE...'
                  : blePeers.length > 0
                    ? `Pair BLE (${blePeers.length} connected)`
                    : 'Pair BLE'}
              </span>
            </button>
            {bleSupported && (
              <button
                onClick={() => onConnectBlePeer({ acceptAllFallback: true })}
                disabled={bleConnecting}
                className="btn-secondary flex h-10 w-full items-center justify-center gap-1.5 rounded-lg px-3 text-xs font-medium disabled:opacity-50 sm:h-9 sm:w-auto"
                title="Show all nearby BLE devices if a phone is hidden by the OS 128-bit UUID filter"
              >
                <span>Scan all BLE</span>
              </button>
            )}
          </div>
          {bleState.nativeBridgeConnected && (
            <div className="mt-2.5 flex flex-wrap items-center justify-between gap-2 rounded-lg border border-safe/30 bg-safe-dim/30 px-3 py-2 text-[11px]">
              <span className="inline-flex items-center gap-1.5 font-mono text-safe">
                <span className="h-1.5 w-1.5 rounded-full bg-safe" />
                {bleState.nativeRadioState === 'poweredOn'
                  ? `Localhost macOS CoreBluetooth Auto-Mesh active${bleState.isAdvertising ? ' · Advertising' : ''}${bleState.isScanning ? ' · Scanning' : ''}`
                  : `Localhost BLE bridge connected (radio: ${bleState.nativeRadioState})`}
              </span>
              {bleState.lastEvent && (
                <span className="truncate font-mono text-ink-secondary">{bleState.lastEvent}</span>
              )}
            </div>
          )}
          {!bleState.nativeBridgeConnected && bleState.reconnectingCount > 0 && (
            <p className="mt-2 font-mono text-[11px] text-caution">
              Auto-reconnecting to {bleState.reconnectingCount} paired BLE handset(s)...
            </p>
          )}
          {bleLastError && (
            <p className="mt-2 text-[11px] text-caution">{bleLastError}</p>
          )}
          {blePeers.length > 0 && (
            <div className="mt-2.5 flex flex-wrap items-center gap-2 border-t border-hairline pt-2.5 text-xs">
              <span className="inline-flex items-center gap-1.5 font-mono text-[11px] text-safe">
                <span className="h-1.5 w-1.5 rounded-full bg-safe" />
                BLE mesh active ({blePeers.length})
              </span>
              {blePeers.map((bp) => (
                <span
                  key={bp.id}
                  className="inline-flex items-center gap-1.5 rounded-md border border-hairline bg-recessed px-2 py-0.5 font-mono text-[11px] text-ink-secondary"
                >
                  <span>{bp.callsign}</span>
                  <span className="text-[10px] text-accent">
                    {bp.transport === 'native_ble' ? 'CoreBLE' : 'WebBLE'}
                  </span>
                  <span className="text-ink-muted">
                    rx {bp.packetsReceived} / tx {bp.packetsSent}
                  </span>
                  {bp.transport !== 'native_ble' && (
                    <button
                      onClick={() => onDisconnectBlePeer(bp.id)}
                      className="text-ink-muted hover:text-ink-primary"
                      title={`Disconnect ${bp.callsign}`}
                    >
                      x
                    </button>
                  )}
                </span>
              ))}
            </div>
          )}
        </section>

        {/* Peer Topology Schematic */}
        <section
          data-demo-target="mesh_topology"
          className="overflow-hidden rounded-xl border border-hairline bg-surface"
        >
          <div className="flex flex-wrap items-center justify-between gap-2 border-b border-hairline px-4 py-3 text-xs">
            <div className="flex items-center gap-2">
              <h3 className="font-semibold text-ink-primary">Handset mesh topology</h3>
              <span className="tabular font-mono text-[11px] text-ink-muted">
                {peers.length + 1} nodes ·{' '}
                {operatingMode === 'FIELD_OFFLINE' ? 'No cloud uplink' : 'Cloud and mesh'}
                {blePeers.length > 0 ? ` · BLE ${blePeers.length}` : ''}
              </span>
            </div>
            <span className="font-mono text-[11px] text-ink-secondary">
              Unit {deviceCallsign}
            </span>
          </div>

          <div className="bg-[#0e100f] p-3">
            <svg
              viewBox="0 0 680 300"
              role="img"
              aria-label="Local peer handset mesh topology"
              className="aspect-[680/300] w-full rounded-lg border border-hairline sm:aspect-auto sm:h-[272px]"
            >
              <defs>
                <pattern id="meshGrid" width="32" height="32" patternUnits="userSpaceOnUse">
                  <path
                    d="M 32 0 L 0 0 0 32"
                    fill="none"
                    stroke="#ededeb"
                    strokeOpacity="0.035"
                    strokeWidth="1"
                  />
                </pattern>
              </defs>

              <rect width="680" height="300" fill="url(#meshGrid)" />

              {peers.map((peer, idx) => {
                const positions = [
                  { x: 135, y: 76 },
                  { x: 545, y: 76 },
                  { x: 155, y: 230 },
                  { x: 525, y: 230 },
                ];
                const pt = positions[idx % positions.length];
                const midX = (340 + pt.x) / 2;
                const midY = (150 + pt.y) / 2;
                const isLive = Boolean(peer.isLiveTab || peer.isBlePeer);
                const linkColor = isLive ? '#4cc38a' : '#4ea1f3';

                return (
                  <g key={peer.id}>
                    <line
                      x1={340}
                      y1={150}
                      x2={pt.x}
                      y2={pt.y}
                      stroke={linkColor}
                      strokeOpacity={isLive ? 0.75 : 0.45}
                      strokeWidth={isLive ? 2 : 1.5}
                      strokeDasharray="5 4"
                    />
                    <rect
                      x={midX - 28}
                      y={midY - 9}
                      width="56"
                      height="17"
                      rx="3"
                      fill="#141514"
                      stroke="#2c2e2c"
                    />
                    <text
                      x={midX}
                      y={midY + 3}
                      fill="#a5a7a4"
                      fontSize="9"
                      fontFamily="'IBM Plex Mono', monospace"
                      textAnchor="middle"
                    >
                      {peer.isBlePeer ? 'BLE GATT' : `${peer.signalStrength}% RSSI`}
                    </text>

                    <rect
                      x={pt.x - 62}
                      y={pt.y - 26}
                      width="124"
                      height="52"
                      rx="6"
                      fill="#171817"
                      stroke={isLive ? '#4cc38a' : '#353835'}
                      strokeWidth="1.5"
                    />
                    <text
                      x={pt.x}
                      y={pt.y - 6}
                      fill="#ededeb"
                      fontSize="11"
                      fontWeight="600"
                      fontFamily="'IBM Plex Mono', monospace"
                      textAnchor="middle"
                    >
                      {peer.callsign}
                    </text>
                    <text
                      x={pt.x}
                      y={pt.y + 8}
                      fill="#a5a7a4"
                      fontSize="9.5"
                      textAnchor="middle"
                    >
                      {peer.isBlePeer ? 'BLE phone peer' : peer.isLiveTab ? 'Live tab handset' : peer.role}
                    </text>
                    <text
                      x={pt.x}
                      y={pt.y + 20}
                      fill="#828581"
                      fontSize="8.5"
                      fontFamily="'IBM Plex Mono', monospace"
                      textAnchor="middle"
                    >
                      v{peer.dbVersion} · {peer.batteryPct}% bat
                    </text>
                  </g>
                );
              })}

              {/* Center Node: This Handset */}
              <g>
                <circle
                  cx={340}
                  cy={150}
                  r={64}
                  fill="none"
                  stroke="#4ea1f3"
                  strokeOpacity="0.22"
                  strokeWidth="1"
                  strokeDasharray="3 4"
                />
                <rect
                  x={272}
                  y={120}
                  width="136"
                  height="60"
                  rx="8"
                  fill="#17202a"
                  stroke="#4ea1f3"
                  strokeWidth="1.75"
                />
                <text
                  x={340}
                  y={142}
                  fill="#ededeb"
                  fontSize="12"
                  fontWeight="600"
                  fontFamily="'IBM Plex Mono', monospace"
                  textAnchor="middle"
                >
                  {deviceCallsign}
                </text>
                <text x={340} y={157} fill="#a5a7a4" fontSize="9.5" textAnchor="middle">
                  This handset · Nano 4
                </text>
                <text
                  x={340}
                  y={170}
                  fill="#8cbef2"
                  fontSize="8.5"
                  fontFamily="'IBM Plex Mono', monospace"
                  textAnchor="middle"
                >
                  {camps.length} camps cached
                </text>
              </g>
            </svg>
          </div>
        </section>

        {/* Nearby Peer Handsets */}
        <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
          {peers.map((peer) => (
            <div
              key={peer.id}
              className="rounded-xl border border-hairline bg-surface p-3.5 text-xs"
            >
              <div className="flex items-center justify-between gap-2">
                <span className="font-mono font-medium text-ink-primary">{peer.callsign}</span>
                <span className="tabular font-mono text-[11px] text-ink-muted">
                  v{peer.dbVersion}
                </span>
              </div>
              <div className="mt-1 truncate text-xs text-ink-secondary">{peer.role}</div>
              <div className="mt-3 flex items-center justify-between border-t border-hairline pt-2.5 font-mono text-[11px] text-ink-secondary">
                <span className="tabular inline-flex items-center gap-1">
                  <SignalIcon size={12} className="text-ink-muted" />
                  {peer.signalStrength}%
                </span>
                <span className="tabular inline-flex items-center gap-1">
                  <BatteryIcon
                    size={12}
                    className={peer.batteryPct < 35 ? 'text-caution' : 'text-ink-muted'}
                  />
                  {peer.batteryPct}%
                </span>
                <span className="tabular text-ink-muted">{peer.pendingUpdates} diff</span>
              </div>
            </div>
          ))}
        </div>
      </div>

      {/* Right 5 Columns: Base Camp Broadcasts + Nearby Mesh Messaging + Gossip Ledger + Lamport Version Vector */}
      <div className="flex flex-col gap-4 xl:col-span-5">
        <section
          data-demo-target="mesh_cleanup_controls"
          className="rounded-xl border border-hairline bg-surface p-4"
        >
          <div className="flex items-center justify-between gap-2">
            <button
              type="button"
              onClick={() => setBroadcastsMinimized((v) => !v)}
              className="flex min-w-0 items-center gap-2 text-left"
            >
              <RadioIcon size={15} className="shrink-0 text-accent" />
              <h3 className="truncate text-sm font-semibold text-ink-primary">
                Base Camp Broadcasts
              </h3>
              {alerts.length > 0 && (
                <span className="rounded border border-hairline bg-recessed px-1.5 py-0.5 font-mono text-[10px] text-ink-secondary">
                  {alerts.length}
                </span>
              )}
            </button>
            <div className="flex shrink-0 items-center gap-2">
              {operatingMode === 'BASE_CAMP_ONLINE' && (
                <button
                  type="button"
                  onClick={onOpenBaseCampBroadcast}
                  className="font-mono text-[11px] text-accent hover:underline"
                >
                  Dispatch →
                </button>
              )}
              <button
                type="button"
                onClick={() => setBroadcastsMinimized((v) => !v)}
                className="inline-flex items-center gap-1 rounded-md border border-hairline bg-recessed px-2 py-0.5 text-[11px] text-ink-secondary hover:text-ink-primary"
              >
                <span>{broadcastsMinimized ? 'Expand' : 'Minimize'}</span>
                {broadcastsMinimized ? <ChevronDownIcon size={12} /> : <ChevronUpIcon size={12} />}
              </button>
            </div>
          </div>

          {broadcastsMinimized ? (
            <p className="mt-2 truncate text-xs text-ink-muted">
              {alerts.length > 0
                ? `${alerts[0].title}: ${alerts[0].message}`
                : 'Minimized · No active Base Camp broadcasts'}
            </p>
          ) : (
            <>
              {operatingMode === 'BASE_CAMP_ONLINE' && (
                <form
                  onSubmit={async (e) => {
                    e.preventDefault();
                    const cleaned = bcBody.trim().slice(0, 180);
                    if (!cleaned || bcSending) return;
                    setBcError(null);
                    setBcSending(true);
                    try {
                      await onSendBaseCampBroadcast({
                        title: bcTitle.trim() || 'Base Camp Announcement',
                        message: cleaned,
                        severity: bcSeverity,
                      });
                      setBcBody('');
                    } catch (err) {
                      setBcError(
                        err instanceof Error ? err.message : 'Unable to send broadcast.'
                      );
                    } finally {
                      setBcSending(false);
                    }
                  }}
                  className="mt-2.5 space-y-2 rounded-lg border border-hairline bg-recessed p-2.5"
                >
                  <div className="flex items-center justify-between gap-2">
                    <div className="flex items-center gap-1.5">
                      {(['INFO', 'WARNING', 'CRITICAL'] as const).map((sev) => (
                        <button
                          key={sev}
                          type="button"
                          onClick={() => setBcSeverity(sev)}
                          className={`rounded border px-2 py-0.5 font-mono text-[10px] font-medium ${
                            bcSeverity === sev
                              ? sev === 'CRITICAL'
                                ? 'border-hazard/60 bg-hazard-dim/80 text-hazard'
                                : sev === 'WARNING'
                                  ? 'border-caution/60 bg-caution-dim/80 text-caution'
                                  : 'border-accent/60 bg-accent/15 text-accent'
                              : 'border-hairline bg-surface text-ink-secondary'
                          }`}
                        >
                          {sev}
                        </button>
                      ))}
                    </div>
                    <span className={`font-mono text-[10px] ${firebaseConfigured ? 'text-safe' : 'text-caution'}`}>
                      {firebaseConfigured ? 'Internet live' : 'Cloud not configured'}
                    </span>
                  </div>
                  {bcError && (
                    <p className="text-[11px] text-hazard">{bcError}</p>
                  )}
                  <input
                    type="text"
                    value={bcTitle}
                    onChange={(e) => setBcTitle(e.target.value.slice(0, 48))}
                    placeholder="Custom announcement title"
                    className="h-8 w-full rounded-md border border-control bg-surface px-2.5 text-xs text-ink-primary placeholder:text-ink-muted focus:border-accent focus:outline-none"
                  />
                  <div className="flex items-center gap-2">
                    <input
                      type="text"
                      value={bcBody}
                      onChange={(e) => setBcBody(e.target.value.slice(0, 180))}
                      placeholder="Send custom broadcast to all internet-connected devices..."
                      className="h-8 min-w-0 flex-1 rounded-md border border-control bg-surface px-2.5 text-xs text-ink-primary placeholder:text-ink-muted focus:border-accent focus:outline-none"
                    />
                    <button
                      type="submit"
                      disabled={bcSending || !bcBody.trim()}
                      className="btn-primary flex h-8 shrink-0 items-center gap-1.5 rounded-md px-3 text-xs font-medium disabled:opacity-50"
                    >
                      <SendIcon size={12} />
                      <span>{bcSending ? 'Sending...' : 'Broadcast'}</span>
                    </button>
                  </div>
                </form>
              )}

              {alerts.length === 0 ? (
                <p className="mt-2 text-xs text-ink-muted">No active Base Camp broadcasts.</p>
              ) : (
                <div className="mt-2.5 max-h-[200px] space-y-2 overflow-y-auto">
                  {alerts.slice(0, 5).map((al) => (
                    <div
                      key={al.id}
                      className={`rounded-lg border bg-recessed p-2.5 text-xs ${
                        al.severity === 'CRITICAL' ? 'border-hazard/40' : 'border-hairline'
                      }`}
                    >
                      <div className="flex items-center justify-between gap-2">
                        <span
                          className={`rounded px-1.5 py-0.5 font-mono text-[10px] font-semibold ${
                            al.severity === 'CRITICAL'
                              ? 'bg-hazard/15 text-hazard'
                              : al.severity === 'WARNING'
                                ? 'bg-caution/15 text-caution'
                                : 'bg-accent/15 text-accent'
                          }`}
                        >
                          {al.severity}
                        </span>
                        <span className="font-mono text-[10px] text-ink-muted">
                          {new Date(al.timestamp).toLocaleTimeString()}
                        </span>
                      </div>
                      <div className="mt-1 font-medium text-ink-primary">{al.title}</div>
                      <p className="mt-0.5 leading-relaxed text-ink-secondary">{al.message}</p>
                    </div>
                  ))}
                </div>
              )}
            </>
          )}
        </section>

        <section className="rounded-xl border border-hairline bg-surface p-4">
          <div className="flex items-center justify-between gap-2">
            <div className="flex items-center gap-2">
              <MessageSquareIcon size={15} className="text-accent" />
              <h3 className="text-sm font-semibold text-ink-primary">Nearby mesh messaging</h3>
            </div>
            <div className="flex items-center gap-2">
              <span className="font-mono text-[11px] text-ink-muted">
                {blePeers.length > 0 ? `BLE (${blePeers.length}) + tabs` : 'BLE + local tabs'}
              </span>
              {meshMessages.length > 0 && (
                <button
                  type="button"
                  onClick={onClearMeshMessages}
                  className="rounded-md border border-hazard/55 bg-hazard/15 px-2.5 py-1 text-[11px] font-semibold text-hazard hover:bg-hazard/25"
                >
                  Clear chat
                </button>
              )}
            </div>
          </div>
          <p className="mt-1 text-xs text-ink-muted">
            Send short peer-to-peer updates to nearby Android, iOS, or browser handsets (works
            offline and online, up to 3 hops).
          </p>

          <div className="mt-2.5 flex flex-wrap items-center gap-1.5">
            {(['Need medical backup', 'Route clear ahead', 'Holding at safe camp'] as const).map(
              (preset) => (
                <button
                  key={preset}
                  type="button"
                  onClick={() => handleSend(preset)}
                  className="rounded-md border border-hairline bg-recessed px-2 py-1 text-[11px] text-ink-secondary hover:border-control hover:text-ink-primary"
                >
                  {preset}
                </button>
              )
            )}
          </div>

          <form
            data-demo-target="mesh_composer"
            onSubmit={(e) => {
              e.preventDefault();
              handleSend(draft);
            }}
            className="mt-2.5 flex flex-col gap-2 rounded-lg"
          >
            <div className="flex items-center gap-2">
              <button
                type="button"
                onClick={() => setUrgent((v) => !v)}
                className={`h-9 shrink-0 rounded-lg border px-2.5 font-mono text-[11px] font-medium transition-colors ${
                  urgent
                    ? 'border-hazard/60 bg-hazard-dim/80 text-hazard'
                    : 'border-control bg-recessed text-ink-secondary hover:text-ink-primary'
                }`}
              >
                {urgent ? 'URGENT' : 'INFO'}
              </button>
              <input
                type="text"
                value={draft}
                onChange={(e) => setDraft(e.target.value.slice(0, BLE_MESH_MAX_TEXT_CHARS))}
                placeholder="Message nearby responders (max 96 chars)..."
                className="h-9 min-w-0 flex-1 rounded-lg border border-control bg-recessed px-3 text-xs text-ink-primary placeholder:text-ink-muted focus:border-accent focus:outline-none"
              />
              <button
                type="submit"
                disabled={!draft.trim()}
                className="btn-primary flex h-9 shrink-0 items-center gap-1.5 rounded-lg px-3 text-xs font-medium disabled:opacity-50"
              >
                <SendIcon size={13} />
                <span>Send</span>
              </button>
            </div>
            <div className="flex items-center justify-between text-[11px] text-ink-muted">
              <span>Unit {deviceCallsign}</span>
              <span className="tabular font-mono">
                {draft.length}/{BLE_MESH_MAX_TEXT_CHARS}
              </span>
            </div>
          </form>

          <div
            data-demo-target="mesh_chat_feed"
            aria-live="polite"
            className="mt-3 max-h-[240px] overflow-y-auto rounded-lg border border-hairline bg-recessed"
          >
            {meshMessages.length === 0 ? (
              <p className="p-3.5 text-xs text-ink-secondary">
                No nearby mesh messages yet. Pair a BLE handset or open a second tab to exchange live
                field messages.
              </p>
            ) : (
              <div className="divide-y divide-hairline">
                {meshMessages.map((msg) => (
                  <div key={msg.id} className="p-3 text-xs">
                    <div className="flex items-center justify-between gap-2">
                      <div className="flex min-w-0 items-center gap-1.5">
                        {msg.isSelf && !msg.isBroadcast && (
                          <span className="shrink-0 rounded bg-safe/20 px-1.5 py-0.5 font-mono text-[10px] font-bold text-safe">
                            YOU
                          </span>
                        )}
                        <span
                          className={`truncate font-mono text-[11px] font-medium ${
                            msg.severity === 'CRITICAL'
                              ? 'text-hazard'
                              : msg.isBroadcast
                                ? 'text-caution'
                                : msg.isSelf
                                  ? 'text-safe'
                                  : 'text-accent'
                          }`}
                        >
                          {msg.isBroadcast ? `BROADCAST · ${msg.sender}` : msg.sender}
                        </span>
                      </div>
                      <span className="shrink-0 font-mono text-[10px] text-ink-muted">
                        {new Date(msg.timestamp).toLocaleTimeString()}
                      </span>
                    </div>
                    <p className="mt-1 leading-relaxed text-ink-primary">{msg.text}</p>
                    <div className="mt-1 font-mono text-[10px] text-ink-muted">
                      {msg.severity} ·{' '}
                      {msg.channel === 'BLE_MESH'
                        ? `BLE mesh (${msg.hops} hops)`
                        : msg.channel === 'BASE_CAMP_CLOUD'
                          ? 'Base Camp Cloud'
                          : 'Local mesh tab'}
                    </div>
                  </div>
                ))}
              </div>
            )}
          </div>
        </section>

        <section className="rounded-xl border border-hairline bg-surface p-4">
          <div className="mb-3 flex items-center justify-between">
            <h3 className="text-sm font-semibold text-ink-primary">Peer gossip ledger</h3>
            <span className="tabular font-mono text-[11px] text-ink-muted">
              {syncEvents.length} events
            </span>
          </div>

          <div
            aria-live="polite"
            className="max-h-[360px] overflow-y-auto rounded-lg border border-hairline bg-recessed"
          >
            {syncEvents.length === 0 ? (
              <p className="p-4 text-xs text-ink-secondary">
                Waiting for the next sync cycle. Run mesh gossip now or open a second handset tab to test peer relay.
              </p>
            ) : (
              <div className="divide-y divide-hairline">
                {syncEvents.map((ev) => (
                  <div key={ev.id} className="p-3 text-xs">
                    <div className="flex items-center justify-between gap-2">
                      <span className="font-mono text-[11px] font-medium text-ink-primary">
                        {ev.fromPeer} ⇄ {ev.toPeer}
                      </span>
                      <span className="font-mono text-[11px] text-ink-muted">
                        {ev.channel === 'BLE_MESH'
                          ? 'BLE mesh'
                          : ev.channel === 'BROADCAST_CHANNEL'
                            ? 'Live tab'
                            : 'Mesh relay'}
                      </span>
                    </div>
                    <p className="mt-1 leading-relaxed text-ink-secondary">{ev.summary}</p>
                    <div className="mt-2 flex items-center justify-between font-mono text-[11px] text-ink-muted">
                      <span className="tabular inline-flex items-center gap-1">
                        <ClockIcon size={12} />
                        {new Date(ev.timestamp).toLocaleTimeString()}
                      </span>
                      <span className="tabular">
                        X={ev.cycleIntervalSec} s · {ev.recordsExchanged} rec
                      </span>
                    </div>
                  </div>
                ))}
              </div>
            )}
          </div>
        </section>

        {/* Local Lamport Version Vector */}
        <section
          data-demo-target="mesh_ledger"
          className="rounded-xl border border-hairline bg-surface p-4"
        >
          <div className="mb-3 flex items-center justify-between">
            <h3 className="text-sm font-semibold text-ink-primary">Lamport version vector</h3>
            <span className="text-xs text-ink-muted">Staleness check</span>
          </div>

          <div className="divide-y divide-hairline overflow-hidden rounded-lg border border-hairline bg-recessed text-xs">
            {camps.map((c) => (
              <div
                key={c.id}
                className="flex items-center justify-between gap-3 px-3 py-2.5"
              >
                <div className="min-w-0 truncate">
                  <span className="font-mono text-[11px] text-ink-muted">{c.code}</span>{' '}
                  <span className="font-medium text-ink-primary">{c.name}</span>
                </div>
                <div className="flex shrink-0 items-center gap-3">
                  <span className="tabular font-mono text-[11px] text-ink-muted">
                    v{c.version}
                  </span>
                  <UncertaintyMeter value={c.uncertaintyScore} compact />
                </div>
              </div>
            ))}
          </div>
        </section>
      </div>
    </div>
  );
};
