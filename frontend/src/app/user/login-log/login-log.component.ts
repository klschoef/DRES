import { Component, OnDestroy, OnInit } from '@angular/core';
import { HttpClient, HttpParams } from '@angular/common/http';
import { MatSnackBar } from '@angular/material/snack-bar';
import { Subscription, timer } from 'rxjs';
import { AppConfig } from '../../app.config';
import { describeClient, describeSpan, filterAttempts, formatSpan, isFailure, LoginAttempt, LoginLock, LoginLog, OUTCOME_LABELS } from './login-log';

/**
 * The login log for administrators: who has tried to log in as whom, from where and with what result, and for which
 * user names logins are refused at the moment because of too many failed attempts. A lock can be lifted here.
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

  /** The numbers of attempts that can be shown. */
  readonly limits = [200, 500, 2000, 5000];

  log: LoginLog | null = null;
  /** What went wrong when the log was fetched last, if anything. */
  error: string | null = null;
  rows: LoginAttempt[] = [];

  filterValue = '';
  failedOnly = false;
  autoRefresh = true;
  limit = 500;

  /** The current time as the server has it (milliseconds); the locks count down against it. */
  now = Date.now();

  private offset = 0;
  private loading = false;
  private refresher: Subscription | null = null;
  private ticker: Subscription | null = null;

  constructor(private http: HttpClient, private config: AppConfig, private snackBar: MatSnackBar) {}

  ngOnInit(): void {
    this.refresher = timer(0, LoginLogComponent.REFRESH_MS).subscribe((n) => {
      if (n === 0 || (this.autoRefresh && (typeof document === 'undefined' || !document.hidden))) {
        this.refresh();
      }
    });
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
    this.refresher = null;
    this.ticker = null;
  }

  /** Fetches the log. */
  refresh(): void {
    if (this.loading) {
      return;
    }
    this.loading = true;
    const params = new HttpParams().set('limit', String(this.limit));
    this.http.get<LoginLog>(this.config.resolveApiUrl('/login/log'), { params, withCredentials: true }).subscribe({
      next: (log) => {
        this.loading = false;
        this.error = null;
        this.log = { ...log, attempts: log?.attempts ?? [], locks: log?.locks ?? [] };
        this.offset = (log?.now ?? Date.now()) - Date.now();
        this.now = Date.now() + this.offset;
        this.applyFilter();
      },
      error: (err) => {
        this.loading = false;
        this.error = err?.status === 401 || err?.status === 403 ? 'Only administrators can see the login log.' : `The login log could not be loaded (${err?.error?.description ?? err?.status ?? 'no answer'}).`;
      },
    });
  }

  /** Applies the filter to what was fetched. */
  applyFilter(): void {
    this.rows = filterAttempts(this.log?.attempts ?? [], this.filterValue, this.failedOnly);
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

  trackAttempt(index: number, attempt: LoginAttempt): string {
    return `${attempt.timestamp}|${attempt.username}|${attempt.address}|${attempt.outcome}`;
  }

  trackLock(index: number, lock: LoginLock): string {
    return `${lock.username}|${lock.address}`;
  }
}
