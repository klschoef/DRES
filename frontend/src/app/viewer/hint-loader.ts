import { EMPTY, Observable, timer } from 'rxjs';
import { expand, filter, switchMap, take } from 'rxjs/operators';

/** What loadHintInParts() needs to know about a hint. */
export interface PartialHint {
  /** Time of the task in seconds at which more of the hint becomes available; not set, if the hint is complete. */
  nextOffset?: number | null;
}

/** What loadHintInParts() needs to know about the state of an evaluation. */
export interface TaskTime {
  taskTemplateId?: string;
  taskId?: string;
  taskStatus?: string;
  timeElapsed?: number;
}

/**
 * The time in milliseconds that passes at least before a hint is requested again; this keeps a difference between
 * the clocks of server and viewer from causing a burst of requests.
 */
export const HINT_REQUEST_PAUSE = 500;

/**
 * Loads the hint of a task and emits it. If the server has only handed out a part of the hint and announces when
 * more of it becomes available (which it does for participants, who must not get the parts of a hint before they
 * are displayed), the hint is loaded and emitted again once the task has reached that time, until it is complete.
 *
 * @param task The state of the evaluation the hint is loaded for (identifies the task).
 * @param state The current state of the evaluation, as it changes over time.
 * @param load Loads the hint; the argument is true for the first request and false for the following ones.
 */
export function loadHintInParts<H extends PartialHint>(
  task: TaskTime,
  state: Observable<TaskTime>,
  load: (first: boolean) => Observable<H | null>
): Observable<H | null> {
  return load(true).pipe(
    expand((hint) => {
      if (hint == null || hint.nextOffset == null) {
        return EMPTY; /* Complete, or not available at all. */
      }
      const due = hint.nextOffset;
      return timer(HINT_REQUEST_PAUSE).pipe(
        switchMap(() => state),
        filter(
          (s) =>
            s != null &&
            s.taskTemplateId === task.taskTemplateId &&
            s.taskId === task.taskId &&
            s.taskStatus === 'RUNNING' &&
            (s.timeElapsed ?? -1) >= due
        ),
        take(1),
        switchMap(() => load(false))
      );
    })
  );
}
