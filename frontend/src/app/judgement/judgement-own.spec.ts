import { changedNote, changeNote, clockOf, describeAnswer, formatMoment, isWaitingPicture, othersNote, previewPath, verdictStyle, verdictWord } from './judgement-own';

describe('The words of the page of a judge\'s verdicts', () => {
  const item = { mediaItemId: 'm1', name: 'v_00010' } as any;

  it('names and colours the verdicts as the judge view does', () => {
    expect(['CORRECT', 'WRONG', 'UNDECIDABLE', 'INDETERMINATE'].map(verdictWord)).toEqual(['Right', 'Wrong', 'Unclear', 'Not judged']);
    expect(['CORRECT', 'WRONG', 'UNDECIDABLE', 'INDETERMINATE', 'X', null].map(verdictStyle)).toEqual(['correct', 'wrong', 'unclear', 'pending', 'pending', 'pending']);
    expect(verdictWord('X')).toBe('X');
    expect(verdictWord(null)).toBe('');
  });

  it('writes a moment of a video in minutes and seconds', () => {
    expect(formatMoment(0)).toBe('0:00');
    expect(formatMoment(1000)).toBe('0:01');
    expect(formatMoment(1400)).toBe('0:01.4');
    expect(formatMoment(65000)).toBe('1:05');
    expect(formatMoment(3723500)).toBe('62:03.5');
    expect(formatMoment(-5)).toBe('0:00');
  });

  it('describes what was submitted', () => {
    expect(describeAnswer({ type: 'TEMPORAL', item, start: 1000, end: 5000 } as any)).toBe('v_00010 · 0:01 – 0:05');
    expect(describeAnswer({ type: 'ITEM', item } as any)).toBe('v_00010');
    expect(describeAnswer({ type: 'TEXT', text: '  a red car ' } as any)).toBe('a red car');
    expect(describeAnswer({ type: 'TEXT', text: ' ' } as any)).toBe('Empty submission');
    expect(describeAnswer(null)).toBe('Empty submission');
  });

  it('takes the preview picture from the middle of a segment, or of the media item', () => {
    expect(previewPath({ item, start: 1000, end: 5000 } as any)).toBe('/preview/m1/3000');
    expect(previewPath({ item, start: 0, end: 0 } as any)).toBe('/preview/m1/0');
    expect(previewPath({ item } as any)).toBe('/preview/m1');
    expect(previewPath({ text: 'a red car' } as any)).toBeNull();
    expect(previewPath(null)).toBeNull();
  });

  it('knows the picture the server sends while a preview is being made', () => {
    expect(isWaitingPicture(57, 100)).toBeTrue();
    expect(isWaitingPicture(500, 281)).toBeFalse();
    expect(isWaitingPicture(100, 57)).toBeFalse();
    expect(isWaitingPicture(0, 0)).toBeFalse();
  });

  it('gives the time of day of a verdict', () => {
    const now = new Date(2027, 0, 12, 14, 5, 9).getTime();
    expect(clockOf(0, now)).toBe('14:05:09');
    expect(clockOf(69000, now)).toBe('14:04:00');
    expect(clockOf(-5, now)).toBe('14:05:09');
  });

  it('says how many other submissions have the verdict', () => {
    expect(othersNote(0)).toBeNull();
    expect(othersNote(undefined)).toBeNull();
    expect(othersNote(1)).toBe('+ 1 other submission with this verdict');
    expect(othersNote(4)).toBe('+ 4 other submissions with this verdict');
  });

  it('says when somebody else has changed a verdict', () => {
    expect(changedNote({ verdict: 'CORRECT', current: 'CORRECT' } as any)).toBeNull();
    expect(changedNote({ verdict: 'CORRECT', current: 'WRONG' } as any)).toBe('An administrator has changed it: now wrong');
  });

  it('says what a change has done', () => {
    expect(changeNote('WRONG')).toBe('Your verdict is now: wrong.');
    expect(changeNote('WRONG', 0, 0, 0)).toBe('Your verdict is now: wrong.');
    expect(changeNote('WRONG', 2, 0, 0)).toBe('Your verdict is now: wrong. 2 other submissions followed.');
    expect(changeNote('CORRECT', 1, 1, 0)).toBe('Your verdict is now: right. 1 other submission followed; 1 other submission is ignored now by a rule.');
    expect(changeNote('UNDECIDABLE', 0, 0, 3)).toBe('Your verdict is now: unclear. 3 other submissions that a rule had ignored are back in the queue.');
    expect(changeNote('WRONG', 2, 0, 1)).toBe('Your verdict is now: wrong. 2 other submissions followed; 1 other submission that a rule had ignored is back in the queue.');
  });
});
