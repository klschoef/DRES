import { attemptsOf, canView, describeAnswer, describeAnswers, describeTarget, formatPosition, resultLabel, resultOf, SubmissionLogEntry } from './submission-log';

describe('the submission log', () => {
  const entry = (overrides: Partial<SubmissionLogEntry> = {}): SubmissionLogEntry => ({ id: 1, timestamp: 1000, outcome: 'ACCEPTED', address: '192.0.2.10', ...overrides });

  it('displays an attempt as rejected, or with the verdict the submission got on arrival', () => {
    expect(resultOf(entry({ verdict: 'CORRECT' }))).toBe('CORRECT');
    expect(resultLabel(entry({ verdict: 'CORRECT' }))).toBe('Correct');
    expect(resultLabel(entry({ verdict: 'WRONG' }))).toBe('Wrong');
    expect(resultLabel(entry({ verdict: 'INDETERMINATE' }))).toBe('Awaiting verdict');
    expect(resultLabel(entry({ verdict: 'UNDECIDABLE' }))).toBe('Undecidable');
    expect(resultOf(entry({ outcome: 'REJECTED', code: 412 }))).toBe('REJECTED');
    expect(resultLabel(entry({ outcome: 'REJECTED', code: 412 }))).toBe('Rejected');
    /* The verdict it has by now does not change what it arrived with. */
    expect(resultLabel(entry({ verdict: 'INDETERMINATE', verdictNow: 'CORRECT' }))).toBe('Awaiting verdict');
    /* An entry without a verdict (which the server does not send) is not displayed as anything it is not. */
    expect(resultOf(entry())).toBe('INDETERMINATE');
  });

  it('offers to show what was submitted where there is something to show: an item or a text that is not withheld', () => {
    expect(canView(entry({ answers: [{ item: 'v_00123', start: 1000, end: 2000 }] }))).toBeTrue();
    expect(canView(entry({ answers: [{ item: 'image_7' }] }))).toBeTrue();
    expect(canView(entry({ answers: [{ text: 'a red car' }] }))).toBeTrue();
    /* Also for an attempt that was rejected: the server looks the item up when asked. */
    expect(canView(entry({ outcome: 'REJECTED', code: 412, answers: [{ item: 'v_00123' }] }))).toBeTrue();
    expect(canView(entry({ answers: [{}, { text: 'second' }] }))).toBeTrue();
    expect(canView(entry())).toBeFalse();
    expect(canView(entry({ answers: [] }))).toBeFalse();
    expect(canView(entry({ answers: [{ text: '   ' }] }))).toBeFalse();
    expect(canView(entry({ answers: [{ start: 1, end: 2 }] }))).toBeFalse();
    /* Withheld while a task with hidden results runs. */
    expect(canView(entry({ hidden: true, answers: [{ item: 'v_00123' }] }))).toBeFalse();
    expect(canView(null)).toBeFalse();
  });

  it('writes positions in a video as minutes, seconds and milliseconds', () => {
    expect(formatPosition(0)).toBe('0:00.000');
    expect(formatPosition(10000)).toBe('0:10.000');
    expect(formatPosition(83456)).toBe('1:23.456');
    expect(formatPosition(600007)).toBe('10:00.007');
    expect(formatPosition(3723045)).toBe('1:02:03.045');
    expect(formatPosition(-5)).toBe('0:00.000');
    expect(formatPosition(NaN)).toBe('0:00.000');
  });

  it('describes an answer by its item and segment, or by its text', () => {
    expect(describeAnswer({ item: 'video_00017', start: 10000, end: 12000 })).toBe('video_00017 · 0:10.000 – 0:12.000');
    expect(describeAnswer({ item: 'video_00017', collection: 'V3C1', start: 10000, end: 10000 })).toBe('V3C1 / video_00017 · 0:10.000');
    expect(describeAnswer({ item: 'image_42' })).toBe('image_42');
    expect(describeAnswer({ item: 'video_1', start: 5000 })).toBe('video_1 · 0:05.000');
    expect(describeAnswer({ text: 'A red bicycle' })).toBe('“A red bicycle”');
    expect(describeAnswer({ item: 'video_1', text: 'with a note' })).toBe('video_1 · “with a note”');
    expect(describeAnswer({})).toBe('');
  });

  it('lists the answers of an entry and says how many were left out', () => {
    expect(describeAnswers(entry())).toEqual([]);
    expect(describeAnswers(entry({ answers: [{ item: 'a' }, {}, { text: 'b' }] }))).toEqual(['a', '“b”']);
    expect(describeAnswers(entry({ answers: [{ item: 'a' }], moreAnswers: 12 }))).toEqual(['a', '… and 12 more']);
  });

  it('names the evaluation and the task, or shows the ID that was asked for', () => {
    expect(describeTarget(entry({ evaluationId: 'e-1', evaluation: 'VBS 2027', task: 'kis-1' }))).toEqual({ evaluation: 'VBS 2027', task: 'kis-1', known: true });
    expect(describeTarget(entry({ evaluationId: 'e-404' }))).toEqual({ evaluation: 'e-404', task: '', known: false });
    expect(describeTarget(entry())).toEqual({ evaluation: '', task: '', known: false });
  });

  it('counts the attempts entries stand for', () => {
    expect(attemptsOf([])).toBe(0);
    expect(attemptsOf(null)).toBe(0);
    expect(attemptsOf([entry(), entry({ repeats: 40 }), entry({ repeats: 1 })])).toBe(42);
  });
});
