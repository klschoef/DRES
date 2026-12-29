import { Injectable } from '@angular/core';
import { BehaviorSubject, Observable } from 'rxjs';
import { distinctUntilChanged, map } from 'rxjs/operators';

/**
 * How large the viewer displays the text of a task: the reader can make it larger or smaller in steps, with the
 * buttons at the text. The choice holds for every text of a task the viewer displays (the task and, after its end,
 * its solution, in every layout), and the browser remembers it.
 */
@Injectable({ providedIn: 'root' })
export class TaskTextSize {
  /** Where the browser remembers the size. */
  static readonly KEY = 'dres.viewer.task-text-size';

  /** With every step the text becomes larger or smaller by this factor. */
  static readonly STEP = 1.15;

  /** The smallest and the largest size, in steps from the normal size. */
  static readonly MIN = -6;
  static readonly MAX = 10;

  private readonly steps = new BehaviorSubject<number>(TaskTextSize.remembered());

  /** The size in steps from the normal size (0); negative for a smaller text. */
  readonly level: Observable<number> = this.steps.pipe(distinctUntilChanged());

  /** The factor the normal font size is to be multiplied by. */
  readonly factor: Observable<number> = this.level.pipe(map((level) => TaskTextSize.factorOf(level)));

  /** The factor for the given number of steps. */
  static factorOf(level: number): number {
    return Math.pow(TaskTextSize.STEP, level);
  }

  /** The size the browser remembers; the normal size, if it remembers none (or cannot). */
  private static remembered(): number {
    try {
      const value = Number.parseInt(window.localStorage.getItem(TaskTextSize.KEY) ?? '', 10);
      return Number.isFinite(value) ? Math.max(TaskTextSize.MIN, Math.min(TaskTextSize.MAX, value)) : 0;
    } catch (e) {
      return 0;
    }
  }

  get current(): number {
    return this.steps.value;
  }

  /** The current size in percent of the normal size, rounded. */
  get percent(): number {
    return Math.round(TaskTextSize.factorOf(this.steps.value) * 100);
  }

  get canGrow(): boolean {
    return this.steps.value < TaskTextSize.MAX;
  }

  get canShrink(): boolean {
    return this.steps.value > TaskTextSize.MIN;
  }

  /** One step larger, unless the text has its largest size. */
  larger(): void {
    this.set(this.steps.value + 1);
  }

  /** One step smaller, unless the text has its smallest size. */
  smaller(): void {
    this.set(this.steps.value - 1);
  }

  /** Back to the normal size. */
  reset(): void {
    this.set(0);
  }

  private set(level: number): void {
    const next = Math.max(TaskTextSize.MIN, Math.min(TaskTextSize.MAX, level));
    if (next === this.steps.value) {
      return;
    }
    this.steps.next(next);
    try {
      if (next === 0) {
        window.localStorage.removeItem(TaskTextSize.KEY);
      } else {
        window.localStorage.setItem(TaskTextSize.KEY, String(next));
      }
    } catch (e) {
      /* Not remembered, then. */
    }
  }
}
