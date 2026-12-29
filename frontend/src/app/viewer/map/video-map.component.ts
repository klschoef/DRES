import { AfterViewInit, Component, ElementRef, Input, NgZone, OnChanges, OnDestroy, SimpleChanges, ViewChild } from '@angular/core';
import { MatCardModule } from '@angular/material/card';
import { Observable, of, Subscription } from 'rxjs';
import { catchError, exhaustMap, filter, map, startWith, withLatestFrom } from 'rxjs/operators';
import { ApiEvaluationInfo, ApiEvaluationMap, ApiEvaluationState, EvaluationAdministratorService } from '../../../../openapi';
import { AppConfig } from '../../app.config';
import { VideoMapArrangement } from './video-map-geometry';
import { videoMapSources } from './video-map-sources';
import { VideoMapSplit } from './video-map-split';
import { VideoMapSubmission, VideoMapView } from './video-map-view';

/**
 * The map of the media collection of the current task, tilted back like a floor, with the submissions of the task on
 * it: every submitted video is marked in the colour of its verdict, and every new submission is pointed out by
 * flying to its place on the map (see VideoMapView). For administrators.
 *
 * The map is usually shown to the room in which the participants sit. While a task is running, it therefore shows
 * nothing that tells them where to look: the server holds back the submissions whose place would give the target
 * away (see ApiEvaluationMap.withheld), and the labels name the users, not the videos. When the task has ended, what
 * was held back appears, the view flies to the correct submissions among it, and the labels name the videos, too.
 *
 * The map exists in up to two arrangements: in the order of the names of the videos, and arranged by the colours of
 * their thumbnails. Which one is shown is an input; a submitted video has a place in each of them.
 *
 * The component fills the window from its position downwards. At its upper edge it has a divider: dragged up or
 * down, it gives the task above the map less or more of the height of the window (see VideoMapSplit).
 */
@Component({
  selector: 'app-video-map',
  template: `
    <div
      #divider
      class="vm-divider"
      role="separator"
      aria-orientation="horizontal"
      tabindex="0"
      aria-label="Height of the task above the map"
      title="Drag to change the heights of the task and the map. Double-click for the automatic height."
    >
      <span class="vm-divider-grip"></span>
    </div>
    <mat-card appearance="outlined" class="vm-card">
      <div #host class="vm-host" [style.height.px]="height"></div>
    </mat-card>
  `,
  imports: [MatCardModule],
})
export class VideoMapComponent implements AfterViewInit, OnChanges, OnDestroy {
  @Input() info: Observable<ApiEvaluationInfo>;
  @Input() state: Observable<ApiEvaluationState>;

  /** The arrangement of the map to show. */
  @Input() arrangement: VideoMapArrangement = 'NAME';

  @ViewChild('host') host: ElementRef<HTMLElement>;
  @ViewChild('divider') divider: ElementRef<HTMLElement>;

  /** The divider between the task and the map; null, if the map is not shown below a task. */
  private split: VideoMapSplit | null = null;

  /** The height of the map in pixels. */
  height = 320;

  private view: VideoMapView | null = null;
  private subscription: Subscription | null = null;

  /** The map and the task the submissions on the map belong to. */
  private shown: string | null = null;

  /** True while submissions of the running task are held back, so that the map does not show them. */
  private held = false;

  /** What the server has said last, to show it again in the other arrangement at once. */
  private last: { state: ApiEvaluationState; result: ApiEvaluationMap | null; error: any; info: ApiEvaluationInfo | null } | null = null;

  private readonly onResize = () => this.fit();

  constructor(private admin: EvaluationAdministratorService, private config: AppConfig, private zone: NgZone) {}

  ngAfterViewInit(): void {
    /* The map draws itself many times per second while it moves; none of that concerns Angular. */
    this.zone.runOutsideAngular(() => {
      this.view = new VideoMapView(this.host.nativeElement, videoMapSources(this.config), { tilted: true, interactive: false });
      window.addEventListener('resize', this.onResize);
      /* The divider gives the task above the map more or less of the height; the map takes what is left. */
      const viewer = this.divider.nativeElement.closest<HTMLElement>('.vm-mode');
      if (viewer != null) {
        let storage: Storage | null = null;
        try {
          storage = window.localStorage;
        } catch (e) {
          /* No storage in this browser: the height is not remembered. */
        }
        this.split = new VideoMapSplit(viewer, this.divider.nativeElement, { onChange: () => this.fit(), storage });
      } else {
        this.divider.nativeElement.style.display = 'none';
      }
    });
    setTimeout(() => {
      /* Now the task is laid out as well: the remembered height can be checked against the room there is. */
      this.split?.restore();
      this.fit();
    });

    const teams = this.info.pipe(startWith(null as ApiEvaluationInfo));
    this.subscription = this.state
      .pipe(
        filter((state) => !!state && !!state.evaluationId),
        /* One request at a time: a state that arrives while the last request is still running is skipped. */
        exhaustMap((state) =>
          this.admin.getApiV2EvaluationAdminByEvaluationIdMap(state.evaluationId).pipe(
            map((result) => ({ state, result, error: null as any })),
            catchError((error) => of({ state, result: null as ApiEvaluationMap, error }))
          )
        ),
        withLatestFrom(teams)
      )
      .subscribe(([{ state, result, error }, info]) => {
        this.fit();
        this.last = { state, result, error, info };
        this.zone.runOutsideAngular(() => this.show(state, result, error, info));
      });
  }

  ngOnChanges(changes: SimpleChanges): void {
    if (changes.arrangement != null && !changes.arrangement.firstChange && this.last != null) {
      const { state, result, error, info } = this.last;
      this.zone.runOutsideAngular(() => this.show(state, result, error, info));
    }
  }

  ngOnDestroy(): void {
    window.removeEventListener('resize', this.onResize);
    this.split?.destroy();
    this.split = null;
    this.subscription?.unsubscribe();
    this.subscription = null;
    this.view?.destroy();
    this.view = null;
  }

  /** Brings the map up to date with what the server says. */
  private show(state: ApiEvaluationState, result: ApiEvaluationMap | null, error: any, info: ApiEvaluationInfo | null): void {
    const view = this.view;
    if (view == null) {
      return;
    }
    if (result == null) {
      view.setMap(null);
      view.setCaption('');
      view.setBanner(null);
      view.setMessage(error?.error?.description ?? 'The map could not be loaded.');
      this.shown = null;
      return;
    }
    const collection = result.collectionName ?? result.collectionId;
    if (result.map == null) {
      view.setMap(null);
      view.setCaption('');
      view.setMessage(
        result.generating
          ? `The map of the media collection "${collection}" is being generated.`
          : `There is no map of the media collection "${collection}" yet. An administrator can generate it in the management of the media collection (button "Video map").`
      );
      this.shown = null;
      return;
    }
    const byColor = this.arrangement === 'COLOR';
    if (byColor && !result.map.color) {
      /* A map that was generated before there was a second arrangement, or whose colours could not be sorted. */
      view.setMap(null);
      view.setCaption('');
      view.setBanner(null);
      view.setMessage(
        `The map of the media collection "${collection}" is not arranged by colour yet. ` +
          'An administrator can add that arrangement in the management of the media collection (button "Video map", then "Update map").'
      );
      this.shown = null;
      return;
    }
    view.setMessage(null);
    view.setMap({ ...result.map, arrangement: this.arrangement });
    view.setCaption(`${collection} · ${result.map.items.toLocaleString('en-US')} videos${byColor ? ' · arranged by colour' : ''}`);

    /* The submissions on the map are those of one task; with another task (or another map), the map starts anew. */
    const key = `${result.map.collectionId}|${result.map.version}|${this.arrangement}|${result.taskTemplateId}|${result.taskId ?? ''}`;
    const first = key !== this.shown;
    if (first) {
      view.clearSubmissions();
      this.shown = key;
      this.held = false;
    }
    if (result.hidden) {
      /* The type of the task hides its results while it is running: the room must not see where the submissions are. */
      const count = result.submissionCount ?? 0;
      view.setSubmissions([], false);
      view.setWithheld(0);
      view.setBanner(
        `The results of this task are hidden while it is running (${count} ${count === 1 ? 'submission' : 'submissions'} so far). ` +
          'They appear on the map when the task has ended.'
      );
      this.held = true;
      return;
    }
    view.setBanner(null);
    /* Of a running task with a fixed target, only the wrong submissions are listed; the others are counted. */
    const withheld = result.withheld ?? 0;
    view.setWithheld(withheld);
    const revealed = this.held && withheld === 0;
    this.held = withheld > 0;
    /*
     * New submissions are pointed out. What is there when the map is opened is only marked - unless the task has
     * just begun, in which case these are the first submissions and nobody has seen them yet. Of the submissions
     * that appear at the end of a task because they were held back, the correct ones are pointed out (that is where
     * the target was); the others are marked all at once.
     */
    const justBegun = state.taskStatus === 'RUNNING' && state.taskId === result.taskId && (state.timeElapsed ?? Infinity) <= 5;
    const announce = first && !justBegun ? false : revealed ? (submission: VideoMapSubmission) => submission.status === 'CORRECT' : true;
    /* The name of a video is what another team would have to type in: it is only shown when the task has ended. */
    const ended = result.taskStatus === 'ENDED';
    const colors = new Map<string, string>();
    (info?.teams ?? []).forEach((team) => colors.set(team.id, team.color));
    view.setSubmissions(
      (result.submissions ?? []).map((submission) => ({
        id: submission.id,
        index: (byColor ? submission.colorIndex : submission.index) ?? null,
        status: submission.status,
        who: submission.memberName,
        item: ended ? submission.itemName : null,
        color: colors.get(submission.teamId) ?? null,
      })),
      announce
    );
  }

  /** Makes the map as high as the window allows from its position downwards. */
  private fit(): void {
    const element = this.host?.nativeElement;
    if (element == null) {
      return;
    }
    const top = element.getBoundingClientRect().top + window.scrollY;
    const height = Math.max(260, Math.floor(window.innerHeight - top - 14));
    if (height !== this.height) {
      /* Set directly as well: the binding only follows with the next change detection. */
      this.height = height;
      element.style.height = `${height}px`;
      this.view?.resized();
    }
  }
}
