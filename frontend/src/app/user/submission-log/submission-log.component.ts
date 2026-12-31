import { Component, OnDestroy, OnInit } from '@angular/core';
import { HttpClient, HttpParams } from '@angular/common/http';
import { Subject, Subscription, timer } from 'rxjs';
import { debounceTime } from 'rxjs/operators';
import { AppConfig } from '../../app.config';
import { describeClient } from '../login-log/login-log';
import { attemptsOf, canView, describeAnswers, describeTarget, resultLabel, resultOf, SubmissionLog, SubmissionLogEntry, VERDICT_LABELS } from './submission-log';

import { MatDialog } from '@angular/material/dialog';
import { SubmissionView, SubmissionViewDialogData } from '../../judgement/submission-view/submission-view';
import { SubmissionViewDialogComponent } from '../../judgement/submission-view/submission-view-dialog.component';

/**
 * The submission log for administrators: every attempt to submit, the latest first, with what has become of it (taken
 * with a verdict, or rejected with the reason), by whom it was made, for which evaluation and task, and from where.
 *
 * The server keeps many more entries than a page should show, so the filter is applied by the server: the page shows
 * the most recent entries that match.
 */
@Component({
  selector: 'app-submission-log',
  templateUrl: './submission-log.component.html',
  styleUrls: ['./submission-log.component.scss'],
  standalone: false,
})
export class SubmissionLogComponent implements OnInit, OnDestroy {
  /** How often the log is fetched while the page is open (milliseconds). */
  static readonly REFRESH_MS = 3000;

  /** How long the page waits after the last key before it asks the server with a new filter (milliseconds). */
  static readonly FILTER_DELAY_MS = 300;

  /** The numbers of entries that can be shown. */
  readonly limits = [200, 500, 2000, 5000];

  log: SubmissionLog | null = null;
  /** What went wrong when the log was fetched last, if anything. */
  error: string | null = null;
  rows: SubmissionLogEntry[] = [];

  filterValue = '';
  rejectedOnly = false;
  autoRefresh = true;
  limit = 500;

  /** True, if what is shown was asked for with a filter or for rejected attempts only. */
  filtered = false;

  private loading = false;
  /** True, if what is asked for has changed while a request was on its way: the answer is not what is wanted anymore. */
  private again = false;
  private refresher: Subscription | null = null;
  private typing = new Subject<void>();
  private typed: Subscription | null = null;

  constructor(private http: HttpClient, private config: AppConfig, private dialog: MatDialog) {}

  /** True, if there is something to look at for the entry. */
  viewable(entry: SubmissionLogEntry): boolean {
    return canView(entry);
  }

  /**
   * Shows what was submitted with an entry, the way the judge view shows a submission: the segment of the video, the
   * picture or the text. The server looks it up when asked (and says so, if there is nothing it can show).
   */
  view(entry: SubmissionLogEntry): void {
    if (!canView(entry)) {
      return;
    }
    const data: SubmissionViewDialogData = {
      title: [entry.user, entry.task, describeAnswers(entry)[0]].filter((part) => !!part).join(' · '),
      load: () => this.http.get<SubmissionView>(this.config.resolveApiUrl(`/submission/log/${entry.id}/view`), { withCredentials: true }),
    };
    this.dialog.open(SubmissionViewDialogComponent, { data, width: 'min(1100px, 96vw)', maxWidth: '96vw', maxHeight: '96vh', autoFocus: false, panelClass: 'submission-view-panel' });
  }

  ngOnInit(): void {
    this.refresher = timer(0, SubmissionLogComponent.REFRESH_MS).subscribe((n) => {
      if (n === 0 || (this.autoRefresh && (typeof document === 'undefined' || !document.hidden))) {
        this.refresh();
      }
    });
    this.typed = this.typing.pipe(debounceTime(SubmissionLogComponent.FILTER_DELAY_MS)).subscribe(() => this.refresh());
  }

  ngOnDestroy(): void {
    this.refresher?.unsubscribe();
    this.typed?.unsubscribe();
    this.refresher = null;
    this.typed = null;
  }

  /** Called while the filter is being typed: the server is asked once the typing pauses. */
  filterChanged(): void {
    this.typing.next();
  }

  /** Empties the filter. */
  clearFilter(): void {
    this.filterValue = '';
    this.refresh();
  }

  /** Fetches the log with the filter, the choice of rejected attempts and the number of entries that are set. */
  refresh(): void {
    if (this.loading) {
      this.again = true;
      return;
    }
    this.loading = true;
    this.again = false;
    const filter = this.filterValue.trim();
    const rejectedOnly = this.rejectedOnly;
    let params = new HttpParams().set('limit', String(this.limit));
    if (filter.length > 0) {
      params = params.set('filter', filter);
    }
    if (rejectedOnly) {
      params = params.set('rejected', 'true');
    }
    this.http.get<SubmissionLog>(this.config.resolveApiUrl('/submission/log'), { params, withCredentials: true }).subscribe({
      next: (log) => {
        this.loading = false;
        this.error = null;
        this.log = { ...log, entries: log?.entries ?? [] };
        this.rows = this.log.entries;
        this.filtered = filter.length > 0 || rejectedOnly;
        if (this.again) {
          this.refresh();
        }
      },
      error: (err) => {
        this.loading = false;
        this.error =
          err?.status === 401 || err?.status === 403
            ? 'Only administrators can see the submission log.'
            : `The submission log could not be loaded (${err?.error?.description ?? err?.status ?? 'no answer'}).`;
        if (this.again) {
          this.refresh();
        }
      },
    });
  }

  /** The number of attempts the entries on display stand for (an entry can stand for several rejected attempts). */
  get attempts(): number {
    return attemptsOf(this.rows);
  }

  /** What an entry is displayed as: REJECTED, or its verdict on arrival. */
  result(entry: SubmissionLogEntry): string {
    return resultOf(entry);
  }

  label(entry: SubmissionLogEntry): string {
    return resultLabel(entry);
  }

  verdictLabel(verdict: string): string {
    return VERDICT_LABELS[verdict] ?? verdict;
  }

  answers(entry: SubmissionLogEntry): string[] {
    return describeAnswers(entry);
  }

  target(entry: SubmissionLogEntry): { evaluation: string; task: string; known: boolean } {
    return describeTarget(entry);
  }

  client(entry: SubmissionLogEntry): string {
    return describeClient(entry.client);
  }

  trackEntry(index: number, entry: SubmissionLogEntry): number {
    return entry.id;
  }
}
