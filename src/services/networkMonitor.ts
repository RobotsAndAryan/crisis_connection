export type SignalQuality = 'NONE' | 'UNSTABLE' | 'GOOD';

export interface WebNetworkSnapshot {
  navigatorOnline: boolean;
  hasUsableSignal: boolean;
  signalQuality: SignalQuality;
  signalDetail: string | null;
  latencyMs: number | null;
  effectiveType?: string | null;
  checkedAt: number;
}

export interface OfflineModeState {
  offlineMode: boolean;
  manualOffline: boolean;
  autoOfflineReason: string | null;
}

export type SwitchToOnlineDecision =
  | { kind: 'allowed'; nextState: OfflineModeState }
  | { kind: 'blocked'; reason: string }
  | { kind: 'warn_unstable'; detail: string };

/**
 * Pure policy mirroring Android (`NetworkOfflinePolicy`) and iOS (`NetworkOfflinePolicy`):
 * - Stays Online whenever live internet reachability is verified.
 * - Automatically switches to Offline when Wi-Fi/network is off OR connected without real internet.
 * - Respects intentional manual Offline mode even if network recovers.
 * - Blocks switching Offline -> Online when no live internet signal is detected.
 * - Warns the user before switching Online when the link is slow, weak, or flapping on and off.
 */
export const WebNetworkOfflinePolicy = {
  offlineReasonFor(snapshot: WebNetworkSnapshot): string {
    if (!snapshot.navigatorOnline) {
      return 'Wi-Fi / network is disconnected';
    }
    return 'Connected network has no internet signal';
  },

  evaluateSignalQuality(params: {
    hasUsableSignal: boolean;
    latencyMs: number | null;
    hadRetry: boolean;
    isConstrained: boolean;
    recentDropCount: number;
    recentFailureCount: number;
  }): { quality: SignalQuality; detail: string | null } {
    if (!params.hasUsableSignal) {
      return { quality: 'NONE', detail: 'No live internet signal' };
    }
    const reasons: string[] = [];
    if (params.recentDropCount >= 2 || params.recentFailureCount >= 1) {
      reasons.push('connection has been dropping on and off');
    }
    if (params.hadRetry) {
      reasons.push('intermittent packet loss detected');
    }
    if (params.isConstrained) {
      reasons.push('slow or constrained connection');
    }
    if (params.latencyMs !== null && params.latencyMs >= 900) {
      reasons.push(`slow response (${Math.round(params.latencyMs)}ms)`);
    }
    if (reasons.length > 0) {
      const joined = reasons.join('; ');
      return {
        quality: 'UNSTABLE',
        detail: joined.charAt(0).toUpperCase() + joined.slice(1),
      };
    }
    return { quality: 'GOOD', detail: null };
  },

  onNetworkChanged(
    current: OfflineModeState,
    snapshot: WebNetworkSnapshot
  ): OfflineModeState {
    if (!snapshot.hasUsableSignal) {
      return {
        ...current,
        offlineMode: true,
        autoOfflineReason: WebNetworkOfflinePolicy.offlineReasonFor(snapshot),
      };
    }
    if (!current.manualOffline && current.autoOfflineReason !== null) {
      return {
        ...current,
        offlineMode: false,
        autoOfflineReason: null,
      };
    }
    return current;
  },

  onSwitchToOffline(current: OfflineModeState): OfflineModeState {
    return {
      ...current,
      offlineMode: true,
      manualOffline: true,
      autoOfflineReason: null,
    };
  },

  evaluateSwitchToOnline(
    current: OfflineModeState,
    snapshot: WebNetworkSnapshot
  ): SwitchToOnlineDecision {
    if (!snapshot.navigatorOnline) {
      return {
        kind: 'blocked',
        reason: 'Cannot switch to Online: Wi-Fi and network connections are turned off.',
      };
    }
    if (!snapshot.hasUsableSignal) {
      return {
        kind: 'blocked',
        reason: `Cannot switch to Online: ${WebNetworkOfflinePolicy.offlineReasonFor(snapshot).toLowerCase()}.`,
      };
    }
    if (snapshot.signalQuality === 'UNSTABLE') {
      return {
        kind: 'warn_unstable',
        detail: snapshot.signalDetail ?? 'Internet signal appears weak or unstable.',
      };
    }
    return {
      kind: 'allowed',
      nextState: WebNetworkOfflinePolicy.onConfirmOnline(current),
    };
  },

  onConfirmOnline(current: OfflineModeState): OfflineModeState {
    return {
      ...current,
      offlineMode: false,
      manualOffline: false,
      autoOfflineReason: null,
    };
  },
};

interface NetworkInformationLike extends EventTarget {
  effectiveType?: string;
  rtt?: number;
  downlink?: number;
  saveData?: boolean;
}

interface NavigatorWithConnection extends Navigator {
  connection?: NetworkInformationLike;
}

interface SignalEvent {
  timestampMs: number;
  reachable: boolean;
}

const PROBE_URLS = [
  'https://connectivitycheck.gstatic.com/generate_204',
  'https://clients3.google.com/generate_204',
];
const PROBE_TIMEOUT_MS = 2_500;
const HANDOFF_DEBOUNCE_MS = 900;
const PERIODIC_SIGNAL_CHECK_MS = 8_000;
const STABILITY_WINDOW_MS = 60_000;

/**
 * Browser network monitor that observes `navigator.onLine`, `online`/`offline` events,
 * `navigator.connection`, AND active lightweight no-cors internet reachability probes
 * (matching Android `NetworkMonitor.kt` and iOS `NetworkMonitor.swift`).
 */
export class WebNetworkMonitor {
  private readonly onChange: (snapshot: WebNetworkSnapshot) => void;
  private snapshot: WebNetworkSnapshot;
  private recentEvents: SignalEvent[] = [];
  private started = false;
  private periodicTimer: number | null = null;
  private debounceTimer: number | null = null;
  private checkGeneration = 0;

  private readonly handleBrowserOffline = () => {
    this.scheduleCheck(true);
  };

  private readonly handleBrowserOnline = () => {
    this.scheduleCheck(false);
  };

  private readonly handleConnectionChange = () => {
    this.scheduleCheck(false);
  };

  constructor(onChange: (snapshot: WebNetworkSnapshot) => void) {
    this.onChange = onChange;
    const online = typeof navigator === 'undefined' ? true : navigator.onLine;
    this.snapshot = {
      navigatorOnline: online,
      hasUsableSignal: online,
      signalQuality: online ? 'GOOD' : 'NONE',
      signalDetail: online ? null : 'Wi-Fi / network is disconnected',
      latencyMs: null,
      effectiveType: this.readConnectionInfo().effectiveType,
      checkedAt: Date.now(),
    };
  }

  getSnapshot(): WebNetworkSnapshot {
    return this.snapshot;
  }

  start(): void {
    if (this.started || typeof window === 'undefined') return;
    this.started = true;
    window.addEventListener('offline', this.handleBrowserOffline);
    window.addEventListener('online', this.handleBrowserOnline);
    const conn = (navigator as NavigatorWithConnection).connection;
    conn?.addEventListener?.('change', this.handleConnectionChange);

    this.scheduleCheck(false);
    this.periodicTimer = window.setInterval(() => {
      void this.evaluateSignal(false);
    }, PERIODIC_SIGNAL_CHECK_MS);
  }

  stop(): void {
    if (!this.started) return;
    this.started = false;
    this.checkGeneration += 1;
    if (this.periodicTimer !== null) {
      window.clearInterval(this.periodicTimer);
      this.periodicTimer = null;
    }
    if (this.debounceTimer !== null) {
      window.clearTimeout(this.debounceTimer);
      this.debounceTimer = null;
    }
    if (typeof window !== 'undefined') {
      window.removeEventListener('offline', this.handleBrowserOffline);
      window.removeEventListener('online', this.handleBrowserOnline);
      const conn = (navigator as NavigatorWithConnection).connection;
      conn?.removeEventListener?.('change', this.handleConnectionChange);
    }
  }

  async checkSignalNow(): Promise<WebNetworkSnapshot> {
    this.checkGeneration += 1;
    await this.evaluateSignal(false, this.checkGeneration);
    return this.snapshot;
  }

  private scheduleCheck(debounceLoss: boolean): void {
    this.checkGeneration += 1;
    const gen = this.checkGeneration;
    if (this.debounceTimer !== null) {
      window.clearTimeout(this.debounceTimer);
      this.debounceTimer = null;
    }
    if (debounceLoss) {
      this.debounceTimer = window.setTimeout(() => {
        this.debounceTimer = null;
        void this.evaluateSignal(false, gen);
      }, HANDOFF_DEBOUNCE_MS);
    } else {
      void this.evaluateSignal(false, gen);
    }
  }

  private readConnectionInfo(): { isConstrained: boolean; effectiveType: string | null } {
    if (typeof navigator === 'undefined') {
      return { isConstrained: false, effectiveType: null };
    }
    const conn = (navigator as NavigatorWithConnection).connection;
    const effectiveType = conn?.effectiveType ?? null;
    const constrained =
      Boolean(conn?.saveData) ||
      effectiveType === 'slow-2g' ||
      effectiveType === '2g' ||
      (typeof conn?.rtt === 'number' && conn.rtt >= 900);
    return { isConstrained: constrained, effectiveType };
  }

  private recordSignalEvent(reachable: boolean): { drops: number; failures: number } {
    const now = Date.now();
    this.recentEvents.push({ timestampMs: now, reachable });
    this.recentEvents = this.recentEvents
      .filter((e) => now - e.timestampMs <= STABILITY_WINDOW_MS)
      .slice(-12);

    let drops = 0;
    let failures = 0;
    let prev: boolean | null = null;
    for (const ev of this.recentEvents) {
      if (!ev.reachable) failures += 1;
      if (prev !== null && prev !== ev.reachable) drops += 1;
      prev = ev.reachable;
    }
    return { drops, failures };
  }

  private emit(next: WebNetworkSnapshot): void {
    this.snapshot = next;
    this.onChange(next);
  }

  private async evaluateSignal(
    allowRetry = true,
    generation = this.checkGeneration
  ): Promise<void> {
    if (!this.started || generation !== this.checkGeneration) return;
    const navOnline = typeof navigator === 'undefined' ? true : navigator.onLine;
    const connInfo = this.readConnectionInfo();

    if (!navOnline) {
      this.recordSignalEvent(false);
      this.emit({
        navigatorOnline: false,
        hasUsableSignal: false,
        signalQuality: 'NONE',
        signalDetail: 'Wi-Fi / network is disconnected',
        latencyMs: null,
        effectiveType: connInfo.effectiveType,
        checkedAt: Date.now(),
      });
      return;
    }

    let probe = await this.probeLiveInternet();
    if (!this.started || generation !== this.checkGeneration) return;

    let hadRetry = false;
    if (!probe.reachable && allowRetry) {
      hadRetry = true;
      await new Promise<void>((resolve) => window.setTimeout(resolve, 900));
      if (!this.started || generation !== this.checkGeneration) return;
      if (typeof navigator !== 'undefined' && !navigator.onLine) {
        this.recordSignalEvent(false);
        this.emit({
          navigatorOnline: false,
          hasUsableSignal: false,
          signalQuality: 'NONE',
          signalDetail: 'Wi-Fi / network is disconnected',
          latencyMs: null,
          effectiveType: this.readConnectionInfo().effectiveType,
          checkedAt: Date.now(),
        });
        return;
      }
      probe = await this.probeLiveInternet();
      if (!this.started || generation !== this.checkGeneration) return;
    }

    const latestNavOnline = typeof navigator === 'undefined' ? true : navigator.onLine;
    const latestConn = this.readConnectionInfo();
    const { drops, failures } = this.recordSignalEvent(probe.reachable);
    const assessment = WebNetworkOfflinePolicy.evaluateSignalQuality({
      hasUsableSignal: probe.reachable,
      latencyMs: probe.latencyMs,
      hadRetry: hadRetry && probe.reachable,
      isConstrained: latestConn.isConstrained,
      recentDropCount: drops,
      recentFailureCount: failures,
    });

    this.emit({
      navigatorOnline: latestNavOnline,
      hasUsableSignal: probe.reachable,
      signalQuality: assessment.quality,
      signalDetail: assessment.detail,
      latencyMs: probe.latencyMs,
      effectiveType: latestConn.effectiveType,
      checkedAt: Date.now(),
    });
  }

  private async probeLiveInternet(): Promise<{ reachable: boolean; latencyMs: number | null }> {
    if (typeof fetch !== 'function') {
      return { reachable: true, latencyMs: 1 };
    }
    for (const baseUrl of PROBE_URLS) {
      const controller = new AbortController();
      const timer = window.setTimeout(() => controller.abort(), PROBE_TIMEOUT_MS);
      const start = performance.now();
      try {
        await fetch(`${baseUrl}?cc_ping=${Date.now()}`, {
          method: 'GET',
          mode: 'no-cors',
          cache: 'no-store',
          signal: controller.signal,
        });
        window.clearTimeout(timer);
        return {
          reachable: true,
          latencyMs: Math.max(1, Math.round(performance.now() - start)),
        };
      } catch {
        window.clearTimeout(timer);
      }
    }
    return { reachable: false, latencyMs: null };
  }
}
