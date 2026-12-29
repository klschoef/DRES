/**
 * The views of the "Ranked View" of the viewer, for evaluations with many teams:
 *
 * - RankedListView: a scrollable list sorted by score (highest at the top), with one bar per entry.
 * - RankedTilesView: a horizontally scrollable strip of tiles sorted by score (highest at the left).
 * - FitTextView: a text that is sized to fit its box; a text that is too long for that scrolls slowly.
 *
 * All of them animate changes: an entry that changes its position moves there, and an entry whose score has changed
 * is highlighted for a moment. The views work on plain DOM elements and do not depend on Angular, so that they can be
 * tried out and tested on a plain HTML page. Their styles are in ranked-views.scss (classes starting with "rk-").
 */

/** An entry (a user or a team) of a RankedListView or a RankedTilesView. */
export interface RankedEntry {
  /** Unique ID of the entry. */
  id: string;
  /** Name to display. */
  name: string;
  /** The score the entries are sorted by. */
  score: number;
  /** Colour of the entry (e.g., #BF0000), or null. */
  color?: string | null;
  /** URL of the logo of the entry, or null. */
  logoUrl?: string | null;
  /**
   * Number of correct, wrong and not yet judged submissions, and of those that do not count: ignored by a rule (the
   * limit of submissions per user, or a correct submission of the user for the same video) or left undecided by a
   * judge. Only displayed by the strips of tiles.
   */
  correct?: number;
  wrong?: number;
  pending?: number;
  undecided?: number;
  /**
   * What the score consists of (e.g., the score per task group). A RankedListView divides the bar of the entry
   * accordingly, and the parts are listed when the mouse pointer is on the entry.
   */
  parts?: RankedPart[];
}

/** A part of the score of a RankedEntry. */
export interface RankedPart {
  label: string;
  value: number;
}

/** Duration of a move of an entry to its new position, in milliseconds. */
const MOVE_MS = 450;
/** Duration of zooming out before and zooming in after far moves in a RankedTilesView, in milliseconds. */
const ZOOM_MS = 260;
/** How long a changed score stays highlighted, in milliseconds. */
const HIGHLIGHT_MS = 2600;
/** How long a FollowTilesView takes to scroll to a changed tile, in milliseconds. */
const SCROLL_MS = 320;
/** How long a FollowTilesView stays at a changed tile before it scrolls on, in milliseconds. */
const STAY_MS = 900;
/** How long a FollowTilesView stays zoomed out when there are too many changes to scroll to, in milliseconds. */
const OVERVIEW_MS = 1600;
/** A FollowTilesView scrolls to at most this many places in a row; with more changes it zooms out instead. */
const MAX_STOPS = 2;

/** Sorts entries by score (highest first); entries with the same score are sorted by name. */
export function sortByScore<T extends RankedEntry>(entries: T[]): T[] {
  return [...entries].sort((a, b) => {
    const difference = Math.round(b.score) - Math.round(a.score);
    return difference !== 0 ? difference : a.name.localeCompare(b.name, undefined, { numeric: true, sensitivity: 'base' });
  });
}

/**
 * Returns the ranks of sorted entries: entries with the same score share a rank, and the next rank is skipped
 * accordingly (1, 2, 2, 4).
 */
export function ranksOf(sorted: RankedEntry[]): number[] {
  const ranks: number[] = [];
  sorted.forEach((entry, index) => {
    const same = index > 0 && Math.round(sorted[index - 1].score) === Math.round(entry.score);
    ranks.push(same ? ranks[index - 1] : index + 1);
  });
  return ranks;
}

/** Creates an element with a class and (optionally) a text. */
function element(tag: string, className: string, text?: string): HTMLElement {
  const e = document.createElement(tag);
  e.className = className;
  if (text != null) {
    e.textContent = text;
  }
  return e;
}

/** True, if the user prefers reduced motion; then nothing moves, it just changes. */
function reducedMotion(): boolean {
  return typeof window.matchMedia === 'function' && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
}

/**
 * The opacity the part of a score with the given index is drawn with: the parts of a bar alternate between three
 * shades of the colour of the entry, so that neighbouring parts can be told apart without a legend.
 */
function partOpacity(index: number): number {
  return [1, 0.55, 0.78][index % 3];
}

/** The elements of an entry and what is known about it from the last update. */
interface Item {
  root: HTMLElement;
  rank: HTMLElement;
  logo: HTMLImageElement;
  name: HTMLElement;
  score: HTMLElement;
  delta: HTMLElement;
  bar: HTMLElement | null;
  counts: HTMLElement | null;
  lastScore: number | null;
  lastDifference: number;
  lastIndex: number;
  logoUrl: string | null;
  highlightTimer: number | null;
  /** The entry and its rank as of the last update; for the information displayed on mouse-over. */
  entry: RankedEntry | null;
  rankText: string;
  /** What the bar is currently divided into (to rebuild its parts only when they change). */
  partsKey: string;
}

/** The fields of an Item that are the same for all newly created items. */
function newItemState() {
  return {
    lastScore: null as number | null,
    lastDifference: 0,
    lastIndex: 0,
    logoUrl: null as string | null,
    highlightTimer: null as number | null,
    entry: null as RankedEntry | null,
    rankText: '',
    partsKey: '',
  };
}

/**
 * Base of the two ranked views: keeps one element per entry, updates its content and highlights changed scores.
 */
abstract class RankedView {
  protected readonly items = new Map<string, Item>();
  protected order: string[] = [];
  private destroyed = false;
  private timers: number[] = [];
  /** The box with information about the entry the mouse pointer is on, and the ID of that entry. */
  private tip: HTMLElement | null = null;
  private tipId: string | null = null;

  protected constructor(protected readonly host: HTMLElement) {}

  /** False once the view has been destroyed. */
  protected get alive(): boolean {
    return !this.destroyed;
  }

  /** Removes everything the view has added to its host and stops its timers. */
  destroy(): void {
    this.destroyed = true;
    this.tip?.remove();
    this.tip = null;
    this.tipId = null;
    this.timers.forEach((timer) => window.clearTimeout(timer));
    this.items.forEach((item) => {
      if (item.highlightTimer != null) {
        window.clearTimeout(item.highlightTimer);
      }
    });
    this.items.clear();
    this.host.textContent = '';
  }

  /** Runs an action later, unless the view has been destroyed by then. */
  protected later(action: () => void, ms: number): void {
    const timer = window.setTimeout(() => {
      this.timers = this.timers.filter((t) => t !== timer);
      if (!this.destroyed) {
        action();
      }
    }, ms);
    this.timers.push(timer);
  }

  /** Creates the elements of an entry. */
  protected abstract create(): Item;

  /**
   * Displays information about an entry in a small box next to it while the mouse pointer is on the entry.
   *
   * @param container The element that contains the elements of the entries.
   */
  protected enableTips(container: HTMLElement): void {
    container.addEventListener('mouseover', (event) => {
      const root = (event.target as HTMLElement | null)?.closest?.('[data-rk-id]') as HTMLElement | null;
      const id = root?.dataset.rkId ?? null;
      if (id == null || !this.items.has(id)) {
        return;
      }
      this.tipId = id;
      this.renderTip();
    });
    container.addEventListener('mouseleave', () => this.hideTip());
  }

  private hideTip(): void {
    this.tipId = null;
    if (this.tip != null) {
      this.tip.style.display = 'none';
    }
  }

  /** Fills the box with the information about the entry the mouse pointer is on and places it next to the entry. */
  private renderTip(): void {
    const item = this.tipId != null ? this.items.get(this.tipId) : null;
    if (item == null || item.entry == null) {
      this.hideTip();
      return;
    }
    if (this.tip == null) {
      this.tip = element('div', 'rk-tip');
      this.tip.setAttribute('role', 'tooltip');
      document.body.appendChild(this.tip);
    }
    const entry = item.entry;
    const tip = this.tip;
    tip.textContent = '';
    const head = element('div', 'rk-tip-head');
    head.appendChild(element('span', 'rk-tip-name', entry.name));
    head.appendChild(element('span', 'rk-tip-score', String(Math.round(entry.score))));
    tip.appendChild(head);
    tip.appendChild(element('div', 'rk-tip-line', item.rankText === '–' ? 'No points yet' : `Rank ${item.rankText}`));
    (entry.parts ?? []).forEach((part, index) => {
      const line = element('div', 'rk-tip-part');
      const swatch = element('span', 'rk-tip-swatch');
      swatch.style.background = entry.color != null && entry.color.length > 0 ? entry.color : '#888888';
      swatch.style.opacity = String(partOpacity(index));
      line.appendChild(swatch);
      line.appendChild(element('span', 'rk-tip-label', part.label));
      line.appendChild(element('span', 'rk-tip-value', String(Math.round(part.value))));
      tip.appendChild(line);
    });
    if (entry.correct != null || entry.wrong != null || entry.pending != null || entry.undecided != null) {
      tip.appendChild(
        element('div', 'rk-tip-line', `${entry.correct ?? 0} correct · ${entry.wrong ?? 0} wrong · ${entry.pending ?? 0} not yet judged`)
      );
      tip.appendChild(element('div', 'rk-tip-line', `${entry.undecided ?? 0} ignored or undecided (not counted)`));
    }

    /* Below the entry, or above it, if there is no room below; never outside the window. */
    tip.style.display = 'block';
    const rect = item.root.getBoundingClientRect();
    const width = tip.offsetWidth;
    const height = tip.offsetHeight;
    const left = Math.max(4, Math.min(rect.left, window.innerWidth - width - 4));
    const below = rect.bottom + 6;
    const top = below + height <= window.innerHeight - 4 ? below : Math.max(4, rect.top - height - 6);
    tip.style.left = `${left}px`;
    tip.style.top = `${top}px`;
  }

  /**
   * Updates the content of the elements of the given (sorted) entries, creates the elements of new entries and
   * removes those of entries that are gone.
   *
   * @return The IDs of the entries whose score has changed since the last update.
   */
  protected sync(sorted: RankedEntry[], container: HTMLElement): Set<string> {
    const changed = new Set<string>();
    const ranks = ranksOf(sorted);
    const max = Math.max(1, ...sorted.map((entry) => Math.round(entry.score)));
    const ids = new Set(sorted.map((entry) => entry.id));

    Array.from(this.items.keys()).forEach((id) => {
      if (!ids.has(id)) {
        const item = this.items.get(id);
        if (item.highlightTimer != null) {
          window.clearTimeout(item.highlightTimer);
        }
        item.root.remove();
        this.items.delete(id);
      }
    });

    sorted.forEach((entry, index) => {
      let item = this.items.get(entry.id);
      if (item == null) {
        item = this.create();
        item.lastIndex = index;
        item.root.dataset.rkId = entry.id;
        this.items.set(entry.id, item);
        container.appendChild(item.root);
      }
      const score = Math.round(entry.score);
      item.root.style.setProperty('--rk-color', entry.color != null && entry.color.length > 0 ? entry.color : '#888888');
      item.root.classList.toggle('rk-zero', score <= 0);
      item.root.classList.toggle('rk-first', ranks[index] === 1 && score > 0);
      item.root.classList.toggle('rk-second', ranks[index] === 2 && score > 0);
      item.root.classList.toggle('rk-third', ranks[index] === 3 && score > 0);
      /* Entries without points have no rank yet. */
      item.rankText = score > 0 ? String(ranks[index]) : '–';
      item.rank.textContent = item.rankText;
      item.entry = entry;
      if (item.name.textContent !== entry.name) {
        item.name.textContent = entry.name;
      }
      item.score.textContent = String(score);
      const logoUrl = entry.logoUrl != null && entry.logoUrl.length > 0 ? entry.logoUrl : null;
      if (logoUrl !== item.logoUrl) {
        item.logoUrl = logoUrl;
        item.logo.style.visibility = logoUrl != null ? '' : 'hidden';
        if (logoUrl != null) {
          item.logo.src = logoUrl;
        } else {
          item.logo.removeAttribute('src');
        }
      }
      if (item.bar != null) {
        item.bar.style.width = `${(Math.max(0, score) / max) * 100}%`;
        this.divideBar(item, entry);
      }
      if (item.counts != null) {
        const counts = [entry.correct ?? 0, entry.wrong ?? 0, entry.pending ?? 0, entry.undecided ?? 0];
        Array.from(item.counts.children).forEach((child, i) => {
          child.textContent = String(counts[i]);
        });
      }
      if (item.lastScore != null && item.lastScore !== score) {
        changed.add(entry.id);
        item.lastDifference = score - item.lastScore;
        this.highlight(item, item.lastDifference);
      }
      item.lastScore = score;
    });
    if (this.tipId != null) {
      this.renderTip(); /* The information on display may have changed. */
    }
    return changed;
  }

  /** Divides the bar of an entry into the parts of its score. */
  private divideBar(item: Item, entry: RankedEntry): void {
    const parts = (entry.parts ?? []).filter((part) => part.value > 0);
    const key = parts.map((part) => Math.round(part.value)).join('|');
    if (key === item.partsKey) {
      return;
    }
    item.partsKey = key;
    item.bar.textContent = '';
    if (parts.length < 2) {
      return; /* One part (or none): the bar stays in one piece. */
    }
    (entry.parts ?? []).forEach((part, index) => {
      if (part.value > 0) {
        const segment = element('span', 'rk-seg');
        segment.style.flexGrow = String(part.value);
        segment.style.opacity = String(partOpacity(index));
        item.bar.appendChild(segment);
      }
    });
  }

  /** Highlights an entry whose score has changed, and shows by how much. */
  protected highlight(item: Item, difference: number): void {
    if (difference === 0) {
      return;
    }
    if (item.highlightTimer != null) {
      window.clearTimeout(item.highlightTimer);
    }
    item.delta.textContent = `${difference > 0 ? '+' : '−'}${Math.abs(difference)}`;
    item.root.classList.remove('rk-up', 'rk-down');
    /* Reading a layout property restarts the highlight, if it is still running from the previous change. */
    void item.root.offsetWidth;
    item.root.classList.add(difference > 0 ? 'rk-up' : 'rk-down');
    item.highlightTimer = window.setTimeout(() => {
      item.root.classList.remove('rk-up', 'rk-down');
      item.highlightTimer = null;
    }, HIGHLIGHT_MS);
  }

  /**
   * Puts the elements of the entries into the given order and moves every element from its old to its new position.
   *
   * @param horizontal True for elements next to each other, false for elements below each other.
   * @return The largest distance (in positions) an entry has moved.
   */
  protected reorder(sortedIds: string[], container: HTMLElement, horizontal: boolean, animate: boolean): number {
    const before = new Map<string, number>();
    this.items.forEach((item, id) => before.set(id, horizontal ? item.root.offsetLeft : item.root.offsetTop));

    let farthest = 0;
    let moved = false;
    sortedIds.forEach((id, index) => {
      const item = this.items.get(id);
      if (item.lastIndex !== index) {
        farthest = Math.max(farthest, Math.abs(item.lastIndex - index));
        moved = true;
      }
    });
    if (moved || container.children.length !== sortedIds.length) {
      sortedIds.forEach((id) => container.appendChild(this.items.get(id).root));
    }

    sortedIds.forEach((id, index) => {
      const item = this.items.get(id);
      const from = before.get(id);
      const to = horizontal ? item.root.offsetLeft : item.root.offsetTop;
      const places = item.lastIndex - index;
      item.lastIndex = index;
      if (!animate || from == null || from === to) {
        return;
      }
      const distance = from - to;
      item.root.classList.toggle('rk-climbing', places > 0);
      item.root.style.transition = 'none';
      item.root.style.transform = horizontal ? `translateX(${distance}px)` : `translateY(${distance}px)`;
      void item.root.offsetWidth;
      item.root.style.transition = `transform ${MOVE_MS}ms cubic-bezier(0.2, 0.8, 0.2, 1)`;
      item.root.style.transform = '';
      this.later(() => {
        item.root.style.transition = '';
        item.root.classList.remove('rk-climbing');
      }, MOVE_MS + 30);
    });
    this.order = sortedIds;
    return farthest;
  }
}

/**
 * A scrollable list of entries sorted by score, highest at the top. Every entry has its rank, logo, name, a bar that
 * shows its score relative to the highest score, and the score itself.
 */
export class RankedListView extends RankedView {
  private readonly summary: HTMLElement;
  private readonly list: HTMLElement;

  /**
   * @param host The element the list is built in. It needs a limited height for the list to scroll.
   */
  constructor(host: HTMLElement) {
    super(host);
    host.textContent = '';
    host.classList.add('rk-list-host');
    this.summary = element('div', 'rk-summary');
    this.list = element('div', 'rk-list');
    this.list.setAttribute('role', 'list');
    host.appendChild(this.summary);
    host.appendChild(this.list);
    this.enableTips(this.list);
  }

  /**
   * Displays the given entries. The order of the given entries does not matter.
   */
  update(entries: RankedEntry[]): void {
    const sorted = sortByScore(entries);
    const first = this.items.size === 0;
    this.sync(sorted, this.list);
    this.reorder(sorted.map((entry) => entry.id), this.list, false, !first && !reducedMotion());
    const scoring = sorted.filter((entry) => Math.round(entry.score) > 0).length;
    this.summary.textContent = sorted.length === 0 ? 'No scores yet' : `${scoring} of ${sorted.length} with points`;
  }

  protected create(): Item {
    const root = element('div', 'rk-row');
    root.setAttribute('role', 'listitem');
    const rank = element('span', 'rk-rank');
    const logo = document.createElement('img');
    logo.className = 'rk-logo';
    logo.alt = '';
    logo.addEventListener('error', () => (logo.style.visibility = 'hidden'));
    const name = element('span', 'rk-name');
    const track = element('span', 'rk-track');
    const bar = element('span', 'rk-bar');
    track.appendChild(bar);
    const score = element('span', 'rk-score');
    const delta = element('span', 'rk-delta');
    [rank, logo, name, track, score, delta].forEach((e) => root.appendChild(e));
    return { root, rank, logo, name, score, delta, bar, counts: null, ...newItemState() };
  }
}

/**
 * Base of the two strips of tiles: a horizontally scrollable strip with one tile per entry. Every tile has its rank,
 * logo, name, score and the numbers of correct, wrong, not yet judged and ignored or undecided submissions.
 */
abstract class TilesView extends RankedView {
  protected readonly scroller: HTMLElement;
  protected readonly strip: HTMLElement;

  /**
   * @param host The element the strip is built in.
   */
  protected constructor(host: HTMLElement) {
    super(host);
    host.textContent = '';
    host.classList.add('rk-tiles-host');
    this.scroller = element('div', 'rk-scroller');
    this.strip = element('div', 'rk-strip');
    this.strip.setAttribute('role', 'list');
    this.scroller.appendChild(this.strip);
    host.appendChild(this.scroller);
    this.enableTips(this.strip);
  }

  /** The distance between the left edges of two neighbouring tiles in pixels. */
  protected unit(): number {
    const first = this.items.values().next().value as Item | undefined;
    const gap = parseFloat(window.getComputedStyle(this.strip).columnGap);
    return first != null ? Math.max(1, first.root.offsetWidth + (isNaN(gap) ? 0 : gap)) : 1;
  }

  /** The scale with which the whole strip is visible without scrolling. */
  protected overviewScale(): number {
    return Math.max(0.12, Math.min(1, this.scroller.clientWidth / Math.max(1, this.strip.scrollWidth)));
  }

  /**
   * Zooms the strip out until all tiles are visible, or in again. The given tiles are outlined while the strip is
   * zoomed out; the outline keeps its size on screen.
   */
  protected zoom(out: boolean, outlined: string[] = []): void {
    if (!out) {
      this.strip.style.transform = '';
      /* The outlines stay until the strip has its full size again. */
      this.later(() => this.items.forEach((item) => item.root.classList.remove('rk-far')), ZOOM_MS);
      return;
    }
    this.items.forEach((item) => item.root.classList.remove('rk-far'));
    const scale = this.overviewScale();
    this.strip.style.setProperty('--rk-zoom', String(scale));
    outlined.forEach((id) => this.items.get(id)?.root.classList.add('rk-far'));
    this.strip.style.transformOrigin = 'left center';
    this.strip.style.transition = reducedMotion() ? 'none' : `transform ${ZOOM_MS}ms ease-in-out`;
    this.strip.style.transform = `translateX(${this.scroller.scrollLeft}px) scale(${scale})`;
  }

  protected create(): Item {
    const root = element('div', 'rk-tile');
    root.setAttribute('role', 'listitem');
    const rank = element('span', 'rk-rank');
    const delta = element('span', 'rk-delta');
    const logo = document.createElement('img');
    logo.className = 'rk-logo';
    logo.alt = '';
    logo.addEventListener('error', () => (logo.style.visibility = 'hidden'));
    const name = element('span', 'rk-name');
    const score = element('span', 'rk-score');
    const counts = element('span', 'rk-counts');
    counts.appendChild(element('span', 'rk-correct', '0'));
    counts.appendChild(element('span', 'rk-wrong', '0'));
    counts.appendChild(element('span', 'rk-pending', '0'));
    counts.appendChild(element('span', 'rk-undecided', '0'));
    [rank, delta, logo, name, score, counts].forEach((e) => root.appendChild(e));
    return { root, rank, logo, name, score, delta, bar: null, counts, ...newItemState() };
  }
}

/**
 * A strip of tiles sorted by score, highest at the left.
 *
 * When a tile moves far (out of or into the visible part of the strip), the strip first zooms out until all tiles
 * are visible, then the tiles move, then the strip zooms in again; so one can see where a tile came from.
 */
export class RankedTilesView extends TilesView {
  private busy = false;
  private waiting: RankedEntry[] | null = null;

  /**
   * @param host The element the strip is built in.
   */
  constructor(host: HTMLElement) {
    super(host);
  }

  /**
   * Displays the given entries. The order of the given entries does not matter. An update that arrives while tiles
   * are moving is displayed afterwards; of several such updates, only the last one.
   */
  update(entries: RankedEntry[]): void {
    if (this.busy) {
      this.waiting = entries;
      return;
    }
    const sorted = sortByScore(entries);
    const ids = sorted.map((entry) => entry.id);
    const first = this.items.size === 0;
    const animate = !first && !reducedMotion();
    this.sync(sorted, this.strip);

    /* Does a tile move between the visible part and a part of the strip that is not visible? */
    const farMovers = animate ? this.movingOutOfSight(ids) : [];
    if (farMovers.length === 0) {
      this.reorder(ids, this.strip, true, animate);
      return;
    }

    /* Zoom out until the whole strip is visible, move the tiles, zoom in again. */
    this.busy = true;
    this.zoom(true, farMovers);
    this.later(() => {
      this.reorder(ids, this.strip, true, true);
      this.later(() => {
        this.zoom(false);
        this.later(() => {
          this.strip.style.transition = '';
          this.busy = false;
          if (this.waiting != null) {
            const next = this.waiting;
            this.waiting = null;
            this.update(next);
          }
        }, ZOOM_MS + 30);
      }, MOVE_MS + 120);
    }, ZOOM_MS + 30);
  }

  /**
   * Returns the IDs of the tiles that, with the new order, move from the visible part of the strip to a part that is
   * not visible, or the other way round, because their score has changed. Tiles that are merely pushed one place
   * across the edge of the visible part by another tile do not count.
   */
  private movingOutOfSight(ids: string[]): string[] {
    const left = this.scroller.scrollLeft;
    const right = left + this.scroller.clientWidth;
    if (this.strip.scrollWidth <= this.scroller.clientWidth + 1) {
      return []; /* Everything is visible anyway. */
    }
    const width = this.unit();
    return ids.filter((id, index) => {
      const item = this.items.get(id);
      if (Math.abs(item.lastIndex - index) < 2) {
        return false;
      }
      const from = item.lastIndex * width;
      const to = index * width;
      const fromVisible = from + width > left && from < right;
      const toVisible = to + width > left && to < right;
      return fromVisible !== toVisible;
    });
  }
}

/**
 * A strip of tiles in a fixed order (the order of the entries given to update()). When the score of a tile changes
 * that is not visible at the moment, the strip scrolls there quickly, stays for a moment and then scrolls on to the
 * next change. If there are too many changes to scroll to, the strip zooms out until all tiles are visible instead,
 * with the changed tiles outlined, and zooms in again afterwards.
 */
export class FollowTilesView extends TilesView {
  /** The IDs of the changed tiles that have not been shown yet. */
  private queue: string[] = [];
  private busy = false;
  /** The strip does not scroll away before this time (as of performance.now()). */
  private stayUntil = 0;

  /**
   * @param host The element the strip is built in.
   */
  constructor(host: HTMLElement) {
    super(host);
  }

  /**
   * Displays the given entries in the given order.
   */
  update(entries: RankedEntry[]): void {
    const first = this.items.size === 0;
    const changed = this.sync(sortByScore(entries), this.strip);
    this.reorder(entries.map((entry) => entry.id), this.strip, true, false);
    if (first || changed.size === 0) {
      return;
    }
    let visible = false;
    changed.forEach((id) => {
      if (this.isVisible(id)) {
        visible = true;
      } else if (!this.queue.includes(id)) {
        this.queue.push(id);
      }
    });
    if (visible) {
      /* A change that can be seen right now: stay here for a moment before scrolling to other changes. */
      this.stayUntil = Math.max(this.stayUntil, performance.now() + STAY_MS);
    }
    if (!this.busy) {
      this.next();
    }
  }

  /** Shows the next changed tiles that have not been shown yet, if there are any. */
  private next(): void {
    this.queue = this.queue.filter((id) => this.items.has(id) && !this.isVisible(id));
    if (this.queue.length === 0) {
      this.busy = false;
      return;
    }
    this.busy = true;
    const wait = this.stayUntil - performance.now();
    if (wait > 0) {
      this.later(() => this.next(), wait);
      return;
    }
    const stops = this.stops(this.queue);
    if (stops.length > MAX_STOPS) {
      this.overview();
      return;
    }

    /* Scroll to the nearest place with changes, highlight them again, and stay there for a moment. */
    const here = this.scroller.scrollLeft;
    const stop = stops.sort((a, b) => Math.abs(a.left - here) - Math.abs(b.left - here))[0];
    this.queue = this.queue.filter((id) => !stop.ids.includes(id));
    this.scrollTo(stop.left, () => {
      stop.ids.forEach((id) => {
        const item = this.items.get(id);
        if (item != null) {
          this.highlight(item, item.lastDifference);
        }
      });
      this.stayUntil = performance.now() + STAY_MS;
      this.later(() => this.next(), STAY_MS);
    });
  }

  /** Zooms out until all tiles are visible, with the changed tiles outlined, and zooms in again after a while. */
  private overview(): void {
    const show = () => {
      const ids = this.queue.filter((id) => this.items.has(id));
      this.queue = [];
      this.zoom(true, ids);
      ids.forEach((id) => {
        const item = this.items.get(id);
        this.highlight(item, item.lastDifference);
      });
      this.later(() => {
        /* Still too many new changes to scroll to: stay zoomed out and show those. */
        if (this.stops(this.queue.filter((id) => this.items.has(id))).length > MAX_STOPS) {
          show();
          return;
        }
        this.zoom(false);
        this.later(() => {
          this.strip.style.transition = '';
          this.stayUntil = 0;
          this.next();
        }, ZOOM_MS + 30);
      }, ZOOM_MS + OVERVIEW_MS);
    };
    show();
  }

  /** The position of the left edge of a tile in the strip, in pixels. */
  private leftOf(id: string): number {
    return Math.max(0, this.order.indexOf(id)) * this.unit();
  }

  /** True, if the tile is entirely in the visible part of the strip. */
  private isVisible(id: string): boolean {
    const left = this.leftOf(id);
    const from = this.scroller.scrollLeft;
    return left >= from - 1 && left + this.unit() <= from + this.scroller.clientWidth + 1;
  }

  /**
   * Returns the places to scroll to, such that every given tile is visible at one of them: for each place the
   * scroll position and the tiles that are visible there, from left to right.
   */
  private stops(ids: string[]): { left: number; ids: string[] }[] {
    const unit = this.unit();
    const width = this.scroller.clientWidth;
    const farthest = Math.max(0, this.strip.scrollWidth - width);
    const sorted = ids.map((id) => ({ id, left: this.leftOf(id) })).sort((a, b) => a.left - b.left);
    const groups: { from: number; to: number; ids: string[] }[] = [];
    sorted.forEach((tile) => {
      const group = groups[groups.length - 1];
      if (group != null && tile.left + unit - group.from <= width - unit) {
        group.to = tile.left + unit;
        group.ids.push(tile.id);
      } else {
        groups.push({ from: tile.left, to: tile.left + unit, ids: [tile.id] });
      }
    });
    /* The tiles of a group are placed in the middle of the visible part. */
    return groups.map((group) => ({
      left: Math.round(Math.max(0, Math.min(farthest, (group.from + group.to) / 2 - width / 2))),
      ids: group.ids,
    }));
  }

  /** Scrolls the strip to the given position (quickly, but visibly) and then runs the given action. */
  private scrollTo(left: number, then: () => void): void {
    const from = this.scroller.scrollLeft;
    const started = performance.now();
    if (!reducedMotion() && Math.abs(left - from) > 1) {
      const step = (now: number) => {
        const t = Math.min(1, (now - started) / SCROLL_MS);
        if (!this.alive || t >= 1) {
          return; /* The last step is done below, also if the page is not being drawn at the moment. */
        }
        const eased = t < 0.5 ? 2 * t * t : 1 - Math.pow(-2 * t + 2, 2) / 2;
        this.scroller.scrollLeft = from + (left - from) * eased;
        window.requestAnimationFrame(step);
      };
      window.requestAnimationFrame(step);
    }
    this.later(() => {
      this.scroller.scrollLeft = left;
      then();
    }, reducedMotion() ? 0 : SCROLL_MS + 20);
  }
}

/**
 * Displays a text in a box of a given size as large as it fits. If the text does not fit even with the smallest
 * font size that is comfortable to read, it is displayed with that size and scrolls slowly: it stays at the top for
 * a moment, moves up at reading speed, stays at the end for a moment and starts again.
 *
 * The reader can ask for a larger or smaller text ({@link setScale}): the size that was chosen for the box is then
 * multiplied by that factor, and a text that has become too large for the box scrolls as well.
 */
export class FitTextView {
  private readonly box: HTMLElement;
  private readonly text: HTMLElement;
  private observer: ResizeObserver | null = null;
  private animation: Animation | null = null;
  private current = '';
  private width = 0;
  private height = 0;
  private scale = 1;

  /** The smallest and the largest font size the reader can get by asking for a smaller or larger text, in pixels. */
  static readonly SCALED_MIN_PX = 9;
  static readonly SCALED_MAX_PX = 220;

  /**
   * @param host The element the text is displayed in. It needs a height (e.g., by CSS) for the text to be fitted to.
   */
  constructor(private readonly host: HTMLElement) {
    host.textContent = '';
    host.classList.add('rk-fit-host');
    this.box = element('div', 'rk-fit-box');
    this.text = element('p', 'rk-fit-text');
    this.box.appendChild(this.text);
    host.appendChild(this.box);
    if (typeof ResizeObserver !== 'undefined') {
      this.observer = new ResizeObserver(() => {
        if (this.host.clientWidth !== this.width || this.host.clientHeight !== this.height) {
          this.fit();
        }
      });
      this.observer.observe(host);
    }
  }

  /** Stops watching the size of the host and removes the text. */
  destroy(): void {
    this.observer?.disconnect();
    this.observer = null;
    this.animation?.cancel();
    this.animation = null;
    this.host.textContent = '';
  }

  /** Displays the given text. */
  update(text: string): void {
    const next = (text ?? '').trim();
    if (next === this.current) {
      return;
    }
    this.current = next;
    this.text.textContent = next;
    this.fit();
  }

  /**
   * Makes the text larger or smaller than the size that is chosen for the box.
   *
   * @param scale The factor the font size is multiplied by; 1 for the size that is chosen for the box.
   */
  setScale(scale: number): void {
    const next = isFinite(scale) && scale > 0 ? scale : 1;
    if (next === this.scale) {
      return;
    }
    this.scale = next;
    this.fit();
  }

  /** Chooses the font size, and whether the text scrolls. */
  private fit(): void {
    this.width = this.host.clientWidth;
    this.height = this.host.clientHeight;
    this.animation?.cancel();
    this.animation = null;
    this.box.style.overflowY = '';
    this.box.classList.remove('rk-fit-overflowing');
    if (this.height <= 0 || this.current.length === 0) {
      return;
    }

    /* The largest and the smallest font size depend on the height of the box. */
    const largest = Math.max(18, Math.min(72, this.height / 6));
    const smallest = Math.max(16, Math.min(largest, this.height / 13));
    const fits = (size: number) => {
      this.text.style.fontSize = `${size}px`;
      return this.text.scrollHeight <= this.height;
    };

    /* The size for the box: the largest one that fits or, for a text that is too long, the smallest comfortable one. */
    let size = largest;
    let fitting = fits(largest);
    if (!fitting) {
      size = smallest;
      fitting = fits(smallest);
      if (fitting) {
        /* Largest size between smallest and largest that fits (to half a pixel). */
        let low = smallest;
        let high = largest;
        while (high - low > 0.5) {
          const middle = (low + high) / 2;
          if (fits(middle)) {
            low = middle;
          } else {
            high = middle;
          }
        }
        size = low;
        fits(low);
      }
    }
    if (this.scale !== 1) {
      /* The reader wants it larger or smaller than that. */
      size = Math.max(FitTextView.SCALED_MIN_PX, Math.min(FitTextView.SCALED_MAX_PX, size * this.scale));
      fitting = fits(size);
    }
    if (fitting) {
      return;
    }

    /* Too long, or too large: scrolling at reading speed (about three lines of text in four seconds). */
    const overflow = this.text.scrollHeight - this.height;
    const lineHeight = parseFloat(window.getComputedStyle(this.text).lineHeight) || size * 1.4;
    const seconds = Math.max(4, (overflow / lineHeight) * 1.35);
    const pause = 3.5;
    const total = seconds + 2 * pause + 0.6;
    this.box.classList.add('rk-fit-overflowing');
    if (reducedMotion() || typeof this.text.animate !== 'function') {
      this.box.style.overflowY = 'auto'; /* No automatic scrolling: the text can be scrolled by hand. */
      return;
    }
    const end = `translateY(${-overflow}px)`;
    this.animation = this.text.animate(
      [
        { transform: 'translateY(0)', offset: 0 },
        { transform: 'translateY(0)', offset: pause / total },
        { transform: end, offset: (pause + seconds) / total },
        { transform: end, offset: (pause + seconds + pause) / total },
        { transform: 'translateY(0)', offset: 1 },
      ],
      { duration: total * 1000, iterations: Infinity, easing: 'linear' }
    );
  }
}
