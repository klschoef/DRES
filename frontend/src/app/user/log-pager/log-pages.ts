/**
 * Which page of a log is on display. The logs of the administrators (login log, submission log) keep many more
 * entries than a page shows; the server hands out the most recent ones or, when asked, those before a certain entry.
 *
 * A page of earlier entries begins before the last entry of the page that was on display, so it does not move while
 * new entries arrive. The way back leads over the pages that were on display before.
 */
export class LogPages {
  /** The number (id) of the entry before which the page on display begins; null for the most recent entries. */
  before: number | null = null;

  /** Where the pages began that led to this one, the first of them (the most recent entries) first. */
  private earlier: (number | null)[] = [];

  /** True, if the most recent entries are on display. */
  get latest(): boolean {
    return this.before === null;
  }

  /** How many pages of earlier entries lie between the most recent entries and the page on display, this one included. */
  get depth(): number {
    return this.earlier.length;
  }

  /**
   * Goes on to the entries before the given one, which is the last entry on display.
   *
   * @return True, if the page has changed (there is nothing to go on from without an entry).
   */
  older(last: number | null | undefined): boolean {
    if (last == null || !Number.isFinite(last) || last === this.before) {
      return false;
    }
    this.earlier.push(this.before);
    this.before = last;
    return true;
  }

  /**
   * Goes back to the page that was on display before this one.
   *
   * @return True, if the page has changed.
   */
  newer(): boolean {
    if (this.earlier.length === 0) {
      return this.reset();
    }
    this.before = this.earlier.pop() ?? null;
    return true;
  }

  /**
   * Goes back to the most recent entries.
   *
   * @return True, if the page has changed.
   */
  reset(): boolean {
    const changed = this.before !== null;
    this.before = null;
    this.earlier = [];
    return changed;
  }
}

/** A number with separators for the thousands: 100,000. */
export function formatCount(count: number): string {
  const whole = Math.max(0, Math.round(Number.isFinite(count) ? count : 0));
  return String(whole).replace(/\B(?=(\d{3})+(?!\d))/g, ',');
}

/**
 * Where the entries on display are among those that match, counted from the most recent: "1 – 500 of 100,000".
 *
 * @param newer The number of matching entries that are more recent than those on display.
 * @param shown The number of entries on display.
 * @param matching The number of entries that match.
 */
export function describeRange(newer: number, shown: number, matching: number): string {
  const skip = Math.max(0, newer ?? 0);
  const count = Math.max(0, shown ?? 0);
  const all = Math.max(skip + count, matching ?? 0);
  if (count === 0) {
    return `none of ${formatCount(all)}`;
  }
  return count === 1 ? `${formatCount(skip + 1)} of ${formatCount(all)}` : `${formatCount(skip + 1)} – ${formatCount(skip + count)} of ${formatCount(all)}`;
}

/** True, if there are matching entries before those on display. */
export function hasOlder(newer: number, shown: number, matching: number): boolean {
  return Math.max(0, newer ?? 0) + Math.max(0, shown ?? 0) < (matching ?? 0);
}
