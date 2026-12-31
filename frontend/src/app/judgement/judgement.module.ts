import { NgModule } from '@angular/core';
import { CommonModule } from '@angular/common';
import { JudgementViewerComponent } from './judgement-viewer.component';
import { JudgementMediaViewerComponent } from './judgement-media-viewer.component';
import { MatIconModule } from '@angular/material/icon';
import { MatButtonModule } from '@angular/material/button';
import { MatTooltipModule } from '@angular/material/tooltip';
import { BrowserAnimationsModule } from '@angular/platform-browser/animations';
import { MatBadgeModule } from '@angular/material/badge';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { JudgementDialogComponent } from './judgement-dialog/judgement-dialog.component';
import { MatCardModule } from '@angular/material/card';
import { MatDialogModule } from '@angular/material/dialog';
import { SharedModule } from '../shared/shared.module';
import { JudgementVotingViewerComponent } from './judgement-voting-viewer.component';
import { QRCodeComponent } from 'angularx-qrcode';
import { MatSlideToggleModule } from "@angular/material/slide-toggle";
import { FormsModule } from "@angular/forms";
import { RouterModule } from '@angular/router';
import { JudgementOwnComponent } from './judgement-own.component';
import { SubmissionViewDialogComponent } from './submission-view/submission-view-dialog.component';

@NgModule({
  declarations: [
    JudgementViewerComponent,
    JudgementMediaViewerComponent,
    JudgementDialogComponent,
    JudgementVotingViewerComponent,
    JudgementOwnComponent,
    SubmissionViewDialogComponent,
  ],
  imports: [
    CommonModule,
    MatIconModule,
    MatButtonModule,
    MatTooltipModule,
    BrowserAnimationsModule,
    MatBadgeModule,
    MatProgressBarModule,
    MatCardModule,
    MatDialogModule,
    SharedModule,
    QRCodeComponent,
    MatSlideToggleModule,
    FormsModule,
    RouterModule
  ],
  exports: [JudgementViewerComponent, SubmissionViewDialogComponent],
})
export class JudgementModule {}
