import { ACTION_LABELS, actionLabel, captionOf, Change, ChangeField, isAutomatic, isFact, kindLabel, layoutOf, sentence, userOf, valueOf } from './change-log';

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

  describe('the details of a change', () => {
    const changed: ChangeField = { name: 'Duration', before: '300 s', after: '360 s' };
    const added: ChangeField = { name: 'Hint 2', after: 'Text “x”' };
    const removed: ChangeField = { name: 'Hint 3', before: 'Text “y”' };
    const fact: ChangeField = { name: 'Task', value: 'kisv-1' };

    it('tells a line that says what was changed from one that says something about the change', () => {
      expect([changed, added, removed, fact].map((f) => isFact(f))).toEqual([false, false, false, true]);
      /* A line with nothing at all says nothing: it is listed with its name. */
      expect(isFact({ name: 'Empty' })).toBeTrue();
    });

    it('compares what was modified, side by side', () => {
      expect(layoutOf(change({ action: 'MODIFIED' }), [changed])).toBe('compare');
      /* Something that was only added to or removed from what was modified is compared with nothing. */
      expect(layoutOf(change({ action: 'MODIFIED' }), [added])).toBe('compare');
      expect(layoutOf(change({ action: 'MODIFIED' }), [removed])).toBe('compare');
      expect(layoutOf(change({ action: 'MODIFIED' }), [fact, changed])).toBe('compare');
      /* The task an evaluation was switched from and to. */
      expect(layoutOf(change({ kind: 'EVALUATION', action: 'SWITCHED' }), [{ name: 'Current task', before: 'kisv-1', after: 'kisv-2' }, fact])).toBe('compare');
      /* Whatever was done: lines with a before and lines with an after belong side by side. */
      expect(layoutOf(change({ action: 'ARCHIVED' as any }), [added, removed])).toBe('compare');
    });

    it('lists what was added, created, deleted, started or stopped', () => {
      expect(layoutOf(change({ action: 'ADDED' }), [added, { name: 'Duration', after: '300 s' }])).toBe('list');
      expect(layoutOf(change({ action: 'CREATED' }), [fact, added])).toBe('list');
      expect(layoutOf(change({ action: 'DELETED' }), [removed])).toBe('list');
      expect(layoutOf(change({ kind: 'EVALUATION', action: 'STARTED' }), [fact, { name: 'Duration', value: '300 s' }])).toBe('list');
      /* A modification of which only facts are known, or nothing. */
      expect(layoutOf(change({ action: 'MODIFIED' }), [fact])).toBe('list');
      expect(layoutOf(change({ action: 'MODIFIED' }), [])).toBe('list');
      expect(layoutOf(null, [added])).toBe('list');
    });

    it('says in a list what there is to say about a line', () => {
      expect([fact, added, removed].map((f) => valueOf(f))).toEqual(['kisv-1', 'Text “x”', 'Text “y”']);
      expect(valueOf({ name: 'Empty' })).toBe('');
    });

    it('puts a caption above what was added, created or deleted', () => {
      expect(captionOf(change({ action: 'ADDED' }), [added])).toBe('What was added:');
      expect(captionOf(change({ action: 'CREATED' }), [fact, added])).toBe('What was created:');
      expect(captionOf(change({ action: 'DELETED' }), [removed])).toBe('What was deleted:');
      expect(captionOf(change({ action: 'MODIFIED' }), [changed])).toBeNull();
      expect(captionOf(change({ kind: 'EVALUATION', action: 'STARTED' }), [fact])).toBeNull();
      /* Only facts, or nothing: no caption. */
      expect(captionOf(change({ action: 'DELETED' }), [fact])).toBeNull();
      expect(captionOf(change({ action: 'ADDED' }), [])).toBeNull();
    });
  });
});
