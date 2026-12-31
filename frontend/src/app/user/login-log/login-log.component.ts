import { Component, OnDestroy, OnInit } from '@angular/core';
import { HttpClient, HttpParams } from '@angular/common/http';
import { MatSnackBar } from '@angular/material/snack-bar';
import { MatDialog } from '@angular/material/dialog';
import { Subject, Subscription, timer } from 'rxjs';
import { debounceTime } from 'rxjs/operators';
import { AppConfig } from '../../app.config';
import { LogPages } from '../log-pager/log-pages';
import { ConfirmationDialogComponent, ConfirmationDialogComponentData } from '../../shared/confirmation-dialog/confirmation-dialog.component';
import { describeClient, describeSpan, formatSpan, isFailure, LoginAttempt, LoginLock, LoginLog, logoffQuestion, OUTCOME_LABELS } from './login-log';

/**
 * The login log for administrators: who has tried to log in as whom, from where and with what result, and for which
 * user names logins are refused at the moment because of too many failed attempts. A lock can be lifted here, and a
 * client that is logged in can be logged off.
 *
 * The server keeps many more entries than a page should show (fifty thousand), so the filter is applied by the server:
 * the page shows the most recent entries that match, and the ones before them a page at a time.
 */
@Component({
  selector: 'app-login-log',
  templateUrl: './login-log.component.html',
  styleUrls: ['./login-log.component.scss'],
  standalone: false,
})
export class LoginLogComponent implements OnInit, OnDestroy {
  /** How often the log is fetched while the page is open (milliseconds). */
  static readonly REFRESH_MS = 5000;

  /** How long the page waits after the last key before it asks the server with a new filter (milliseconds). */
  static readonly FILTER_DELAY_MS = 300;

  /** The numbers of attempts a page can have. */
  readonly limits = [200, 500, 2000, 5000];

  /** Which page of the log is on display: the most recent entries, or those before a certain one. */
  readonly pages = new LogPages();

  log: LoginLog | null = null;
  /** What went wrong when the log was fetched last, if anything. */
  error: string | null = null;
  rows: LoginAttempt[] = [];

  filterValue = '';
  failedOnly = false;
  /** Only the logins that have not ended, i.e., the clients that are logged in (the server picks them). */
  activeOnly = false;
  autoRefresh = true;
  limit = 500;

  /** True, if what is shown was asked for with a filter, for failed attempts only or for the clients that are logged in only. */
  filtered = false;

  /** The current time as the server has it (milliseconds); the locks count down against it. */
  now = Date.now();

  /** The number of the login that is being logged off at the moment, if any. */
  loggingOff: number | null = null;

  private offset = 0;
  private loading = false;
  /** Set when the log is asked for while a request is on its way: it is then fetched once more. */
  private again = false;
  private refresher: Subscription | null = null;
  private ticker: Subscription | null = null;
  private typing = new Subject<void>();
  private typed: Subscription | null = null;

  constructor(private http: HttpClient, private config: AppConfig, private snackBar: MatSnackBar, private dialog: MatDialog) {}

  ngOnInit(): void {
    this.refresher = timer(0, LoginLogComponent.REFRESH_MS).subscribe((n) => {
      if (n === 0 || (this.autoRefresh && (typeof document === 'undefined' || !document.hidden))) {
        this.refresh();
      }
    });
    this.typed = this.typing.pipe(debounceTime(LoginLogComponent.FILTER_DELAY_MS)).subscribe(() => this.changed());
    this.ticker = timer(1000, 1000).subscribe(() => {
      this.now = Date.now() + this.offset;
      /* A lock that has run out is over: the page says so without waiting for the server. */
      if (this.log != null && this.log.locks.some((l) => l.until <= this.now)) {
        this.log = { ...this.log, locks: this.log.locks.filter((l) => l.until > this.now) };
      }
    });
  }

  ngOnDestroy(): void {
    this.refresher?.unsubscribe();
    this.ticker?.unsubscribe();
    this.typed?.unsubscribe();
    this.refresher = null;
    this.ticker = null;
    this.typed = null;
  }

  /** Called while the filter is being typed: the server is asked once the typing pauses. */
  filterChanged(): void {
    this.typing.next();
  }

  /** Empties the filter. */
  clearFilter(): void {
    this.filterValue = '';
    this.changed();
  }

  /** Called when what is asked for has changed (the filter, a switch, the size of a page): the most recent entries of that are shown. */
  changed(): void {
    this.pages.reset();
    this.refresh(true);
  }

  /** Goes on to the entries before those on display. */
  older(): void {
    if (this.pages.older(this.rows[this.rows.length - 1]?.id)) {
      this.refresh(true);
    }
  }

  /** Goes back to the page that was on display before. */
  newer(): void {
    if (this.pages.newer()) {
      this.refresh(true);
    }
  }

  /** Goes back to the most recent entries. */
  latest(): void {
    if (this.pages.reset()) {
      this.refresh(true);
    }
  }

  /**
   * Fetches the log.
   *
   * @param anew True, if what is asked for has changed (a client was logged off, a switch was changed): an answer that is
   * on its way may be from before that, so the log is fetched once more after it.
   */
  refresh(anew = false): void {
    if (this.loading) {
      this.again = this.again || anew;
      return;
    }
    this.loading = true;
    const filter = this.filterValue.trim();
    const failedOnly = this.failedOnly;
    const activeOnly = this.activeOnly;
    let params = new HttpParams().set('limit', String(this.limit));
    if (activeOnly) {
      params = params.set('active', 'true');
    }
    if (failedOnly) {
      params = params.set('failed', 'true');
    }
    if (filter.length > 0) {
      params = params.set('filter', filter);
    }
    if (this.pages.before != null) {
      params = params.set('before', String(this.pages.before));
    }
    this.http.get<LoginLog>(this.config.resolveApiUrl('/login/log'), { params, withCredentials: true }).subscribe({
      next: (log) => {
        this.loading = false;
        this.error = null;
        const attempts = log?.attempts ?? [];
        this.log = { ...log, attempts, locks: log?.locks ?? [], sessions: log?.sessions ?? 0, matching: log?.matching ?? attempts.length, newer: log?.newer ?? 0 };
        this.offset = (log?.now ?? Date.now()) - Date.now();
        this.now = Date.now() + this.offset;
        this.rows = attempts;
        this.filtered = filter.length > 0 || failedOnly || activeOnly;
        this.fetchAgainIfAsked();
      },
      error: (err) => {
        this.loading = false;
        this.error = err?.status === 401 || err?.status === 403 ? 'Only administrators can see the login log.' : `The login log could not be loaded (${err?.error?.description ?? err?.status ?? 'no answer'}).`;
        this.fetchAgainIfAsked();
      },
    });
  }

  private fetchAgainIfAsked(): void {
    if (this.again) {
      this.again = false;
      this.refresh();
    }
  }

  /** Lifts a lock. */
  unlock(lock: LoginLock): void {
    this.http.post<{ description?: string }>(this.config.resolveApiUrl('/login/unlock'), { username: lock.username, address: lock.address }, { withCredentials: true }).subscribe({
      next: (status) => {
        this.snackBar.open(status?.description ?? 'The lock has been lifted.', null, { duration: 5000 });
        this.refresh();
      },
      error: (err) => this.snackBar.open(`The lock could not be lifted (${err?.error?.description ?? err?.status ?? 'no answer'}).`, null, { duration: 8000 }),
    });
  }

  /**
   * Logs a client off, once the administrator has confirmed it: the session of that login ends, and the client has to
   * log in again.
   */
  logOff(attempt: LoginAttempt): void {
    if (attempt?.id == null || !attempt.active || attempt.own || this.loggingOff != null) {
      return;
    }
    this.dialog
      .open(ConfirmationDialogComponent, { data: { text: logoffQuestion(attempt), color: 'warn' } as ConfirmationDialogComponentData })
      .afterClosed()
      .subscribe((confirmed) => {
        if (confirmed) {
          this.sendLogOff(attempt);
        }
      });
  }

  private sendLogOff(attempt: LoginAttempt): void {
    this.loggingOff = attempt.id;
    this.http.post<{ description?: string }>(this.config.resolveApiUrl('/login/logoff'), { id: attempt.id }, { withCredentials: true }).subscribe({
      next: (status) => {
        this.loggingOff = null;
        this.snackBar.open(status?.description ?? `'${attempt.username}' was logged off.`, null, { duration: 5000 });
        this.refresh(true);
      },
      error: (err) => {
        this.loggingOff = null;
        const why = err?.status === 404 ? 'this client is not logged in anymore' : err?.error?.description ?? err?.status ?? 'no answer';
        this.snackBar.open(`'${attempt.username}' could not be logged off (${why}).`, null, { duration: 8000 });
        this.refresh(true);
      },
    });
  }

  /** What the page says about the rule that is in force. */
  get rule(): string {
    if (this.log == null) {
      return '';
    }
    if (this.log.maxAttempts <= 0) {
      return 'Logins are never refused: the limit of failed attempts is switched off in the configuration of the server (loginMaxAttempts).';
    }
    return `After ${this.log.maxAttempts} failed attempts, logins with that user name from that address are refused for ${describeSpan(this.log.lockSeconds)}. Logins from other addresses are not affected.`;
  }

  /** The number of failed attempts among what is shown. */
  get failures(): number {
    return this.rows.reduce((sum, a) => sum + (isFailure(a.outcome) ? a.repeats ?? 1 : 0), 0);
  }

  label(attempt: LoginAttempt): string {
    return OUTCOME_LABELS[attempt.outcome] ?? attempt.outcome;
  }

  /** How long a lock still lasts. */
  remaining(lock: LoginLock): string {
    return formatSpan(lock.until - this.now);
  }

  client(attempt: LoginAttempt): string {
    return describeClient(attempt.client);
  }

  /** What the table says when it has no rows. */
  get emptyText(): string {
    if (!this.pages.latest) {
      return 'There are no earlier attempts (anymore).';
    }
    if (this.filterValue.trim().length > 0 || this.failedOnly) {
      return 'No attempt matches the filter.';
    }
    return this.activeOnly ? 'Nobody is logged in.' : 'Nobody has tried to log in since the log was started.';
  }

  /** What the button of a login says when the mouse pointer is on it. */
  logOffHint(attempt: LoginAttempt): string {
    return attempt.own
      ? 'This is your own login. Use Logout to end it.'
      : `End this login of ${attempt.username} (from ${attempt.address}): the client has to log in again`;
  }

  trackAttempt(index: number, attempt: LoginAttempt): string {
    return attempt.id != null ? `#${attempt.id}` : `${attempt.timestamp}|${attempt.username}|${attempt.address}|${attempt.outcome}`;
  }

  trackLock(index: number, lock: LoginLock): string {
    return `${lock.username}|${lock.address}`;
  }
}
