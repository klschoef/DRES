import { Component, OnDestroy, OnInit } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, RouterModule } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatButtonToggleModule } from '@angular/material/button-toggle';
import { MatDialog } from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatIconModule } from '@angular/material/icon';
import { MatSelectModule } from '@angular/material/select';
import { MatSlideToggleModule } from '@angular/material/slide-toggle';
import { MatSnackBar } from '@angular/material/snack-bar';
import { MatTooltipModule } from '@angular/material/tooltip';
import { Observable, of, Subject, Subscription, timer } from 'rxjs';
import { catchError, exhaustMap, map, startWith, switchMap } from 'rxjs/operators';
import { ApiJudgementHistoryTask, ApiJudgementOverviewEntry, ApiVerdictStatus, EvaluationAdministratorService } from '../../../openapi';
import { ConfirmationDialogComponent, ConfirmationDialogComponentData } from '../shared/confirmation-dialog/confirmation-dialog.component';
import { describeSubmission, JudgementReplay, outcomeClass, outcomeLabel, outcomeNote, OverviewTile, ReplayEvent, span } from './judgement-replay';

import { arrangeTiles, OVERVIEW_SORTS, OVERVIEW_STATES, OverviewSort, OverviewState } from './judgement-overview-arrange';
import { SubmissionView, SubmissionViewDialogData, SubmissionViewDialogResult } from './submission-view/submission-view';
import { SubmissionViewDialogComponent } from './submission-view/submission-view-dialog.component';
import { MatInputModule } from '@angular/material/input';

/**
 * The judgement overview for administrators: one tile per submission that is in judgement, with the user who has
 * submitted it and the judge who is looking at it. Once a submission has its verdict, the tile shows it for a few
 * seconds and then disappears. New submissions are added at the end.
 *
 * The overview is either live (for a running evaluation) or a replay of the recorded history of the judgement of
 * a task, which also exists for evaluations that have ended.
 *
 * In the live overview, the administrator can select submissions that wait for their verdict (with or without a
 * judge looking at them) and rate them.
 */
@Component({
  selector: 'app-judgement-overview',
  standalone: true,
  imports: [
    CommonModule,
    FormsModule,
    RouterModule,
    MatButtonModule,
    MatButtonToggleModule,
    MatFormFieldModule,
    MatInputModule,
    MatIconModule,
    MatSelectModule,
    MatSlideToggleModule,
    MatTooltipModule,
  ],
  templateUrl: './judgement-overview.component.html',
  styleUrls: ['./judgement-overview.component.scss'],
})
export class JudgementOverviewComponent implements OnInit, OnDestroy {
  /** How long a submission stays on display after it has received its verdict; the server lists it for as long (milliseconds). */
  static readonly HOLD = 5000;

  /** A tile fades during the last part of that time (milliseconds). */
  static readonly FADE = 1000;

  /** How often the live overview asks the server (milliseconds). */
  static readonly LIVE_INTERVAL = 1000;

  /** How often the display is brought up to date: the replay moves on, the times on the tiles of the live overview run (milliseconds). */
  static readonly STEP = 200;

  /** With "skip pauses", a time without any event that is longer than this is skipped in the replay (milliseconds). */
  static readonly PAUSE = 20000;

  readonly speeds = [1, 2, 5, 10, 30];

  runId = '';
  /** The name of the evaluation, once known. */
  name: string | null = null;
  /** True, if the evaluation is running, i.e., if there is a live overview. */
  active = false;
  /** The tasks with a recorded history of their judgement. */
  tasks: ApiJudgementHistoryTask[] = [];
  /** False until the server has answered for the first time. */
  loaded = false;
  message: string | null = null;

  mode: 'live' | 'replay' = 'live';
  /** The tiles that are shown: those that match the filter, in the chosen order. */
  tiles: OverviewTile[] = [];
  /** All submissions that are in judgement, in the order of their arrival. */
  private allTiles: OverviewTile[] = [];

  /* Sorting and filtering. */
  readonly sorts = OVERVIEW_SORTS;
  readonly states = OVERVIEW_STATES;
  sort: OverviewSort = 'arrival';
  descending = false;
  filter = '';
  state: OverviewState = 'all';
  /** Numbers that go with the tiles. */
  waiting = 0;
  withJudge = 0;
  judges: string[] = [];
  /** In a replay: the submissions that have arrived and the verdicts judges have given so far. */
  submissions = 0;
  verdicts = 0;

  /* The replay. */
  taskId: string | null = null;
  replay: JudgementReplay | null = null;
  time = 0;
  playing = false;
  speed = 1;
  skipPauses = true;

  /** Live: the submissions the administrator has selected, by the ID of their answer set. */
  selected = new Set<string>();
  /** The number of submissions that can be selected: those that wait for their verdict. */
  selectable = 0;
  /** True, while a verdict of the administrator is on its way to the server. */
  rating = false;
  /** The submission that was selected or deselected last; with the shift key, the next click reaches from there. */
  private anchor: string | null = null;

  private liveSub: Subscription | null = null;
  /** Asks the server for the live overview right away, without waiting for the next turn. */
  private readonly refresh = new Subject<void>();
  /** Live: the tiles as the server has listed them last, and when that was (a time of the clock of the page). */
  private liveTiles: OverviewTile[] = [];
  private liveAt = 0;
  private timer: ReturnType<typeof setInterval> | null = null;
  /** The time of the last step of the replay (a time of the clock of the page). */
  private lastStep = 0;

  constructor(
    private route: ActivatedRoute,
    private service: EvaluationAdministratorService,
    private dialog: MatDialog,
    private snackBar: MatSnackBar
  ) {}

  ngOnInit(): void {
    this.runId = this.route.snapshot.paramMap.get('runId') ?? '';
    const task = this.route.snapshot.queryParamMap.get('task');
    this.service.getApiV2EvaluationAdminByEvaluationIdJudgeHistory(this.runId).subscribe({
      next: (history) => {
        this.loaded = true;
        this.name = history.name ?? null;
        this.active = history.active;
        this.tasks = history.tasks ?? [];
        if (task || !this.active) {
          this.startReplay(task);
        } else {
          this.startLive();
        }
      },
      error: (err) => {
        this.loaded = true;
        this.message = `The judgement overview could not be loaded (${err?.error?.description ?? err?.status ?? 'no answer'}).`;
      },
    });
  }

  ngOnDestroy(): void {
    this.halt();
  }

  /** Switches between the live overview and the replay. */
  setMode(mode: 'live' | 'replay') {
    if (mode === this.mode) {
      return;
    }
    if (mode === 'live') {
      this.startLive();
    } else {
      /* The list of tasks may have grown since the page was opened. */
      this.service.getApiV2EvaluationAdminByEvaluationIdJudgeHistory(this.runId).subscribe({
        next: (history) => {
          this.tasks = history.tasks ?? [];
          this.active = history.active;
          this.startReplay(this.taskId);
        },
        error: () => this.startReplay(this.taskId),
      });
    }
  }

  // ------------------------------------------------------------------------------------------------ live

  private startLive() {
    this.halt();
    this.mode = 'live';
    this.message = null;
    this.show([], 0, 0);
    this.liveSub = this.refresh
      .pipe(
        startWith(undefined),
        /* A refresh starts the turns anew, so that the server is not asked twice in a row. */
        switchMap(() => timer(0, JudgementOverviewComponent.LIVE_INTERVAL)),
        exhaustMap(() =>
          this.service.getApiV2EvaluationAdminByEvaluationIdJudgeOverview(this.runId).pipe(
            catchError((err) => {
              if (err?.status === 404) {
                /* The evaluation has ended: what is left is the replay. */
                this.active = false;
                this.message = 'The evaluation is not running anymore.';
                this.halt();
                this.show([], 0, 0);
              } else {
                this.message = `The server does not answer (${err?.error?.description ?? err?.status ?? 'no answer'}).`;
              }
              return of(null as ApiJudgementOverviewEntry[]);
            })
          )
        )
      )
      .subscribe((entries) => {
        if (entries != null && this.mode === 'live') {
          this.message = null;
          this.liveTiles = entries.map((entry) => JudgementOverviewComponent.tileOf(entry));
          this.liveAt = performance.now();
          this.renderLive();
        }
      });
    /* Between the answers of the server, the times on the tiles run on and tiles with a verdict fade and leave in time. */
    this.timer = setInterval(() => this.renderLive(), JudgementOverviewComponent.STEP);
  }

  /** Shows the tiles of the live overview as they are by now, some time after the server has listed them. */
  private renderLive() {
    const passed = Math.max(0, performance.now() - this.liveAt);
    const tiles: OverviewTile[] = [];
    for (const tile of this.liveTiles) {
      if (tile.verdict) {
        const resolvedFor = (tile.resolvedFor ?? 0) + passed;
        if (resolvedFor <= JudgementOverviewComponent.HOLD) {
          tiles.push({ ...tile, resolvedFor });
        }
      } else {
        tiles.push({ ...tile, waiting: tile.waiting + passed, judgeFor: tile.judge ? (tile.judgeFor ?? 0) + passed : tile.judgeFor });
      }
    }
    this.show(tiles, 0, 0);
  }

  /** A submission as the server lists it, as a tile. */
  private static tileOf(entry: ApiJudgementOverviewEntry): OverviewTile {
    return {
      id: entry.answerSet,
      user: entry.user,
      team: entry.team,
      task: entry.task,
      item: entry.item,
      start: entry.start,
      end: entry.end,
      text: entry.text,
      waiting: entry.waiting,
      judge: entry.judge,
      judgeFor: entry.judgeFor,
      verdict: entry.verdict,
      how: entry.how as OverviewTile['how'],
      by: entry.by,
      resolvedFor: entry.resolvedFor,
    };
  }

  // ------------------------------------------------------------------------------------------------ rating

  /** True, if the tile can be selected: in the live overview, as long as the submission waits for its verdict. */
  canSelect(tile: OverviewTile): boolean {
    return this.mode === 'live' && !tile.verdict;
  }

  /**
   * Selects or deselects a submission. With the shift key, all submissions from the one that was clicked before
   * to this one follow it.
   */
  toggle(tile: OverviewTile, event?: MouseEvent | KeyboardEvent) {
    if (!this.canSelect(tile) || this.rating) {
      return;
    }
    event?.preventDefault();
    const select = !this.selected.has(tile.id);
    const from = event?.shiftKey && this.anchor !== null ? this.tiles.findIndex((t) => t.id === this.anchor) : -1;
    const to = this.tiles.findIndex((t) => t.id === tile.id);
    const range = from >= 0 && to >= 0 ? this.tiles.slice(Math.min(from, to), Math.max(from, to) + 1) : [tile];
    for (const other of range) {
      if (!this.canSelect(other)) {
        continue;
      }
      if (select) {
        this.selected.add(other.id);
      } else {
        this.selected.delete(other.id);
      }
    }
    this.anchor = tile.id;
  }

  /** Selects all submissions that wait for their verdict. */
  selectAll() {
    this.tiles.filter((tile) => this.canSelect(tile)).forEach((tile) => this.selected.add(tile.id));
  }

  deselectAll() {
    this.selected.clear();
    this.anchor = null;
  }

  /**
   * Rates the selected submissions. More than one submission at a time needs a confirmation.
   *
   * @param verdict The verdict: CORRECT, WRONG or UNDECIDABLE.
   */
  rate(verdict: ApiVerdictStatus) {
    const ids = Array.from(this.selected);
    if (ids.length === 0 || this.rating || this.mode !== 'live') {
      return;
    }
    if (ids.length === 1) {
      this.send(ids, verdict);
      return;
    }
    const word = JudgementOverviewComponent.verdictWord(verdict);
    this.dialog
      .open(ConfirmationDialogComponent, {
        data: {
          text:
            `Rate the ${ids.length} selected submissions as ${word}? ` +
            `Other submissions of the same segments receive the verdict as well, and submissions a judge is looking at are taken from that judge.`,
          color: 'warn',
        } as ConfirmationDialogComponentData,
      })
      .afterClosed()
      .subscribe((confirmed) => {
        if (confirmed) {
          /* What has received its verdict in the meantime is not selected anymore. */
          this.send(ids.filter((id) => this.selected.has(id)), verdict);
        }
      });
  }

  private send(ids: string[], verdict: ApiVerdictStatus) {
    if (ids.length === 0 || this.rating) {
      return;
    }
    this.rating = true;
    this.service.postApiV2EvaluationAdminByEvaluationIdJudgeVerdict(this.runId, { answerSets: ids, verdict }).subscribe({
      next: (status) => {
        this.rating = false;
        ids.forEach((id) => this.selected.delete(id));
        this.snackBar.open(status?.description ?? 'Done.', null, { duration: 5000 });
        this.refresh.next();
      },
      error: (err) => {
        this.rating = false;
        this.snackBar.open(`The verdict could not be placed (${err?.error?.description ?? err?.status ?? 'no answer'}).`, null, { duration: 8000 });
        this.refresh.next();
      },
    });
  }

  private static verdictWord(verdict: ApiVerdictStatus): string {
    return verdict === 'CORRECT' ? 'correct' : verdict === 'WRONG' ? 'wrong' : 'undecided';
  }

  // ------------------------------------------------------------------------------------------------ replay

  /**
   * Starts the replay of a task.
   *
   * @param taskId The ID of the task; the most recent one with a history if null (or unknown).
   */
  private startReplay(taskId: string | null) {
    this.halt();
    this.mode = 'replay';
    this.message = null;
    this.replay = null;
    this.show([], 0, 0);
    if (this.tasks.length === 0) {
      this.taskId = null;
      return;
    }
    this.selectTask(this.tasks.some((t) => t.taskId === taskId) ? taskId : this.tasks[this.tasks.length - 1].taskId);
  }

  /** Loads the history of a task and plays it from the beginning. */
  selectTask(taskId: string) {
    this.pause();
    this.taskId = taskId;
    this.replay = null;
    this.service.getApiV2EvaluationAdminByEvaluationIdJudgeHistoryByTaskId(this.runId, taskId).subscribe({
      next: (events) => {
        if (this.mode !== 'replay' || this.taskId !== taskId) {
          return;
        }
        this.replay = new JudgementReplay(events as ReplayEvent[]);
        this.message = this.replay.events.length === 0 ? 'Nothing has been recorded for this task.' : null;
        this.time = this.replay.start;
        this.render();
        if (this.replay.events.length > 0) {
          this.play();
        }
      },
      error: (err) => {
        this.message = `The history could not be loaded (${err?.error?.description ?? err?.status ?? 'no answer'}).`;
      },
    });
  }

  togglePlaying() {
    if (this.playing) {
      this.pause();
    } else {
      if (this.replay && this.time >= this.replay.end) {
        this.time = this.replay.start; /* At the end: once more from the beginning. */
      }
      this.play();
    }
  }

  /** Plays the replay from the beginning. */
  restart() {
    if (this.replay) {
      this.time = this.replay.start;
      this.render();
      this.play();
    }
  }

  /** Moves the replay to a point in time (from the slider). */
  seek(value: string | number) {
    if (this.replay) {
      this.time = Math.min(this.replay.end, Math.max(this.replay.start, Number(value)));
      this.render();
    }
  }

  private play() {
    if (!this.replay || this.playing) {
      return;
    }
    this.playing = true;
    this.lastStep = performance.now();
    this.timer = setInterval(() => this.advance(), JudgementOverviewComponent.STEP);
  }

  private pause() {
    this.playing = false;
    if (this.timer !== null) {
      clearInterval(this.timer);
      this.timer = null;
    }
  }

  /** Moves the replay on by one step. */
  private advance() {
    const replay = this.replay;
    if (!replay) {
      this.pause();
      return;
    }
    /* The replay follows the clock: a step that comes late is a longer step. */
    const now = performance.now();
    let time = this.time + Math.max(0, now - this.lastStep) * this.speed;
    this.lastStep = now;
    if (this.skipPauses) {
      const next = replay.nextAfter(this.time);
      if (next !== null && next - this.time > JudgementOverviewComponent.PAUSE) {
        time = Math.max(time, next - 2000);
      }
    }
    /* The last verdicts stay on display for a moment; then the replay stops at the end. */
    if (time >= replay.end + JudgementOverviewComponent.HOLD * this.speed) {
      this.time = replay.end;
      this.pause();
      this.render();
      return;
    }
    this.time = time;
    this.render();
  }

  /** Shows the submissions that were in judgement at the time of the replay. */
  private render() {
    if (!this.replay) {
      this.show([], 0, 0);
      return;
    }
    /* A verdict stays on display for the same time as in the live overview, whatever the speed. */
    const state = this.replay.stateAt(this.time, JudgementOverviewComponent.HOLD * this.speed);
    this.show(state.tiles, state.submissions, state.verdicts);
  }

  // ------------------------------------------------------------------------------------------------ display

  private show(tiles: OverviewTile[], submissions: number, verdicts: number) {
    this.allTiles = tiles;
    this.submissions = submissions;
    this.verdicts = verdicts;
    this.waiting = tiles.filter((t) => !t.verdict && !t.judge).length;
    this.withJudge = tiles.filter((t) => !t.verdict && !!t.judge).length;
    this.judges = Array.from(new Set(tiles.filter((t) => !t.verdict && !!t.judge).map((t) => t.judge))).sort();
    this.arrange();
  }

  /** Sorts and filters the tiles as chosen; called whenever the tiles or the choice have changed. */
  arrange() {
    this.tiles = arrangeTiles(this.allTiles, this.sort, this.descending, this.filter, this.state);

    /* Only submissions that are on display and still wait for their verdict stay selected. */
    const pending = new Set(this.tiles.filter((t) => this.canSelect(t)).map((t) => t.id));
    this.selectable = pending.size;
    this.selected.forEach((id) => {
      if (!pending.has(id)) {
        this.selected.delete(id);
      }
    });
    if (this.anchor !== null && !pending.has(this.anchor)) {
      this.anchor = null;
    }
  }

  private halt() {
    this.liveSub?.unsubscribe();
    this.liveSub = null;
    this.liveTiles = [];
    this.pause();
  }

  /** The number of submissions in judgement, of which [tiles] are shown. */
  get inJudgement(): number {
    return this.allTiles.length;
  }

  /** True, if not everything is shown, or not in the order of arrival. */
  get arranged(): boolean {
    return this.sort !== 'arrival' || this.descending || this.state !== 'all' || this.filter.trim().length > 0;
  }

  /** Shows everything again, in the order of arrival. */
  resetArrangement() {
    this.sort = 'arrival';
    this.descending = false;
    this.filter = '';
    this.state = 'all';
    this.arrange();
  }

  toggleDirection() {
    this.descending = !this.descending;
    this.arrange();
  }

  /** What the button for the direction says: for the order of arrival, which end is first. */
  get directionHint(): string {
    if (this.sort === 'arrival') {
      return this.descending ? 'The latest first (click for the earliest first)' : 'The earliest first (click for the latest first)';
    }
    return this.descending ? 'Descending (click for ascending)' : 'Ascending (click for descending)';
  }

  sortHint(): string {
    return this.sorts.find((s) => s.value === this.sort)?.hint ?? '';
  }

  // ------------------------------------------------------------------------------------------------ looking at a submission

  /**
   * Opens a submission the way the judge view shows it: the description of the task and the segment of the video
   * (or the picture, or the text). In the live overview, a submission that waits for its verdict can be rated there.
   */
  view(tile: OverviewTile, event?: Event) {
    /* The click is for the button, not for the tile it is on (which it would select). */
    event?.stopPropagation();
    event?.preventDefault();
    const data: SubmissionViewDialogData = {
      title: `${tile.user} · ${tile.task} · ${describeSubmission(tile)}`,
      load: () => this.service.getApiV2EvaluationAdminByEvaluationIdJudgeViewByAnswerSetId(this.runId, tile.id) as Observable<SubmissionView>,
      rate:
        this.mode === 'live' && this.active
          ? (verdict) => this.service.postApiV2EvaluationAdminByEvaluationIdJudgeVerdict(this.runId, { answerSets: [tile.id], verdict }).pipe(map((status) => status?.description ?? 'Done.'))
          : undefined,
    };
    this.dialog
      .open(SubmissionViewDialogComponent, { data, width: 'min(1100px, 96vw)', maxWidth: '96vw', maxHeight: '96vh', autoFocus: false, panelClass: 'submission-view-panel' })
      .afterClosed()
      .subscribe((result: SubmissionViewDialogResult | undefined) => {
        if (result?.rated) {
          this.selected.delete(tile.id);
          this.snackBar.open(result.message, null, { duration: 5000 });
          this.refresh.next();
        }
      });
  }

  /** Keys on the button are for the button, not for the tile it is on. */
  stop(event: Event) {
    event.stopPropagation();
  }

  trackTile(index: number, tile: OverviewTile) {
    return tile.id;
  }

  trackTask(index: number, task: ApiJudgementHistoryTask) {
    return task.taskId;
  }

  outcome = outcomeClass;
  label = outcomeLabel;
  note = outcomeNote;
  what = describeSubmission;
  span = span;

  /**
   * A tile with a verdict fades during the last moments in which it is on display.
   *
   * @return How visible the tile is, from 1 (fully) to 0 (not at all); null for a tile that does not fade.
   */
  opacity(tile: OverviewTile): number | null {
    if (!tile.verdict || tile.resolvedFor == null) {
      return null;
    }
    const shown = this.mode === 'replay' ? tile.resolvedFor / this.speed : tile.resolvedFor;
    const fading = shown - (JudgementOverviewComponent.HOLD - JudgementOverviewComponent.FADE);
    return fading <= 0 ? null : Math.max(0, Math.round((1 - fading / JudgementOverviewComponent.FADE) * 100) / 100);
  }

  /** The details of a tile for its tooltip. */
  details(tile: OverviewTile): string {
    const lines = [`${tile.user} (team ${tile.team})`, `${tile.task}: ${describeSubmission(tile)}`];
    if (tile.verdict) {
      lines.push(`${outcomeLabel(tile)} (${outcomeNote(tile)}) after ${span(tile.waiting)} in judgement`);
    } else if (tile.judge) {
      lines.push(`${tile.judge} has been looking at it for ${span(tile.judgeFor)}; in judgement for ${span(tile.waiting)}`);
    } else {
      lines.push(`waiting for a judge for ${span(tile.waiting)}`);
    }
    if (this.canSelect(tile)) {
      lines.push(this.selected.has(tile.id) ? 'selected (click to deselect)' : 'click to select');
    }
    return lines.join('\n');
  }

  /** The point in time the replay is at; it does not go beyond the end of the recording. */
  get position(): number {
    return this.replay ? Math.min(this.time, this.replay.end) : this.time;
  }

  /** The time that has passed in the replay and its whole duration. */
  get elapsed(): string {
    return this.replay ? span(this.position - this.replay.start) : '';
  }

  get total(): string {
    return this.replay ? span(this.replay.duration) : '';
  }
}
