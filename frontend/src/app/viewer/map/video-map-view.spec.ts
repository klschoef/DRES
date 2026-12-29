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
  const text = (selector: string) => Array.from(host.querySelectorAll<HTMLElement>(selector)).filter((e) => e.style.display !== 'none').map((e) => e.innerText.replace(/\s+/g, ' ').trim());

  beforeEach(() => {
    host = document.createElement('div');
    host.style.cssText = 'position: fixed; left: 0; top: 0; width: 900px; height: 400px;';
    document.body.appendChild(host);
    requested = [];
    sources = {
      overview: () => {
        requested.push('overview');
        return picture('#336699');
      },
      tile: (_, level, x, y) => {
        requested.push(`${level}/${x}/${y}`);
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
