import { Component, OnDestroy, OnInit } from '@angular/core';
import { ActivatedRoute } from '@angular/router';
import { MatSnackBar } from '@angular/material/snack-bar';
import { BehaviorSubject, Subscription, timer } from 'rxjs';
import { catchError, exhaustMap, map } from 'rxjs/operators';
import { of } from 'rxjs';
import { ApiAnswer, ApiJudgementRequest, ApiOwnJudgement, ApiVerdictStatus, JudgementService } from '../../../openapi';
import { AppConfig } from '../app.config';
import { changedNote, changeNote, clockOf, describeAnswer, isWaitingPicture, othersNote, previewPath, verdictStyle, verdictWord } from './judgement-own';

/**
 * The verdicts a judge has given for the task the evaluation is at: a grid with what they have seen and how they
 * have rated it, most recent first. A click on a verdict shows the submission again, on a background in the colour
 * of the verdict, with the three verdicts to choose from: the judge can change their mind.
 *
 * A judge sees their own verdicts only, and nothing about whose submissions they are. Changing a verdict changes
 * the scores, takes the submissions along that have their verdict from it (the same segment, or one that overlaps
 * enough), and lets the rules for repeated videos and for the number of submissions per user decide anew; the
 * server does all that and says what it has done, which is shown as a note.
 */
@Component({
  selector: 'app-judgement-own',
  templateUrl: './judgement-own.component.html',
  styleUrls: ['./judgement-own.component.scss'],
  standalone: false,
})
export class JudgementOwnComponent implements OnInit, OnDestroy {
  /** How often the list is fetched again (milliseconds): somebody else may change a verdict, or the evaluation moves on. */
  static readonly REFRESH_MS = 5000;

  /** For this long the note about a change stays on display (milliseconds). */
  static readonly NOTE_MS = 8000;

  runId: string = null;

  /** The verdicts of the judge, most recent first; null until the first answer of the server. */
  entries: ApiOwnJudgement[] | null = null;

  /** When the list was received (milliseconds): the times of the verdicts are relative to it. */
  received = 0;

  /** Set, if the list could not be loaded. */
  failure: string | null = null;

  /** The verdict that is looked at; null while the grid is shown. */
  selected: ApiOwnJudgement | null = null;

  /** The submission of the verdict that is looked at, for the viewer of the judge view. */
  readonly request = new BehaviorSubject<ApiJudgementRequest | null>(null);

  /** True while a change is on its way to the server. */
  saving = false;

  /** What the last change has done; null if there is nothing to say. */
  note: string | null = null;

  private noteTimer: ReturnType<typeof setTimeout> | null = null;
  private refresh: Subscription | null = null;
  private routeSubscription: Subscription | null = null;

  readonly verdicts: ApiVerdictStatus[] = ['WRONG', 'UNDECIDABLE', 'CORRECT'];

  constructor(private route: ActivatedRoute, private judgementService: JudgementService, private snackBar: MatSnackBar, public config: AppConfig) {}

  ngOnInit(): void {
    this.routeSubscription = this.route.params.subscribe((params) => {
      this.runId = params['runId'];
      this.refresh?.unsubscribe();
      this.refresh = timer(0, JudgementOwnComponent.REFRESH_MS)
        .pipe(
          /* The next request waits for the answer to this one. */
          exhaustMap(() =>
            this.judgementService.getApiV2EvaluationByEvaluationIdJudgeOwn(this.runId).pipe(
              map((list) => ({ list, error: null as any })),
              catchError((error) => of({ list: null as ApiOwnJudgement[] | null, error }))
            )
          )
        )
        .subscribe(({ list, error }) => this.take(list, error));
    });
  }

  ngOnDestroy(): void {
    this.refresh?.unsubscribe();
    this.refresh = null;
    this.routeSubscription?.unsubscribe();
    this.routeSubscription = null;
    if (this.noteTimer != null) {
      clearTimeout(this.noteTimer);
      this.noteTimer = null;
    }
    this.pictureTimers.forEach((timer) => clearTimeout(timer));
    this.pictureTimers.clear();
    this.request.complete();
  }

  /** Takes a new list from the server, or the reason why there is none. */
  private take(list: ApiOwnJudgement[] | null, error: any): void {
    if (list == null) {
      /* What is on display stays; only without any list the page says that it has none. */
      this.failure = this.entries == null ? `Your verdicts could not be loaded${error?.status ? ' (' + error.status + ')' : ''}.` : null;
      return;
    }
    this.failure = null;
    this.entries = list;
    this.received = Date.now();
    if (this.selected != null) {
      const current = list.find((entry) => entry.token === this.selected.token && entry.validator === this.selected.validator);
      if (current == null) {
        /* The evaluation has moved on to another task: there is nothing to change anymore. */
        this.close();
      } else if (!this.saving) {
        this.selected = current;
      }
    }
  }

  /** Shows the submission of a verdict again. */
  open(entry: ApiOwnJudgement): void {
    this.selected = entry;
    this.request.next({ token: entry.token, validator: entry.validator, taskDescription: entry.taskDescription, answerSet: entry.answerSet });
    window.scrollTo?.({ top: 0 });
  }

  /** Back to the grid. */
  close(): void {
    this.selected = null;
    this.request.next(null);
  }

  /** Changes the verdict that is looked at. */
  change(verdict: ApiVerdictStatus): void {
    const entry = this.selected;
    if (entry == null || this.saving || !entry.changeable || entry.verdict === verdict) {
      return;
    }
    this.saving = true;
    this.judgementService
      .postApiV2EvaluationByEvaluationIdJudge(this.runId, { token: entry.token, validator: entry.validator, verdict })
      .subscribe({
        next: (result) => {
          this.saving = false;
          const changed = { ...entry, verdict, current: verdict, time: 0 };
          if (this.selected?.token === entry.token) {
            this.selected = changed;
          }
          if (this.entries != null) {
            /* Shown at once; the next list of the server has the rest (how many others have the verdict now). */
            this.entries = [changed, ...this.entries.filter((other) => other.token !== entry.token)];
            this.received = Date.now();
          }
          this.say(changeNote(verdict, result?.same, result?.ignored, result?.returned));
        },
        error: (error) => {
          this.saving = false;
          const why = error?.error?.description ?? error?.message ?? 'unknown error';
          this.snackBar.open(`The verdict could not be changed: ${why}`, null, { duration: 6000, verticalPosition: 'top' });
        },
      });
  }

  private say(text: string): void {
    this.note = text;
    if (this.noteTimer != null) {
      clearTimeout(this.noteTimer);
    }
    this.noteTimer = setTimeout(() => {
      this.noteTimer = null;
      this.note = null;
    }, JudgementOwnComponent.NOTE_MS);
  }

  trackEntry(index: number, entry: ApiOwnJudgement): string {
    return entry.validator + '|' + entry.token;
  }

  /** The first answer of a verdict's submission: what the grid shows of it. */
  answerOf(entry: ApiOwnJudgement): ApiAnswer | null {
    return entry?.answerSet?.answers?.[0] ?? null;
  }

  answersOf(entry: ApiOwnJudgement): ApiAnswer[] {
    return entry?.answerSet?.answers ?? [];
  }

  describe(entry: ApiOwnJudgement): string {
    return describeAnswer(this.answerOf(entry));
  }

  /** The address of the preview picture of a verdict's submission; null for a text, and for a picture that cannot be loaded. */
  preview(entry: ApiOwnJudgement): string | null {
    const path = previewPath(this.answerOf(entry));
    if (path == null || this.picturesFailed.has(path)) {
      return null;
    }
    const tries = this.pictureTries.get(path) ?? 0;
    /* Asked for again: the address differs, so that the browser does not show what it has. */
    return this.config.resolveApiUrl(path) + (tries > 0 ? `?again=${tries}` : '');
  }

  /** How often a preview picture that was not ready is asked for again, and how long after the last time (milliseconds). */
  static readonly PICTURE_TRIES = 8;
  static readonly PICTURE_RETRY_MS = 1500;

  private pictureTries = new Map<string, number>();
  private picturesFailed = new Set<string>();
  private pictureTimers = new Set<ReturnType<typeof setTimeout>>();

  /** A preview picture has been loaded: if it is the one the server sends while it makes the preview, it is asked for again. */
  pictureLoaded(entry: ApiOwnJudgement, picture: { naturalWidth: number; naturalHeight: number }): void {
    const path = previewPath(this.answerOf(entry));
    if (path == null || !isWaitingPicture(picture.naturalWidth, picture.naturalHeight)) {
      return;
    }
    const tries = this.pictureTries.get(path) ?? 0;
    if (tries >= JudgementOwnComponent.PICTURE_TRIES) {
      return;
    }
    const timer = setTimeout(() => {
      this.pictureTimers.delete(timer);
      this.pictureTries.set(path, tries + 1);
    }, JudgementOwnComponent.PICTURE_RETRY_MS);
    this.pictureTimers.add(timer);
  }

  /** A preview picture cannot be loaded: the entry shows what was submitted in words. */
  pictureFailed(entry: ApiOwnJudgement): void {
    const path = previewPath(this.answerOf(entry));
    if (path != null) {
      this.picturesFailed.add(path);
    }
  }

  word(verdict: ApiVerdictStatus | string): string {
    return verdictWord(verdict);
  }

  /** The style of an entry: the colour of what the submission is now. */
  style(entry: ApiOwnJudgement): string {
    return verdictStyle(entry?.current);
  }

  clock(entry: ApiOwnJudgement): string {
    return clockOf(entry.time, this.received);
  }

  others(entry: ApiOwnJudgement): string | null {
    return othersNote(entry.others);
  }

  changed(entry: ApiOwnJudgement): string | null {
    return changedNote(entry);
  }
}
