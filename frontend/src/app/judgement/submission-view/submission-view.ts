import { Observable } from 'rxjs';
import { ApiAnswerSet, ApiVerdictStatus } from '../../../../openapi';
import { describeAnswer, verdictStyle } from '../judgement-own';

/** What was submitted, for an administrator to look at (as the server returns it). */
export interface SubmissionView {
  evaluationId: string;
  evaluation?: string;
  taskId?: string;
  task?: string;
  /** The description of the task, as judges see it. */
  taskDescription?: string;
  user?: string;
  team?: string;
  timestamp?: number;
  answerSet: ApiAnswerSet;
  /** The verdict the submission has by now; missing for an attempt that was rejected. */
  verdict?: ApiVerdictStatus;
  /** True, if the submission is in judgement and still waits for its verdict. */
  waiting?: boolean;
  note?: string;
}

/** What the dialog that shows a submission is opened with. */
export interface SubmissionViewDialogData {
  /** Fetches the submission. */
  load: () => Observable<SubmissionView>;
  /** What the dialog says while the submission is on its way, e.g., "aurora1 · v_00123 · 0:10.0–0:12.0". */
  title?: string;
  /**
   * What the client has sent, a line per answer, as the log has it. The dialog lists it where the server has nothing
   * to show for the entry (a video it does not know, for one).
   */
  sent?: string[];
  /**
   * If given, the submission can be rated in the dialog as long as it waits for its verdict; it returns what the
   * server says about it.
   */
  rate?: (verdict: ApiVerdictStatus) => Observable<string>;
}

/** What the dialog is closed with, if the submission was rated in it. */
export interface SubmissionViewDialogResult {
  rated: ApiVerdictStatus;
  message: string;
}

/** Who has submitted: "aurora1 (team aurora)"; the team is left out if it has the name of the user. */
export function submitterOf(view: Pick<SubmissionView, 'user' | 'team'>): string {
  const user = view?.user?.trim();
  const team = view?.team?.trim();
  if (!user) {
    return team ? `team ${team}` : 'nobody who was logged in';
  }
  return team && team !== user ? `${user} (team ${team})` : user;
}

/**
 * True, if the task of the submission has a description to show. A task that has none (a known-item search with a
 * video as its query, for one) comes with its name instead, which the dialog shows anyway.
 */
export function hasDescription(view: Pick<SubmissionView, 'task' | 'taskDescription'> | null | undefined): boolean {
  const description = view?.taskDescription?.trim() ?? '';
  return description.length > 0 && description !== (view?.task?.trim() ?? '');
}

/**
 * What was submitted, in a line: the item and the segment, or the text. Several answers are joined.
 *
 * @param sent What the client has sent, as the log has it: it stands in where the view has no answer to show.
 */
export function describeView(view: Pick<SubmissionView, 'answerSet'>, sent?: string[]): string {
  const answers = view?.answerSet?.answers ?? [];
  if (answers.length > 0) {
    return answers.map((answer) => describeAnswer(answer)).join('; ');
  }
  const lines = (sent ?? []).filter((line) => (line ?? '').trim().length > 0);
  return lines.length > 0 ? lines.join('; ') : 'Empty submission';
}

/** How administrators call the verdicts (judges say "right" and "unclear"). */
const VERDICT_WORDS: { [verdict: string]: string } = {
  CORRECT: 'Correct',
  WRONG: 'Wrong',
  UNDECIDABLE: 'Undecided',
  INDETERMINATE: 'Waiting for a verdict',
};

/** The verdict of a submission as a word; "Rejected" for an attempt that was not taken. */
export function verdictOf(view: Pick<SubmissionView, 'verdict'>): string {
  if (view?.verdict == null) {
    return 'Rejected';
  }
  return VERDICT_WORDS[view.verdict] ?? String(view.verdict);
}

/** The style that goes with the verdict (the colour of the dialog): correct, wrong, unclear; pending for none of them. */
export function styleOf(view: Pick<SubmissionView, 'verdict'> | null | undefined): string {
  return view?.verdict == null ? 'pending' : verdictStyle(view.verdict);
}
