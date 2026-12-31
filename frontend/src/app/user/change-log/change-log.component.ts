import { Component, OnDestroy, OnInit } from '@angular/core';
import { HttpClient, HttpParams } from '@angular/common/http';
import { MatDialog } from '@angular/material/dialog';
import { Subject, Subscription, timer } from 'rxjs';
import { debounceTime } from 'rxjs/operators';
import { AppConfig } from '../../app.config';
import { actionLabel, Change, ChangeKind, ChangeLog, isAutomatic, kindLabel, sentence, userOf } from './change-log';
import { ChangeViewDialogComponent, ChangeViewDialogData } from './change-view-dialog.component';

/**
 * The change log for administrators: who has changed which evaluation template (tasks, teams and so on that were
 * added, modified or deleted) and who has done what with which evaluation (created, started, stopped, tasks started
 * and stopped, settings changed), the latest first, each with its time.
 *
 * The server keeps many more entries than a page should show, so the filter is applied by the server: the page shows
 * the most recent entries that match.
 *
 * Every entry has a button View that opens its details: what was changed, with what it was before and what it is after.
 */
@Component({
  selector: 'app-change-log',
  templateUrl: './change-log.component.html',
  styleUrls: ['./change-log.component.scss'],
  standalone: false,
})
export class ChangeLogComponent implements OnInit, OnDestroy {
  /** How often the log is fetched while the page is open (milliseconds). */
  static readonly REFRESH_MS = 5000;

  /** How long the page waits after the last key before it asks the server with a new filter (milliseconds). */
  static readonly FILTER_DELAY_MS = 300;

  /** The numbers of entries that can be shown. */
  readonly limits = [200, 500, 2000, 5000];

  log: ChangeLog | null = null;
  /** What went wrong when the log was fetched last, if anything. */
  error: string | null = null;
  rows: Change[] = [];

  filterValue = '';
  /** Changes of templates only, of evaluations only, or both. */
  kind: ChangeKind | 'ALL' = 'ALL';
  autoRefresh = true;
  limit = 500;

  /** True, if what is shown was asked for with a filter or for one kind of changes only. */
  filtered = false;

  private loading = false;
  /** True, if what is asked for has changed while a request was on its way: the answer is not what is wanted anymore. */
  private again = false;
  private refresher: Subscription | null = null;
  private typing = new Subject<void>();
  private typed: Subscription | null = null;

  constructor(private http: HttpClient, private config: AppConfig, private dialog: MatDialog) {}

  ngOnInit(): void {
    this.refresher = timer(0, ChangeLogComponent.REFRESH_MS).subscribe((n) => {
      if (n === 0 || (this.autoRefresh && (typeof document === 'undefined' || !document.hidden))) {
        this.refresh();
      }
    });
    this.typed = this.typing.pipe(debounceTime(ChangeLogComponent.FILTER_DELAY_MS)).subscribe(() => this.refresh());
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

  /** Fetches the log with the filter, the kind of changes and the number of entries that are set. */
  refresh(): void {
    if (this.loading) {
      this.again = true;
      return;
    }
    this.loading = true;
    this.again = false;
    const filter = this.filterValue.trim();
    const kind = this.kind;
    let params = new HttpParams().set('limit', String(this.limit));
    if (filter.length > 0) {
      params = params.set('filter', filter);
    }
    if (kind !== 'ALL') {
      params = params.set('kind', kind);
    }
    this.http.get<ChangeLog>(this.config.resolveApiUrl('/change/log'), { params, withCredentials: true }).subscribe({
      next: (log) => {
        this.loading = false;
        this.error = null;
        this.log = { matching: 0, total: 0, now: 0, ...log, changes: log?.changes ?? [] };
        this.rows = this.log.changes;
        this.filtered = filter.length > 0 || kind !== 'ALL';
        if (this.again) {
          this.refresh();
        }
      },
      error: (err) => {
        this.loading = false;
        this.error =
          err?.status === 401 || err?.status === 403
            ? 'Only administrators can see the change log.'
            : `The change log could not be loaded (${err?.error?.description ?? err?.status ?? 'no answer'}).`;
        if (this.again) {
          this.refresh();
        }
      },
    });
  }

  action = actionLabel;
  kindOf = kindLabel;
  user = userOf;
  automatic = isAutomatic;
  sentence = sentence;

  /** The address of the builder of a template; null for what has no page of its own here. */
  link(change: Change): string[] | null {
    return change.kind === 'TEMPLATE' && change.targetId && !(change.action === 'DELETED' && change.what === 'Template') ? ['/template/builder', change.targetId] : null;
  }

  /**
   * Opens the details of an entry: what was changed, with what it was before and what it is after. The dialog fetches
   * them; the list does not have them.
   */
  view(change: Change): void {
    const data: ChangeViewDialogData = { change, link: this.link(change) };
    this.dialog.open(ChangeViewDialogComponent, { data, width: 'min(1000px, 96vw)', maxWidth: '96vw', maxHeight: '96vh', autoFocus: 'dialog', panelClass: 'change-view-panel' });
  }

  trackChange(index: number, change: Change): number {
    return change.id;
  }
}
