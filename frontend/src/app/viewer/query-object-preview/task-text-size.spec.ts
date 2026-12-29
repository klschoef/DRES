import { TaskTextSize } from './task-text-size';

describe('TaskTextSize', () => {
  const forget = () => {
    try {
      window.localStorage.removeItem(TaskTextSize.KEY);
    } catch (e) {
      /* A test has made the storage refuse. */
    }
  };
  beforeEach(forget);
  afterEach(forget);

  /** The factors the given size has announced so far. */
  function factors(size: TaskTextSize): number[] {
    const seen: number[] = [];
    size.factor.subscribe((factor) => seen.push(factor));
    return seen;
  }

  it('starts with the normal size', () => {
    const size = new TaskTextSize();
    expect(size.current).toBe(0);
    expect(size.percent).toBe(100);
    expect(factors(size)).toEqual([1]);
    expect(size.canGrow).toBeTrue();
    expect(size.canShrink).toBeTrue();
  });

  it('makes the text larger and smaller in steps of 15 percent', () => {
    const size = new TaskTextSize();
    const seen = factors(size);
    size.larger();
    size.larger();
    size.smaller();
    size.smaller();
    size.smaller();
    expect(seen.map((factor) => factor.toFixed(2))).toEqual(['1.00', '1.15', '1.32', '1.15', '1.00', '0.87']);
    expect(size.percent).toBe(87);
  });

  it('is back at exactly the normal size after as many steps down as up', () => {
    const size = new TaskTextSize();
    for (let i = 0; i < 7; i++) {
      size.larger();
    }
    for (let i = 0; i < 7; i++) {
      size.smaller();
    }
    expect(size.current).toBe(0);
    expect(factors(size)).toEqual([1]);
  });

  it('stops at the largest and at the smallest size', () => {
    const size = new TaskTextSize();
    for (let i = 0; i < 40; i++) {
      size.larger();
    }
    expect(size.current).toBe(TaskTextSize.MAX);
    expect(size.canGrow).toBeFalse();
    expect(size.percent).toBe(405);
    for (let i = 0; i < 40; i++) {
      size.smaller();
    }
    expect(size.current).toBe(TaskTextSize.MIN);
    expect(size.canShrink).toBeFalse();
    expect(size.percent).toBe(43);
  });

  it('is remembered by the browser', () => {
    const size = new TaskTextSize();
    size.larger();
    size.larger();
    expect(window.localStorage.getItem(TaskTextSize.KEY)).toBe('2');
    expect(new TaskTextSize().current).toBe(2);
    size.reset();
    expect(window.localStorage.getItem(TaskTextSize.KEY)).toBeNull();
    expect(new TaskTextSize().current).toBe(0);
  });

  it('takes what it cannot read as the normal size, and keeps what it reads within the limits', () => {
    ['', 'x', 'NaN', '{}'].forEach((value) => {
      window.localStorage.setItem(TaskTextSize.KEY, value);
      expect(new TaskTextSize().current).toBe(0);
    });
    window.localStorage.setItem(TaskTextSize.KEY, '99');
    expect(new TaskTextSize().current).toBe(TaskTextSize.MAX);
    window.localStorage.setItem(TaskTextSize.KEY, '-99');
    expect(new TaskTextSize().current).toBe(TaskTextSize.MIN);
  });

  it('works without a storage', () => {
    spyOn(Storage.prototype, 'getItem').and.throwError('denied');
    spyOn(Storage.prototype, 'setItem').and.throwError('denied');
    spyOn(Storage.prototype, 'removeItem').and.throwError('denied');
    const size = new TaskTextSize();
    size.larger();
    expect(size.current).toBe(1);
    size.smaller();
    expect(size.current).toBe(0);
  });
});
