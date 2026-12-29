/**
 * The geometry of the map of a media collection as the viewer shows it: where the items are on the map, how the map
 * is projected onto the screen (flat, or tilted back like a floor), which image tiles a view needs, and how the view
 * moves from one place to another. Nothing here touches the page; see VideoMapView for the drawing.
 *
 * The map is a grid with one cell per media item. Positions on the map are in pixels of its full resolution, with
 * the origin at the top left and y pointing down, as in an image. The first item is at the bottom left, the last
 * one in the top row.
 */

/** A level of the image pyramid of a map. Level 0 has the full resolution; every further level has half of it. */
export interface VideoMapLevel {
  level: number;
  width: number;
  height: number;
  tilesX: number;
  tilesY: number;
}

/** The ways the items of a map are arranged: in the order of their names, or by the colours of their thumbnails. */
export type VideoMapArrangement = 'NAME' | 'COLOR';

/** A map as the server describes it (ApiMediaMapInfo), in one of its arrangements. */
export interface VideoMapInfo {
  collectionId: string;
  version: string;
  /** The arrangement that is shown; the order of the names if it is not said. The geometry is the same for both. */
  arrangement?: VideoMapArrangement;
  items: number;
  columns: number;
  rows: number;
  cellWidth: number;
  cellHeight: number;
  width: number;
  height: number;
  tileSize: number;
  levels: VideoMapLevel[];
}

/** A rectangle on the map. */
export interface MapRect {
  x: number;
  y: number;
  width: number;
  height: number;
}

/**
 * What the view looks at: the point (x, y) of the map is shown at the focus of the screen, with k screen pixels
 * per map pixel there (before the perspective makes things in the distance smaller). The focus is f pixels behind
 * the front edge of the plane the map lies on.
 */
export interface MapCamera {
  x: number;
  y: number;
  k: number;
  f: number;
}

/** A point of the map on the screen. */
export interface ScreenPoint {
  /** Pixels from the left edge of the stage. */
  x: number;
  /** Pixels from the top edge of the stage. */
  y: number;
  /**
   * Screen pixels per map pixel at this point, along the horizontal. Not positive for a point that is behind the
   * viewer (in a close-up of a tilted map: what is far in front of the stage); such a point is not on the screen,
   * and its x and y mean nothing.
   */
  scale: number;
}

/** The cell of the item with the given index. */
export function cellRect(info: VideoMapInfo, index: number): MapRect {
  const column = index % info.columns;
  const row = Math.floor(index / info.columns);
  return { x: column * info.cellWidth, y: (info.rows - 1 - row) * info.cellHeight, width: info.cellWidth, height: info.cellHeight };
}

/** The index of the item whose cell contains the given point of the map; null where there is no item. */
export function cellAt(info: VideoMapInfo, x: number, y: number): number | null {
  if (!(x >= 0 && y >= 0 && x < info.width && y < info.height)) {
    return null;
  }
  const column = Math.floor(x / info.cellWidth);
  const row = info.rows - 1 - Math.floor(y / info.cellHeight);
  const index = row * info.columns + column;
  return index >= 0 && index < info.items ? index : null;
}

/** The steepest and the flattest tilt of the map, in degrees from upright. */
const MIN_TILT = 45;
const MAX_TILT = 72;

/** How wide the far edge of the tilted map is, compared to its near edge. */
const FAR_SCALE = 0.6;

/** A small map is not enlarged to fill the stage by more than this: its thumbnails would only become blurred. */
const LARGEST_AT_REST = 1.5;

/**
 * Projects the map onto the stage, the rectangle of the page it is drawn in.
 *
 * The map lies on a plane. Flat, the plane is the stage itself. Tilted, the plane is turned back about its front
 * edge, which stays at the bottom of the stage, and seen in perspective: what is far away is smaller, so the back
 * of the map is narrower than the front, and many more rows fit into the height of the stage. The tilt is chosen
 * so that the whole map just fits the stage when the view is at rest.
 *
 * A point of the plane is given by u, its distance from the centre line to the right, and v, its distance from the
 * front edge to the back, both in pixels of the stage at the front edge.
 */
export class MapProjection {
  /** Size of the stage in pixels. */
  width = 1;
  height = 1;

  /** Size of the map on the plane when the view is at rest. */
  planeWidth = 1;
  planeDepth = 1;

  /** Sine and cosine of the tilt; the cosine is 1 for a flat map. */
  sin = 0;
  cos = 1;

  /** How fast things get smaller with their distance: a point at depth v is drawn at 1 / (1 + v * sigma) of its size. */
  sigma = 0;

  /** Height of the horizon above the front edge of the plane. */
  eye = 0;

  /** Height of the front edge of the plane above the bottom of the stage. */
  base = 0;

  /** Screen pixels per map pixel when the view is at rest. */
  k0 = 1;

  constructor(readonly mapWidth: number, readonly mapHeight: number, readonly tilted: boolean) {}

  /**
   * Fits the map to a stage of the given size.
   *
   * @param width Width of the stage in pixels.
   * @param height Height of the stage in pixels.
   * @param margin Free space around the map in pixels.
   */
  layout(width: number, height: number, margin = 0): void {
    this.width = Math.max(1, width);
    this.height = Math.max(1, height);
    const availableWidth = Math.max(1, this.width - 2 * margin);
    const availableHeight = Math.max(1, this.height - 2 * margin);
    const aspect = this.mapHeight / this.mapWidth;

    if (!this.tilted) {
      this.k0 = Math.min(availableWidth / this.mapWidth, availableHeight / this.mapHeight, LARGEST_AT_REST);
      this.planeWidth = this.mapWidth * this.k0;
      this.planeDepth = this.mapHeight * this.k0;
      this.sin = 0;
      this.cos = 1;
      this.sigma = 0;
      this.eye = 0;
      this.base = margin + (availableHeight - this.planeDepth) / 2;
      return;
    }

    /* As wide as the stage, and tilted until the far edge is at the top of the stage. */
    this.planeWidth = Math.min(availableWidth, this.mapWidth * LARGEST_AT_REST);
    this.planeDepth = this.planeWidth * aspect;
    const steepest = Math.cos((MIN_TILT * Math.PI) / 180);
    const flattest = Math.cos((MAX_TILT * Math.PI) / 180);
    this.cos = Math.min(steepest, Math.max(flattest, availableHeight / this.planeDepth));
    if (this.planeDepth * this.cos > availableHeight) {
      /* The stage is too low even for the flattest tilt: a smaller map, in the middle. */
      this.planeDepth = availableHeight / this.cos;
      this.planeWidth = this.planeDepth / aspect;
    }
    this.sin = Math.sqrt(1 - this.cos * this.cos);
    this.k0 = this.planeWidth / this.mapWidth;
    /* The far edge is as high as the horizon, so it is drawn at exactly that height, however strong the perspective. */
    this.eye = this.planeDepth * this.cos;
    this.sigma = (1 / FAR_SCALE - 1) / this.planeDepth;
    this.base = margin + (availableHeight - this.eye) / 2;
  }

  /** The view that shows the whole map. */
  rest(): MapCamera {
    return { x: this.mapWidth / 2, y: this.mapHeight / 2, k: this.k0, f: this.planeDepth / 2 };
  }

  /** How much smaller than at the front edge things are drawn at the depth v of the plane (1 for a flat map). */
  shrink(v: number): number {
    return 1 + v * this.sigma;
  }

  /** Where the given point of the map is on the screen. */
  project(camera: MapCamera, x: number, y: number): ScreenPoint {
    const u = (x - camera.x) * camera.k;
    const v = camera.f + (camera.y - y) * camera.k;
    const w = this.shrink(v);
    const up = this.base + this.eye + (v * this.cos - this.eye) / w;
    return { x: this.width / 2 + u / w, y: this.height - up, scale: camera.k / w };
  }

  /** The point of the map that is shown at the given point of the stage; null above the horizon. */
  unproject(camera: MapCamera, x: number, y: number): { x: number; y: number } | null {
    const up = this.height - y - this.base - this.eye;
    const denominator = this.cos - up * this.sigma;
    if (denominator <= 1e-6) {
      return null;
    }
    const v = (up + this.eye) / denominator;
    const w = this.shrink(v);
    if (w <= 1e-6) {
      return null;
    }
    const u = (x - this.width / 2) * w;
    return { x: camera.x + u / camera.k, y: camera.y - (v - camera.f) / camera.k };
  }

  /**
   * The part of the map the stage shows: its corners in the order top left, top right, bottom right, bottom left.
   * For a tilted map this is a trapezoid that is wider at the top, where the map is further away. (Where the stage
   * reaches above the horizon, the top of the trapezoid is a line just below it, far in the distance.)
   */
  visible(camera: MapCamera): Array<{ x: number; y: number }> {
    const horizon = this.sigma > 0 ? this.height - this.base - this.eye - this.cos / this.sigma : -Infinity;
    const top = Math.max(0, horizon + 1);
    const corners: Array<[number, number]> = [
      [0, top],
      [this.width, top],
      [this.width, this.height],
      [0, this.height],
    ];
    return corners.map(([x, y]) => this.unproject(camera, x, y) ?? { x: camera.x, y: camera.y });
  }

  /**
   * The view that shows the given rectangle of the map large: its centre at the focus, and so close that a cell is
   * about cellPixels wide on the screen, but not closer than the rectangle fits, and never further away than at rest.
   */
  closeUp(rect: MapRect, cellWidth: number, cellPixels: number): MapCamera {
    const f = this.tilted ? this.planeDepth * 0.3 : this.planeDepth / 2;
    const shrink = this.shrink(f);
    let k = (cellPixels * shrink) / cellWidth;
    k = Math.min(k, (0.6 * this.width * shrink) / Math.max(rect.width, 1), (0.5 * this.planeDepth) / Math.max(rect.height, 1));
    return { x: rect.x + rect.width / 2, y: rect.y + rect.height / 2, k: Math.max(k, this.k0), f };
  }
}

/** How wide a cell is on the screen after a click into the map: a twentieth of the stage, so that a region and not a single video is shown. */
export function regionPixels(stageWidth: number): number {
  return Math.min(120, Math.max(64, stageWidth * 0.05));
}

/** A click into the map only goes closer if that shows the cells at least this much larger than the overview does. */
export const REGION_GAIN = 2;

/**
 * The view that shows the region around the given point of the map large, for a click into the map: so close that
 * a cell is about cellPixels wide, with the point at the focus. Near the edges of the map the view is moved, so
 * that it shows the map and not what is beside it; the point is then off the focus, but still in view.
 *
 * @return The view, or null if the map is so small that it would hardly be closer than the overview.
 */
export function regionView(info: VideoMapInfo, projection: MapProjection, x: number, y: number, cellPixels: number): MapCamera | null {
  const target = projection.closeUp({ x, y, width: 0, height: 0 }, info.cellWidth, cellPixels);
  if (target.k < projection.k0 * REGION_GAIN) {
    return null;
  }
  const within = (value: number, low: number, high: number, middle: number) => (low > high ? middle : Math.min(high, Math.max(low, value)));
  const k = target.k;
  const f = target.f;
  /* What the stage shows of the map in front of the focus (towards the bottom of the stage) and behind it. A tilted map may end in the upper half of the stage. */
  const front = projection.tilted ? f / k : projection.height / 2 / k;
  const behind = projection.tilted ? (0.45 * (projection.planeDepth - f)) / k : projection.height / 2 / k;
  const centreY = within(y, behind, info.height - front, info.height / 2);
  /* ... and to the left and right of the focus. */
  const half = ((projection.width / 2) * projection.shrink(f)) / k;
  let centreX = within(x, half, info.width - half, info.width / 2);
  /*
   * The point itself has to stay in view, with half a cell around it. A tilted map shows less to the left and
   * right at the front than at the focus, so in its front corners this moves the view off the map a little.
   */
  const depth = Math.max(0, f + (centreY - y) * k);
  const reach = Math.max(0, ((projection.width / 2) * projection.shrink(depth)) / k - info.cellWidth / 2);
  centreX = Math.min(x + reach, Math.max(x - reach, centreX));
  return { x: centreX, y: centreY, k, f };
}

/** A movement of the view from one place to another. */
export interface MapFlight {
  /** How long the movement takes, in milliseconds. */
  duration: number;

  /** The view after the given part of the movement (0 = start, 1 = end). */
  at(t: number): MapCamera;
}

/** Slow at both ends, fast in the middle. */
export function easeInOut(t: number): number {
  const clamped = Math.min(1, Math.max(0, t));
  return clamped < 0.5 ? 4 * clamped * clamped * clamped : 1 - Math.pow(-2 * clamped + 2, 3) / 2;
}

/**
 * Plans the movement of the view from one place to another, in the way that is easiest to follow: a short way is
 * a plain shift, a long way goes up first, so that one sees where one comes from and where one is going, and
 * comes down again at the end (J. van Wijk, W. Nuij: Smooth and efficient zooming and panning, 2003).
 *
 * @param from The view at the start.
 * @param to The view at the end.
 * @param stageWidth Width of the stage in pixels.
 */
export function planFlight(from: MapCamera, to: MapCamera, stageWidth: number): MapFlight {
  const rho = Math.SQRT2;
  const w0 = stageWidth / from.k;
  const w1 = stageWidth / to.k;
  const dx = to.x - from.x;
  const dy = to.y - from.y;
  const d2 = dx * dx + dy * dy;
  let length: number;
  let path: (t: number) => [number, number, number];

  if (d2 < 1e-12 * Math.max(w0, w1) * Math.max(w0, w1)) {
    /* The same place: only closer or further away. */
    const s = Math.log(w1 / w0) / rho;
    length = Math.abs(s);
    path = (t) => [from.x + t * dx, from.y + t * dy, w0 * Math.exp(rho * t * s)];
  } else {
    const d1 = Math.sqrt(d2);
    const b0 = (w1 * w1 - w0 * w0 + 4 * d2) / (2 * w0 * 2 * d1);
    const b1 = (w1 * w1 - w0 * w0 - 4 * d2) / (2 * w1 * 2 * d1);
    const r0 = Math.log(Math.sqrt(b0 * b0 + 1) - b0);
    const r1 = Math.log(Math.sqrt(b1 * b1 + 1) - b1);
    const s = (r1 - r0) / rho;
    length = Math.abs(s);
    const cosh0 = Math.cosh(r0);
    path = (t) => {
      const u = (w0 / (2 * d1)) * (cosh0 * Math.tanh(rho * t * s + r0) - Math.sinh(r0));
      return [from.x + u * dx, from.y + u * dy, (w0 * cosh0) / Math.cosh(rho * t * s + r0)];
    };
  }

  const moving = length > 1e-4 || Math.abs(to.f - from.f) > 0.5;
  return {
    duration: moving ? Math.min(800, Math.max(300, 200 + 170 * length)) : 0,
    at: (t: number): MapCamera => {
      if (t >= 1) {
        return { ...to };
      }
      if (t <= 0) {
        return { ...from };
      }
      const [x, y, w] = path(t);
      return { x, y, k: stageWidth / w, f: from.f + (to.f - from.f) * t };
    },
  };
}

/** A tile of the image pyramid. */
export interface MapTile {
  level: number;
  x: number;
  y: number;
}

/** How much a tile may be enlarged on the screen before the next finer level is used. */
const MAX_ENLARGEMENT = 1.25;

/**
 * The tiles the given view needs to be sharp, nearest to the focus first. The result is empty where the overview
 * image is sharp enough.
 *
 * @param info The map.
 * @param projection The projection of the map.
 * @param camera The view.
 * @param pixelRatio Pixels of the screen per pixel of the stage.
 * @param limit The largest number of tiles; a coarser level is used if the view would need more.
 */
export function tilesFor(info: VideoMapInfo, projection: MapProjection, camera: MapCamera, pixelRatio: number, limit: number): MapTile[] {
  const last = info.levels.length - 1;
  /* Pixels of the screen per pixel of the map at the focus; level n has 1 / 2^n pixels per pixel of the map. */
  const scale = (camera.k / projection.shrink(camera.f)) * pixelRatio;
  let level = Math.floor(Math.log2(MAX_ENLARGEMENT / scale));
  level = Math.min(last, Math.max(0, isFinite(level) ? level : last));

  const corners = projection.visible(camera);
  const top = Math.max(0, Math.min(corners[0].y, corners[1].y));
  const bottom = Math.min(info.height, Math.max(corners[2].y, corners[3].y));
  if (bottom <= top) {
    return [];
  }

  for (; level < last; level++) {
    const entry = info.levels[level];
    const size = info.tileSize * Math.pow(2, level);
    const firstRow = Math.max(0, Math.floor(top / size));
    const lastRow = Math.min(entry.tilesY - 1, Math.floor((bottom - 1e-6) / size));
    const tiles: Array<MapTile & { distance: number }> = [];
    for (let y = firstRow; y <= lastRow; y++) {
      /* The view is widest where it is furthest away, which is the top of the row. */
      const rowTop = Math.max(top, y * size);
      const depth = camera.f + (camera.y - rowTop) * camera.k;
      const half = (projection.width / 2) * projection.shrink(depth) / camera.k;
      const firstColumn = Math.max(0, Math.floor((camera.x - half) / size));
      const lastColumn = Math.min(entry.tilesX - 1, Math.floor((camera.x + half) / size));
      for (let x = firstColumn; x <= lastColumn; x++) {
        const cx = (x + 0.5) * size - camera.x;
        const cy = (y + 0.5) * size - camera.y;
        tiles.push({ level, x, y, distance: cx * cx + cy * cy });
      }
    }
    if (tiles.length <= limit) {
      tiles.sort((a, b) => a.distance - b.distance);
      return tiles.map(({ level: l, x, y }) => ({ level: l, x, y }));
    }
  }
  return [];
}

/**
 * Takes from a list of cells those that can be shown together in one close-up: the first one and every further
 * one that keeps the group within the given number of columns and rows.
 *
 * @return The positions in the list of the cells of the group, the first one included.
 */
export function groupCells(info: VideoMapInfo, cells: number[], maxColumns: number, maxRows: number): number[] {
  if (cells.length === 0) {
    return [];
  }
  const columnOf = (index: number) => index % info.columns;
  const rowOf = (index: number) => Math.floor(index / info.columns);
  let minColumn = columnOf(cells[0]);
  let maxColumn = minColumn;
  let minRow = rowOf(cells[0]);
  let maxRow = minRow;
  const group = [0];
  for (let i = 1; i < cells.length; i++) {
    const column = columnOf(cells[i]);
    const row = rowOf(cells[i]);
    const left = Math.min(minColumn, column);
    const right = Math.max(maxColumn, column);
    const low = Math.min(minRow, row);
    const high = Math.max(maxRow, row);
    if (right - left < maxColumns && high - low < maxRows) {
      minColumn = left;
      maxColumn = right;
      minRow = low;
      maxRow = high;
      group.push(i);
    }
  }
  return group;
}

/** The rectangle of the map that contains the cells of all given items. */
export function boundsOf(info: VideoMapInfo, cells: number[]): MapRect {
  let left = Infinity;
  let top = Infinity;
  let right = -Infinity;
  let bottom = -Infinity;
  for (const index of cells) {
    const rect = cellRect(info, index);
    left = Math.min(left, rect.x);
    top = Math.min(top, rect.y);
    right = Math.max(right, rect.x + rect.width);
    bottom = Math.max(bottom, rect.y + rect.height);
  }
  return { x: left, y: top, width: right - left, height: bottom - top };
}
