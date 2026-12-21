/*
 * The sound effects of the viewer for submissions: which sounds to play (SubmissionSoundTracker) and how they are
 * played (ViewerSoundPlayer). Plain TypeScript without Angular, so that both parts can be tested on their own.
 */

/** The kinds of sounds for submissions: judged as correct, judged as wrong, or received and not judged yet. */
export type SoundKind = 'correct' | 'wrong' | 'pending';

/** A sound to play. */
export interface SoundEvent {
  kind: SoundKind;
  /**
   * For a correct submission: how many points it was worth, from 0 (none) to 1 (as many as the best score of the
   * task so far). The more points, the higher the sound. 0.5 if the points are not known.
   */
  level: number;
}

/** What the tracker needs to know about a submission. */
export interface TrackedSubmission {
  teamId?: string;
  answers?: { status?: string }[];
}

interface Counts {
  correct: number;
  wrong: number;
  pending: number;
}

/** At most this many sounds are played for one update. */
export const MAX_SOUNDS_PER_UPDATE = 8;
/** At most this many sounds of one kind are played for one team and one update. */
const MAX_SOUNDS_PER_TEAM = 3;

/**
 * Compares the submissions and scores of a task with those of the previous update and returns the sounds to play:
 * one per newly correct, newly wrong and newly received (not yet judged) submission.
 */
export class SubmissionSoundTracker {
  private key: string | null = null;
  private counts = new Map<string, Counts>();
  private scores = new Map<string, number>();

  /**
   * @param key Identifies the task the submissions belong to. When it changes, nothing is played: the submissions
   * are then the starting point for the next update (e.g., when the viewer is opened in the middle of a task).
   * @param submissions All submissions of the task.
   * @param scores The current score of every team for the task, or null if not known.
   * @return The sounds to play: correct submissions first (fewest points first), then wrong ones, then pending ones.
   */
  update(key: string, submissions: TrackedSubmission[], scores: Map<string, number> | null): SoundEvent[] {
    const counts = new Map<string, Counts>();
    (submissions ?? []).forEach((submission) => {
      const teamId = submission.teamId ?? '';
      let c = counts.get(teamId);
      if (c == null) {
        c = { correct: 0, wrong: 0, pending: 0 };
        counts.set(teamId, c);
      }
      (submission.answers ?? []).forEach((answer) => {
        if (answer.status === 'CORRECT') {
          c.correct++;
        } else if (answer.status === 'WRONG') {
          c.wrong++;
        } else if (answer.status === 'INDETERMINATE') {
          c.pending++;
        }
      });
    });

    const previousCounts = this.counts;
    const previousScores = this.scores;
    const first = key !== this.key;
    this.key = key;
    this.counts = counts;
    if (scores != null) {
      this.scores = new Map(scores);
    } else if (first) {
      this.scores = new Map();
    }
    if (first) {
      return [];
    }

    /* Points are compared to the best score of the task so far. */
    let best = 0;
    scores?.forEach((score) => (best = Math.max(best, score)));

    const correct: SoundEvent[] = [];
    const wrong: SoundEvent[] = [];
    const pending: SoundEvent[] = [];
    counts.forEach((now, teamId) => {
      const before = previousCounts.get(teamId) ?? { correct: 0, wrong: 0, pending: 0 };
      const newCorrect = Math.min(MAX_SOUNDS_PER_TEAM, Math.max(0, now.correct - before.correct));
      const newWrong = Math.min(MAX_SOUNDS_PER_TEAM, Math.max(0, now.wrong - before.wrong));
      const newPending = Math.min(MAX_SOUNDS_PER_TEAM, Math.max(0, now.pending - before.pending));
      if (newCorrect > 0) {
        let level = 0.5;
        if (scores != null && best > 0) {
          const gained = Math.max(0, (scores.get(teamId) ?? 0) - (previousScores.get(teamId) ?? 0));
          level = Math.max(0, Math.min(1, gained / best));
        }
        for (let i = 0; i < newCorrect; i++) {
          correct.push({ kind: 'correct', level });
        }
      }
      for (let i = 0; i < newWrong; i++) {
        wrong.push({ kind: 'wrong', level: 0 });
      }
      for (let i = 0; i < newPending; i++) {
        pending.push({ kind: 'pending', level: 0 });
      }
    });
    correct.sort((a, b) => a.level - b.level);
    return [...correct, ...wrong, ...pending].slice(0, MAX_SOUNDS_PER_UPDATE);
  }
}

/**
 * The playback rate for a correct submission: from about 0.75 (a fourth lower than the original sound) for no
 * points to about 1.5 (a fifth higher) for the most points.
 */
export function rateForLevel(level: number): number {
  const clamped = Math.max(0, Math.min(1, isNaN(level) ? 0.5 : level));
  return Math.pow(2, (-5 + 12 * clamped) / 12);
}

/** Time between two sounds that are played for the same update, in seconds. */
const STAGGER = 0.11;

/** The sound files, by name. */
const SAMPLES = ['correct', 'wrong', 'applause', 'sad_trombone'] as const;
export type SampleName = (typeof SAMPLES)[number];

/**
 * Plays the sound effects with the Web Audio API. Unlike a single audio element, this can play several sounds at
 * (almost) the same time, play the same sound again while it is still playing, and change the pitch of a sound.
 *
 * Browsers only allow a page to play sound after the user has clicked or pressed a key on it. Until then the player
 * is blocked; it starts by itself with the first click or key press on the page.
 */
export class ViewerSoundPlayer {
  private context: AudioContext | null = null;
  private readonly buffers = new Map<string, AudioBuffer>();
  private readonly unlock = () => this.resume();
  private destroyed = false;

  /**
   * @param baseUrl Where the sound files are (with a slash at the end).
   */
  constructor(private readonly baseUrl: string = '/immutable/assets/audio/') {}

  /** Prepares the player and loads the sound files. */
  init(): void {
    const AudioContextClass: typeof AudioContext = (window as any).AudioContext ?? (window as any).webkitAudioContext;
    if (AudioContextClass == null || this.context != null) {
      return;
    }
    try {
      this.context = new AudioContextClass();
    } catch (e) {
      this.context = null;
      return;
    }
    ['pointerdown', 'keydown', 'touchstart'].forEach((type) => document.addEventListener(type, this.unlock, true));
    SAMPLES.forEach((name) => this.load(name));
  }

  /** True, if the browser does not let the page play sound yet (no click or key press on the page so far). */
  get blocked(): boolean {
    return this.context != null && this.context.state === 'suspended';
  }

  /** Asks the browser to let the page play sound; this only works in reaction to a click or key press. */
  resume(): Promise<void> {
    if (this.context == null || this.context.state !== 'suspended') {
      return Promise.resolve();
    }
    return this.context.resume().catch(() => {});
  }

  /** Stops everything and releases the audio device. */
  destroy(): void {
    this.destroyed = true;
    ['pointerdown', 'keydown', 'touchstart'].forEach((type) => document.removeEventListener(type, this.unlock, true));
    this.context?.close().catch(() => {});
    this.context = null;
    this.buffers.clear();
  }

  /**
   * Plays the given sounds shortly one after the other.
   *
   * @return The number of sounds that are played (0 while the player is blocked).
   */
  playEvents(events: SoundEvent[]): number {
    const context = this.context;
    if (context == null || context.state !== 'running' || events.length === 0) {
      return 0;
    }
    /* Several sounds at once are played more quietly, so that they do not add up to a loud noise. */
    const volume = Math.max(0.35, 1 / Math.sqrt(events.length));
    events.forEach((event, index) => {
      const when = context.currentTime + 0.02 + index * STAGGER;
      if (event.kind === 'correct') {
        const rate = rateForLevel(event.level);
        if (!this.start('correct', rate, volume, when)) {
          this.tone(660 * rate, 0.28, 'triangle', 0.5 * volume, when);
        }
      } else if (event.kind === 'wrong') {
        if (!this.start('wrong', 1, volume, when)) {
          this.tone(170, 0.3, 'sawtooth', 0.3 * volume, when);
        }
      } else {
        /* Received, but not judged yet: a short, quiet tick. */
        this.tone(520, 0.07, 'sine', 0.22 * volume, when);
      }
    });
    return events.length;
  }

  /**
   * Plays one of the sound files as it is.
   *
   * @return True, if the sound is played.
   */
  playSample(name: SampleName): boolean {
    const context = this.context;
    if (context == null || context.state !== 'running') {
      return false;
    }
    return this.start(name, 1, 1, context.currentTime + 0.02);
  }

  /** Plays a loaded sound file with the given playback rate. Returns false, if the file is not available. */
  private start(name: string, rate: number, volume: number, when: number): boolean {
    const buffer = this.buffers.get(name);
    if (buffer == null || this.context == null) {
      return false;
    }
    const source = this.context.createBufferSource();
    source.buffer = buffer;
    source.playbackRate.value = rate;
    const gain = this.context.createGain();
    gain.gain.value = volume;
    source.connect(gain);
    gain.connect(this.context.destination);
    source.start(when);
    return true;
  }

  /** Plays a simple tone; used for the tick and where a sound file could not be loaded. */
  private tone(frequency: number, seconds: number, type: OscillatorType, volume: number, when: number): void {
    if (this.context == null) {
      return;
    }
    const oscillator = this.context.createOscillator();
    oscillator.type = type;
    oscillator.frequency.value = frequency;
    const gain = this.context.createGain();
    gain.gain.setValueAtTime(0, when);
    gain.gain.linearRampToValueAtTime(volume, when + 0.008);
    gain.gain.exponentialRampToValueAtTime(0.0001, when + seconds);
    oscillator.connect(gain);
    gain.connect(this.context.destination);
    oscillator.start(when);
    oscillator.stop(when + seconds + 0.02);
  }

  /** Loads and decodes a sound file. A file that cannot be loaded or decoded is replaced by a simple tone. */
  private load(name: string): void {
    fetch(`${this.baseUrl}${name}.ogg`)
      .then((response) => (response.ok ? response.arrayBuffer() : Promise.reject(new Error(String(response.status)))))
      .then((data) => {
        if (this.destroyed || this.context == null) {
          return null;
        }
        /* The callback form also works in browsers that do not return a promise here. */
        return new Promise<AudioBuffer>((resolve, reject) => this.context.decodeAudioData(data, resolve, reject));
      })
      .then((buffer) => {
        if (buffer != null && !this.destroyed) {
          this.buffers.set(name, buffer);
        }
      })
      .catch((reason) => console.warn(`[ViewerSoundPlayer] Could not load the sound '${name}':`, reason));
  }
}
