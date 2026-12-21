import { AfterViewInit, Component, ElementRef, Input, OnDestroy, ViewChild } from '@angular/core';
import { CommonModule } from '@angular/common';
import { MatCardModule } from '@angular/material/card';
import { combineLatest, Observable, of, Subscription } from 'rxjs';
import { catchError, distinctUntilChanged, filter, map, sampleTime, startWith, switchMap } from 'rxjs/operators';
import { ApiEvaluationInfo, ApiEvaluationState, ApiScoreOverview, EvaluationScoresService } from '../../../../openapi';
import { AppConfig } from '../../app.config';
import { ScoreScope } from '../score-scope.interceptor';
import { RankedEntry, RankedListView } from './ranked-views';

/**
 * A scrollable list of the scores, sorted from the highest to the lowest score, for evaluations with many teams.
 * Entries move to their new position when the ranking changes, and a changed score is highlighted for a moment.
 *
 * Displays either the overall scores of the evaluation or the scores of the task group of the current task. The bars
 * of the overall scores are divided by task group; there is no legend, the scores per task group are listed when the
 * mouse pointer is on an entry. With the viewer switched to team scores, there is one entry per team instead of one
 * per user (see ScoreScope).
 */
@Component({
  selector: 'app-ranked-score-list',
  template: `
    <mat-card appearance="outlined" class="rk-card rk-card-list">
      <h2 #heading class="rk-title"></h2>
      <div #host class="rk-card-body"></div>
    </mat-card>
  `,
  imports: [CommonModule, MatCardModule]
})
export class RankedScoreListComponent implements AfterViewInit, OnDestroy {
  @Input() info: Observable<ApiEvaluationInfo>;
  @Input() state: Observable<ApiEvaluationState>;

  /** True for the overall scores of the evaluation, false for the scores of the task group of the current task. */
  @Input() competitionOverview = true;

  @ViewChild('host') host: ElementRef<HTMLElement>;
  @ViewChild('heading') heading: ElementRef<HTMLElement>;

  private view: RankedListView | null = null;
  private subscription: Subscription | null = null;

  constructor(private scoreService: EvaluationScoresService, private config: AppConfig) {}

  ngAfterViewInit(): void {
    this.view = new RankedListView(this.host.nativeElement);

    /* The scores of all task groups, fetched every two seconds. */
    const scores = this.state.pipe(
      filter((s) => !!s && !!s.evaluationId),
      sampleTime(2000),
      switchMap((s) =>
        this.scoreService.getApiV2ScoreEvaluationByEvaluationId(s.evaluationId).pipe(catchError(() => of([] as ApiScoreOverview[])))
      ),
      startWith([] as ApiScoreOverview[])
    );

    /* The task group of the current task. */
    const group = combineLatest([this.state, this.info]).pipe(
      map(([state, info]) => info?.taskTemplates?.find((t) => t.templateId === state?.taskTemplateId)?.taskGroup ?? null),
      distinctUntilChanged()
    );

    this.subscription = combineLatest([this.info, scores, group]).subscribe(([info, overviews, taskGroup]) => {
      if (!info || !info.teams || this.view == null) {
        return;
      }
      const relevant = this.competitionOverview
        ? (overviews ?? []).filter((o) => o.name !== 'sum' && o.name !== 'average')
        : (overviews ?? []).filter((o) => taskGroup != null && (o.taskGroup === taskGroup || o.name === taskGroup));

      /* One entry per user, or one entry per team while team scores are displayed. */
      const entries: RankedEntry[] = ScoreScope.displayTeams(info.teams).map((team) => {
        /* The score per task group; the score of the entry is their sum. */
        const parts = relevant.map((overview) => {
          const found = overview.scores?.find((s) => s.teamId === team.id);
          return { label: overview.name, value: found ? Math.round(found.score) : 0 };
        });
        return {
          id: team.id,
          name: team.name,
          score: parts.reduce((sum, part) => sum + part.value, 0),
          color: team.color,
          logoUrl: this.config.resolveApiUrl(`/template/logo/${team.id}`),
          parts: this.competitionOverview ? parts : undefined,
        };
      });
      this.view.update(entries);

      /* The title is set directly, since this may run while Angular is checking the view. */
      const scope = ScoreScope.team ? ' (teams)' : '';
      const title = this.competitionOverview ? `Overall scores${scope}` : `Scores of ${taskGroup ?? 'the current task group'}${scope}`;
      const heading = this.heading?.nativeElement;
      if (heading != null && heading.textContent !== title) {
        heading.textContent = title;
        heading.title = title;
      }
    });
  }

  ngOnDestroy(): void {
    this.subscription?.unsubscribe();
    this.subscription = null;
    this.view?.destroy();
    this.view = null;
  }
}
