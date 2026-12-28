import { Component, Inject, OnDestroy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { MAT_DIALOG_DATA, MatDialogModule } from '@angular/material/dialog';
import { MatButtonModule } from '@angular/material/button';
import { of, Subscription, timer } from 'rxjs';
import { catchError, exhaustMap } from 'rxjs/operators';
import { ApiJudgementQueueEntry, JudgementService } from '../../../openapi';

/** What the {@link JudgementQueueDialogComponent} needs to know. */
export interface JudgementQueueDialogData {
  /** The ID of the evaluation. */
  runId: string;
}

/**
 * Lists the submissions of an evaluation that wait for a verdict: who has submitted them, for how long they have
 * been waiting and which judge, if any, is looking at them. The list refreshes itself while the dialog is open.
 *
 * The dialog is a standalone component, so that it can be opened from the judgement view as well as from the
 * administration of an evaluation.
 */
@Component({
  selector: 'app-judgement-queue-dialog',
  standalone: true,
  imports: [CommonModule, MatDialogModule, MatButtonModule],
  template: `
    <h1 mat-dialog-title>Judgement queue</h1>
    <mat-dialog-content>
      <p class="queue-summary" *ngIf="loaded">
        {{ entries.length }}{{ entries.length >= limit ? '+' : '' }} waiting for a verdict, {{ withJudge }} of them with a judge right now.
        <span *ngIf="entries.length >= limit">Only the first {{ limit }} are listed.</span>
      </p>
      <p class="queue-summary" *ngIf="error">{{ error }}</p>
      <table class="queue" *ngIf="entries.length > 0">
        <thead>
          <tr>
            <th>#</th>
            <th>Submitted by</th>
            <th>Task</th>
            <th>Segment</th>
            <th>Waiting</th>
            <th>Judge</th>
          </tr>
        </thead>
        <tbody>
          <tr *ngFor="let entry of entries; let i = index" [class.with-judge]="entry.judge" [class.own]="entry.own">
            <td>{{ i + 1 }}</td>
            <td class="users">{{ entry.users.join(', ') }}</td>
            <td>{{ entry.task }}</td>
            <td>{{ segment(entry) }}</td>
            <td>{{ duration(entry.waiting) }}</td>
            <td>
              <ng-container *ngIf="entry.judge; else noJudge">
                <strong>{{ entry.own ? 'you' : entry.judge }}</strong> for {{ duration(entry.judgeFor) }}
              </ng-container>
              <ng-template #noJudge>&ndash;</ng-template>
            </td>
          </tr>
        </tbody>
      </table>
    </mat-dialog-content>
    <mat-dialog-actions align="end">
      <button mat-button mat-dialog-close>Close</button>
    </mat-dialog-actions>
  `,
  styles: [
    `
      .queue-summary {
        margin: 0 0 0.75rem 0;
      }
      table.queue {
        width: 100%;
        border-collapse: collapse;
        font-size: 0.9rem;
      }
      table.queue th,
      table.queue td {
        padding: 4px 12px 4px 0;
        text-align: left;
        white-space: nowrap;
        border-bottom: 1px solid rgba(128, 128, 128, 0.25);
      }
      table.queue td.users {
        white-space: normal;
        font-weight: bold;
      }
      table.queue tr.with-judge td {
        background: rgba(255, 193, 7, 0.14);
      }
      table.queue tr.own td {
        background: rgba(76, 175, 80, 0.2);
      }
    `,
  ],
})
export class JudgementQueueDialogComponent implements OnDestroy {
  /** How often the list is refreshed (milliseconds). */
  private static readonly REFRESH_INTERVAL = 2000;

  /** The server lists at most this many entries. */
  readonly limit = 500;

  entries: ApiJudgementQueueEntry[] = [];
  withJudge = 0;
  loaded = false;
  error: string = null;

  private readonly subscription: Subscription;

  constructor(@Inject(MAT_DIALOG_DATA) data: JudgementQueueDialogData, judgementService: JudgementService) {
    this.subscription = timer(0, JudgementQueueDialogComponent.REFRESH_INTERVAL)
      .pipe(
        exhaustMap(() =>
          judgementService.getApiV2EvaluationByEvaluationIdJudgeQueue(data.runId).pipe(
            catchError((err) => {
              /* Nothing is listed rather than a list that may be out of date. */
              this.error = `The queue could not be loaded (${err?.error?.description ?? err?.status ?? 'no answer'}).`;
              this.loaded = false;
              this.entries = [];
              this.withJudge = 0;
              return of(null as ApiJudgementQueueEntry[]);
            })
          )
        )
      )
      .subscribe((entries) => {
        if (entries != null) {
          this.error = null;
          this.loaded = true;
          this.entries = entries;
          this.withJudge = entries.filter((e) => !!e.judge).length;
        }
      });
  }

  ngOnDestroy(): void {
    this.subscription.unsubscribe();
  }

  /** The submitted segment as text, e.g. "v_00042 0:12 - 0:21". */
  segment(entry: ApiJudgementQueueEntry): string {
    if (!entry.item) {
      return 'text';
    }
    if (entry.start == null && entry.end == null) {
      return entry.item;
    }
    return `${entry.item} ${JudgementQueueDialogComponent.clock(entry.start ?? 0)} - ${JudgementQueueDialogComponent.clock(entry.end ?? entry.start ?? 0)}`;
  }

  /** A duration as text, e.g. "8 s" or "2:05 min". */
  duration(ms: number | null | undefined): string {
    const seconds = Math.max(0, Math.round((ms ?? 0) / 1000));
    if (seconds < 60) {
      return `${seconds} s`;
    }
    return `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, '0')} min`;
  }

  /** A position in a video as minutes:seconds (with tenths, if it is not on a full second). */
  private static clock(ms: number): string {
    const total = Math.max(0, ms) / 1000;
    const minutes = Math.floor(total / 60);
    const seconds = total - minutes * 60;
    const text = Number.isInteger(seconds) ? String(seconds) : seconds.toFixed(1);
    return `${minutes}:${seconds < 10 ? '0' : ''}${text}`;
  }
}
