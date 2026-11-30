import React, { useEffect, useState } from 'react';
import {
  BluetoothIcon,
  CheckIcon,
  ClapperboardIcon,
  CrisisMark,
  DownloadIcon,
  PlayIcon,
  RefreshIcon,
  RotateCcwIcon,
  SettingsIcon,
  UploadCloudIcon,
  WifiOffIcon,
  XIcon,
} from './icons';
import {
  EmergencyAlert,
  FieldPackSnapshot,
  OperatingMode,
} from '../types/crisis';
import { OnDeviceCapabilityStatus } from '../services/hybridAI';
import { BleBridgeSnapshot } from '../services/bleMeshClient';
import { WebNetworkSnapshot } from '../services/networkMonitor';

export type ActiveTab = 'map' | 'field' | 'mesh' | 'cloud';

interface TopCommandBarProps {
  activeTab: ActiveTab;
  onSelectTab: (tab: ActiveTab) => void;
  operatingMode: OperatingMode;
  onToggleMode: (mode: OperatingMode) => void;
  autoOfflineReason: string | null;
  networkSnapshot: WebNetworkSnapshot;
  onRetrySignal: () => void;
  bleState: BleBridgeSnapshot;
  onConnectBlePeer: () => void;
  onDownloadFieldPack: () => void;
  downloadingPack: boolean;
  nanoDownloadProgress: number | null;
  snapshot: FieldPackSnapshot | null;
  unsyncedReportCount: number;
  onGoToCloudSync: () => void;
  nanoStatus: OnDeviceCapabilityStatus;
  firebaseConfigured: boolean;
  activeAlerts: EmergencyAlert[];
  onDismissAlert: (id: string) => void;
  onOpenDiagnostics: () => void;
  onToggleDemoGuide: () => void;
  demoGuideOpen: boolean;
  demoPlaying: boolean;
  onTogglePlayDemo: () => void;
  onResetDemo: () => void;
}

export const TopCommandBar: React.FC<TopCommandBarProps> = ({
  activeTab,
  onSelectTab,
  operatingMode,
  onToggleMode,
  autoOfflineReason,
  networkSnapshot,
  onRetrySignal,
  bleState,
  onConnectBlePeer,
  onDownloadFieldPack,
  downloadingPack,
  nanoDownloadProgress,
  snapshot,
  unsyncedReportCount,
  onGoToCloudSync,
  nanoStatus,
  firebaseConfigured,
  activeAlerts,
  onDismissAlert,
  onOpenDiagnostics,
  onToggleDemoGuide,
  demoGuideOpen,
  demoPlaying,
  onTogglePlayDemo,
  onResetDemo,
}) => {
  const [alertIndex, setAlertIndex] = useState(0);
  const [confirmReset, setConfirmReset] = useState(false);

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
  const isOffline = operatingMode === 'FIELD_OFFLINE';
  const blePeerCount = bleState.peers.length;
  const nativeRadioActive = bleState.nativeBridgeConnected && bleState.nativeRadioState === 'poweredOn';
  const nativeRadioProblem =
    bleState.nativeBridgeConnected &&
    (bleState.nativeRadioState === 'poweredOff' || bleState.nativeRadioState === 'unauthorized');
  const bleBadgeLabel = bleState.connecting
    ? 'Pairing...'
    : blePeerCount > 0
      ? `BLE · ${blePeerCount}`
      : bleState.reconnectingCount > 0
        ? 'BLE · Reconn'
        : nativeRadioActive
          ? 'BLE · Auto'
          : nativeRadioProblem
            ? bleState.nativeRadioState === 'poweredOff'
              ? 'BLE off'
              : 'BLE perm'
            : 'Pair BLE';
  const bleBadgeTitle = bleState.lastError
    ? `Device BLE: ${bleState.lastError}`
    : nativeRadioActive
      ? blePeerCount > 0
        ? `Local macOS CoreBluetooth auto-mesh active (${blePeerCount} peer(s) connected). Click to pair an additional Web Bluetooth phone.`
        : 'Local macOS CoreBluetooth auto-mesh is advertising and scanning for nearby Android/iOS phones. Click to pair via Web Bluetooth.'
      : blePeerCount > 0
        ? `Web Bluetooth BLE mesh active with ${bleState.peers.map((p) => p.callsign).join(', ')}. Click to pair another phone.`
        : bleState.supported
          ? 'Pair a nearby Android or iOS handset over Bluetooth LE (works completely offline)'
          : 'Web Bluetooth requires Chrome, Brave, or Edge (or start npm run dev:ble-bridge on macOS)';
  const unackAlerts = activeAlerts.filter((a) => !a.acknowledged);
  const sortedAlerts = [
    ...unackAlerts.filter((a) => a.severity === 'CRITICAL'),
    ...unackAlerts.filter((a) => a.severity !== 'CRITICAL'),
  ];
  const currentAlert =
    sortedAlerts.length > 0 ? sortedAlerts[alertIndex % sortedAlerts.length] : undefined;

  const tabs: Array<{ id: ActiveTab; label: string; shortcut: string; badge?: number }> = [
    { id: 'map', label: 'Tactical map', shortcut: '1' },
    { id: 'field', label: 'Field AI', shortcut: '2' },
    { id: 'mesh', label: 'Local mesh', shortcut: '3' },
    {
      id: 'cloud',
      label: 'Cloud command',
      shortcut: '4',
      badge: unsyncedReportCount > 0 ? unsyncedReportCount : undefined,
    },
  ];

  return (
    <header
      className={`sticky top-0 z-40 border-b backdrop-blur-sm transition-colors duration-150 ease-instrument ${
        isOffline
          ? 'border-caution/45 bg-[#191713]/95'
          : 'border-hairline bg-surface/95'
      }`}
    >
      {/* Primary 56px Command Bar */}
      <div className="mx-auto flex min-h-[56px] max-w-[1600px] flex-wrap items-center justify-between gap-2.5 px-3 py-2 sm:gap-3 sm:px-4 lg:flex-nowrap lg:px-6">
        {/* Left: Brand + Primary Navigation (+ compact mobile utilities on right) */}
        <div className="flex w-full items-center justify-between gap-4 sm:w-auto sm:justify-start">
          <div className="flex items-center gap-2.5">
            <CrisisMark
              className={`h-[18px] w-[18px] shrink-0 ${
                isOffline ? 'text-caution' : 'text-ink-primary'
              }`}
            />
            <h1 className="text-[15px] font-semibold tracking-tight text-ink-primary">
              Crisis Connection
            </h1>
            {isOffline && (
              <span className="rounded border border-caution/40 bg-caution-dim px-1.5 py-0.5 font-mono text-[11px] font-medium text-caution">
                Offline
              </span>
            )}
          </div>

          {/* Mobile / Side Panel compact utility triggers aligned with brand */}
          <div className="flex items-center gap-1.5 sm:hidden">
            <button
              onClick={onTogglePlayDemo}
              aria-label={demoPlaying ? 'Stop automated demo' : 'Play 1:00 Web Command & Firebase AI Logic demo'}
              title={demoPlaying ? 'Stop automated demo' : 'Play 1:00 Web Command & Firebase AI Logic demo'}
              className={`flex h-9 items-center justify-center gap-1 rounded-lg border px-2 text-xs font-semibold transition-colors duration-150 ease-instrument ${
                demoPlaying
                  ? 'border-hazard/60 bg-hazard/15 text-hazard'
                  : 'border-accent/55 bg-accent/15 text-accent'
              }`}
            >
              {demoPlaying ? <XIcon size={14} /> : <PlayIcon size={14} />}
              <span>{demoPlaying ? 'Stop' : 'Demo'}</span>
            </button>
            <button
              onClick={handleResetClick}
              aria-label={confirmReset ? 'Confirm reset demo' : 'Reset demo'}
              title={confirmReset ? 'Tap again to reset demo scenario' : 'Reset demo scenario'}
              className={`flex h-9 items-center justify-center gap-1 rounded-lg border text-xs font-medium transition-colors duration-150 ease-instrument ${
                confirmReset
                  ? 'border-caution/60 bg-caution-dim px-2 text-ink-primary'
                  : 'btn-secondary w-9 text-ink-secondary'
              }`}
            >
              <RotateCcwIcon
                size={15}
                className={confirmReset ? 'text-caution' : 'text-ink-muted'}
              />
              {confirmReset && <span>Reset?</span>}
            </button>
            <button
              onClick={onToggleDemoGuide}
              aria-expanded={demoGuideOpen}
              aria-label="Open demo guide"
              className={`btn-secondary flex h-9 w-9 items-center justify-center rounded-lg ${
                demoGuideOpen ? 'border-strong bg-raised-hover text-ink-primary' : 'text-ink-secondary'
              }`}
              title="Open 3-minute guided walkthrough"
            >
              <ClapperboardIcon size={15} className="text-ink-muted" />
            </button>
            <button
              onClick={onOpenDiagnostics}
              aria-label="Open Firebase and AI setup"
              className="btn-secondary flex h-9 items-center gap-1.5 rounded-lg px-2.5 text-xs font-medium text-ink-secondary"
              title="Inspect Firebase AI Logic, App Check, Remote Config, and Gemini Nano 4 status"
            >
              <SettingsIcon size={15} className="text-ink-muted" />
              <span
                className={`h-1.5 w-1.5 rounded-full ${
                  firebaseConfigured || nanoStatus.availability === 'available'
                    ? 'bg-safe'
                    : 'bg-caution'
                }`}
              />
            </button>
          </div>

          <span className="hidden h-4 w-px bg-ink-primary/10 lg:block" aria-hidden="true" />

          <nav
            aria-label="Primary workspace"
            role="tablist"
            className="hidden items-center gap-1 lg:flex"
          >
            {tabs.map((tab) => {
              const active = activeTab === tab.id;
              return (
                <button
                  key={tab.id}
                  role="tab"
                  aria-selected={active}
                  title={`${tab.label} (press ${tab.shortcut})`}
                  onClick={() => onSelectTab(tab.id)}
                  className={`relative flex h-8 items-center gap-2 rounded-md px-3 text-[13px] font-medium transition-colors duration-150 ease-instrument ${
                    active
                      ? 'bg-raised text-ink-primary'
                      : 'text-ink-secondary hover:bg-raised/60 hover:text-ink-primary'
                  }`}
                >
                  <span>{tab.label}</span>
                  {tab.badge !== undefined && (
                    <span className="tabular font-mono text-[11px] font-medium text-caution">
                      {tab.badge}
                    </span>
                  )}
                  {active && (
                    <span
                      aria-hidden="true"
                      className={`absolute inset-x-3 -bottom-[13px] h-[2px] ${
                        isOffline ? 'bg-caution' : 'bg-accent'
                      }`}
                    />
                  )}
                </button>
              );
            })}
          </nav>
        </div>

        {/* Right: Mode Switch + Primary Pack Action + Desktop Utilities */}
        <div className="flex w-full items-center justify-between gap-2 sm:w-auto sm:flex-wrap sm:justify-end">
          {/* Operating Mode Segmented Control */}
          <div
            data-demo-target="offline_status"
            role="group"
            aria-label="Operating mode"
            className="flex h-9 items-center rounded-lg border border-hairline bg-recessed p-0.5 sm:h-8"
          >
            <button
              aria-pressed={!isOffline}
              onClick={() => onToggleMode('BASE_CAMP_ONLINE')}
              className={`flex h-8 items-center gap-1.5 rounded-md px-2 text-xs font-medium transition-colors duration-150 ease-instrument sm:h-7 sm:px-2.5 ${
                !isOffline
                  ? 'bg-raised text-ink-primary shadow-btn-top'
                  : 'text-ink-muted hover:text-ink-secondary'
              }`}
            >
              <span
                className={`h-1.5 w-1.5 rounded-full ${!isOffline ? 'bg-safe' : 'bg-ink-muted/40'}`}
              />
              <span>Base camp</span>
            </button>
            <button
              aria-pressed={isOffline}
              onClick={() => onToggleMode('FIELD_OFFLINE')}
              className={`flex h-8 items-center gap-1.5 rounded-md px-2 text-xs font-medium transition-colors duration-150 ease-instrument sm:h-7 sm:px-2.5 ${
                isOffline
                  ? 'bg-caution-dim text-ink-primary shadow-btn-top'
                  : 'text-ink-muted hover:text-ink-secondary'
              }`}
            >
              <span
                className={`h-1.5 w-1.5 rounded-full ${
                  isOffline ? 'bg-caution' : 'bg-ink-muted/40'
                }`}
              />
              <span>Offline</span>
            </button>
          </div>

          {/* Always-Accessible Device BLE Mesh Pill */}
          <button
            onClick={onConnectBlePeer}
            disabled={bleState.connecting || (!bleState.supported && !bleState.nativeBridgeConnected)}
            title={bleBadgeTitle}
            className={`flex h-9 shrink-0 items-center gap-1.5 rounded-lg border px-2.5 text-xs font-medium transition-colors duration-150 ease-instrument disabled:opacity-50 sm:h-8 ${
              blePeerCount > 0 || nativeRadioActive
                ? 'border-safe/45 bg-safe-dim/55 text-ink-primary hover:bg-safe-dim/75'
                : bleState.reconnectingCount > 0 || nativeRadioProblem
                  ? 'border-caution/50 bg-caution-dim/60 text-caution hover:bg-caution-dim/80'
                  : 'border-control bg-raised text-ink-secondary hover:bg-raised-hover hover:text-ink-primary'
            }`}
          >
            <BluetoothIcon
              size={14}
              className={
                blePeerCount > 0 || nativeRadioActive
                  ? 'text-safe'
                  : bleState.reconnectingCount > 0 || nativeRadioProblem
                    ? 'text-caution'
                    : 'text-ink-muted'
              }
            />
            <span className="tabular font-mono text-[11px]">{bleBadgeLabel}</span>
          </button>

          {/* Pending Conflicts Shortcut (desktop; mobile/Side Panel shows badge on Cloud command tab) */}
          {unsyncedReportCount > 0 && (
            <button
              onClick={onGoToCloudSync}
              className="btn-secondary hidden h-8 items-center gap-1.5 rounded-lg px-2.5 text-xs font-medium sm:flex"
              title="Open Cloud command to reconcile pending offline reports"
            >
              <UploadCloudIcon size={14} className="text-caution" />
              <span className="tabular">
                {isOffline
                  ? `${unsyncedReportCount} queued`
                  : `Reconcile ${unsyncedReportCount}`}
              </span>
            </button>
          )}

          {/* Primary Action: Download Field Pack */}
          <button
            onClick={onDownloadFieldPack}
            disabled={downloadingPack}
            title="Snapshot aid camps, beds, protocols, and warm up on-device Gemini Nano 4 before departing signal range"
            className="btn-primary flex h-9 flex-1 items-center justify-center gap-1.5 rounded-lg px-3 text-xs font-medium disabled:opacity-60 sm:h-8 sm:flex-none"
          >
            {snapshot && !downloadingPack ? (
              <CheckIcon size={14} />
            ) : (
              <DownloadIcon size={14} />
            )}
            <span className="tabular truncate">
              {downloadingPack
                ? nanoDownloadProgress !== null
                  ? `Nano 4 ${nanoDownloadProgress}%`
                  : 'Packing DB...'
                : snapshot
                  ? 'Refresh pack'
                  : 'Field pack'}
            </span>
          </button>

          {/* Automated Synchronized Play Demo Trigger (sm+) */}
          <button
            onClick={onTogglePlayDemo}
            aria-pressed={demoPlaying}
            className={`hidden h-8 items-center gap-1.5 rounded-lg border px-2.5 text-xs font-semibold transition-colors duration-150 ease-instrument sm:flex ${
              demoPlaying
                ? 'border-hazard/60 bg-hazard/15 text-hazard hover:bg-hazard/25'
                : 'border-accent/55 bg-accent/15 text-accent hover:bg-accent/25'
            }`}
            title={
              demoPlaying
                ? 'Stop 1:00 Web Command demo'
                : 'Play 1:00 Web Command & Firebase AI Logic demo'
            }
          >
            {demoPlaying ? <XIcon size={14} /> : <PlayIcon size={14} />}
            <span>{demoPlaying ? 'Stop demo' : 'Play demo'}</span>
          </button>

          {/* Demo Guide Trigger (sm+) */}
          <button
            onClick={onToggleDemoGuide}
            aria-expanded={demoGuideOpen}
            className={`btn-secondary hidden h-8 items-center gap-1.5 rounded-lg px-2.5 text-xs font-medium sm:flex ${
              demoGuideOpen ? 'border-strong bg-raised-hover text-ink-primary' : 'text-ink-secondary'
            }`}
            title="Open 3-minute guided walkthrough"
          >
            <ClapperboardIcon size={14} className="text-ink-muted" />
            <span>Demo guide</span>
          </button>

          {/* Reset Demo Trigger (sm+) */}
          <button
            onClick={handleResetClick}
            aria-label={confirmReset ? 'Confirm reset demo' : 'Reset demo'}
            title={confirmReset ? 'Click again to reset demo scenario' : 'Reset demo scenario'}
            className={`hidden h-8 items-center gap-1.5 rounded-lg border px-2.5 text-xs font-medium transition-colors duration-150 ease-instrument sm:flex ${
              confirmReset
                ? 'border-caution/60 bg-caution-dim text-ink-primary'
                : 'btn-secondary text-ink-secondary'
            }`}
          >
            <RotateCcwIcon
              size={14}
              className={confirmReset ? 'text-caution' : 'text-ink-muted'}
            />
            <span className={confirmReset ? '' : 'hidden xl:inline'}>
              {confirmReset ? 'Confirm reset?' : 'Reset'}
            </span>
          </button>

          {/* Diagnostics & Firebase Setup (sm+) */}
          <button
            onClick={onOpenDiagnostics}
            className="btn-secondary hidden h-8 items-center gap-1.5 rounded-lg px-2.5 text-xs font-medium text-ink-secondary sm:flex"
            title="Inspect Firebase AI Logic, App Check, Remote Config, and Gemini Nano 4 status"
          >
            <SettingsIcon size={14} className="text-ink-muted" />
            <span className="hidden xl:inline">Setup</span>
            <span
              className={`h-1.5 w-1.5 rounded-full ${
                firebaseConfigured || nanoStatus.availability === 'available'
                  ? 'bg-safe'
                  : 'bg-caution'
              }`}
            />
          </button>
        </div>
      </div>

      {/* Compact Mobile/Tablet Navigation Row */}
      <nav
        aria-label="Primary workspace mobile"
        role="tablist"
        className="scrollbar-none flex items-center gap-1 overflow-x-auto border-t border-hairline px-3 py-1.5 lg:hidden"
      >
        {tabs.map((tab) => {
          const active = activeTab === tab.id;
          return (
            <button
              key={tab.id}
              role="tab"
              aria-selected={active}
              onClick={() => onSelectTab(tab.id)}
              className={`flex h-9 shrink-0 items-center gap-1.5 rounded-md px-2.5 text-xs font-medium transition-colors duration-150 ease-instrument ${
                active
                  ? 'bg-raised text-ink-primary'
                  : 'text-ink-secondary hover:bg-raised/60 hover:text-ink-primary'
              }`}
            >
              <span>{tab.label}</span>
              {tab.badge !== undefined && (
                <span className="tabular font-mono text-[11px] text-caution">{tab.badge}</span>
              )}
            </button>
          );
        })}
      </nav>

      {/* Mobile-Parity Offline & BLE Mesh Status Strip */}
      {isOffline && (
        <div className="border-t border-caution/30 bg-[#1c1913] px-4 lg:px-6">
          <div className="mx-auto flex min-h-[34px] max-w-[1600px] flex-wrap items-center justify-between gap-2 py-1.5 text-xs">
            <div className="flex min-w-0 flex-1 items-center gap-2 text-ink-secondary">
              <WifiOffIcon size={13} className="shrink-0 text-caution" />
              <span className="font-medium text-caution">
                {autoOfflineReason ? `Auto offline · ${autoOfflineReason}` : 'Field offline mode'}
              </span>
              <span className="hidden text-ink-muted sm:inline">·</span>
              <span className="hidden truncate text-ink-secondary sm:inline">
                {blePeerCount > 0
                  ? `BLE mesh syncing with ${blePeerCount} nearby ${blePeerCount === 1 ? 'device' : 'devices'}`
                  : nativeRadioActive
                    ? 'Device CoreBluetooth auto-scanning & advertising for nearby Android/iOS phones'
                    : bleState.reconnectingCount > 0
                      ? 'Auto-reconnecting to paired BLE phone...'
                      : 'On-device AI & local cache active · pair a nearby phone over BLE for peer-to-peer sync'}
              </span>
            </div>
            <div className="flex shrink-0 items-center gap-2">
              {blePeerCount === 0 && !nativeRadioActive && bleState.supported && (
                <button
                  onClick={onConnectBlePeer}
                  disabled={bleState.connecting}
                  className="inline-flex items-center gap-1 rounded border border-safe/40 bg-safe-dim/45 px-2 py-0.5 font-mono text-[11px] font-medium text-safe hover:bg-safe-dim/65 disabled:opacity-50"
                >
                  <BluetoothIcon size={11} />
                  <span>{bleState.connecting ? 'Pairing...' : 'Pair BLE phone'}</span>
                </button>
              )}
              {!networkSnapshot.hasUsableSignal && (
                <button
                  onClick={onRetrySignal}
                  className="inline-flex items-center gap-1 rounded border border-hairline bg-recessed px-2 py-0.5 font-mono text-[11px] text-ink-secondary hover:border-control hover:text-ink-primary"
                  title="Check whether live internet signal has returned"
                >
                  <RefreshIcon size={11} />
                  <span>Check signal</span>
                </button>
              )}
            </div>
          </div>
        </div>
      )}

      {/* Single-Line Emergency Alert Strip with Alert Cycler */}
      {currentAlert && (
        <div
          role="alert"
          className={`border-t px-4 lg:px-6 ${
            currentAlert.severity === 'CRITICAL'
              ? 'border-hazard/30 bg-hazard-dim/85 text-ink-primary'
              : 'border-caution/25 bg-caution-dim/70 text-ink-primary'
          }`}
        >
          <div className="mx-auto flex h-9 max-w-[1600px] items-center justify-between gap-3 text-xs">
            <div className="flex min-w-0 flex-1 items-center gap-2">
              <span
                className={`h-2 w-2 shrink-0 rounded-full ${
                  currentAlert.severity === 'CRITICAL' ? 'bg-hazard' : 'bg-caution'
                }`}
              />
              <span className="min-w-0 truncate font-medium text-ink-primary md:shrink-0 md:overflow-visible">
                {currentAlert.title}
              </span>
              <span className="hidden min-w-0 truncate text-ink-secondary md:inline">
                {currentAlert.message}
              </span>
            </div>
            <div className="flex shrink-0 items-center gap-2">
              {sortedAlerts.length > 1 && (
                <button
                  onClick={() => setAlertIndex((i) => (i + 1) % sortedAlerts.length)}
                  className="tabular rounded px-1.5 py-0.5 font-mono text-[11px] text-ink-secondary transition-colors duration-150 hover:bg-ink-primary/10 hover:text-ink-primary"
                  title="Show next active alert"
                >
                  {(alertIndex % sortedAlerts.length) + 1}/{sortedAlerts.length} next
                </button>
              )}
              <button
                onClick={() => onDismissAlert(currentAlert.id)}
                className="flex h-7 w-7 items-center justify-center rounded text-ink-secondary transition-colors duration-150 hover:bg-ink-primary/10 hover:text-ink-primary"
                aria-label="Acknowledge alert"
                title="Acknowledge alert"
              >
                <XIcon size={14} />
              </button>
            </div>
          </div>
        </div>
      )}
    </header>
  );
};
