import { AfterViewInit, Component, ElementRef, Input, OnDestroy, ViewChild } from '@angular/core';
import {BehaviorSubject, combineLatest, from, interval, mergeMap, Observable, of, Subscription} from 'rxjs';
import {
  catchError,
  delayWhen, distinctUntilChanged, filter,
  map,
  repeat,
  shareReplay,
  switchMap,
  take,
  tap,
  withLatestFrom,
} from 'rxjs/operators';
import { AppConfig } from '../app.config';
import { loadHintInParts } from './hint-loader';
import {
  ApiContentElement, ApiContentType, ApiEvaluationInfo,
  ApiEvaluationState,
  ApiHintContent,
  ApiTargetContent,
  EvaluationService
} from '../../../openapi';

/**
 * Internal enumeration used for TaskViewerComponent.
 */
enum ViewerState {
  VIEWER_UNKNOWN = 0,
  VIEWER_WAITING_FOR_TASK,
  VIEWER_SYNC,
  VIEWER_COUNTDOWN,
  VIEWER_PLAYBACK,
  VIEWER_TASK_ENDED
}

@Component({
    selector: 'app-task-viewer',
    templateUrl: './task-viewer.component.html',
    styleUrls: ['./task-viewer.component.scss'],
    standalone: false
})
export class TaskViewerComponent implements AfterViewInit, OnDestroy {
  @Input() evaluationId: Observable<string>;

  /** Observable for information about the current run. Usually queried once when the view is loaded. */
  @Input() info: Observable<ApiEvaluationInfo>;

  /** Observable for information about the current run's {@link ApiEvaluationState}. */
  @Input() state: Observable<ApiEvaluationState>;

  /** Observable that fires whenever a task starts. Emits the {@link ApiEvaluationState} that triggered the fire. */
  @Input() taskStarted: Observable<ApiEvaluationState>;

  /** Observable that fires whenever a task ends. Emits the {@link ApiEvaluationState} that triggered the fire. */
  @Input() taskEnded: Observable<ApiEvaluationState>;

  /** Observable that fires whenever the active task template changes. Emits the {@link ApiEvaluationState} that triggered the fire. */
  @Input() taskChanged: Observable<ApiEvaluationState>;

  /** True to fit text hints to the available space (see TextObjectPreviewComponent.fit). */
  @Input() fitText = false;

  /** Seconds duration remaining for early warning. Default is 60 */
  @Input() earlyWarningThreshold: number = 60;

  /** Seconds duration remaining for late warning. Default is 30 */
  @Input() lateWarningThreshold: number = 30;

  /** Observable that fires whenever the active task template changes. Emits the {@link ApiEvaluationState} that triggered the fire. */
  currentTaskName: Observable<string>;

  /** Time that is still left (only when a task is running). */
  timeLeft: Observable<number>;

  /** Time that has elapsed (only when a task is running). */
  timeElapsed: Observable<number>;

  /** A {@link BehaviorSubject} of task countdown objects. */
  taskCountdown: BehaviorSubject<number> = new BehaviorSubject(null);

  /** The current {@link ViewerState} of this {@link TaskViewerComponent}. */
  viewerState: BehaviorSubject<ViewerState> = new BehaviorSubject(ViewerState.VIEWER_UNKNOWN);

  /** Reference to the current {@link ApiHintContent}. */
  currentTaskHint = new BehaviorSubject<ApiHintContent | null>(null);

  /**
   * True, if the server does not hand out the hint of the task that is running to this user (participants, if that
   * is switched off for the evaluation); the viewer then points to the main screen instead of displaying the task.
   */
  hintWithheld = false;

  /** Subscription related to {@link currentTaskHint}. */
  currentTaskHintSubscription: Subscription

  /** Reference to the {@link ApiHintContent} of the current {@link ApiHintContent}. */
  currentHintContent: Observable<ApiContentElement>;

  /** Reference to the current {@link ApiTargetContent}. */
  currentTargetContent: Observable<ApiContentElement>;

  /** The subscription associated with the current viewer state. */
  viewerStateSubscription: Subscription;

  /** Reference to the audio elements used during countdown. */
  @ViewChild('audio_beep_1') beep1: ElementRef<HTMLAudioElement>;
  @ViewChild('audio_beep_2') beep2: ElementRef<HTMLAudioElement>;
  @ViewChild('audio_ding') ding: ElementRef<HTMLAudioElement>;
  @ViewChild('audio_glass') glass: ElementRef<HTMLAudioElement>;

  constructor(protected runService: EvaluationService, public config: AppConfig) {}

  private playOnce(audio: HTMLAudioElement) {
    if (this.config.config.effects.mute) {
      return
    }
    /* Start from the beginning, also if the sound is still playing from the last time. */
    try {
      audio.currentTime = 0;
    } catch (e) {
      /* Not loaded yet; it then starts from the beginning anyway. */
    }
    audio
        .play()
        .catch((reason) => console.warn('Failed to play audio effects due to an error:', reason))
        .then(() => {});
  }

  /**
   * Requests the hint of the given task from the server.
   *
   * @param task The state of the evaluation that identifies the task.
   * @param first True for the first request for the task; the viewer then also reports that it is ready.
   */
  private loadHint(task: ApiEvaluationState, first: boolean): Observable<ApiHintContent | null> {
    return this.runService.getHintForTaskTemplateId(task.evaluationId, task.taskTemplateId).pipe(
      tap(() => (this.hintWithheld = false)),
      catchError((e) => {
        if (e?.status !== 403) {
          console.error("[TaskViewerComponent] Could not load current query hint due to an error.", e);
        }
        /* A task that has been started, but its hint is refused: the user is not meant to see it in this viewer. */
        this.hintWithheld = e?.status === 403 && !!task.taskId;
        return of(null);
      }),
      tap(() => {
        /* Only report ready for a task that has been started; the server waits for this before the task runs. */
        if (first && task.taskId) {
          this.runService.getApiV2EvaluationByEvaluationIdByTaskIdReady(task.evaluationId, task.taskTemplateId).pipe(
            catchError(() => of(null))
          ).subscribe();
        }
      })
    );
  }

  /**
   * Create a subscription for task changes.
   */
  ngAfterViewInit(): void {
    /*  Observable for the current query hint. */
    /*
     * The hint is requested whenever the task template changes (this registers the viewer with the server) and
     * again once a task has been started: before that, the server does not hand out hints to participants.
     *
     * While a task runs, participants only get the parts of its hint that are displayed already. The server then
     * announces when the next part follows, and the hint is requested again at that time (see loadHintInParts).
     */
    this.currentTaskHintSubscription = this.state.pipe(
      distinctUntilChanged((s1, s2) => s1.taskTemplateId === s2.taskTemplateId && s1.taskId === s2.taskId),
      switchMap((task) => loadHintInParts(task, this.state, (first) => this.loadHint(task, first)))
    ).subscribe(n => this.currentTaskHint.next(n))


    /*  Observable for the current query target. */
    const currentTaskTarget = this.taskEnded.pipe(
      withLatestFrom(this.evaluationId),
      switchMap(([task, evaluationId]) =>
        this.runService.getTargetForTaskTemplateId(evaluationId, task.taskTemplateId).pipe(
          catchError((e) => {
            /* 403: the user is not allowed to see the target (e.g., a participant or a judge); nothing to display. */
            if (e?.status !== 403) {
              console.error('[TaskViewerComponent] Could not load current task target due to an error.', e);
            }
            return of(null);
          })
        )
      ),
      shareReplay({ bufferSize: 1, refCount: true })
    );


    /*
     * This is the main switch that updates the viewer's state and the only actual subscription.
     *
     * IMPORTANT: Unsubscribe onDestroy.
     */
    this.viewerStateSubscription = this.state.subscribe((s) => {
      // this.timeElapsed = of(s.timeElapsed)
      switch (s.taskStatus) {
        case 'NO_TASK':
        case 'CREATED':
          this.viewerState.next(ViewerState.VIEWER_WAITING_FOR_TASK);
          break;
        case 'PREPARING':
          this.viewerState.next(ViewerState.VIEWER_SYNC);
          break;
        case 'RUNNING':
          if (s.timeElapsed < 0) {
            const countdown = Math.abs(s.timeElapsed) - 1;
            this.viewerState.next(ViewerState.VIEWER_COUNTDOWN);
            this.taskCountdown.next(countdown);
            if (countdown > 0) {
              this.playOnce(this.beep1.nativeElement);
            } else {
              this.playOnce(this.beep2.nativeElement);
            }
          } else {
            this.viewerState.next(ViewerState.VIEWER_PLAYBACK);
          }
          break;
        case 'ENDED':
            return this.viewerState.next(ViewerState.VIEWER_TASK_ENDED);
      }
    });

    /* Map task target to representation used by viewer. */
    this.currentTargetContent = currentTaskTarget.pipe(
      mergeMap((h: ApiHintContent) => {
        console.log("TARGET HINT, ", h)
        if (!h) {
          return from([]);
        }
        return from(h.sequence).pipe(
          delayWhen<ApiContentElement>((c: ApiContentElement) => interval(1000 * c.offset)),
          repeat({delay: 1000}) /* we **want** an infinite loop here, so we do not limit the repetitions (but delay by 1s */
        );
      })
    );

    /* Map task hint to representation used by viewer. */
    this.currentHintContent = this.currentTaskHint.pipe(
      filter(h => h != null),
      switchMap((hint) => {
        return this.timeElapsed.pipe(
            take(1),
            mergeMap((timeElapsed) => {
            const actualTimeElapsed = Math.max(timeElapsed, 0);
            const sequence = [];
            if (hint) {
              const largest = new Map<ApiContentType, ApiContentElement>();
              hint.sequence.forEach((c) => {
                if (c.offset >= actualTimeElapsed) {
                  sequence.push(c);
                } else if (!largest.has(c.contentType)) {
                  largest.set(c.contentType, c);
                  sequence.push(c);
                } else if (largest.get(c.contentType).offset < c.offset) {
                  sequence.splice(sequence.indexOf(largest.get(c.contentType)));
                  largest.set(c.contentType, c);
                  sequence.push(c);
                }
              });
            }

            return from(sequence).pipe(
              delayWhen<any>((c) => interval(Math.max(0, 1000 * (c.offset - actualTimeElapsed)))),
              map((t, index) => {
                if (index > 0) {
                  this.playOnce(this.ding.nativeElement);
                }
                return t;
              })
            );
          })
        );
      }),
      shareReplay({ bufferSize: 1, refCount: true })
    );

    /* Observable for the name of the current task. */
    this.currentTaskName = combineLatest([this.info, this.taskChanged]).pipe(
        map(([info, state]) => info.taskTemplates.find(t => t.templateId == state.taskTemplateId)?.name)
    )


    /* Observable for the time that is still left. */
    this.timeLeft = this.state.pipe(
      map((s) => s.timeLeft) /* Compensating for added countdown. */,
      tap((t) => {
        if (t === this.lateWarningThreshold || t === this.earlyWarningThreshold) {
          this.playOnce(this.glass.nativeElement); /* Reminder that time is running out. */
        }
      })
    );

    /* Observable for the time that has elapsed. */
    this.timeElapsed = this.state.pipe(map((s) => s.timeElapsed));
  }

  /**
   * Cleanup all subscriptions.
   */
  ngOnDestroy(): void {
    this.viewerStateSubscription.unsubscribe(); /* IMPORTANT! */
    this.viewerStateSubscription = null;
    this.currentTaskHintSubscription.unsubscribe()
    this.currentTaskHintSubscription = null;
  }

  /**
   * Formats a given number of seconds into a time format hh:mm:ss.
   *
   * @param sec The number of seconds to convert.
   */
  public toFormattedTime(sec?: number): string {
    if (sec) {
      const hours = Math.floor(sec / 3600);
      const minutes = Math.floor(sec / 60) % 60;
      const seconds = sec % 60;

      return [hours, minutes, seconds]
        .map((v) => (v < 10 ? "0" + v : v))
        .filter((v, i) => v !== "00" || i > 0)
        .join(":");
    } else {
      return "∞";
    }
  }
}
