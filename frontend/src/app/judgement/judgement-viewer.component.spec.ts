import { NO_ERRORS_SCHEMA } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { NoopAnimationsModule } from '@angular/platform-browser/animations';
import { ActivatedRoute, Router } from '@angular/router';
import { MatSnackBar } from '@angular/material/snack-bar';
import { MatDialog, MatDialogRef } from '@angular/material/dialog';
import { BehaviorSubject, firstValueFrom, Observable, of, Subject, throwError } from 'rxjs';
import { JudgementViewerComponent } from './judgement-viewer.component';
import { AuthenticationService } from '../services/session/authentication.sevice';
import { JudgementService } from '../../../openapi';
import { ApiJudgementRequest } from '../../../openapi';

function makeRequest(token: string, desc = 'Find a cat'): ApiJudgementRequest {
  return { token, taskDescription: desc, validator: 'v1', answerSet: { answers: [] } } as any;
}

describe('JudgementViewerComponent', () => {
  let component: JudgementViewerComponent;
  let fixture: ComponentFixture<JudgementViewerComponent>;
  /** The user who is logged in, as the authentication service reports it. */
  let user: BehaviorSubject<any>;
  /** What the authentication service hands out as the user; replaced by a test that lets the request fail. */
  let userSource: Observable<any>;
  let mockDialog: jasmine.SpyObj<MatDialog>;
  let mockJudgementService: jasmine.SpyObj<JudgementService>;
  let dialogAfterClosed: Subject<void>;

  /** The verdicts the server says the judge has given for the task, when the page is opened. */
  let ownVerdictsOfServer: any[] | null = [];

  beforeEach(() => {
    ownVerdictsOfServer = [];
    dialogAfterClosed = new Subject<void>();
    const fakeDialogRef = { afterClosed: () => dialogAfterClosed.asObservable() } as MatDialogRef<any>;
    mockDialog = jasmine.createSpyObj('MatDialog', ['open']);
    mockDialog.open.and.returnValue(fakeDialogRef);
    mockJudgementService = jasmine.createSpyObj('JudgementService', [
      'postApiV2EvaluationByEvaluationIdJudge',
      'postApiV2EvaluationByEvaluationIdJudgeAlive',
      'getApiV2EvaluationByEvaluationIdJudgeNext',
      'getApiV2EvaluationByEvaluationIdJudgeStatus',
      'getApiV2EvaluationByEvaluationIdJudgeOwn',
    ]);
    mockJudgementService.getApiV2EvaluationByEvaluationIdJudgeOwn.and.callFake(() => of(ownVerdictsOfServer as any));

    user = new BehaviorSubject<any>({ id: 'u1', username: 'judge1', role: 'JUDGE' });
    userSource = user;

    TestBed.configureTestingModule({
      imports: [NoopAnimationsModule],
      declarations: [JudgementViewerComponent],
      schemas: [NO_ERRORS_SCHEMA],
      providers: [
        { provide: JudgementService, useValue: mockJudgementService },
        { provide: ActivatedRoute, useValue: { params: of({ runId: 'run1' }) } },
        { provide: MatSnackBar, useValue: jasmine.createSpyObj('MatSnackBar', ['open']) },
        { provide: Router, useValue: jasmine.createSpyObj('Router', ['navigate']) },
        { provide: MatDialog, useValue: mockDialog },
        { provide: AuthenticationService, useValue: { get user() { return userSource; } } },
      ],
    });

    fixture = TestBed.createComponent(JudgementViewerComponent);
    component = fixture.componentInstance;

    component.judgePlayer = jasmine.createSpyObj('JudgementMediaViewerComponent', ['stop', 'togglePlaying']);
  });

  /** Puts a request on display the way a poll does; `seen` makes it old enough to be judged. */
  function display(req: ApiJudgementRequest, seen = true) {
    component.judgementRequest = req;
    component.isJudgmentAvailable = true;
    component.observableJudgementRequest.next(req);
    component['shownAt'] = seen ? 0 : Date.now();
  }

  // --- goBack ---

  describe('goBack', () => {
    it('restores the previous request and makes judgment available', () => {
      const req = makeRequest('tok1');
      component.previousJudgementRequest = req;
      component.isJudgmentAvailable = false;

      component.goBack();

      expect(component.judgementRequest).toBe(req);
      expect(component.isJudgmentAvailable).toBeTrue();
      expect(component.revising).toBeTrue();
    });

    it('returns to the request that was on display once the previous verdict has been changed', () => {
      const previous = makeRequest('tok-previous');
      const current = makeRequest('tok-current');
      mockJudgementService.postApiV2EvaluationByEvaluationIdJudge.and.returnValue(of({ description: 'ok' } as any));
      component['runId'] = of('run1');
      component.previousJudgementRequest = previous;
      display(current);

      component.goBack();
      expect(component.judgementRequest).toBe(previous);
      component['shownAt'] = 0;
      component.judge('WRONG');

      expect(mockJudgementService.postApiV2EvaluationByEvaluationIdJudge).toHaveBeenCalledWith('run1', jasmine.objectContaining({ token: 'tok-previous', verdict: 'WRONG' }));
      expect(component.judgementRequest).toBe(current);
      expect(component.isJudgmentAvailable).toBeTrue();
      expect(component.revising).toBeFalse();
      expect(component.previousJudgementRequest).toBe(previous);
    });

    it('returns to the request that was on display when the verdict is kept', () => {
      const previous = makeRequest('tok-previous');
      const current = makeRequest('tok-current');
      component.previousJudgementRequest = previous;
      display(current);

      component.goBack();
      component.cancelRevision();

      expect(mockJudgementService.postApiV2EvaluationByEvaluationIdJudge).not.toHaveBeenCalled();
      expect(component.judgementRequest).toBe(current);
      expect(component.revising).toBeFalse();
      expect(component.previousJudgementRequest).toBe(previous);
    });

    it('clears previousJudgementRequest after going back', () => {
      component.previousJudgementRequest = makeRequest('tok1');
      component.goBack();
      expect(component.previousJudgementRequest).toBeNull();
    });

    it('does nothing when there is no previous request', () => {
      component.previousJudgementRequest = null;
      component.isJudgmentAvailable = false;
      component.goBack();
      expect(component.isJudgmentAvailable).toBeFalse();
      expect(component.judgementRequest).toBeUndefined();
    });

    it('emits the restored request to observableJudgementRequest', () => {
      const req = makeRequest('tok2');
      component.previousJudgementRequest = req;
      let emitted: ApiJudgementRequest | null = null;
      component.observableJudgementRequest.subscribe((r) => (emitted = r));

      component.goBack();

      expect(emitted).toBe(req);
    });
  });

  // --- judge() saves previous request ---

  describe('judge', () => {
    it('saves the current request as previousJudgementRequest before clearing', () => {
      const req = makeRequest('tok3');
      display(req);
      mockJudgementService.postApiV2EvaluationByEvaluationIdJudge.and.returnValue(of({ description: 'ok' } as any));
      component['runId'] = of('run1');

      component.judge('CORRECT');

      expect(component.previousJudgementRequest).toBe(req);
      expect(component.judgementRequest).toBeNull();
      expect(component.isJudgmentAvailable).toBeFalse();
      expect(component.observableJudgementRequest.value).toBeNull();
    });

    it('does nothing while there is no request on display', () => {
      component['runId'] = of('run1');

      expect(() => component.judge('CORRECT')).not.toThrow();

      expect(mockJudgementService.postApiV2EvaluationByEvaluationIdJudge).not.toHaveBeenCalled();
    });

    it('ignores a verdict for a request that has only just appeared', () => {
      const req = makeRequest('tok4');
      display(req, false);
      component['runId'] = of('run1');

      component.judge('CORRECT');

      expect(mockJudgementService.postApiV2EvaluationByEvaluationIdJudge).not.toHaveBeenCalled();
      expect(component.judgementRequest).toBe(req);
      expect(component.isJudgmentAvailable).toBeTrue();
    });
  });

  // --- keyboard shortcuts ---

  // --- what the judge has just rated ---

  describe('the flash of the verdict', () => {
    const flashes = () => Array.from((fixture.nativeElement as HTMLElement).querySelectorAll('.verdict-flash')) as HTMLElement[];
    /** The verdict the page shows: the class of its colour and its words; null if it shows none. */
    const shown = () => {
      fixture.detectChanges();
      const all = flashes();
      expect(all.length).toBeLessThanOrEqual(1);
      if (all.length === 0) {
        return null;
      }
      const colours = ['correct', 'wrong', 'unclear'].filter((colour) => all[0].classList.contains(colour));
      const symbol = all[0].querySelector('.verdict-flash-symbol');
      expect(symbol.getAttribute('aria-hidden')).toBe('true');
      return [colours.join(' '), `${symbol.textContent.trim()} ${all[0].querySelector('.verdict-flash-label').textContent.trim()}`];
    };

    beforeEach(() => {
      jasmine.clock().install();
      mockJudgementService.postApiV2EvaluationByEvaluationIdJudge.and.returnValue(of({ description: 'ok' } as any));
      component['runId'] = of('run1');
    });

    afterEach(() => {
      fixture.destroy();
      jasmine.clock().uninstall();
    });

    it('is not there until the judge rates', () => {
      display(makeRequest('f0'));
      expect(shown()).toBeNull();
    });

    [
      { verdict: 'CORRECT', colour: 'correct', words: '✓ Right' },
      { verdict: 'WRONG', colour: 'wrong', words: '✗ Wrong' },
      { verdict: 'UNDECIDABLE', colour: 'unclear', words: '? Unclear' },
    ].forEach(({ verdict, colour, words }) => {
      it(`shows the verdict ${verdict} in its colour and in words, for half a second`, () => {
        display(makeRequest('f1'));
        component.judge(verdict as any);
        expect(shown()).toEqual([colour, words]);
        jasmine.clock().tick(JudgementViewerComponent.FLASH_TIME - 1);
        expect(shown()).toEqual([colour, words]);
        jasmine.clock().tick(1);
        expect(shown()).toBeNull();
      });
    });

    it('takes half a second', () => {
      expect(JudgementViewerComponent.FLASH_TIME).toBe(500);
    });

    it('is shown for a verdict given with a key', () => {
      display(makeRequest('f2'));
      component.handleKeyboardEvent(new KeyboardEvent('keyup', { key: 'w' }));
      expect(shown()).toEqual(['wrong', '✗ Wrong']);
    });

    it('is not shown for a verdict that is not taken: nothing on display, or only just displayed', () => {
      component.judge('CORRECT');
      expect(shown()).toBeNull();
      display(makeRequest('f3'), false);
      component.judge('CORRECT');
      expect(shown()).toBeNull();
      component.handleKeyboardEvent(new KeyboardEvent('keyup', { key: 'a' }));
      expect(shown()).toBeNull();
    });

    it('starts anew for a verdict that follows at once, and lasts its whole time', () => {
      display(makeRequest('f4'));
      component.judge('CORRECT');
      fixture.detectChanges();
      const first = flashes()[0];
      jasmine.clock().tick(300);
      display(makeRequest('f5'));
      component.judge('WRONG');
      expect(shown()).toEqual(['wrong', '✗ Wrong']);
      /* A new element: its animation starts from the beginning. */
      expect(flashes()[0]).not.toBe(first);
      /* The time of the first verdict is up; the second one is still shown. */
      jasmine.clock().tick(300);
      expect(shown()).toEqual(['wrong', '✗ Wrong']);
      jasmine.clock().tick(200);
      expect(shown()).toBeNull();
    });

    it('is shown for a verdict that changes the previous one', () => {
      const req = makeRequest('f6');
      display(req);
      component.judge('CORRECT');
      jasmine.clock().tick(600);
      component.goBack();
      component['shownAt'] = 0;
      component.judge('WRONG');
      expect(shown()).toEqual(['wrong', '✗ Wrong']);
    });

    it('lies behind the page and takes no clicks', () => {
      display(makeRequest('f7'));
      component.judge('CORRECT');
      fixture.detectChanges();
      document.body.appendChild(fixture.nativeElement);
      const style = window.getComputedStyle(flashes()[0]);
      expect(style.position).toBe('fixed');
      expect(style.zIndex).toBe('-1');
      expect(style.pointerEvents).toBe('none');
      expect(style.backgroundColor).toBe('rgb(11, 79, 31)');
      expect(flashes()[0].parentElement.getAttribute('aria-live')).toBe('polite');
    });

    it('leaves nothing behind when the judge view is closed while it is shown', () => {
      display(makeRequest('f8'));
      component.judge('CORRECT');
      fixture.destroy();
      expect(component.verdictFlashes).toEqual([]);
      expect(() => jasmine.clock().tick(1000)).not.toThrow();
      expect(component.verdictFlashes).toEqual([]);
    });
  });
  // --- other submissions a verdict has settled ---

  describe('the note about other submissions a verdict has settled', () => {
    const notes = () => {
      fixture.detectChanges();
      return Array.from((fixture.nativeElement as HTMLElement).querySelectorAll('.also-settled-note')).map((note) => note.textContent.replace(/\s+/g, ' ').trim());
    };
    /** The judge rates the submission on display, and the server answers with the given numbers. */
    function rate(same: number | undefined, ignored: number | undefined, verdict = 'CORRECT') {
      mockJudgementService.postApiV2EvaluationByEvaluationIdJudge.and.returnValue(of({ description: 'ok', status: true, same, ignored } as any));
      display(makeRequest('n' + Math.random()));
      component.judge(verdict as any);
    }

    beforeEach(() => {
      jasmine.clock().install();
      component['runId'] = of('run1');
    });

    afterEach(() => {
      fixture.destroy();
      jasmine.clock().uninstall();
    });

    it('says in words what the verdict has done', () => {
      expect(JudgementViewerComponent.alsoSettled(0, 0)).toBeNull();
      expect(JudgementViewerComponent.alsoSettled(undefined, null)).toBeNull();
      expect(JudgementViewerComponent.alsoSettled(1, 0)).toBe('Your verdict also settled 1 other submission in the queue: 1 got the same verdict.');
      expect(JudgementViewerComponent.alsoSettled(3, 0)).toBe('Your verdict also settled 3 other submissions in the queue: 3 got the same verdict.');
      expect(JudgementViewerComponent.alsoSettled(0, 1)).toBe('Your verdict also settled 1 other submission in the queue: 1 is ignored now by a rule.');
      expect(JudgementViewerComponent.alsoSettled(0, 2)).toBe('Your verdict also settled 2 other submissions in the queue: 2 are ignored now by a rule.');
      expect(JudgementViewerComponent.alsoSettled(3, 2)).toBe('Your verdict also settled 5 other submissions in the queue: 3 got the same verdict, 2 are ignored now by a rule.');
      expect(JudgementViewerComponent.alsoSettled(-1, NaN)).toBeNull();
    });

    it('is not there when the verdict has settled nothing else', () => {
      rate(0, 0);
      expect(notes()).toEqual([]);
    });

    it('is not there when the server does not say (an older server)', () => {
      rate(undefined, undefined);
      expect(notes()).toEqual([]);
    });

    it('says how many other submissions the verdict has settled, and goes away by itself', () => {
      rate(3, 2);
      expect(notes()).toEqual(['+5Your verdict also settled 5 other submissions in the queue: 3 got the same verdict, 2 are ignored now by a rule.']);
      jasmine.clock().tick(JudgementViewerComponent.ALSO_SETTLED_TIME - 1);
      expect(notes().length).toBe(1);
      jasmine.clock().tick(1);
      expect(notes()).toEqual([]);
    });

    it('stays while the judge goes on rating, each note for its own time', () => {
      rate(1, 0);
      jasmine.clock().tick(2000);
      rate(0, 0);
      rate(0, 4, 'WRONG');
      expect(notes().map((note) => note.split('Your')[0])).toEqual(['+1', '+4']);
      jasmine.clock().tick(4000);
      expect(notes().map((note) => note.split('Your')[0])).toEqual(['+4']);
      jasmine.clock().tick(2000);
      expect(notes()).toEqual([]);
    });

    it('shows at most three notes: the oldest one makes room', () => {
      [1, 2, 3, 4].forEach((n) => rate(n, 0));
      expect(notes().map((note) => note.split('Your')[0])).toEqual(['+2', '+3', '+4']);
      jasmine.clock().tick(JudgementViewerComponent.ALSO_SETTLED_TIME);
      expect(notes()).toEqual([]);
    });

    it('is not there for a verdict the server did not take', () => {
      mockJudgementService.postApiV2EvaluationByEvaluationIdJudge.and.returnValue(throwError(() => ({ status: 409 })));
      display(makeRequest('n409'));
      component.judge('CORRECT');
      expect(notes()).toEqual([]);
    });

    it('takes no clicks and is announced to screen readers', () => {
      rate(2, 0);
      fixture.detectChanges();
      document.body.appendChild(fixture.nativeElement);
      const host = (fixture.nativeElement as HTMLElement).querySelector('.also-settled') as HTMLElement;
      expect(window.getComputedStyle(host).pointerEvents).toBe('none');
      expect(window.getComputedStyle(host).position).toBe('fixed');
      expect(host.getAttribute('aria-live')).toBe('polite');
    });

    it('leaves nothing behind when the judge view is closed', () => {
      rate(2, 0);
      fixture.destroy();
      expect(component.alsoSettledNotes).toEqual([]);
      expect(() => jasmine.clock().tick(10000)).not.toThrow();
    });
  });


  describe('handleKeyboardEvent', () => {
    beforeEach(() => {
      mockJudgementService.postApiV2EvaluationByEvaluationIdJudge.and.returnValue(of({ description: 'ok' } as any));
      component['runId'] = of('run1');
      display(makeRequest('tok5'));
    });

    /** The verdict that was sent for the key, or null, if the key did not judge. */
    function verdictFor(key: string): string | null {
      mockJudgementService.postApiV2EvaluationByEvaluationIdJudge.calls.reset();
      display(makeRequest('tok5'));
      component.handleKeyboardEvent(new KeyboardEvent('keypress', { key }));
      const call = mockJudgementService.postApiV2EvaluationByEvaluationIdJudge.calls.mostRecent();
      return call ? (call.args[1] as any).verdict : null;
    }

    it('judges with the shortcut keys: r for right, w for wrong, u for unclear', () => {
      expect(verdictFor('r')).toBe('CORRECT');
      expect(verdictFor('w')).toBe('WRONG');
      expect(verdictFor('u')).toBe('UNDECIDABLE');
    });

    it('judges with y for yes (right) and n for no (wrong) as well', () => {
      expect(verdictFor('y')).toBe('CORRECT');
      expect(verdictFor('n')).toBe('WRONG');
    });

    it('takes the keys with the shift key or caps lock, too', () => {
      expect(verdictFor('R')).toBe('CORRECT');
      expect(verdictFor('W')).toBe('WRONG');
      expect(verdictFor('Y')).toBe('CORRECT');
      expect(verdictFor('N')).toBe('WRONG');
      expect(verdictFor('U')).toBe('UNDECIDABLE');
    });

    it('has no other keys for a verdict, not the former ones for approving either', () => {
      for (const key of ['a', 'c', 'A', 'C', 'j', 'z', 'x', '1', 'Enter', ' ']) {
        expect(verdictFor(key)).withContext(`key "${key}"`).toBeNull();
      }
    });

    it('ignores a key that is held down', () => {
      component.handleKeyboardEvent(new KeyboardEvent('keypress', { key: 'r', repeat: true }));
      expect(mockJudgementService.postApiV2EvaluationByEvaluationIdJudge).not.toHaveBeenCalled();
    });

    it('ignores shortcuts of the browser', () => {
      component.handleKeyboardEvent(new KeyboardEvent('keypress', { key: 'r', ctrlKey: true }));
      expect(mockJudgementService.postApiV2EvaluationByEvaluationIdJudge).not.toHaveBeenCalled();
    });

    it('ignores the shortcut keys while a dialog is open on top of the submission', () => {
      (mockDialog as any).openDialogs = [{}];
      component.handleKeyboardEvent(new KeyboardEvent('keypress', { key: 'r' }));
      expect(mockJudgementService.postApiV2EvaluationByEvaluationIdJudge).not.toHaveBeenCalled();

      (mockDialog as any).openDialogs = [];
      component.handleKeyboardEvent(new KeyboardEvent('keypress', { key: 'r' }));
      expect(mockJudgementService.postApiV2EvaluationByEvaluationIdJudge).toHaveBeenCalledWith('run1', jasmine.objectContaining({ token: 'tok5', verdict: 'CORRECT' }));
    });
  });

  // --- the page itself ---

  describe('the page', () => {
    const element = () => fixture.nativeElement as HTMLElement;

    it('shows the verdict buttons in the order wrong, unclear, right, each with its key', () => {
      display(makeRequest('tok6'));
      fixture.detectChanges();

      const choices = Array.from(element().querySelectorAll('.verdict-buttons .verdict-choice'));
      expect(choices.map((c) => c.querySelector('button').getAttribute('aria-label'))).toEqual([
        'Reject Submission', 'Submission Unclear', 'Approve Submission'
      ]);
      expect(choices.map((c) => c.querySelector('.verdict-key').textContent.replace(/\s+/g, ' ').trim())).toEqual([
        'W/N wrong', 'U unclear', 'R/Y right'
      ]);
    });

    it('sends the verdict of the button that is clicked', () => {
      mockJudgementService.postApiV2EvaluationByEvaluationIdJudge.and.returnValue(of({ description: 'ok' } as any));
      component['runId'] = of('run1');
      const verdicts: string[] = [];
      for (const side of ['.verdict-wrong', '.verdict-unclear', '.verdict-right']) {
        display(makeRequest('tok7'));
        fixture.detectChanges();
        (element().querySelector(`${side} button`) as HTMLButtonElement).click();
        verdicts.push((mockJudgementService.postApiV2EvaluationByEvaluationIdJudge.calls.mostRecent().args[1] as any).verdict);
      }
      expect(verdicts).toEqual(['WRONG', 'UNDECIDABLE', 'CORRECT']);
    });

    it('offers an administrator the link to the judgement overview of the evaluation', async () => {
      user.next({ id: 'u2', username: 'admin', role: 'ADMIN' });
      fixture.detectChanges();

      expect(element().querySelector('.header a.judgement-overview-link')).not.toBeNull();
      expect(await firstValueFrom(component.overviewLink)).toEqual(['/evaluation/judgement', 'run1']);
    });

    it('does not offer the link to a judge, and not while nobody is known to be logged in', async () => {
      for (const who of [{ id: 'u1', username: 'judge1', role: 'JUDGE' }, { id: 'u3', username: 'viewer1', role: 'VIEWER' }, null]) {
        user.next(who);
        fixture.detectChanges();

        expect(element().querySelector('a.judgement-overview-link')).withContext(who?.role ?? 'nobody').toBeNull();
        expect(await firstValueFrom(component.overviewLink)).withContext(who?.role ?? 'nobody').toBeNull();
      }
    });

    it('has no link when the user cannot be asked for', async () => {
      userSource = throwError(() => new Error('401'));
      const other = TestBed.createComponent(JudgementViewerComponent);
      other.detectChanges();

      expect((other.nativeElement as HTMLElement).querySelector('a.judgement-overview-link')).toBeNull();
      expect(await firstValueFrom(other.componentInstance.overviewLink)).toBeNull();
      other.destroy();
    });
  });

  // --- the page of the judge's own verdicts ---

  describe('the link to the verdicts of the judge', () => {
    const element = () => fixture.nativeElement as HTMLElement;
    const link = () => {
      fixture.detectChanges();
      return element().querySelector('a.own-verdicts-link') as HTMLElement;
    };
    /** The judge rates the submission on display; the server takes the verdict. */
    function rate(token: string, validator = 'v1', verdict = 'CORRECT') {
      display({ ...makeRequest(token), validator } as any);
      component.judge(verdict as any);
    }

    beforeEach(() => {
      mockJudgementService.postApiV2EvaluationByEvaluationIdJudge.and.returnValue(of({ description: 'ok', status: true, same: 0, ignored: 0, returned: 0 } as any));
      component['runId'] = of('run1');
    });

    it('is not there before the judge has given a verdict', () => {
      expect(link()).toBeNull();
      expect(mockJudgementService.getApiV2EvaluationByEvaluationIdJudgeOwn).toHaveBeenCalledOnceWith('run1');
    });

    it('appears with the first verdict and counts the verdicts', async () => {
      rate('o1');
      expect(link().textContent).toContain('My verdicts (1)');
      rate('o2', 'v1', 'WRONG');
      rate('o3');
      expect(link().textContent).toContain('My verdicts (3)');
      expect(await firstValueFrom(component.ownLink)).toEqual(['/judge', 'run1', 'verdicts']);
    });

    it('does not count a verdict that changes the previous one', () => {
      rate('o1');
      component.goBack();
      component['shownAt'] = 0;
      component.judge('WRONG');
      expect(link().textContent).toContain('My verdicts (1)');
    });

    it('does not count a verdict the server did not take', () => {
      mockJudgementService.postApiV2EvaluationByEvaluationIdJudge.and.returnValue(throwError(() => ({ status: 408 })));
      rate('o1');
      expect(link()).toBeNull();
    });

    it('starts anew with the first verdict for another task', () => {
      rate('o1');
      rate('o2');
      rate('n1', 'v2');
      expect(link().textContent).toContain('My verdicts (1)');
    });

    it('is there from the start for a judge who has given verdicts for the task before the page was opened', () => {
      ownVerdictsOfServer = [{ token: 'a', validator: 'v1' }, { token: 'b', validator: 'v1' }];
      const other = TestBed.createComponent(JudgementViewerComponent);
      other.detectChanges();
      expect((other.nativeElement as HTMLElement).querySelector('a.own-verdicts-link').textContent).toContain('My verdicts (2)');
      /* The next verdict for that task is the third one. */
      other.componentInstance['runId'] = of('run1');
      other.componentInstance.judgePlayer = jasmine.createSpyObj('JudgementMediaViewerComponent', ['stop', 'togglePlaying']);
      other.componentInstance['show']({ ...makeRequest('c'), validator: 'v1' } as any);
      other.componentInstance['shownAt'] = 0;
      other.componentInstance.judge('CORRECT');
      other.detectChanges();
      expect((other.nativeElement as HTMLElement).querySelector('a.own-verdicts-link').textContent).toContain('My verdicts (3)');
      other.destroy();
    });

    it('is not there when the server cannot be asked', () => {
      mockJudgementService.getApiV2EvaluationByEvaluationIdJudgeOwn.and.returnValue(throwError(() => ({ status: 500 })));
      const other = TestBed.createComponent(JudgementViewerComponent);
      other.detectChanges();
      expect((other.nativeElement as HTMLElement).querySelector('a.own-verdicts-link')).toBeNull();
      other.destroy();
    });

    it('tells when a changed verdict has brought submissions back to the queue', () => {
      expect(JudgementViewerComponent.alsoSettled(0, 0, 2)).toBe('Your verdict also affected 2 other submissions in the queue: 2 are back in the queue.');
      expect(JudgementViewerComponent.alsoSettled(1, 0, 1)).toBe('Your verdict also settled 2 other submissions in the queue: 1 got the same verdict, 1 is back in the queue.');
      expect(JudgementViewerComponent.alsoSettled(0, 0, 0)).toBeNull();
    });
  });

  // --- the introduction ---

  describe('the introduction', () => {
    afterEach(() => window.history.replaceState(null, ''));

    it('is shown when the judge view is opened', () => {
      component.ngAfterViewInit();
      expect(mockDialog.open).toHaveBeenCalledTimes(1);
    });

    it('is not shown again to a judge who comes back from the page of their verdicts', () => {
      window.history.replaceState({ resumed: true }, '');
      expect(JudgementViewerComponent.resumed()).toBeTrue();
      const init = spyOn<any>(component, 'init');
      const watch = spyOn<any>(component, 'initialiseDeadMansSwitch');
      jasmine.clock().install();
      try {
        component.ngAfterViewInit();
        expect(mockDialog.open).not.toHaveBeenCalled();
        jasmine.clock().tick(1);
        expect(init).toHaveBeenCalledTimes(1);
        expect(watch).toHaveBeenCalledTimes(1);
      } finally {
        jasmine.clock().uninstall();
      }
    });

    it('is shown after a reload or with any other state of the navigation', () => {
      [null, {}, { resumed: 'yes' }, { navigationId: 3 }].forEach((state) => {
        window.history.replaceState(state, '');
        expect(JudgementViewerComponent.resumed()).withContext(JSON.stringify(state)).toBeFalse();
      });
    });
  });

  // --- spacebar ---

  describe('handleKeydown', () => {
    it('calls togglePlaying on spacebar', () => {
      const event = new KeyboardEvent('keydown', { code: 'Space' });
      spyOn(event, 'preventDefault');

      component.handleKeydown(event);

      expect((component.judgePlayer.togglePlaying as jasmine.Spy)).toHaveBeenCalled();
      expect(event.preventDefault).toHaveBeenCalled();
    });

    it('does not call togglePlaying for other keys', () => {
      const event = new KeyboardEvent('keydown', { code: 'KeyA' });
      component.handleKeydown(event);
      expect((component.judgePlayer.togglePlaying as jasmine.Spy)).not.toHaveBeenCalled();
    });

    it('does not crash when judgePlayer is null', () => {
      component.judgePlayer = null;
      const event = new KeyboardEvent('keydown', { code: 'Space' });
      expect(() => component.handleKeydown(event)).not.toThrow();
    });

    it('leaves the spacebar to a dialog that is open', () => {
      (mockDialog as any).openDialogs = [{}];
      const event = new KeyboardEvent('keydown', { code: 'Space' });
      spyOn(event, 'preventDefault');

      component.handleKeydown(event);

      expect((component.judgePlayer.togglePlaying as jasmine.Spy)).not.toHaveBeenCalled();
      expect(event.preventDefault).not.toHaveBeenCalled();
    });
  });

  // --- submissions that are reserved for the judge ---

  describe('reservation of the submission on display', () => {
    const snackBar = () => TestBed.inject(MatSnackBar) as jasmine.SpyObj<MatSnackBar>;
    const calls = () => mockJudgementService.postApiV2EvaluationByEvaluationIdJudgeAlive.calls;

    beforeEach(() => {
      jasmine.clock().install();
      jasmine.clock().mockDate(new Date(2027, 0, 1, 12, 0, 0));
      component['runId'] = of('run1');
      mockJudgementService.postApiV2EvaluationByEvaluationIdJudgeAlive.and.returnValue(of({ description: 'ok' } as any));
    });

    afterEach(() => jasmine.clock().uninstall());

    it('asks the server every few seconds whether the submission is still reserved, without extending the reservation', () => {
      display(makeRequest('tok1'));
      component['lastKeepAlive'] = Date.now(); /* Handed out just now. */
      component['keepAlive']();
      expect(calls().count()).toBe(0);
      jasmine.clock().tick(3000);
      component['keepAlive']();
      expect(calls().mostRecent().args).toEqual(['run1', { token: 'tok1', validator: 'v1', extend: false }]);
      jasmine.clock().tick(1000);
      component['keepAlive']();
      expect(calls().count()).toBe(1);
      jasmine.clock().tick(2000);
      component['keepAlive']();
      expect(calls().count()).toBe(2);
    });

    it('extends the reservation when the judge has been active', () => {
      display(makeRequest('tok1'));
      component['lastKeepAlive'] = Date.now();
      jasmine.clock().tick(10000);
      component['onActivity']();
      component['keepAlive']();
      expect(calls().mostRecent().args).toEqual(['run1', { token: 'tok1', validator: 'v1', extend: true }]);
      jasmine.clock().tick(1000);
      component['keepAlive'](); /* Told just now: nothing to ask. */
      expect(calls().count()).toBe(1);
    });

    it('does not ask when there is no submission on display, or when judging is about to be paused', () => {
      component['keepAlive']();
      display(makeRequest('tok1'));
      component['deadMansSwitchTime'] = component.timeout - 5;
      component['keepAlive']();
      expect(calls().count()).toBe(0);
    });

    it('moves on when an administrator has rated the submission on display', () => {
      mockJudgementService.postApiV2EvaluationByEvaluationIdJudgeAlive.and.returnValue(throwError(() => ({ status: 409 })));
      display(makeRequest('tok1'));
      component['keepAlive']();
      expect(component.isJudgmentAvailable).toBeFalse();
      expect(component.judgementRequest).toBeNull();
      expect(snackBar().open.calls.mostRecent().args[0]).toBe('An administrator has rated this submission in the meantime.');
    });

    it('moves on when the submission on display has gone back to the queue', () => {
      mockJudgementService.postApiV2EvaluationByEvaluationIdJudgeAlive.and.returnValue(throwError(() => ({ status: 408 })));
      display(makeRequest('tok1'));
      component['keepAlive']();
      expect(component.isJudgmentAvailable).toBeFalse();
      expect(snackBar().open.calls.mostRecent().args[0]).toContain('has gone back to the queue');
    });

    it('stays with the submission on display when the server cannot be reached', () => {
      mockJudgementService.postApiV2EvaluationByEvaluationIdJudgeAlive.and.returnValue(throwError(() => ({ status: 0 })));
      const req = makeRequest('tok1');
      display(req);
      component['keepAlive']();
      expect(component.judgementRequest).toBe(req);
      expect(snackBar().open).not.toHaveBeenCalled();
    });

    it('forgets a submission that waits behind a revision when an administrator has rated it', () => {
      mockJudgementService.postApiV2EvaluationByEvaluationIdJudgeAlive.and.callFake((runId: string, body: any) =>
        body.token === 'tok-current' ? throwError(() => ({ status: 409 })) : of({ description: 'ok' } as any)
      );
      const previous = makeRequest('tok-previous');
      component.previousJudgementRequest = previous;
      display(makeRequest('tok-current'));
      component.goBack();
      component['keepAlive']();
      expect(calls().count()).toBe(1); /* Only for the one that is still to be judged. */
      expect(component['interruptedRequest']).toBeNull();
      expect(component.judgementRequest).toBe(previous); /* The revision goes on. */
      expect(snackBar().open).not.toHaveBeenCalled();
    });

    it('says so when a verdict comes after that of an administrator, and offers no way back to it', () => {
      mockJudgementService.postApiV2EvaluationByEvaluationIdJudge.and.returnValue(throwError(() => ({ status: 409 })));
      display(makeRequest('tok1'));
      component.judge('CORRECT');
      expect(snackBar().open.calls.mostRecent().args[0]).toContain('an administrator has rated this submission');
      expect(component.previousJudgementRequest).toBeNull();
      expect(component.isJudgmentAvailable).toBeFalse();
    });
  });

  // --- activity of the other judges ---

  describe('activity of the other judges', () => {
    function activity(id: number, overrides: any = {}): any {
      return { id, age: 500, judge: 'judge2', users: ['team7'], verdict: 'CORRECT', automatic: 0, revised: false, own: false, ...overrides };
    }

    it('shows a verdict of another judge', () => {
      component['showActivity']([activity(1)]);
      expect(component.activityLines.map((l) => l.text)).toEqual(['judge2 rated submission by team7 as Correct']);
      expect(component.activityLines[0].verdict).toBe('CORRECT');
    });

    it('mentions submissions that were rated automatically and names a changed verdict', () => {
      component['showActivity']([
        activity(1, { verdict: 'WRONG', automatic: 2, users: ['team7', 'team8'] }),
        activity(2, { verdict: 'UNDECIDABLE', revised: true, judge: null }),
        activity(3, { users: ['a1', 'b1', 'c1', 'd1', 'e1'] }),
      ]);
      expect(component.activityLines.map((l) => l.text)).toEqual([
        'judge2 rated submissions by team7, team8 as Wrong (+2 overlapping)',
        'A judge changed verdict for submission by team7 to Unclear',
        'judge2 rated submissions by a1, b1, c1 +2 more as Correct',
      ]);
    });

    it('shows neither the own verdicts nor verdicts from before the view was opened', () => {
      component['showActivity']([activity(1, { age: 60000 }), activity(2, { own: true }), activity(3)]);
      expect(component.activityLines.map((l) => l.id)).toEqual([3]);
    });

    it('shows every verdict once, the latest last, and drops the oldest when there are too many', () => {
      component['showActivity']([activity(1), activity(2)]);
      component['showActivity']([activity(1), activity(2), activity(3), activity(4)]);
      expect(component.activityLines.map((l) => l.id)).toEqual([1, 2, 3, 4]);
      component['showActivity']([5, 6, 7, 8, 9, 10].map((id) => activity(id)));
      expect(component.activityLines.map((l) => l.id)).toEqual([3, 4, 5, 6, 7, 8, 9, 10]);
    });

    it('takes a line off the display two seconds after it has appeared, also if the server does not answer', () => {
      jasmine.clock().install();
      try {
        jasmine.clock().mockDate(new Date(2027, 0, 1, 12, 0, 0));
        /* The verdict is 1.5 s old when the view learns about it: the two seconds count from now. */
        component['showActivity']([activity(1, { age: 1500 })]);
        expect(component.activityLines[0].fadeAfter).toBe(1600); /* 2 s on display, the last 0.4 s of which it fades. */
        jasmine.clock().tick(1900);
        component['showActivity'](null);
        expect(component.activityLines.length).toBe(1);
        jasmine.clock().tick(200);
        component['showActivity'](null);
        expect(component.activityLines.length).toBe(0);
      } finally {
        jasmine.clock().uninstall();
      }
    });

    it('lets the older line leave first when another one arrives', () => {
      jasmine.clock().install();
      try {
        jasmine.clock().mockDate(new Date(2027, 0, 1, 12, 0, 0));
        component['showActivity']([activity(1)]);
        jasmine.clock().tick(1000);
        component['showActivity']([activity(1), activity(2)]);
        expect(component.activityLines.map((l) => l.id)).toEqual([1, 2]);
        jasmine.clock().tick(1000);
        component['showActivity']([activity(1), activity(2)]);
        expect(component.activityLines.map((l) => l.id)).toEqual([2]);
        jasmine.clock().tick(1000);
        component['showActivity']([activity(1), activity(2)]);
        expect(component.activityLines.length).toBe(0);
      } finally {
        jasmine.clock().uninstall();
      }
    });

    it('does not show a verdict that is more than a few seconds old', () => {
      component['showActivity']([activity(1, { age: 5000 }), activity(2, { age: 4900 })]);
      expect(component.activityLines.map((l) => l.id)).toEqual([2]);
    });

    it('starts anew when the numbers of the verdicts start anew', () => {
      component['showActivity']([activity(500)]);
      component['showActivity']([activity(3, { users: ['team9'] })]);
      expect(component.activityLines.map((l) => l.id)).toEqual([500, 3]);
    });
  });
});
