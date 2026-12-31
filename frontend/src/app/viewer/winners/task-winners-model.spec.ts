import {
  EASE_MS,
  EVENT_MS,
  LEAD_MS,
  MAX_SPAN_MS,
  TAIL_MS,
  WinnerData,
  WinnerEntry,
  WinnerTimeline,
  easeOut,
  entryStateAt,
  formatClock,
  isFinal,
  listOf,
  orderAt,
  pendingNote,
  points,
  raceLine,
  resultLine,
  scaleOf,
} from './task-winners-model';

function entry(id: string, rank: number, steps: [number, number, number, number][]): WinnerEntry {
  const list = steps.map(([time, score, correct, wrong]) => ({ time, score, correct, wrong }));
  return { id, name: id, rank, score: list.length > 0 ? list[list.length - 1].score : 0, steps: list };
}

function data(entries: WinnerEntry[], overrides: Partial<WinnerData> = {}): WinnerData {
  return { taskName: 'kis-1', taskGroup: 'KIS-V', team: false, duration: 300000, pending: 0, scored: entries.length, entries, ...overrides };
}

describe('the model of the winner animation', () => {
  describe('easeOut and points', () => {
    it('goes from 0 to 1, fast at first, and stays within these', () => {
      expect(easeOut(0)).toBe(0);
      expect(easeOut(1)).toBe(1);
      expect(easeOut(-3)).toBe(0);
      expect(easeOut(7)).toBe(1);
      expect(easeOut(0.5)).toBeCloseTo(0.875, 6);
      expect(easeOut(0.25)).toBeGreaterThan(0.25);
      const values = [0, 0.1, 0.2, 0.3, 0.5, 0.8, 1].map(easeOut);
      expect([...values].sort((a, b) => a - b)).toEqual(values);
    });

    it('rounds scores to whole points', () => {
      expect(points(990.4)).toBe(990);
      expect(points(990.5)).toBe(991);
      expect(points(0.49)).toBe(0);
      expect(points(NaN)).toBe(0);
      expect(points(undefined as any)).toBe(0);
    });
  });

  describe('WinnerTimeline', () => {
    it('shows the changes of all entries in the order of time, each time once', () => {
      const timeline = new WinnerTimeline(
        [entry('a', 1, [[30000, 950, 1, 0]]), entry('b', 2, [[10000, 0, 0, 1], [30000, 500, 1, 1], [20000, 0, 0, 2]])],
        300000
      );
      expect(timeline.events).toEqual([10000, 20000, 30000]);
      expect(timeline.moments.length).toBe(3);
    });

    it('starts the race shortly before the first change and ends it shortly after the last', () => {
      const timeline = new WinnerTimeline([entry('a', 1, [[1000, 1, 1, 0], [2000, 2, 2, 0], [3000, 3, 3, 0], [4000, 4, 4, 0]])], 300000);
      expect(timeline.moments[0]).toBe(LEAD_MS);
      expect(timeline.moments[3]).toBe(LEAD_MS + 3 * EVENT_MS);
      expect(timeline.length).toBe(LEAD_MS + 3 * EVENT_MS + TAIL_MS);
      /* Changes at even distances are shown at even distances. */
      expect(timeline.moments[1]).toBeCloseTo(LEAD_MS + EVENT_MS, 6);
      expect(timeline.moments[2]).toBeCloseTo(LEAD_MS + 2 * EVENT_MS, 6);
    });

    it('takes its time for every change, however little time of the task lies between them', () => {
      /* Two changes within a second, the third one much later. */
      const timeline = new WinnerTimeline([entry('a', 1, [[0, 1, 1, 0], [1000, 2, 2, 0], [10000, 3, 3, 0]])], 300000);
      const span = 2 * EVENT_MS;
      expect(timeline.moments[0]).toBe(LEAD_MS);
      expect(timeline.moments[1]).toBeCloseTo(LEAD_MS + span * (0.3 * 0.1 + 0.7 * 0.5), 6);
      expect(timeline.moments[2]).toBeCloseTo(LEAD_MS + span, 6);
      /* The close ones are shown closer together than the distant ones, but not at the same moment. */
      const gaps = [timeline.moments[1] - timeline.moments[0], timeline.moments[2] - timeline.moments[1]];
      expect(gaps[0]).toBeGreaterThan(250);
      expect(gaps[0]).toBeLessThan(gaps[1]);
    });

    it('does not let a race with many changes take longer than a few seconds', () => {
      const steps = Array.from({ length: 300 }, (_, i) => [i * 1000, i, i, 0] as [number, number, number, number]);
      const timeline = new WinnerTimeline([entry('a', 1, steps)], 600000);
      expect(timeline.length).toBe(LEAD_MS + MAX_SPAN_MS + TAIL_MS);
      expect(timeline.moments[299]).toBeCloseTo(LEAD_MS + MAX_SPAN_MS, 6);
      const moments = timeline.moments;
      expect(moments.every((m, i) => i === 0 || m > moments[i - 1])).toBeTrue();
    });

    it('is short for a single change', () => {
      const timeline = new WinnerTimeline([entry('a', 1, [[42000, 900, 1, 0]])], 300000);
      expect(timeline.moments).toEqual([LEAD_MS]);
      expect(timeline.length).toBe(LEAD_MS + TAIL_MS);
      expect(timeline.momentOf(42000)).toBe(LEAD_MS);
    });

    it('shows changes at the same time of the task at different moments only if they are different changes', () => {
      const timeline = new WinnerTimeline([entry('a', 1, [[5000, 1, 1, 0]]), entry('b', 2, [[5000, 1, 1, 0]])], 300000);
      expect(timeline.events).toEqual([5000]);
      expect(timeline.length).toBe(LEAD_MS + TAIL_MS);
    });

    it('has a clock that runs from the start of the task to its end and shows the time of a change when the change is shown', () => {
      const timeline = new WinnerTimeline([entry('a', 1, [[60000, 1, 1, 0], [90000, 2, 2, 0], [240000, 3, 3, 0]])], 300000);
      expect(timeline.timeAt(0)).toBe(0);
      expect(timeline.timeAt(-50)).toBe(0);
      expect(timeline.timeAt(timeline.length)).toBe(300000);
      expect(timeline.timeAt(timeline.length + 1000)).toBe(300000);
      for (const time of [60000, 90000, 240000]) {
        expect(timeline.timeAt(timeline.momentOf(time))).toBeCloseTo(time, 6);
      }
      /* Before the first change the clock hurries to it; it never runs backwards. */
      expect(timeline.timeAt(LEAD_MS / 2)).toBeCloseTo(30000, 6);
      const clock = Array.from({ length: 200 }, (_, i) => timeline.timeAt((i / 199) * timeline.length));
      expect(clock.every((t, i) => i === 0 || t >= clock[i - 1])).toBeTrue();
    });

    it('places a time between two changes between their moments', () => {
      const timeline = new WinnerTimeline([entry('a', 1, [[10000, 1, 1, 0], [20000, 2, 2, 0]])], 30000);
      expect(timeline.momentOf(15000)).toBeCloseTo((timeline.moments[0] + timeline.moments[1]) / 2, 6);
      expect(timeline.momentOf(5000)).toBeCloseTo(LEAD_MS / 2, 6);
      expect(timeline.momentOf(25000)).toBeCloseTo((timeline.moments[1] + timeline.length) / 2, 6);
      expect(timeline.momentOf(99000)).toBe(timeline.length);
    });

    it('shows a change at the very start of the task after the lead, not before', () => {
      const timeline = new WinnerTimeline([entry('a', 1, [[0, 5, 1, 0], [8000, 9, 2, 0]])], 10000);
      expect(timeline.momentOf(0)).toBe(LEAD_MS);
      expect(timeline.timeAt(LEAD_MS / 2)).toBe(0);
    });

    it('copes with a task that ran for less time than its last change says, and with no changes at all', () => {
      const late = new WinnerTimeline([entry('a', 1, [[5000, 1, 1, 0]])], 1000);
      expect(late.end).toBe(5000);
      expect(late.timeAt(late.length)).toBe(5000);

      const empty = new WinnerTimeline([], 60000);
      expect(empty.events).toEqual([]);
      expect(empty.length).toBe(LEAD_MS + TAIL_MS);
      expect(empty.timeAt(empty.length)).toBe(60000);
      expect(new WinnerTimeline([], NaN).end).toBe(0);
    });
  });

  describe('entryStateAt', () => {
    const a = entry('a', 1, [[10000, 0, 0, 1], [20000, 800, 1, 1], [30000, 600, 1, 1]]);
    const timeline = new WinnerTimeline([a], 60000);
    const [first, second, third] = timeline.moments;

    it('does not show an entry before its first submission', () => {
      const state = entryStateAt(a, timeline, first - 1);
      expect(state.entered).toBeFalse();
      expect(state.value).toBe(0);
      expect(state.score).toBe(0);
    });

    it('shows the entry with what it has from its first submission on', () => {
      const state = entryStateAt(a, timeline, first);
      expect(state.entered).toBeTrue();
      expect(state.score).toBe(0);
      expect(state.correct).toBe(0);
      expect(state.wrong).toBe(1);
      expect(state.value).toBe(0);
    });

    it('lets the bar grow to a new score within the easing time', () => {
      expect(entryStateAt(a, timeline, second).score).toBe(800);
      expect(entryStateAt(a, timeline, second).value).toBe(0);
      const half = entryStateAt(a, timeline, second + EASE_MS / 2);
      expect(half.value).toBeCloseTo(800 * 0.875, 6);
      /* The distance between the changes of this entry is the easing time: the bar has just arrived when the next comes. */
      expect(third - second).toBe(EASE_MS);
      expect(entryStateAt(a, timeline, third - 0.001).value).toBeCloseTo(800, 3);
      expect(entryStateAt(a, timeline, second + EASE_MS / 2).correct).toBe(1);
    });

    it('lets the bar shrink to a lower score', () => {
      expect(entryStateAt(a, timeline, third).score).toBe(600);
      expect(entryStateAt(a, timeline, third).value).toBeCloseTo(800, 6);
      expect(entryStateAt(a, timeline, third + EASE_MS / 2).value).toBeCloseTo(800 - 200 * 0.875, 6);
      expect(entryStateAt(a, timeline, third + EASE_MS).value).toBeCloseTo(600, 6);
    });

    it('carries on from where the bar is, when the next change comes before the bar has arrived', () => {
      /* 20 changes within the longest span: one every 316 ms, less than the easing time. */
      const steps = Array.from({ length: 20 }, (_, i) => [i * 1000, (i + 1) * 50, i + 1, 0] as [number, number, number, number]);
      const busy = entry('busy', 1, steps);
      const line = new WinnerTimeline([busy], 60000);
      expect(line.moments[1] - line.moments[0]).toBeLessThan(EASE_MS);
      let previous = -1;
      for (let moment = 0; moment <= line.length; moment += 5) {
        const value = entryStateAt(busy, line, moment).value;
        /* The bar only grows, without a jump: at most a few points within 5 ms. */
        expect(value).toBeGreaterThanOrEqual(previous);
        expect(value - Math.max(previous, 0)).toBeLessThan(8);
        previous = value;
      }
      expect(entryStateAt(busy, line, line.length).value).toBe(1000);
    });

    it('says since when the entry has had its score', () => {
      expect(entryStateAt(a, timeline, first).since).toBe(0);
      expect(entryStateAt(a, timeline, second + 10).since).toBe(second);
      expect(entryStateAt(a, timeline, third + 10).since).toBe(third);
      /* A change of the numbers of submissions alone does not count. */
      const b = entry('b', 1, [[10000, 500, 1, 0], [20000, 500, 1, 1], [30000, 500, 1, 2]]);
      const line = new WinnerTimeline([b], 60000);
      expect(entryStateAt(b, line, line.moments[2] + 10).since).toBe(line.moments[0]);
      expect(entryStateAt(b, line, line.length).since).toBe(line.moments[0]);
    });

    it('shows the final result at the end of the race', () => {
      const state = entryStateAt(a, timeline, timeline.length);
      expect(state).toEqual({ entered: true, value: 600, score: 600, correct: 1, wrong: 1, since: third });
      expect(entryStateAt(a, timeline, timeline.length + 5000)).toEqual(state);
    });

    it('shows an entry without any change with its score at the end', () => {
      const silent: WinnerEntry = { id: 's', name: 's', rank: 1, score: 77, steps: [] };
      const line = new WinnerTimeline([silent], 60000);
      expect(entryStateAt(silent, line, 100).entered).toBeFalse();
      expect(entryStateAt(silent, line, line.length)).toEqual({ entered: true, value: 77, score: 77, correct: 0, wrong: 0, since: 0 });
    });
  });

  describe('orderAt', () => {
    /* b scores first, a overtakes, c catches up with b at the end; c had a wrong submission before anybody scored. */
    const a = entry('a', 1, [[20000, 900, 1, 0]]);
    const b = entry('b', 2, [[10000, 700, 1, 0]]);
    const c = entry('c', 2, [[5000, 0, 0, 1], [30000, 700.2, 1, 1]]);
    const entries = [a, b, c];
    const timeline = new WinnerTimeline(entries, 60000);
    const [m5, m10, m20, m30] = timeline.moments;

    it('shows nobody before the first submission', () => {
      expect(orderAt(entries, timeline, 0)).toEqual([]);
      expect(orderAt(entries, timeline, m5 - 1)).toEqual([]);
    });

    it('shows the entries from their first submission on, the best at the top', () => {
      expect(orderAt(entries, timeline, m5)).toEqual([2]);
      expect(orderAt(entries, timeline, m10)).toEqual([1, 2]);
      expect(orderAt(entries, timeline, m20)).toEqual([0, 1, 2]);
    });

    it('puts the entry that has had its score for longer first among entries with the same points', () => {
      expect(points(c.score)).toBe(points(b.score));
      expect(orderAt(entries, timeline, m30)).toEqual([0, 1, 2]);
      /* The other way round: the one that reached the score first is listed second by the server. */
      const swapped = [a, c, b];
      expect(orderAt(swapped, timeline, m30)).toEqual([0, 2, 1]);
    });

    it('shows the entries in the order of the ranking at the end of the race', () => {
      const swapped = [a, c, b];
      expect(orderAt(swapped, timeline, timeline.length)).toEqual([0, 1, 2]);
      expect(orderAt(entries, timeline, timeline.length + 1)).toEqual([0, 1, 2]);
    });

    it('goes by the score an entry has, not by the length its bar has reached', () => {
      /* Right when a gets its score, its bar is still empty; it is at the top all the same. */
      expect(entryStateAt(a, timeline, m20).value).toBe(0);
      expect(orderAt(entries, timeline, m20)[0]).toBe(0);
    });
  });

  describe('texts and scale', () => {
    it('scales the bars by the largest score any entry has at any time', () => {
      expect(scaleOf([entry('a', 1, [[1, 400, 1, 0], [2, 950, 2, 0], [3, 600, 3, 0]]), entry('b', 2, [[1, 300, 1, 0]])])).toBe(950);
      expect(scaleOf([])).toBe(1);
      expect(scaleOf([entry('a', 1, [[1, 0.2, 1, 0]])])).toBe(1);
    });

    it('formats the clock in minutes and seconds', () => {
      expect(formatClock(0)).toBe('0:00');
      expect(formatClock(7999)).toBe('0:07');
      expect(formatClock(60000)).toBe('1:00');
      expect(formatClock(299999)).toBe('4:59');
      expect(formatClock(723000)).toBe('12:03');
      expect(formatClock(-5)).toBe('0:00');
      expect(formatClock(NaN)).toBe('0:00');
    });

    it('lists names like a sentence does', () => {
      expect(listOf([])).toBe('');
      expect(listOf(['a'])).toBe('a');
      expect(listOf(['a', 'b'])).toBe('a and b');
      expect(listOf(['a', 'b', 'c'])).toBe('a, b and c');
    });

    it('says who is shown while the race runs', () => {
      const three = [entry('a', 1, []), entry('b', 2, []), entry('c', 3, [])];
      expect(raceLine(data(three))).toBe('KIS-V · 3 users with points');
      expect(raceLine(data(three, { scored: 37 }))).toBe('KIS-V · the best 3 of 37 users with points');
      expect(raceLine(data(three, { scored: 37, team: true }))).toBe('KIS-V · the best 3 of 37 teams with points');
      expect(raceLine(data([three[0]], { team: true }))).toBe('KIS-V · 1 team with points');
      expect(raceLine(data([three[0]], { taskGroup: '' }))).toBe('1 user with points');
    });

    it('names the winner at the end', () => {
      const a = { ...entry('alpha1', 1, [[1, 990.6, 1, 0]]) };
      const b = { ...entry('beta1', 2, [[2, 800, 1, 0]]) };
      expect(resultLine(data([a, b]))).toBe('Winner: alpha1 · 991 points');
      expect(resultLine(data([{ ...a, score: 1 }, b]))).toBe('Winner: alpha1 · 1 point');
      expect(resultLine(data([]))).toBe('');
    });

    it('names all of them, if several share the first rank', () => {
      const first = ['alpha', 'beta', 'gamma'].map((name) => ({ ...entry(name, 1, [[1, 500, 1, 0]]) }));
      const fourth = entry('delta', 4, [[1, 400, 1, 0]]);
      expect(resultLine(data([first[0], first[1], fourth], { team: true }))).toBe('Winners: alpha and beta · 500 points');
      expect(resultLine(data([...first, fourth], { team: true }))).toBe('Winners: alpha, beta and gamma · 500 points');
    });

    it('does not call anybody a winner while submissions are waiting for a verdict', () => {
      const a = entry('alpha1', 1, [[1, 990, 1, 0]]);
      expect(resultLine(data([a], { pending: 3 }))).toBe('In the lead: alpha1 · 990 points');
      expect(pendingNote(data([a], { pending: 3 }))).toBe('Not final: 3 submissions are waiting for a verdict');
      expect(pendingNote(data([a], { pending: 1 }))).toBe('Not final: 1 submission is waiting for a verdict');
      expect(pendingNote(data([a]))).toBeNull();
    });

    it('does not call anybody a winner while the task is still running, and says why the result is not final', () => {
      const a = entry('alpha1', 1, [[1, 990, 1, 0]]);
      const b = entry('beta1', 1, [[2, 990, 1, 0]]);
      expect(resultLine(data([a], { running: true }))).toBe('In the lead: alpha1 · 990 points');
      expect(resultLine(data([a, b], { running: true }))).toBe('In the lead: alpha1 and beta1 · 990 points');
      expect(pendingNote(data([a], { running: true }))).toBe('Not final: the task is still running');
      expect(pendingNote(data([a], { running: true, pending: 1 }))).toBe('Not final: the task is still running, and 1 submission is waiting for a verdict');
      expect(pendingNote(data([a], { running: true, pending: 4 }))).toBe('Not final: the task is still running, and 4 submissions are waiting for a verdict');
      /* A task that has ended is as before. */
      expect(resultLine(data([a], { running: false }))).toBe('Winner: alpha1 · 990 points');
      expect(pendingNote(data([a], { running: false }))).toBeNull();
    });

    it('takes a result as final once the task has ended and every submission has a verdict', () => {
      const a = entry('alpha1', 1, [[1, 990, 1, 0]]);
      expect(isFinal(data([a]))).toBeTrue();
      expect(isFinal(data([a], { running: false }))).toBeTrue();
      expect(isFinal(data([a], { pending: 1 }))).toBeFalse();
      expect(isFinal(data([a], { running: true }))).toBeFalse();
      expect(isFinal(data([a], { running: true, pending: 2 }))).toBeFalse();
    });
  });
});
