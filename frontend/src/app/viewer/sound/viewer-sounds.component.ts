import { Component, Input, OnDestroy, OnInit } from '@angular/core';
import { CommonModule } from '@angular/common';
import { MatIconModule } from '@angular/material/icon';
import { forkJoin, Observable, of, Subscription } from 'rxjs';
import { catchError, filter, map, sampleTime, switchMap } from 'rxjs/operators';
import { ApiEvaluationState, ApiScoreOverview, ApiSubmission, EvaluationScoresService, EvaluationService } from '../../../../openapi';
import { AppConfig } from '../../app.config';
import { SubmissionSoundTracker, ViewerSoundPlayer } from './viewer-sounds';

/**
 * Plays the sound effects of the viewer for submissions, whatever layout the viewer uses: a sound per submission
 * that is judged as correct (the more points, the higher the sound), judged as wrong or received and not judged
 * yet, and applause or a sad trombone when a task ends.
 *
 * Browsers only let a page play sound after a click or key press on it. Until then, a note is displayed.
 */
@Component({
  selector: 'app-viewer-sounds',
  template: `
    <button *ngIf="blocked" type="button" class="viewer-sound-blocked" (click)="enable()">
      <mat-icon inline>volume_off</mat-icon>
      <span>The browser blocks the sound. Click here to switch it on.</span>
    </button>
  `,
  styles: [
    `
      .viewer-sound-blocked {
        position: fixed;
        left: 12px;
        bottom: 12px;
        z-index: 900;
        display: inline-flex;
        align-items: center;
        gap: 6px;
        padding: 8px 14px;
        border: none;
        border-radius: 20px;
        background: #b26a00;
        color: #ffffff;
        font: inherit;
        cursor: pointer;
        box-shadow: 0 2px 8px rgba(0, 0, 0, 0.4);
      }
    `,
  ],
  imports: [CommonModule, MatIconModule],
})
export class ViewerSoundsComponent implements OnInit, OnDestroy {
  /** The state of the evaluation the viewer displays. */
  @Input() state: Observable<ApiEvaluationState>;

  /** True, while the browser does not let the page play sound and the sound is not muted. */
  blocked = false;

  private readonly player = new ViewerSoundPlayer();
  private readonly tracker = new SubmissionSoundTracker();
  private subscription: Subscription | null = null;

  /** The task and its status as of the last update; to notice when a task ends. */
  private lastTask: string | null = null;
  private lastStatus: string | null = null;

  constructor(
    private evaluationService: EvaluationService,
    private scoresService: EvaluationScoresService,
    private config: AppConfig
  ) {}

  ngOnInit(): void {
    this.player.init();
    this.subscription = this.state
      .pipe(
        filter((state) => !!state && !!state.evaluationId),
        sampleTime(2000),
        switchMap((state) =>
          /* Submissions and scores are fetched together, so that the points of a new submission are known. */
          forkJoin([
            this.evaluationService
              .getApiV2EvaluationByEvaluationIdSubmissionList(state.evaluationId)
              .pipe(catchError(() => of(null as ApiSubmission[]))),
            this.scoresService
              .getApiV2ScoreEvaluationByEvaluationIdCurrent(state.evaluationId)
              .pipe(catchError(() => of(null as ApiScoreOverview))),
          ]).pipe(map(([submissions, scores]) => ({ state, submissions, scores })))
        )
      )
      .subscribe(({ state, submissions, scores }) => this.update(state, submissions, scores));
  }

  ngOnDestroy(): void {
    this.subscription?.unsubscribe();
    this.subscription = null;
    this.player.destroy();
  }

  /** Called by a click on the note that the sound is blocked. */
  enable(): void {
    this.player.resume().then(() => (this.blocked = this.player.blocked && !this.muted));
  }

  private get muted(): boolean {
    return this.config.config?.effects?.mute === true;
  }

  private update(state: ApiEvaluationState, submissions: ApiSubmission[] | null, scores: ApiScoreOverview | null): void {
    const muted = this.muted;
    this.blocked = this.player.blocked && !muted;

    /* A task that was running at the last update and has ended now: applause, if anything was correct. */
    const task = `${state.evaluationId}:${state.taskId ?? state.taskTemplateId ?? ''}`;
    const ended = task === this.lastTask && this.lastStatus === 'RUNNING' && state.taskStatus === 'ENDED';
    this.lastTask = task;
    this.lastStatus = state.taskStatus ?? null;

    if (submissions == null) {
      return; /* Not available (e.g., participants are not allowed to see the submissions). */
    }
    const byTeam = scores?.scores != null ? new Map<string, number>(scores.scores.map((s) => [s.teamId, s.score])) : null;
    const events = this.tracker.update(task, submissions, byTeam);
    if (muted) {
      return;
    }
    this.player.playEvents(events);
    if (ended) {
      const anyCorrect = submissions.some((s) => (s.answers ?? []).some((a) => a.status === 'CORRECT'));
      this.player.playSample(anyCorrect ? 'applause' : 'sad_trombone');
    }
  }
}
