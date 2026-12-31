import { AfterViewInit, Component, ViewChild } from "@angular/core";
import { AbstractRunListComponent, RunInfoWithState } from './abstract-run-list.component';
import { MatSnackBar } from '@angular/material/snack-bar';
import { Router } from '@angular/router';
import { MatDialog } from '@angular/material/dialog';
import {
  ConfirmationDialogComponent,
  ConfirmationDialogComponentData,
} from '../shared/confirmation-dialog/confirmation-dialog.component';
import {forkJoin, merge, mergeMap, timer} from 'rxjs';
import { map, switchMap } from 'rxjs/operators';
import {
  ApiEvaluationInfo, ApiEvaluationOverview, ApiRunProperties, ApiTaskStatus,
  DownloadService,
  EvaluationAdministratorService,
  EvaluationScoresService,
  EvaluationService
} from '../../../openapi';
import { MatTable } from "@angular/material/table";

export interface RunInfoOverviewTuple {
  runInfo: ApiEvaluationInfo;
  overview: ApiEvaluationOverview;
}

@Component({
    selector: 'app-admin-run-list',
    templateUrl: './admin-run-list.component.html',
    standalone: false
})
export class AdminRunListComponent extends AbstractRunListComponent implements AfterViewInit{

  @ViewChild('table', {static: true}) table: MatTable<any>;

  override displayedColumns = ['actions', 'id', 'name', 'status', 'currentTask', 'timeLeft', 'submissions', 'activity', 'description'];

  postRefresh: () => void = () => {
    if(this.table){
      this.table.renderRows()
    }
  };

  constructor(
    runService: EvaluationService,
    runAdminService: EvaluationAdministratorService,
    scoreService: EvaluationScoresService,
    downloadService: DownloadService,
    router: Router,
    snackBar: MatSnackBar,
    private dialog: MatDialog
  ) {
    super(runService, runAdminService, scoreService, downloadService, router, snackBar);
  }

  /**
   * True, if participants get the tasks (hints) of the evaluation in their own viewer while a task runs. This is the
   * case unless it has been switched off (the server may leave the property out while it has its default value).
   */
  public participantsSeeHints(row: RunInfoWithState): boolean {
    return row?.runProperties?.participantCanSeeHints !== false;
  }

  /**
   * Switches whether participants get the tasks (hints) of the evaluation in their own viewer while a task runs.
   * Switched off for a competition: participants then only see the tasks on the main screen.
   */
  public toggleParticipantHints(row: RunInfoWithState) {
    const on = !this.participantsSeeHints(row);
    /* The list may be a few seconds old: the automatic rating of judgements, the winner animation and the number of logins per user are left out, so that the server keeps what is set. */
    const properties = { ...row.runProperties, participantCanSeeHints: on, judgementOverlap: undefined, winnerAnimation: undefined, loginsPerUser: undefined } as ApiRunProperties;
    this.runAdminService.patchApiV2EvaluationAdminByEvaluationIdProperties(row.id, properties).subscribe(
      () => {
        this.refreshSubject.next();
        this.snackBar.open(
          on
            ? 'Participants now see the tasks in their own viewer.'
            : 'Participants no longer see the tasks in their own viewer, only on the main screen.',
          null,
          { duration: 5000 }
        );
      },
      (r) => {
        this.snackBar.open(`Error: ${r?.error?.description ?? 'The setting could not be changed.'}`, null, { duration: 5000 });
      }
    );
  }

  public start(runId: string) {
    this.runAdminService.postApiV2EvaluationAdminByEvaluationIdStart(runId).subscribe(
      (r) => {
        this.refreshSubject.next();
        this.snackBar.open(`Success: ${r.description}`, null, { duration: 5000 });
      },
      (r) => {
        this.snackBar.open(`Error: ${r.error.description}`, null, { duration: 5000 });
      }
    );
  }

  public terminate(runId: string) {
    const dialogRef = this.dialog.open(ConfirmationDialogComponent, {
      data: {
        text: 'You are about to terminate this run. This action cannot be undone. Do you want to proceed?',
        color: 'warn',
      } as ConfirmationDialogComponentData,
    });
    dialogRef.afterClosed().subscribe((result) => {
      if (result) {
        this.runAdminService.postApiV2EvaluationAdminByEvaluationIdTerminate(runId).subscribe(
          (r) => {
            /* Attempt to prevent senting requests twice to the backend */
            if(this.refreshSubject && this.refreshSubject?.closed){
              this.refreshSubject.complete();
              this.refreshSubject.unsubscribe();
            }
            this.snackBar.open(`Success: ${r.description}`, null, { duration: 5000 });
          },
          (r) => {
            this.snackBar.open(`Error: ${r.error.description}`, null, { duration: 5000 });
          }
        );
      }
    });
  }

  public previousTask(runId: string) {
    this.runAdminService.postApiV2EvaluationAdminByEvaluationIdTaskPrevious(runId).subscribe(
      (r) => {
        this.refreshSubject.next();
        this.snackBar.open(`Success: ${r.description}`, null, { duration: 5000 });
      },
      (r) => {
        this.snackBar.open(`Error: ${r.error.description}`, null, { duration: 5000 });
      }
    );
  }

  public abortTask(runId: string) {
    const dialogRef = this.dialog.open(ConfirmationDialogComponent, {
      data: {
        text: 'Really abort the task?',
        color: 'warn',
      } as ConfirmationDialogComponentData,
    });
    dialogRef.afterClosed().subscribe((result) => {
      if (result) {
        this.runAdminService.postApiV2EvaluationAdminByEvaluationIdTaskAbort(runId).subscribe(
          (r) => {
            this.refreshSubject.next();
            this.snackBar.open(`Success: ${r.description}`, null, { duration: 5000 });
          },
          (r) => {
            this.snackBar.open(`Error: ${r.error.description}`, null, { duration: 5000 });
          }
        );
      }
    });
  }

  protected initStateUpdates() {
    this.runs = merge(timer(0, this.updateInterval), this.refreshSubject).pipe(
      mergeMap((t) => this.runService.getApiV2EvaluationInfoList()),
      map((runInfo) =>
        runInfo.map((run) =>
          this.runAdminService.getApiV2EvaluationAdminByEvaluationIdOverview(run.id).pipe(
            map((overview) => {
              const infoState = {
                id: run.id,
                name: run.name,
                description: run.templateDescription,
                teams: run.teams.length,
                runStatus: overview.state,
                taskRunStatus: null,
                currentTask: 'n/a',
                timeLeft: 'n/a',
                asynchronous: run.type === 'ASYNCHRONOUS',
                runProperties: run.properties,
                verdicts: overview.verdicts,
                activity: overview.activity,
              } as RunInfoWithState;

              if(!infoState.asynchronous){
                const teamOverview = overview?.teamOverviews[0]?.tasks[overview?.teamOverviews[0]?.tasks.length -1]
                if(teamOverview){
                  infoState.currentTaskName = teamOverview.name
                  infoState.currentTask = teamOverview.id
                  infoState.taskRunStatus = teamOverview?.status
                  infoState.timeLeft = teamOverview?.status === ApiTaskStatus.RUNNING ? ''+  (teamOverview.duration -  Math.round(-1*((teamOverview.started - Date.now()) / 1000 ) )) : '0'
                }
              }

              return infoState;
            })
          )
        )
      ),
      switchMap((runs$) => forkJoin(...runs$))
      // https://betterprogramming.pub/how-to-turn-an-array-of-observable-into-an-observable-of-array-in-angular-d6cfe42a72d4
    );
  }

  ngAfterViewInit(): void {
    this.initStateUpdates();
  }
}
