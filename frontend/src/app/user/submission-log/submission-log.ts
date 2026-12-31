/** A verdict of a submission (as the server reports it). */
export type SubmissionVerdict = 'CORRECT' | 'WRONG' | 'INDETERMINATE' | 'UNDECIDABLE';

/** An answer of a submission as the client has sent it. */
export interface SubmissionLogAnswer {
  item?: string;
  collection?: string;
  start?: number;
  end?: number;
  text?: string;
}

/**
 * An attempt to submit. The server leaves out what has its usual value: no answers, one attempt, nothing withheld.
 */
export interface SubmissionLogEntry {
  id: number;
  timestamp: number;
  outcome: 'ACCEPTED' | 'REJECTED';
  address: string;
  evaluationId?: string;
  evaluation?: string;
  taskId?: string;
  task?: string;
  user?: string;
  team?: string;
  answers?: SubmissionLogAnswer[];
  moreAnswers?: number;
  /** The verdict the submission had when it arrived. */
  verdict?: SubmissionVerdict;
  /** The verdict it has by now, if that is another one. */
  verdictNow?: SubmissionVerdict;
  verdictChanged?: number;
  /** For an attempt that was rejected: the HTTP status of the answer, and why. */
  code?: number;
  reason?: string;
  submissionId?: string;
  client?: string;
  repeats?: number;
  last?: number;
  /** True, if what was submitted is withheld: the task hides its results and is still running. */
  hidden?: boolean;
}

/** The submission log as the server hands it out. */
export interface SubmissionLog {
  entries: SubmissionLogEntry[];
  /** The number of entries the server keeps that match the request; the entries may be fewer. */
  matching: number;
  total: number;
  accepted: number;
  rejected: number;
  now: number;
}

/** What the page says for each verdict. */
export const VERDICT_LABELS: { [verdict: string]: string } = {
  CORRECT: 'Correct',
  WRONG: 'Wrong',
  INDETERMINATE: 'Awaiting verdict',
  UNDECIDABLE: 'Undecidable',
};

/** What an entry is displayed as: 'REJECTED' for an attempt that was not taken, otherwise the verdict it got on arrival. */
export function resultOf(entry: SubmissionLogEntry): string {
  return entry.outcome === 'REJECTED' ? 'REJECTED' : entry.verdict ?? 'INDETERMINATE';
}

/** The words for what has become of an attempt. */
export function resultLabel(entry: SubmissionLogEntry): string {
  return entry.outcome === 'REJECTED' ? 'Rejected' : VERDICT_LABELS[entry.verdict ?? 'INDETERMINATE'] ?? entry.verdict;
}

/** A position in a video as m:ss.mmm (or h:mm:ss.mmm), e.g., 0:10.000. */
export function formatPosition(milliseconds: number): string {
  const total = Math.max(0, Math.round(Number.isFinite(milliseconds) ? milliseconds : 0));
  const h = Math.floor(total / 3600000);
  const m = Math.floor((total % 3600000) / 60000);
  const s = Math.floor((total % 60000) / 1000);
  const ms = total % 1000;
  const two = (n: number) => (n < 10 ? '0' + n : '' + n);
  const three = (n: number) => (n < 10 ? '00' + n : n < 100 ? '0' + n : '' + n);
  return h > 0 ? `${h}:${two(m)}:${two(s)}.${three(ms)}` : `${m}:${two(s)}.${three(ms)}`;
}

/**
 * An answer in a few words: the media item (with its collection, if the client has stated it) and the segment, or
 * the text in quotation marks.
 */
export function describeAnswer(answer: SubmissionLogAnswer): string {
  const parts: string[] = [];
  if (answer?.item != null && answer.item !== '') {
    parts.push(answer.collection ? `${answer.collection} / ${answer.item}` : answer.item);
  }
  if (answer?.start != null && answer?.end != null) {
    parts.push(answer.start === answer.end ? formatPosition(answer.start) : `${formatPosition(answer.start)} – ${formatPosition(answer.end)}`);
  } else if (answer?.start != null || answer?.end != null) {
    parts.push(formatPosition(answer.start ?? answer.end));
  }
  if (answer?.text != null && answer.text !== '') {
    parts.push(`“${answer.text}”`);
  }
  return parts.join(' · ');
}

/** What was submitted with an entry, one line per answer; the last line says how many answers were left out, if any. */
export function describeAnswers(entry: SubmissionLogEntry): string[] {
  const lines = (entry?.answers ?? []).map(describeAnswer).filter((line) => line.length > 0);
  if ((entry?.moreAnswers ?? 0) > 0) {
    lines.push(`… and ${entry.moreAnswers} more`);
  }
  return lines;
}

/** The evaluation and the task of an entry: their names, or the ID of the evaluation as the request stated it. */
export function describeTarget(entry: SubmissionLogEntry): { evaluation: string; task: string; known: boolean } {
  return {
    evaluation: entry?.evaluation ?? entry?.evaluationId ?? '',
    task: entry?.task ?? '',
    known: entry?.evaluation != null,
  };
}

/** The number of attempts the given entries stand for. */
export function attemptsOf(entries: SubmissionLogEntry[]): number {
  return (entries ?? []).reduce((sum, entry) => sum + (entry.repeats ?? 1), 0);
}

/**
 * True, if there is something to look at for an entry: it names a media item or has a text, and what was submitted is
 * not withheld. (Whether the server knows the item of an attempt that was rejected, it says when asked.)
 */
export function canView(entry: SubmissionLogEntry): boolean {
  if (entry == null || entry.hidden) {
    return false;
  }
  return (entry.answers ?? []).some((answer) => !!answer?.item || (answer?.text ?? '').trim().length > 0);
}
