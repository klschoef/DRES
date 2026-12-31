import { ComponentFixture, TestBed } from '@angular/core/testing';
import { BehaviorSubject, Observable, Subject, throwError } from 'rxjs';
import { ApiEvaluationInfo, ApiEvaluationState, ApiScoreProgress, EvaluationScoresService } from '../../../../openapi';
import { AppConfig } from '../../app.config';
import { ScoreScope } from '../score-scope.interceptor';
import { TaskWinnersComponent } from './task-winners.component';

function state(taskStatus: string, taskId: string | null = 'task1', evaluationId = 'eval1'): ApiEvaluationState {
  return { evaluationId, evaluationStatus: 'ACTIVE', taskId, taskStatus, taskTemplateId: 'template1', timeLeft: 0, timeElapsed: 0 } as any;
}

function progress(overrides: Partial<ApiScoreProgress> = {}): ApiScoreProgress {
  return {
    evaluationId: 'eval1',
    taskId: 'task1',
    taskName: 'kis-1',
    taskGroup: 'KIS-V',
    enabled: true,
    team: false,
    duration: 120000,
    pending: 0,
    scored: 2,
    series: [
      { teamId: 'team-a', name: 'alpha1', rank: 1, score: 950, steps: [{ time: 30000, score: 950, correct: 1, wrong: 0 }] },
      { teamId: 'team-b', name: 'beta1', rank: 2, score: 800, steps: [{ time: 60000, score: 800, correct: 1, wrong: 1 }] },
    ],
    ...overrides,
  } as ApiScoreProgress;
}

describe('TaskWinnersComponent', () => {
  let fixture: ComponentFixture<TaskWinnersComponent>;
  let component: TaskWinnersComponent;
  let scores: jasmine.SpyObj<EvaluationScoresService>;
  let states: Subject<ApiEvaluationState>;
  let info: BehaviorSubject<ApiEvaluationInfo>;
  /** The requests that have been sent and not been answered yet, oldest first. */
  let requests: Subject<ApiScoreProgress>[];

  const panel = () => fixture.nativeElement.querySelector('.tw-panel') as HTMLElement;
  /** Answers the oldest request that is still open. */
  const answer = (value: ApiScoreProgress) => {
    const request = requests.shift();
    request.next(value);
    request.complete();
  };
  const asked = () => scores.getApiV2ScoreEvaluationByEvaluationIdProgressByTaskId.calls.count();
  /** The requests that were sent, as 'whole' or 'brief' (the short form: who is listed and how many verdicts are missing). */
  const kinds = () => scores.getApiV2ScoreEvaluationByEvaluationIdProgressByTaskId.calls.allArgs().map((args) => (args[4] === true ? 'brief' : 'whole'));
  /** The short form of an answer. */
  const brief = (value: ApiScoreProgress) => ({ ...value, series: value.series.map((series) => ({ ...series, steps: [] })) } as ApiScoreProgress);

  beforeEach(() => {
    jasmine.clock().install();
    jasmine.clock().mockDate(new Date(2027, 0, 1, 12, 0, 0));
    ScoreScope.team = false;
    requests = [];
    scores = jasmine.createSpyObj('EvaluationScoresService', ['getApiV2ScoreEvaluationByEvaluationIdProgressByTaskId']);
    scores.getApiV2ScoreEvaluationByEvaluationIdProgressByTaskId.and.callFake((() => {
      const request = new Subject<ApiScoreProgress>();
      requests.push(request);
      /* A request that is cancelled is not open anymore. */
      return new Observable<ApiScoreProgress>((subscriber) => {
        const subscription = request.subscribe(subscriber);
        return () => {
          subscription.unsubscribe();
          const index = requests.indexOf(request);
          if (index >= 0) {
            requests.splice(index, 1);
          }
        };
      });
    }) as any);
    states = new Subject<ApiEvaluationState>();
    info = new BehaviorSubject<ApiEvaluationInfo>({
      id: 'eval1',
      name: 'evaluation',
      type: 'SYNCHRONOUS',
      teams: [
        { id: 'team-a', name: 'alpha1', color: '#ff0000' },
        { id: 'team-b', name: 'beta1', color: '#0000ff' },
      ],
    } as any);

    TestBed.configureTestingModule({
      imports: [TaskWinnersComponent],
      providers: [
        { provide: EvaluationScoresService, useValue: scores },
        { provide: AppConfig, useValue: { resolveApiUrl: (path: string) => `http://dres.test/api/v2${path}` } },
      ],
    });
    fixture = TestBed.createComponent(TaskWinnersComponent);
    component = fixture.componentInstance;
    component.state = states;
    component.info = info;
    fixture.detectChanges();
  });

  afterEach(() => {
    fixture.destroy();
    ScoreScope.team = false;
    jasmine.clock().uninstall();
  });

  /** A second passes (or the given time, in milliseconds), and the viewer polls the given state. */
  function poll(next: ApiEvaluationState, after = 1000): void {
    jasmine.clock().tick(after);
    states.next(next);
  }

  /** What the server says about a task that is running and in which nobody has points yet. */
  const nobodyYet = (taskId = 'task1') => brief(progress({ taskId, running: true, duration: 20000, scored: 0, series: [] }));

  /**
   * The viewer sees a task run (nobody has points) and then end. What was asked while the task was running is
   * forgotten, so that a test counts the requests from the end of the task on.
   */
  function seeTaskEnd(taskId = 'task1'): void {
    poll(state('RUNNING', taskId));
    answer(nobodyYet(taskId));
    scores.getApiV2ScoreEvaluationByEvaluationIdProgressByTaskId.calls.reset();
    poll(state('ENDED', taskId));
  }

  it('plays the animation when it sees a task end', () => {
    seeTaskEnd();

    expect(scores.getApiV2ScoreEvaluationByEvaluationIdProgressByTaskId).toHaveBeenCalledOnceWith('eval1', 'task1', undefined);
    expect(component.available).toBeFalse();
    answer(progress());

    expect(component.available).toBeTrue();
    expect(component.showing).toBeTrue();
    expect(panel()).not.toBeNull();
    expect(panel().querySelector('.tw-title').textContent).toBe('kis-1');
    expect(Array.from(panel().querySelectorAll('.tw-name')).map((e) => e.textContent)).toEqual(['alpha1', 'beta1']);
  });

  it('gives the entries the colours and logos of their teams', () => {
    seeTaskEnd();
    answer(progress());

    const bars = Array.from(panel().querySelectorAll('.tw-bar')) as HTMLElement[];
    expect(bars.map((bar) => bar.style.backgroundColor)).toEqual(['rgb(255, 0, 0)', 'rgb(0, 0, 255)']);
    const logos = Array.from(panel().querySelectorAll('.tw-logo')) as HTMLImageElement[];
    expect(logos.map((logo) => logo.getAttribute('src'))).toEqual([
      'http://dres.test/api/v2/template/logo/team-a',
      'http://dres.test/api/v2/template/logo/team-b',
    ]);
  });

  it('plays by itself for a task whose verdicts were still missing when the viewer was opened, once they are there', () => {
    poll(state('ENDED'));
    answer(progress({ pending: 2 }));
    expect(component.available).toBeTrue();
    expect(panel()).toBeNull();

    poll(state('ENDED'));
    poll(state('ENDED'));
    expect(kinds()).toEqual(['whole', 'brief']);
    answer(brief(progress({ pending: 0 })));
    expect(kinds()).toEqual(['whole', 'brief', 'whole']);
    answer(progress({ pending: 0 }));
    expect(panel()).not.toBeNull();
    expect(panel().querySelector('.tw-note')).toBeNull();
  });

  it('does not announce a result a second time, should a verdict be missing again', () => {
    seeTaskEnd();
    answer(progress());
    component['view'].close(true);
    expect(panel()).toBeNull();

    /* Somebody replays it, and a verdict has been taken back in the meantime. */
    component.replay();
    answer(progress({ pending: 1 }));
    component['view'].close(true);
    for (let i = 0; i < 6; i++) {
      poll(state('ENDED'));
    }
    expect(asked()).toBe(2);
    expect(panel()).toBeNull();
  });

  it('does not play by itself for a task that had already ended when the viewer was opened, but can be asked to', () => {
    poll(state('ENDED'));
    answer(progress());

    expect(component.available).toBeTrue();
    expect(component.showing).toBeFalse();
    expect(panel()).toBeNull();
    /* ... and does not keep asking. */
    poll(state('ENDED'));
    poll(state('ENDED'));
    poll(state('ENDED'));
    expect(asked()).toBe(1);

    component.replay();
    expect(asked()).toBe(2);
    answer(progress());
    expect(panel()).not.toBeNull();
    expect(component.showing).toBeTrue();
  });

  it('does not play by itself for a task the administrator has gone back to', () => {
    poll(state('NO_TASK', null));
    poll(state('ENDED', 'task0'));
    answer(progress({ taskId: 'task0' }));
    expect(component.available).toBeTrue();
    expect(panel()).toBeNull();
  });

  it('waits for the verdicts of the task before it plays by itself', () => {
    seeTaskEnd();
    answer(progress({ pending: 2 }));
    expect(component.available).toBeTrue();
    expect(panel()).toBeNull();

    /* It asks again every two seconds, for the short form of the answer ... */
    poll(state('ENDED'));
    expect(asked()).toBe(1);
    poll(state('ENDED'));
    expect(asked()).toBe(2);
    expect(scores.getApiV2ScoreEvaluationByEvaluationIdProgressByTaskId.calls.mostRecent().args).toEqual(['eval1', 'task1', undefined, undefined, true]);
    answer(brief(progress({ pending: 1 })));
    expect(panel()).toBeNull();
    expect(component.available).toBeTrue();
    poll(state('ENDED'));
    poll(state('ENDED'));
    expect(kinds()).toEqual(['whole', 'brief', 'brief']);

    /* ... until the last verdict is there. Then it gets the whole answer and plays it. */
    answer(brief(progress({ pending: 0 })));
    expect(panel()).toBeNull();
    expect(kinds()).toEqual(['whole', 'brief', 'brief', 'whole']);
    answer(progress({ pending: 0 }));
    expect(panel()).not.toBeNull();
    expect(panel().querySelector('.tw-note')).toBeNull();
    expect(Array.from(panel().querySelectorAll('.tw-name')).map((e) => e.textContent)).toEqual(['alpha1', 'beta1']);

    /* Then it is done. */
    for (let i = 0; i < 6; i++) {
      poll(state('ENDED'));
    }
    expect(asked()).toBe(4);
  });

  it('asks with every second state while it waits, also when the states do not arrive exactly one second apart', () => {
    seeTaskEnd();
    answer(progress({ pending: 2 }));
    /* The states arrive a few milliseconds early or late, as they do in a browser. */
    const gaps = [1004, 993, 1008, 990, 1011, 996, 1002, 989];
    const sent: number[] = [];
    gaps.forEach((gap, i) => {
      poll(state('ENDED'), gap);
      if (requests.length > 0) {
        sent.push(i);
        answer(brief(progress({ pending: 2 })));
      }
    });
    expect(sent).toEqual([1, 3, 5, 7]);
    expect(kinds()).toEqual(['whole', 'brief', 'brief', 'brief', 'brief']);
  });

  it('does not ask with every state when the states arrive in quick succession', () => {
    seeTaskEnd();
    answer(progress({ pending: 2 }));
    for (let i = 0; i < 16; i++) {
      poll(state('ENDED'), 250);
      if (requests.length > 0) {
        answer(brief(progress({ pending: 2 })));
      }
    }
    /* Four seconds have passed: two requests while waiting. */
    expect(kinds()).toEqual(['whole', 'brief', 'brief']);
  });

  it('does not play a short answer, which says nothing about how the scores developed', () => {
    seeTaskEnd();
    answer(progress({ pending: 2 }));
    poll(state('ENDED'));
    poll(state('ENDED'));
    answer(brief(progress({ pending: 0 })));
    /* The whole answer is on its way; until it is there, nothing is on display. */
    expect(panel()).toBeNull();
    expect(component.showing).toBeFalse();
    /* A verdict has been taken back in the meantime: the whole answer says so, and the wait goes on. */
    answer(progress({ pending: 1 }));
    expect(panel()).toBeNull();
    poll(state('ENDED'));
    poll(state('ENDED'));
    expect(kinds()).toEqual(['whole', 'brief', 'whole', 'brief']);
  });

  it('does not ask again as long as an answer is outstanding', () => {
    seeTaskEnd();
    for (let i = 0; i < 6; i++) {
      poll(state('ENDED'));
    }
    expect(asked()).toBe(1);
  });

  it('keeps waiting when nobody has scored yet but verdicts are missing', () => {
    seeTaskEnd();
    answer(progress({ pending: 3, scored: 0, series: [] }));
    expect(component.available).toBeFalse();
    poll(state('ENDED'));
    poll(state('ENDED'));
    expect(asked()).toBe(2);
    answer(brief(progress({ pending: 1 })));
    expect(component.available).toBeTrue();
    expect(panel()).toBeNull();
    poll(state('ENDED'));
    poll(state('ENDED'));
    answer(brief(progress()));
    answer(progress());
    expect(panel()).not.toBeNull();
  });

  it('stops waiting when the last verdict is there and nobody has scored', () => {
    seeTaskEnd();
    answer(progress({ pending: 3, scored: 0, series: [] }));
    poll(state('ENDED'));
    poll(state('ENDED'));
    answer(brief(progress({ pending: 0, scored: 0, series: [] })));
    expect(component.available).toBeFalse();
    for (let i = 0; i < 6; i++) {
      poll(state('ENDED'));
    }
    expect(kinds()).toEqual(['whole', 'brief']);
    expect(panel()).toBeNull();
  });

  it('shows the result as not final when it is asked to play while verdicts are missing, and plays the final one afterwards', () => {
    seeTaskEnd();
    answer(progress({ pending: 2 }));

    component.replay();
    answer(progress({ pending: 2 }));
    expect(panel().querySelector('.tw-note').textContent).toBe('Not final: 2 submissions are waiting for a verdict');

    /* The last verdict arrives while the panel is on display: the panel is not interrupted. */
    poll(state('ENDED'));
    poll(state('ENDED'));
    answer(brief(progress({ pending: 0 })));
    expect(panel().querySelector('.tw-note')).not.toBeNull();
    expect(kinds()).toEqual(['whole', 'whole', 'brief']);

    /* Once it has gone, the final result is played. */
    (panel().querySelector('.tw-close') as HTMLButtonElement).click();
    component['view'].close(true);
    expect(component.showing).toBeFalse();
    poll(state('ENDED'));
    poll(state('ENDED'));
    answer(brief(progress({ pending: 0 })));
    answer(progress({ pending: 0 }));
    expect(panel()).not.toBeNull();
    expect(panel().querySelector('.tw-note')).toBeNull();
    expect(kinds()).toEqual(['whole', 'whole', 'brief', 'brief', 'whole']);
  });

  it('shows nothing if the evaluation is set not to show the animation', () => {
    seeTaskEnd();
    answer(progress({ enabled: false, series: [], scored: 0 }));

    expect(component.available).toBeFalse();
    expect(panel()).toBeNull();
    for (let i = 0; i < 6; i++) {
      poll(state('ENDED'));
    }
    expect(asked()).toBe(1);
  });

  it('shows nothing if nobody scored in the task', () => {
    seeTaskEnd();
    answer(progress({ scored: 0, series: [] }));

    expect(component.available).toBeFalse();
    expect(panel()).toBeNull();
    for (let i = 0; i < 6; i++) {
      poll(state('ENDED'));
    }
    expect(asked()).toBe(1);
  });

  it('withdraws the offer to replay when there is nothing to show anymore', () => {
    poll(state('ENDED'));
    answer(progress());
    expect(component.available).toBeTrue();
    /* The administrator has switched the animation off in the meantime. */
    component.replay();
    answer(progress({ enabled: false, series: [], scored: 0 }));
    expect(component.available).toBeFalse();
    expect(panel()).toBeNull();
  });

  it('takes the panel away at once when the next task is prepared', () => {
    seeTaskEnd();
    answer(progress());
    expect(panel()).not.toBeNull();

    poll(state('PREPARING', 'task2'));
    expect(panel()).toBeNull();
    expect(component.available).toBeFalse();
    expect(component.showing).toBeFalse();
    expect(asked()).toBe(1);
    /* Once the next task is running, the server is asked whether somebody has points in it. */
    poll(state('RUNNING', 'task2'));
    expect(kinds()).toEqual(['whole', 'brief']);
    expect(scores.getApiV2ScoreEvaluationByEvaluationIdProgressByTaskId.calls.mostRecent().args).toEqual(['eval1', 'task2', undefined, undefined, true]);
  });

  it('takes the panel away when the administrator moves on to a task that has not been run', () => {
    seeTaskEnd();
    answer(progress());
    poll(state('NO_TASK', null));
    expect(panel()).toBeNull();
    expect(component.available).toBeFalse();
    component.replay();
    expect(asked()).toBe(1);
  });

  it('ignores an answer that is about a task that is not the current one anymore', () => {
    seeTaskEnd();
    const late = requests[0];
    poll(state('RUNNING', 'task2'));
    /* The request was cancelled; even if its answer came, it would not be shown. */
    expect(late.observed).toBeFalse();
    late.next(progress());
    expect(panel()).toBeNull();
    expect(component.available).toBeFalse();
  });

  it('plays the animation of each task that ends', () => {
    seeTaskEnd();
    answer(progress());
    poll(state('PREPARING', 'task2'));
    poll(state('RUNNING', 'task2'));
    poll(state('ENDED', 'task2'));
    expect(scores.getApiV2ScoreEvaluationByEvaluationIdProgressByTaskId.calls.mostRecent().args).toEqual(['eval1', 'task2', undefined]);
    answer(progress({ taskId: 'task2', taskName: 'avs-2' }));
    expect(panel().querySelector('.tw-title').textContent).toBe('avs-2');
  });

  it('asks for the team scores while the viewer displays team scores', () => {
    ScoreScope.team = true;
    seeTaskEnd();
    expect(scores.getApiV2ScoreEvaluationByEvaluationIdProgressByTaskId).toHaveBeenCalledOnceWith('eval1', 'task1', 'team');
    expect(kinds()).toEqual(['whole']);
    answer(progress({ team: true, series: [{ teamId: 'team-a', name: 'alpha', rank: 1, score: 950, steps: [{ time: 30000, score: 950, correct: 1, wrong: 0 }] }], scored: 1 }));
    expect(panel().querySelector('.tw-subtitle').textContent).toBe('KIS-V · 1 team with points');

    /* Switched back to the users: a replay shows the users. */
    ScoreScope.team = false;
    component.replay();
    expect(scores.getApiV2ScoreEvaluationByEvaluationIdProgressByTaskId.calls.mostRecent().args).toEqual(['eval1', 'task1', undefined]);
  });

  describe('while the task is running', () => {
    /** Somebody has points in the running task. */
    const standings = (overrides: Partial<ApiScoreProgress> = {}) => progress({ running: true, duration: 45000, ...overrides });

    it('asks every other second whether somebody has points, with the short form of the answer, and shows nothing', () => {
      poll(state('RUNNING'));
      expect(scores.getApiV2ScoreEvaluationByEvaluationIdProgressByTaskId).toHaveBeenCalledOnceWith('eval1', 'task1', undefined, undefined, true);
      expect(component.running).toBeTrue();
      answer(nobodyYet());
      expect(component.available).toBeFalse();
      poll(state('RUNNING'));
      expect(asked()).toBe(1);
      poll(state('RUNNING'));
      expect(asked()).toBe(2);
      answer(nobodyYet());
      poll(state('RUNNING'));
      poll(state('RUNNING'));
      expect(kinds()).toEqual(['brief', 'brief', 'brief']);
      expect(component.available).toBeFalse();
      expect(panel()).toBeNull();
    });

    it('offers the animation as soon as somebody has points, does not start it by itself, and stops asking', () => {
      poll(state('RUNNING'));
      answer(nobodyYet());
      poll(state('RUNNING'));
      poll(state('RUNNING'));
      answer(brief(standings()));
      expect(component.available).toBeTrue();
      expect(component.running).toBeTrue();
      expect(component.showing).toBeFalse();
      expect(panel()).toBeNull();
      for (let i = 0; i < 10; i++) {
        poll(state('RUNNING'));
      }
      expect(kinds()).toEqual(['brief', 'brief']);
      expect(panel()).toBeNull();
    });

    it('plays how things have gone so far when it is asked to, and says that the task is still running', () => {
      poll(state('RUNNING'));
      answer(brief(standings()));
      component.replay();
      expect(kinds()).toEqual(['brief', 'whole']);
      expect(scores.getApiV2ScoreEvaluationByEvaluationIdProgressByTaskId.calls.mostRecent().args).toEqual(['eval1', 'task1', undefined]);
      answer(standings());

      expect(component.showing).toBeTrue();
      expect(panel()).not.toBeNull();
      expect(panel().classList.contains('tw-preliminary')).toBeTrue();
      expect(panel().querySelector('.tw-note').textContent).toBe('Not final: the task is still running');
      expect(Array.from(panel().querySelectorAll('.tw-name')).map((e) => e.textContent)).toEqual(['alpha1', 'beta1']);

      /* It can be played again and again; each time with what the server says then. */
      component.replay();
      answer(standings({ pending: 3 }));
      expect(panel().querySelector('.tw-note').textContent).toBe('Not final: the task is still running, and 3 submissions are waiting for a verdict');
      expect(kinds()).toEqual(['brief', 'whole', 'whole']);
      /* Playing it does not make the component ask by itself again. */
      for (let i = 0; i < 6; i++) {
        poll(state('RUNNING'));
      }
      expect(asked()).toBe(3);
    });

    it('does not take what the task has so far for its result: nothing is announced, and the end of the task is', () => {
      poll(state('RUNNING'));
      answer(brief(standings()));
      component.replay();
      answer(standings());
      expect(panel().querySelector('.tw-note')).not.toBeNull();

      /* The task ends while the panel is on display: the panel makes way, and the result is asked for. */
      poll(state('ENDED'));
      expect(component.running).toBeFalse();
      expect(panel()).toBeNull();
      expect(component.showing).toBeFalse();
      /* The offer stays while the answer is on its way. */
      expect(component.available).toBeTrue();
      expect(kinds()).toEqual(['brief', 'whole', 'whole']);
      answer(progress());
      expect(panel()).not.toBeNull();
      expect(panel().querySelector('.tw-note')).toBeNull();
      expect(panel().classList.contains('tw-preliminary')).toBeFalse();
    });

    it('waits for the verdicts after the end of a task in which somebody had points before', () => {
      poll(state('RUNNING'));
      answer(brief(standings({ pending: 2 })));
      expect(component.available).toBeTrue();
      poll(state('ENDED'));
      answer(progress({ pending: 2 }));
      expect(panel()).toBeNull();
      poll(state('ENDED'));
      poll(state('ENDED'));
      answer(brief(progress({ pending: 0 })));
      answer(progress({ pending: 0 }));
      expect(panel()).not.toBeNull();
      expect(panel().querySelector('.tw-note')).toBeNull();
      expect(kinds()).toEqual(['brief', 'whole', 'brief', 'whole']);
    });

    it('drops a request that is still open when the task ends', () => {
      poll(state('RUNNING'));
      const open = requests[0];
      poll(state('ENDED'));
      expect(open.observed).toBeFalse();
      expect(requests.length).toBe(1);
      expect(kinds()).toEqual(['brief', 'whole']);
      /* Its answer, should it still come, changes nothing. */
      open.next(brief(standings()));
      expect(component.available).toBeFalse();
      answer(progress());
      expect(panel()).not.toBeNull();
    });

    it('asks no more during the task once the server says that the animation is switched off; the end of the task is asked about', () => {
      poll(state('RUNNING'));
      answer(brief(standings({ enabled: false, scored: 0, series: [] })));
      expect(component.available).toBeFalse();
      for (let i = 0; i < 8; i++) {
        poll(state('RUNNING'));
      }
      expect(asked()).toBe(1);
      /* It may have been switched on again by the time the task ends. */
      poll(state('ENDED'));
      expect(kinds()).toEqual(['brief', 'whole']);
      answer(progress());
      expect(panel()).not.toBeNull();
    });

    it('asks no more during the task when the answer that the animation is switched off does not say that the task is running', () => {
      poll(state('RUNNING'));
      answer(progress({ enabled: false, scored: 0, series: [] }));
      for (let i = 0; i < 8; i++) {
        poll(state('RUNNING'));
      }
      expect(asked()).toBe(1);
      expect(component.available).toBeFalse();
    });

    it('withdraws the offer when the animation was switched off after it was made', () => {
      poll(state('RUNNING'));
      answer(brief(standings()));
      expect(component.available).toBeTrue();
      component.replay();
      answer(standings({ enabled: false, scored: 0, series: [] }));
      expect(component.available).toBeFalse();
      expect(panel()).toBeNull();
      for (let i = 0; i < 6; i++) {
        poll(state('RUNNING'));
      }
      expect(asked()).toBe(2);
    });

    it('asks again when nobody has points anymore (a verdict was taken back)', () => {
      poll(state('RUNNING'));
      answer(brief(standings()));
      component.replay();
      answer(standings({ scored: 0, series: [] }));
      expect(component.available).toBeFalse();
      expect(panel()).toBeNull();
      poll(state('RUNNING'), 2000);
      expect(kinds()).toEqual(['brief', 'whole', 'brief']);
      answer(brief(standings()));
      expect(component.available).toBeTrue();
    });

    it('asks for the team scores while the viewer displays team scores', () => {
      ScoreScope.team = true;
      poll(state('RUNNING'));
      expect(scores.getApiV2ScoreEvaluationByEvaluationIdProgressByTaskId.calls.mostRecent().args).toEqual(['eval1', 'task1', 'team', undefined, true]);
      answer(brief(standings({ team: true })));
      component.replay();
      expect(scores.getApiV2ScoreEvaluationByEvaluationIdProgressByTaskId.calls.mostRecent().args).toEqual(['eval1', 'task1', 'team']);
    });

    it('does not ask before the task is running, and starts anew with every task', () => {
      poll(state('NO_TASK', null));
      poll(state('PREPARING'));
      poll(state('PREPARING'));
      expect(asked()).toBe(0);
      expect(component.running).toBeFalse();
      poll(state('RUNNING'));
      answer(brief(standings()));
      expect(component.available).toBeTrue();

      poll(state('PREPARING', 'task2'));
      expect(component.available).toBeFalse();
      expect(component.running).toBeFalse();
      poll(state('RUNNING', 'task2'));
      expect(component.running).toBeTrue();
      expect(scores.getApiV2ScoreEvaluationByEvaluationIdProgressByTaskId.calls.mostRecent().args).toEqual(['eval1', 'task2', undefined, undefined, true]);
      answer(nobodyYet('task2'));
      expect(component.available).toBeFalse();
    });

    it('gives up asking during a task when the server cannot be reached, and asks again for the next task', () => {
      scores.getApiV2ScoreEvaluationByEvaluationIdProgressByTaskId.and.returnValue(throwError(() => new Error('offline')) as any);
      for (let i = 0; i < 40; i++) {
        poll(state('RUNNING'));
      }
      expect(asked()).toBe(TaskWinnersComponent.MAX_FAILURES);
      expect(component.available).toBeFalse();
      poll(state('PREPARING', 'task2'));
      poll(state('RUNNING', 'task2'));
      expect(asked()).toBe(TaskWinnersComponent.MAX_FAILURES + 1);
    });

    it('takes an answer that says the task has ended for what it is, should it come before the viewer has seen the end', () => {
      poll(state('RUNNING'));
      answer(brief(standings()));
      /* The task has ended on the server; the viewer learns it with the next state. */
      component.replay();
      answer(progress());
      expect(panel()).not.toBeNull();
      expect(panel().querySelector('.tw-note')).toBeNull();
    });
  });

  it('does nothing in an asynchronous evaluation', () => {
    info.next({ ...info.value, type: 'ASYNCHRONOUS' } as any);
    poll(state('RUNNING'));
    poll(state('RUNNING'));
    poll(state('RUNNING'));
    expect(asked()).toBe(0);
    poll(state('ENDED'));
    expect(asked()).toBe(0);
    expect(component.available).toBeFalse();
    component.replay();
    expect(asked()).toBe(0);
  });

  it('tries again when the server cannot be reached, and gives up after a few attempts', () => {
    scores.getApiV2ScoreEvaluationByEvaluationIdProgressByTaskId.and.returnValue(throwError(() => new Error('offline')) as any);
    poll(state('RUNNING'));
    scores.getApiV2ScoreEvaluationByEvaluationIdProgressByTaskId.calls.reset();
    poll(state('ENDED'));
    expect(asked()).toBe(1);
    for (let i = 0; i < 30; i++) {
      poll(state('ENDED'));
    }
    expect(asked()).toBe(TaskWinnersComponent.MAX_FAILURES);
    expect(component.available).toBeFalse();
    expect(panel()).toBeNull();
  });

  it('plays once the server can be reached again', () => {
    scores.getApiV2ScoreEvaluationByEvaluationIdProgressByTaskId.and.returnValue(throwError(() => new Error('offline')) as any);
    poll(state('RUNNING'));
    poll(state('ENDED'));
    scores.getApiV2ScoreEvaluationByEvaluationIdProgressByTaskId.and.callFake((() => {
      const request = new Subject<ApiScoreProgress>();
      requests.push(request);
      return request.asObservable();
    }) as any);
    poll(state('ENDED'));
    poll(state('ENDED'));
    answer(brief(progress()));
    answer(progress());
    expect(panel()).not.toBeNull();
  });

  it('takes the panel away and stops asking when the viewer is closed', () => {
    seeTaskEnd();
    answer(progress({ pending: 1 }));
    component.replay();
    answer(progress({ pending: 1 }));
    const element = fixture.nativeElement as HTMLElement;
    expect(element.querySelector('.tw-panel')).not.toBeNull();

    fixture.destroy();
    expect(element.querySelector('.tw-panel')).toBeNull();
    expect(states.observed).toBeFalse();
  });
});
