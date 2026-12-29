import { clock, describeSubmission, JudgementReplay, outcomeClass, outcomeLabel, outcomeNote, OverviewTile, ReplayEvent, span } from './judgement-replay';

describe('JudgementReplay', () => {
  let sequence = 0;
  function event(timestamp: number, type: ReplayEvent['type'], answerSets: string[], more: Partial<ReplayEvent> = {}): ReplayEvent {
    return { sequence: ++sequence, timestamp, type, answerSets, ...more };
  }
  function queued(timestamp: number, id: string, user: string, start = 10000): ReplayEvent {
    return event(timestamp, 'QUEUED', [id], { task: 'avs-1', user, team: user, item: 'v_1', start, end: start + 10000 });
  }

  const HOLD = 5000;
  /** a and b are submitted; judge1 takes a and rates it correct, which rates b automatically; c arrives and is ignored. */
  const events: ReplayEvent[] = [
    queued(1000, 'a', 'alpha1'),
    queued(2000, 'b', 'beta1', 10500),
    event(3000, 'TAKEN', ['a'], { judge: 'judge1' }),
    queued(4000, 'c', 'alpha1', 60000),
    event(9000, 'VERDICT', ['a'], { judge: 'judge1', verdict: 'CORRECT' }),
    event(9000, 'AUTOMATIC', ['b'], { verdict: 'CORRECT' }),
    event(9000, 'IGNORED', ['c'], { verdict: 'UNDECIDABLE' }),
    queued(20000, 'd', 'gamma1'),
    event(21000, 'TAKEN', ['d'], { judge: 'judge2' }),
    event(81000, 'RETURNED', ['d']),
    event(90000, 'REVISED', ['a', 'b'], { judge: 'judge1', verdict: 'WRONG' }),
    event(95000, 'REMOVED', ['d']),
  ];
  const replay = new JudgementReplay(events);
  const ids = (time: number) => replay.stateAt(time, HOLD).tiles.map((t) => t.id);
  const tile = (time: number, id: string): OverviewTile => replay.stateAt(time, HOLD).tiles.find((t) => t.id === id);

  it('knows the time span of the history', () => {
    expect(replay.start).toBe(1000);
    expect(replay.end).toBe(95000);
    expect(replay.duration).toBe(94000);
    expect(new JudgementReplay([]).duration).toBe(0);
    expect(new JudgementReplay(null).stateAt(5, HOLD).tiles).toEqual([]);
  });

  it('shows the submissions in the order of their arrival', () => {
    expect(ids(500)).toEqual([]);
    expect(ids(1000)).toEqual(['a']);
    expect(ids(4500)).toEqual(['a', 'b', 'c']);
    expect(tile(4500, 'b')).toEqual(jasmine.objectContaining({ user: 'beta1', team: 'beta1', task: 'avs-1', item: 'v_1', start: 10500, end: 20500, waiting: 2500 }));
  });

  it('shows who is looking at a submission and for how long', () => {
    expect(tile(2500, 'a').judge).toBeFalsy();
    expect(tile(5000, 'a')).toEqual(jasmine.objectContaining({ judge: 'judge1', judgeFor: 2000, waiting: 4000 }));
    expect(tile(5000, 'b').judge).toBeFalsy();
    expect(tile(50000, 'd')).toEqual(jasmine.objectContaining({ judge: 'judge2', judgeFor: 29000 }));
    expect(tile(82000, 'd').judge).toBeFalsy(); /* Back in the queue. */
    expect(tile(82000, 'd').judgeFor).toBeNull();
  });

  it('shows the verdict for a while and then takes the submission off', () => {
    const a = tile(10000, 'a');
    expect(a).toEqual(jasmine.objectContaining({ verdict: 'CORRECT', how: 'VERDICT', by: 'judge1', resolvedFor: 1000, waiting: 8000 }));
    expect(a.judge).toBeFalsy();
    expect(tile(10000, 'b')).toEqual(jasmine.objectContaining({ verdict: 'CORRECT', how: 'AUTOMATIC', resolvedFor: 1000 }));
    expect(tile(10000, 'c')).toEqual(jasmine.objectContaining({ verdict: 'UNDECIDABLE', how: 'IGNORED' }));
    expect(ids(14000)).toEqual(['a', 'b', 'c']);
    expect(ids(14001)).toEqual([]);
    expect(replay.stateAt(30000, 50000).tiles.map((t) => t.id)).toEqual(['a', 'b', 'c', 'd']); /* A longer hold, as with a faster replay. */
  });

  it('brings a submission back when its verdict is changed', () => {
    expect(ids(89000)).toEqual(['d']);
    expect(ids(91000)).toEqual(['a', 'b', 'd']); /* At their old places. */
    expect(tile(91000, 'a')).toEqual(jasmine.objectContaining({ verdict: 'WRONG', how: 'REVISED', by: 'judge1' }));
  });

  it('takes a submission off that has left judgement in another way', () => {
    expect(ids(94999)).toContain('d');
    expect(ids(95000)).not.toContain('d');
  });

  it('counts submissions and verdicts by judges', () => {
    expect(replay.stateAt(8000, HOLD)).toEqual(jasmine.objectContaining({ submissions: 3, verdicts: 0 }));
    expect(replay.stateAt(9000, HOLD)).toEqual(jasmine.objectContaining({ submissions: 3, verdicts: 1 }));
    expect(replay.stateAt(95000, HOLD)).toEqual(jasmine.objectContaining({ submissions: 4, verdicts: 2 }));
  });

  it('keeps the place of a submission that is queued again', () => {
    const again = new JudgementReplay([queued(1000, 'a', 'alpha1'), queued(2000, 'b', 'beta1'), event(3000, 'TAKEN', ['a'], { judge: 'judge1' }), queued(50000, 'a', 'alpha1')]);
    const state = again.stateAt(60000, HOLD);
    expect(state.tiles.map((t) => t.id)).toEqual(['a', 'b']);
    expect(state.submissions).toBe(2);
    expect(state.tiles[0].judge).toBeFalsy(); /* After a restart of the server nobody is looking at it. */
    expect(state.tiles[0].waiting).toBe(59000);
  });

  it('puts events in order and finds the next one', () => {
    const shuffled = new JudgementReplay([events[4], events[0], events[2], events[1]]);
    expect(shuffled.events.map((e) => e.type)).toEqual(['QUEUED', 'QUEUED', 'TAKEN', 'VERDICT']);
    expect(replay.nextAfter(0)).toBe(1000);
    expect(replay.nextAfter(9000)).toBe(20000);
    expect(replay.nextAfter(95000)).toBeNull();
  });

  it('describes outcomes and submissions', () => {
    const base: OverviewTile = { id: 'x', user: 'u', team: 't', task: 'avs-1', item: 'v_1', start: 12000, end: 21500, waiting: 0 };
    expect(outcomeClass(base)).toBeNull();
    expect(outcomeLabel(base)).toBe('');
    expect(outcomeClass({ ...base, verdict: 'CORRECT', how: 'VERDICT', by: 'judge1' })).toBe('correct');
    expect(outcomeNote({ ...base, verdict: 'CORRECT', how: 'VERDICT', by: 'judge1' })).toBe('judge1');
    expect(outcomeLabel({ ...base, verdict: 'WRONG', how: 'AUTOMATIC' })).toBe('Wrong');
    expect(outcomeNote({ ...base, verdict: 'WRONG', how: 'AUTOMATIC' })).toBe('automatic');
    expect(outcomeLabel({ ...base, verdict: 'UNDECIDABLE', how: 'VERDICT' })).toBe('Undecided');
    expect(outcomeLabel({ ...base, verdict: 'UNDECIDABLE', how: 'IGNORED' })).toBe('Ignored');
    expect(outcomeNote({ ...base, verdict: 'WRONG', how: 'REVISED', by: 'judge2' })).toBe('changed by judge2');
    expect(describeSubmission(base)).toBe('v_1 0:12 – 0:21.5');
    expect(describeSubmission({ ...base, start: null, end: null })).toBe('v_1');
    expect(describeSubmission({ ...base, item: null, text: 'a red car' })).toBe('"a red car"');
    expect(clock(125000)).toBe('2:05');
    expect(span(8000)).toBe('8 s');
    expect(span(125000)).toBe('2:05 min');
    expect(span(3725000)).toBe('1:02:05 h');
    expect(span(null)).toBe('0 s');
  });
});
