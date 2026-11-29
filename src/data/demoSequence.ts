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

export interface DemoStepSpec {
  id: DemoStepId;
  offsetMs: number;
  durationMs: number;
  title: string;
  caption: string;
}

export const DEMO_MAX_ALLOWED_DURATION_MS: number = rawSpec.maxAllowedDurationMs; // 150_000 (2m 30s)
export const DEMO_TOTAL_DURATION_MS: number = rawSpec.totalDurationMs; // 120_000 (2m 00s)
export const DEMO_TICK_INTERVAL_MS: number = rawSpec.tickIntervalMs; // 200 ms

export const DEMO_SEQUENCE_STEPS: readonly DemoStepSpec[] = rawSpec.steps as DemoStepSpec[];

export interface DemoPlaybackState {
  running: boolean;
  elapsedMs: number;
  stepIndex: number;
  step: DemoStepSpec;
  progress: number;
}

/**
 * Resolves the active step index for a monotonic elapsed millisecond value.
 * Identical arithmetic across Web, Chrome Extension, Android, and iOS so every platform
 * transitions at the exact same millisecond boundaries.
 */
export function resolveDemoStepIndex(elapsedMs: number): number {
  const clamped = Math.max(0, Math.min(DEMO_TOTAL_DURATION_MS, Math.floor(elapsedMs)));
  for (let i = DEMO_SEQUENCE_STEPS.length - 1; i >= 0; i--) {
    if (clamped >= DEMO_SEQUENCE_STEPS[i].offsetMs) {
      return i;
    }
  }
  return 0;
}

export function formatDemoClock(ms: number): string {
  const totalSec = Math.max(0, Math.floor(ms / 1000));
  const mins = Math.floor(totalSec / 60);
  const secs = totalSec % 60;
  return `${String(mins).padStart(2, '0')}:${String(secs).padStart(2, '0')}`;
}

export function computeDemoProgress(elapsedMs: number): number {
  if (DEMO_TOTAL_DURATION_MS <= 0) return 1;
  return Math.max(0, Math.min(1, elapsedMs / DEMO_TOTAL_DURATION_MS));
}
