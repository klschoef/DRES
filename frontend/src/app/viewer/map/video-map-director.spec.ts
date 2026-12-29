import { MAP_TIMING, MapDirector, MapPing } from './video-map-director';
import { cellRect, MapProjection, regionView, VideoMapInfo } from './video-map-geometry';

/** A map of 100 x 100 cells. */
const info: VideoMapInfo = {
  collectionId: 'c',
  version: 'v1',
  items: 10000,
  columns: 100,
  rows: 100,
  cellWidth: 256,
  cellHeight: 144,
  width: 25600,
  height: 14400,
  tileSize: 512,
  levels: [],
};

describe('MapDirector', () => {
  let projection: MapProjection;
  let director: MapDirector;
  let now: number;
  let counter: number;

  const at = (column: number, row: number) => row * 100 + column;
  const ping = (index: number, who = 'alpha1'): MapPing => ({ id: `s${++counter}`, index, status: 'INDETERMINATE', who, item: `v_${index}`, color: '#ff0000' });

  /** Lets the given time pass, in steps of a frame, and returns what the last step said. */
  const run = (milliseconds: number) => {
    let result = director.step(now);
    const end = now + milliseconds;
    while (now < end) {
      now = Math.min(end, now + 16);
      result = director.step(now);
    }
    return result;
  };

  /** True if the view shows the whole map. */
  const atRest = () => Math.abs(director.camera.k - projection.k0) < 1e-9 && Math.abs(director.camera.x - info.width / 2) < 1e-6;

  /** Where the given cell is on the stage. */
  const onStage = (index: number) => {
    const cell = cellRect(info, index);
    return projection.project(director.camera, cell.x + cell.width / 2, cell.y + cell.height / 2);
  };

  beforeEach(() => {
    projection = new MapProjection(info.width, info.height, true);
    projection.layout(1900, 700, 12);
    director = new MapDirector(info, projection, () => 220);
    now = 1000;
    counter = 0;
  });

  it('rests at the overview while nothing happens', () => {
    const step = run(5000);
    expect(atRest()).toBeTrue();
    expect(step.moving).toBeFalse();
    expect(step.wake).toBeNull();
    expect(director.highlights).toEqual([]);
    expect(director.away).toBeFalse();
  });

  it('flies to a submission, stays and returns', () => {
    const cell = at(70, 20);
    director.add([ping(cell)], now);
    let step = director.step(now);

    /* The submission is pointed out at once, so that one sees where the flight goes. */
    expect(step.moving).toBeTrue();
    expect(director.highlights.length).toBe(1);
    expect(director.highlights[0].labelled).toBeTrue();
    expect(director.highlights[0].since).toBe(1000);
    expect(director.away).toBeTrue();

    /* After the flight the cell is large, in the middle and in the lower half of the stage. */
    step = run(850);
    expect(step.moving).toBeFalse();
    const point = onStage(cell);
    expect(point.x).toBeCloseTo(950, 3);
    expect(point.scale * info.cellWidth).toBeCloseTo(220, 3);
    expect(point.y).toBeGreaterThan(350);
    expect(step.wake).not.toBeNull();
    expect(step.wake - now).toBeLessThanOrEqual(MAP_TIMING.hold);

    /* It stays for a moment ... */
    run(MAP_TIMING.hold - 300);
    expect(director.away).toBeTrue();
    expect(onStage(cell).x).toBeCloseTo(950, 3);

    /* ... and returns; the submission stays pointed out for a while after the view is back. */
    run(400);
    expect(director.away).toBeFalse();
    run(900);
    expect(atRest()).toBeTrue();
    expect(director.highlights.length).toBe(1);
    expect(isFinite(director.highlights[0].until)).toBeTrue();
    run(MAP_TIMING.afterglow + 100);
    expect(director.highlights).toEqual([]);
    expect(director.step(now).wake).toBeNull();
  });

  it('shows submissions that are close to each other in one close-up', () => {
    director.add([ping(at(40, 40), 'alpha1'), ping(at(43, 42), 'beta1'), ping(at(90, 5), 'gamma1')], now);
    director.step(now);
    expect(director.highlights.map((h) => h.who)).toEqual(['alpha1', 'beta1']); /* The third one is somewhere else and waits. */
    run(850);
    for (const index of [at(40, 40), at(43, 42)]) {
      const point = onStage(index);
      expect(point.x).toBeGreaterThan(100);
      expect(point.x).toBeLessThan(1800);
      expect(point.y).toBeGreaterThan(50);
      expect(point.y).toBeLessThan(680);
    }
    const far = onStage(at(90, 5));
    expect(far.x < 0 || far.x > 1900 || far.y < 0 || far.y > 700).toBeTrue();

    /* With another place waiting, the stay is short and the view flies on without returning to the overview. */
    run(MAP_TIMING.hurriedHold + 50);
    expect(director.highlights.map((h) => h.who)).toEqual(['alpha1', 'beta1', 'gamma1']);
    expect(atRest()).toBeFalse();
    run(900);
    const next = onStage(at(90, 5));
    expect(next.x).toBeCloseTo(950, 3);
    expect(next.scale * info.cellWidth).toBeCloseTo(220, 3);
    /* The first two fade while the third is shown. */
    run(MAP_TIMING.afterglow);
    expect(director.highlights.map((h) => h.who)).toEqual(['gamma1']);
  });

  it('takes in a further submission at the place it is at and stays longer', () => {
    director.add([ping(at(40, 40), 'alpha1')], now);
    run(850);
    const before = { ...director.camera };
    run(MAP_TIMING.hold - 400);
    director.add([ping(at(41, 40), 'beta1')], now);
    director.step(now);
    expect(director.highlights.map((h) => h.who)).toEqual(['alpha1', 'beta1']);
    expect(director.camera).toEqual(before); /* without moving */
    run(450);
    expect(director.away).toBeTrue(); /* The first stay would be over by now. */
    run(MAP_TIMING.extension);
    expect(director.away).toBeFalse();

    /* However many follow, a stay has an end. */
    director = new MapDirector(info, projection, () => 220);
    director.add([ping(at(40, 40))], now);
    run(850);
    const arrived = now;
    while (director.away && now - arrived < 10000) {
      director.add([ping(at(40, 40))], now);
      run(700); /* slower than what would make the view stay at the overview */
    }
    expect(now - arrived).toBeLessThan(MAP_TIMING.longestHold + 1500);
  });

  it('stays at the overview when there are more submissions than it could go to', () => {
    /* Five within a second, all over the map. */
    for (let i = 0; i < 5; i++) {
      director.add([ping(at(10 + i * 18, 10 + i * 18))], now);
      run(200);
    }
    expect(director.busy).toBeTrue();
    run(900);
    expect(atRest()).toBeTrue();
    /* Further ones are pointed out from the overview, at once. */
    director.add([ping(at(5, 95)), ping(at(95, 5))], now);
    const step = director.step(now);
    expect(step.moving).toBeFalse();
    expect(director.highlights.filter((h) => h.since === now).length).toBe(2);
    expect(director.highlights.every((h) => isFinite(h.until))).toBeTrue();
    expect(atRest()).toBeTrue();

    /* Not all of them are named. */
    for (let i = 0; i < 12; i++) {
      director.add([ping(at(i * 7, 50))], now);
    }
    director.step(now);
    expect(director.highlights.filter((h) => h.labelled).length).toBeLessThanOrEqual(MAP_TIMING.labels);
    expect(director.highlights.length).toBeGreaterThan(MAP_TIMING.labels);

    /* When it has become quiet again, the view goes to the next submission. */
    run(MAP_TIMING.rateWindow + MAP_TIMING.flash + 200);
    expect(director.busy).toBeFalse();
    expect(director.highlights).toEqual([]);
    director.add([ping(at(50, 50))], now);
    expect(director.step(now).moving).toBeTrue();
    run(850);
    expect(onStage(at(50, 50)).scale * info.cellWidth).toBeCloseTo(220, 3);
  });

  it('gives up the close-ups when too many places are waiting', () => {
    /* Six places at once: more than the view will work through one after the other. */
    director.add([0, 1, 2, 3, 4, 5].map((i) => ping(at(5 + i * 17, 5 + i * 17))), now);
    director.step(now);
    expect(director.busy).toBeTrue();
    expect(director.highlights.length).toBe(6);
    expect(director.highlights.every((h) => isFinite(h.until))).toBeTrue();
    run(1000);
    expect(atRest()).toBeTrue();
  });

  it('does not move on a map that shows everything large enough', () => {
    const small: VideoMapInfo = { ...info, items: 12, columns: 4, rows: 3, width: 1024, height: 432 };
    const stage = new MapProjection(small.width, small.height, true);
    stage.layout(1900, 700, 12);
    director = new MapDirector(small, stage, () => 220);
    director.add([{ id: 'a', index: 5, status: 'CORRECT', who: 'alpha1', item: 'v_5', color: null }], now);
    director.step(now);
    run(100);
    expect(director.camera).toEqual(stage.rest());
    expect(director.highlights.length).toBe(1);
    run(MAP_TIMING.hold + MAP_TIMING.afterglow + 300);
    expect(director.highlights).toEqual([]);
    expect(director.camera).toEqual(stage.rest());
  });

  it('forgets everything on request and returns to the overview', () => {
    director.add([ping(at(40, 40)), ping(at(90, 90))], now);
    run(850);
    expect(atRest()).toBeFalse();
    director.clear(now);
    expect(director.highlights).toEqual([]);
    run(1000);
    expect(atRest()).toBeTrue();
    expect(director.away).toBeFalse();
    expect(director.step(now).wake).toBeNull();
  });

  it('returns to the overview at once when the stage changes its size', () => {
    director.add([ping(at(40, 40))], now);
    run(850);
    projection.layout(1200, 500, 12);
    director.relayout(now);
    expect(director.camera).toEqual(projection.rest());
    expect(director.away).toBeFalse();
    expect(director.highlights.length).toBe(1); /* still pointed out, from the overview */
    run(MAP_TIMING.afterglow + 100);
    expect(director.highlights).toEqual([]);
  });

  it('stays where the user has put it until it is let go, and points out submissions from there', () => {
    const cell = cellRect(info, at(30, 60));
    const target = regionView(info, projection, cell.x + cell.width / 2, cell.y + cell.height / 2, 95);
    expect(target).not.toBeNull();
    expect(director.holding).toBeFalse();
    director.hold(target, now);
    expect(director.holding).toBeTrue();
    expect(director.destination).toEqual(target);
    let step = run(900);
    expect(director.camera).toEqual(target);
    expect(step.moving).toBeFalse();
    expect(step.wake).toBeNull(); /* Nothing to wait for: the view stays for as long as the user wants. */
    expect(director.away).toBeFalse();

    /* A submission next to the place and one far away: both are pointed out, the view does not move. */
    director.add([ping(at(31, 60), 'near'), ping(at(90, 5), 'far')], now);
    step = run(100);
    expect(director.camera).toEqual(target);
    expect(step.moving).toBeFalse();
    expect(director.highlights.map((h) => h.who)).toEqual(['near', 'far']);
    expect(director.highlights.every((h) => h.labelled && isFinite(h.until))).toBeTrue();
    expect(onStage(at(31, 60)).x).toBeGreaterThan(0);
    expect(onStage(at(31, 60)).x).toBeLessThan(1900);
    run(MAP_TIMING.flash + 100);
    expect(director.highlights).toEqual([]);
    expect(director.camera).toEqual(target);

    /* Many at once change nothing about that. */
    director.add(Array.from({ length: 12 }, (_, i) => ping(at(5 + i * 7, 20))), now);
    run(200);
    expect(director.camera).toEqual(target);
    expect(director.highlights.length).toBe(12);
    expect(director.highlights.filter((h) => h.labelled).length).toBe(MAP_TIMING.labels);
    run(10000);
    expect(director.camera).toEqual(target);
    expect(director.holding).toBeTrue();

    /* Let go, the view returns to the overview and goes to the next submission again. */
    director.letGo(now);
    expect(director.holding).toBeFalse();
    run(1000);
    expect(atRest()).toBeTrue();
    director.add([ping(at(70, 70))], now);
    run(850);
    expect(director.away).toBeTrue();
    expect(atRest()).toBeFalse();
    director.letGo(now); /* Nothing is held: nothing happens. */
    expect(director.away).toBeTrue();
  });

  it('takes the view over from a close-up, and gives it up when everything is forgotten or the stage changes', () => {
    /* On its way to a submission, the user clicks elsewhere. */
    director.add([ping(at(40, 40))], now);
    run(400);
    expect(director.away).toBeTrue();
    const target = regionView(info, projection, 20000, 3000, 95);
    director.hold(target, now);
    expect(director.away).toBeFalse();
    run(1000);
    expect(director.camera).toEqual(target);
    expect(director.highlights.length).toBe(1); /* The submission is still pointed out for a while ... */
    run(MAP_TIMING.afterglow + 100);
    expect(director.highlights).toEqual([]); /* ... and then no longer. */

    director.clear(now);
    expect(director.holding).toBeFalse();
    run(1000);
    expect(atRest()).toBeTrue();

    director.hold(target, now);
    run(1000);
    projection.layout(1200, 500, 12);
    director.relayout(now);
    expect(director.holding).toBeFalse();
    expect(director.camera).toEqual(projection.rest());
  });

  it('changes the verdict of a submission that is pointed out', () => {
    const submission = ping(at(40, 40));
    director.add([submission], now);
    director.step(now);
    director.update(submission.id, 'CORRECT');
    expect(director.highlights[0].status).toBe('CORRECT');
  });
});
