/*
 * The judgement overview without anything of Angular in it: what a tile of the overview shows, and how the tiles at
 * a point in time are worked out from the recorded history of the judgement of a task (the replay).
 */

/** How a submission has received its verdict. */
export type OverviewOutcome = 'VERDICT' | 'AUTOMATIC' | 'IGNORED' | 'REVISED';

/** A verdict as the server states it. */
export type OverviewVerdict = 'CORRECT' | 'WRONG' | 'INDETERMINATE' | 'UNDECIDABLE';

/** A submission in the judgement overview. */
export interface OverviewTile {
  /** The ID of the answer set. */
  id: string;
  user: string;
  team: string;
  task: string;
  /** The name of the submitted media item, if any. */
  item?: string | null;
  /** Start and end of the submitted segment in milliseconds, if any. */
  start?: number | null;
  end?: number | null;
  /** The submitted text, if any. */
  text?: string | null;
  /** The time in milliseconds for which the submission has been in judgement. */
  waiting: number;
  /** The judge who is looking at it, with the time in milliseconds for which the judge has had it. */
  judge?: string | null;
  judgeFor?: number | null;
  /** The verdict once there is one, how it came about, the judge who has given it and the time in milliseconds since. */
  verdict?: OverviewVerdict | null;
  how?: OverviewOutcome | null;
  by?: string | null;
  resolvedFor?: number | null;
}

/** An event of the history of the judgement of a task, as the server returns it. */
export interface ReplayEvent {
  sequence: number;
  timestamp: number;
  type: 'QUEUED' | 'TAKEN' | 'RETURNED' | 'VERDICT' | 'AUTOMATIC' | 'IGNORED' | 'REVISED' | 'REMOVED';
  answerSets: string[];
  task?: string | null;
  user?: string | null;
  team?: string | null;
  item?: string | null;
  start?: number | null;
  end?: number | null;
  text?: string | null;
  submitted?: number | null;
  judge?: string | null;
  verdict?: OverviewVerdict | null;
}

/** What the replay keeps of a submission while it goes through the events. */
interface ReplayEntry {
  tile: OverviewTile;
  queued: number;
  taken: number | null;
  resolved: number | null;
}

/** The numbers that go with the tiles at a point in time. */
export interface ReplayState {
  tiles: OverviewTile[];
  /** The number of submissions that have arrived so far, and the number of verdicts judges have given so far. */
  submissions: number;
  verdicts: number;
}

/**
 * The replay of the judgement of a task: works out which submissions were in judgement at a point in time, who was
 * looking at them and which of them had just received their verdict.
 */
export class JudgementReplay {
  /** The events in their order. */
  readonly events: ReplayEvent[];

  /** The time of the first and of the last event in milliseconds; both 0 if there are no events. */
  readonly start: number;
  readonly end: number;

  constructor(events: ReplayEvent[]) {
    this.events = [...(events ?? [])].sort((a, b) => a.timestamp - b.timestamp || a.sequence - b.sequence);
    this.start = this.events.length > 0 ? this.events[0].timestamp : 0;
    this.end = this.events.length > 0 ? this.events[this.events.length - 1].timestamp : 0;
  }

  /** The duration of the replay in milliseconds. */
  get duration(): number {
    return this.end - this.start;
  }

  /**
   * The submissions in judgement at a point in time, in the order of their arrival.
   *
   * @param time The point in time in milliseconds.
   * @param hold How long (in milliseconds) a submission stays on display after it has received its verdict.
   */
  stateAt(time: number, hold: number): ReplayState {
    const entries = new Map<string, ReplayEntry>();
    let task = '';
    let submissions = 0;
    let verdicts = 0;
    for (const event of this.events) {
      if (event.timestamp > time) {
        break;
      }
      const ids = event.answerSets ?? [];
      switch (event.type) {
        case 'QUEUED':
          task = event.task ?? task;
          for (const id of ids) {
            const known = entries.get(id);
            if (!known) {
              submissions++;
            }
            /* A submission that is queued again (after a restart of the server) keeps its place. */
            entries.set(id, {
              tile: { id, user: event.user ?? '?', team: event.team ?? '', task, item: event.item, start: event.start, end: event.end, text: event.text, waiting: 0 },
              queued: known?.queued ?? event.timestamp,
              taken: null,
              resolved: null,
            });
          }
          break;
        case 'TAKEN':
          for (const id of ids) {
            const entry = entries.get(id);
            if (entry && entry.resolved === null) {
              entry.tile.judge = event.judge ?? 'a judge';
              entry.taken = event.timestamp;
            }
          }
          break;
        case 'RETURNED':
          for (const id of ids) {
            const entry = entries.get(id);
            if (entry) {
              entry.tile.judge = null;
              entry.taken = null;
            }
          }
          break;
        case 'VERDICT':
        case 'AUTOMATIC':
        case 'IGNORED':
        case 'REVISED':
          if (event.type === 'VERDICT' || event.type === 'REVISED') {
            verdicts++;
          }
          for (const id of ids) {
            const entry = entries.get(id);
            if (entry) {
              entry.tile.verdict = event.type === 'IGNORED' ? 'UNDECIDABLE' : event.verdict ?? 'UNDECIDABLE';
              entry.tile.how = event.type;
              entry.tile.by = event.judge ?? null;
              entry.tile.judge = null;
              entry.taken = null;
              entry.resolved = event.timestamp;
            }
          }
          break;
        case 'REMOVED':
          ids.forEach((id) => entries.delete(id));
          break;
      }
    }
    const tiles: OverviewTile[] = [];
    entries.forEach((entry) => {
      if (entry.resolved !== null && time - entry.resolved > hold) {
        return; /* Its verdict has been on display long enough. */
      }
      entry.tile.waiting = (entry.resolved ?? time) - entry.queued;
      entry.tile.judgeFor = entry.taken !== null ? time - entry.taken : null;
      entry.tile.resolvedFor = entry.resolved !== null ? time - entry.resolved : null;
      tiles.push(entry.tile);
    });
    return { tiles, submissions, verdicts };
  }

  /** The time of the first event after the given point in time; null if there is none. */
  nextAfter(time: number): number | null {
    for (const event of this.events) {
      if (event.timestamp > time) {
        return event.timestamp;
      }
    }
    return null;
  }
}

/** How a tile is coloured once its submission has a verdict. */
export function outcomeClass(tile: OverviewTile): 'correct' | 'wrong' | 'unclear' | 'ignored' | null {
  if (!tile.verdict) {
    return null;
  }
  if (tile.how === 'IGNORED') {
    return 'ignored';
  }
  return tile.verdict === 'CORRECT' ? 'correct' : tile.verdict === 'WRONG' ? 'wrong' : 'unclear';
}

/** The verdict of a tile in a word. */
export function outcomeLabel(tile: OverviewTile): string {
  switch (outcomeClass(tile)) {
    case 'correct':
      return 'Correct';
    case 'wrong':
      return 'Wrong';
    case 'unclear':
      return 'Undecided';
    case 'ignored':
      return 'Ignored';
    default:
      return '';
  }
}

/** Where the verdict of a tile comes from. */
export function outcomeNote(tile: OverviewTile): string {
  switch (tile.how) {
    case 'VERDICT':
      return tile.by ?? 'a judge';
    case 'REVISED':
      return `changed by ${tile.by ?? 'a judge'}`;
    case 'AUTOMATIC':
      return 'automatic';
    case 'IGNORED':
      return 'by a rule';
    default:
      return '';
  }
}

/** What has been submitted, as text: "v_00042 0:12 – 0:21", the name of an item or the submitted text. */
export function describeSubmission(tile: OverviewTile): string {
  if (!tile.item) {
    return tile.text ? `"${tile.text}"` : 'text';
  }
  if (tile.start == null && tile.end == null) {
    return tile.item;
  }
  return `${tile.item} ${clock(tile.start ?? 0)} – ${clock(tile.end ?? tile.start ?? 0)}`;
}

/** A position in a video as minutes:seconds (with tenths, if it is not on a full second). */
export function clock(ms: number): string {
  const total = Math.max(0, ms) / 1000;
  const minutes = Math.floor(total / 60);
  const seconds = total - minutes * 60;
  const text = Number.isInteger(seconds) ? String(seconds) : seconds.toFixed(1);
  return `${minutes}:${seconds < 10 ? '0' : ''}${text}`;
}

/** A duration as text: "8 s", "2:05 min" or "1:02:05 h". */
export function span(ms: number | null | undefined): string {
  const seconds = Math.max(0, Math.round((ms ?? 0) / 1000));
  if (seconds < 60) {
    return `${seconds} s`;
  }
  const pad = (n: number) => String(n).padStart(2, '0');
  if (seconds < 3600) {
    return `${Math.floor(seconds / 60)}:${pad(seconds % 60)} min`;
  }
  return `${Math.floor(seconds / 3600)}:${pad(Math.floor((seconds % 3600) / 60))}:${pad(seconds % 60)} h`;
}
