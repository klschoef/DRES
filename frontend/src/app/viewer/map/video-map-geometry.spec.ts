import {
  boundsOf,
  cellAt,
  cellRect,
  easeInOut,
  groupCells,
  MapCamera,
  MapProjection,
  planFlight,
  REGION_GAIN,
  regionPixels,
  regionView,
  tilesFor,
  VideoMapInfo,
} from './video-map-geometry';

/** A map like the server describes it: one cell per item, a pyramid of levels down to an overview of at most 4096 pixels. */
function mapOf(items: number, cellWidth = 256, cellHeight = 144, tileSize = 512): VideoMapInfo {
  const columns = Math.max(1, Math.ceil(Math.sqrt(items)));
  const rows = Math.max(1, Math.ceil(items / columns));
  const levels = [];
  let width = columns * cellWidth;
  let height = rows * cellHeight;
  for (let level = 0; ; level++) {
    levels.push({ level, width, height, tilesX: Math.ceil(width / tileSize), tilesY: Math.ceil(height / tileSize) });
    if (width <= 4096 && height <= 4096) {
      break;
    }
    width = Math.ceil(width / 2);
    height = Math.ceil(height / 2);
  }
  return { collectionId: 'c', version: 'v1', items, columns, rows, cellWidth, cellHeight, width: columns * cellWidth, height: rows * cellHeight, tileSize, levels };
}

describe('the cells of the video map', () => {
  const info = mapOf(10); /* 4 columns, 3 rows; two items in the top row */

  it('puts the first item at the bottom left and the last one in the top row', () => {
    expect(cellRect(info, 0)).toEqual({ x: 0, y: 288, width: 256, height: 144 });
    expect(cellRect(info, 3)).toEqual({ x: 768, y: 288, width: 256, height: 144 });
    expect(cellRect(info, 4)).toEqual({ x: 0, y: 144, width: 256, height: 144 });
    expect(cellRect(info, 9)).toEqual({ x: 256, y: 0, width: 256, height: 144 });
  });

  it('finds the item at a point of the map', () => {
    for (let index = 0; index < info.items; index++) {
      const cell = cellRect(info, index);
      expect(cellAt(info, cell.x + 1, cell.y + 1)).toBe(index);
      expect(cellAt(info, cell.x + cell.width - 1, cell.y + cell.height - 1)).toBe(index);
    }
    expect(cellAt(info, 600, 10)).toBeNull(); /* The end of the top row is empty. */
    expect(cellAt(info, -1, 10)).toBeNull();
    expect(cellAt(info, 10, info.height)).toBeNull();
    expect(cellAt(info, info.width, 10)).toBeNull();
  });

  it('gives the rectangle around several cells', () => {
    expect(boundsOf(info, [0])).toEqual({ x: 0, y: 288, width: 256, height: 144 });
    expect(boundsOf(info, [0, 5])).toEqual({ x: 0, y: 144, width: 512, height: 288 });
    expect(boundsOf(info, [9, 3])).toEqual({ x: 256, y: 0, width: 768, height: 432 });
  });

  it('groups cells that fit into one close-up', () => {
    const big = mapOf(10000); /* 100 columns */
    const at = (column: number, row: number) => row * 100 + column;
    /* The first cell is always in the group; further ones only while the group stays small. */
    expect(groupCells(big, [at(10, 10)], 6, 4)).toEqual([0]);
    expect(groupCells(big, [at(10, 10), at(15, 13)], 6, 4)).toEqual([0, 1]);
    expect(groupCells(big, [at(10, 10), at(16, 10)], 6, 4)).toEqual([0]); /* seven columns */
    expect(groupCells(big, [at(10, 10), at(10, 14)], 6, 4)).toEqual([0]); /* five rows */
    expect(groupCells(big, [at(10, 10), at(90, 90), at(12, 11), at(7, 10), at(4, 10)], 6, 4)).toEqual([0, 2, 3]);
    expect(groupCells(big, [], 6, 4)).toEqual([]);
  });
});

describe('the projection of the video map', () => {
  it('shows a flat map as large as fits, in the middle of the stage', () => {
    const projection = new MapProjection(4000, 2000, false);
    projection.layout(1000, 800, 0);
    expect(projection.k0).toBeCloseTo(0.25, 6);
    const rest = projection.rest();
    const topLeft = projection.project(rest, 0, 0);
    const bottomRight = projection.project(rest, 4000, 2000);
    expect(topLeft.x).toBeCloseTo(0, 4);
    expect(topLeft.y).toBeCloseTo(150, 4);
    expect(bottomRight.x).toBeCloseTo(1000, 4);
    expect(bottomRight.y).toBeCloseTo(650, 4);
    expect(topLeft.scale).toBeCloseTo(0.25, 6);

    /* A stage that is wide and low is limited by its height. */
    projection.layout(3000, 500, 0);
    expect(projection.k0).toBeCloseTo(0.25, 6);
    expect(projection.project(projection.rest(), 0, 0).x).toBeCloseTo(1000, 4);
  });

  it('does not enlarge a small map by more than half', () => {
    const flat = new MapProjection(512, 288, false);
    flat.layout(1600, 900, 0);
    expect(flat.k0).toBeCloseTo(1.5, 6);
    expect(flat.project(flat.rest(), 0, 0).x).toBeCloseTo(800 - 384, 4);
    expect(flat.project(flat.rest(), 512, 288).y).toBeCloseTo(450 + 216, 4);

    const tilted = new MapProjection(512, 288, true);
    tilted.layout(1600, 900, 0);
    expect(tilted.k0).toBeCloseTo(1.5, 6);
    const rest = tilted.rest();
    expect(tilted.project(rest, 0, 288).x).toBeCloseTo(800 - 384, 4);
    expect(tilted.project(rest, 512, 288).x).toBeCloseTo(800 + 384, 4);
    /* In the middle of the height. */
    expect(tilted.project(rest, 0, 0).y + tilted.project(rest, 0, 288).y).toBeCloseTo(900, 4);
  });

  it('tilts the map so that all of it fits, wide at the front and narrow at the back', () => {
    const projection = new MapProjection(4000, 2250, true); /* 16:9 */
    projection.layout(1600, 600, 0);
    const rest = projection.rest();
    const frontLeft = projection.project(rest, 0, 2250);
    const frontRight = projection.project(rest, 4000, 2250);
    const backLeft = projection.project(rest, 0, 0);
    const backRight = projection.project(rest, 4000, 0);

    /* The front edge at the bottom of the stage, in its whole width. */
    expect(frontLeft.x).toBeCloseTo(0, 3);
    expect(frontRight.x).toBeCloseTo(1600, 3);
    expect(frontLeft.y).toBeCloseTo(600, 3);
    /* The back edge at the top, shorter. */
    expect(backLeft.y).toBeCloseTo(0, 3);
    expect(backRight.y).toBeCloseTo(0, 3);
    expect(backRight.x - backLeft.x).toBeCloseTo(1600 * 0.6, 3);
    expect((backLeft.x + backRight.x) / 2).toBeCloseTo(800, 3);
    /* What is further away is smaller. */
    expect(backLeft.scale).toBeCloseTo(frontLeft.scale * 0.6, 6);
    const middle = projection.project(rest, 2000, 1125);
    expect(middle.scale).toBeLessThan(frontLeft.scale);
    expect(middle.scale).toBeGreaterThan(backLeft.scale);
    /* The middle of the map is drawn above the middle of the stage: the far half takes less room than the near half. */
    expect(middle.y).toBeLessThan(300);
  });

  it('keeps the tilt within limits on stages that are very high or very low', () => {
    const high = new MapProjection(4000, 2250, true);
    high.layout(1000, 2000, 0);
    expect(high.cos).toBeCloseTo(Math.cos((45 * Math.PI) / 180), 6);
    const top = high.project(high.rest(), 2000, 0).y;
    const bottom = high.project(high.rest(), 2000, 2250).y;
    expect(top).toBeGreaterThan(0);
    expect(bottom).toBeLessThan(2000);
    expect(top + (2000 - bottom) - 2 * top).toBeCloseTo(0, 3); /* in the middle */

    const low = new MapProjection(4000, 2250, true);
    low.layout(2000, 200, 0);
    expect(low.cos).toBeCloseTo(Math.cos((72 * Math.PI) / 180), 6);
    const rest = low.rest();
    expect(low.project(rest, 0, 0).y).toBeCloseTo(0, 3);
    expect(low.project(rest, 0, 2250).y).toBeCloseTo(200, 3);
    expect(low.project(rest, 0, 2250).x).toBeGreaterThan(0); /* narrower than the stage */
    expect(low.project(rest, 0, 2250).x + low.project(rest, 4000, 2250).x).toBeCloseTo(2000, 3);
  });

  it('finds the point of the map at a point of the stage', () => {
    for (const tilted of [false, true]) {
      const projection = new MapProjection(40000, 22000, tilted);
      projection.layout(1900, 700, 12);
      const cameras: MapCamera[] = [projection.rest(), projection.closeUp({ x: 12000, y: 3000, width: 256, height: 144 }, 256, 220), { x: 300, y: 21000, k: 0.7, f: 150 }];
      for (const camera of cameras) {
        let checked = 0;
        for (const [x, y] of [[20000, 11000], [12128, 3072], [0, 0], [40000, 22000], [35000, 500], [300, 21000], [camera.x, camera.y]]) {
          const screen = projection.project(camera, x, y);
          if (!(screen.scale > 0)) {
            continue; /* Behind the viewer (in a close-up of a tilted map, what is far in front): not on the stage at all. */
          }
          const back = projection.unproject(camera, screen.x, screen.y);
          expect(back).not.toBeNull();
          expect(back.x).toBeCloseTo(x, 3);
          expect(back.y).toBeCloseTo(y, 3);
          checked++;
        }
        expect(checked).toBeGreaterThanOrEqual(tilted ? 3 : 7);
      }
    }
  });

  it('shows a cell at the wanted size in a close-up, and all cells of a group', () => {
    const info = mapOf(27000);
    const projection = new MapProjection(info.width, info.height, true);
    projection.layout(1900, 700, 12);
    const cell = cellRect(info, 13567);
    const camera = projection.closeUp(cell, info.cellWidth, 220);
    const center = projection.project(camera, cell.x + cell.width / 2, cell.y + cell.height / 2);
    expect(center.x).toBeCloseTo(950, 3);
    expect(center.scale * info.cellWidth).toBeCloseTo(220, 3);
    expect(center.y).toBeGreaterThan(350); /* in the lower half, where the map is near */
    expect(center.y).toBeLessThan(700);

    /* A group of six by four cells is shown less close, but entirely. */
    const group = boundsOf(info, [5000, 5000 + 5 + 3 * info.columns]);
    const wide = projection.closeUp(group, info.cellWidth, 220);
    expect(wide.k).toBeLessThanOrEqual(camera.k);
    for (const [x, y] of [[group.x, group.y], [group.x + group.width, group.y], [group.x, group.y + group.height], [group.x + group.width, group.y + group.height]]) {
      const point = projection.project(wide, x, y);
      expect(point.x).toBeGreaterThan(0);
      expect(point.x).toBeLessThan(1900);
      expect(point.y).toBeGreaterThan(0);
      expect(point.y).toBeLessThan(700);
    }

    /* Never further away than the overview. */
    const small = mapOf(12);
    const stage = new MapProjection(small.width, small.height, true);
    stage.layout(1900, 700, 12);
    expect(stage.closeUp(cellRect(small, 3), small.cellWidth, 220).k).toBeGreaterThanOrEqual(stage.k0);
  });

  it('describes the part of the map that is visible', () => {
    const projection = new MapProjection(40000, 22000, true);
    projection.layout(1900, 700, 0);
    const camera = projection.closeUp({ x: 20000, y: 11000, width: 256, height: 144 }, 256, 220);
    const [topLeft, topRight, bottomRight, bottomLeft] = projection.visible(camera);
    /* A trapezoid: wider at the top, where the map is further away; symmetric about the view. */
    expect(topRight.x - topLeft.x).toBeGreaterThan(bottomRight.x - bottomLeft.x);
    expect(topLeft.y).toBeLessThan(bottomLeft.y);
    expect((topLeft.x + topRight.x) / 2).toBeCloseTo(camera.x, 3);
    expect((bottomLeft.x + bottomRight.x) / 2).toBeCloseTo(camera.x, 3);
    /* Its corners are the corners of the stage. */
    expect(projection.project(camera, topLeft.x, topLeft.y).x).toBeCloseTo(0, 3);
    expect(projection.project(camera, topRight.x, topRight.y).x).toBeCloseTo(1900, 3);
    expect(projection.project(camera, topRight.x, topRight.y).y).toBeCloseTo(0, 3);
    expect(projection.project(camera, bottomLeft.x, bottomLeft.y).y).toBeCloseTo(700, 3);
  });

  it('still describes what is visible when the stage reaches above the horizon', () => {
    const projection = new MapProjection(4000, 2250, true);
    projection.layout(600, 3000, 0); /* very high: the map is a strip in the middle, the horizon is on the stage */
    const corners = projection.visible(projection.rest());
    for (const corner of corners) {
      expect(isFinite(corner.x) && isFinite(corner.y)).toBeTrue();
    }
    expect(corners[0].y).toBeLessThan(0); /* far behind the back edge of the map */
  });
});

describe('the view of a region of the video map, for a click', () => {
  const stage = (info: VideoMapInfo, tilted: boolean, width = 1900, height = 700) => {
    const projection = new MapProjection(info.width, info.height, tilted);
    projection.layout(width, height, tilted ? 12 : 8);
    return projection;
  };

  it('makes a cell a twentieth of the stage wide, within limits', () => {
    expect(regionPixels(1900)).toBeCloseTo(95, 6);
    expect(regionPixels(600)).toBe(64);
    expect(regionPixels(4000)).toBe(120);
  });

  it('shows the region around the point, with the point at the focus', () => {
    const info = mapOf(27000); /* 165 x 164 cells */
    const projection = stage(info, true);
    const point = { x: info.width * 0.4, y: info.height * 0.6 };
    const view = regionView(info, projection, point.x, point.y, regionPixels(projection.width));
    expect(view).not.toBeNull();
    expect(view.x).toBeCloseTo(point.x, 6);
    expect(view.y).toBeCloseTo(point.y, 6);
    expect(view.k / projection.k0).toBeGreaterThan(8); /* much closer than the overview ... */
    const shown = projection.project(view, point.x, point.y);
    expect(shown.x).toBeCloseTo(950, 4);
    expect(info.cellWidth * shown.scale).toBeCloseTo(95, 4); /* ... with cells of the wanted width */
    /* A region, not a single video: about twenty columns at the focus, and several rows. */
    const visible = projection.visible(view);
    const rows = (visible[3].y - visible[0].y) / info.cellHeight;
    expect(rows).toBeGreaterThan(8);
    expect(rows).toBeLessThan(40);
  });

  it('stays on the map near its edges, and keeps the point in view', () => {
    const info = mapOf(27000);
    for (const tilted of [true, false]) {
      const projection = stage(info, tilted);
      const pixels = regionPixels(projection.width);
      for (const [x, y] of [[0, 0], [info.width, 0], [0, info.height], [info.width, info.height], [info.width / 2, 0], [info.width / 2, info.height], [5, info.height / 2]]) {
        const view = regionView(info, projection, x, y, pixels);
        const shown = projection.project(view, x, y);
        expect(shown.scale).toBeGreaterThan(0);
        expect(shown.x).toBeGreaterThan(-1);
        expect(shown.x).toBeLessThan(projection.width + 1);
        expect(shown.y).toBeGreaterThan(-1);
        expect(shown.y).toBeLessThan(projection.height + 1);
        /* The front of the stage shows the map, not what is in front of it. */
        expect(view.x).toBeGreaterThan(0);
        expect(view.x).toBeLessThan(info.width);
        const front = tilted ? view.y + view.f / view.k : view.y + projection.height / 2 / view.k;
        expect(front).toBeLessThan(info.height + 1e-6);
      }
      /* At the middle of the left edge, the stage shows the map from its edge on - nothing of what is beside it. */
      const edge = regionView(info, projection, info.cellWidth, info.height / 2, pixels);
      const half = ((projection.width / 2) * projection.shrink(edge.f)) / edge.k;
      expect(edge.x - half).toBeCloseTo(0, 6);
      expect(edge.y).toBeCloseTo(info.height / 2, 6);
      /* In a corner at the front of a tilted map, less is in view to the left and right: the point comes first. */
      const corner0 = regionView(info, projection, 0, info.height, pixels);
      expect(projection.project(corner0, 0, info.height).x).toBeGreaterThan(20);
      /* The same closeness everywhere. */
      const middle = regionView(info, projection, info.width / 2, info.height / 2, pixels);
      const corner = regionView(info, projection, 0, 0, pixels);
      expect(corner.k).toBeCloseTo(middle.k, 9);
    }
  });

  it('is not worth it on a map that shows its cells large enough already', () => {
    for (const tilted of [true, false]) {
      /*
       * 400 items: cells of about 90 pixels at the overview of a tilted map; 1,000 items: about 57 pixels - a click
       * would not even double that. (A flat map on a low stage is smaller, so there it would.)
       */
      for (const items of tilted ? [1, 12, 400, 1000] : [1, 12, 400]) {
        const info = mapOf(items);
        const projection = stage(info, tilted);
        expect(regionView(info, projection, info.width / 2, info.height / 2, regionPixels(projection.width))).toBeNull();
      }
      for (const items of [2500, 10000, 27000, 200000]) {
        const info = mapOf(items);
        const projection = stage(info, tilted);
        const view = regionView(info, projection, info.width / 2, info.height / 2, regionPixels(projection.width));
        expect(view).not.toBeNull();
        expect(view.k).toBeGreaterThanOrEqual(projection.k0 * REGION_GAIN);
      }
    }
    /* On a small stage the cells are small sooner. */
    const small = mapOf(1000);
    expect(regionView(small, stage(small, true, 700, 400), small.width / 2, small.height / 2, regionPixels(700))).not.toBeNull();
  });
});

describe('the flight of the view over the video map', () => {
  const stage = 1900;

  it('starts and ends where it should', () => {
    const from: MapCamera = { x: 20000, y: 11000, k: 0.045, f: 500 };
    const to: MapCamera = { x: 3000, y: 2000, k: 1, f: 300 };
    const flight = planFlight(from, to, stage);
    expect(flight.at(0)).toEqual(from);
    expect(flight.at(1)).toEqual(to);
    /* No jump at either end. */
    const early = flight.at(0.001);
    expect(Math.abs(early.x - from.x)).toBeLessThan(300);
    expect(early.k).toBeCloseTo(from.k, 3);
    const late = flight.at(0.999);
    expect(Math.abs(late.x - to.x)).toBeLessThan(50);
    expect(Math.abs(late.y - to.y)).toBeLessThan(50);
    expect(late.k).toBeCloseTo(to.k, 1);
    expect(flight.duration).toBeGreaterThanOrEqual(300);
    expect(flight.duration).toBeLessThanOrEqual(800);
  });

  it('goes up on a long way and stays down on a short one', () => {
    /* From one close-up to another one far away: in between, the view is further from the map than at both ends. */
    const far = planFlight({ x: 2000, y: 2000, k: 1, f: 300 }, { x: 38000, y: 20000, k: 1, f: 300 }, stage);
    const middle = far.at(0.5);
    expect(middle.k).toBeLessThan(0.2);
    expect(middle.x).toBeCloseTo(20000, -2);
    for (let t = 0.05; t < 1; t += 0.05) {
      expect(far.at(t).x).toBeGreaterThan(far.at(t - 0.05).x); /* always on its way */
    }
    /* To a place next to it: hardly any change of height. */
    const near = planFlight({ x: 2000, y: 2000, k: 1, f: 300 }, { x: 2600, y: 2000, k: 1, f: 300 }, stage);
    expect(near.at(0.5).k).toBeGreaterThan(0.85);
    expect(near.duration).toBeLessThan(far.duration);
  });

  it('only changes the height when the place stays the same', () => {
    const flight = planFlight({ x: 5000, y: 5000, k: 0.05, f: 500 }, { x: 5000, y: 5000, k: 1, f: 300 }, stage);
    const middle = flight.at(0.5);
    expect(middle.x).toBe(5000);
    expect(middle.y).toBe(5000);
    expect(middle.k).toBeCloseTo(Math.sqrt(0.05), 3); /* half of the way, in steps of the same factor */
    expect(middle.f).toBeCloseTo(400, 6);
    /* And back. */
    const back = planFlight({ x: 5000, y: 5000, k: 1, f: 300 }, { x: 5000, y: 5000, k: 0.05, f: 500 }, stage);
    expect(back.at(0.5).k).toBeCloseTo(Math.sqrt(0.05), 3);
    expect(back.duration).toBeCloseTo(flight.duration, 6);
  });

  it('takes no time when there is nowhere to go', () => {
    const camera: MapCamera = { x: 5000, y: 5000, k: 0.3, f: 400 };
    const flight = planFlight(camera, { ...camera }, stage);
    expect(flight.duration).toBe(0);
    const middle = flight.at(0.5);
    expect(middle.x).toBe(5000);
    expect(middle.y).toBe(5000);
    expect(middle.k).toBeCloseTo(0.3, 9);
    expect(middle.f).toBe(400);
  });

  it('eases in and out', () => {
    expect(easeInOut(0)).toBe(0);
    expect(easeInOut(1)).toBe(1);
    expect(easeInOut(0.5)).toBeCloseTo(0.5, 6);
    expect(easeInOut(0.1)).toBeLessThan(0.1);
    expect(easeInOut(0.9)).toBeGreaterThan(0.9);
    expect(easeInOut(-3)).toBe(0);
    expect(easeInOut(7)).toBe(1);
  });
});

describe('the tiles the video map needs', () => {
  const info = mapOf(27000); /* 165 x 164 cells of 256 x 144: 42240 x 23616 pixels, five levels */
  const projection = new MapProjection(info.width, info.height, true);
  projection.layout(1900, 700, 12);

  it('needs none for the overview', () => {
    expect(info.levels.length).toBe(5);
    expect(tilesFor(info, projection, projection.rest(), 1, 64)).toEqual([]);
    expect(tilesFor(info, projection, projection.rest(), 2, 64)).toEqual([]);
  });

  it('uses the full resolution in a close-up, nearest to the focus first', () => {
    const cell = cellRect(info, 13567);
    const camera = projection.closeUp(cell, info.cellWidth, 220);
    const tiles = tilesFor(info, projection, camera, 1, 64);
    expect(tiles.length).toBeGreaterThan(4);
    expect(tiles.length).toBeLessThanOrEqual(64);
    expect(tiles.every((tile) => tile.level === 0)).toBeTrue();
    /* The tile with the cell comes first. */
    expect(tiles[0].x).toBe(Math.floor((cell.x + cell.width / 2) / 512));
    expect(tiles[0].y).toBe(Math.floor((cell.y + cell.height / 2) / 512));
    /* No tile twice, all within the map. */
    expect(new Set(tiles.map((tile) => `${tile.x}/${tile.y}`)).size).toBe(tiles.length);
    for (const tile of tiles) {
      expect(tile.x).toBeGreaterThanOrEqual(0);
      expect(tile.x).toBeLessThan(info.levels[0].tilesX);
      expect(tile.y).toBeGreaterThanOrEqual(0);
      expect(tile.y).toBeLessThan(info.levels[0].tilesY);
    }
    /* Every corner of the stage is covered by a tile (where the map reaches). */
    const covered = new Set(tiles.map((tile) => `${tile.x}/${tile.y}`));
    for (const [x, y] of [[20, 20], [1880, 20], [20, 680], [1880, 680], [950, 350]]) {
      const point = projection.unproject(camera, x, y);
      if (point.x >= 0 && point.x < info.width && point.y >= 0 && point.y < info.height) {
        expect(covered.has(`${Math.floor(point.x / 512)}/${Math.floor(point.y / 512)}`)).withContext(`stage point ${x}/${y}`).toBeTrue();
      }
    }
  });

  it('uses a coarser level for a view from further away, and for a screen of lower resolution', () => {
    const cell = cellRect(info, 13567);
    const close = projection.closeUp(cell, info.cellWidth, 220);
    const further = { ...close, k: close.k / 4 };
    const tiles = tilesFor(info, projection, further, 1, 64);
    expect(tiles.length).toBeGreaterThan(0);
    expect(tiles.every((tile) => tile.level === 2)).toBeTrue();
    /* A screen with twice the pixels needs the level below. */
    const sharper = tilesFor(info, projection, further, 2, 200);
    expect(sharper.length).toBeGreaterThan(tiles.length);
    expect(sharper.every((tile) => tile.level === 1)).toBeTrue();
    /* If the view would need too many tiles, a coarser level is used. */
    const few = tilesFor(info, projection, close, 1, 4);
    expect(few.length).toBeLessThanOrEqual(4);
    expect(few.every((tile) => tile.level > 0)).toBeTrue();
  });

  it('needs no tiles for a map that is its own overview', () => {
    const small = mapOf(50);
    const stage = new MapProjection(small.width, small.height, true);
    stage.layout(1900, 700, 12);
    expect(small.levels.length).toBe(1);
    expect(tilesFor(small, stage, stage.closeUp(cellRect(small, 20), small.cellWidth, 400), 2, 64)).toEqual([]);
  });
});
