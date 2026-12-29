import { AfterViewInit, Component, ElementRef, Input, NgZone, OnDestroy, ViewChild } from '@angular/core';
import { combineLatest, Observable, Subscription } from 'rxjs';
import { ApiEvaluationInfo, ApiEvaluationState, ApiScoreProgress, EvaluationScoresService } from '../../../../openapi';
import { AppConfig } from '../../app.config';
import { ScoreScope } from '../score-scope.interceptor';
import { WinnerData } from './task-winners-model';
import { TaskWinnersView } from './task-winners-view';

/**
 * The winner animation of the viewer: when a task of a synchronous evaluation has ended, a panel at the bottom of the
 * window shows the best users of the task (or the best teams, while the viewer displays team scores) and how their
 * scores developed in the course of the task.
 *
 * The animation starts by itself when the viewer sees the result of a task become final: when it sees the task end,
 * or finds it ended with verdicts missing, as soon as all submissions of the task have a verdict. Nobody is shown as
 * the winner while judges are still at work. After that, and for a task whose result was already final when the
 * viewer was opened, it can be played with {@link replay} for as long as the task is the current one; while verdicts
 * are missing, it then says that the result is not final.
 *
 * The server only hands out the data if the evaluation is set to show the animation; so the setting takes effect
 * with the next task that ends, without the viewers being reloaded.
 */
@Component({
  selector: 'app-task-winners',
  template: `<div #host class="tw-host"></div>`,
  imports: []
})
export class TaskWinnersComponent implements AfterViewInit, OnDestroy {
  /** How often the server is asked again while the animation waits for the verdicts of a task, in milliseconds. */
  static readonly REFRESH_MS = 2000;

  /**
   * The viewer learns the state of the evaluation once per second, give or take some milliseconds, and asks the server
   * when it does. A request counts as due this much earlier, in milliseconds: otherwise a state that arrives a moment
   * early would put it off by another second.
   */
  static readonly TOLERANCE_MS = 250;

  /** After this many requests in a row that failed, the animation does not start by itself anymore. */
  static readonly MAX_FAILURES = 5;

  @Input() info: Observable<ApiEvaluationInfo>;
  @Input() state: Observable<ApiEvaluationState>;

  @ViewChild('host') host: ElementRef<HTMLElement>;

  /**
   * True, if there is an animation to play: the current task has ended, somebody scored in it and the evaluation is
   * set to show the animation.
   */
  available = false;

  /** True, while the animation is on display. */
  showing = false;

  private view: TaskWinnersView | null = null;
  private subscription: Subscription | null = null;
  private request: Subscription | null = null;

  /** The evaluation and its task that has ended and is the current one; null, if there is none. */
  private evaluationId: string | null = null;
  private taskId: string | null = null;

  /** True, if the animation is to start by itself for the task, once its result is final. */
  private auto = false;

  /** True, once the final result of the task has been on display here; it is not announced a second time. */
  private announced = false;

  /** The state of the evaluation as of the previous poll. */
  private previous: ApiEvaluationState | null = null;

  /** The teams of the evaluation by their IDs (for colours). */
  private colors = new Map<string, string>();

  /** When the server was last asked, and how many requests have failed in a row. */
  private lastRequest = 0;
  private failures = 0;

  constructor(private scoreService: EvaluationScoresService, private config: AppConfig, private zone: NgZone) {}

  ngAfterViewInit(): void {
    this.view = new TaskWinnersView(this.host.nativeElement);
    this.subscription = combineLatest([this.state, this.info]).subscribe(([state, info]) => this.onState(state, info));
  }

  ngOnDestroy(): void {
    this.subscription?.unsubscribe();
    this.subscription = null;
    this.request?.unsubscribe();
    this.request = null;
    this.view?.destroy();
    this.view = null;
  }

  /** Plays the animation of the current task from its start, with what the server says now. */
  replay(): void {
    if (this.evaluationId != null && this.taskId != null) {
      this.load(true);
    }
  }

  /** Called with every state of the evaluation the viewer polls (once per second). */
  private onState(state: ApiEvaluationState, info: ApiEvaluationInfo): void {
    if (state == null) {
      return;
    }
    (info?.teams ?? []).forEach((team) => this.colors.set(team.id, team.color));

    /* Only in a synchronous evaluation do all teams work on the same task at the same time. */
    const ended = info?.type === 'SYNCHRONOUS' && state.taskStatus === 'ENDED' && !!state.taskId;
    const taskId = ended ? state.taskId : null;
    if (taskId !== this.taskId) {
      /* Another task, or the next one is being prepared: whatever is on display is about a task that is not the current one anymore. */
      this.forget();
      this.evaluationId = state.evaluationId;
      this.taskId = taskId;
      if (taskId != null) {
        /* The viewer has seen the task end, if it was running a moment ago. A task that had ended before is not announced again. */
        this.auto = this.previous?.taskId === taskId && this.previous?.taskStatus === 'RUNNING';
        this.load(false);
      }
    } else if (taskId != null && this.auto && this.request == null && Date.now() - this.lastRequest >= TaskWinnersComponent.REFRESH_MS - TaskWinnersComponent.TOLERANCE_MS) {
      /* Waiting for the verdicts of the task: has the last one arrived? For that, the short form of the answer will do. */
      this.load(false, true);
    }
    this.previous = state;
  }

  /**
   * Asks the server how the scores of the current task developed.
   *
   * @param play True to play the animation with the answer in any case; otherwise, it is only played if it is to
   * start by itself and the result is final.
   * @param brief True to ask for the short form of the answer: who is listed and how many verdicts are missing,
   * without how the scores developed. If it says that the animation is due, the whole answer is asked for.
   */
  private load(play: boolean, brief = false): void {
    const evaluationId = this.evaluationId;
    const taskId = this.taskId;
    this.request?.unsubscribe();
    this.request = null;
    this.lastRequest = Date.now();
    const scope = ScoreScope.team ? 'team' : undefined;
    const answer = brief
      ? this.scoreService.getApiV2ScoreEvaluationByEvaluationIdProgressByTaskId(evaluationId, taskId, scope, undefined, true)
      : this.scoreService.getApiV2ScoreEvaluationByEvaluationIdProgressByTaskId(evaluationId, taskId, scope);
    const request = answer
      .subscribe({
        next: (progress) => {
          this.request = null;
          this.failures = 0;
          if (taskId !== this.taskId) {
            return; /* The answer is about a task that is not the current one anymore. */
          }
          const data = this.dataOf(progress);
          this.available = data != null;
          if (progress?.enabled === true && progress.pending > 0 && !this.announced) {
            /* Judges are still at work: whoever is watching now has not seen the result yet, and sees it once it is final. */
            this.auto = true;
          }
          if (progress?.enabled !== true || (data == null && !(progress.pending > 0))) {
            /* Switched off for the evaluation, or nobody scored and no verdict is missing: there is nothing to wait for. */
            this.auto = false;
          }
          if (data != null && (play || (this.auto && data.pending === 0 && !this.showing))) {
            if (brief) {
              /* The animation is due; what it shows was left out of this answer. */
              this.load(play);
              return;
            }
            if (data.pending === 0) {
              /* The final result is on display now. */
              this.auto = false;
              this.announced = true;
            }
            this.play(data);
          }
        },
        error: () => {
          this.request = null;
          if (++this.failures >= TaskWinnersComponent.MAX_FAILURES) {
            this.auto = false;
          }
        },
      });
    /* An answer that was there at once has been dealt with by now (and may have led to the next request). */
    if (!request.closed) {
      this.request = request;
    }
  }

  /** What the animation shows for an answer of the server; null, if there is nothing to show. */
  private dataOf(progress: ApiScoreProgress): WinnerData | null {
    if (progress?.enabled !== true || !(progress.series?.length > 0)) {
      return null;
    }
    return {
      taskName: progress.taskName,
      taskGroup: progress.taskGroup,
      team: progress.team === true,
      duration: progress.duration,
      pending: progress.pending ?? 0,
      scored: progress.scored ?? progress.series.length,
      entries: progress.series.map((series) => ({
        id: series.teamId,
        name: series.name,
        rank: series.rank,
        score: series.score,
        steps: series.steps ?? [],
        color: this.colors.get(series.teamId) ?? null,
        logoUrl: this.config.resolveApiUrl(`/template/logo/${series.teamId}`),
      })),
    };
  }

  private play(data: WinnerData): void {
    /* The animation draws many times per second; Angular does not have to look at the page every time. */
    this.zone.runOutsideAngular(() => this.view?.play(data, () => this.zone.run(() => (this.showing = this.view?.showing === true))));
    this.showing = this.view?.showing === true;
  }

  /** Forgets the task the component knew: nothing is on display, nothing is asked for, nothing starts by itself. */
  private forget(): void {
    this.request?.unsubscribe();
    this.request = null;
    this.view?.close(true);
    this.available = false;
    this.auto = false;
    this.announced = false;
    this.failures = 0;
  }
}
