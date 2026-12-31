import { ACTION_LABELS, actionLabel, Change, isAutomatic, kindLabel, sentence, userOf } from './change-log';

describe('the change log', () => {
  const change = (overrides: Partial<Change> = {}): Change => ({ id: 1, timestamp: 1000, kind: 'TEMPLATE', action: 'ADDED', user: 'admin', targetId: 't1', target: 'VBS 2027', what: "Task 'kisv-3'", ...overrides });

  it('says what was done in a word', () => {
    expect(Object.keys(ACTION_LABELS)).toEqual(['CREATED', 'ADDED', 'MODIFIED', 'DELETED', 'STARTED', 'STOPPED', 'SWITCHED']);
    expect(actionLabel(change())).toBe('added');
    expect(actionLabel(change({ action: 'SWITCHED' }))).toBe('switched to');
    /* Something a later server may report is shown as it is, in lower case. */
    expect(actionLabel(change({ action: 'ARCHIVED' as any }))).toBe('archived');
    expect(kindLabel(change())).toBe('Template');
    expect(kindLabel(change({ kind: 'EVALUATION' }))).toBe('Evaluation');
  });

  it('names the user, or the server for what it did by itself', () => {
    expect(userOf(change())).toBe('admin');
    expect(isAutomatic(change())).toBeFalse();
    expect(userOf(change({ user: undefined }))).toBe('server');
    expect(userOf(change({ user: '  ' }))).toBe('server');
    expect(isAutomatic(change({ user: undefined }))).toBeTrue();
  });

  it('puts a change into one sentence: who did what to what', () => {
    expect(sentence(change({ details: "group 'KIS-V', type 'KIS-V', 300 s" }))).toBe("admin added task 'kisv-3' (group 'KIS-V', type 'KIS-V', 300 s)");
    expect(sentence(change({ action: 'MODIFIED', what: "Task 'kisv-1'", details: 'duration 300 s → 360 s' }))).toBe("admin modified task 'kisv-1' (duration 300 s → 360 s)");
    expect(sentence(change({ action: 'DELETED', what: "Task 'Old One'" }))).toBe("admin deleted task 'Old One'");
    expect(sentence(change({ kind: 'EVALUATION', action: 'STARTED', what: 'Evaluation', user: 'klaus' }))).toBe('klaus started evaluation');
    expect(sentence(change({ kind: 'EVALUATION', action: 'STOPPED', what: "Task 'kisv-1'", user: undefined, details: 'ended: its time is over' }))).toBe(
      "server stopped task 'kisv-1' (ended: its time is over)"
    );
    expect(sentence(change({ what: '' }))).toBe('admin added something');
  });
});
