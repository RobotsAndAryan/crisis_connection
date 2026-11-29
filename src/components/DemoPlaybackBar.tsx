import React from 'react';
import { PlayIcon, XIcon } from './icons';
import {
  DEMO_SEQUENCE_STEPS,
  DEMO_TOTAL_DURATION_MS,
  DemoPlaybackState,
  formatDemoClock,
} from '../data/demoSequence';

interface DemoPlaybackBarProps {
  playback: DemoPlaybackState;
  onStop: () => void;
  compact?: boolean;
}

export const DemoPlaybackBar: React.FC<DemoPlaybackBarProps> = ({
  playback,
  onStop,
  compact = false,
}) => {
  if (!playback.running) return null;

  return (
    <div
      role="status"
      aria-live="polite"
      className={`border-b border-accent/40 bg-surface/95 ${
        compact ? 'px-3 py-2' : 'px-4 py-2.5 lg:px-6'
      }`}
    >
      <div className="mx-auto max-w-[1600px] space-y-1.5">
        <div className="flex items-center justify-between gap-2">
          <div className="flex min-w-0 items-center gap-2">
            <span className="inline-flex h-5 w-5 shrink-0 items-center justify-center rounded-full bg-accent/20 text-accent">
              <PlayIcon size={11} />
            </span>
            <span className="shrink-0 rounded bg-accent/15 px-1.5 py-0.5 font-mono text-[10px] font-semibold text-accent">
              STEP {playback.stepIndex + 1}/{DEMO_SEQUENCE_STEPS.length}
            </span>
            <span className="truncate text-xs font-semibold text-ink-primary">
              {playback.step.title}
            </span>
          </div>
          <div className="flex shrink-0 items-center gap-2">
            <span className="tabular font-mono text-[11px] font-medium text-ink-secondary">
              {formatDemoClock(playback.elapsedMs)} / {formatDemoClock(DEMO_TOTAL_DURATION_MS)}
            </span>
            <button
              type="button"
              onClick={onStop}
              className="inline-flex items-center gap-1 rounded-md border border-hazard/50 bg-hazard/15 px-2 py-0.5 text-[11px] font-semibold text-hazard hover:bg-hazard/25"
            >
              <XIcon size={12} />
              <span>Stop</span>
            </button>
          </div>
        </div>
        <p className="text-[11px] leading-snug text-ink-secondary">{playback.step.caption}</p>
        <div className="h-1 w-full overflow-hidden rounded-full bg-recessed">
          <div
            className="h-full bg-accent transition-[width] duration-150 ease-linear"
            style={{ width: `${Math.round(playback.progress * 100)}%` }}
          />
        </div>
      </div>
    </div>
  );
};
