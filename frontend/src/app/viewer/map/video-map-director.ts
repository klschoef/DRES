import {
  boundsOf,
  easeInOut,
  groupCells,
  MapCamera,
  MapFlight,
  MapProjection,
  MapRect,
  planFlight,
  VideoMapInfo,
} from './video-map-geometry';

/** The verdict on a submission. */
export type VideoMapStatus = 'CORRECT' | 'WRONG' | 'INDETERMINATE' | 'UNDECIDABLE';

/** A submission that is to be pointed out on the map. */
export interface MapPing {
  /** Identifies the submission. */
  id: string;
  /** The index of the cell of the submitted item. */
  index: number;
  status: VideoMapStatus;
  /** The name of the user who has submitted. */
  who: string;
  /** The name of the submitted item; null if it is not to be shown. */
  item: string | null;
  /** The colour of the team, if known. */
  color: string | null;
}

/** A submission that is being pointed out. */
export interface MapHighlight extends MapPing {
  /** When it was first shown, in milliseconds. */
  since: number;
  /** When it is no longer shown; infinite while the view is at its place. */
  until: number;
  /** True if the name of the user (and that of the item, if it has one here) is shown with it. */
  labelled: boolean;
}

/** How the view behaves over time; all times in milliseconds. */
export const MAP_TIMING = {
  /** How long the view stays at a place. */
  hold: 1100,
  /** ... if further places are waiting. */
  hurriedHold: 500,
  /** By how much a further submission at the place prolongs the stay ... */
  extension: 600,
  /** ... and how long a stay can become. */
  longestHold: 3000,
  /** How long a submission remains pointed out after the view has left its place. */
  afterglow: 1500,
  /** How long a submission is pointed out when the view does not go to its place. */
  flash: 2400,
  /** Submissions are counted over this time, to tell whether the view can keep up with them. */
  rateWindow: 4000,
  /** With this many submissions within that time, the view stays at the overview ... */
  busyArrivals: 5,
  /** ... until there are no more than this many again. */
  calmArrivals: 2,
  /** With more than this many places waiting, the view stays at the overview, too. */
  backlog: 4,
  /** A submission that has waited this long is pointed out without going to its place. */
  stale: 6000,
  /** The largest number of names shown at once while the view stays at the overview. */
  labels: 6,
};

/** The largest group of cells that is shown in one close-up. */
const GROUP_COLUMNS = 6;
const GROUP_ROWS = 4;

/** A close-up that would enlarge the map by less than this is not worth the movement. */
const WORTHWHILE_ZOOM = 1.2;

/** What step() tells the view. */
export interface DirectorStep {
  /** True while the view is moving, so that the next frame should follow at once. */
  moving: boolean;
  /** When step() should be called again at the latest, if nothing happens before; null if there is nothing to wait for. */
  wake: number | null;
}

/**
 * Decides what the map shows over time, as submissions arrive.
 *
 * A submission is pointed out at the cell of its item. While submissions are rare, the view goes to each of them:
 * it flies to the place, stays for a moment and returns to the overview, or flies on to the next place if one is
 * waiting. Submissions that arrive together and are close to each other are shown in one close-up. When there are
 * more submissions than the view can go to, it stays at the overview and points them out from there.
 *
 * The user can ask for a view of their own (a click into the map). The director then stays there until it is let
 * go again, and points out what is submitted in the meantime from where it is.
 *
 * The director knows nothing of the page: it is given the time and says where the view is and what is pointed out.
 */
export class MapDirector {
  /** The current view. */
  camera: MapCamera;

  /** The submissions that are being pointed out, oldest first. */
  highlights: MapHighlight[] = [];

  /** True while there are too many submissions to go to each of them. */
  busy = false;

  private waiting: Array<MapPing & { arrived: number }> = [];
  private arrivals: number[] = [];
  private flight: { plan: MapFlight; started: number; to: 'place' | 'rest' | 'held'; target: MapCamera } | null = null;

  /** The view the user has asked for, while the director is to stay there. */
  private held: MapCamera | null = null;

  /** The place the view is at, or on its way to. */
  private place: { bounds: MapRect; ids: Set<string>; arrived: number | null; until: number } | null = null;

  /**
   * @param info The map.
   * @param projection The projection of the map; the director moves the view within it.
   * @param cellPixels Tells how wide a cell should be on the screen in a close-up, in pixels.
   */
  constructor(private info: VideoMapInfo, private projection: MapProjection, private cellPixels: () => number) {
    this.camera = projection.rest();
  }

  /** True while the view is neither at the overview nor on its way there. */
  get away(): boolean {
    return this.place != null;
  }

  /** Where the view is flying to; null while it is not moving. */
  get destination(): MapCamera | null {
    return this.flight != null ? this.flight.target : null;
  }

  /** True while the view stays where the user has put it (see hold()). */
  get holding(): boolean {
    return this.held != null;
  }

  /**
   * Goes to the given view and stays there until letGo() is called. What is submitted in the meantime is pointed
   * out from there, without going to its place.
   */
  hold(target: MapCamera, now: number): void {
    this.release(now, 0);
    this.place = null;
    this.held = { ...target };
    this.flight = { plan: planFlight(this.camera, target, this.projection.width), started: now, to: 'held', target: { ...target } };
  }

  /** Ends hold(): the view returns to the overview and goes to the places of new submissions again. */
  letGo(now: number): void {
    if (this.held != null) {
      this.held = null;
      this.goToRest(now);
    }
  }

  /** To be called when the size of the stage has changed: the view returns to the overview at once. */
  relayout(now: number): void {
    this.release(now, 0);
    this.place = null;
    this.held = null;
    this.flight = null;
    this.camera = this.projection.rest();
  }

  /** Forgets all submissions and returns to the overview. */
  clear(now: number): void {
    this.waiting = [];
    this.arrivals = [];
    this.highlights = [];
    this.busy = false;
    if (this.place != null || this.flight != null || this.held != null) {
      this.place = null;
      this.held = null;
      this.goToRest(now);
    }
  }

  /** Takes new submissions; they are pointed out by the following calls of step(). */
  add(pings: MapPing[], now: number): void {
    for (const ping of pings) {
      this.waiting.push({ ...ping, arrived: now });
      this.arrivals.push(now);
    }
  }

  /** Changes the verdict of a submission that is being pointed out or waiting. */
  update(id: string, status: VideoMapStatus): void {
    for (const entry of [...this.highlights, ...this.waiting]) {
      if (entry.id === id) {
        entry.status = status;
      }
    }
  }

  /** Brings the view and what is pointed out up to the given time. */
  step(now: number): DirectorStep {
    this.highlights = this.highlights.filter((h) => h.until > now);
    this.arrivals = this.arrivals.filter((t) => now - t <= MAP_TIMING.rateWindow);

    /* Can the view still go to every place? */
    if (!this.busy && (this.arrivals.length >= MAP_TIMING.busyArrivals || this.placesWaiting(MAP_TIMING.backlog + 1) > MAP_TIMING.backlog)) {
      this.busy = true;
    } else if (this.busy && this.arrivals.length <= MAP_TIMING.calmArrivals) {
      this.busy = false;
    }

    if (this.busy || this.held != null) {
      /* Everything is pointed out from where the view is: the overview, or the view the user has asked for. */
      this.waiting.forEach((ping) => this.flash(ping, now));
      this.waiting = [];
      if (this.place != null) {
        this.release(now, 0);
        this.place = null;
        this.goToRest(now);
      }
    } else {
      const stale = this.waiting.filter((ping) => now - ping.arrived >= MAP_TIMING.stale);
      if (stale.length > 0) {
        stale.forEach((ping) => this.flash(ping, now));
        this.waiting = this.waiting.filter((ping) => now - ping.arrived < MAP_TIMING.stale);
      }
    }

    /* The flight. */
    if (this.flight != null) {
      const t = this.flight.plan.duration > 0 ? (now - this.flight.started) / this.flight.plan.duration : 1;
      this.camera = this.flight.plan.at(easeInOut(t));
      if (t >= 1) {
        if (this.flight.to === 'place' && this.place != null) {
          this.place.arrived = now;
          this.place.until = now + (this.waiting.length > 0 ? MAP_TIMING.hurriedHold : MAP_TIMING.hold);
        }
        this.flight = null;
      }
    }

    if (this.place != null) {
      /* What else has been submitted at this place is pointed out with it and prolongs the stay. */
      const here = this.waiting.filter((ping) => this.atPlace(ping.index));
      if (here.length > 0) {
        this.waiting = this.waiting.filter((ping) => !here.includes(ping));
        for (const ping of here) {
          this.highlights.push({ ...ping, since: now, until: Infinity, labelled: true });
          this.place.ids.add(ping.id);
        }
        if (this.place.arrived != null) {
          this.place.until = Math.min(this.place.arrived + MAP_TIMING.longestHold, Math.max(this.place.until, now + MAP_TIMING.extension));
        }
      }
      /* The stay is over: on to the next place, or back to the overview. */
      if (this.place.arrived != null && now >= this.place.until) {
        if (this.waiting.length > 0) {
          this.release(now, 0);
          this.goToNextPlace(now);
        } else {
          const duration = this.goToRest(now);
          this.release(now, duration);
          this.place = null;
        }
      }
    } else if (this.waiting.length > 0 && !this.busy && this.held == null) {
      /* At the overview, or on the way back to it. */
      this.goToNextPlace(now);
    }

    /* When is there something to do again? */
    const times: number[] = [];
    if (this.place?.arrived != null) {
      times.push(this.place.until);
    }
    for (const highlight of this.highlights) {
      if (isFinite(highlight.until)) {
        times.push(highlight.until);
      }
    }
    for (const ping of this.waiting) {
      times.push(ping.arrived + MAP_TIMING.stale);
    }
    if (this.busy && this.arrivals.length > 0) {
      times.push(this.arrivals[0] + MAP_TIMING.rateWindow + 1);
    }
    return { moving: this.flight != null, wake: times.length > 0 ? Math.min(...times) : null };
  }

  /** Points a submission out where the view is, without going to its place. */
  private flash(ping: MapPing, now: number): void {
    const labelled = this.highlights.filter((h) => h.labelled).length < MAP_TIMING.labels;
    this.highlights.push({ ...ping, since: now, until: now + MAP_TIMING.flash, labelled });
  }

  /** Lets the submissions of the current place fade: they stay for a while after the view has moved on. */
  private release(now: number, travel: number): void {
    if (this.place == null) {
      return;
    }
    for (const highlight of this.highlights) {
      if (this.place.ids.has(highlight.id) && !isFinite(highlight.until)) {
        highlight.until = now + travel + MAP_TIMING.afterglow;
      }
    }
  }

  /** True if the cell is within the current place or right next to it, so that the close-up shows it. */
  private atPlace(index: number): boolean {
    if (this.place == null) {
      return false;
    }
    const cell = boundsOf(this.info, [index]);
    const bounds = this.place.bounds;
    return (
      cell.x >= bounds.x - this.info.cellWidth - 0.5 &&
      cell.x + cell.width <= bounds.x + bounds.width + this.info.cellWidth + 0.5 &&
      cell.y >= bounds.y - this.info.cellHeight - 0.5 &&
      cell.y + cell.height <= bounds.y + bounds.height + this.info.cellHeight + 0.5
    );
  }

  /** The number of close-ups the waiting submissions need, counted up to the given limit. */
  private placesWaiting(limit: number): number {
    let cells = this.waiting.map((ping) => ping.index);
    let places = 0;
    while (cells.length > 0 && places < limit) {
      const group = new Set(groupCells(this.info, cells, GROUP_COLUMNS, GROUP_ROWS));
      cells = cells.filter((_, position) => !group.has(position));
      places++;
    }
    return places;
  }

  /** Starts the flight to the place of the submission that has waited longest, and of those near it. */
  private goToNextPlace(now: number): void {
    const group = new Set(groupCells(this.info, this.waiting.map((ping) => ping.index), GROUP_COLUMNS, GROUP_ROWS));
    const members = this.waiting.filter((_, position) => group.has(position));
    this.waiting = this.waiting.filter((_, position) => !group.has(position));
    const bounds = boundsOf(this.info, members.map((ping) => ping.index));

    /* The submissions are pointed out from the start, so that one sees where the flight goes. */
    for (const ping of members) {
      this.highlights.push({ ...ping, since: now, until: Infinity, labelled: true });
    }
    this.place = { bounds, ids: new Set(members.map((ping) => ping.id)), arrived: null, until: Infinity };

    let target = this.projection.closeUp(bounds, this.info.cellWidth, this.cellPixels());
    if (target.k < this.projection.k0 * WORTHWHILE_ZOOM) {
      target = this.projection.rest(); /* A small map shows everything large enough as it is. */
    }
    this.flight = { plan: planFlight(this.camera, target, this.projection.width), started: now, to: 'place', target };
  }

  /**
   * Starts the flight back to the overview.
   *
   * @return The duration of the flight in milliseconds.
   */
  private goToRest(now: number): number {
    const target = this.projection.rest();
    const plan = planFlight(this.camera, target, this.projection.width);
    this.flight = { plan, started: now, to: 'rest', target };
    return plan.duration;
  }
}
