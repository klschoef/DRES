/**
 * The winner animation of the viewer: when a task has ended, it shows the best users or teams of the task and how
 * their scores developed in the course of the task, as bars that grow, shrink and overtake each other. On request,
 * it shows the same for a task that is still running, with the scores as they stand at that moment.
 *
 * This file is what the animation shows at which moment; it has no elements and no clock of its own, so that every
 * moment can be calculated and tested. TaskWinnersView (task-winners-view.ts) draws it.
 *
 * Two kinds of time are involved, both in milliseconds: the time of the task (since its start, as the server reports
 * it), and the moment of the race, which is the time since the animation started to run. The race does not follow the
 * time of the task evenly: it takes its time where something happens and hurries through the rest (see WinnerTimeline).
 */

/** What a user or team had from a time of the task on. */
export interface WinnerStep {
  /** The time of the task, in milliseconds since its start. */
  time: number;
  score: number;
  /** The number of correct and of wrong submissions so far. */
  correct: number;
  wrong: number;
}

/** A user or team of the animation. */
export interface WinnerEntry {
  id: string;
  name: string;
  /** The rank in the task; entries with the same score share a rank. */
  rank: number;
  /** The score in the task. */
  score: number;
  /** The changes in the course of the task, in the order of time. */
  steps: WinnerStep[];
  /** Colour of the entry (e.g., #BF0000) and URL of its logo, if any. */
  color?: string | null;
  logoUrl?: string | null;
}

/** What the animation is about: a task that has ended (or is still running) and its best users or teams, the best first. */
export interface WinnerData {
  taskName: string;
  taskGroup: string;
  /** True, if the entries are teams; false, if they are users. */
  team: boolean;
  /** The time the task ran for (or, if it is still running, has been running for), in milliseconds. */
  duration: number;
  /** The number of submissions of the task that have no verdict yet; with any, the result is not final. */
  pending: number;
  /** The number of users or teams with a score above zero, of which the entries are the best. */
  scored: number;
  /** True, if the task was still running when the server compiled this: the scores are those of that moment. */
  running?: boolean;
  entries: WinnerEntry[];
}

/** The race starts this long before the first change is shown (milliseconds). */
export const LEAD_MS = 500;
/** Every change gets this much of the race, as long as that does not make the race longer than MAX_SPAN_MS. */
export const EVENT_MS = 450;
/** The longest time between the first and the last change of the race. */
export const MAX_SPAN_MS = 6000;
/** The race ends this long after the last change is shown, so that its bar has settled. */
export const TAIL_MS = 900;
/** How long a bar takes to reach a new score. */
export const EASE_MS = 450;
/**
 * How much the race follows the time of the task (the rest is divided evenly among the changes): enough to see
 * whether changes came in quick succession or far apart, without waiting through the time in which nothing happened.
 */
export const TIME_WEIGHT = 0.3;

/** Slows down towards the end: 0 at 0, 1 at 1 (and beyond). */
export function easeOut(x: number): number {
  const t = Math.min(1, Math.max(0, x));
  return 1 - (1 - t) * (1 - t) * (1 - t);
}

/** A score as it is displayed, in whole points. Entries are ranked by these. */
export function points(score: number): number {
  return Math.round(Number.isFinite(score) ? score : 0);
}

/**
 * When the changes of a task are shown in the race.
 */
export class WinnerTimeline {
  /** The times of the task at which something changed for one of the entries, in ascending order. */
  readonly events: number[];
  /** The moments of the race at which these changes are shown. */
  readonly moments: number[];
  /** The length of the race. From this moment on, the final result is shown. */
  readonly length: number;
  /** The time of the task at the end of the race: the time the task ran for. */
  readonly end: number;

  private readonly momentOfEvent = new Map<number, number>();

  constructor(entries: WinnerEntry[], duration: number) {
    const times = new Set<number>();
    for (const entry of entries) {
      for (const step of entry.steps ?? []) {
        times.add(Math.max(0, step.time));
      }
    }
    this.events = [...times].sort((a, b) => a - b);
    const count = this.events.length;
    const span = Math.min(MAX_SPAN_MS, EVENT_MS * Math.max(0, count - 1));
    const first = count > 0 ? this.events[0] : 0;
    const last = count > 0 ? this.events[count - 1] : 0;
    this.moments = this.events.map((time, index) => {
      if (count < 2) {
        return LEAD_MS;
      }
      const byTime = last > first ? (time - first) / (last - first) : index / (count - 1);
      return LEAD_MS + span * (TIME_WEIGHT * byTime + (1 - TIME_WEIGHT) * (index / (count - 1)));
    });
    this.events.forEach((time, index) => this.momentOfEvent.set(time, this.moments[index]));
    this.length = LEAD_MS + span + TAIL_MS;
    this.end = Math.max(Number.isFinite(duration) ? duration : 0, last);
  }

  /** The moment of the race at which what happened at the given time of the task is shown. */
  momentOf(time: number): number {
    const t = Math.max(0, time);
    const known = this.momentOfEvent.get(t);
    if (known !== undefined) {
      return known;
    }
    /* Not the time of a change: between the changes before and after it. */
    const [times, moments] = this.knots();
    for (let i = 1; i < times.length; i++) {
      if (t <= times[i]) {
        const width = times[i] - times[i - 1];
        return width > 0 ? moments[i - 1] + ((t - times[i - 1]) / width) * (moments[i] - moments[i - 1]) : moments[i];
      }
    }
    return this.length;
  }

  /** The time of the task the clock of the race shows at the given moment. */
  timeAt(moment: number): number {
    if (moment <= 0) {
      return 0;
    }
    if (moment >= this.length) {
      return this.end;
    }
    const [times, moments] = this.knots();
    for (let i = 1; i < moments.length; i++) {
      if (moment <= moments[i]) {
        const width = moments[i] - moments[i - 1];
        return width > 0 ? times[i - 1] + ((moment - moments[i - 1]) / width) * (times[i] - times[i - 1]) : times[i];
      }
    }
    return this.end;
  }

  /** The start of the task, the changes and the end of the task: their times and their moments. */
  private knots(): [number[], number[]] {
    return [
      [0, ...this.events, this.end],
      [0, ...this.moments, this.length],
    ];
  }
}

/** What the animation shows of an entry at a moment of the race. */
export interface WinnerEntryState {
  /** False, as long as the entry has not submitted anything: it is not shown yet. */
  entered: boolean;
  /** The length of its bar, as a score: on its way from the previous score to the current one. */
  value: number;
  /** The score the entry has at this moment. */
  score: number;
  correct: number;
  wrong: number;
  /** The moment of the race since which the entry has had this score. */
  since: number;
}

/** Returns what the animation shows of an entry at the given moment of the race. */
export function entryStateAt(entry: WinnerEntry, timeline: WinnerTimeline, moment: number): WinnerEntryState {
  const steps = entry.steps ?? [];
  if (moment >= timeline.length) {
    const last = steps[steps.length - 1];
    const lastChange = [...steps].reverse().find((step, index, reversed) => (reversed[index + 1]?.score ?? 0) !== step.score);
    return {
      entered: true,
      value: entry.score,
      score: entry.score,
      correct: last?.correct ?? 0,
      wrong: last?.wrong ?? 0,
      since: lastChange ? timeline.momentOf(lastChange.time) : 0,
    };
  }
  const state: WinnerEntryState = { entered: false, value: 0, score: 0, correct: 0, wrong: 0, since: 0 };
  /* The bar is on its way from `from` to the score, since `start`. */
  let from = 0;
  let start = 0;
  for (const step of steps) {
    const at = timeline.momentOf(step.time);
    if (at > moment) {
      break;
    }
    /* Where the bar was when this change came. */
    from = from + (state.score - from) * easeOut((at - start) / EASE_MS);
    start = at;
    if (step.score !== state.score) {
      state.since = at;
    }
    state.entered = true;
    state.score = step.score;
    state.correct = step.correct;
    state.wrong = step.wrong;
  }
  state.value = from + (state.score - from) * easeOut((moment - start) / EASE_MS);
  return state;
}

/**
 * Returns the entries that are shown at the given moment of the race, as their indices, in the order in which they
 * are shown from the top: by score; among entries with the same score (in whole points), the one that has had it
 * for longer comes first. At the end of the race, this is the order of the entries, which is the ranking of the task.
 */
export function orderAt(entries: WinnerEntry[], timeline: WinnerTimeline, moment: number): number[] {
  if (moment >= timeline.length) {
    return entries.map((_, index) => index);
  }
  return entries
    .map((entry, index) => ({ index, state: entryStateAt(entry, timeline, moment) }))
    .filter((e) => e.state.entered)
    .sort((a, b) => points(b.state.score) - points(a.state.score) || a.state.since - b.state.since || a.index - b.index)
    .map((e) => e.index);
}

/** The largest score any of the entries has at any time: the score a bar of full length stands for. */
export function scaleOf(entries: WinnerEntry[]): number {
  let scale = 1;
  for (const entry of entries) {
    scale = Math.max(scale, entry.score ?? 0);
    for (const step of entry.steps ?? []) {
      scale = Math.max(scale, step.score ?? 0);
    }
  }
  return scale;
}

/** A time of the task as the clock shows it: minutes and seconds (e.g., 4:07). */
export function formatClock(milliseconds: number): string {
  const seconds = Math.max(0, Math.floor((Number.isFinite(milliseconds) ? milliseconds : 0) / 1000));
  return `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, '0')}`;
}

/** Joins names the way they are written in a sentence: "a", "a and b", "a, b and c". */
export function listOf(names: string[]): string {
  return names.length < 2 ? names.join('') : `${names.slice(0, -1).join(', ')} and ${names[names.length - 1]}`;
}

/** The line below the name of the task while the race is running: what is shown. */
export function raceLine(data: WinnerData): string {
  const unit = (count: number) => (data.team ? (count === 1 ? 'team' : 'teams') : count === 1 ? 'user' : 'users');
  const shown = data.entries.length;
  const who = data.scored > shown ? `the best ${shown} of ${data.scored} ${unit(data.scored)} with points` : `${shown} ${unit(shown)} with points`;
  return data.taskGroup ? `${data.taskGroup} · ${who}` : who;
}

/** True, if what the animation shows is the result of the task: the task has ended and every submission has a verdict. */
export function isFinal(data: WinnerData): boolean {
  return data.running !== true && !(data.pending > 0);
}

/**
 * The line below the name of the task at the end of the race: who has won the task, or, while the task is running or
 * submissions are still waiting for a verdict, who is in the lead.
 */
export function resultLine(data: WinnerData): string {
  const first = data.entries.filter((entry) => entry.rank === data.entries[0]?.rank);
  if (first.length === 0) {
    return '';
  }
  const names = listOf(first.map((entry) => entry.name));
  const score = `${points(first[0].score)} ${points(first[0].score) === 1 ? 'point' : 'points'}`;
  if (!isFinal(data)) {
    return `In the lead: ${names} · ${score}`;
  }
  return `${first.length > 1 ? 'Winners' : 'Winner'}: ${names} · ${score}`;
}

/** The remark that the result is not final yet, and why; null, if it is. */
export function pendingNote(data: WinnerData): string | null {
  if (isFinal(data)) {
    return null;
  }
  const waiting = !(data.pending > 0) ? null : data.pending === 1 ? '1 submission is waiting for a verdict' : `${data.pending} submissions are waiting for a verdict`;
  if (data.running === true) {
    return waiting != null ? `Not final: the task is still running, and ${waiting}` : 'Not final: the task is still running';
  }
  return `Not final: ${waiting}`;
}
