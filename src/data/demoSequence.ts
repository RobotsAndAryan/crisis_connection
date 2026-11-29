import rawSpec from '../../shared/demo-sequence.json';

export type WebDemoStepId =
  | 'web_tactical_detour'
  | 'web_firebase_cctv_vision'
  | 'web_firebase_conflict_diff'
  | 'web_firebase_forecast'
  | 'web_basecamp_broadcast'
  | 'web_mesh_topology';

export type MobileDemoStepId =
  | 'mobile_live_beds'
  | 'mobile_firebase_ai_online'
  | 'mobile_offline_hybrid_ai'
  | 'mobile_ble_mesh_chat'
  | 'mobile_destroy_reroute'
  | 'mobile_protocols_restore';

export type DemoStepId = WebDemoStepId;
export type DemoBeat = 'action' | 'effect';

export type DemoFocusTarget =
  | 'map_overview'
  | 'optimal_route'
  | 'cctv_monitor'
  | 'cctv_result'
  | 'conflict_workbench'
  | 'conflict_diff'
  | 'forecast_panel'
  | 'forecast_results'
  | 'broadcast_dispatch'
  | 'broadcast_history'
  | 'mesh_topology'
  | 'mesh_ledger'
  | 'field_ai_input'
  | 'field_ai_response'
  | 'protocol_cpr'
  | 'protocol_cpr_warnings'
  | 'mesh_composer'
  | 'mesh_chat_feed';

export interface DemoStepSpec<TId extends string = DemoStepId> {
  id: TId;
  offsetMs: number;
  durationMs: number;
  effectDelayMs: number;
  actionTarget: string;
  effectTarget: string;
  title: string;
  caption: string;
  actionCaption: string;
  effectCaption: string;
}

export const DEMO_MAX_ALLOWED_DURATION_MS: number = rawSpec.maxAllowedDurationMs; // 150_000 (2m 30s)
export const DEMO_TOTAL_DURATION_MS: number = rawSpec.totalDurationMs; // 60_000 (1m 00s)
export const DEMO_TICK_INTERVAL_MS: number = rawSpec.tickIntervalMs; // 200 ms

export const DEMO_SEQUENCE_STEPS: readonly DemoStepSpec<WebDemoStepId>[] =
  rawSpec.webSteps as DemoStepSpec<WebDemoStepId>[];

export const MOBILE_DEMO_SEQUENCE_STEPS: readonly DemoStepSpec<MobileDemoStepId>[] =
  rawSpec.mobileSteps as DemoStepSpec<MobileDemoStepId>[];

export interface DemoPlaybackState {
  running: boolean;
  elapsedMs: number;
  stepIndex: number;
  beat: DemoBeat;
  focusTarget: DemoFocusTarget | null;
  step: DemoStepSpec;
  progress: number;
}

/**
 * Resolves the active step index for a monotonic elapsed millisecond value.
 * Identical arithmetic across Web, Chrome Extension, Android, and iOS so every platform
 * transitions at exact millisecond boundaries.
 */
export function resolveDemoStepIndex(
  elapsedMs: number,
  steps: readonly DemoStepSpec<string>[] = DEMO_SEQUENCE_STEPS
): number {
  const clamped = Math.max(0, Math.min(DEMO_TOTAL_DURATION_MS, elapsedMs));
  for (let i = steps.length - 1; i >= 0; i--) {
    if (clamped >= steps[i].offsetMs) {
      return i;
    }
  }
  return 0;
}

/**
 * Resolves whether the current timestamp is in the Action beat (showing HOW it is done)
 * or Effect beat (auto-scrolled to WHERE it affected the app).
 */
export function resolveDemoBeat(
  elapsedMs: number,
  stepIndex?: number,
  steps: readonly DemoStepSpec<string>[] = DEMO_SEQUENCE_STEPS
): DemoBeat {
  const idx = stepIndex ?? resolveDemoStepIndex(elapsedMs, steps);
  const step = steps[idx] ?? steps[0];
  return elapsedMs >= step.offsetMs + step.effectDelayMs ? 'effect' : 'action';
}

export function computeDemoProgress(elapsedMs: number): number {
  if (DEMO_TOTAL_DURATION_MS <= 0) return 1;
  return Math.max(0, Math.min(1, elapsedMs / DEMO_TOTAL_DURATION_MS));
}

export function formatDemoClock(ms: number): string {
  const totalSec = Math.max(0, Math.floor(ms / 1000));
  const mins = Math.floor(totalSec / 60);
  const secs = totalSec % 60;
  return `${String(mins).padStart(2, '0')}:${String(secs).padStart(2, '0')}`;
}
