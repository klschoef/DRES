import { of, Subject, throwError } from 'rxjs';
import { SubmissionViewDialogComponent } from './submission-view-dialog.component';
import { describeView, hasDescription, styleOf, SubmissionView, SubmissionViewDialogData, submitterOf, verdictOf } from './submission-view';

function view(overrides: Partial<SubmissionView> = {}): SubmissionView {
  return {
    evaluationId: 'run1',
    evaluation: 'VBS 2027',
    taskId: 'task1',
    task: 'avs-1',
    taskDescription: 'Find shots of a red car at night.',
    user: 'aurora1',
    team: 'aurora',
    timestamp: 1_800_000_000_000,
    answerSet: {
      id: 'set1',
      status: 'INDETERMINATE',
      taskId: 'task1',
      answers: [{ type: 'TEMPORAL', item: { mediaItemId: 'item1', name: 'v_00123', type: 'VIDEO', collectionId: 'c', location: 'v_00123.mp4', durationMs: 60000, fps: 25 }, start: 10000, end: 12500 } as any],
    },
    verdict: 'INDETERMINATE',
    waiting: true,
    ...overrides,
  };
}

describe('what the dialog says about a submission', () => {
  it('names who has submitted; the team only if it is not the name of the user', () => {
    expect(submitterOf({ user: 'aurora1', team: 'aurora' })).toBe('aurora1 (team aurora)');
    expect(submitterOf({ user: 'solo', team: 'solo' })).toBe('solo');
    expect(submitterOf({ user: 'aurora1' })).toBe('aurora1');
    expect(submitterOf({ team: 'aurora' })).toBe('team aurora');
    expect(submitterOf({})).toBe('nobody who was logged in');
  });

  it('describes what was submitted: the item with its segment, the text, several answers in a row', () => {
    expect(describeView(view())).toContain('v_00123');
    expect(describeView(view())).toContain('0:10');
    expect(describeView(view({ answerSet: { id: '', status: 'INDETERMINATE', taskId: '', answers: [] } }))).toBe('Empty submission');
    const two = view();
    two.answerSet = { ...two.answerSet, answers: [...two.answerSet.answers, { type: 'TEXT', text: 'a red car' } as any] };
    expect(describeView(two).split('; ').length).toBe(2);
    expect(describeView(two)).toContain('a red car');
  });

  it('where the server has nothing to show, it describes what the client has sent', () => {
    const empty = view({ answerSet: { id: '', status: 'INDETERMINATE', taskId: '', answers: [] } });
    expect(describeView(empty, ['no_such_video · 0:00.000 – 0:01.000'])).toBe('no_such_video · 0:00.000 – 0:01.000');
    expect(describeView(empty, ['first', '', '  ', 'second'])).toBe('first; second');
    expect(describeView(empty, [])).toBe('Empty submission');
    expect(describeView(empty, undefined)).toBe('Empty submission');
    /* What the server can show goes first. */
    expect(describeView(view(), ['something else'])).toContain('v_00123');
    expect(describeView(view(), ['something else'])).not.toContain('something else');
  });

  it('calls the verdicts as administrators do, and has a colour for each', () => {
    expect(verdictOf({ verdict: 'CORRECT' })).toBe('Correct');
    expect(verdictOf({ verdict: 'WRONG' })).toBe('Wrong');
    expect(verdictOf({ verdict: 'UNDECIDABLE' })).toBe('Undecided');
    expect(verdictOf({ verdict: 'INDETERMINATE' })).toBe('Waiting for a verdict');
    /* An attempt that was rejected has no verdict. */
    expect(verdictOf({})).toBe('Rejected');
    expect(styleOf({ verdict: 'CORRECT' })).toBe('correct');
    expect(styleOf({ verdict: 'WRONG' })).toBe('wrong');
    expect(styleOf({ verdict: 'UNDECIDABLE' })).toBe('unclear');
    expect(styleOf({ verdict: 'INDETERMINATE' })).toBe('pending');
    expect(styleOf({})).toBe('pending');
    expect(styleOf(null)).toBe('pending');
  });
});

describe('SubmissionViewDialogComponent', () => {
  let dialogRef: any;

  function open(data: SubmissionViewDialogData): SubmissionViewDialogComponent {
    dialogRef = jasmine.createSpyObj('MatDialogRef', ['close']);
    const component = new SubmissionViewDialogComponent(dialogRef, data);
    component.ngOnInit();
    return component;
  }

  it('says so when there is nothing to play, and lists what the client has sent', () => {
    const empty = view({ answerSet: { id: '', status: 'INDETERMINATE', taskId: '', answers: [] }, verdict: undefined, waiting: false, note: 'This attempt was rejected: Task is not running. The server knows no media item named \'no_such_video\', so there is nothing to show for it.' });
    const source = new Subject<SubmissionView>();
    const component = open({ load: () => source.asObservable(), sent: ['no_such_video · 0:00.000 – 0:01.000', ' '] });
    /* Not before the server has answered. */
    expect(component.nothing).toBeFalse();
    source.next(empty);
    expect(component.nothing).toBeTrue();
    expect(component.sent).toEqual(['no_such_video · 0:00.000 – 0:01.000']);
    expect(component.what).toBe('no_such_video · 0:00.000 – 0:01.000');
    expect(component.verdict).toBe('Rejected');
    expect(component.ratable).toBeFalse();
    /* An entry that came with nothing at all. */
    const bare = open({ load: () => of(empty) });
    expect(bare.nothing).toBeTrue();
    expect(bare.sent).toEqual([]);
    expect(bare.what).toBe('Empty submission');
    /* Something to show: the viewer, not the note. */
    expect(open({ load: () => of(view()), sent: ['v_00123'] }).nothing).toBeFalse();
    /* A text is something to show. */
    const text = open({ load: () => of(view({ answerSet: { id: 's', status: 'INDETERMINATE', taskId: 't', answers: [{ type: 'TEXT', text: 'forty-two' } as any] } })), sent: ['“forty-two”'] });
    expect(text.nothing).toBeFalse();
    expect(text.answers.length).toBe(1);
    expect(text.what).toContain('forty-two');
  });

  it('fetches the submission and hands it to the viewer of the judge view', () => {
    const source = new Subject<SubmissionView>();
    const component = open({ load: () => source.asObservable(), title: 'aurora1 · avs-1' });
    expect(component.view).toBeNull();
    expect(component.request.value).toBeNull();
    expect(component.ratable).toBeFalse();
    source.next(view());
    expect(component.submitter).toBe('aurora1 (team aurora)');
    expect(component.verdict).toBe('Waiting for a verdict');
    expect(component.style).toBe('pending');
    expect(component.answers.length).toBe(1);
    expect(component.request.value.taskDescription).toBe('Find shots of a red car at night.');
    expect(component.request.value.answerSet.answers[0].item.mediaItemId).toBe('item1');
    component.ngOnDestroy();
    /* The viewer is told to let go of the video. */
    expect(component.request.isStopped).toBeTrue();
  });

  it('uses the name of the task where there is no description, and shows the verdict in its colour', () => {
    const component = open({ load: () => of(view({ taskDescription: undefined, verdict: 'WRONG', waiting: false })) });
    expect(component.request.value.taskDescription).toBe('avs-1');
    expect(component.style).toBe('wrong');
    expect(component.verdict).toBe('Wrong');
    expect(component.described).toBeFalse();
  });

  it('shows a description only if the task has one (a task without one comes with its name)', () => {
    expect(hasDescription(view())).toBeTrue();
    expect(hasDescription(view({ taskDescription: 'avs-1' }))).toBeFalse();
    expect(hasDescription(view({ taskDescription: ' avs-1 ' }))).toBeFalse();
    expect(hasDescription(view({ taskDescription: '' }))).toBeFalse();
    expect(hasDescription(view({ taskDescription: '   ' }))).toBeFalse();
    expect(hasDescription(view({ taskDescription: undefined }))).toBeFalse();
    expect(hasDescription(view({ task: undefined, taskDescription: 'Find it.' }))).toBeTrue();
    expect(hasDescription(null)).toBeFalse();
    expect(hasDescription(undefined)).toBeFalse();
    expect(open({ load: () => of(view()) }).described).toBeTrue();
    expect(open({ load: () => of(view({ taskDescription: 'avs-1' })) }).described).toBeFalse();
    /* Nothing has arrived yet. */
    expect(open({ load: () => new Subject<SubmissionView>() }).described).toBeFalse();
  });

  it('says why a submission cannot be shown', () => {
    let component = open({ load: () => throwError(() => ({ status: 403, error: { description: 'What was submitted is withheld until the task has ended: the task hides its results.' } })) });
    expect(component.failure).toBe('What was submitted is withheld until the task has ended: the task hides its results.');
    expect(component.view).toBeNull();
    component = open({ load: () => throwError(() => ({ status: 404, error: { description: 'There is nothing to show for this attempt.' } })) });
    expect(component.failure).toBe('There is nothing to show for this attempt.');
    component = open({ load: () => throwError(() => ({ status: 500 })) });
    expect(component.failure).toBe('The submission could not be loaded (500).');
    component = open({ load: () => throwError(() => ({})) });
    expect(component.failure).toBe('The submission could not be loaded (no answer).');
  });

  it('lets a submission that waits for its verdict be rated, if whoever opened it allows that, and closes with what the server says', () => {
    const rate = jasmine.createSpy('rate').and.returnValue(of('1 submission rated as wrong.'));
    const component = open({ load: () => of(view()), rate });
    expect(component.ratable).toBeTrue();
    expect(component.verdicts.map((v) => component.word(v))).toEqual(['Correct', 'Wrong', 'Undecided']);
    expect(component.verdicts.map((v) => component.icon(v))).toEqual(['thumb_up', 'thumb_down', 'live_help']);
    component.rate('WRONG');
    expect(rate).toHaveBeenCalledOnceWith('WRONG');
    expect(dialogRef.close).toHaveBeenCalledOnceWith({ rated: 'WRONG', message: '1 submission rated as wrong.' });
  });

  it('does not offer to rate what has its verdict, what was opened for looking only, or what has not arrived', () => {
    const rate = jasmine.createSpy('rate').and.returnValue(of('done'));
    let component = open({ load: () => of(view({ verdict: 'CORRECT', waiting: false })), rate });
    expect(component.ratable).toBeFalse();
    component.rate('WRONG');
    expect(rate).not.toHaveBeenCalled();
    component = open({ load: () => of(view()) });
    expect(component.ratable).toBeFalse();
    component = open({ load: () => new Subject<SubmissionView>().asObservable(), rate });
    expect(component.ratable).toBeFalse();
  });

  it('stays open and says so if the verdict could not be placed; a second click while one is on its way does nothing', () => {
    const answer = new Subject<string>();
    const rate = jasmine.createSpy('rate').and.returnValue(answer.asObservable());
    const component = open({ load: () => of(view()), rate });
    component.rate('CORRECT');
    component.rate('WRONG');
    expect(rate).toHaveBeenCalledTimes(1);
    expect(component.saving).toBeTrue();
    answer.error({ status: 404, error: { description: 'Evaluation run1 is not running.' } });
    expect(component.saving).toBeFalse();
    expect(component.failure).toBe('The verdict could not be placed (Evaluation run1 is not running.).');
    expect(dialogRef.close).not.toHaveBeenCalled();
    component.close();
    expect(dialogRef.close).toHaveBeenCalledOnceWith();
  });
});
