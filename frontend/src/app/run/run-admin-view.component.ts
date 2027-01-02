import { Component } from '@angular/core';
import { ActivatedRoute, Router } from '@angular/router';
import { AppConfig } from '../app.config';
import { combineLatest, merge, mergeMap, Observable, of, Subject, timer} from 'rxjs';
import { catchError, filter, map, shareReplay, switchMap, take } from "rxjs/operators";
import { MatSnackBar } from '@angular/material/snack-bar';
import { MatDialog } from '@angular/material/dialog';
import { RunInfoOverviewTuple } from './admin-run-list.component';
import { MatSelectChange } from '@angular/material/select';
import { MatCheckboxChange } from '@angular/material/checkbox';
import {
    ApiEvaluationInfo,
    ApiEvaluationState, ApiRunProperties, ApiSubmissionInfo, ApiTaskTemplateInfo, ApiTeam,
    ApiViewerInfo,
    EvaluationAdministratorService,
    EvaluationService,
    TemplateService
} from '../../../openapi';

export interface CombinedRun {
  info: ApiEvaluationInfo;
  state: ApiEvaluationState;
}

import { LOGINS_PER_USER_HINT, loginsPerUserNote, loginsPerUserOf, loginsPerUserOptions } from './logins-per-user';
import { describeLogoUpdate, LogoUpdateReport } from './team-logo-update';

@Component({
    selector: 'app-run-admin-view',
    templateUrl: './run-admin-view.component.html',
    styleUrls: ['./run-admin-view.component.scss'],
    standalone: false
})
export class RunAdminViewComponent {

  private static VIEWER_POLLING_FREQUENCY = 3 * 1000; //ms
  private static STATE_POLLING_FREQUENCY = 1 * 1000; //ms
  private static OVERVIEW_POLLING_FREQUENCY = 5 * 1000; //ms

  runId: Observable<string>;
  run: Observable<CombinedRun>;

  /** The choices for the automatic rating of submissions whose segment a judge has rated, in the queue and on arrival (overlap in percent). */
  readonly judgementOverlapOptions = [
    { value: 100, label: 'equal segments only' },
    { value: 95, label: 'at least 95 % overlap' },
    { value: 90, label: 'at least 90 % overlap' },
  ];

  /** The overlap that has been chosen on this page; null as long as the setting of the evaluation is shown as loaded. */
  private chosenJudgementOverlap: number | null = null;

  /** Whether the winner animation has been switched on or off on this page; null as long as the setting of the evaluation is shown as loaded. */
  private chosenWinnerAnimation: boolean | null = null;

  /** The number of logins per user that has been chosen on this page; null as long as the setting of the evaluation is shown as loaded. */
  private chosenLoginsPerUser: number | null = null;

  /** What the last update of the logos of the teams has come to; null before the first one and after it has been put away. */
  logoReport: LogoUpdateReport | null = null;

  /** Why the logos could not be updated; null if they could. */
  logoError: string | null = null;

  /** True while the server is asked to update the logos. */
  updatingLogos = false;

  /** Counts the updates on this page that have brought new logos: part of the addresses of the logos, so that the browser loads them anew. */
  private logoVersion = 0;
  runOverview: Observable<RunInfoOverviewTuple>;
  viewers: Observable<ApiViewerInfo[]>;
  refreshSubject: Subject<void> = new Subject();
  displayedColumnsTasks: string[] = ['name', 'comment', 'group', 'type', 'duration', 'past', 'action'];
  teams: Observable<ApiTeam[]>;
  submissionsForPastTasks: Observable<Map<string,number>>;
  submissionsForCurrentTask: Observable<Map<string,number>>;

  constructor(
    private router: Router,
    private activeRoute: ActivatedRoute,
    private config: AppConfig,
    private runService: EvaluationService,
    private competitionService: TemplateService,
    private runAdminService: EvaluationAdministratorService,
    private snackBar: MatSnackBar,
    private dialog: MatDialog
  ) {
    this.runId = this.activeRoute.params.pipe(map((a) => a.runId));
    this.run = this.runId.pipe(
      switchMap((runId) =>
        combineLatest([
          this.runService.getApiV2EvaluationByEvaluationIdInfo(runId).pipe(
            catchError((err, o) => {
              console.log(
                `[RunAdminViewComponent] There was an error while loading information in the current run state: ${err?.message}`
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
          ),
          merge(timer(0, RunAdminViewComponent.STATE_POLLING_FREQUENCY), this.refreshSubject).pipe(switchMap((index) => this.runService.getApiV2EvaluationByEvaluationIdState(runId))),
        ])
      ),
      map(([i, s]) => {
        return { info: i, state: s } as CombinedRun;
      }),
      shareReplay({ bufferSize: 1, refCount: true }) /* Cache last successful loading. */
    );

    /** Observable for list of past tasks. */
    this.submissionsForPastTasks = this.run.pipe(
        switchMap(s => this.runAdminService.getApiV2EvaluationAdminByEvaluationIdTaskPastList(s.info.id).pipe(
            catchError((err, o) => {
              console.log(`[RunAdminViewComponent] There was an error while loading the past task list: ${err?.message}`);
              return of(null);
            }),
            filter(((pastTasks: Array<ApiTaskTemplateInfo>) => pastTasks != null)),
            map((pastTasks: Array<ApiTaskTemplateInfo>) => {
              const map = new Map<string,number>();
              for (let p of pastTasks) {
                map.set(p.templateId, 0);
              }
              return map;
            })
        )),
        shareReplay({ bufferSize: 1, refCount: true }) /* Cache last successful loading. */
    );

    /** Observable for list of submissions for current task. */
    this.submissionsForCurrentTask = this.run.pipe(
        switchMap(s => this.runAdminService.getApiV2EvaluationAdminByEvaluationIdSubmissionListByTemplateId(s.info.id, s.state.taskTemplateId).pipe(
            catchError((err, o) => {
              console.log(`[RunAdminViewComponent] There was an error while submissions for the running task: ${err?.message}`);
              return of(null);
            }),
            filter((q) => q != null),
            map((submissions: Array<ApiSubmissionInfo>) => {
              const map = new Map<string,number>();
              if (submissions.length > 0) {
                map.set(s.state.taskTemplateId, submissions[submissions.length - 1].submissions.length);
              } else {
                map.set(s.state.taskTemplateId, 0);
              }
              return map;
            })
        )),
        shareReplay({ bufferSize: 1, refCount: true }) /* Cache last successful loading. */
    )

    this.runOverview = this.runId.pipe(
      switchMap((runId) =>
        combineLatest([
          this.runService.getApiV2EvaluationByEvaluationIdInfo(runId).pipe(
            catchError((err, o) => {
              console.log(
                `[RunAdminViewComponent] There was an error while loading information in the current run state: ${err?.message}`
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
          ),
          merge(timer(0, RunAdminViewComponent.OVERVIEW_POLLING_FREQUENCY), this.refreshSubject).pipe(
            switchMap((index) => this.runAdminService.getApiV2EvaluationAdminByEvaluationIdOverview(runId))
          ),
        ])
      ),
      map(([run, overview]) => {
        return { runInfo: run, overview } as RunInfoOverviewTuple;
      }),
      shareReplay({ bufferSize: 1, refCount: true }) /* Cache last successful loading. */
    );

    this.viewers = this.runId.pipe(
      mergeMap((runId) => timer(0, RunAdminViewComponent.VIEWER_POLLING_FREQUENCY).pipe(switchMap((i) => this.runAdminService.getApiV2EvaluationAdminByEvaluationIdViewerList(runId))))
    );


    this.teams = this.run.pipe(
      switchMap((runAndInfo) => {
        //return runAndInfo.info.teams
        return this.competitionService.getApiV2TemplateByTemplateIdTeamList(runAndInfo.info.templateId);
      }),
      shareReplay({ bufferSize: 1, refCount: true })
    );
  }
  stateFromCombined(combined: Observable<CombinedRun>): Observable<ApiEvaluationState>{
    return combined.pipe(map((c) => c.state))
  }



  public switchTask(idx: number) {
    this.runId.pipe(switchMap((id) => this.runAdminService.postApiV2EvaluationAdminByEvaluationIdTaskSwitchByIdx(id, idx))).subscribe(
      (r) => {
        this.refreshSubject.next();
        this.snackBar.open(`Success: ${r.description}`, null, { duration: 5000 });
      },
      (r) => {
        this.snackBar.open(`Error: ${r.error.description}`, null, { duration: 5000 });
      }
    );
  }

  public submissionsOf(task) {
    console.log(task);
    this.runId.subscribe((r) => {
      this.router.navigateByUrl(`evaluation/admin/submissions/${r}/${task.templateId}`);
    });
  }

  public forceViewer(viewerId: string) {
    this.runId
      .pipe(switchMap((id) => this.runAdminService.postApiV2EvaluationAdminByEvaluationIdViewerListByViewerIdForce(id, viewerId)))
      .subscribe(
        (r) => {
          this.refreshSubject.next();
          this.snackBar.open(`Success: ${r.description}`, null, { duration: 5000 });
        },
        (r) => {
          this.snackBar.open(`Error: ${r.error.description}`, null, { duration: 5000 });
        }
      );
  }


  /**
   * Generates a URL for the logo of the team.
   */
  public teamLogo(team: ApiTeam): string {
    const url = this.config.resolveApiUrl(`/template/logo/${team.id}`);
    return this.logoVersion > 0 ? `${url}?v=${this.logoVersion}` : url;
  }

  /**
   * Updates the logos of the teams of this evaluation from its evaluation template: a team that has handed in its
   * logo after the evaluation was created has it in the template only. Says afterwards which teams have received
   * another logo, and warns if the teams of the template are not those of this evaluation anymore.
   */
  public updateLogos() {
    if (this.updatingLogos) {
      return;
    }
    this.updatingLogos = true;
    this.runId
      .pipe(
        take(1),
        switchMap((runId) => this.runAdminService.postApiV2EvaluationAdminByEvaluationIdLogos(runId))
      )
      .subscribe({
        next: (answer) => {
          this.updatingLogos = false;
          this.logoError = null;
          this.logoReport = describeLogoUpdate(answer);
          if (this.logoReport.changed) {
            this.logoVersion++; /* The list of the teams on this page shows the new logos at once. */
          }
        },
        error: (r) => {
          this.updatingLogos = false;
          this.logoReport = null;
          this.logoError = r?.error?.description ?? 'The logos could not be updated: the server did not answer.';
        },
      });
  }

  /** Puts away what the last update of the logos has come to. */
  public dismissLogoReport() {
    this.logoReport = null;
    this.logoError = null;
  }

  resolveTeamByName(idx: number, item: ApiTeam) {
    return item.name;
  }

  resolveCombinedRunByRunId(_: number, item: CombinedRun) {
    return item.info.id;
  }

  resolveTaskById(_: number, item: ApiTaskTemplateInfo) {
    return item.templateId;
  }

  resolveViewerById(_: number, item: ApiViewerInfo) {
    return item.viewersId;
  }

  /** The overlap (in percent) from which submissions are rated automatically, those in the judgement queue and those that arrive later; 100: only equal segments. */
  public judgementOverlapOf(run: CombinedRun): number {
    return this.chosenJudgementOverlap ?? run?.info?.properties?.judgementOverlap ?? 100;
  }

  /**
   * Changes the automatic rating of submissions in the judgement queue for this evaluation.
   *
   * @param change The choice that has been made in the selection box: the overlap in percent; 100 for equal segments only.
   * @param previous The overlap that has been in effect so far.
   */
  public setJudgementOverlap(change: MatSelectChange, previous: number) {
    const overlap = change.value as number;
    this.runId
      .pipe(
        take(1),
        /* The current properties are loaded first: the request replaces all of them, and others may have changed in the meantime. */
        switchMap((runId) =>
          this.runService.getApiV2EvaluationByEvaluationIdInfo(runId).pipe(
            switchMap((info) =>
              this.runAdminService.patchApiV2EvaluationAdminByEvaluationIdProperties(runId, { ...info.properties, judgementOverlap: overlap, loginsPerUser: undefined } as ApiRunProperties)
            )
          )
        )
      )
      .subscribe({
        next: () => {
          this.chosenJudgementOverlap = overlap;
          this.snackBar.open(
            overlap >= 100
              ? 'Only submissions of exactly the same segment share a verdict.'
              : `Submissions that overlap at least ${overlap} % with a rated segment receive its verdict automatically: those in the queue now, and those that arrive later.`,
            null,
            { duration: 5000 }
          );
        },
        error: (r) => {
          change.source.writeValue(previous); /* The selection box shows what is in effect. */
          this.snackBar.open(`Error: ${r?.error?.description ?? 'The setting could not be changed.'}`, null, { duration: 5000 });
        },
      });
  }

  /**
   * True, if the viewers show the winner animation at the end of a task of this evaluation: the best users or teams
   * of the task and how their scores developed. This is the case unless it has been switched off.
   */
  public winnerAnimationOf(run: CombinedRun): boolean {
    return this.chosenWinnerAnimation ?? run?.info?.properties?.winnerAnimation !== false;
  }

  /**
   * Switches the winner animation at the end of a task on or off for this evaluation.
   *
   * @param change The check box that has been ticked or cleared.
   * @param previous What has been in effect so far.
   */
  public setWinnerAnimation(change: MatCheckboxChange, previous: boolean) {
    const on = change.checked;
    this.runId
      .pipe(
        take(1),
        /* The current properties are loaded first: the request replaces all of them, and others may have changed in the meantime. */
        switchMap((runId) =>
          this.runService.getApiV2EvaluationByEvaluationIdInfo(runId).pipe(
            switchMap((info) =>
              this.runAdminService.patchApiV2EvaluationAdminByEvaluationIdProperties(runId, { ...info.properties, winnerAnimation: on, loginsPerUser: undefined } as ApiRunProperties)
            )
          )
        )
      )
      .subscribe({
        next: () => {
          this.chosenWinnerAnimation = on;
          this.snackBar.open(
            on
              ? 'The viewers show the winner animation at the end of a task.'
              : 'The viewers do not show the winner animation anymore, from the next task that ends.',
            null,
            { duration: 5000 }
          );
        },
        error: (r) => {
          change.source.checked = previous; /* The check box shows what is in effect. */
          this.snackBar.open(`Error: ${r?.error?.description ?? 'The setting could not be changed.'}`, null, { duration: 5000 });
        },
      });
  }

  readonly loginsPerUserHint = LOGINS_PER_USER_HINT;
  readonly loginsPerUserOptions = loginsPerUserOptions;

  /** How many logins a user of the given evaluation (a member of one of its teams) can have at the same time; 0 for any number. One, unless set otherwise. */
  public loginsPerUserOf(run: CombinedRun): number {
    return this.chosenLoginsPerUser ?? loginsPerUserOf(run?.info?.properties);
  }

  /**
   * Changes the number of logins per user for this evaluation.
   *
   * @param change The choice that has been made in the selection box: the number of logins; 0 for any number.
   * @param previous The number that has been in effect so far.
   */
  public setLoginsPerUser(change: MatSelectChange, previous: number) {
    const logins = change.value as number;
    this.runId
      .pipe(
        take(1),
        /* The current properties are loaded first: the request replaces them, and others may have changed in the meantime. */
        switchMap((runId) =>
          this.runService.getApiV2EvaluationByEvaluationIdInfo(runId).pipe(
            switchMap((info) =>
              this.runAdminService.patchApiV2EvaluationAdminByEvaluationIdProperties(runId, {
                ...info.properties,
                judgementOverlap: undefined,
                winnerAnimation: undefined,
                loginsPerUser: logins,
              } as ApiRunProperties)
            )
          )
        )
      )
      .subscribe({
        next: () => {
          this.chosenLoginsPerUser = logins;
          this.snackBar.open(loginsPerUserNote(logins), null, { duration: 6000 });
        },
        error: (r) => {
          change.source.value = previous; /* The selection box shows what is in effect. */
          this.snackBar.open(`Error: ${r?.error?.description ?? 'The setting could not be changed.'}`, null, { duration: 5000 });
        },
      });
  }
}
