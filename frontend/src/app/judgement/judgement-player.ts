/**
 * Playback of a submitted video segment in the judgement view.
 *
 * This file does not depend on Angular, so that the playback logic can be tested on its own in a browser.
 */

/** The part of a video that is played for a submission. All values are seconds. */
export interface JudgementSegment {
  /** Where playback starts and where it returns to at the end. */
  start: number;
  /** Where playback ends. */
  end: number;
  /** Start of the submitted part within [start, end]. What lies before is temporal context only. */
  from: number;
  /** End of the submitted part within [start, end]. What lies after is temporal context only. */
  to: number;
}

export class JudgementSegments {
  /**
   * The shortest segment that is played, in seconds. A submission can name a single point in time (start equal to
   * end); a segment without length cannot be played: the player would do nothing but jump back to its start.
   */
  static readonly MIN_LENGTH = 1;

  /**
   * Determines the segment to play for a temporal answer.
   *
   * @param startMs Start of the answer in milliseconds (may be missing).
   * @param endMs End of the answer in milliseconds (may be missing).
   * @param context True, if temporal context is to be added around a short answer.
   * @param padding The temporal context that is added before and after the answer, in seconds.
   * @param tooShort Answers shorter than this (in seconds) receive temporal context, if it is asked for.
   */
  static of(startMs: number | null | undefined, endMs: number | null | undefined, context = false, padding = 3, tooShort = 10): JudgementSegment {
    const startValue = Number(startMs ?? 0);
    const endValue = Number(endMs ?? 0);
    let from = startValue > 0 && isFinite(startValue) ? Math.floor(startValue / 1000) : 0;
    let to = endValue > 0 && isFinite(endValue) ? Math.ceil(endValue / 1000) : from;
    if (to < from) {
      to = from;
    }
    if (to - from < JudgementSegments.MIN_LENGTH) {
      to = from + JudgementSegments.MIN_LENGTH;
    }
    let start = from;
    let end = to;
    if (context && to - from < tooShort) {
      start = Math.max(0, from - padding);
      end = to + padding;
    }
    return { start, end, from, to };
  }

  /**
   * Fits a segment into a video of the given duration: a segment that reaches beyond the end of the video ends with
   * the video, and a segment that lies beyond the end altogether becomes the last bit of the video.
   *
   * @param segment The segment as determined by {@link of}.
   * @param duration The duration of the video in seconds; anything but a positive, finite number leaves the segment unchanged.
   */
  static fit(segment: JudgementSegment, duration: number): JudgementSegment {
    if (!(duration > 0) || !isFinite(duration)) {
      return segment;
    }
    const end = Math.min(segment.end, duration);
    let start = Math.min(segment.start, end);
    if (end - start < JudgementSegments.MIN_LENGTH) {
      start = Math.max(0, end - JudgementSegments.MIN_LENGTH);
    }
    const to = Math.max(start, Math.min(segment.to, end));
    const from = Math.max(start, Math.min(segment.from, to));
    return { start, end, from, to };
  }
}

/**
 * Plays a {@link JudgementSegment} of a video in a loop on a given video element.
 *
 * The player sets the source of the element itself and releases it again in {@link destroy}; a video element that
 * is merely removed from the page keeps its connection to the server and its decoder until the browser collects it.
 */
export class JudgementPlayer {
  /** Playback returns to the start once it is this close to the end (seconds). */
  private static readonly END_TOLERANCE = 0.05;

  private segment: JudgementSegment;
  /** False once the judge has paused the video; the player then does not start it again by itself. */
  private wantsToPlay = true;
  private destroyed = false;
  private readonly listeners: [string, EventListener][] = [];

  /**
   * @param video The video element to play on.
   * @param url The URL of the video file.
   * @param segment The segment to play.
   * @param onProgress Reports the position within the segment in percent and whether that position is temporal context.
   * @param onError Reports that the video cannot be played.
   */
  constructor(
    public readonly video: HTMLVideoElement,
    url: string,
    segment: JudgementSegment,
    private readonly onProgress: (percent: number, context: boolean) => void = () => {},
    private readonly onError: (message: string) => void = () => {}
  ) {
    this.segment = segment;
    this.listen('loadedmetadata', () => this.onMetadata());
    this.listen('loadeddata', () => this.resume());
    this.listen('timeupdate', () => this.onTimeUpdate());
    this.listen('ended', () => this.rewind());
    this.listen('error', () => this.onError(JudgementPlayer.describe(this.video.error)));
    /* The loop is played by this class: the 'loop' attribute would restart the whole video at its beginning. */
    this.video.loop = false;
    /* The media fragment makes the browser load the video at the start of the segment and not at its beginning. */
    this.video.src = segment.start > 0 ? `${url}#t=${segment.start}` : url;
  }

  /** The segment that is played; it may have been fitted to the duration of the video. */
  get playing(): JudgementSegment {
    return this.segment;
  }

  /** Starts playback, unless the judge has paused the video. */
  resume() {
    if (!this.destroyed && this.wantsToPlay) {
      this.play();
    }
  }

  /** Pauses a playing video and plays a paused one. */
  togglePlaying() {
    if (this.destroyed) {
      return;
    }
    if (this.video.paused || this.video.ended) {
      this.wantsToPlay = true;
      if (this.video.ended) {
        this.rewind();
      } else {
        this.play();
      }
    } else {
      this.wantsToPlay = false;
      this.video.pause();
    }
  }

  /**
   * Jumps to a position within the segment.
   *
   * @param fraction The position, from 0 (start of the segment) to 1 (its end).
   */
  seekTo(fraction: number) {
    if (this.destroyed || !isFinite(fraction)) {
      return;
    }
    const f = Math.min(1, Math.max(0, fraction));
    this.setTime(this.segment.start + f * (this.segment.end - this.segment.start));
  }

  /** Stops playback and releases the video: its connection to the server is closed and its decoder freed. */
  destroy() {
    if (this.destroyed) {
      return;
    }
    this.destroyed = true;
    this.listeners.forEach(([type, listener]) => this.video.removeEventListener(type, listener));
    this.listeners.length = 0;
    try {
      this.video.pause();
      this.video.removeAttribute('src');
      this.video.load();
    } catch (e) {
      /* Nothing to release. */
    }
  }

  private listen(type: string, handler: () => void) {
    const listener: EventListener = () => {
      if (!this.destroyed) {
        handler();
      }
    };
    this.video.addEventListener(type, listener);
    this.listeners.push([type, listener]);
  }

  private onMetadata() {
    this.segment = JudgementSegments.fit(this.segment, this.video.duration);
    if (Math.abs(this.video.currentTime - this.segment.start) > 0.3) {
      this.setTime(this.segment.start);
    }
  }

  private onTimeUpdate() {
    const s = this.segment;
    const t = this.video.currentTime;
    const length = s.end - s.start;
    /* Temporal context is what lies between the start of the segment and the submitted part, and between that part and the end. */
    const context = (s.start < s.from && t < s.from) || (s.to < s.end && t > s.to);
    this.onProgress(length > 0 ? Math.min(100, Math.max(0, ((t - s.start) / length) * 100)) : 0, context);
    if (this.video.seeking) {
      return; /* A jump is under way; its position is not final yet. */
    }
    if (t >= s.end - JudgementPlayer.END_TOLERANCE) {
      this.rewind();
    } else if (t < s.start - 1) {
      this.setTime(s.start); /* Before the segment, e.g., because the browser has started the video at its beginning. */
    }
  }

  /** Returns to the start of the segment and continues to play, unless the judge has paused the video. */
  private rewind() {
    this.setTime(this.segment.start);
    if (this.wantsToPlay) {
      this.play();
    }
  }

  private setTime(seconds: number) {
    try {
      this.video.currentTime = seconds;
    } catch (e) {
      /* The video is not ready for a jump yet; 'loadedmetadata' positions it. */
    }
  }

  private play() {
    try {
      const promise = this.video.play();
      if (promise && typeof promise.catch === 'function') {
        /* The promise is rejected when playback is interrupted, e.g., by a jump or because the video is removed. */
        promise.catch(() => {});
      }
    } catch (e) {
      /* Playback cannot be started now; the next 'loadeddata' tries again. */
    }
  }

  private static describe(error: MediaError | null): string {
    switch (error?.code) {
      case 2:
        return 'The video could not be loaded (network error). Check the connection to the server.';
      case 3:
        return 'The video could not be decoded by this browser.';
      case 4:
        return 'The video could not be loaded or its format is not supported by this browser.';
      default:
        return 'The video cannot be played.';
    }
  }
}
