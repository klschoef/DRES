import { NO_ERRORS_SCHEMA } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, Router } from '@angular/router';
import { MatSnackBar } from '@angular/material/snack-bar';
import { MatDialog, MatDialogRef } from '@angular/material/dialog';
import { of, Subject } from 'rxjs';
import { JudgementViewerComponent } from './judgement-viewer.component';
import { JudgementService } from '../../../openapi';
import { ApiJudgementRequest } from '../../../openapi';

function makeRequest(token: string, desc = 'Find a cat'): ApiJudgementRequest {
  return { token, taskDescription: desc, validator: 'v1', answerSet: { answers: [] } } as any;
}

describe('JudgementViewerComponent', () => {
  let component: JudgementViewerComponent;
  let mockDialog: jasmine.SpyObj<MatDialog>;
  let mockJudgementService: jasmine.SpyObj<JudgementService>;
  let dialogAfterClosed: Subject<void>;

  beforeEach(() => {
    dialogAfterClosed = new Subject<void>();
    const fakeDialogRef = { afterClosed: () => dialogAfterClosed.asObservable() } as MatDialogRef<any>;
    mockDialog = jasmine.createSpyObj('MatDialog', ['open']);
    mockDialog.open.and.returnValue(fakeDialogRef);
    mockJudgementService = jasmine.createSpyObj('JudgementService', [
      'postApiV2EvaluationByEvaluationIdJudge',
      'postApiV2EvaluationByEvaluationIdJudgeAlive',
      'getApiV2EvaluationByEvaluationIdJudgeNext',
      'getApiV2EvaluationByEvaluationIdJudgeStatus',
    ]);

    TestBed.configureTestingModule({
      declarations: [JudgementViewerComponent],
      schemas: [NO_ERRORS_SCHEMA],
      providers: [
        { provide: JudgementService, useValue: mockJudgementService },
        { provide: ActivatedRoute, useValue: { params: of({ runId: 'run1' }) } },
        { provide: MatSnackBar, useValue: jasmine.createSpyObj('MatSnackBar', ['open']) },
        { provide: Router, useValue: jasmine.createSpyObj('Router', ['navigate']) },
        { provide: MatDialog, useValue: mockDialog },
      ],
    });

    const fixture = TestBed.createComponent(JudgementViewerComponent);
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

  describe('handleKeyboardEvent', () => {
    beforeEach(() => {
      mockJudgementService.postApiV2EvaluationByEvaluationIdJudge.and.returnValue(of({ description: 'ok' } as any));
      component['runId'] = of('run1');
      display(makeRequest('tok5'));
    });

    it('judges with the shortcut keys', () => {
      component.handleKeyboardEvent(new KeyboardEvent('keypress', { key: 'w' }));
      expect(mockJudgementService.postApiV2EvaluationByEvaluationIdJudge).toHaveBeenCalledWith('run1', jasmine.objectContaining({ token: 'tok5', verdict: 'WRONG' }));
    });

    it('ignores a key that is held down', () => {
      component.handleKeyboardEvent(new KeyboardEvent('keypress', { key: 'a', repeat: true }));
      expect(mockJudgementService.postApiV2EvaluationByEvaluationIdJudge).not.toHaveBeenCalled();
    });

    it('ignores shortcuts of the browser', () => {
      component.handleKeyboardEvent(new KeyboardEvent('keypress', { key: 'r', ctrlKey: true }));
      expect(mockJudgementService.postApiV2EvaluationByEvaluationIdJudge).not.toHaveBeenCalled();
    });

    it('ignores the shortcut keys while a dialog is open on top of the submission', () => {
      (mockDialog as any).openDialogs = [{}];
      component.handleKeyboardEvent(new KeyboardEvent('keypress', { key: 'a' }));
      expect(mockJudgementService.postApiV2EvaluationByEvaluationIdJudge).not.toHaveBeenCalled();

      (mockDialog as any).openDialogs = [];
      component.handleKeyboardEvent(new KeyboardEvent('keypress', { key: 'a' }));
      expect(mockJudgementService.postApiV2EvaluationByEvaluationIdJudge).toHaveBeenCalledWith('run1', jasmine.objectContaining({ token: 'tok5', verdict: 'CORRECT' }));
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

    it('takes a line off the display when its time is over, also if the server does not answer', () => {
      jasmine.clock().install();
      try {
        jasmine.clock().mockDate(new Date(2027, 0, 1, 12, 0, 0));
        component['showActivity']([activity(1, { age: 5000 })]);
        expect(component.activityLines[0].fadeAfter).toBe(6400); /* 12 s on display, 5 s of which are over; the fade takes 0.6 s. */
        jasmine.clock().tick(6000);
        component['showActivity'](null);
        expect(component.activityLines.length).toBe(1);
        jasmine.clock().tick(2000);
        component['showActivity'](null);
        expect(component.activityLines.length).toBe(0);
      } finally {
        jasmine.clock().uninstall();
      }
    });

    it('starts anew when the numbers of the verdicts start anew', () => {
      component['showActivity']([activity(500)]);
      component['showActivity']([activity(3, { users: ['team9'] })]);
      expect(component.activityLines.map((l) => l.id)).toEqual([500, 3]);
    });
  });
});
