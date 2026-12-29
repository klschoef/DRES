import { AfterViewInit, Component, ElementRef, Input, OnDestroy, ViewChild } from '@angular/core';
import { CommonModule } from '@angular/common';
import { MatCardModule } from '@angular/material/card';
import { combineLatest, Observable, of, Subscription } from 'rxjs';
import { catchError, filter, map, sampleTime, startWith, switchMap } from 'rxjs/operators';
import { ApiEvaluationInfo, ApiEvaluationState, ApiSubmission, EvaluationScoresService, EvaluationService } from '../../../../openapi';
import { AppConfig } from '../../app.config';
import { ScoreScope } from '../score-scope.interceptor';
import { FollowTilesView, RankedEntry, RankedTilesView } from './ranked-views';

/**
 * A horizontally scrollable strip of tiles, one per user, for evaluations with many teams. Every tile shows rank,
 * logo, name, score and the numbers of correct, wrong and not yet judged submissions for the current task, and of
 * the submissions that do not count: ignored by a rule, or left undecided by a judge.
 *
 * Ranked (the default): the tiles are sorted by the score of the current task from the left (highest score) to the
 * right, and move to their new position when the ranking changes; when a tile moves far, the strip zooms out first,
 * so that one can see where the tile came from.
 *
 * Not ranked: the tiles stay in the order of the teams of the evaluation, and the strip scrolls to the tiles whose
 * score changes; with too many changes at once it zooms out to show all tiles instead.
 *
 * With the viewer switched to team scores, there is one tile per team (with the submissions of all its users)
 * instead of one per user (see ScoreScope).
 */
@Component({
  selector: 'app-ranked-teams',
  template: `
    <mat-card appearance="outlined" class="rk-card">
      <div #host></div>
    </mat-card>
  `,
  imports: [CommonModule, MatCardModule]
})
export class RankedTeamsComponent implements AfterViewInit, OnDestroy {
  @Input() info: Observable<ApiEvaluationInfo>;
  @Input() state: Observable<ApiEvaluationState>;

  /** True for tiles sorted by score, false for tiles in a fixed order with a strip that scrolls to the changes. */
  @Input() ranked = true;

  @ViewChild('host') host: ElementRef<HTMLElement>;

  private view: RankedTilesView | FollowTilesView | null = null;
  private subscription: Subscription | null = null;

  constructor(
    private evaluationService: EvaluationService,
    private scoresService: EvaluationScoresService,
    private config: AppConfig
  ) {}

  ngAfterViewInit(): void {
    this.view = this.ranked ? new RankedTilesView(this.host.nativeElement) : new FollowTilesView(this.host.nativeElement);

    /* The submissions for the current task, fetched every two seconds. */
    const submissions = this.state.pipe(
      filter((s) => !!s && !!s.evaluationId),
      sampleTime(2000),
      switchMap((s) =>
        this.evaluationService.getApiV2EvaluationByEvaluationIdSubmissionList(s.evaluationId).pipe(catchError(() => of([] as ApiSubmission[])))
      ),
      startWith([] as ApiSubmission[])
    );

    /* The scores of the current task, fetched every two seconds. */
    const scores = this.state.pipe(
      filter((s) => !!s && !!s.evaluationId),
      sampleTime(2000),
      switchMap((s) =>
        this.scoresService.getApiV2ScoreEvaluationByEvaluationIdCurrent(s.evaluationId).pipe(catchError(() => of(null)))
      ),
      map((overview) => {
        const byTeam = new Map<string, number>();
        (overview?.scores ?? []).forEach((s) => byTeam.set(s.teamId, s.score));
        return byTeam;
      }),
      startWith(new Map<string, number>())
    );

    this.subscription = combineLatest([this.info, scores, submissions]).subscribe(([info, byTeam, all]) => {
      if (!info || !info.teams || this.view == null) {
        return;
      }
      /* One tile per user, or one tile per team (with the submissions of all its users) while team scores are displayed. */
      const entries: RankedEntry[] = ScoreScope.displayTeams(info.teams).map((team) => {
        const members = ScoreScope.memberIds(team, info.teams);
        const answers = (all ?? []).filter((s) => members.includes(s.teamId)).flatMap((s) => s.answers ?? []);
        return {
          id: team.id,
          name: team.name,
          score: byTeam.get(team.id) ?? 0,
          color: team.color,
          logoUrl: this.config.resolveApiUrl(`/template/logo/${team.id}`),
          correct: answers.filter((a) => a.status === 'CORRECT').length,
          wrong: answers.filter((a) => a.status === 'WRONG').length,
          pending: answers.filter((a) => a.status === 'INDETERMINATE').length,
          /* Both have the same verdict: what a rule ignores is stored as undecidable, as what a judge cannot decide. */
          undecided: answers.filter((a) => a.status === 'UNDECIDABLE').length,
        };
      });
      this.view.update(entries);
    });
  }

  ngOnDestroy(): void {
    this.subscription?.unsubscribe();
    this.subscription = null;
    this.view?.destroy();
    this.view = null;
  }
}
