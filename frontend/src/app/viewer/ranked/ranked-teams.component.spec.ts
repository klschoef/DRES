import { ComponentFixture, TestBed } from '@angular/core/testing';
import { BehaviorSubject, of } from 'rxjs';
import { ApiEvaluationInfo, ApiEvaluationState, ApiSubmission, EvaluationScoresService, EvaluationService } from '../../../../openapi';
import { AppConfig } from '../../app.config';
import { ScoreScope } from '../score-scope.interceptor';
import { RankedTeamsComponent } from './ranked-teams.component';

describe('RankedTeamsComponent', () => {
  let fixture: ComponentFixture<RankedTeamsComponent>;
  let submissions: ApiSubmission[];

  const state = new BehaviorSubject<ApiEvaluationState>({ evaluationId: 'eval1', taskId: 'task1', taskStatus: 'RUNNING' } as any);
  const info = new BehaviorSubject<ApiEvaluationInfo>({
    id: 'eval1',
    name: 'evaluation',
    type: 'SYNCHRONOUS',
    teams: [
      { id: 'a1', name: 'alpha1', color: '#ff0000' },
      { id: 'a2', name: 'alpha2', color: '#ff0000' },
      { id: 'b1', name: 'beta1', color: '#0000ff' },
    ],
  } as any);

  /** A submission of the given team with one answer set of each of the given verdicts. */
  const submission = (teamId: string, ...verdicts: string[]): ApiSubmission =>
    ({ submissionId: `${teamId}-${verdicts.join('-')}`, teamId, answers: verdicts.map((status) => ({ status })) } as any);

  /** The numbers on the tiles by the names on them: correct, wrong, not yet judged, ignored or undecided. */
  function tiles(): Record<string, string> {
    const result: Record<string, string> = {};
    (fixture.nativeElement as HTMLElement).querySelectorAll('.rk-tile').forEach((tile) => {
      result[tile.querySelector('.rk-name').textContent] = Array.from(tile.querySelectorAll('.rk-counts > span'))
        .map((span) => span.textContent)
        .join(' ');
    });
    return result;
  }

  function create(ranked: boolean): void {
    fixture = TestBed.createComponent(RankedTeamsComponent);
    fixture.componentInstance.info = info;
    fixture.componentInstance.state = state;
    fixture.componentInstance.ranked = ranked;
    fixture.detectChanges();
    /* The submissions are fetched every two seconds. */
    state.next(state.value);
    jasmine.clock().tick(2100);
  }

  beforeEach(() => {
    jasmine.clock().install();
    ScoreScope.team = false;
    submissions = [
      submission('a1', 'CORRECT'),
      submission('a1', 'CORRECT'),
      submission('a1', 'UNDECIDABLE'),
      submission('a1', 'WRONG'),
      submission('a2', 'INDETERMINATE'),
      submission('a2', 'UNDECIDABLE'),
      submission('a2', 'UNDECIDABLE'),
      submission('b1', 'INDETERMINATE'),
    ];
    TestBed.configureTestingModule({
      imports: [RankedTeamsComponent],
      providers: [
        { provide: EvaluationService, useValue: { getApiV2EvaluationByEvaluationIdSubmissionList: () => of(submissions) } },
        { provide: EvaluationScoresService, useValue: { getApiV2ScoreEvaluationByEvaluationIdCurrent: () => of({ scores: [{ teamId: 'a1', score: 500 }] }) } },
        { provide: AppConfig, useValue: { resolveApiUrl: (path: string) => `http://dres.test/api/v2${path}` } },
      ],
    });
  });

  afterEach(() => {
    fixture?.destroy();
    ScoreScope.team = false;
    jasmine.clock().uninstall();
  });

  [true, false].forEach((ranked) => {
    const layout = ranked ? 'Ranked view' : 'Ranked view, fixed team bar';

    it(`counts the submissions of every user by their verdicts, the ignored and undecided ones among them (${layout})`, () => {
      create(ranked);
      expect(tiles()).toEqual({ alpha1: '2 1 0 1', alpha2: '0 0 1 2', beta1: '0 0 1 0' });
    });

    it(`counts the submissions of all users of a team while team scores are displayed (${layout})`, () => {
      ScoreScope.team = true;
      create(ranked);
      expect(tiles()).toEqual({ alpha: '2 1 1 3', beta: '0 0 1 0' });
    });
  });

  it('follows the verdicts as they change', () => {
    create(true);
    /* The judges are done with alpha2: one correct, the rest is ignored. */
    submissions = [submission('a2', 'CORRECT'), submission('a2', 'UNDECIDABLE'), submission('a2', 'UNDECIDABLE')];
    state.next(state.value);
    jasmine.clock().tick(2100);
    expect(tiles()).toEqual({ alpha1: '0 0 0 0', alpha2: '1 0 0 2', beta1: '0 0 0 0' });
  });
});
