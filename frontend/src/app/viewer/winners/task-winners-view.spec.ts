import { EASE_MS, LEAD_MS, TAIL_MS, WinnerData, WinnerEntry, WinnerTimeline } from './task-winners-model';
import { HOLD_MS, INTRO_MS, OUTRO_MS, TaskWinnersView, WinnersClock } from './task-winners-view';

/** A clock that only moves when the test says so. */
class FakeClock implements WinnersClock {
  time = 1000;
  reduced = false;
  private callbacks = new Map<number, () => void>();
  private next = 1;

  now(): number {
    return this.time;
  }
  requestFrame(callback: () => void): number {
    const handle = this.next++;
    this.callbacks.set(handle, callback);
    return handle;
  }
  cancelFrame(handle: number): void {
    this.callbacks.delete(handle);
  }
  reducedMotion(): boolean {
    return this.reduced;
  }
  /** The number of frames that have been asked for and not been drawn yet. */
  get waiting(): number {
    return this.callbacks.size;
  }
  /** Lets the given time pass, with a frame every 10 ms. */
  advance(milliseconds: number): void {
    const end = this.time + milliseconds;
    while (this.time < end) {
      this.time = Math.min(end, this.time + 10);
      const due = [...this.callbacks.values()];
      this.callbacks.clear();
      due.forEach((callback) => callback());
    }
  }
}

function entry(name: string, rank: number, steps: [number, number, number, number][], extra: Partial<WinnerEntry> = {}): WinnerEntry {
  const list = steps.map(([time, score, correct, wrong]) => ({ time, score, correct, wrong }));
  return { id: `id-${name}`, name, rank, score: list[list.length - 1].score, steps: list, ...extra };
}

/** b scores first, a overtakes it; c has a wrong submission first and ends up with the points of b. */
function race(overrides: Partial<WinnerData> = {}): WinnerData {
  return {
    taskName: 'kis-7',
    taskGroup: 'KIS-V',
    team: false,
    duration: 300000,
    pending: 0,
    scored: 3,
    entries: [
      entry('alpha1', 1, [[60000, 900, 1, 0]], { color: '#ff0000', logoUrl: 'data:image/gif;base64,R0lGODlhAQABAAAAACw=' }),
      entry('beta1', 2, [[30000, 700, 1, 0]], { color: 'rgb(0, 0, 255)' }),
      entry('gamma1', 2, [[15000, 0, 0, 1], [90000, 700, 1, 1]]),
    ],
    ...overrides,
  };
}

describe('TaskWinnersView', () => {
  let host: HTMLElement;
  let clock: FakeClock;
  let view: TaskWinnersView;
  let timeline: WinnerTimeline;

  const panel = () => host.querySelector('.tw-panel') as HTMLElement;
  const rows = () => Array.from(host.querySelectorAll('.tw-row')) as HTMLElement[];
  const text = (selector: string, within: Element = host) => within.querySelector(selector)?.textContent;
  const entered = () => rows().filter((row) => row.classList.contains('tw-entered')).map((row) => text('.tw-name', row));
  const position = (row: HTMLElement) => Number(row.style.getPropertyValue('--tw-position'));
  /** The names of the entries that are shown, from the top. */
  const shown = () =>
    rows()
      .filter((row) => row.classList.contains('tw-entered'))
      .sort((a, b) => position(a) - position(b))
      .map((row) => text('.tw-name', row));
  const width = (row: HTMLElement) => parseFloat((row.querySelector('.tw-bar') as HTMLElement).style.width);
  /** Moves the clock to the given moment of the race (see the model). */
  const toMoment = (moment: number) => clock.advance(1000 + INTRO_MS + moment - clock.time);

  beforeEach(() => {
    host = document.createElement('div');
    document.body.appendChild(host);
    clock = new FakeClock();
    view = new TaskWinnersView(host, clock);
    timeline = new WinnerTimeline(race().entries, 300000);
  });

  afterEach(() => {
    view.destroy();
    host.remove();
  });

  it('shows a panel with the task and one row per entry, none of which has come in yet', () => {
    view.play(race());

    expect(view.showing).toBeTrue();
    expect(host.querySelectorAll('.tw-panel').length).toBe(1);
    expect(panel().getAttribute('aria-label')).toBe('Result of task kis-7');
    expect(text('.tw-title')).toBe('kis-7');
    expect(text('.tw-subtitle')).toBe('KIS-V · 3 users with points');
    expect(text('.tw-clock')).toBe('0:00 / 5:00');
    expect(rows().map((row) => text('.tw-name', row))).toEqual(['alpha1', 'beta1', 'gamma1']);
    expect(panel().style.getPropertyValue('--tw-rows')).toBe('3');
    expect(entered()).toEqual([]);
    expect(host.querySelector('.tw-note')).toBeNull();
    expect(panel().classList.contains('tw-final')).toBeFalse();
    expect(panel().classList.contains('tw-out')).toBeFalse();
    expect(host.querySelector('svg.tw-trophy')).not.toBeNull();
  });

  it('gives every bar the colour of its entry and shows its logo, if it has one', () => {
    view.play(race());
    const bars = rows().map((row) => (row.querySelector('.tw-bar') as HTMLElement).style.backgroundColor);
    expect(bars).toEqual(['rgb(255, 0, 0)', 'rgb(0, 0, 255)', '']);
    const logos = rows().map((row) => row.querySelector('.tw-logo') as HTMLImageElement);
    expect(logos[0].getAttribute('src')).toContain('data:image/gif');
    expect(logos[0].style.visibility).toBe('');
    expect(logos[1].style.visibility).toBe('hidden');
  });

  it('does not start the race before the panel has come in', () => {
    view.play(race());
    clock.advance(INTRO_MS - 10);
    expect(text('.tw-clock')).toBe('0:00 / 5:00');
    expect(entered()).toEqual([]);
  });

  it('lets an entry come in with its first submission, at the bottom of those that are shown', () => {
    view.play(race());
    toMoment(timeline.momentOf(15000) - 20);
    expect(entered()).toEqual([]);

    toMoment(timeline.momentOf(15000) + 5);
    expect(shown()).toEqual(['gamma1']);
    const gamma = rows()[2];
    expect(text('.tw-rank', gamma)).toBe('1');
    expect(text('.tw-score', gamma)).toBe('0');
    expect(text('.tw-correct', gamma)).toBe('0');
    expect(text('.tw-wrong', gamma)).toBe('1');
    expect(width(gamma)).toBe(0);
    /* Those that have not come in yet wait below it. */
    expect(position(rows()[0])).toBe(1);
    expect(position(rows()[1])).toBe(1);
    expect(text('.tw-rank', rows()[0])).toBe('');
  });

  it('lets the bar and the number of an entry grow to its score', () => {
    view.play(race());
    const beta = rows()[1];
    toMoment(timeline.momentOf(30000) + EASE_MS / 2);
    expect(width(beta)).toBeGreaterThan(40);
    expect(width(beta)).toBeLessThan(77);
    expect(Number(text('.tw-score', beta))).toBeGreaterThan(400);
    expect(Number(text('.tw-score', beta))).toBeLessThan(700);

    toMoment(timeline.momentOf(30000) + EASE_MS + 10);
    /* 700 of the 900 points that are the longest bar of the race. */
    expect(width(beta)).toBeCloseTo(77.78, 1);
    expect(text('.tw-score', beta)).toBe('700');
    expect(text('.tw-correct', beta)).toBe('1');
    expect(text('.tw-wrong', beta)).toBe('0');
  });

  it('moves an entry up when it overtakes another one, and numbers the entries from the top', () => {
    view.play(race());
    toMoment(timeline.momentOf(30000) + 5);
    expect(shown()).toEqual(['beta1', 'gamma1']);
    expect(rows().map((row) => text('.tw-rank', row))).toEqual(['', '1', '2']);

    toMoment(timeline.momentOf(60000) + 5);
    expect(shown()).toEqual(['alpha1', 'beta1', 'gamma1']);
    expect(rows().map((row) => text('.tw-rank', row))).toEqual(['1', '2', '3']);
    expect(rows().map((row) => row.querySelector('.tw-rank').getAttribute('data-rank'))).toEqual(['1', '2', '3']);
  });

  it('shows the time of the task and how far the task has got', () => {
    view.play(race());
    toMoment(timeline.momentOf(60000));
    expect(text('.tw-clock')).toBe('1:00 / 5:00');
    expect(parseFloat((host.querySelector('.tw-timeline-fill') as HTMLElement).style.width)).toBeCloseTo(20, 0);
  });

  it('ends with the result: the ranking of the task, the winner marked and named', () => {
    view.play(race());
    toMoment(timeline.length - 20);
    expect(panel().classList.contains('tw-final')).toBeFalse();
    expect(host.querySelectorAll('.tw-first').length).toBe(0);

    toMoment(timeline.length + 5);
    expect(panel().classList.contains('tw-final')).toBeTrue();
    expect(text('.tw-subtitle')).toBe('Winner: alpha1 · 900 points');
    expect(text('.tw-clock')).toBe('5:00 / 5:00');
    expect((host.querySelector('.tw-timeline-fill') as HTMLElement).style.width).toBe('100%');
    expect(shown()).toEqual(['alpha1', 'beta1', 'gamma1']);
    /* beta1 and gamma1 have the same points: they share the rank. */
    expect(rows().map((row) => text('.tw-rank', row))).toEqual(['1', '2', '2']);
    expect(rows().map((row) => row.classList.contains('tw-first'))).toEqual([true, false, false]);
    expect(rows().map((row) => text('.tw-score', row))).toEqual(['900', '700', '700']);
    expect(rows().map((row) => width(row))).toEqual([100, 77.78, 77.78]);
    expect(rows().map((row) => `${text('.tw-correct', row)}/${text('.tw-wrong', row)}`)).toEqual(['1/0', '1/0', '1/1']);
  });

  it('marks everybody who shares the first rank', () => {
    const tie = race();
    tie.entries = [entry('alpha1', 1, [[60000, 700, 1, 0]]), entry('beta1', 1, [[70000, 700, 1, 0]]), entry('gamma1', 3, [[80000, 100, 1, 0]])];
    view.play(tie);
    clock.advance(INTRO_MS + new WinnerTimeline(tie.entries, tie.duration).length + 5);
    expect(text('.tw-subtitle')).toBe('Winners: alpha1 and beta1 · 700 points');
    expect(rows().map((row) => row.classList.contains('tw-first'))).toEqual([true, true, false]);
  });

  it('keeps the result on display for a few seconds, leaves, and says so when it has gone', () => {
    const closed = jasmine.createSpy('onClose');
    view.play(race(), closed);
    toMoment(timeline.length + HOLD_MS - 20);
    expect(panel().classList.contains('tw-out')).toBeFalse();

    toMoment(timeline.length + HOLD_MS + 10);
    expect(panel().classList.contains('tw-out')).toBeTrue();
    expect(view.showing).toBeTrue();
    expect(closed).not.toHaveBeenCalled();

    toMoment(timeline.length + HOLD_MS + OUTRO_MS + 10);
    expect(panel()).toBeNull();
    expect(view.showing).toBeFalse();
    expect(closed).toHaveBeenCalledTimes(1);
    expect(clock.waiting).toBe(0);
  });

  it('takes as long as its parts: coming in, the race, the result, leaving', () => {
    view.play(race());
    const total = INTRO_MS + LEAD_MS + 3 * 450 + TAIL_MS + HOLD_MS + OUTRO_MS;
    clock.advance(total - 30);
    expect(panel()).not.toBeNull();
    clock.advance(40);
    expect(panel()).toBeNull();
    /* Four changes: a little more than eight seconds in all. */
    expect(total).toBe(8500);
  });

  it('leaves at once when it is closed, and is removed at once when it has to be', () => {
    const closed = jasmine.createSpy('onClose');
    view.play(race(), closed);
    clock.advance(INTRO_MS + 700);
    view.close();
    expect(panel().classList.contains('tw-out')).toBeTrue();
    expect(closed).not.toHaveBeenCalled();
    clock.advance(OUTRO_MS + 10);
    expect(panel()).toBeNull();
    expect(closed).toHaveBeenCalledTimes(1);

    view.play(race(), closed);
    clock.advance(500);
    view.close(true);
    expect(panel()).toBeNull();
    expect(closed).toHaveBeenCalledTimes(2);
    expect(clock.waiting).toBe(0);
    /* Closing what is not there does nothing. */
    view.close();
    view.close(true);
    expect(closed).toHaveBeenCalledTimes(2);
  });

  it('does not stay longer because it is closed again while it is leaving', () => {
    view.play(race());
    clock.advance(INTRO_MS + 700);
    view.close();
    clock.advance(OUTRO_MS - 50);
    view.close();
    clock.advance(60);
    expect(panel()).toBeNull();
  });

  it('is closed with its button', () => {
    view.play(race());
    clock.advance(INTRO_MS + 300);
    const button = host.querySelector('button.tw-close') as HTMLButtonElement;
    expect(button.getAttribute('aria-label')).toBe('Close');
    button.click();
    expect(panel().classList.contains('tw-out')).toBeTrue();
    clock.advance(OUTRO_MS + 10);
    expect(panel()).toBeNull();
  });

  it('starts again from the beginning when it is played while it is on display', () => {
    const first = jasmine.createSpy('first');
    const second = jasmine.createSpy('second');
    view.play(race(), first);
    toMoment(timeline.length + 100);
    expect(panel().classList.contains('tw-final')).toBeTrue();

    view.play(race({ taskName: 'kis-8' }), second);
    expect(first).toHaveBeenCalledTimes(1);
    expect(second).not.toHaveBeenCalled();
    expect(host.querySelectorAll('.tw-panel').length).toBe(1);
    expect(text('.tw-title')).toBe('kis-8');
    expect(panel().classList.contains('tw-final')).toBeFalse();
    expect(entered()).toEqual([]);
    expect(clock.waiting).toBe(1);
  });

  it('shows nothing without entries', () => {
    const closed = jasmine.createSpy('onClose');
    view.play(race({ entries: [] }), closed);
    expect(panel()).toBeNull();
    expect(view.showing).toBeFalse();
    expect(closed).toHaveBeenCalledTimes(1);
    view.play(null, closed);
    expect(closed).toHaveBeenCalledTimes(2);
    expect(clock.waiting).toBe(0);
  });

  it('says that the result is not final while submissions wait for a verdict, and names no winner', () => {
    view.play(race({ pending: 4 }));
    expect(text('.tw-note')).toBe('Not final: 4 submissions are waiting for a verdict');
    expect(panel().classList.contains('tw-preliminary')).toBeTrue();
    toMoment(timeline.length + 5);
    expect(text('.tw-subtitle')).toBe('In the lead: alpha1 · 900 points');
    expect(rows()[0].classList.contains('tw-first')).toBeTrue();
  });

  it('says that the task is still running when it shows where things stand during the task, and names no winner', () => {
    view.play(race({ running: true, duration: 100000 }));
    expect(text('.tw-note')).toBe('Not final: the task is still running');
    expect(panel().classList.contains('tw-preliminary')).toBeTrue();
    expect(panel().getAttribute('aria-label')).toBe('Current standings of task kis-7');
    /* The race is the same as at the end of a task: it runs to the time the task has been running for. */
    const soFar = new WinnerTimeline(race().entries, 100000);
    clock.advance(INTRO_MS + soFar.length + 5);
    expect(panel().classList.contains('tw-final')).toBeTrue();
    expect(text('.tw-subtitle')).toBe('In the lead: alpha1 · 900 points');
    expect(text('.tw-clock')).toBe('1:40 / 1:40');
    expect(rows().map((row) => text('.tw-rank', row))).toEqual(['1', '2', '2']);
    expect(rows()[0].classList.contains('tw-first')).toBeTrue();

    /* With verdicts missing as well, the note says both. */
    view.play(race({ running: true, pending: 2 }));
    expect(text('.tw-note')).toBe('Not final: the task is still running, and 2 submissions are waiting for a verdict');

    /* The result of a task that has ended is not marked like this. */
    view.play(race());
    expect(host.querySelector('.tw-note')).toBeNull();
    expect(panel().classList.contains('tw-preliminary')).toBeFalse();
    expect(panel().getAttribute('aria-label')).toBe('Result of task kis-7');
  });

  it('shows the result without the race to whoever prefers reduced motion', () => {
    clock.reduced = true;
    const closed = jasmine.createSpy('onClose');
    view.play(race(), closed);
    expect(panel().classList.contains('tw-final')).toBeTrue();
    expect(shown()).toEqual(['alpha1', 'beta1', 'gamma1']);
    expect(rows().map((row) => text('.tw-score', row))).toEqual(['900', '700', '700']);
    clock.advance(HOLD_MS - 20);
    expect(panel()).not.toBeNull();
    clock.advance(OUTRO_MS + 40);
    expect(panel()).toBeNull();
    expect(closed).toHaveBeenCalledTimes(1);
  });

  it('names the teams when the entries are teams, and how many more have points', () => {
    view.play(race({ team: true, scored: 12 }));
    expect(text('.tw-subtitle')).toBe('KIS-V · the best 3 of 12 teams with points');
  });

  it('shows a name as it is, whatever it contains', () => {
    const odd = race();
    odd.entries[0].name = '<img src=x onerror=alert(1)>';
    odd.taskName = '<b>task</b>';
    view.play(odd);
    expect(text('.tw-name', rows()[0])).toBe('<img src=x onerror=alert(1)>');
    expect(text('.tw-title')).toBe('<b>task</b>');
    expect(host.querySelector('.tw-name img')).toBeNull();
    expect(host.querySelector('.tw-title b')).toBeNull();
  });

  it('removes the panel and stops when it is destroyed', () => {
    const closed = jasmine.createSpy('onClose');
    view.play(race(), closed);
    clock.advance(300);
    view.destroy();
    expect(panel()).toBeNull();
    expect(clock.waiting).toBe(0);
    expect(closed).toHaveBeenCalledTimes(1);
  });
});
