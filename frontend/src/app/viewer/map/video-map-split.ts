/**
 * The divider between the task and the map of the viewer, while it shows the map: dragged up or down, it gives the
 * task less or more of the height of the window, and the map the rest.
 *
 * What is set is the height of what the task displays below its title: the box of its text, its video or its image
 * (see video-map.scss, .vm-sized). Until the divider is moved, and after a double click on it, that height is chosen
 * automatically, as it is without the divider. The browser remembers the height as a share of the height of its
 * window, so that it suits a window of another size as well.
 *
 * The divider can also be moved with the keyboard: the arrow keys by a small step, Page Up and Page Down by a large
 * one, Home and End to the smallest and largest height, Enter back to the automatic height.
 */
export interface VideoMapSplitOptions {
  /** Called whenever the height of the task has changed, so that the map can take the rest of the window. */
  onChange?: () => void;
  /** Where the height is remembered; none, to not remember it. */
  storage?: Pick<Storage, 'getItem' | 'setItem' | 'removeItem'> | null;
  /** The height of the window in pixels; that of the window of the browser, unless stated. */
  windowHeight?: () => number;
}

/** The smallest and largest height the task can be given, in pixels. */
export interface VideoMapSplitLimits {
  min: number;
  max: number;
}

export class VideoMapSplit {
  /** Where the browser remembers the height of the task, as a share of the height of the window. */
  static readonly KEY = 'dres.viewer.map.task-height';

  /** The task keeps at least this height below its title, in pixels. */
  static readonly MIN_TASK = 60;

  /** The map keeps at least this height, in pixels. */
  static readonly MIN_MAP = 260;

  /** The map ends this far above the lower edge of the window, in pixels (see VideoMapComponent). */
  static readonly MAP_MARGIN = 14;

  /** How far an arrow key moves the divider, in pixels; Page Up and Page Down move it four times as far. */
  static readonly STEP = 24;

  /** The height of the title of the task with the padding around it, until it can be measured, in pixels. */
  static readonly TITLE = 58;

  /** The height of the task in pixels; null while it is chosen automatically. */
  private height: number | null = null;

  /** The remembered share of the height of the window; null while the height is chosen automatically. */
  private share: number | null = null;

  /** The height of the title of the task with the padding around it, as last measured. */
  private title = VideoMapSplit.TITLE;

  /** While the divider is dragged: where the pointer was pressed, the height then, and the limits. */
  private drag: { pointer: number; y: number; height: number; limits: VideoMapSplitLimits; next: number | null; frame: number | null } | null = null;

  private readonly onPointerDown = (event: PointerEvent) => this.pointerDown(event);
  private readonly onPointerMove = (event: PointerEvent) => this.pointerMove(event);
  private readonly onPointerUp = (event: PointerEvent) => this.pointerUp(event);
  private readonly onKeyDown = (event: KeyboardEvent) => this.keyDown(event);
  private readonly onDoubleClick = () => this.reset();
  private readonly onResize = () => this.restore();

  /**
   * @param container The element of the viewer that contains the task and the map (it has the class vm-mode).
   * @param handle The divider.
   */
  constructor(private readonly container: HTMLElement, private readonly handle: HTMLElement, private readonly options: VideoMapSplitOptions = {}) {
    handle.addEventListener('pointerdown', this.onPointerDown);
    handle.addEventListener('pointermove', this.onPointerMove);
    handle.addEventListener('pointerup', this.onPointerUp);
    handle.addEventListener('pointercancel', this.onPointerUp);
    handle.addEventListener('keydown', this.onKeyDown);
    handle.addEventListener('dblclick', this.onDoubleClick);
    window.addEventListener('resize', this.onResize);
    this.share = VideoMapSplit.parseShare(this.read());
    this.restore();
  }

  /** The height the task has been given, in pixels; null while it is chosen automatically. */
  get taskHeight(): number | null {
    return this.height;
  }

  private windowHeight(): number {
    return this.options.windowHeight != null ? this.options.windowHeight() : window.innerHeight;
  }

  /** A remembered value as a share of the height of the window; null, if it is none. */
  static parseShare(value: string | null | undefined): number | null {
    const share = value != null && value.trim().length > 0 ? Number(value) : NaN;
    return Number.isFinite(share) && share > 0 && share < 1 ? share : null;
  }

  /** The given height within the given limits; the smallest height wins, should the limits contradict each other. */
  static clamp(height: number, limits: VideoMapSplitLimits): number {
    return Math.round(Math.max(limits.min, Math.min(Math.max(limits.min, limits.max), height)));
  }

  /**
   * The limits for the height of the task.
   *
   * @param current The height the task has now, in pixels.
   * @param mapTop Where the map begins now, in pixels from the top of the page; null, if there is no map to measure.
   * @param windowHeight The height of the window in pixels.
   * @param parts How many things the task displays one below the other (a text and a video, say): each of them gets the height.
   */
  static limits(current: number, mapTop: number | null, windowHeight: number, parts = 1): VideoMapSplitLimits {
    if (mapTop == null) {
      return { min: VideoMapSplit.MIN_TASK, max: Math.max(VideoMapSplit.MIN_TASK, Math.round(windowHeight * 0.6)) };
    }
    /* Whatever the task gains, the map loses; the map ends at the lower edge of the window. */
    const spare = windowHeight - mapTop - VideoMapSplit.MAP_MARGIN - VideoMapSplit.MIN_MAP;
    return { min: VideoMapSplit.MIN_TASK, max: Math.max(VideoMapSplit.MIN_TASK, Math.round(current + spare / Math.max(1, parts))) };
  }

  /** Gives the task the given height (within the limits) and remembers it. */
  setHeight(height: number): void {
    this.apply(VideoMapSplit.clamp(height, this.limits()));
    this.remember();
  }

  /** Lets the height of the task be chosen automatically again. */
  reset(): void {
    this.cancelFrame();
    this.drag = null;
    this.handle.classList.remove('vm-dragging');
    this.share = null;
    this.clear();
    try {
      this.options.storage?.removeItem(VideoMapSplit.KEY);
    } catch (e) {
      /* Nothing to forget, then. */
    }
    this.options.onChange?.();
  }

  /** Detaches the divider: the height of the task is chosen automatically again (what is remembered stays). */
  destroy(): void {
    this.cancelFrame();
    this.drag = null;
    this.handle.removeEventListener('pointerdown', this.onPointerDown);
    this.handle.removeEventListener('pointermove', this.onPointerMove);
    this.handle.removeEventListener('pointerup', this.onPointerUp);
    this.handle.removeEventListener('pointercancel', this.onPointerUp);
    this.handle.removeEventListener('keydown', this.onKeyDown);
    this.handle.removeEventListener('dblclick', this.onDoubleClick);
    window.removeEventListener('resize', this.onResize);
    this.clear();
  }

  /** Gives the task the remembered share of the height of the window (also after the size of the window has changed). */
  restore(): void {
    if (this.share == null || this.drag != null) {
      return;
    }
    this.apply(VideoMapSplit.clamp(this.share * this.windowHeight(), this.limits()));
  }

  /** What the task displays below its title: the box of its text, its video, its image (a task can have several of them). */
  private contents(): HTMLElement[] {
    const candidates = Array.from(this.container.querySelectorAll<HTMLElement>('app-task-viewer .rk-fit-area, app-task-viewer video, app-task-viewer img.image'));
    return candidates.filter((element) => element.offsetHeight > 0);
  }

  /** The height the task has now below its title, in pixels. */
  private current(): number {
    const content = this.contents()[0];
    const preview = this.container.querySelector<HTMLElement>('app-task-viewer .task-preview');
    if (content != null) {
      if (preview != null) {
        /* What the task has above its content, and its padding below: its title with the padding around it. */
        const above = content.getBoundingClientRect().top - preview.getBoundingClientRect().top;
        const below = parseFloat(window.getComputedStyle(preview).paddingBottom);
        if (above >= 0 && isFinite(above)) {
          this.title = Math.round(above + (isFinite(below) ? below : 0));
        }
      }
      return content.offsetHeight;
    }
    return preview != null ? Math.max(0, preview.offsetHeight - this.title) : 0;
  }

  private limits(): VideoMapSplitLimits {
    const map = this.container.querySelector<HTMLElement>('.vm-host');
    const top = map != null ? map.getBoundingClientRect().top + window.scrollY : null;
    return VideoMapSplit.limits(this.current(), top, this.windowHeight(), Math.max(1, this.contents().length));
  }

  private apply(height: number): void {
    this.height = height;
    this.container.classList.add('vm-sized');
    this.container.style.setProperty('--vm-task-height', `${height}px`);
    /* The task keeps this height also while it displays nothing but its title, so that the divider stays where it is. */
    this.container.style.setProperty('--vm-task-pane', `${height + this.title}px`);
    this.handle.setAttribute('aria-valuenow', String(height));
    this.handle.setAttribute('aria-valuetext', `Task ${height} pixels high`);
    this.options.onChange?.();
  }

  private clear(): void {
    this.height = null;
    this.container.classList.remove('vm-sized');
    this.container.style.removeProperty('--vm-task-height');
    this.container.style.removeProperty('--vm-task-pane');
    this.handle.removeAttribute('aria-valuenow');
    this.handle.setAttribute('aria-valuetext', 'Automatic height');
  }

  private read(): string | null {
    try {
      return this.options.storage?.getItem(VideoMapSplit.KEY) ?? null;
    } catch (e) {
      return null;
    }
  }

  private remember(): void {
    if (this.height == null || !(this.windowHeight() > 0)) {
      return;
    }
    this.share = Math.min(0.99, Math.max(0.01, this.height / this.windowHeight()));
    try {
      this.options.storage?.setItem(VideoMapSplit.KEY, this.share.toFixed(4));
    } catch (e) {
      /* Not remembered, then. */
    }
  }

  private pointerDown(event: PointerEvent): void {
    if (event.button != null && event.button !== 0) {
      return;
    }
    event.preventDefault();
    /* Before the limits: measuring them needs the height the task has now. */
    const height = this.current();
    this.drag = { pointer: event.pointerId, y: event.clientY, height, limits: this.limits(), next: null, frame: null };
    this.handle.classList.add('vm-dragging');
    try {
      this.handle.setPointerCapture?.(event.pointerId);
    } catch (e) {
      /* The events still arrive while the pointer is on the divider. */
    }
    this.handle.focus?.({ preventScroll: true });
  }

  private pointerMove(event: PointerEvent): void {
    const drag = this.drag;
    if (drag == null || event.pointerId !== drag.pointer) {
      return;
    }
    event.preventDefault();
    drag.next = VideoMapSplit.clamp(drag.height + (event.clientY - drag.y), drag.limits);
    /* At most once per frame: the map lays itself out anew with every change. */
    if (drag.frame == null) {
      drag.frame = window.requestAnimationFrame(() => {
        drag.frame = null;
        if (this.drag === drag && drag.next != null && drag.next !== this.height) {
          this.apply(drag.next);
        }
      });
    }
  }

  private pointerUp(event: PointerEvent): void {
    const drag = this.drag;
    if (drag == null || event.pointerId !== drag.pointer) {
      return;
    }
    this.cancelFrame();
    this.drag = null;
    this.handle.classList.remove('vm-dragging');
    try {
      this.handle.releasePointerCapture?.(event.pointerId);
    } catch (e) {
      /* It was not captured. */
    }
    if (drag.next != null) {
      /* A click that did not move the divider changes nothing. */
      if (drag.next !== this.height) {
        this.apply(drag.next);
      }
      this.remember();
    }
  }

  private cancelFrame(): void {
    if (this.drag?.frame != null) {
      window.cancelAnimationFrame(this.drag.frame);
      this.drag.frame = null;
    }
  }

  private keyDown(event: KeyboardEvent): void {
    if (event.altKey || event.ctrlKey || event.metaKey) {
      return;
    }
    const limits = () => this.limits();
    let next: number | null = null;
    switch (event.key) {
      case 'ArrowDown':
        next = this.current() + VideoMapSplit.STEP;
        break;
      case 'ArrowUp':
        next = this.current() - VideoMapSplit.STEP;
        break;
      case 'PageDown':
        next = this.current() + 4 * VideoMapSplit.STEP;
        break;
      case 'PageUp':
        next = this.current() - 4 * VideoMapSplit.STEP;
        break;
      case 'Home':
        next = limits().min;
        break;
      case 'End':
        next = limits().max;
        break;
      case 'Enter':
        event.preventDefault();
        this.reset();
        return;
      default:
        return;
    }
    event.preventDefault();
    this.apply(VideoMapSplit.clamp(next, limits()));
    this.remember();
  }
}
