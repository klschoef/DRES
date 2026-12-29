import { of, Subject, throwError } from 'rxjs';
import { JudgementOverviewComponent } from './judgement-overview.component';
import { OverviewTile } from './judgement-replay';

function tile(id: string, overrides: Partial<OverviewTile> = {}): OverviewTile {
  return { id, user: `user-${id}`, team: 'team', task: 'avs-1', item: 'v_00001', start: 1000, end: 2000, waiting: 3000, ...overrides } as OverviewTile;
}

describe('JudgementOverviewComponent: rating by the administrator', () => {
  let component: JudgementOverviewComponent;
  let service: any;
  let dialog: any;
  let snackBar: any;
  let confirmation: Subject<any>;

  beforeEach(() => {
    confirmation = new Subject<any>();
    service = jasmine.createSpyObj('EvaluationAdministratorService', ['postApiV2EvaluationAdminByEvaluationIdJudgeVerdict']);
    service.postApiV2EvaluationAdminByEvaluationIdJudgeVerdict.and.returnValue(of({ status: true, description: '2 submissions rated as wrong.' }));
    dialog = jasmine.createSpyObj('MatDialog', ['open']);
    dialog.open.and.returnValue({ afterClosed: () => confirmation.asObservable() });
    snackBar = jasmine.createSpyObj('MatSnackBar', ['open']);
    component = new JudgementOverviewComponent({ snapshot: {} } as any, service, dialog, snackBar);
    component.runId = 'run1';
    component.mode = 'live';
  });

  /** Puts tiles on display the way an answer of the server does. */
  function display(...tiles: OverviewTile[]) {
    component['show'](tiles, 0, 0);
  }

  const selected = () => Array.from(component.selected).sort();

  it('selects and deselects a submission that waits for its verdict with a click', () => {
    display(tile('a'), tile('b', { judge: 'judge1', judgeFor: 500 }));
    expect(component.selectable).toBe(2);
    component.toggle(component.tiles[0]);
    component.toggle(component.tiles[1]);
    expect(selected()).toEqual(['a', 'b']);
    component.toggle(component.tiles[0]);
    expect(selected()).toEqual(['b']);
  });

  it('does not select a submission that has its verdict, nor anything in a replay', () => {
    display(tile('a', { verdict: 'CORRECT', how: 'VERDICT', resolvedFor: 100 }), tile('b'));
    component.toggle(component.tiles[0]);
    expect(component.selectable).toBe(1);
    expect(selected()).toEqual([]);
    component.mode = 'replay';
    component.toggle(component.tiles[1]);
    component.selectAll();
    expect(selected()).toEqual([]);
  });

  it('selects a range with the shift key, and deselects one the same way', () => {
    display(tile('a'), tile('b'), tile('c', { verdict: 'WRONG', how: 'VERDICT', resolvedFor: 100 }), tile('d'), tile('e'));
    const shift = { shiftKey: true, preventDefault: () => {} } as MouseEvent;
    component.toggle(component.tiles[3]);
    component.toggle(component.tiles[0], shift);
    expect(selected()).toEqual(['a', 'b', 'd']); /* c has its verdict. */
    component.toggle(component.tiles[1], shift); /* From a (clicked last) to b: both are deselected, as b was selected. */
    expect(selected()).toEqual(['d']);
  });

  it('selects all submissions that wait for their verdict, and deselects them all', () => {
    display(tile('a'), tile('b', { judge: 'judge1' }), tile('c', { verdict: 'CORRECT', how: 'AUTOMATIC', resolvedFor: 0 }));
    component.selectAll();
    expect(selected()).toEqual(['a', 'b']);
    component.deselectAll();
    expect(selected()).toEqual([]);
  });

  it('takes a submission out of the selection once it has its verdict or has left', () => {
    display(tile('a'), tile('b'), tile('c'));
    component.selectAll();
    display(tile('a', { verdict: 'CORRECT', how: 'VERDICT', by: 'judge1', resolvedFor: 0 }), tile('c'), tile('d'));
    expect(selected()).toEqual(['c']);
    expect(component.selectable).toBe(2);
  });

  it('rates a single selected submission right away', () => {
    display(tile('a'), tile('b'));
    component.toggle(component.tiles[1]);
    component.rate('CORRECT');
    expect(dialog.open).not.toHaveBeenCalled();
    expect(service.postApiV2EvaluationAdminByEvaluationIdJudgeVerdict).toHaveBeenCalledWith('run1', { answerSets: ['b'], verdict: 'CORRECT' });
    expect(selected()).toEqual([]);
    expect(snackBar.open.calls.mostRecent().args[0]).toBe('2 submissions rated as wrong.');
    expect(component.rating).toBeFalse();
  });

  it('asks before it rates several submissions, and rates what is still selected then', () => {
    display(tile('a'), tile('b'), tile('c'));
    component.selectAll();
    component.rate('WRONG');
    expect(dialog.open.calls.mostRecent().args[1].data.text).toContain('Rate the 3 selected submissions as wrong?');
    expect(service.postApiV2EvaluationAdminByEvaluationIdJudgeVerdict).not.toHaveBeenCalled();
    /* While the question is open, a judge rates one of them. */
    display(tile('a'), tile('b', { verdict: 'CORRECT', how: 'VERDICT', by: 'judge1', resolvedFor: 0 }), tile('c'));
    confirmation.next(true);
    expect(service.postApiV2EvaluationAdminByEvaluationIdJudgeVerdict).toHaveBeenCalledWith('run1', { answerSets: ['a', 'c'], verdict: 'WRONG' });
    expect(selected()).toEqual([]);
  });

  it('rates nothing when the question is answered with no, and keeps the selection', () => {
    display(tile('a'), tile('b'));
    component.selectAll();
    component.rate('UNDECIDABLE');
    expect(dialog.open.calls.mostRecent().args[1].data.text).toContain('as undecided?');
    confirmation.next(undefined);
    expect(service.postApiV2EvaluationAdminByEvaluationIdJudgeVerdict).not.toHaveBeenCalled();
    expect(selected()).toEqual(['a', 'b']);
  });

  it('rates nothing without a selection', () => {
    display(tile('a'));
    component.rate('CORRECT');
    expect(dialog.open).not.toHaveBeenCalled();
    expect(service.postApiV2EvaluationAdminByEvaluationIdJudgeVerdict).not.toHaveBeenCalled();
  });

  it('keeps the selection and says so when the server refuses', () => {
    service.postApiV2EvaluationAdminByEvaluationIdJudgeVerdict.and.returnValue(throwError(() => ({ status: 401, error: { description: 'Unauthorized request!' } })));
    display(tile('a'));
    component.toggle(component.tiles[0]);
    component.rate('CORRECT');
    expect(selected()).toEqual(['a']);
    expect(component.rating).toBeFalse();
    expect(snackBar.open.calls.mostRecent().args[0]).toBe('The verdict could not be placed (Unauthorized request!).');
  });

  it('does not take a second verdict or a change of the selection while one is on its way', () => {
    const answer = new Subject<any>();
    service.postApiV2EvaluationAdminByEvaluationIdJudgeVerdict.and.returnValue(answer.asObservable());
    display(tile('a'), tile('b'));
    component.toggle(component.tiles[0]);
    component.rate('CORRECT');
    expect(component.rating).toBeTrue();
    component.rate('WRONG');
    component.toggle(component.tiles[1]);
    expect(service.postApiV2EvaluationAdminByEvaluationIdJudgeVerdict).toHaveBeenCalledTimes(1);
    expect(selected()).toEqual(['a']);
    answer.next({ status: true, description: '1 submission rated as correct.' });
    expect(component.rating).toBeFalse();
    expect(selected()).toEqual([]);
  });

  it('tells in the details of a tile how to select it', () => {
    display(tile('a'), tile('b', { verdict: 'CORRECT', how: 'VERDICT', by: 'judge1', resolvedFor: 0 }));
    expect(component.details(component.tiles[0])).toContain('click to select');
    component.toggle(component.tiles[0]);
    expect(component.details(component.tiles[0])).toContain('selected (click to deselect)');
    expect(component.details(component.tiles[1])).not.toContain('select');
  });
});
