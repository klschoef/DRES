import { Component, Inject, OnDestroy, OnInit } from '@angular/core';
import { MAT_DIALOG_DATA, MatDialogRef } from '@angular/material/dialog';
import { BehaviorSubject, Subscription } from 'rxjs';
import { ApiAnswer, ApiJudgementRequest, ApiVerdictStatus } from '../../../../openapi';
import { describeView, hasDescription, styleOf, SubmissionView, SubmissionViewDialogData, SubmissionViewDialogResult, submitterOf, verdictOf } from './submission-view';

/**
 * Shows a submission to an administrator the way the judge view shows it to a judge: the description of the task
 * and the segment of the video in a loop (or the picture, or the text), in a frame in the colour of the verdict.
 * Unlike a judge, the administrator also sees who has submitted it.
 *
 * Opened from the judgement overview, a submission that still waits for its verdict can be rated here.
 */
@Component({
  selector: 'app-submission-view-dialog',
  templateUrl: './submission-view-dialog.component.html',
  styleUrls: ['./submission-view-dialog.component.scss'],
  standalone: false,
})
export class SubmissionViewDialogComponent implements OnInit, OnDestroy {
  /** The submission; null until it has arrived. */
  view: SubmissionView | null = null;

  /** Set, if the submission could not be fetched. */
  failure: string | null = null;

  /** The submission for the viewer of the judge view. */
  readonly request = new BehaviorSubject<ApiJudgementRequest | null>(null);

  /** True while a verdict is on its way to the server. */
  saving = false;

  readonly verdicts: ApiVerdictStatus[] = ['CORRECT', 'WRONG', 'UNDECIDABLE'];

  private loading: Subscription | null = null;

  constructor(
    public dialogRef: MatDialogRef<SubmissionViewDialogComponent, SubmissionViewDialogResult>,
    @Inject(MAT_DIALOG_DATA) public data: SubmissionViewDialogData
  ) {}

  ngOnInit(): void {
    this.loading = this.data.load().subscribe({
      next: (view) => {
        this.view = view;
        this.request.next({
          token: null,
          validator: '',
          taskDescription: view?.taskDescription ?? view?.task ?? '',
          answerSet: view?.answerSet,
        });
      },
      error: (err) => {
        this.failure =
          err?.status === 403 || err?.status === 404
            ? err?.error?.description ?? 'This submission cannot be shown.'
            : `The submission could not be loaded (${err?.error?.description ?? err?.status ?? 'no answer'}).`;
      },
    });
  }

  ngOnDestroy(): void {
    this.loading?.unsubscribe();
    this.loading = null;
    this.request.next(null);
    this.request.complete();
  }

  get answers(): ApiAnswer[] {
    return this.view?.answerSet?.answers ?? [];
  }

  /** True, if the task has a description to show: a task without one comes with its name, which the title has already. */
  get described(): boolean {
    return hasDescription(this.view);
  }

  get submitter(): string {
    return this.view ? submitterOf(this.view) : '';
  }

  get what(): string {
    return this.view ? describeView(this.view, this.data.sent) : '';
  }

  /** True, if the submission has arrived and there is nothing in it that can be played or shown. */
  get nothing(): boolean {
    return this.view != null && this.answers.length === 0;
  }

  /** What the client has sent, a line per answer; listed where there is nothing to show. */
  get sent(): string[] {
    return (this.data.sent ?? []).filter((line) => (line ?? '').trim().length > 0);
  }

  get verdict(): string {
    return this.view ? verdictOf(this.view) : '';
  }

  /** correct, wrong, unclear, or pending: the colour of the frame. */
  get style(): string {
    return styleOf(this.view);
  }

  /** True, if the submission can be rated here: it waits for its verdict, and whoever opened the dialog lets it be rated. */
  get ratable(): boolean {
    return this.data.rate != null && this.view != null && this.view.waiting === true;
  }

  word(verdict: ApiVerdictStatus): string {
    return verdict === 'CORRECT' ? 'Correct' : verdict === 'WRONG' ? 'Wrong' : 'Undecided';
  }

  icon(verdict: ApiVerdictStatus): string {
    return verdict === 'CORRECT' ? 'thumb_up' : verdict === 'WRONG' ? 'thumb_down' : 'live_help';
  }

  /** Rates the submission and closes the dialog. */
  rate(verdict: ApiVerdictStatus): void {
    if (!this.ratable || this.saving) {
      return;
    }
    this.saving = true;
    this.data.rate(verdict).subscribe({
      next: (message) => {
        this.saving = false;
        this.dialogRef.close({ rated: verdict, message });
      },
      error: (err) => {
        this.saving = false;
        this.failure = `The verdict could not be placed (${err?.error?.description ?? err?.status ?? 'no answer'}).`;
      },
    });
  }

  close(): void {
    this.dialogRef.close();
  }
}
