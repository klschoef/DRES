import { describeRange, formatCount, hasOlder, LogPages } from './log-pages';

describe('the pages of a log', () => {
  it('starts with the most recent entries', () => {
    const pages = new LogPages();
    expect(pages.latest).toBeTrue();
    expect(pages.before).toBeNull();
    expect(pages.depth).toBe(0);
    /* There is nothing to go back to. */
    expect(pages.newer()).toBeFalse();
    expect(pages.reset()).toBeFalse();
  });

  it('goes on to the entries before the last one on display, and back the way it came', () => {
    const pages = new LogPages();
    expect(pages.older(501)).toBeTrue();
    expect(pages.before).toBe(501);
    expect(pages.latest).toBeFalse();
    expect(pages.older(1)).toBeTrue();
    expect(pages.before).toBe(1);
    expect(pages.depth).toBe(2);
    expect(pages.newer()).toBeTrue();
    expect(pages.before).toBe(501);
    expect(pages.newer()).toBeTrue();
    expect(pages.before).toBeNull();
    expect(pages.latest).toBeTrue();
    expect(pages.newer()).toBeFalse();
  });

  it('does not go on without an entry to go on from, or from the entry it began before', () => {
    const pages = new LogPages();
    expect(pages.older(null)).toBeFalse();
    expect(pages.older(undefined)).toBeFalse();
    expect(pages.older(NaN)).toBeFalse();
    expect(pages.latest).toBeTrue();
    expect(pages.older(40)).toBeTrue();
    expect(pages.older(40)).toBeFalse();
    expect(pages.depth).toBe(1);
    /* Entries from before there were numbers have numbers below one. */
    expect(pages.older(0)).toBeTrue();
    expect(pages.older(-3)).toBeTrue();
    expect(pages.before).toBe(-3);
  });

  it('goes back to the most recent entries from anywhere', () => {
    const pages = new LogPages();
    pages.older(900);
    pages.older(400);
    pages.older(20);
    expect(pages.reset()).toBeTrue();
    expect(pages.latest).toBeTrue();
    expect(pages.depth).toBe(0);
    expect(pages.newer()).toBeFalse();
  });

  it('says which entries are on display, counted from the most recent', () => {
    expect(describeRange(0, 500, 100000)).toBe('1 – 500 of 100,000');
    expect(describeRange(500, 500, 100000)).toBe('501 – 1,000 of 100,000');
    expect(describeRange(99500, 500, 100000)).toBe('99,501 – 100,000 of 100,000');
    expect(describeRange(0, 7, 7)).toBe('1 – 7 of 7');
    expect(describeRange(3, 1, 4)).toBe('4 of 4');
    expect(describeRange(0, 0, 0)).toBe('none of 0');
    expect(describeRange(40, 0, 40)).toBe('none of 40');
    /* The numbers of the server do not fit together for a moment (entries have arrived in between): nothing absurd is said. */
    expect(describeRange(10, 5, 12)).toBe('11 – 15 of 15');
    expect(describeRange(undefined, undefined, undefined)).toBe('none of 0');
    expect(describeRange(-4, 3, 10)).toBe('1 – 3 of 10');
  });

  it('knows whether there are entries before those on display', () => {
    expect(hasOlder(0, 500, 100000)).toBeTrue();
    expect(hasOlder(99500, 500, 100000)).toBeFalse();
    expect(hasOlder(0, 7, 7)).toBeFalse();
    expect(hasOlder(0, 0, 0)).toBeFalse();
    expect(hasOlder(40, 0, 40)).toBeFalse();
    expect(hasOlder(undefined, undefined, undefined)).toBeFalse();
  });

  it('writes large numbers with separators', () => {
    expect(formatCount(0)).toBe('0');
    expect(formatCount(999)).toBe('999');
    expect(formatCount(1000)).toBe('1,000');
    expect(formatCount(100000)).toBe('100,000');
    expect(formatCount(1234567)).toBe('1,234,567');
    expect(formatCount(-5)).toBe('0');
    expect(formatCount(NaN)).toBe('0');
  });
});
