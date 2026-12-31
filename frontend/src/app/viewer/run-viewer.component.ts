import {AfterViewInit, Component, Inject, OnDestroy, OnInit, ViewContainerRef, DOCUMENT} from '@angular/core';
import { ActivatedRoute, ActivationEnd, Params, Router } from "@angular/router";
import {BehaviorSubject, combineLatest, interval, merge, mergeMap, Observable, of, Subscription, zip} from 'rxjs';
import {
  catchError,
  filter,
  map,
  pairwise,
  shareReplay,
  switchMap, takeWhile, tap
} from "rxjs/operators";
import { AppConfig } from '../app.config';
import { MatSnackBar, MatSnackBarRef } from '@angular/material/snack-bar';
import { Position } from './model/run-viewer-position';
import { Widget } from './model/run-viewer-widgets';

import {Title} from '@angular/platform-browser';
import {ApiEvaluationInfo, ApiEvaluationState, ApiRole, EvaluationService} from '../../../openapi';
import { AuthenticationService } from '../services/session/authentication.sevice';
import {Overlay} from "@angular/cdk/overlay";
import { ViewerPreset } from './model/run-viewer-preset';
import { ViewerDefaultLayout } from './model/viewer-default-layout';
import { ViewerIdentity } from './viewer-identity.interceptor';
import { ScoreScope } from './score-scope.interceptor';
import { VideoMapArrangement } from './map/video-map-geometry';

@Component({
    selector: 'app-run-viewer',
    templateUrl: './run-viewer.component.html',
    styleUrls: ['./run-viewer.component.scss'],
    standalone: false
})
export class RunViewerComponent implements OnInit, AfterViewInit, OnDestroy {

  /** Observable for current run ID. */
  evaluationId: Observable<string>;

  /** Observable for information about the current run. Usually queried once when the view is loaded. */
  info: Observable<ApiEvaluationInfo>;

  /** Observable for information about the current run's {@link ApiEvaluationState}. */
  state: Observable<ApiEvaluationState>;

  /** Observable that fires whenever a task starts. Emits the {@link ApiEvaluationState} that triggered the fire. */
  taskStarted: Observable<ApiEvaluationState>;

  /** Observable that fires whenever a task ends. Emits the {@link ApiEvaluationState} that triggered the fire. */
  taskEnded: Observable<ApiEvaluationState>;

  /** Observable that fires whenever the active task template changes. Emits the {@link ApiEvaluationState} that triggered the fire. */
  taskChanged: Observable<ApiEvaluationState>;

  /** Observable of the {@link Widget} that should be displayed on the left-hand side. */
  leftWidget: Observable<Widget>;

  /** Observable of the {@link Widget} that should be displayed on the right-hand side. */
  rightWidget: Observable<Widget>;

  /** Observable of the {@link Widget} that should be displayed at the center. */
  centerWidget: Observable<Widget>;

  /** Observable of the {@link Widget} that should be displayed at the bottom. */
  bottomWidget: Observable<Widget>;

  noUi: Observable<boolean>;

  /** True once this viewer has been replaced by a viewer the same user opened later (only one viewer per user is allowed). */
  replaced = new BehaviorSubject<boolean>(false);

  /** True once polling of the evaluation state has been given up (evaluation ended or access denied). */
  private stopped = false;

  // Pre-defined layout configurations
  layoutPresets: ViewerPreset[] = [
    {
      name: 'Original View',
      icon: 'dashboard',
      config: { left: 'task_type_score', center: 'player', right: 'competition_score', bottom: 'team_score' }
    },
    {
      name: 'Compact View',
      icon: 'view_compact',
      config: { left: 'scoreboard', center: 'player', right: 'compact_score_graph', bottom: 'compact_team_score' }
    },
    {
      name: 'View with Submissions',
      icon: 'assignment_turned_in',
      config: { left: 'scoreboard', center: 'player', right: 'recent_submissions', bottom: 'compact_team_score' }
    },
    {
      /* For many teams: scrollable score lists sorted by score, and team tiles that are sorted by score, too. */
      name: 'Ranked View',
      icon: 'leaderboard',
      config: { left: 'ranked_group_score', center: 'player_fit', right: 'ranked_competition_score', bottom: 'ranked_team_score' }
    },
    {
      /* As the Ranked View, but the team tiles keep their order and the bar scrolls to the teams whose score changes. */
      name: 'Ranked View, fixed team bar',
      icon: 'view_week',
      config: { left: 'ranked_group_score', center: 'player_fit', right: 'ranked_competition_score', bottom: 'follow_team_score' }
    }
  ];

  /** Cached config */
  private p: any;

  /**
   * Constructor; extracts the runId and keeps a local reference.
   */
  constructor(
    private router: Router,
    private activeRoute: ActivatedRoute,
    private config: AppConfig,
    private runService: EvaluationService,
    private snackBar: MatSnackBar,
    private titleService: Title,
    private overlay: Overlay,
    @Inject(DOCUMENT) private document: Document,
    private _viewContainerRef: ViewContainerRef,
    private authenticationService: AuthenticationService
  ) {

    /** Observable for the current run ID. */
    this.evaluationId = this.activeRoute.params.pipe(
      map((a) => {
        /* A hack since our custom url serializer kicks in too late */
        if (a.runId.includes(';')) {
          return a.runId.split(';')[0];
        } else if (a.runId.includes('%')) {
          return a.runId.split('%')[0];
        } else {
          return a.runId;
        }
      }),
      shareReplay({ bufferSize: 1, refCount: true })
    );

    /** Observable for the currently selected Widget. Also sets reasonable defaults */
    this.centerWidget = this.activeRoute.paramMap.pipe(
      map((a) => this.resolveWidgetFromParams(a, 'center')),
      shareReplay({ bufferSize: 1, refCount: true })
    );
    this.leftWidget = this.activeRoute.paramMap.pipe(
      map((a) => this.resolveWidgetFromParams(a, 'left')),
      shareReplay({ bufferSize: 1, refCount: true })
    );
    this.rightWidget = this.activeRoute.paramMap.pipe(
      map((a) => this.resolveWidgetFromParams(a, 'right')),
      shareReplay({ bufferSize: 1, refCount: true })
    );
    this.bottomWidget = this.activeRoute.paramMap.pipe(
      map((a) => this.resolveWidgetFromParams(a, 'bottom')),
      shareReplay({ bufferSize: 1, refCount: true })
    );
    this.noUi = this.activeRoute.paramMap.pipe(
      map((a) => {
        console.log("A", a);
        const map = this.parseMatrixParams(a.get('runId'))
        return Object.keys(map).includes("noUi") && map['noUi'] === "true"
      })
    )

    /* Basic observable for general run info; this information is static and does not change over the course of a run. */
    this.info = this.evaluationId.pipe(
      switchMap((evaluationId) =>
        this.runService.getApiV2EvaluationByEvaluationIdInfo(evaluationId).pipe(
          catchError((err, o) => {
            console.log(
              `[RunViewerComponent] There was an error while loading information in the current run: ${err?.message}`
            );
            this.snackBar.open(`There was an error while loading information in the current run: ${err?.message}`, null, {
              duration: 5000,
            });
            if (err.status === 404) {
              this.router.navigate(['/template/list']);
            }
            return of(null);
          }),
          filter((q) => q != null)
        )
      ),
      shareReplay({ bufferSize: 1, refCount: true })
    );

    /* From now on, the state polls of this tab identify it as a viewer (see ViewerIdentityInterceptor). */
    ViewerIdentity.active = true;

    this.state = interval(1000).pipe(
      takeWhile(() => !this.replaced.value && !this.stopped),
      /* While the server cannot be asked (not logged in anymore, or not reachable), it is tried less often. */
      filter((tick) => this.problem.value == null || tick % RunViewerComponent.RETRY_EVERY === 0),
      mergeMap(() => this.evaluationId)
    ).pipe(
      switchMap((id) => this.runService.getApiV2EvaluationByEvaluationIdState(id).pipe(
        tap(() => this.recovered()),
        /* Errors are handled per request: a single failed poll (e.g., a network hiccup) must not stop the viewer. */
        catchError((err) => {
          if (err?.status === 409) {
            /* The user has opened another viewer; this one stops. */
            this.replaced.next(true);
            return of(null);
          }
          console.log(
            `[RunViewerComponent] There was an error while loading information in the current run state: ${err?.message}`
          );
          const problem = RunViewerComponent.problemOf(err?.status);
          if (problem != null) {
            /*
             * The server has been restarted and does not know the user anymore, or it cannot be reached at the moment.
             * The viewer says so in one place and keeps trying, instead of a message with every request that fails.
             */
            this.errorBar?.dismiss();
            this.errorBar = null;
            this.errorText = null;
            this.loginReason = problem === 'LOGIN' ? RunViewerComponent.reasonOf(err) : null;
            if (this.problem.value !== problem) {
              this.problem.next(problem);
            }
            return of(null);
          }
          const message = `There was an error while loading information in the current run: ${err?.message}`;
          if (err?.status === 404 || err?.status === 403) {
            /* The viewer stops asking, so this is said once. */
            this.snackBar.open(message, null, { duration: 5000 });
            this.stopped = true;
          } else if (this.errorText !== message) {
            /* Said once and left on display until the server answers again: not anew with every request that fails. */
            this.errorText = message;
            this.errorBar = this.snackBar.open(message);
          }
          if (err?.status === 404) {
            this.router.navigate(['/evaluation/list']);
          }
          return of(null);
        })
      )),
      filter((q) => q != null),
      shareReplay({ bufferSize: 1, refCount: true })
    );

    /* Basic observable that fires when a task starts.  */
    this.taskStarted = merge(of(null as ApiEvaluationState), this.state).pipe(
      pairwise(),
      filter(([s1, s2]) => (s1 === null || s1.taskStatus === 'PREPARING') && s2.taskStatus === 'RUNNING'),
      map(([s1, s2]) => s2),
      shareReplay({ bufferSize: 1, refCount: true })
    );

    /* Basic observable that fires when a task ends.  */
    this.taskEnded = merge(of(null as ApiEvaluationState), this.state).pipe(
      pairwise(),
      filter(([s1, s2]) => (s1 === null || s1.taskStatus === 'RUNNING') && s2.taskStatus === 'ENDED'),
      map(([s1, s2]) => s2),
      shareReplay({ bufferSize: 1, refCount: true })
    );

    /* Observable that tracks the currently active task. */
    this.taskChanged = merge(of(null as ApiEvaluationState), this.state).pipe(
      pairwise(),
      filter(([s1, s2]) => s1 === null || s1.taskTemplateId !== s2.taskTemplateId),
      map(([s1, s2]) => s2),
      shareReplay({ bufferSize: 1, refCount: true })
    );

    this.info.subscribe((info: ApiEvaluationInfo) => {
        this.titleService.setTitle(info.name + ' - DRES');
    })

    /* Who may judge gets a button to the judge view: administrators and judges, as in the list of evaluations. */
    this.judgeSubscription = this.authenticationService.user.pipe(catchError(() => of(null))).subscribe((user) => {
      this.canJudge = user?.role === ApiRole.ADMIN || user?.role === ApiRole.JUDGE;
    });

    /* The map of the media collection can take the place of the scores: for administrators, in the ranked layouts. */
    this.mapSubscription = combineLatest([
      this.authenticationService.user.pipe(catchError(() => of(null))),
      this.info,
      this.bottomWidget
    ]).subscribe(([user, info, bottom]) => {
      this.mapAvailable = user?.role === ApiRole.ADMIN
        && info?.type === 'SYNCHRONOUS'
        && RunViewerComponent.MAP_LAYOUTS.includes(bottom?.name);
    });
    try {
      const remembered = this.document.defaultView.sessionStorage.getItem(RunViewerComponent.MAP_VIEW_KEY);
      /* 'true' is what was remembered when there was only the map in the order of the names. */
      this.mapView = remembered === 'COLOR' ? 'COLOR' : remembered === 'NAME' || remembered === 'true' ? 'NAME' : null;
    } catch (e) {
      /* No storage in this browser; the map is off until it is switched on. */
    }
  }

  /** The widgets at the bottom of the layouts in which the map can be shown ("Ranked View" and "Ranked View, fixed team bar"). */
  private static readonly MAP_LAYOUTS = ['ranked_team_score', 'follow_team_score'];

  /** Where the browser remembers which map is switched on, so that it is still on after the page has been reloaded. */
  private static readonly MAP_VIEW_KEY = 'dres.viewer.map';

  /**
   * The map of the media collection the user has switched to from the scores (see mapMode): the videos in the
   * order of their names, or arranged by the colours of their thumbnails. Null while the scores are shown.
   */
  mapView: VideoMapArrangement | null = null;

  /** True, if the map can be shown: to an administrator, in one of the ranked layouts of a synchronous evaluation. */
  mapAvailable = false;

  private mapSubscription: Subscription;

  /** While the server cannot be asked for the state of the evaluation, it is asked with every so many-th second only. */
  static readonly RETRY_EVERY = 3;

  /**
   * Why the viewer cannot ask the server for the state of the evaluation at the moment: 'LOGIN', if the server does
   * not know the user anymore (it has been restarted, or the session has ended); 'OFFLINE', if the server cannot be
   * reached. Null, if all is well. The viewer keeps trying and continues by itself.
   */
  problem = new BehaviorSubject<'LOGIN' | 'OFFLINE' | null>(null);

  /**
   * Why the user has to log in again, if the server has said so: it does when the login was ended from outside, by an
   * administrator or by a later login of the same user (one login per user). Null otherwise.
   */
  loginReason: string | null = null;

  /** What the server says about why a request was refused, if it says anything of its own. */
  static reasonOf(err: any): string | null {
    const text = err?.error?.description;
    if (typeof text !== 'string') {
      return null;
    }
    const reason = text.trim();
    return reason.length === 0 || reason === 'Unauthorized request!' ? null : reason.slice(0, 300);
  }

  /** The message about another error of the state request while it is on display, and its text. */
  private errorBar: MatSnackBarRef<any> | null = null;
  private errorText: string | null = null;

  /** What the given HTTP status of a failed state request says about the connection to the server; null, if nothing. */
  static problemOf(status: number | null | undefined): 'LOGIN' | 'OFFLINE' | null {
    if (status === 401) {
      return 'LOGIN';
    }
    /* 0: no answer at all. The others: a proxy in front of the server has none. */
    return status === 0 || status === 502 || status === 503 || status === 504 ? 'OFFLINE' : null;
  }

  /** The server has answered the state request: whatever was wrong is over. */
  private recovered(): void {
    this.loginReason = null;
    if (this.problem.value != null) {
      this.problem.next(null);
    }
    if (this.errorBar != null) {
      this.errorBar.dismiss();
      this.errorBar = null;
    }
    this.errorText = null;
  }

  /** To the login page, and back to this viewer afterwards. */
  logInAgain(): void {
    /* The server does not know the session anymore; the login page would otherwise return at once. */
    this.authenticationService.sessionLost();
    this.router.navigateByUrl(this.router.createUrlTree(['/login'], { queryParams: { returnUrl: this.router.url } }));
  }

  /** True if the user may judge (an administrator or a judge): the bar of the viewer then has a button to the judge view. */
  canJudge = false;

  private judgeSubscription: Subscription;

  /**
   * True while the viewer shows the map of the media collection with the submissions on it: the scores and the
   * team bar are hidden, the task is at the top in the whole width, and the map is below it.
   */
  get mapMode(): boolean {
    return this.mapView != null && this.mapAvailable;
  }

  /** Shows the map of the media collection in the given arrangement, or the scores again if that map is what is shown. */
  toggleMapView(arrangement: VideoMapArrangement): void {
    this.mapView = this.mapMode && this.mapView === arrangement ? null : arrangement;
    try {
      if (this.mapView != null) {
        this.document.defaultView.sessionStorage.setItem(RunViewerComponent.MAP_VIEW_KEY, this.mapView);
      } else {
        this.document.defaultView.sessionStorage.removeItem(RunViewerComponent.MAP_VIEW_KEY);
      }
    } catch (e) {
      /* Not remembered, then. */
    }
  }

  /** True while the viewer is in full-screen mode: without the DRES menu and without the header of the viewer. */
  fullScreen = false;

  /** The class the page has while the viewer is in full-screen mode (see styles.scss). */
  private static readonly FULL_SCREEN_CLASS = 'dres-viewer-fullscreen';

  /** Leaves the full-screen mode of the viewer, when the browser leaves its full-screen mode (e.g., with Esc). */
  private readonly onFullScreenChange = () => {
    if (this.fullScreen && this.document.fullscreenElement == null) {
      this.setFullScreen(false);
    }
  };

  /**
   * Switches the full-screen mode of the viewer on or off: in full-screen mode the DRES menu and the header of the
   * viewer are hidden, and the browser is asked to display the page in full screen.
   */
  toggleFullScreen(): void {
    const on = !this.fullScreen;
    this.setFullScreen(on);
    try {
      if (on && this.document.fullscreenElement == null) {
        /* If the browser refuses, the viewer still fills the window without menu and header. */
        this.document.documentElement.requestFullscreen?.()?.catch(() => {});
      } else if (!on && this.document.fullscreenElement != null) {
        this.document.exitFullscreen?.()?.catch(() => {});
      }
    } catch (e) {
      /* No full-screen mode in this browser. */
    }
  }

  private setFullScreen(on: boolean): void {
    this.fullScreen = on;
    this.document.documentElement.classList.toggle(RunViewerComponent.FULL_SCREEN_CLASS, on);
    this.document.removeEventListener('fullscreenchange', this.onFullScreenChange);
    if (on) {
      this.document.addEventListener('fullscreenchange', this.onFullScreenChange);
    }
  }

  /** True, if this viewer displays team scores instead of user scores (see ScoreScope). */
  get teamScores(): boolean {
    return ScoreScope.team;
  }

  /**
   * Switches between user scores and team scores. The scores are fetched periodically, so the change becomes
   * visible with the next update.
   */
  toggleTeamScores(): void {
    ScoreScope.team = !ScoreScope.team;
  }

  /**
   * Registers this RunViewerComponent on view initialization and creates the WebSocket subscription.
   */
  ngOnInit(): void {
    
  }

  /**
   * Prepare the overlay that is being displayed when WebSocket connection times out.
   */
  ngAfterViewInit() {
    

  }

    /**
   * Unregisters this RunViewerComponent on view destruction and cleans the WebSocket subscription.
   */
  ngOnDestroy(): void {
    ViewerIdentity.active = false;
    ScoreScope.team = false;
    this.mapSubscription?.unsubscribe();
    this.judgeSubscription?.unsubscribe();
    this.errorBar?.dismiss();
    this.errorBar = null;
    if (this.fullScreen) {
      this.toggleFullScreen();
    }
    this.titleService.setTitle('DRES');
  }

  /**
   * Reloads the page; the reloaded viewer is a new viewer and takes over from the one that replaced this viewer.
   */
  public useThisViewer() {
    this.document.defaultView.location.reload();
  }

  /**
   * Updates the {@link Widget} for the specified position.
   *
   * @param position The {@link Position} to update.
   * @param widget The name of the new {@link Widget}.
   */
  public updateWidgetForPosition(position: string, widget: string) {
    /* Positions without a widget in the URL have the widget of the default layout. */
    const defaults = ViewerDefaultLayout.get();
    const current = this.p ?? {};
    const pCopy = {
      left: current.left === undefined ? defaults.left : current.left,
      right: current.right === undefined ? defaults.right : current.right,
      center: current.center === undefined ? defaults.center : current.center,
      bottom: current.bottom === undefined ? defaults.bottom : current.bottom,
    };
    pCopy[position] = widget;
    const url = this.router.url;
    this.router.navigate([url.includes(';') ? url.substring(0, url.indexOf(';')) : url, pCopy]);
  }

  /**
   * Applies a predefined layout configuration to the viewer.
   * 
   * @param config The layout configuration to apply, containing widget assignments for each position ({@link ViewerPreset}).
   */
  public applyLayoutPreset(config: ViewerPreset['config']) {
    // Find the base URL by stripping off all current matrix params
    let baseUrl = this.router.url;
    if (baseUrl.includes(';')) {
      baseUrl = baseUrl.substring(0, baseUrl.indexOf(';'));
    }

    // Navigate to the base URL, appending the new configuration matrix
    this.router.navigate([baseUrl, config]);
  }

  /** True, if the user has chosen a default layout of their own (see ViewerDefaultLayout). */
  get hasOwnDefaultLayout(): boolean {
    return ViewerDefaultLayout.stored() != null;
  }

  /**
   * Makes the layout that is displayed at the moment the layout the viewer opens with (in this browser).
   */
  public saveLayoutAsDefault() {
    const current = ViewerDefaultLayout.get();
    const layout = {};
    ['left', 'center', 'right', 'bottom'].forEach((position) => {
      layout[position] = this.p == null || this.p[position] === undefined ? current[position] : this.p[position];
    });
    const saved = ViewerDefaultLayout.set(layout);
    this.snackBar.open(
      saved ? 'The viewer now opens with this layout (in this browser).' : 'The layout could not be saved in this browser.',
      null,
      { duration: 4000 }
    );
  }

  /**
   * Forgets the default layout of the user; the viewer opens with the built-in default again.
   */
  public resetDefaultLayout() {
    ViewerDefaultLayout.clear();
    this.snackBar.open('The viewer opens with the standard layout again.', null, { duration: 4000 });
  }

  /**
   * Determines and returns the number of body {@link Widget}s.
   *
   * @return Observable of the number of body {@link Widget}s.
   */
  public numberOfBodyWidgets(): Observable<number> {
    return zip(this.leftWidget, this.centerWidget, this.rightWidget).pipe(
      map(([l, c, r]) => {
        let n = 0;
        if (l) {
          n += 1;
        }
        if (c) {
          n += 1;
        }
        if (r) {
          n += 1;
        }
        return n;
      })
    );
  }

  public leftWidgetWidth(): Observable<string> {
    return zip(this.leftWidget, this.centerWidget, this.rightWidget).pipe(
      map(([l, c, r]) => {
        if (!l) {
          return '0%';
        }
        if (c) {
          if (r) {
            return '25%';
          }
          return '33%';
        }
        if (r) {
          return '49%';
        }
        return '100%';
      })
    );
  }

  public rightWidgetWidth(): Observable<string> {
    return zip(this.leftWidget, this.centerWidget, this.rightWidget).pipe(
      map(([l, c, r]) => {
        if (!r) {
          return '0%';
        }
        if (c) {
          if (l) {
            return '25%';
          }
          return '33%';
        }
        if (l) {
          return '49%';
        }
        return '100%';
      })
    );
  }

  public centerWidgetWidth(): Observable<string> {
    return zip(this.leftWidget, this.centerWidget, this.rightWidget).pipe(
      map(([l, c, r]) => {
        if (!c) {
          return '0%';
        }
        if (l) {
          if (r) {
            return '49%';
          }
          return '65%';
        }
        if (r) {
          return '50%';
        }
        return '100%';
      })
    );
  }

  /**
   * Returns a list of all available {@link Widget}s for the specified {@link Position}.
   *
   * @param position String representation of the {@link Position}.
   * @return Array of {@link Widget}s
   */
  public widgetsForPosition(position: string): Array<Widget> {
    switch (Position[position]) {
      case Position.LEFT:
      case Position.RIGHT:
      case Position.CENTER:
        return Widget.CENTER_WIDGETS;
      case Position.BOTTOM:
        return Widget.BOTTOM_WIDGETS;
      default:
        return [];
    }
  }

  private resolveWidgetFromParams(params: Params, position: string): Widget {
    if (params?.params?.runId?.includes(';')) {
      // We are in the case of broken url (i.e. reload)
      this.p = this.parseMatrixParams(params.params.runId);
    } else {
      // first time load, all fine
      this.p = params.params;
    }
    /* Without a widget for the position in the URL, the default layout applies (see ViewerDefaultLayout). */
    const name = this.p[position] === undefined ? ViewerDefaultLayout.get()[position] : this.p[position];
    const w = Widget.resolveWidget(name, position);
    //console.log(`Position ${this.p[position]}/${position} resolved to `, w);
    return w;
  }

  /**
   * Since angular breaks (for some reason), the matrix param parsing is replicated here
   */
  private parseMatrixParams(str: string) {
    const paramMap = {};
    const parts = str.split(';');
    for (const part of parts) {
      const [key, value] = part.split('=');
      paramMap[key] = value;
    }
    return paramMap;
  }
}
