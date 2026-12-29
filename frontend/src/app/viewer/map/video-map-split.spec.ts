import { VideoMapSplit } from './video-map-split';

describe('VideoMapSplit', () => {
  describe('the remembered share', () => {
    it('is a number between 0 and 1', () => {
      expect(VideoMapSplit.parseShare('0.4056')).toBe(0.4056);
      expect(VideoMapSplit.parseShare(' 0.2 ')).toBe(0.2);
    });

    it('is nothing if it is anything else', () => {
      [null, undefined, '', '  ', 'x', '0', '1', '-0.2', '1.5', 'NaN', 'Infinity'].forEach((value) => expect(VideoMapSplit.parseShare(value)).toBeNull());
    });
  });

  describe('the limits', () => {
    it('leave the map its smallest height: what the task gains, the map loses', () => {
      /* A window of 1000 pixels, the map begins at 500: it is 486 high and can lose 226. */
      expect(VideoMapSplit.limits(240, 500, 1000)).toEqual({ min: 60, max: 466 });
    });

    it('do not let the task grow when the map has its smallest height already', () => {
      expect(VideoMapSplit.limits(240, 726, 1000)).toEqual({ min: 60, max: 240 });
      /* The map is smaller than that (a small window): the task has to give some of its height back. */
      expect(VideoMapSplit.limits(240, 800, 1000)).toEqual({ min: 60, max: 166 });
    });

    it('never ask for less than the smallest height of the task', () => {
      expect(VideoMapSplit.limits(100, 900, 1000)).toEqual({ min: 60, max: 60 });
    });

    it('share the room among the things a task displays one below the other', () => {
      expect(VideoMapSplit.limits(200, 500, 1000, 2)).toEqual({ min: 60, max: 313 });
    });

    it('are a share of the window while there is no map to measure', () => {
      expect(VideoMapSplit.limits(240, null, 1000)).toEqual({ min: 60, max: 600 });
    });

    it('are kept', () => {
      const limits = { min: 60, max: 466 };
      expect(VideoMapSplit.clamp(300.4, limits)).toBe(300);
      expect(VideoMapSplit.clamp(10, limits)).toBe(60);
      expect(VideoMapSplit.clamp(4000, limits)).toBe(466);
      expect(VideoMapSplit.clamp(100, { min: 60, max: 20 })).toBe(60);
    });
  });

  describe('in the viewer', () => {
    let container: HTMLElement;
    let handle: HTMLElement;
    let fitArea: HTMLElement;
    let preview: HTMLElement;
    let map: HTMLElement;
    let split: VideoMapSplit;
    let changes: number;
    let frames: FrameRequestCallback[];
    let stored: Map<string, string>;
    let storage: Pick<Storage, 'getItem' | 'setItem' | 'removeItem'>;
    /** The height of the window of the viewer in these tests (the window of the test runner is a small one). */
    let WINDOW: number;

    /** The limits for the height the task has now. */
    const limits = () => VideoMapSplit.limits(fitArea.offsetHeight, map.getBoundingClientRect().top + window.scrollY, WINDOW);
    const pointer = (type: string, y: number, id = 1, button = 0) =>
      handle.dispatchEvent(new PointerEvent(type, { pointerId: id, clientY: y, button, bubbles: true, cancelable: true }));
    const key = (name: string, init: KeyboardEventInit = {}) => {
      const event = new KeyboardEvent('keydown', { key: name, bubbles: true, cancelable: true, ...init });
      handle.dispatchEvent(event);
      return event;
    };
    const flush = () => frames.splice(0).forEach((frame) => frame(0));
    const create = () => (split = new VideoMapSplit(container, handle, { onChange: () => changes++, storage, windowHeight: () => WINDOW }));

    beforeEach(() => {
      /* The task with its title and the box of its text, the divider, the map: as in the viewer, with the styles that matter. */
      container = document.createElement('div');
      container.className = 'grid vm-mode';
      container.innerHTML = `
        <app-task-viewer style="display: block">
          <div class="task-preview" style="padding: 10px 25px 12px 25px; box-sizing: border-box; min-height: var(--vm-task-pane, 0px)">
            <h2 style="margin: 0 0 6px 0; height: 32px; line-height: 32px; font-size: 20px">kist-1</h2>
            <div class="rk-fit-area" style="height: var(--vm-task-height, 150px)"></div>
          </div>
        </app-task-viewer>
        <div class="vm-divider" tabindex="0" style="height: 16px"></div>
        <div class="vm-host" style="height: 300px"></div>`;
      document.body.insertBefore(container, document.body.firstChild);
      handle = container.querySelector('.vm-divider');
      fitArea = container.querySelector('.rk-fit-area');
      preview = container.querySelector('.task-preview');
      map = container.querySelector('.vm-host');
      WINDOW = 1000;
      changes = 0;
      frames = [];
      spyOn(window, 'requestAnimationFrame').and.callFake((callback: FrameRequestCallback) => frames.push(callback));
      spyOn(window, 'cancelAnimationFrame').and.callFake(() => frames.splice(0));
      stored = new Map<string, string>();
      storage = {
        getItem: (name: string) => stored.get(name) ?? null,
        setItem: (name: string, value: string) => void stored.set(name, value),
        removeItem: (name: string) => void stored.delete(name),
      };
    });

    afterEach(() => {
      split?.destroy();
      split = null;
      container.remove();
    });

    it('leaves the height of the task alone until the divider is moved', () => {
      create();
      expect(split.taskHeight).toBeNull();
      expect(container.classList.contains('vm-sized')).toBeFalse();
      expect(fitArea.offsetHeight).toBe(150);
      expect(changes).toBe(0);
      expect(handle.hasAttribute('aria-valuenow')).toBeFalse();
    });

    it('gives the task the height it is dragged to, at most once per frame', () => {
      create();
      pointer('pointerdown', 400);
      expect(handle.classList.contains('vm-dragging')).toBeTrue();
      pointer('pointermove', 420);
      pointer('pointermove', 450);
      expect(fitArea.offsetHeight).toBe(150); /* Not before the next frame. */
      expect(frames.length).toBe(1);
      flush();
      expect(fitArea.offsetHeight).toBe(200);
      expect(split.taskHeight).toBe(200);
      expect(container.classList.contains('vm-sized')).toBeTrue();
      expect(container.style.getPropertyValue('--vm-task-height')).toBe('200px');
      expect(changes).toBe(1);
      expect(handle.getAttribute('aria-valuenow')).toBe('200');

      pointer('pointermove', 380);
      flush();
      expect(fitArea.offsetHeight).toBe(130);
      expect(changes).toBe(2);
      pointer('pointerup', 380);
      expect(handle.classList.contains('vm-dragging')).toBeFalse();
      expect(split.taskHeight).toBe(130);
    });

    it('takes the place where the pointer is released, also without another frame', () => {
      create();
      pointer('pointerdown', 400);
      pointer('pointermove', 440);
      pointer('pointerup', 440);
      expect(fitArea.offsetHeight).toBe(190);
      flush();
      expect(fitArea.offsetHeight).toBe(190);
      expect(changes).toBe(1);
    });

    it('does not let the task become smaller than its smallest height, or the map smaller than its own', () => {
      create();
      const before = limits();
      pointer('pointerdown', 400);
      pointer('pointermove', -2000);
      flush();
      expect(fitArea.offsetHeight).toBe(VideoMapSplit.MIN_TASK);
      pointer('pointermove', 9000);
      flush();
      expect(fitArea.offsetHeight).toBe(before.max);
      pointer('pointerup', 9000);
    });

    it('changes nothing on a click that does not move it', () => {
      create();
      pointer('pointerdown', 400);
      pointer('pointerup', 400);
      flush();
      expect(split.taskHeight).toBeNull();
      expect(container.classList.contains('vm-sized')).toBeFalse();
      expect(stored.size).toBe(0);
      expect(changes).toBe(0);
    });

    it('ignores other buttons of the mouse and other pointers', () => {
      create();
      pointer('pointerdown', 400, 1, 2);
      pointer('pointermove', 480);
      flush();
      expect(split.taskHeight).toBeNull();

      pointer('pointerdown', 400, 1);
      pointer('pointermove', 480, 7);
      pointer('pointerup', 480, 7);
      flush();
      expect(split.taskHeight).toBeNull();
      expect(handle.classList.contains('vm-dragging')).toBeTrue();
      pointer('pointercancel', 400, 1);
      expect(handle.classList.contains('vm-dragging')).toBeFalse();
    });

    it('remembers the height as a share of the height of the window', () => {
      create();
      pointer('pointerdown', 400);
      pointer('pointermove', 450);
      expect(stored.size).toBe(0); /* Not while it is dragged. */
      pointer('pointerup', 450);
      expect(Number(stored.get(VideoMapSplit.KEY))).toBeCloseTo(200 / WINDOW, 3);
    });

    it('gives the task the remembered share again', () => {
      const height = Math.min(limits().max, 180);
      stored.set(VideoMapSplit.KEY, (height / WINDOW).toFixed(4));
      create();
      expect(Math.abs(fitArea.offsetHeight - height)).toBeLessThanOrEqual(1);
      expect(container.classList.contains('vm-sized')).toBeTrue();
      expect(changes).toBe(1);
    });

    it('keeps a remembered share within the limits of this window', () => {
      stored.set(VideoMapSplit.KEY, '0.98');
      const before = limits();
      create();
      expect(fitArea.offsetHeight).toBe(before.max);
      /* What is remembered stays: it suits a larger window. */
      expect(stored.get(VideoMapSplit.KEY)).toBe('0.98');
    });

    it('follows the size of the window with the remembered share', () => {
      create();
      split.setHeight(400);
      /* The window becomes twice as high (the viewer moves to a larger screen, say): so does the task. */
      WINDOW = 2000;
      window.dispatchEvent(new Event('resize'));
      expect(fitArea.offsetHeight).toBe(800);
      /* And when it becomes too small for that share (200 of 500 pixels), the map keeps its smallest height. */
      WINDOW = 500;
      window.dispatchEvent(new Event('resize'));
      expect(fitArea.offsetHeight).toBe(150);
      expect(map.getBoundingClientRect().top + window.scrollY + VideoMapSplit.MAP_MARGIN + VideoMapSplit.MIN_MAP).toBe(500);
      /* What is remembered is the share that was chosen. */
      expect(stored.get(VideoMapSplit.KEY)).toBe('0.4000');
    });

    it('is moved by the arrow keys, Page Up and Page Down, Home and End', () => {
      create();
      expect(key('ArrowDown').defaultPrevented).toBeTrue();
      expect(fitArea.offsetHeight).toBe(150 + VideoMapSplit.STEP);
      key('ArrowUp');
      key('ArrowUp');
      expect(fitArea.offsetHeight).toBe(150 - VideoMapSplit.STEP);
      key('PageDown');
      expect(fitArea.offsetHeight).toBe(Math.min(limits().max, 150 + 3 * VideoMapSplit.STEP));
      key('PageUp');
      key('PageUp');
      expect(fitArea.offsetHeight).toBe(VideoMapSplit.MIN_TASK);
      key('End');
      const largest = fitArea.offsetHeight;
      expect(largest).toBeGreaterThan(VideoMapSplit.MIN_TASK);
      key('ArrowDown');
      expect(fitArea.offsetHeight).toBe(largest);
      key('Home');
      expect(fitArea.offsetHeight).toBe(VideoMapSplit.MIN_TASK);
      expect(Number(stored.get(VideoMapSplit.KEY))).toBeCloseTo(VideoMapSplit.MIN_TASK / WINDOW, 3);
    });

    it('leaves other keys, and keys with Ctrl, Alt or the command key, to the browser', () => {
      create();
      expect(key('a').defaultPrevented).toBeFalse();
      expect(key('Tab').defaultPrevented).toBeFalse();
      expect(key('ArrowDown', { ctrlKey: true }).defaultPrevented).toBeFalse();
      expect(key('ArrowDown', { altKey: true }).defaultPrevented).toBeFalse();
      expect(key('ArrowDown', { metaKey: true }).defaultPrevented).toBeFalse();
      expect(split.taskHeight).toBeNull();
    });

    it('goes back to the automatic height with a double click or Enter', () => {
      create();
      split.setHeight(200);
      expect(stored.has(VideoMapSplit.KEY)).toBeTrue();
      handle.dispatchEvent(new MouseEvent('dblclick', { bubbles: true }));
      expect(split.taskHeight).toBeNull();
      expect(fitArea.offsetHeight).toBe(150);
      expect(container.classList.contains('vm-sized')).toBeFalse();
      expect(container.style.getPropertyValue('--vm-task-height')).toBe('');
      expect(stored.has(VideoMapSplit.KEY)).toBeFalse();
      expect(handle.getAttribute('aria-valuetext')).toBe('Automatic height');

      split.setHeight(200);
      const before = changes;
      expect(key('Enter').defaultPrevented).toBeTrue();
      expect(split.taskHeight).toBeNull();
      expect(changes).toBe(before + 1);
      /* The window can change its size now without the old height coming back. */
      window.dispatchEvent(new Event('resize'));
      expect(split.taskHeight).toBeNull();
    });

    it('keeps the task open while it displays nothing but its title', () => {
      create();
      split.setHeight(200);
      const withText = preview.offsetHeight;
      expect(withText).toBe(200 + 10 + 32 + 6 + 12);
      /* The task is over, the next one has not begun: only the title is left. */
      fitArea.style.display = 'none';
      expect(preview.offsetHeight).toBe(withText);
      /* From there, the divider moves as before. */
      key('ArrowDown');
      expect(preview.offsetHeight).toBe(withText + VideoMapSplit.STEP);
      fitArea.style.display = '';
      expect(fitArea.offsetHeight).toBe(200 + VideoMapSplit.STEP);
      expect(preview.offsetHeight).toBe(withText + VideoMapSplit.STEP);
    });

    it('sets the height of a video or an image of the task as well', () => {
      fitArea.style.display = 'none';
      const video = document.createElement('video');
      video.style.cssText = 'display: block; width: 200px; height: var(--vm-task-height, 180px)';
      preview.appendChild(video);
      create();
      pointer('pointerdown', 400);
      pointer('pointermove', 430);
      pointer('pointerup', 430);
      expect(video.offsetHeight).toBe(210);
    });

    it('works without a storage, and with one that refuses', () => {
      split = new VideoMapSplit(container, handle, { windowHeight: () => WINDOW });
      split.setHeight(200);
      expect(fitArea.offsetHeight).toBe(200);
      split.reset();
      split.destroy();

      const refusing = {
        getItem: () => { throw new Error('denied'); },
        setItem: () => { throw new Error('denied'); },
        removeItem: () => { throw new Error('denied'); },
      };
      split = new VideoMapSplit(container, handle, { storage: refusing as any, windowHeight: () => WINDOW });
      split.setHeight(200);
      expect(fitArea.offsetHeight).toBe(200);
      split.reset();
      expect(split.taskHeight).toBeNull();
    });

    it('lets go of everything when it is destroyed', () => {
      create();
      split.setHeight(200);
      split.destroy();
      expect(container.classList.contains('vm-sized')).toBeFalse();
      expect(container.style.getPropertyValue('--vm-task-height')).toBe('');
      expect(container.style.getPropertyValue('--vm-task-pane')).toBe('');
      expect(fitArea.offsetHeight).toBe(150);
      /* What was remembered is still there for the next time the map is shown. */
      expect(stored.has(VideoMapSplit.KEY)).toBeTrue();
      const before = changes;
      key('ArrowDown');
      pointer('pointerdown', 400);
      pointer('pointermove', 480);
      pointer('pointerup', 480);
      window.dispatchEvent(new Event('resize'));
      expect(fitArea.offsetHeight).toBe(150);
      expect(changes).toBe(before);
      split = null;
    });
  });
});
