import { Component } from '@angular/core';
import { FormControl, FormGroup } from "@angular/forms";
import { ApiEvaluationType } from "../../../../openapi";
import { MatDialogRef } from "@angular/material/dialog";
import { Observable, Subscription } from "rxjs";

export interface EvaluationStartDialogResult {
  name: string;
  type: ApiEvaluationType;
  participantsCanView: boolean;
  /** Whether participants get the tasks (hints) in their own viewer while a task runs; switched off for a competition. */
  participantsCanSeeHints: boolean;
  /** Whether the viewers show the winner animation when a task has ended (synchronous evaluations). */
  winnerAnimation: boolean;
  /** How many logins a user of the evaluation can have at the same time; 0 for any number. */
  loginsPerUser: number;
  allowRepeatedTasks: boolean;
  shuffleTasks: boolean;
  limit: number;
}

import { LOGINS_PER_USER_HINT, LOGINS_PER_USER_OPTIONS, loginsPerUserOf } from '../../run/logins-per-user';

@Component({
    selector: 'app-evaluation-start-dialog',
    templateUrl: './evaluation-start-dialog.component.html',
    styleUrls: ['./evaluation-start-dialog.component.scss'],
    standalone: false
})
export class EvaluationStartDialogComponent {

  readonly loginsPerUserHint = LOGINS_PER_USER_HINT;
  readonly loginsPerUserOptions = LOGINS_PER_USER_OPTIONS;

  form: FormGroup = new FormGroup({
    name: new FormControl('', {nonNullable: true}),
    type: new FormControl('', {nonNullable: true}),
    participantsCanView: new FormControl(true),
    participantsCanSeeHints: new FormControl(true),
    winnerAnimation: new FormControl(true),
    loginsPerUser: new FormControl(1),
    shuffleTasks: new FormControl(false),
    allowRepeatedTasks: new FormControl(false),
    limit: new FormControl(0, {nonNullable: true})
  })

  evaluationTypes: ApiEvaluationType[] = [ApiEvaluationType.SYNCHRONOUS, ApiEvaluationType.ASYNCHRONOUS];

  typeObservable: Observable<ApiEvaluationType> = this.form.get('type').valueChanges;

  sub: Subscription

  constructor(public dialogRef: MatDialogRef<EvaluationStartDialogComponent>) {
    this.form.get('shuffleTasks')?.disable({emitEvent: false})
    this.sub = this.typeObservable.subscribe((type) => {
      if(type !== "ASYNCHRONOUS"){
        this.form.get('shuffleTasks')?.disable({emitEvent: false})
      }else{
        this.form.get('shuffleTasks')?.enable({emitEvent: false})
      }
    })
  }

  public create(){
    if(this.form.valid){
      this.dialogRef.close({
        name: this.form.get('name').value,
        type: this.form.get('type').value,
        participantsCanView: this.form.get('participantsCanView').value,
        participantsCanSeeHints: this.form.get('participantsCanSeeHints').value !== false,
        winnerAnimation: this.form.get('winnerAnimation').value !== false,
        loginsPerUser: loginsPerUserOf({ loginsPerUser: this.form.get('loginsPerUser').value }),
        allowRepeatedTasks: this.form.get('allowRepeatedTasks').value,
        shuffleTasks: this.form.get('shuffleTasks').value,
        limit: this.form.get('limit').value,
      } as EvaluationStartDialogResult);
    }
  }

  public close(){
    this.sub.unsubscribe();
    this.dialogRef.close(null);
  }

}
