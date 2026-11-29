import rawSpec from '../../shared/demo-sequence.json';

export type DemoStepId =
  | 'reset_baseline'
  | 'live_bed_update'
  | 'field_ai_specific'
  | 'offline_blackout'
  | 'offline_ai_superlative'
  | 'mesh_chat_send'
  | 'camp_destroyed_reroute'
  | 'protocols_cpr'
  | 'online_broadcast_command'
  | 'mesh_cleanup_complete';

export type DemoBeat = 'action' | 'effect';

export type DemoFocusTarget =
  | 'map_overview'
  | 'optimal_route'
  | 'selected_camp_controls'
  | 'camps_list'
  | 'field_ai_input'
  | 'field_ai_response'
  | 'offline_status'
  | 'offline_ai_engine'
  | 'mesh_composer'
  | 'mesh_chat_feed'
  | 'camp_destroy_control'
  | 'protocol_cpr'
  | 'protocol_cpr_warnings'
  | 'broadcast_dispatch'
  | 'broadcast_history'
  | 'mesh_cleanup_controls';

export interface DemoStepSpec {
  id: DemoStepId;
  offsetMs: number;
  durationMs: number;
  effectDelayMs: number;
  actionTarget: DemoFocusTarget;
  effectTarget: DemoFocusTarget;
  title: string;
  caption: string;
  actionCaption: string;
  effectCaption: string;
}

export const DEMO_MAX_ALLOWED_DURATION_MS: number = rawSpec.maxAllowedDurationMs; // 150_000 (2m 30s)
export const DEMO_TOTAL_DURATION_MS: number = rawSpec.totalDurationMs; // 120_000 (2m 00s)
export const DEMO_TICK_INTERVAL_MS: number = rawSpec.tickIntervalMs; // 200 ms

export const DEMO_SEQUENCE_STEPS: readonly DemoStepSpec[] = rawSpec.steps as DemoStepSpec[];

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
 * transitions at the exact same millisecond boundaries.
 */
export function resolveDemoStepIndex(elapsedMs: number): number {
  const clamped = Math.max(0, Math.min(DEMO_TOTAL_DURATION_MS, elapsedMs));
  for (let i = DEMO_SEQUENCE_STEPS.length - 1; i >= 0; i--) {
    if (clamped >= DEMO_SEQUENCE_STEPS[i].offsetMs) {
      return i;
    }
  }
  return 0;
}

/**
 * Resolves whether the current timestamp is in the Action beat (showing HOW it is done)
 * or Effect beat (auto-scrolled to WHERE it affected the app).
 */
export function resolveDemoBeat(elapsedMs: number, stepIndex?: number): DemoBeat {
  const idx = stepIndex ?? resolveDemoStepIndex(elapsedMs);
  const step = DEMO_SEQUENCE_STEPS[idx] ?? DEMO_SEQUENCE_STEPS[0];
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
