import { cellAt, cellRect, MapCamera, MapProjection, MapTile, planFlight, regionPixels, regionView, tilesFor, VideoMapInfo } from './video-map-geometry';
import { MapDirector, MapHighlight, VideoMapStatus } from './video-map-director';

/** A submitted media item, as the map shows it. */
export interface VideoMapSubmission {
  /** Identifies the submission. */
  id: string;
  /** The index of the cell of the item on the map; null if the item is not on the map. */
  index: number | null;
  status: VideoMapStatus;
  /** The name of the user who has submitted. */
  who: string;
  /**
   * The name of the submitted item, to be shown where the submission is pointed out; null to leave it out. (On a map
   * that a room of participants sees, the name of a video is what another team would have to type in.)
   */
  item: string | null;
  /** The colour of the team, if known. */
  color: string | null;
}

/** Where the images of a map come from. */
export interface VideoMapSources {
  /** The address of the map as one image. */
  overview(info: VideoMapInfo): string;

  /** The address of a tile of the image pyramid. */
  tile(info: VideoMapInfo, level: number, x: number, y: number): string;

  /**
   * To be set to 'use-credentials' if the images come from another server than the page: the browser then asks
   * that server whether the page may use them, which drawing with WebGL requires.
   */
  crossOrigin?: string | null;
}

/**
 * How a map is shown.
 *
 * Whatever the options, a click into a map that is large enough goes closer to the region that was clicked, and
 * the next click returns to the overview (see regionView). On a small map, whose thumbnails are large enough as
 * they are, a click does nothing.
 */
export interface VideoMapOptions {
  /** True to tilt the map back like a floor, so that many more rows are visible; false for a flat map. */
  tilted: boolean;
  /** True to let the user move the view with the mouse as well (wheel, drag) and to name the item under the pointer. */
  interactive: boolean;
}

/** The colours of the verdicts, bright enough to stand out on a map of thumbnails. */
const STATUS_COLOR: Record<VideoMapStatus, [number, number, number]> = {
  CORRECT: [67, 214, 90],
  WRONG: [255, 77, 77],
  INDETERMINATE: [255, 201, 51],
  UNDECIDABLE: [176, 182, 189],
};

/** Which verdict a cell shows if its item has been submitted several times: the first of these that occurs. */
const STATUS_ORDER: VideoMapStatus[] = ['CORRECT', 'WRONG', 'INDETERMINATE', 'UNDECIDABLE'];

const STATUS_CLASS: Record<VideoMapStatus, string> = {
  CORRECT: 'vm-correct',
  WRONG: 'vm-wrong',
  INDETERMINATE: 'vm-pending',
  UNDECIDABLE: 'vm-undecided',
};

/** The largest number of tiles a view may use, and the number that are kept. */
const TILES_IN_VIEW = 64;
const TILES_KEPT = 96;

/** The number of images that are loaded at the same time. */
const CONCURRENT_LOADS = 8;

/** The time a tile takes to appear, in milliseconds. */
const TILE_FADE = 160;

const VERTEX_SHADER = `#version 300 es
in vec2 aPosition;
in vec4 aColor;
uniform vec4 uRect;
uniform vec4 uCamera;
uniform vec4 uProjection;
uniform vec2 uStage;
out vec2 vTexture;
out vec4 vColor;
void main() {
  vec2 point = uRect.xy + aPosition * uRect.zw;
  float u = (point.x - uCamera.x) * uCamera.z;
  float v = uCamera.w + (uCamera.y - point.y) * uCamera.z;
  float w = 1.0 + v * uProjection.x;
  vTexture = aPosition;
  vColor = aColor;
  gl_Position = vec4(2.0 * u / uStage.x, (2.0 * uProjection.w / uStage.y - 1.0) * w + 2.0 * (v * uProjection.y - uProjection.z) / uStage.y, 0.0, w);
}`;

const FRAGMENT_SHADER = `#version 300 es
precision mediump float;
in vec2 vTexture;
in vec4 vColor;
uniform sampler2D uImage;
uniform float uTextured;
uniform float uAlpha;
out vec4 color;
void main() {
  if (uTextured > 0.5) {
    color = vec4(texture(uImage, vTexture).rgb, uAlpha);
  } else {
    color = vColor;
  }
}`;

/** An image of the map on the graphics card. */
interface MapImage {
  key: string;
  /** The level of the pyramid; -1 for the overview. */
  level: number;
  x: number;
  y: number;
  /** The rectangle of the map the image covers. */
  rect: [number, number, number, number];
  state: 'loading' | 'ready' | 'failed';
  texture: WebGLTexture | null;
  /** When the image was ready, for fading it in. */
  ready: number;
  /** The frame it was last wanted in. */
  used: number;
}

/** What a cell shows of the submissions of its item. */
interface CellMark {
  status: VideoMapStatus;
  count: number;
}

/** A label on the map: the names of those who have submitted the item of a cell. */
interface CellLabel {
  element: HTMLElement;
  ripple: HTMLElement;
  text: HTMLElement;
  signature: string;
  width: number;
  height: number;
}

/**
 * Shows the map of a media collection: a grid with one thumbnail per video, flat or tilted back like a floor, and
 * the submissions on it. Framework-free; it builds its own elements inside the given host and draws the map with
 * WebGL, from an overview image and, where the view is close, from the tiles of an image pyramid.
 *
 * Every submitted item is marked in the colour of its verdict. New submissions are pointed out: the view flies to
 * their place, shows who has submitted what, and returns (see MapDirector). While the user has gone closer to a
 * region with a click, the view stays there, and new submissions are pointed out from there.
 */
export class VideoMapView {
  private readonly options: VideoMapOptions;
  private readonly root: HTMLElement;
  private readonly canvas: HTMLCanvasElement;
  private readonly overlay: HTMLElement;
  private readonly mini: HTMLElement;
  private readonly miniImage: HTMLImageElement;
  private readonly miniView: SVGPolygonElement;
  private readonly miniSvg: SVGSVGElement;
  private readonly caption: HTMLElement;
  private readonly note: HTMLElement;
  private readonly banner: HTMLElement;
  private readonly message: HTMLElement;
  private readonly tip: HTMLElement;

  private gl: WebGL2RenderingContext | null = null;
  private program: WebGLProgram | null = null;
  private uniforms: { [name: string]: WebGLUniformLocation | null } = {};
  private quad: WebGLVertexArrayObject | null = null;
  private shapes: WebGLVertexArrayObject | null = null;
  private shapePositions: WebGLBuffer | null = null;
  private shapeColors: WebGLBuffer | null = null;
  private anisotropy: { extension: any; level: number } | null = null;
  private maxTextureSize = 4096;
  private lost = false;

  private info: VideoMapInfo | null = null;
  private projection: MapProjection | null = null;
  private director: MapDirector | null = null;
  private camera: MapCamera = { x: 0, y: 0, k: 1, f: 0 };
  private names: string[] | null = null;

  private images = new Map<string, MapImage>();
  private loading = 0;
  private frameNumber = 0;

  private submissions = new Map<string, VideoMapSubmission>();
  private marks = new Map<number, CellMark>();
  private labels = new Map<number, CellLabel>();
  private offMap = 0;
  /** The number of submissions that are held back until the task has ended. */
  private withheld = 0;
  private hovered: number | null = null;

  private frame = 0;
  private timer: any = null;
  private observer: ResizeObserver | null = null;
  private destroyed = false;
  private drag: { x: number; y: number; startX: number; startY: number; moved: boolean } | null = null;
  private manualFlight: { started: number; duration: number; at: (t: number) => MapCamera } | null = null;

  /** The text of the line at the top left, without what the view adds to it. */
  private captionText = '';
  /** What a click into the map does at the moment: nothing, go closer, or return to the overview. */
  private clickDoes: 'nothing' | 'closer' | 'back' = 'nothing';
  /** When the last click was acted on; the second click of a double click is not a click of its own. */
  private lastClick = -Infinity;

  private positions = new Float32Array(1024);
  private colors = new Uint8Array(2048);
  private vertices = 0;

  /**
   * @param host The element the map fills; the view sizes itself to it.
   * @param sources Where the images of the map come from.
   * @param options How the map is shown.
   */
  constructor(private host: HTMLElement, private sources: VideoMapSources, options: Partial<VideoMapOptions> = {}) {
    this.options = { tilted: true, interactive: false, ...options };
    const element = <K extends keyof HTMLElementTagNameMap>(tag: K, name: string, parent: Element): HTMLElementTagNameMap[K] => {
      const created = document.createElement(tag);
      created.className = name;
      parent.appendChild(created);
      return created;
    };
    this.root = element('div', 'vm-root ' + (this.options.tilted ? 'vm-tilted' : 'vm-flat') + (this.options.interactive ? ' vm-interactive' : ''), host);
    this.canvas = element('canvas', 'vm-canvas', this.root);
    this.overlay = element('div', 'vm-overlay', this.root);
    this.caption = element('div', 'vm-caption', this.root);
    this.note = element('div', 'vm-note', this.root);
    this.banner = element('div', 'vm-banner', this.root);
    this.banner.style.display = 'none';
    const legend = element('div', 'vm-legend', this.root);
    for (const [status, text] of [['CORRECT', 'correct'], ['WRONG', 'wrong'], ['INDETERMINATE', 'not judged yet'], ['UNDECIDABLE', 'undecided']] as Array<[VideoMapStatus, string]>) {
      const entry = element('span', 'vm-legend-entry', legend);
      element('i', STATUS_CLASS[status], entry);
      entry.appendChild(document.createTextNode(text));
    }
    if (this.options.interactive) {
      legend.style.display = 'none';
    }
    this.mini = element('div', 'vm-mini', this.root);
    this.miniImage = element('img', 'vm-mini-image', this.mini);
    this.miniImage.alt = '';
    this.miniSvg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    this.miniSvg.setAttribute('class', 'vm-mini-svg');
    this.miniSvg.setAttribute('preserveAspectRatio', 'none');
    this.miniView = document.createElementNS('http://www.w3.org/2000/svg', 'polygon');
    this.miniView.setAttribute('class', 'vm-mini-view');
    this.miniView.setAttribute('vector-effect', 'non-scaling-stroke');
    this.miniSvg.appendChild(this.miniView);
    this.mini.appendChild(this.miniSvg);
    this.tip = element('div', 'vm-tip', this.root);
    this.tip.style.display = 'none';
    this.message = element('div', 'vm-message', this.root);

    this.canvas.addEventListener('webglcontextlost', this.onContextLost);
    this.canvas.addEventListener('webglcontextrestored', this.onContextRestored);
    if (this.options.interactive) {
      this.canvas.addEventListener('wheel', this.onWheel, { passive: false });
      this.canvas.addEventListener('pointerdown', this.onPointerDown);
      this.canvas.addEventListener('pointermove', this.onPointerMove);
      this.canvas.addEventListener('pointerup', this.onPointerUp);
      this.canvas.addEventListener('pointercancel', this.onPointerUp);
      this.canvas.addEventListener('pointerleave', this.onPointerLeave);
    } else {
      this.canvas.addEventListener('click', this.onClick);
    }
    if (typeof ResizeObserver !== 'undefined') {
      this.observer = new ResizeObserver(() => this.resized());
      this.observer.observe(this.root);
    }
    this.initGraphics();
    this.setMessage(null);
    this.setCaption('');
    this.updateNote();
    /* For looking at the view from the console of the browser, and for tests. */
    (this.root as any).videoMapView = this;
  }

  /** True if the browser can draw the map. */
  get supported(): boolean {
    return this.gl != null;
  }

  /** The view at the moment, for tests. */
  get view(): MapCamera {
    return { ...this.camera };
  }

  /** The projection of the map, for tests. */
  get stage(): MapProjection | null {
    return this.projection;
  }

  /** How much closer than the overview the view is at the moment (1 = the overview). */
  get zoom(): number {
    return this.projection != null ? this.camera.k / this.projection.k0 : 1;
  }

  /** True while there are too many submissions to go to each of them, so that the view stays at the overview. */
  get busy(): boolean {
    return this.director?.busy ?? false;
  }

  /** True if a click into the map goes closer to the region that is clicked: the map is large enough for that to show more. */
  get zoomable(): boolean {
    return this.info != null && this.projection != null && regionView(this.info, this.projection, this.info.width / 2, this.info.height / 2, regionPixels(this.projection.width)) != null;
  }

  /** True while the view is where a click of the user has put it, closer than the overview. */
  get zoomedIn(): boolean {
    if (this.director != null) {
      return this.director.holding;
    }
    return this.projection != null && this.camera.k > this.projection.k0 * 1.15;
  }

  /** Where the cell of the item with the given index is drawn at the moment: its centre and its width in pixels of the host; null if there is no such cell. */
  locate(index: number): { x: number; y: number; width: number } | null {
    if (this.info == null || this.projection == null || index < 0 || index >= this.info.items) {
      return null;
    }
    const cell = cellRect(this.info, index);
    const center = this.projection.project(this.camera, cell.x + cell.width / 2, cell.y + cell.height / 2);
    return { x: center.x, y: center.y, width: cell.width * center.scale };
  }

  /**
   * Sets the map to show, or null for none. A map that is already shown (same collection, version and arrangement)
   * is kept as it is, with its view and its submissions.
   */
  setMap(info: VideoMapInfo | null): void {
    if (
      info != null &&
      this.info != null &&
      info.collectionId === this.info.collectionId &&
      info.version === this.info.version &&
      (info.arrangement ?? 'NAME') === (this.info.arrangement ?? 'NAME')
    ) {
      return;
    }
    this.releaseImages();
    this.submissions.clear();
    this.marks.clear();
    this.offMap = 0;
    this.withheld = 0;
    this.hovered = null;
    this.names = null;
    this.manualFlight = null;
    this.info = info;
    this.projection = null;
    this.director = null;
    if (info != null) {
      this.projection = new MapProjection(info.width, info.height, this.options.tilted);
      this.layout();
      this.director = this.options.interactive ? null : new MapDirector(info, this.projection, () => this.closeUpPixels());
      this.camera = this.projection.rest();
      this.miniSvg.setAttribute('viewBox', `0 0 ${info.width} ${info.height}`);
      if (this.sources.crossOrigin) {
        this.miniImage.crossOrigin = this.sources.crossOrigin;
      }
      this.miniImage.src = this.sources.overview(info);
      this.mini.style.aspectRatio = `${info.width} / ${info.height}`;
      this.request({ level: -1, x: 0, y: 0 });
    } else {
      this.miniImage.removeAttribute('src');
    }
    this.root.classList.toggle('vm-empty', info == null);
    this.updateNote();
    this.invalidate();
  }

  /** Shows a message instead of the map (e.g., that there is no map), or the map again with null. */
  setMessage(text: string | null): void {
    const shown = this.gl == null ? 'The map cannot be drawn: this browser does not provide WebGL 2 (is hardware acceleration switched off?).' : text;
    this.message.textContent = shown ?? '';
    this.message.style.display = shown ? '' : 'none';
  }

  /** Sets the line of text at the top left of the map. Where a click into the map does something, the line says what. */
  setCaption(text: string): void {
    this.captionText = text;
    this.updateCaption();
  }

  private updateCaption(): void {
    if (this.captionText === '') {
      this.caption.textContent = '';
      this.caption.style.display = 'none';
      return;
    }
    /* A map that is moved with the mouse has its instructions next to it. */
    const hint = this.options.interactive || this.clickDoes === 'nothing' ? '' : this.clickDoes === 'back' ? 'click to return to the overview' : 'click the map to go closer';
    this.caption.textContent = hint === '' ? this.captionText : `${this.captionText} · ${hint}`;
    this.caption.style.display = '';
  }

  /** Finds out what a click into the map does now, and shows it: by the pointer and in the line at the top left. */
  private updateClick(): void {
    const does = this.info == null || this.projection == null ? 'nothing' : this.zoomedIn ? 'back' : this.zoomable ? 'closer' : 'nothing';
    if (does !== this.clickDoes) {
      this.clickDoes = does;
      this.root.classList.toggle('vm-click-closer', does === 'closer');
      this.root.classList.toggle('vm-click-back', does === 'back');
      this.updateCaption();
    }
  }

  /** Shows a notice at the top of the map (e.g., that the results of the task are hidden for now), or removes it with null. */
  setBanner(text: string | null): void {
    this.banner.textContent = text ?? '';
    this.banner.style.display = text ? '' : 'none';
  }

  /** Sets the names of the items in the order of their cells; the name of the item under the pointer is shown (interactive maps). */
  setNames(names: string[] | null): void {
    this.names = names;
  }

  /**
   * Sets the submissions of the task. Every submitted item is marked on the map.
   *
   * @param list All submissions of the task.
   * @param announce True to point out the submissions that were not in the list before; false to mark them only
   * (e.g., for the submissions that were there before the map was opened); a function to point out those of them
   * for which it returns true.
   */
  setSubmissions(list: VideoMapSubmission[], announce: boolean | ((submission: VideoMapSubmission) => boolean)): void {
    const now = performance.now();
    const next = new Map<string, VideoMapSubmission>();
    const fresh: VideoMapSubmission[] = [];
    for (const submission of list) {
      const known = this.submissions.get(submission.id);
      if (known == null) {
        fresh.push(submission);
      } else if (known.status !== submission.status) {
        this.director?.update(submission.id, submission.status);
      }
      next.set(submission.id, submission);
    }
    this.submissions = next;

    this.marks.clear();
    this.offMap = 0;
    for (const submission of next.values()) {
      if (submission.index == null || this.info == null || submission.index < 0 || submission.index >= this.info.items) {
        this.offMap++;
        continue;
      }
      const mark = this.marks.get(submission.index);
      if (mark == null) {
        this.marks.set(submission.index, { status: submission.status, count: 1 });
      } else {
        mark.count++;
        if (STATUS_ORDER.indexOf(submission.status) < STATUS_ORDER.indexOf(mark.status)) {
          mark.status = submission.status;
        }
      }
    }

    if (announce !== false && this.director != null && this.info != null) {
      const wanted = typeof announce === 'function' ? announce : () => true;
      const pings = fresh
        .filter((s) => s.index != null && s.index >= 0 && s.index < this.info.items && wanted(s))
        .map((s) => ({ id: s.id, index: s.index, status: s.status, who: s.who, item: s.item, color: s.color }));
      if (pings.length > 0) {
        this.director.add(pings, now);
      }
    }
    this.updateNote();
    this.invalidate();
  }

  /**
   * Sets the number of submissions that are not on the map yet because they are held back until the task has ended
   * (their place would show where the target of the task is). The line at the top right mentions them.
   */
  setWithheld(count: number): void {
    const withheld = Math.max(0, Math.floor(count) || 0);
    if (withheld !== this.withheld) {
      this.withheld = withheld;
      this.updateNote();
    }
  }

  /** Forgets all submissions (e.g., when another task begins) and returns to the overview. */
  clearSubmissions(): void {
    this.submissions.clear();
    this.marks.clear();
    this.offMap = 0;
    this.withheld = 0;
    this.director?.clear(performance.now());
    this.updateNote();
    this.invalidate();
  }

  /** To be called when the size of the host may have changed (the view also notices by itself where the browser tells it). */
  resized(): void {
    if (this.destroyed) {
      return;
    }
    this.layout();
    this.invalidate();
  }

  /** Removes the view from the page and frees what it holds. */
  destroy(): void {
    this.destroyed = true;
    if (this.frame !== 0) {
      cancelAnimationFrame(this.frame);
      this.frame = 0;
    }
    clearTimeout(this.timer);
    this.observer?.disconnect();
    this.observer = null;
    this.canvas.removeEventListener('webglcontextlost', this.onContextLost);
    this.canvas.removeEventListener('webglcontextrestored', this.onContextRestored);
    this.releaseImages();
    const gl = this.gl;
    if (gl != null && !this.lost) {
      gl.deleteProgram(this.program);
      gl.deleteBuffer(this.shapePositions);
      gl.deleteBuffer(this.shapeColors);
      gl.deleteVertexArray(this.quad);
      gl.deleteVertexArray(this.shapes);
      gl.getExtension('WEBGL_lose_context')?.loseContext();
    }
    this.gl = null;
    this.root.remove();
  }

  /* ── Graphics ──────────────────────────────────────────────────────────────────────────────────────────── */

  private initGraphics(): void {
    let gl: WebGL2RenderingContext | null = null;
    try {
      gl = this.canvas.getContext('webgl2', { alpha: false, antialias: true, depth: false, stencil: false, premultipliedAlpha: false }) as WebGL2RenderingContext | null;
    } catch (e) {
      gl = null;
    }
    if (gl == null) {
      this.gl = null;
      return;
    }
    const compile = (type: number, source: string): WebGLShader => {
      const shader = gl.createShader(type);
      gl.shaderSource(shader, source);
      gl.compileShader(shader);
      if (!gl.getShaderParameter(shader, gl.COMPILE_STATUS)) {
        throw new Error(gl.getShaderInfoLog(shader) ?? 'A shader could not be compiled.');
      }
      return shader;
    };
    try {
      const program = gl.createProgram();
      gl.attachShader(program, compile(gl.VERTEX_SHADER, VERTEX_SHADER));
      gl.attachShader(program, compile(gl.FRAGMENT_SHADER, FRAGMENT_SHADER));
      gl.bindAttribLocation(program, 0, 'aPosition');
      gl.bindAttribLocation(program, 1, 'aColor');
      gl.linkProgram(program);
      if (!gl.getProgramParameter(program, gl.LINK_STATUS)) {
        throw new Error(gl.getProgramInfoLog(program) ?? 'The shaders could not be linked.');
      }
      this.program = program;
    } catch (e) {
      console.error('[VideoMapView] WebGL could not be set up.', e);
      this.gl = null;
      return;
    }
    this.gl = gl;
    this.uniforms = {};
    for (const name of ['uRect', 'uCamera', 'uProjection', 'uStage', 'uImage', 'uTextured', 'uAlpha']) {
      this.uniforms[name] = gl.getUniformLocation(this.program, name);
    }

    /* A square for the images ... */
    this.quad = gl.createVertexArray();
    gl.bindVertexArray(this.quad);
    const square = gl.createBuffer();
    gl.bindBuffer(gl.ARRAY_BUFFER, square);
    gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([0, 0, 1, 0, 0, 1, 1, 1]), gl.STATIC_DRAW);
    gl.enableVertexAttribArray(0);
    gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0);

    /* ... and triangles in plain colours for the marks. */
    this.shapes = gl.createVertexArray();
    gl.bindVertexArray(this.shapes);
    this.shapePositions = gl.createBuffer();
    gl.bindBuffer(gl.ARRAY_BUFFER, this.shapePositions);
    gl.enableVertexAttribArray(0);
    gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0);
    this.shapeColors = gl.createBuffer();
    gl.bindBuffer(gl.ARRAY_BUFFER, this.shapeColors);
    gl.enableVertexAttribArray(1);
    gl.vertexAttribPointer(1, 4, gl.UNSIGNED_BYTE, true, 0, 0);
    gl.bindVertexArray(null);

    const extension = gl.getExtension('EXT_texture_filter_anisotropic');
    this.anisotropy = extension ? { extension, level: Math.min(8, gl.getParameter(extension.MAX_TEXTURE_MAX_ANISOTROPY_EXT) || 1) } : null;
    this.maxTextureSize = gl.getParameter(gl.MAX_TEXTURE_SIZE) || 4096;
    gl.pixelStorei(gl.UNPACK_COLORSPACE_CONVERSION_WEBGL, gl.NONE);
    gl.disable(gl.DEPTH_TEST);
    gl.enable(gl.BLEND);
    gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA);
  }

  private readonly onContextLost = (event: Event) => {
    event.preventDefault();
    this.lost = true;
    for (const image of this.images.values()) {
      image.texture = null;
    }
    this.images.clear();
  };

  private readonly onContextRestored = () => {
    this.lost = false;
    this.initGraphics();
    if (this.info != null) {
      this.request({ level: -1, x: 0, y: 0 });
    }
    this.invalidate();
  };

  /** How wide a cell should be on the screen in a close-up, in pixels. */
  private closeUpPixels(): number {
    return Math.min(340, Math.max(150, (this.projection?.width ?? 1200) * 0.115));
  }

  /**
   * Fits the canvas and the projection to the size of the host. When the size has changed, the view returns to the
   * overview, which is the one view that is right for every size.
   */
  private layout(): void {
    const width = this.root.clientWidth;
    const height = this.root.clientHeight;
    if (width < 2 || height < 2) {
      return;
    }
    const ratio = Math.min(window.devicePixelRatio || 1, 2);
    const pixelWidth = Math.round(width * ratio);
    const pixelHeight = Math.round(height * ratio);
    if (this.canvas.width !== pixelWidth || this.canvas.height !== pixelHeight) {
      this.canvas.width = pixelWidth;
      this.canvas.height = pixelHeight;
    }
    if (this.projection != null && (this.projection.width !== width || this.projection.height !== height)) {
      this.projection.layout(width, height, this.options.tilted ? 12 : 8);
      this.manualFlight = null;
      this.director?.relayout(performance.now());
      this.camera = this.director != null ? this.director.camera : this.projection.rest();
    }
  }

  /* ── Images ────────────────────────────────────────────────────────────────────────────────────────────── */

  /** Makes sure the given tile (level -1: the overview) is loaded or being loaded. */
  private request(tile: MapTile): MapImage | null {
    const info = this.info;
    const gl = this.gl;
    if (info == null || gl == null || this.lost) {
      return null;
    }
    const key = `${tile.level}/${tile.x}/${tile.y}`;
    const known = this.images.get(key);
    if (known != null) {
      known.used = this.frameNumber;
      return known;
    }
    if (this.loading >= CONCURRENT_LOADS && tile.level >= 0) {
      return null;
    }
    let rect: [number, number, number, number];
    let url: string;
    if (tile.level < 0) {
      rect = [0, 0, info.width, info.height];
      url = this.sources.overview(info);
    } else {
      const size = info.tileSize * Math.pow(2, tile.level);
      const x = tile.x * size;
      const y = tile.y * size;
      rect = [x, y, Math.min(size, info.width - x), Math.min(size, info.height - y)];
      url = this.sources.tile(info, tile.level, tile.x, tile.y);
    }
    const entry: MapImage = { key, level: tile.level, x: tile.x, y: tile.y, rect, state: 'loading', texture: null, ready: 0, used: this.frameNumber };
    this.images.set(key, entry);
    this.loading++;
    const picture = new Image();
    if (this.sources.crossOrigin) {
      picture.crossOrigin = this.sources.crossOrigin;
    }
    picture.decoding = 'async';
    picture.onload = () => {
      this.loading--;
      if (this.destroyed || this.lost || this.gl !== gl || this.images.get(key) !== entry) {
        return; /* No longer wanted: the map has changed in the meantime. */
      }
      try {
        entry.texture = this.upload(picture);
        entry.state = 'ready';
        entry.ready = performance.now();
      } catch (e) {
        console.error('[VideoMapView] An image of the map could not be used.', e);
        entry.state = 'failed';
      }
      this.invalidate();
    };
    picture.onerror = () => {
      this.loading--;
      if (this.images.get(key) === entry) {
        entry.state = 'failed';
      }
      this.invalidate();
    };
    picture.src = url;
    return entry;
  }

  /** Puts a picture on the graphics card, with smaller copies of itself for where the map is far away. */
  private upload(picture: HTMLImageElement): WebGLTexture {
    const gl = this.gl;
    let source: TexImageSource = picture;
    if (picture.naturalWidth > this.maxTextureSize || picture.naturalHeight > this.maxTextureSize) {
      /* Larger than the graphics card accepts: a smaller copy. */
      const scale = this.maxTextureSize / Math.max(picture.naturalWidth, picture.naturalHeight);
      const reduced = document.createElement('canvas');
      reduced.width = Math.max(1, Math.floor(picture.naturalWidth * scale));
      reduced.height = Math.max(1, Math.floor(picture.naturalHeight * scale));
      reduced.getContext('2d').drawImage(picture, 0, 0, reduced.width, reduced.height);
      source = reduced;
    }
    const texture = gl.createTexture();
    gl.bindTexture(gl.TEXTURE_2D, texture);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGB, gl.RGB, gl.UNSIGNED_BYTE, source);
    gl.generateMipmap(gl.TEXTURE_2D);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR_MIPMAP_LINEAR);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
    if (this.anisotropy != null) {
      gl.texParameterf(gl.TEXTURE_2D, this.anisotropy.extension.TEXTURE_MAX_ANISOTROPY_EXT, this.anisotropy.level);
    }
    return texture;
  }

  private releaseImages(): void {
    if (this.gl != null && !this.lost) {
      for (const image of this.images.values()) {
        if (image.texture != null) {
          this.gl.deleteTexture(image.texture);
        }
      }
    }
    this.images.clear();
    for (const label of this.labels.values()) {
      label.element.remove();
    }
    this.labels.clear();
  }

  /** Frees the tiles that have not been wanted for longest, once there are too many. */
  private evictImages(): void {
    if (this.images.size <= TILES_KEPT) {
      return;
    }
    const candidates = Array.from(this.images.values())
      .filter((image) => image.level >= 0 && image.state !== 'loading' && image.used < this.frameNumber)
      .sort((a, b) => a.used - b.used);
    for (const image of candidates) {
      if (this.images.size <= TILES_KEPT) {
        break;
      }
      if (image.texture != null && this.gl != null && !this.lost) {
        this.gl.deleteTexture(image.texture);
      }
      this.images.delete(image.key);
    }
  }

  /* ── Drawing ───────────────────────────────────────────────────────────────────────────────────────────── */

  /** Asks for the map to be drawn again with the next frame of the browser. */
  private invalidate(): void {
    if (this.frame === 0 && !this.destroyed) {
      this.frame = requestAnimationFrame(() => {
        this.frame = 0;
        this.render();
      });
    }
  }

  private render(): void {
    const gl = this.gl;
    const info = this.info;
    const projection = this.projection;
    if (this.destroyed) {
      return;
    }
    this.layout();
    if (gl == null || this.lost || info == null || projection == null || projection.width < 2) {
      if (gl != null && !this.lost) {
        gl.viewport(0, 0, this.canvas.width, this.canvas.height);
        gl.clearColor(0.047, 0.051, 0.063, 1);
        gl.clear(gl.COLOR_BUFFER_BIT);
      }
      this.updateLabels([], 0);
      this.mini.classList.remove('vm-shown');
      this.updateClick();
      return;
    }
    const now = performance.now();
    this.frameNumber++;
    let animating = false;

    /* Where the view is. */
    let highlights: MapHighlight[] = [];
    let destination: MapCamera | null = null;
    if (this.director != null) {
      const step = this.director.step(now);
      this.camera = this.director.camera;
      highlights = this.director.highlights;
      destination = this.director.destination;
      animating = step.moving;
      clearTimeout(this.timer);
      if (step.wake != null && !step.moving) {
        this.timer = setTimeout(() => this.invalidate(), Math.max(0, step.wake - now) + 4);
      }
    } else if (this.manualFlight != null) {
      const t = (now - this.manualFlight.started) / this.manualFlight.duration;
      this.camera = this.manualFlight.at(Math.min(1, t));
      if (t >= 1) {
        this.manualFlight = null;
      } else {
        animating = true;
      }
    }
    const camera = this.camera;

    /* The images this view needs; while the view is moving, only what is there already is drawn. */
    const ratio = this.canvas.width / projection.width;
    if (!animating) {
      for (const tile of tilesFor(info, projection, camera, ratio, TILES_IN_VIEW)) {
        this.request(tile);
      }
    } else if (destination != null) {
      for (const tile of tilesFor(info, projection, destination, ratio, TILES_IN_VIEW)) {
        this.request(tile);
      }
    }
    this.evictImages();

    gl.viewport(0, 0, this.canvas.width, this.canvas.height);
    gl.clearColor(0.047, 0.051, 0.063, 1);
    gl.clear(gl.COLOR_BUFFER_BIT);
    gl.useProgram(this.program);
    gl.uniform4f(this.uniforms.uCamera, camera.x, camera.y, camera.k, camera.f);
    gl.uniform4f(this.uniforms.uProjection, projection.sigma, projection.cos, projection.eye, projection.base + projection.eye);
    gl.uniform2f(this.uniforms.uStage, projection.width, projection.height);
    gl.uniform1i(this.uniforms.uImage, 0);
    gl.activeTexture(gl.TEXTURE0);

    /* The overview first, then the tiles, the coarser ones below the finer ones. */
    gl.bindVertexArray(this.quad);
    gl.vertexAttrib4f(1, 0, 0, 0, 1);
    gl.uniform1f(this.uniforms.uTextured, 1);
    const ready = Array.from(this.images.values())
      .filter((image) => image.state === 'ready' && image.texture != null)
      .sort((a, b) => (a.level < 0 ? Infinity : a.level) - (b.level < 0 ? Infinity : b.level))
      .reverse();
    for (const image of ready) {
      const alpha = image.level < 0 ? 1 : Math.min(1, (now - image.ready) / TILE_FADE);
      if (alpha < 1) {
        animating = true;
      }
      gl.bindTexture(gl.TEXTURE_2D, image.texture);
      gl.uniform4f(this.uniforms.uRect, image.rect[0], image.rect[1], image.rect[2], image.rect[3]);
      gl.uniform1f(this.uniforms.uAlpha, alpha);
      gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
    }

    /* The marks of the submitted items, and what is pointed out at the moment. */
    this.vertices = 0;
    const pointed = new Map<number, MapHighlight[]>();
    for (const highlight of highlights) {
      const group = pointed.get(highlight.index);
      if (group == null) {
        pointed.set(highlight.index, [highlight]);
      } else {
        group.push(highlight);
      }
    }
    for (const [index, mark] of this.marks) {
      if (!pointed.has(index)) {
        this.addMark(index, STATUS_COLOR[mark.status], false);
      }
    }
    for (const [index, group] of pointed) {
      this.addMark(index, STATUS_COLOR[this.statusOf(group)], true);
    }
    if (this.hovered != null) {
      this.addMark(this.hovered, [255, 255, 255], false);
    }
    if (this.vertices > 0) {
      gl.bindVertexArray(this.shapes);
      gl.bindBuffer(gl.ARRAY_BUFFER, this.shapePositions);
      gl.bufferData(gl.ARRAY_BUFFER, this.positions.subarray(0, this.vertices * 2), gl.DYNAMIC_DRAW);
      gl.bindBuffer(gl.ARRAY_BUFFER, this.shapeColors);
      gl.bufferData(gl.ARRAY_BUFFER, this.colors.subarray(0, this.vertices * 4), gl.DYNAMIC_DRAW);
      gl.uniform4f(this.uniforms.uRect, 0, 0, 1, 1);
      gl.uniform1f(this.uniforms.uTextured, 0);
      gl.drawArrays(gl.TRIANGLES, 0, this.vertices);
    }
    gl.bindVertexArray(null);

    this.updateLabels(Array.from(pointed.entries()), now);
    this.updateMiniMap(pointed);
    this.updateClick();

    if (animating) {
      this.invalidate();
    }
  }

  /** The verdict a cell shows for several submissions of its item. */
  private statusOf(group: Array<{ status: VideoMapStatus }>): VideoMapStatus {
    return STATUS_ORDER.find((status) => group.some((entry) => entry.status === status)) ?? 'INDETERMINATE';
  }

  /**
   * Adds the mark of a cell to what is drawn: a frame around the thumbnail with a tint of the colour, or, where the
   * cell is only a few pixels large, a block of the colour that is large enough to be seen.
   */
  private addMark(index: number, color: [number, number, number], strong: boolean): void {
    const info = this.info;
    const projection = this.projection;
    if (index < 0 || index >= info.items) {
      return;
    }
    const cell = cellRect(info, index);
    const centerX = cell.x + cell.width / 2;
    const centerY = cell.y + cell.height / 2;
    const center = projection.project(this.camera, centerX, centerY);
    if (!(center.scale > 0) || center.x < -400 || center.x > projection.width + 400 || center.y < -400 || center.y > projection.height + 400) {
      return; /* Far outside of what is shown. */
    }
    const scale = center.scale;
    /* How many screen pixels a map pixel is high here; less than wide where the map is tilted. */
    const below = projection.project(this.camera, centerX, centerY + cell.height / 2);
    const scaleY = Math.max(1e-6, Math.abs(below.y - center.y) / (cell.height / 2));
    const pixels = cell.width * scale;

    if (pixels < 26) {
      /* Too small for a frame: a block, at least a few pixels large. */
      const least = strong ? 12 : 8;
      const width = Math.max(cell.width, least / scale);
      const height = Math.max(cell.height, least / scaleY);
      this.addRect(centerX - width / 2, centerY - height / 2, width, height, color, strong ? 255 : 215);
      if (strong) {
        const rim = 2.5;
        this.addFrame(centerX - width / 2, centerY - height / 2, width, height, rim / scale, rim / scaleY, [255, 255, 255], 235);
      }
      return;
    }
    /* The thumbnail stays recognisable under a tint of the colour; what is pointed out at the moment keeps its own colours. */
    const thickness = strong ? Math.min(8, Math.max(4, pixels * 0.07)) : Math.min(7, Math.max(4, pixels * 0.08));
    this.addRect(cell.x, cell.y, cell.width, cell.height, color, strong ? 40 : 95);
    /* A dark rim outside of the frame, so that it stands out from any thumbnail. */
    const rim = strong ? thickness * 1.2 : 2;
    this.addFrame(cell.x - rim / scale, cell.y - rim / scaleY, cell.width + (2 * rim) / scale, cell.height + (2 * rim) / scaleY, rim / scale, rim / scaleY, [0, 0, 0], strong ? 120 : 170);
    this.addFrame(cell.x, cell.y, cell.width, cell.height, thickness / scale, thickness / scaleY, color, 255);
  }

  /** Adds a frame along the inside of the given rectangle of the map. */
  private addFrame(x: number, y: number, width: number, height: number, thicknessX: number, thicknessY: number, color: [number, number, number], alpha: number): void {
    const tx = Math.min(thicknessX, width / 2);
    const ty = Math.min(thicknessY, height / 2);
    this.addRect(x, y, width, ty, color, alpha);
    this.addRect(x, y + height - ty, width, ty, color, alpha);
    this.addRect(x, y + ty, tx, height - 2 * ty, color, alpha);
    this.addRect(x + width - tx, y + ty, tx, height - 2 * ty, color, alpha);
  }

  /** Adds a rectangle of the map in a plain colour. */
  private addRect(x: number, y: number, width: number, height: number, color: [number, number, number], alpha: number): void {
    if (this.vertices + 6 > this.positions.length / 2) {
      const positions = new Float32Array(this.positions.length * 2);
      positions.set(this.positions);
      this.positions = positions;
      const colors = new Uint8Array(this.colors.length * 2);
      colors.set(this.colors);
      this.colors = colors;
    }
    const corners = [x, y, x + width, y, x, y + height, x + width, y, x + width, y + height, x, y + height];
    for (let i = 0; i < 6; i++) {
      const p = this.vertices * 2;
      const c = this.vertices * 4;
      this.positions[p] = corners[i * 2];
      this.positions[p + 1] = corners[i * 2 + 1];
      this.colors[c] = color[0];
      this.colors[c + 1] = color[1];
      this.colors[c + 2] = color[2];
      this.colors[c + 3] = alpha;
      this.vertices++;
    }
  }

  /* ── What is written on the map ────────────────────────────────────────────────────────────────────────── */

  /** Shows who has submitted what at the cells that are pointed out, and the rings that draw the eye to them. */
  private updateLabels(groups: Array<[number, MapHighlight[]]>, now: number): void {
    const info = this.info;
    const projection = this.projection;
    const seen = new Set<number>();
    const placed: Array<{ left: number; top: number; right: number; bottom: number }> = [];
    if (info != null && projection != null) {
      for (const [index, group] of groups) {
        seen.add(index);
        let label = this.labels.get(index);
        if (label == null) {
          const element = document.createElement('div');
          element.className = 'vm-point';
          const ripple = document.createElement('div');
          ripple.className = 'vm-ripple';
          ripple.appendChild(document.createElement('i'));
          ripple.appendChild(document.createElement('i'));
          const text = document.createElement('div');
          text.className = 'vm-label';
          element.appendChild(ripple);
          element.appendChild(text);
          this.overlay.appendChild(element);
          label = { element, ripple, text, signature: '', width: 0, height: 0 };
          this.labels.set(index, label);
        }
        const status = this.statusOf(group);
        const named = group.filter((highlight) => highlight.labelled);
        const signature = status + '|' + named.map((highlight) => `${highlight.id}:${highlight.status}`).join(',');
        if (signature !== label.signature) {
          label.signature = signature;
          label.element.className = 'vm-point ' + STATUS_CLASS[status];
          label.text.textContent = '';
          for (const highlight of named.slice(0, 4)) {
            const chip = document.createElement('span');
            chip.className = 'vm-who ' + STATUS_CLASS[highlight.status];
            const swatch = document.createElement('i');
            if (highlight.color) {
              swatch.style.background = highlight.color;
            }
            chip.appendChild(swatch);
            chip.appendChild(document.createTextNode(highlight.who));
            label.text.appendChild(chip);
          }
          if (named.length > 4) {
            const more = document.createElement('span');
            more.className = 'vm-more';
            more.textContent = `+${named.length - 4}`;
            label.text.appendChild(more);
          }
          if (named.length > 0 && named[0].item) {
            const item = document.createElement('span');
            item.className = 'vm-item';
            item.textContent = named[0].item;
            label.text.appendChild(item);
          }
          label.text.style.display = named.length > 0 ? '' : 'none';
          label.width = label.text.offsetWidth;
          label.height = label.text.offsetHeight;
        }

        const cell = cellRect(info, index);
        const center = projection.project(this.camera, cell.x + cell.width / 2, cell.y + cell.height / 2);
        const upper = projection.project(this.camera, cell.x + cell.width / 2, cell.y);
        const lower = projection.project(this.camera, cell.x + cell.width / 2, cell.y + cell.height);
        const visible = center.scale > 0 && center.x > -60 && center.x < projection.width + 60 && center.y > -60 && center.y < projection.height + 60;
        label.element.style.display = visible ? '' : 'none';
        if (!visible) {
          continue;
        }
        /* The rings lie on the map: as wide as two cells, at least large enough to be seen, and as flat as the map is tilted. */
        const size = Math.max(54, cell.width * center.scale * 2.4);
        const flatness = Math.min(1, Math.max(0.3, Math.abs(lower.y - upper.y) / Math.max(1e-6, cell.height * center.scale)));
        label.ripple.style.width = `${size}px`;
        label.ripple.style.height = `${size * flatness}px`;
        label.ripple.style.transform = `translate(${center.x - size / 2}px, ${center.y - (size * flatness) / 2}px)`;

        /* The names above the cell, within the stage, and above one another where several would overlap. */
        const half = label.width / 2;
        const x = Math.min(projection.width - half - 4, Math.max(half + 4, center.x));
        let top = Math.max(2, upper.y - 8 - label.height);
        for (let attempt = 0; attempt < 6; attempt++) {
          const box = { left: x - half, top, right: x + half, bottom: top + label.height };
          const blocker = placed.find((other) => box.left < other.right && box.right > other.left && box.top < other.bottom && box.bottom > other.top);
          if (blocker == null) {
            break;
          }
          top = blocker.top - label.height - 3;
        }
        top = Math.max(2, top);
        placed.push({ left: x - half, top, right: x + half, bottom: top + label.height });
        label.text.style.transform = `translate(${x - half}px, ${top}px)`;
      }
    }
    for (const [index, label] of this.labels) {
      if (!seen.has(index)) {
        label.element.remove();
        this.labels.delete(index);
      }
    }
  }

  /** The small map at the bottom left shows which part of the map the view is at, while it is not at the overview. */
  private updateMiniMap(pointed: Map<number, MapHighlight[]>): void {
    const info = this.info;
    const projection = this.projection;
    const close = this.camera.k > projection.k0 * 1.35;
    this.mini.classList.toggle('vm-shown', close);
    if (!close) {
      return;
    }
    const clamp = (value: number, limit: number) => Math.min(limit, Math.max(0, value));
    const corners = projection.visible(this.camera);
    this.miniView.setAttribute('points', corners.map((corner) => `${clamp(corner.x, info.width).toFixed(1)},${clamp(corner.y, info.height).toFixed(1)}`).join(' '));
    const dots = Array.from(this.miniSvg.querySelectorAll('circle'));
    const wanted = Array.from(pointed.entries());
    const radius = info.width / 55;
    wanted.forEach(([index, group], position) => {
      let dot = dots[position];
      if (dot == null) {
        dot = document.createElementNS('http://www.w3.org/2000/svg', 'circle');
        this.miniSvg.appendChild(dot);
      }
      const cell = cellRect(info, index);
      dot.setAttribute('cx', (cell.x + cell.width / 2).toFixed(1));
      dot.setAttribute('cy', (cell.y + cell.height / 2).toFixed(1));
      dot.setAttribute('r', radius.toFixed(1));
      dot.setAttribute('class', STATUS_CLASS[this.statusOf(group)]);
    });
    dots.slice(wanted.length).forEach((dot) => dot.remove());
  }

  /** The line at the top right: how many submissions and videos are marked, and how many submissions are held back. */
  private updateNote(): void {
    const submissions = this.submissions.size;
    if (this.info == null || this.options.interactive || (submissions === 0 && this.withheld === 0)) {
      this.note.style.display = 'none';
      return;
    }
    const plural = (count: number, one: string, many: string) => `${count} ${count === 1 ? one : many}`;
    const parts: string[] = [];
    if (submissions > 0) {
      parts.push(`${plural(submissions - this.offMap, 'submission', 'submissions')} on ${plural(this.marks.size, 'video', 'videos')}`);
      if (this.offMap > 0) {
        parts.push(`${this.offMap} not on the map`);
      }
    }
    if (this.withheld > 0) {
      parts.push(
        submissions > 0
          ? `${this.withheld} more when the task has ended`
          : `${plural(this.withheld, 'submission is', 'submissions are')} shown when the task has ended`
      );
    }
    this.note.textContent = parts.join(' · ');
    this.note.style.display = '';
  }

  /* ── The mouse ─────────────────────────────────────────────────────────────────────────────────────────── */

  private pointer(event: MouseEvent): { x: number; y: number } {
    const bounds = this.canvas.getBoundingClientRect();
    return { x: event.clientX - bounds.left, y: event.clientY - bounds.top };
  }

  /** Keeps the view within sensible limits: not much further away than the overview, not closer than twice the full resolution, and on the map. */
  private confine(camera: MapCamera): MapCamera {
    const projection = this.projection;
    const k = Math.min(Math.max(2, projection.k0), Math.max(projection.k0 * 0.8, camera.k));
    return {
      x: Math.min(this.info.width, Math.max(0, camera.x)),
      y: Math.min(this.info.height, Math.max(0, camera.y)),
      k,
      f: camera.f,
    };
  }

  private readonly onWheel = (event: WheelEvent) => {
    if (this.projection == null || this.info == null) {
      return;
    }
    event.preventDefault();
    this.manualFlight = null;
    const at = this.pointer(event);
    const before = this.projection.unproject(this.camera, at.x, at.y);
    if (before == null) {
      return;
    }
    const delta = event.deltaMode === 1 ? event.deltaY * 30 : event.deltaY;
    const zoomed = this.confine({ ...this.camera, k: this.camera.k * Math.exp(-delta * 0.0016) });
    /* The point of the map under the pointer stays where it is. */
    const after = this.projection.unproject(zoomed, at.x, at.y);
    this.camera = this.confine({ ...zoomed, x: zoomed.x + before.x - after.x, y: zoomed.y + before.y - after.y });
    this.hover(event);
    this.invalidate();
  };

  private readonly onPointerDown = (event: PointerEvent) => {
    if (this.projection == null || event.button !== 0) {
      return;
    }
    this.manualFlight = null;
    const at = this.pointer(event);
    this.drag = { ...at, startX: at.x, startY: at.y, moved: false };
    this.canvas.setPointerCapture?.(event.pointerId);
    this.root.classList.add('vm-dragging');
  };

  private readonly onPointerMove = (event: PointerEvent) => {
    if (this.projection == null || this.info == null) {
      return;
    }
    if (this.drag == null) {
      this.hover(event);
      return;
    }
    const at = this.pointer(event);
    const from = this.projection.unproject(this.camera, this.drag.x, this.drag.y);
    const to = this.projection.unproject(this.camera, at.x, at.y);
    if (from != null && to != null) {
      this.camera = this.confine({ ...this.camera, x: this.camera.x + from.x - to.x, y: this.camera.y + from.y - to.y });
    }
    /* A hand that only trembles has not dragged anything: letting go is then a click. */
    const moved = this.drag.moved || Math.hypot(at.x - this.drag.startX, at.y - this.drag.startY) > 4;
    this.drag = { ...this.drag, ...at, moved };
    this.hideTip();
    this.invalidate();
  };

  private readonly onPointerUp = (event: PointerEvent) => {
    const drag = this.drag;
    this.drag = null;
    this.canvas.releasePointerCapture?.(event.pointerId);
    this.root.classList.remove('vm-dragging');
    if (drag != null && !drag.moved && event.type === 'pointerup') {
      this.onClick(event);
    }
  };

  private readonly onPointerLeave = () => {
    if (this.drag == null) {
      this.hideTip();
    }
  };

  /**
   * A click into the map goes closer to the region that was clicked, if the map is large enough for that to show
   * more; a click while the view is closer returns to the overview.
   */
  private readonly onClick = (event: MouseEvent) => {
    if (this.projection == null || this.info == null) {
      return;
    }
    const now = performance.now();
    if (now - this.lastClick < 350) {
      return; /* The second click of a double click. */
    }
    const at = this.pointer(event);
    const point = this.projection.unproject(this.camera, at.x, at.y);
    const target =
      this.zoomedIn || point == null || point.x < 0 || point.y < 0 || point.x > this.info.width || point.y > this.info.height
        ? null
        : regionView(this.info, this.projection, point.x, point.y, regionPixels(this.projection.width));
    if (this.director != null) {
      /* The director keeps the view there, whatever is submitted, until the next click. */
      if (this.director.holding) {
        this.director.letGo(now);
      } else if (target != null) {
        this.director.hold(target, now);
      } else {
        return;
      }
    } else {
      if (!this.zoomedIn && target == null) {
        return;
      }
      const plan = planFlight(this.camera, target ?? this.projection.rest(), this.projection.width);
      this.manualFlight = { started: now, duration: Math.max(1, plan.duration), at: (t) => plan.at(t) };
      this.hideTip();
    }
    this.lastClick = now;
    this.invalidate();
  };

  /** Names the item under the pointer. */
  private hover(event: MouseEvent): void {
    const at = this.pointer(event);
    const point = this.projection.unproject(this.camera, at.x, at.y);
    const index = point != null ? cellAt(this.info, point.x, point.y) : null;
    if (index !== this.hovered) {
      this.hovered = index;
      this.invalidate();
    }
    if (index == null) {
      this.tip.style.display = 'none';
      return;
    }
    const name = this.names != null && this.names[index] != null ? this.names[index] : `#${index + 1}`;
    this.tip.textContent = name;
    this.tip.style.display = '';
    const width = this.tip.offsetWidth;
    const x = Math.min(this.projection.width - width - 4, Math.max(4, at.x + 14));
    const y = at.y > this.projection.height - 44 ? at.y - 34 : at.y + 18;
    this.tip.style.transform = `translate(${x}px, ${y}px)`;
  }

  private hideTip(): void {
    this.tip.style.display = 'none';
    if (this.hovered != null) {
      this.hovered = null;
      this.invalidate();
    }
  }
}
