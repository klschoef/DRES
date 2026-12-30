import { ComponentFixture, TestBed } from '@angular/core/testing';
import { NO_ERRORS_SCHEMA } from '@angular/core';
import { ActivatedRoute } from '@angular/router';
import { MatSnackBar } from '@angular/material/snack-bar';
import { of, Subject, throwError } from 'rxjs';
import { ApiOwnJudgement, JudgementService } from '../../../openapi';
import { AppConfig } from '../app.config';
import { JudgementOwnComponent } from './judgement-own.component';

describe('JudgementOwnComponent', () => {
  let fixture: ComponentFixture<JudgementOwnComponent>;
  let component: JudgementOwnComponent;
  let service: jasmine.SpyObj<JudgementService>;
  let snackBar: jasmine.SpyObj<MatSnackBar>;
  let list: ApiOwnJudgement[] | 'error';

  const element = () => fixture.nativeElement as HTMLElement;
  const cards = () => Array.from(element().querySelectorAll('.own-entry')) as HTMLElement[];
  const choices = () => Array.from(element().querySelectorAll('.own-choice')) as HTMLElement[];
  const background = () => element().querySelector('.own-background') as HTMLElement;

  function entry(token: string, verdict: string, overrides: Partial<ApiOwnJudgement> = {}): ApiOwnJudgement {
    return {
      token,
      validator: 'v1',
      taskDescription: 'Find shots of a dog.',
      answerSet: { id: 'as-' + token, status: verdict, taskId: 't1', answers: [{ type: 'TEMPORAL', item: { mediaItemId: 'm-' + token, name: 'video-' + token }, start: 1000, end: 5000 }] },
      verdict,
      current: verdict,
      time: 1000,
      others: 0,
      changeable: true,
      ...overrides,
    } as any;
  }

  /** Five seconds pass: the list is fetched again. */
  function refresh() {
    jasmine.clock().tick(JudgementOwnComponent.REFRESH_MS);
    fixture.detectChanges();
  }

  beforeEach(() => {
    jasmine.clock().install();
    list = [entry('b', 'WRONG', { time: 2000 }), entry('a', 'CORRECT', { time: 60000, others: 2 })];
    service = jasmine.createSpyObj('JudgementService', ['getApiV2EvaluationByEvaluationIdJudgeOwn', 'postApiV2EvaluationByEvaluationIdJudge']);
    service.getApiV2EvaluationByEvaluationIdJudgeOwn.and.callFake((() => (list === 'error' ? throwError(() => ({ status: 500 })) : of(list))) as any);
    service.postApiV2EvaluationByEvaluationIdJudge.and.returnValue(of({ description: 'ok', status: true, same: 0, ignored: 0, returned: 0 }) as any);
    snackBar = jasmine.createSpyObj('MatSnackBar', ['open']);
    TestBed.configureTestingModule({
      declarations: [JudgementOwnComponent],
      schemas: [NO_ERRORS_SCHEMA],
      providers: [
        { provide: JudgementService, useValue: service },
        { provide: MatSnackBar, useValue: snackBar },
        { provide: ActivatedRoute, useValue: { params: of({ runId: 'run1' }) } },
        { provide: AppConfig, useValue: { resolveApiUrl: (path: string) => 'https://dres.test/api/v2' + path } },
      ],
    });
    fixture = TestBed.createComponent(JudgementOwnComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
    jasmine.clock().tick(1);
    fixture.detectChanges();
  });

  afterEach(() => {
    fixture.destroy();
    jasmine.clock().uninstall();
  });

  it('asks for the verdicts of the judge in this evaluation', () => {
    expect(service.getApiV2EvaluationByEvaluationIdJudgeOwn).toHaveBeenCalledOnceWith('run1');
  });

  it('shows every verdict with what was submitted, the verdict in its colour, and a picture', () => {
    expect(cards().length).toBe(2);
    const [first, second] = cards();
    expect(first.classList.contains('wrong')).toBeTrue();
    expect(first.querySelector('.own-verdict').textContent.trim()).toBe('Wrong');
    expect(first.querySelector('.own-what').textContent.trim()).toBe('video-b · 0:01 – 0:05');
    expect(first.querySelector('img').getAttribute('src')).toBe('https://dres.test/api/v2/preview/m-b/3000');
    expect(second.classList.contains('correct')).toBeTrue();
    expect(second.querySelector('.own-verdict').textContent.trim()).toBe('Right');
    expect(second.querySelector('.own-when').textContent).toContain('+ 2 other submissions with this verdict');
    expect(element().querySelector('.own-hint').textContent).toContain('The 2 verdicts you have given');
  });

  it('asks again for a picture that was not ready, a moment later, and gives up after a while', () => {
    const first = (list as ApiOwnJudgement[])[0];
    const src = () => {
      fixture.detectChanges();
      return cards()[0].querySelector('img').getAttribute('src');
    };
    component.pictureLoaded(first, { naturalWidth: 57, naturalHeight: 100 });
    expect(src()).toBe('https://dres.test/api/v2/preview/m-b/3000');
    jasmine.clock().tick(JudgementOwnComponent.PICTURE_RETRY_MS);
    expect(src()).toBe('https://dres.test/api/v2/preview/m-b/3000?again=1');
    /* The real picture has arrived: that is it. */
    component.pictureLoaded(first, { naturalWidth: 500, naturalHeight: 281 });
    jasmine.clock().tick(JudgementOwnComponent.PICTURE_RETRY_MS);
    expect(src()).toBe('https://dres.test/api/v2/preview/m-b/3000?again=1');
    /* A picture that never gets ready is asked for eight times in all. */
    for (let i = 0; i < 20; i++) {
      component.pictureLoaded(first, { naturalWidth: 57, naturalHeight: 100 });
      jasmine.clock().tick(JudgementOwnComponent.PICTURE_RETRY_MS);
    }
    expect(src()).toBe('https://dres.test/api/v2/preview/m-b/3000?again=8');
  });

  it('shows what was submitted in words when its picture cannot be loaded', () => {
    cards()[0].querySelector('img').dispatchEvent(new Event('error'));
    fixture.detectChanges();
    expect(cards()[0].querySelector('img')).toBeNull();
    expect(cards()[0].querySelector('.own-text').textContent.trim()).toBe('video-b · 0:01 – 0:05');
    expect(cards()[1].querySelector('img')).not.toBeNull();
  });

  it('shows a text answer as text', () => {
    list = [entry('t', 'UNDECIDABLE', { answerSet: { id: 'as-t', status: 'UNDECIDABLE', taskId: 't1', answers: [{ type: 'TEXT', text: 'a red car' }] } as any })];
    refresh();
    expect(cards()[0].classList.contains('unclear')).toBeTrue();
    expect(cards()[0].querySelector('img')).toBeNull();
    expect(cards()[0].querySelector('.own-text').textContent.trim()).toBe('a red car');
  });

  it('says so when there are no verdicts', () => {
    list = [];
    refresh();
    expect(cards().length).toBe(0);
    expect(element().querySelector('.own-empty').textContent).toContain('You have no verdicts for the current task');
  });

  it('links back to judging', () => {
    expect(element().querySelector('a.own-back-link')).not.toBeNull();
    expect(component.runId).toBe('run1');
  });

  it('fetches the list again every five seconds', () => {
    refresh();
    refresh();
    expect(service.getApiV2EvaluationByEvaluationIdJudgeOwn).toHaveBeenCalledTimes(3);
  });

  it('keeps what it shows when the list cannot be fetched again, and says so only if it has nothing', () => {
    list = 'error';
    refresh();
    expect(cards().length).toBe(2);
    expect(component.failure).toBeNull();

    fixture.destroy();
    fixture = TestBed.createComponent(JudgementOwnComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
    jasmine.clock().tick(1);
    fixture.detectChanges();
    expect(element().textContent).toContain('Your verdicts could not be loaded (500).');
  });

  describe('a verdict that is opened', () => {
    beforeEach(() => {
      cards()[1].click();
      fixture.detectChanges();
    });

    it('shows the submission again, on a background in the colour of the verdict', () => {
      expect(cards().length).toBe(0);
      expect(background().classList.contains('correct')).toBeTrue();
      expect(component.request.value).toEqual({ token: 'a', validator: 'v1', taskDescription: 'Find shots of a dog.', answerSet: (list as ApiOwnJudgement[])[1].answerSet });
      expect(element().querySelectorAll('app-judgement-media-viewer').length).toBe(1);
      expect(element().querySelector('.own-task').textContent).toContain('Find shots of a dog.');
      expect(element().querySelector('.own-detail-line').textContent).toContain('your verdict: Right');
    });

    it('offers the three verdicts and marks the one that was given', () => {
      expect(choices().map((c) => c.querySelector('.own-choice-word').textContent.trim())).toEqual(['Wrong', 'Unclear', 'Right']);
      expect(choices().map((c) => c.classList.contains('chosen'))).toEqual([false, false, true]);
      expect(choices()[2].querySelector('.own-choice-mark').textContent.trim()).toBe('your verdict');
      expect(choices()[2].querySelector('button').getAttribute('aria-pressed')).toBe('true');
      expect(choices()[0].querySelector('button').getAttribute('aria-label')).toBe('Change the verdict to wrong');
    });

    it('changes the verdict with a click on another one', () => {
      service.postApiV2EvaluationByEvaluationIdJudge.and.returnValue(of({ description: 'ok', status: true, same: 2, ignored: 0, returned: 1 }) as any);
      (choices()[0].querySelector('button') as HTMLButtonElement).click();
      fixture.detectChanges();
      expect(service.postApiV2EvaluationByEvaluationIdJudge).toHaveBeenCalledOnceWith('run1', { token: 'a', validator: 'v1', verdict: 'WRONG' } as any);
      expect(background().classList.contains('wrong')).toBeTrue();
      expect(background().classList.contains('correct')).toBeFalse();
      expect(choices().map((c) => c.classList.contains('chosen'))).toEqual([true, false, false]);
      expect(element().querySelector('.own-note').textContent.trim()).toBe(
        'Your verdict is now: wrong. 2 other submissions followed; 1 other submission that a rule had ignored is back in the queue.'
      );
    });

    it('lets the note about the change go away by itself', () => {
      (choices()[0].querySelector('button') as HTMLButtonElement).click();
      fixture.detectChanges();
      expect(element().querySelector('.own-note')).not.toBeNull();
      list = [entry('a', 'WRONG', { time: 0 }), entry('b', 'WRONG')];
      jasmine.clock().tick(JudgementOwnComponent.NOTE_MS);
      fixture.detectChanges();
      expect(element().querySelector('.own-note')).toBeNull();
    });

    it('does nothing on a click on the verdict that was given', () => {
      (choices()[2].querySelector('button') as HTMLButtonElement).click();
      expect(service.postApiV2EvaluationByEvaluationIdJudge).not.toHaveBeenCalled();
    });

    it('sends one change at a time', () => {
      const pending = new Subject<any>();
      service.postApiV2EvaluationByEvaluationIdJudge.and.returnValue(pending as any);
      component.change('WRONG');
      component.change('UNDECIDABLE');
      fixture.detectChanges();
      expect(service.postApiV2EvaluationByEvaluationIdJudge).toHaveBeenCalledTimes(1);
      expect(choices().every((c) => (c.querySelector('button') as HTMLButtonElement).disabled)).toBeTrue();
      pending.next({ description: 'ok', same: 0, ignored: 0, returned: 0 });
      pending.complete();
      fixture.detectChanges();
      expect(choices().every((c) => !(c.querySelector('button') as HTMLButtonElement).disabled)).toBeTrue();
    });

    it('says why when the server does not take the change, and leaves the verdict as it was', () => {
      service.postApiV2EvaluationByEvaluationIdJudge.and.returnValue(
        throwError(() => ({ status: 409, error: { description: 'This verdict cannot be changed anymore: the evaluation has moved on to another task.' } })) as any
      );
      (choices()[0].querySelector('button') as HTMLButtonElement).click();
      fixture.detectChanges();
      expect(snackBar.open.calls.mostRecent().args[0]).toBe(
        'The verdict could not be changed: This verdict cannot be changed anymore: the evaluation has moved on to another task.'
      );
      expect(background().classList.contains('correct')).toBeTrue();
      expect(component.saving).toBeFalse();
    });

    it('puts the changed verdict first in the grid', () => {
      (choices()[0].querySelector('button') as HTMLButtonElement).click();
      (element().querySelector('.own-close') as HTMLButtonElement).click();
      fixture.detectChanges();
      expect(cards().map((c) => c.querySelector('.own-what').textContent.trim())).toEqual(['video-a · 0:01 – 0:05', 'video-b · 0:01 – 0:05']);
      expect(cards().map((c) => c.classList.contains('wrong'))).toEqual([true, true]);
      expect(background()).toBeNull();
    });

    it('follows the list of the server: a verdict somebody else has changed cannot be changed here', () => {
      list = [entry('b', 'WRONG'), entry('a', 'CORRECT', { current: 'WRONG' as any, changeable: false })];
      refresh();
      expect(background().classList.contains('wrong')).toBeTrue();
      expect(choices().length).toBe(0);
      expect(element().querySelector('.own-changed-detail').textContent).toContain('An administrator has changed it: now wrong. You cannot change it here anymore.');
      component.change('UNDECIDABLE');
      expect(service.postApiV2EvaluationByEvaluationIdJudge).not.toHaveBeenCalled();
    });

    it('goes back to the grid when the verdict is not in the list anymore (the evaluation has moved on)', () => {
      list = [];
      refresh();
      expect(component.selected).toBeNull();
      expect(background()).toBeNull();
      expect(element().querySelector('.own-empty')).not.toBeNull();
      expect(component.request.value).toBeNull();
    });
  });

  it('marks a verdict somebody else has changed in the grid, in the colour of what it is now', () => {
    list = [entry('a', 'CORRECT', { current: 'WRONG' as any, changeable: false })];
    refresh();
    expect(cards()[0].classList.contains('wrong')).toBeTrue();
    expect(cards()[0].querySelector('.own-changed').textContent.trim()).toBe('An administrator has changed it: now wrong');
  });

  it('stops asking when it is closed', () => {
    fixture.destroy();
    jasmine.clock().tick(3 * JudgementOwnComponent.REFRESH_MS);
    expect(service.getApiV2EvaluationByEvaluationIdJudgeOwn).toHaveBeenCalledTimes(1);
  });
});
