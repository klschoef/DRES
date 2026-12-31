/**
 * Draws the winner animation of the viewer (see task-winners-model.ts): a panel at the bottom of the window with one
 * bar per user or team. The panel comes in, the race runs, the final result stays for a few seconds, and the panel
 * leaves again.
 *
 * The view works on plain DOM elements and does not depend on Angular; its styles are in task-winners.scss (classes
 * starting with "tw-"). What is on display only depends on the time that has passed since play() was called, so the
 * clock can be replaced for tests.
 */
import {
  WinnerData,
  WinnerTimeline,
  entryStateAt,
  formatClock,
  orderAt,
  isFinal,
  pendingNote,
  points,
  raceLine,
  resultLine,
  scaleOf,
} from './task-winners-model';

/** How long the panel takes to come in before the race starts, in milliseconds. */
export const INTRO_MS = 400;
/** How long the final result stays on display. */
export const HOLD_MS = 5000;
/** How long the panel takes to leave. */
export const OUTRO_MS = 350;

/** The clock the animation runs by. */
export interface WinnersClock {
  /** The current time in milliseconds. */
  now(): number;
  /** Asks for the callback to be called before the next repaint; returns a handle to take the request back with. */
  requestFrame(callback: () => void): number;
  cancelFrame(handle: number): void;
  /** True, if the user prefers reduced motion: there is no race then, only its result. */
  reducedMotion(): boolean;
}

/** The clock of the browser. */
export function browserClock(): WinnersClock {
  return {
    now: () => performance.now(),
    requestFrame: (callback) => window.requestAnimationFrame(() => callback()),
    cancelFrame: (handle) => window.cancelAnimationFrame(handle),
    reducedMotion: () => typeof window.matchMedia === 'function' && window.matchMedia('(prefers-reduced-motion: reduce)').matches,
  };
}

/** Creates an element with a class and (optionally) a text. */
function element<K extends keyof HTMLElementTagNameMap>(tag: K, className: string, text?: string): HTMLElementTagNameMap[K] {
  const e = document.createElement(tag);
  e.className = className;
  if (text != null) {
    e.textContent = text;
  }
  return e;
}

/** A cup with two handles on a foot; drawn here, so that it does not depend on an icon font. */
function trophy(): SVGSVGElement {
  const namespace = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(namespace, 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('class', 'tw-trophy');
  svg.setAttribute('aria-hidden', 'true');
  const shapes: [string, Record<string, string>][] = [
    ['path', { d: 'M7 3h10v5.5a5 5 0 0 1-10 0z' }],
    ['path', { d: 'M7 5H4.2v1.6A3.2 3.2 0 0 0 7.4 9.8', fill: 'none', stroke: 'currentColor', 'stroke-width': '1.7', 'stroke-linecap': 'round' }],
    ['path', { d: 'M17 5h2.8v1.6a3.2 3.2 0 0 1-3.2 3.2', fill: 'none', stroke: 'currentColor', 'stroke-width': '1.7', 'stroke-linecap': 'round' }],
    ['rect', { x: '11', y: '13', width: '2', height: '4.2' }],
    ['rect', { x: '7.5', y: '17', width: '9', height: '2.6', rx: '0.8' }],
  ];
  for (const [tag, attributes] of shapes) {
    const shape = document.createElementNS(namespace, tag);
    Object.entries(attributes).forEach(([name, value]) => shape.setAttribute(name, value));
    svg.appendChild(shape);
  }
  return svg;
}

/** The elements of an entry. */
interface Row {
  root: HTMLElement;
  rank: HTMLElement;
  bar: HTMLElement;
  score: HTMLElement;
  correct: HTMLElement;
  wrong: HTMLElement;
}

/** What is on display at the moment. */
interface Show {
  data: WinnerData;
  timeline: WinnerTimeline;
  /** The score a bar of full length stands for. */
  scale: number;
  panel: HTMLElement;
  subtitle: HTMLElement;
  clock: HTMLElement;
  progress: HTMLElement;
  rows: Row[];
  /** The time at which the panel started to come in. */
  startedAt: number;
  /** The time since the start at which the panel starts to leave. */
  leaveAfter: number;
  onClose: (() => void) | null;
}

export class TaskWinnersView {
  private show: Show | null = null;
  private frame: number | null = null;

  /**
   * @param host The element the panel is added to. The panel places itself at the bottom of the window.
   * @param clock The clock to run by; the clock of the browser, unless a test brings its own.
   */
  constructor(private readonly host: HTMLElement, private readonly clock: WinnersClock = browserClock()) {}

  /** True, while the panel is on display (including the time it takes to leave). */
  get showing(): boolean {
    return this.show != null;
  }

  /**
   * Shows the animation from its start. An animation that is on display is replaced.
   *
   * @param data The task and its best users or teams. Without any of them, nothing is shown.
   * @param onClose Called once the panel has gone, however it went.
   */
  play(data: WinnerData, onClose?: () => void): void {
    this.remove();
    if (data == null || !(data.entries?.length > 0)) {
      onClose?.();
      return;
    }
    const timeline = new WinnerTimeline(data.entries, data.duration);

    const panel = element('section', 'tw-panel');
    panel.setAttribute('role', 'region');
    panel.setAttribute('aria-label', data.running === true ? `Current standings of task ${data.taskName}` : `Result of task ${data.taskName}`);
    panel.style.setProperty('--tw-rows', String(data.entries.length));
    if (!isFinal(data)) {
      /* Nobody is shown as the winner while the task is running or verdicts are missing. */
      panel.classList.add('tw-preliminary');
    }

    const head = element('div', 'tw-head');
    head.appendChild(trophy());
    const titles = element('div', 'tw-titles');
    titles.appendChild(element('div', 'tw-title', data.taskName));
    const subtitle = element('div', 'tw-subtitle');
    subtitle.setAttribute('aria-live', 'polite');
    titles.appendChild(subtitle);
    head.appendChild(titles);
    const note = pendingNote(data);
    if (note != null) {
      head.appendChild(element('div', 'tw-note', note));
    }
    const clock = element('div', 'tw-clock');
    clock.setAttribute('aria-hidden', 'true');
    head.appendChild(clock);
    const close = element('button', 'tw-close', '×');
    close.type = 'button';
    close.title = 'Close';
    close.setAttribute('aria-label', 'Close');
    close.addEventListener('click', () => this.close());
    head.appendChild(close);
    panel.appendChild(head);

    const line = element('div', 'tw-timeline');
    const progress = element('div', 'tw-timeline-fill');
    line.appendChild(progress);
    panel.appendChild(line);

    const list = element('div', 'tw-rows');
    const rows = data.entries.map((entry) => {
      const root = element('div', 'tw-row');
      const rank = element('span', 'tw-rank');
      const logo = element('img', 'tw-logo');
      logo.alt = '';
      logo.addEventListener('error', () => (logo.style.visibility = 'hidden'));
      if (entry.logoUrl) {
        logo.src = entry.logoUrl;
      } else {
        logo.style.visibility = 'hidden';
      }
      const name = element('span', 'tw-name', entry.name);
      name.title = entry.name;
      const track = element('div', 'tw-track');
      const bar = element('div', 'tw-bar');
      if (entry.color) {
        bar.style.backgroundColor = entry.color;
      }
      track.appendChild(bar);
      const score = element('span', 'tw-score', '0');
      const counts = element('span', 'tw-counts');
      const correct = element('span', 'tw-count tw-correct', '0');
      correct.title = 'Correct submissions';
      const wrong = element('span', 'tw-count tw-wrong', '0');
      wrong.title = 'Wrong submissions';
      counts.append(correct, wrong);
      root.append(rank, logo, name, track, score, counts);
      list.appendChild(root);
      return { root, rank, bar, score, correct, wrong };
    });
    panel.appendChild(list);

    const now = this.clock.now();
    const raceEnd = INTRO_MS + timeline.length;
    this.show = {
      data,
      timeline,
      scale: scaleOf(data.entries),
      panel,
      subtitle,
      clock,
      progress,
      rows,
      /* Without motion, the panel shows the result from the start. */
      startedAt: this.clock.reducedMotion() ? now - raceEnd : now,
      leaveAfter: raceEnd + HOLD_MS,
      onClose: onClose ?? null,
    };
    this.host.appendChild(panel);
    this.draw();
    this.frame = this.clock.requestFrame(() => this.tick());
  }

  /**
   * Takes the panel off the display.
   *
   * @param immediately True to remove it at once (e.g., because the next task starts); otherwise, it leaves as it
   * does at the end of the animation.
   */
  close(immediately = false): void {
    if (this.show == null) {
      return;
    }
    if (immediately) {
      this.remove();
      return;
    }
    this.show.leaveAfter = Math.min(this.show.leaveAfter, this.clock.now() - this.show.startedAt);
    this.draw();
  }

  /** Removes the panel and stops the animation. */
  destroy(): void {
    this.remove();
  }

  /** Called before every repaint while the panel is on display. */
  private tick(): void {
    this.frame = null;
    const show = this.show;
    if (show == null) {
      return;
    }
    if (this.clock.now() - show.startedAt >= show.leaveAfter + OUTRO_MS) {
      this.remove();
      return;
    }
    this.draw();
    this.frame = this.clock.requestFrame(() => this.tick());
  }

  /** Brings the panel to what it shows at the current time. */
  private draw(): void {
    const show = this.show;
    if (show == null) {
      return;
    }
    const { data, timeline, panel } = show;
    const elapsed = this.clock.now() - show.startedAt;
    const moment = Math.max(0, elapsed - INTRO_MS);
    const final = moment >= timeline.length;

    panel.classList.toggle('tw-final', final);
    panel.classList.toggle('tw-out', elapsed >= show.leaveAfter);
    write(show.subtitle, final ? resultLine(data) : raceLine(data));
    const time = timeline.timeAt(moment);
    write(show.clock, `${formatClock(time)} / ${formatClock(timeline.end)}`);
    style(show.progress, 'width', `${percent(timeline.end > 0 ? time / timeline.end : 1)}%`);

    const order = orderAt(data.entries, timeline, moment);
    const first = data.entries[0].rank;
    data.entries.forEach((entry, index) => {
      const row = show.rows[index];
      const state = entryStateAt(entry, timeline, moment);
      const position = order.indexOf(index);
      row.root.classList.toggle('tw-entered', state.entered);
      /* An entry that is not shown yet waits where it will come in: below the ones that are shown. */
      style(row.root, '--tw-position', String(position >= 0 ? position : order.length));
      const rank = !state.entered ? '' : String(final ? entry.rank : position + 1);
      write(row.rank, rank);
      attribute(row.rank, 'data-rank', rank);
      row.root.classList.toggle('tw-first', final && entry.rank === first);
      style(row.bar, 'width', `${percent(state.value / show.scale)}%`);
      write(row.score, String(points(state.value)));
      write(row.correct, String(state.correct));
      write(row.wrong, String(state.wrong));
    });
  }

  private remove(): void {
    if (this.frame != null) {
      this.clock.cancelFrame(this.frame);
      this.frame = null;
    }
    const show = this.show;
    if (show == null) {
      return;
    }
    this.show = null;
    show.panel.remove();
    show.onClose?.();
  }
}

/** A share as a percentage between 0 and 100, with two decimals. */
function percent(share: number): number {
  return Math.round(Math.min(1, Math.max(0, Number.isFinite(share) ? share : 0)) * 10000) / 100;
}

/** Sets the text of an element, if it is not what the element says already. */
function write(e: HTMLElement, text: string): void {
  if (e.textContent !== text) {
    e.textContent = text;
  }
}

/** Sets a style property of an element, if it does not have that value already. */
function style(e: HTMLElement, property: string, value: string): void {
  if (e.style.getPropertyValue(property) !== value) {
    e.style.setProperty(property, value);
  }
}

/** Sets an attribute of an element, if it does not have that value already. */
function attribute(e: HTMLElement, name: string, value: string): void {
  if (e.getAttribute(name) !== value) {
    e.setAttribute(name, value);
  }
}
