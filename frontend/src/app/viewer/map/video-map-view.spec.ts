import { VideoMapInfo } from './video-map-geometry';
import { VideoMapSources, VideoMapSubmission, VideoMapView } from './video-map-view';

/** A map of 20 x 20 cells with two levels. */
const info: VideoMapInfo = {
  collectionId: 'c',
  version: 'v1',
  items: 400,
  columns: 20,
  rows: 20,
  cellWidth: 256,
  cellHeight: 144,
  width: 5120,
  height: 2880,
  tileSize: 512,
  levels: [
    { level: 0, width: 5120, height: 2880, tilesX: 10, tilesY: 6 },
    { level: 1, width: 2560, height: 1440, tilesX: 5, tilesY: 3 },
  ],
};

/** A map of 100 x 100 cells: large enough for a click to go closer. */
const large: VideoMapInfo = {
  collectionId: 'large',
  version: 'v1',
  items: 10000,
  columns: 100,
  rows: 100,
  cellWidth: 256,
  cellHeight: 144,
  width: 25600,
  height: 14400,
  tileSize: 512,
  levels: [
    { level: 0, width: 25600, height: 14400, tilesX: 50, tilesY: 29 },
    { level: 1, width: 12800, height: 7200, tilesX: 25, tilesY: 15 },
    { level: 2, width: 6400, height: 3600, tilesX: 13, tilesY: 8 },
    { level: 3, width: 3200, height: 1800, tilesX: 7, tilesY: 4 },
  ],
};

/** A small picture in one colour, in place of the images of the server. */
function picture(color: string): string {
  const canvas = document.createElement('canvas');
  canvas.width = 32;
  canvas.height = 18;
  const context = canvas.getContext('2d');
  context.fillStyle = color;
  context.fillRect(0, 0, 32, 18);
  return canvas.toDataURL('image/png');
}

const sleep = (milliseconds: number) => new Promise((resolve) => setTimeout(resolve, milliseconds));

describe('VideoMapView', () => {
  let host: HTMLElement;
  let view: VideoMapView;
  let requested: string[];
  let sources: VideoMapSources;

  const submission = (id: string, index: number | null, who = 'alpha1', status: VideoMapSubmission['status'] = 'INDETERMINATE'): VideoMapSubmission => ({
    id,
    index,
    status,
    who,
    item: index == null ? 'elsewhere' : `v_${index + 1}`,
    color: '#ff0000',
  });
  /** The texts of the elements that are shown (neither hidden themselves nor within something that is). */
  const text = (selector: string) =>
    Array.from(host.querySelectorAll<HTMLElement>(selector))
      .filter((e) => e.style.display !== 'none' && e.offsetParent !== null)
      .map((e) => e.innerText.replace(/\s+/g, ' ').trim());

  beforeEach(() => {
    host = document.createElement('div');
    host.style.cssText = 'position: fixed; left: 0; top: 0; width: 900px; height: 400px;';
    document.body.appendChild(host);
    requested = [];
    sources = {
      overview: (map) => {
        requested.push('overview' + (map.arrangement === 'COLOR' ? '@COLOR' : ''));
        return picture('#336699');
      },
      tile: (map, level, x, y) => {
        requested.push(`${level}/${x}/${y}` + (map.arrangement === 'COLOR' ? '@COLOR' : ''));
        return picture('#993366');
      },
    };
  });

  afterEach(() => {
    view?.destroy();
    view = null;
    host.remove();
  });

  it('builds its elements, and removes them when it is destroyed', () => {
    view = new VideoMapView(host, sources);
    expect(host.querySelector('.vm-root.vm-tilted canvas')).not.toBeNull();
    expect(host.querySelectorAll('.vm-legend-entry').length).toBe(4);
    expect(text('.vm-caption')).toEqual([]);
    expect(text('.vm-note')).toEqual([]);
    view.setCaption('collection · 400 videos');
    expect(text('.vm-caption')).toEqual(['collection · 400 videos']);
    view.destroy();
    view = null;
    expect(host.children.length).toBe(0);
  });

  it('says so if there is no map, or no way to draw it', () => {
    view = new VideoMapView(host, sources);
    if (!view.supported) {
      expect(text('.vm-message')[0]).toContain('WebGL 2');
      return;
    }
    expect(text('.vm-message')).toEqual([]);
    view.setMessage('There is no map yet.');
    expect(text('.vm-message')).toEqual(['There is no map yet.']);
    view.setMessage(null);
    expect(text('.vm-message')).toEqual([]);
  });

  it('shows the whole map at first: the first item at the bottom left, the last one at the top right', async () => {
    view = new VideoMapView(host, sources);
    view.setMap(info);
    await sleep(60);
    expect(view.zoom).toBeCloseTo(1, 9);
    const first = view.locate(0);
    const last = view.locate(399);
    expect(first.x).toBeLessThan(450);
    expect(first.y).toBeGreaterThan(300);
    expect(last.x).toBeGreaterThan(450);
    expect(last.y).toBeLessThan(100);
    expect(first.width).toBeGreaterThan(last.width); /* tilted: what is near is larger */
    expect(view.locate(400)).toBeNull();
    expect(view.locate(-1)).toBeNull();
    if (view.supported) {
      expect(requested).toEqual(['overview', 'overview']); /* the map itself and the small map */
    }
  });

  it('marks the submissions it is given and counts them', async () => {
    view = new VideoMapView(host, sources);
    view.setMap(info);
    view.setSubmissions([submission('a', 5), submission('b', 5, 'beta1'), submission('c', 77), submission('d', null), submission('e', 4000)], false);
    await sleep(60);
    expect(text('.vm-note')).toEqual(['3 submissions on 2 videos · 2 not on the map']);
    expect(host.querySelectorAll('.vm-point').length).toBe(0); /* marked, but not pointed out */
    expect(view.zoom).toBeCloseTo(1, 9);
    view.clearSubmissions();
    expect(text('.vm-note')).toEqual([]);
  });

  it('points out a new submission: flies there, names user and item, and returns', async () => {
    /* As large as the viewer on a screen in full HD, so that a close-up needs the full resolution. */
    host.style.width = '1900px';
    host.style.height = '700px';
    view = new VideoMapView(host, sources);
    if (!view.supported) {
      return; /* Nothing is drawn without WebGL. */
    }
    view.setMap(info);
    view.setSubmissions([submission('a', 5)], false);
    await sleep(60);
    view.setSubmissions([submission('a', 5), submission('b', 210, 'beta1')], true);
    await sleep(120);
    expect(text('.vm-label')).toEqual(['beta1 v_211']);
    expect(host.querySelector('.vm-point').classList.contains('vm-pending')).toBeTrue();
    await sleep(900);
    expect(view.zoom).toBeGreaterThan(1.5);
    const cell = view.locate(210);
    expect(cell.x).toBeCloseTo(950, 0); /* in the middle */
    expect(cell.width).toBeCloseTo(0.115 * 1900, 0);
    expect(host.querySelector('.vm-mini').classList.contains('vm-shown')).toBeTrue();
    expect(requested.some((r) => r.startsWith('0/'))).toBeTrue(); /* tiles of the full resolution */

    /* The verdict arrives while the submission is pointed out. */
    view.setSubmissions([submission('a', 5), submission('b', 210, 'beta1', 'CORRECT')], true);
    await sleep(80);
    expect(host.querySelector('.vm-point').classList.contains('vm-correct')).toBeTrue();
    expect(text('.vm-label')).toEqual(['beta1 v_211']);

    await sleep(3600);
    expect(view.zoom).toBeCloseTo(1, 6);
    expect(host.querySelectorAll('.vm-point').length).toBe(0);
    expect(text('.vm-note')).toEqual(['2 submissions on 2 videos']);
  }, 10000);

  it('leaves the name of the item out of the label where it has none', async () => {
    host.style.width = '1900px';
    host.style.height = '700px';
    view = new VideoMapView(host, sources);
    if (!view.supported) {
      return; /* Nothing is drawn without WebGL. */
    }
    view.setMap(info);
    view.setSubmissions([], false);
    view.setSubmissions([{ ...submission('a', 210, 'beta1'), item: null }, { ...submission('b', 210, 'alpha2'), item: null }], true);
    await sleep(150);
    expect(text('.vm-label')).toEqual(['beta1 alpha2']);
    expect(host.querySelectorAll('.vm-label .vm-item').length).toBe(0);
    expect(host.querySelectorAll('.vm-label .vm-who').length).toBe(2);
  });

  it('points out only the new submissions it is asked to point out', async () => {
    host.style.width = '1900px';
    host.style.height = '700px';
    view = new VideoMapView(host, sources);
    if (!view.supported) {
      return; /* Nothing is drawn without WebGL. */
    }
    view.setMap(info);
    view.setSubmissions([submission('a', 5, 'alpha1', 'WRONG')], false);
    /* What a task that has ended reveals: two wrong submissions and a correct one, of which only the correct one is pointed out. */
    view.setSubmissions(
      [submission('a', 5, 'alpha1', 'WRONG'), submission('b', 30, 'beta1', 'WRONG'), submission('c', 210, 'gamma1', 'CORRECT'), submission('d', 390, 'beta2', 'WRONG')],
      (s) => s.status === 'CORRECT'
    );
    await sleep(150);
    expect(text('.vm-label')).toEqual(['gamma1 v_211']);
    expect(text('.vm-note')).toEqual(['4 submissions on 4 videos']);
    await sleep(900);
    expect(view.zoom).toBeGreaterThan(1.5);
    expect(view.locate(210).x).toBeCloseTo(950, 0);
    /* A function that wants none of them points nothing out. */
    view.setSubmissions(
      [submission('a', 5, 'alpha1', 'WRONG'), submission('b', 30, 'beta1', 'WRONG'), submission('c', 210, 'gamma1', 'CORRECT'), submission('d', 390, 'beta2', 'WRONG'), submission('e', 100, 'beta2', 'WRONG')],
      () => false
    );
    await sleep(150);
    expect(text('.vm-label')).toEqual(['gamma1 v_211']);
  }, 10000);

  it('mentions the submissions that are held back until the task has ended', () => {
    view = new VideoMapView(host, sources);
    view.setMap(info);
    expect(text('.vm-note')).toEqual([]);
    view.setWithheld(1);
    expect(text('.vm-note')).toEqual(['1 submission is shown when the task has ended']);
    view.setWithheld(3);
    expect(text('.vm-note')).toEqual(['3 submissions are shown when the task has ended']);
    view.setSubmissions([submission('a', 5, 'alpha1', 'WRONG'), submission('b', 5, 'beta1', 'WRONG')], false);
    expect(text('.vm-note')).toEqual(['2 submissions on 1 video · 3 more when the task has ended']);
    view.setWithheld(0);
    expect(text('.vm-note')).toEqual(['2 submissions on 1 video']);
    view.setWithheld(2);
    view.clearSubmissions();
    expect(text('.vm-note')).toEqual([]);
    view.setWithheld(2);
    view.setMap({ ...info, version: 'v2' });
    expect(text('.vm-note')).toEqual([]);
    /* A map that people move with the mouse (in the management of the collection) has no such line. */
    view.destroy();
    view = new VideoMapView(host, sources, { tilted: false, interactive: true });
    view.setMap(info);
    view.setWithheld(2);
    expect(text('.vm-note')).toEqual([]);
  });

  it('goes closer to the region that is clicked on a large map, and back to the overview with the next click', async () => {
    host.style.width = '1900px';
    host.style.height = '700px';
    view = new VideoMapView(host, sources);
    if (!view.supported) {
      return; /* Nothing is drawn without WebGL. */
    }
    view.setMap(large);
    view.setCaption('large · 10,000 videos');
    await sleep(80);
    const root = host.querySelector('.vm-root');
    const canvas = host.querySelector('canvas');
    const bounds = canvas.getBoundingClientRect();
    const click = (x: number, y: number) => canvas.dispatchEvent(new MouseEvent('click', { clientX: bounds.left + x, clientY: bounds.top + y, bubbles: true }));
    expect(view.zoomable).toBeTrue();
    expect(view.zoomedIn).toBeFalse();
    expect(root.classList.contains('vm-click-closer')).toBeTrue();
    expect(text('.vm-caption')).toEqual(['large · 10,000 videos · click the map to go closer']);

    /* A click on a cell in the middle of the map. */
    const cell = 45 * 100 + 30;
    const before = view.locate(cell);
    click(before.x, before.y);
    expect(view.zoomedIn).toBeTrue();
    await sleep(1000);
    expect(view.zoom).toBeGreaterThan(4);
    const closer = view.locate(cell);
    expect(Math.abs(closer.x - 950)).toBeLessThan(before.width); /* The cell that was clicked is at the focus ... */
    expect(closer.width).toBeCloseTo(95, 0); /* ... a twentieth of the stage wide */
    expect(root.classList.contains('vm-click-back')).toBeTrue();
    expect(root.classList.contains('vm-click-closer')).toBeFalse();
    expect(text('.vm-caption')).toEqual(['large · 10,000 videos · click to return to the overview']);
    expect(host.querySelector('.vm-mini').classList.contains('vm-shown')).toBeTrue();
    expect(requested.some((r) => /^[01]\//.test(r))).toBeTrue(); /* sharper images for the region */

    /* What is submitted meanwhile is pointed out where it is, but the view stays. */
    const zoom = view.zoom;
    view.setSubmissions([], false);
    view.setSubmissions([submission('a', cell + 1, 'beta1'), submission('b', 9000, 'gamma1')], true);
    await sleep(700);
    expect(view.zoom).toBeCloseTo(zoom, 9);
    expect(text('.vm-label')).toEqual(['beta1 v_4532']);
    expect(text('.vm-note')).toEqual(['2 submissions on 2 videos']);

    /* The next click returns to the overview; the second click of a double click is not a click of its own. */
    click(300, 300);
    click(300, 300);
    expect(view.zoomedIn).toBeFalse();
    await sleep(1000);
    expect(view.zoom).toBeCloseTo(1, 6);
    expect(root.classList.contains('vm-click-closer')).toBeTrue();
    expect(host.querySelector('.vm-mini').classList.contains('vm-shown')).toBeFalse();

    /* Beside the map there is nothing to go closer to. */
    click(8, 20);
    await sleep(300);
    expect(view.zoomedIn).toBeFalse();
    expect(view.zoom).toBeCloseTo(1, 6);

    /* Submissions are flown to again. */
    view.setSubmissions([submission('a', cell + 1, 'beta1'), submission('b', 9000, 'gamma1'), submission('c', 2020, 'alpha2')], true);
    await sleep(900);
    expect(view.zoom).toBeGreaterThan(4);
    expect(view.zoomedIn).toBeFalse(); /* a close-up of the view itself, not one the user asked for */
  }, 12000);

  it('does not go closer on a map that is small enough to show its thumbnails as they are', async () => {
    host.style.width = '1900px';
    host.style.height = '700px';
    view = new VideoMapView(host, sources);
    view.setMap(info);
    view.setCaption('small · 400 videos');
    await sleep(80);
    const root = host.querySelector('.vm-root');
    const canvas = host.querySelector('canvas');
    const bounds = canvas.getBoundingClientRect();
    expect(view.zoomable).toBeFalse();
    canvas.dispatchEvent(new MouseEvent('click', { clientX: bounds.left + 950, clientY: bounds.top + 400, bubbles: true }));
    await sleep(400);
    expect(view.zoomedIn).toBeFalse();
    expect(view.zoom).toBeCloseTo(1, 9);
    expect(root.classList.contains('vm-click-closer')).toBeFalse();
    expect(root.classList.contains('vm-click-back')).toBeFalse();
    expect(text('.vm-caption')).toEqual(['small · 400 videos']);
  });

  it('goes closer with a click on a flat map, too, and tells a click from a drag', async () => {
    host.style.width = '1400px';
    host.style.height = '600px';
    view = new VideoMapView(host, sources, { tilted: false, interactive: true });
    if (!view.supported) {
      return; /* Nothing is drawn without WebGL. */
    }
    view.setMap(large);
    view.setCaption('large');
    await sleep(80);
    const canvas = host.querySelector('canvas');
    const bounds = canvas.getBoundingClientRect();
    const press = (x: number, y: number, moveX = 0, moveY = 0) => {
      const at = { clientX: Math.round(bounds.left + x), clientY: Math.round(bounds.top + y), bubbles: true, cancelable: true, button: 0, pointerId: 1 };
      canvas.dispatchEvent(new PointerEvent('pointerdown', at));
      if (moveX !== 0 || moveY !== 0) {
        canvas.dispatchEvent(new PointerEvent('pointermove', { ...at, clientX: at.clientX + moveX, clientY: at.clientY + moveY }));
      }
      canvas.dispatchEvent(new PointerEvent('pointerup', { ...at, clientX: at.clientX + moveX, clientY: at.clientY + moveY }));
    };
    expect(view.zoomable).toBeTrue();
    expect(text('.vm-caption')).toEqual(['large']); /* The instructions for the mouse are next to such a map, not on it. */

    const cell = 70 * 100 + 20;
    const before = view.locate(cell);
    press(before.x, before.y);
    expect(view.zoomedIn).toBeFalse(); /* on its way */
    await sleep(1000);
    expect(view.zoomedIn).toBeTrue();
    const closer = view.locate(cell);
    expect(closer.width).toBeCloseTo(70, 0); /* a twentieth of the stage */
    expect(Math.abs(closer.x - 700)).toBeLessThan(before.width + 1);
    expect(Math.abs(closer.y - 300)).toBeLessThan(before.width + 1);

    /* Dragging moves the map and is no click. */
    press(700, 300, 60, -20);
    await sleep(100);
    expect(view.zoomedIn).toBeTrue();
    expect(view.locate(cell).x).toBeCloseTo(closer.x + 60, 0);
    expect(view.locate(cell).width).toBeCloseTo(70, 0);

    /* A hand that trembles has not dragged: this is a click, back to the overview. */
    await sleep(400);
    press(500, 200, 2, 1);
    await sleep(1000);
    expect(view.zoomedIn).toBeFalse();
    expect(view.zoom).toBeCloseTo(1, 6);

    /* From a view the wheel has gone to, a click returns as well. */
    canvas.dispatchEvent(new WheelEvent('wheel', { clientX: bounds.left + 700, clientY: bounds.top + 300, deltaY: -600, bubbles: true, cancelable: true }));
    expect(view.zoomedIn).toBeTrue();
    await sleep(400);
    press(700, 300);
    await sleep(1000);
    expect(view.zoom).toBeCloseTo(1, 6);
  }, 12000);

  it('shows the same map in another arrangement as another map', async () => {
    view = new VideoMapView(host, sources);
    view.setMap({ ...info, arrangement: 'NAME' });
    view.setSubmissions([submission('a', 5)], false);
    expect(text('.vm-note')).toEqual(['1 submission on 1 video']);
    view.setMap({ ...info }); /* No arrangement is the order of the names. */
    expect(text('.vm-note')).toEqual(['1 submission on 1 video']);
    const before = requested.length;
    view.setMap({ ...info, arrangement: 'COLOR' });
    expect(text('.vm-note')).toEqual([]); /* The submissions have other places there; they are set again. */
    /* The images of the other arrangement are asked for (the overview for the map and for the small map in the corner). */
    expect(new Set(requested.slice(before))).toEqual(new Set(['overview@COLOR']));
    expect(new Set(requested.slice(0, before))).toEqual(new Set(['overview']));
    expect((host.querySelector('.vm-mini-image') as HTMLImageElement).src).toContain('data:image/png');
    view.setSubmissions([submission('a', 17)], false);
    view.setMap({ ...info, arrangement: 'COLOR' });
    expect(text('.vm-note')).toEqual(['1 submission on 1 video']);
  });

  it('keeps a map that is set again, and starts anew with another one', async () => {
    view = new VideoMapView(host, sources);
    view.setMap(info);
    view.setSubmissions([submission('a', 5)], false);
    view.setMap({ ...info });
    expect(text('.vm-note')).toEqual(['1 submission on 1 video']);
    view.setMap({ ...info, version: 'v2' });
    expect(text('.vm-note')).toEqual([]);
    view.setMap(null);
    expect(host.querySelector('.vm-root').classList.contains('vm-empty')).toBeTrue();
    expect(view.locate(0)).toBeNull();
  });

  it('lets the user move a flat map with the mouse and names the item under the pointer', async () => {
    view = new VideoMapView(host, sources, { tilted: false, interactive: true });
    view.setMap(info);
    view.setNames(Array.from({ length: 400 }, (_, i) => `video-${i + 1}`));
    await sleep(60);
    const canvas = host.querySelector('canvas');
    const bounds = canvas.getBoundingClientRect();
    expect(host.querySelector('.vm-root').classList.contains('vm-flat')).toBeTrue();
    expect(view.zoom).toBeCloseTo(1, 9);

    /* The pointer on the first item; the browser reports the position of the mouse in whole pixels. */
    const first = view.locate(0);
    const at = { clientX: Math.round(bounds.left + first.x), clientY: Math.round(bounds.top + first.y), bubbles: true, cancelable: true };
    const under = () => view.stage.unproject(view.view, at.clientX - bounds.left, at.clientY - bounds.top);
    canvas.dispatchEvent(new PointerEvent('pointermove', at));
    expect(text('.vm-tip')).toEqual(['video-1']);

    const before = under();
    canvas.dispatchEvent(new WheelEvent('wheel', { ...at, deltaY: -300 }));
    expect(view.zoom).toBeCloseTo(Math.exp(300 * 0.0016), 6);
    expect(under().x).toBeCloseTo(before.x, 6); /* The point of the map under the pointer stays where it is. */
    expect(under().y).toBeCloseTo(before.y, 6);
    const closer = view.locate(0);
    expect(closer.width).toBeGreaterThan(first.width * 1.5);
    expect(Math.abs(closer.x - first.x)).toBeLessThan(1);
    expect(Math.abs(closer.y - first.y)).toBeLessThan(1);

    canvas.dispatchEvent(new PointerEvent('pointerdown', { ...at, button: 0, pointerId: 1 }));
    canvas.dispatchEvent(new PointerEvent('pointermove', { ...at, clientX: at.clientX + 50, clientY: at.clientY - 30, pointerId: 1 }));
    canvas.dispatchEvent(new PointerEvent('pointerup', { ...at, pointerId: 1 }));
    const moved = view.locate(0);
    expect(moved.x).toBeCloseTo(closer.x + 50, 3);
    expect(moved.y).toBeCloseTo(closer.y - 30, 3);

    /* Not further away than a little beyond the overview, not closer than twice the full resolution. */
    canvas.dispatchEvent(new WheelEvent('wheel', { ...at, deltaY: 100000 }));
    expect(view.zoom).toBeCloseTo(0.8, 6);
    canvas.dispatchEvent(new WheelEvent('wheel', { ...at, deltaY: -100000 }));
    expect(view.view.k).toBeCloseTo(2, 6);

    canvas.dispatchEvent(new PointerEvent('pointerleave', at));
    expect(text('.vm-tip')).toEqual([]);
  });
});
