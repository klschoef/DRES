import { ComponentFixture, TestBed } from '@angular/core/testing';
import { NO_ERRORS_SCHEMA } from '@angular/core';
import { CommonModule } from '@angular/common';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { MatSnackBar } from '@angular/material/snack-bar';
import { MatDialog } from '@angular/material/dialog';
import { of } from 'rxjs';
import { AppConfig } from '../../app.config';
import { ConfirmationDialogComponent } from '../../shared/confirmation-dialog/confirmation-dialog.component';
import { LoginLogComponent } from './login-log.component';
import { LoginLog } from './login-log';

describe('LoginLogComponent', () => {
  let fixture: ComponentFixture<LoginLogComponent>;
  let component: LoginLogComponent;
  let http: HttpTestingController;
  let snackBar: jasmine.SpyObj<MatSnackBar>;
  let dialog: jasmine.SpyObj<MatDialog>;
  /** What the administrator answers when asked to confirm. */
  let confirmed: boolean;
  const T0 = new Date(2027, 0, 5, 9, 0, 0).getTime();

  const element = () => fixture.nativeElement as HTMLElement;
  const attemptRows = () => Array.from(element().querySelectorAll('tr.ll-attempt')) as HTMLElement[];
  const lockRows = () => Array.from(element().querySelectorAll('tr.ll-lock')) as HTMLElement[];
  const text = (e: Element | null) => (e?.textContent ?? '').replace(/\s+/g, ' ').trim();

  function log(overrides: Partial<LoginLog> = {}): LoginLog {
    return {
      attempts: [
        { timestamp: T0 + 9000, username: 'admin', address: '198.51.100.7', outcome: 'LOCKED', role: 'ADMIN', repeats: 12, last: T0 + 40000, client: 'curl/8.5.0' },
        { timestamp: T0 + 8000, username: 'admin', address: '198.51.100.7', outcome: 'WRONG_PASSWORD', role: 'ADMIN', client: 'curl/8.5.0' },
        { timestamp: T0 + 2000, username: 'aurora1', address: '192.0.2.10', outcome: 'SUCCESS', role: 'PARTICIPANT' },
        { timestamp: T0 + 1000, username: 'nobody', address: '192.0.2.11', outcome: 'UNKNOWN_USER' },
      ],
      locks: [{ username: 'admin', address: '198.51.100.7', failures: 5, since: T0 + 8000, until: T0 + 308000 }],
      total: 4,
      matching: 4,
      maxAttempts: 5,
      lockSeconds: 300,
      now: T0 + 36500,
      ...overrides,
    };
  }

  /** A log with logins that have not ended: of two participants and of the administrator who looks at it. */
  function sessions(overrides: Partial<LoginLog> = {}): LoginLog {
    return log({
      attempts: [
        { id: 17, timestamp: T0 + 9000, username: 'aurora1', address: '203.0.113.5', outcome: 'REPLACED', role: 'PARTICIPANT', note: 'The user has logged in again, from 192.0.2.10; only the latest login of a user counts.' },
        { id: 16, timestamp: T0 + 8999, username: 'aurora1', address: '192.0.2.10', outcome: 'SUCCESS', role: 'PARTICIPANT', active: true, client: 'vbs-tool/2.1' },
        { id: 15, timestamp: T0 + 7000, username: 'root', address: '192.0.2.1', outcome: 'SUCCESS', role: 'ADMIN', active: true, own: true },
        { id: 14, timestamp: T0 + 6000, username: 'borealis2', address: '192.0.2.11', outcome: 'SUCCESS', role: 'PARTICIPANT', active: true },
        { id: 13, timestamp: T0 + 5000, username: 'aurora1', address: '203.0.113.5', outcome: 'SUCCESS', role: 'PARTICIPANT' },
        { id: 12, timestamp: T0 + 4000, username: 'comet1', address: '192.0.2.12', outcome: 'LOGGED_OFF', role: 'PARTICIPANT', by: 'root' },
        { id: 11, timestamp: T0 + 3000, username: 'comet1', address: '192.0.2.12', outcome: 'WRONG_PASSWORD', role: 'PARTICIPANT' },
      ],
      locks: [],
      total: 7,
      matching: 7,
      sessions: 3,
      ...overrides,
    });
  }

  /** Answers the request for the log that is on its way. */
  function answer(body: LoginLog, limit = '500', active: string | null = null, more: { filter?: string; failed?: string; before?: string } = {}) {
    const request = http.expectOne((r) => r.method === 'GET' && r.url === 'https://dres.test/api/v2/login/log');
    expect(request.request.params.get('limit')).toBe(limit);
    expect(request.request.params.get('active')).toBe(active);
    expect(request.request.params.get('filter')).toBe(more.filter ?? null);
    expect(request.request.params.get('failed')).toBe(more.failed ?? null);
    expect(request.request.params.get('before')).toBe(more.before ?? null);
    expect(request.request.withCredentials).toBeTrue();
    request.flush(body);
    fixture.detectChanges();
  }

  beforeEach(() => {
    jasmine.clock().install();
    jasmine.clock().mockDate(new Date(T0 + 36500));
    snackBar = jasmine.createSpyObj('MatSnackBar', ['open']);
    confirmed = true;
    dialog = jasmine.createSpyObj('MatDialog', ['open']);
    dialog.open.and.callFake(() => ({ afterClosed: () => of(confirmed) } as any));
    TestBed.configureTestingModule({
      declarations: [LoginLogComponent],
      /* The controls of the header are not part of this test: the page is driven through the component. */
      imports: [CommonModule],
      schemas: [NO_ERRORS_SCHEMA],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: MatSnackBar, useValue: snackBar },
        { provide: MatDialog, useValue: dialog },
        { provide: AppConfig, useValue: { resolveApiUrl: (path: string) => 'https://dres.test/api/v2' + path } },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(LoginLogComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
    jasmine.clock().tick(1);
  });

  afterEach(() => {
    fixture.destroy();
    http.verify();
    jasmine.clock().uninstall();
  });

  it('lists the attempts, the latest first, with user, address and result', () => {
    answer(log());
    const rows = attemptRows();
    expect(rows.length).toBe(4);
    expect(rows.map((r) => text(r.querySelector('.ll-user')))).toEqual(['admin', 'admin', 'aurora1', 'nobody']);
    expect(rows.map((r) => text(r.querySelector('.ll-chip')))).toEqual(['Refused (locked)', 'Wrong password', 'Logged in', 'Unknown user']);
    expect(rows.map((r) => text(r.querySelector('.ll-address')))).toEqual(['198.51.100.7', '198.51.100.7', '192.0.2.10', '192.0.2.11']);
    expect(rows.map((r) => text(r.querySelector('.ll-role')))).toEqual(['ADMIN', 'ADMIN', 'PARTICIPANT', '–']);
    expect(rows[0].classList.contains('ll-LOCKED')).toBeTrue();
    expect(rows[2].classList.contains('ll-SUCCESS')).toBeTrue();
    expect(text(rows[0].querySelector('.ll-repeats'))).toBe('× 12');
    expect(rows[1].querySelector('.ll-repeats')).toBeNull();
    expect(text(rows[2].querySelector('.ll-time'))).toBe('2027-01-05 09:00:02');
    expect(text(rows[1].querySelector('.ll-client'))).toBe('curl/8.5.0');
    expect(text(element().querySelector('.ll-count'))).toContain('4 shown');
    expect(text(element().querySelector('.ll-count'))).toContain('14 failed');
  });

  it('says which rule is in force', () => {
    answer(log());
    expect(text(element().querySelector('.ll-rule'))).toBe(
      'After 5 failed attempts, logins with that user name from that address are refused for 5 minutes. Logins from other addresses are not affected.'
    );
    component.refresh();
    answer(log({ maxAttempts: 0 }));
    expect(text(element().querySelector('.ll-rule'))).toContain('Logins are never refused');
  });

  it('shows the locks with the time that is left, counting down, and takes a lock away when it has run out', () => {
    answer(log());
    expect(lockRows().length).toBe(1);
    expect(text(lockRows()[0].querySelector('.ll-user'))).toBe('admin');
    expect(text(lockRows()[0].querySelector('.ll-remaining'))).toBe('4:32');
    jasmine.clock().tick(2000);
    fixture.detectChanges();
    expect(text(lockRows()[0].querySelector('.ll-remaining'))).toBe('4:30');

    /* The clock of the browser may be off: the time of the server counts. */
    component.refresh();
    answer(log({ now: T0 + 300000, locks: [{ username: 'admin', address: '198.51.100.7', failures: 5, since: T0 + 8500, until: T0 + 308500 }] }));
    expect(text(lockRows()[0].querySelector('.ll-remaining'))).toBe('0:09');
    component.autoRefresh = false;
    jasmine.clock().tick(10000);
    fixture.detectChanges();
    expect(lockRows().length).toBe(0);
    expect(element().querySelector('.ll-locks')).toBeNull();
  });

  it('lifts a lock and fetches the log again', () => {
    answer(log());
    (lockRows()[0].querySelector('.ll-unlock') as HTMLElement).click();
    const post = http.expectOne((r) => r.method === 'POST' && r.url === 'https://dres.test/api/v2/login/unlock');
    expect(post.request.body).toEqual({ username: 'admin', address: '198.51.100.7' });
    post.flush({ status: true, description: "Logins as 'admin' are possible again." });
    expect(snackBar.open).toHaveBeenCalledWith("Logins as 'admin' are possible again.", null, { duration: 5000 });
    answer(log({ locks: [] }));
    expect(lockRows().length).toBe(0);
  });

  it('says so if a lock cannot be lifted', () => {
    answer(log());
    component.unlock(component.log.locks[0]);
    http.expectOne((r) => r.method === 'POST').flush({ description: 'nope' }, { status: 500, statusText: 'Server Error' });
    expect(snackBar.open.calls.mostRecent().args[0]).toContain('could not be lifted (nope)');
    expect(lockRows().length).toBe(1);
  });

  it('lets the server filter: by text, once the typing pauses, and by failed attempts; the filter stays when the log is fetched again', () => {
    answer(log({ total: 50000, matching: 50000 }));
    expect(text(element().querySelector('.ll-count'))).toContain('4 shown of 50,000 kept by the server');
    component.filterValue = ' aur';
    component.filterChanged();
    jasmine.clock().tick(100);
    component.filterValue = ' aurora ';
    component.filterChanged();
    jasmine.clock().tick(LoginLogComponent.FILTER_DELAY_MS - 1);
    http.expectNone((r) => r.url.endsWith('/login/log'));
    jasmine.clock().tick(1);
    answer(log({ attempts: [log().attempts[2]], total: 50000, matching: 1 }), '500', null, { filter: 'aurora' });
    expect(attemptRows().map((r) => text(r.querySelector('.ll-user')))).toEqual(['aurora1']);
    expect(component.filtered).toBeTrue();
    expect(text(element().querySelector('.ll-count'))).toContain('1 shown (50,000 kept by the server)');

    component.failedOnly = true;
    component.changed();
    answer(log({ attempts: [], total: 50000, matching: 0 }), '500', null, { filter: 'aurora', failed: 'true' });
    expect(attemptRows().length).toBe(0);
    expect(text(element().querySelector('.ll-empty'))).toBe('No attempt matches the filter.');

    component.clearFilter();
    answer(log({ attempts: log().attempts.filter((a) => a.outcome !== 'SUCCESS'), total: 50000, matching: 3 }), '500', null, { failed: 'true' });
    expect(attemptRows().length).toBe(3);
    expect(text(element().querySelector('.ll-count'))).toContain('3 shown (50,000 kept by the server), 14 failed');
    /* The filter stays when the log is fetched again. */
    jasmine.clock().tick(LoginLogComponent.REFRESH_MS);
    answer(log({ attempts: log().attempts.filter((a) => a.outcome !== 'SUCCESS'), total: 50000, matching: 3 }), '500', null, { failed: 'true' });
    expect(attemptRows().length).toBe(3);
    component.failedOnly = false;
    component.changed();
    answer(log());
    expect(component.filtered).toBeFalse();
    expect(text(element().querySelector('.ll-count'))).toContain('4 shown, 14 failed');
  });

  it('leads through the log a page at a time: the entries before those on display, back again, and to the latest', () => {
    const page = (from: number, count: number) => Array.from({ length: count }, (_, i) => ({ ...log().attempts[2], id: from - i }));
    answer(log({ attempts: page(900, 5), total: 900, matching: 900 }));
    expect(component.pages.latest).toBeTrue();
    component.older();
    answer(log({ attempts: page(895, 5), total: 900, matching: 900, newer: 5 }), '500', null, { before: '896' });
    expect(component.pages.latest).toBeFalse();
    component.older();
    answer(log({ attempts: page(890, 5), total: 902, matching: 902, newer: 12 }), '500', null, { before: '891' });
    /* The page stays where it is when the log is fetched again. */
    jasmine.clock().tick(LoginLogComponent.REFRESH_MS);
    answer(log({ attempts: page(890, 5), total: 903, matching: 903, newer: 13 }), '500', null, { before: '891' });
    expect(component.log.newer).toBe(13);
    component.newer();
    answer(log({ attempts: page(895, 5), total: 903, matching: 903, newer: 8 }), '500', null, { before: '896' });
    component.latest();
    answer(log({ attempts: page(903, 5), total: 903, matching: 903 }));
    expect(component.pages.latest).toBeTrue();
    component.newer();
    component.latest();
    http.expectNone((r) => r.url.endsWith('/login/log'));

    /* What is asked for changes: the most recent entries of that. */
    component.older();
    answer(log({ attempts: page(898, 5), total: 903, matching: 903, newer: 5 }), '500', null, { before: '899' });
    component.limit = 2000;
    component.changed();
    answer(log({ attempts: page(903, 5), total: 903, matching: 903 }), '2000');
    component.older();
    answer(log({ attempts: page(898, 5), total: 903, matching: 903, newer: 5 }), '2000', null, { before: '899' });
    component.activeOnly = true;
    component.changed();
    answer(log({ attempts: [], total: 903, matching: 0 }), '2000', 'true');
    expect(component.pages.latest).toBeTrue();
    expect(text(element().querySelector('.ll-empty'))).toBe('Nobody is logged in.');

    /* An earlier page whose entries the server does not keep anymore says so; an entry without a number cannot be gone on from. */
    component.activeOnly = false;
    component.changed();
    answer(log({ attempts: page(903, 5), total: 903, matching: 903 }), '2000');
    component.older();
    answer(log({ attempts: [], total: 903, matching: 903, newer: 903 }), '2000', null, { before: '899' });
    expect(text(element().querySelector('.ll-empty'))).toBe('There are no earlier attempts (anymore).');
    component.older();
    http.expectNone((r) => r.url.endsWith('/login/log'));
  });

  it('fetches the log every five seconds, unless that is switched off; the button always works', () => {
    answer(log());
    jasmine.clock().tick(LoginLogComponent.REFRESH_MS);
    answer(log({ attempts: [] }));
    expect(text(element().querySelector('.ll-empty'))).toBe('Nobody has tried to log in since the log was started.');
    component.autoRefresh = false;
    jasmine.clock().tick(3 * LoginLogComponent.REFRESH_MS);
    http.expectNone((r) => r.url.endsWith('/login/log'));
    component.limit = 2000;
    component.refresh();
    answer(log(), '2000');
    expect(attemptRows().length).toBe(4);
  });

  it('does not ask again while an answer is on its way', () => {
    component.refresh();
    component.refresh();
    answer(log());
    http.expectNone((r) => r.url.endsWith('/login/log'));
  });

  it('says so if the log cannot be loaded, and keeps what it has', () => {
    answer(log());
    jasmine.clock().tick(LoginLogComponent.REFRESH_MS);
    http.expectOne((r) => r.url.endsWith('/login/log')).flush({ description: 'boom' }, { status: 500, statusText: 'Server Error' });
    fixture.detectChanges();
    expect(text(element().querySelector('.ll-error'))).toBe('The login log could not be loaded (boom).');
    expect(attemptRows().length).toBe(4);
    jasmine.clock().tick(LoginLogComponent.REFRESH_MS);
    http.expectOne((r) => r.url.endsWith('/login/log')).flush({}, { status: 403, statusText: 'Forbidden' });
    fixture.detectChanges();
    expect(text(element().querySelector('.ll-error'))).toBe('Only administrators can see the login log.');
    jasmine.clock().tick(LoginLogComponent.REFRESH_MS);
    answer(log());
    expect(element().querySelector('.ll-error')).toBeNull();
  });

  it('shows who has lifted a lock', () => {
    answer(log({ attempts: [{ timestamp: T0, username: 'aurora2', address: '192.0.2.10', outcome: 'UNLOCKED', by: 'root' }], locks: [] }));
    expect(text(attemptRows()[0].querySelector('.ll-chip'))).toBe('Lock lifted');
    expect(text(attemptRows()[0].querySelector('.ll-by'))).toBe('by root');
  });

  it('copes with an answer that leaves things out', () => {
    answer({ total: 0, maxAttempts: 5, lockSeconds: 300, now: T0 } as any);
    expect(attemptRows().length).toBe(0);
    expect(lockRows().length).toBe(0);
    expect(text(element().querySelector('.ll-sessions'))).toBe('devices0 clients logged in');
  });

  describe('the clients that are logged in', () => {
    const buttons = () => attemptRows().map((r) => r.querySelector('button.ll-logoff') as HTMLButtonElement | null);

    it('a login that has not ended has a button to log its client off; other rows have none', () => {
      answer(sessions());
      expect(buttons().map((b) => b != null)).toEqual([false, true, true, true, false, false, false]);
      expect(attemptRows().map((r) => r.classList.contains('ll-active'))).toEqual([false, true, true, true, false, false, false]);
      expect(text(buttons()[1])).toBe('logout Log off');
      expect(buttons()[1].getAttribute('aria-label')).toBe('Log off aurora1 (192.0.2.10)');
      /* A login that has ended says so; what never was a login that lasts says nothing. */
      expect(attemptRows().map((r) => text(r.querySelector('.ll-ended')))).toEqual(['', '', '', '', 'ended', '', '']);
      expect(text(element().querySelector('.ll-sessions'))).toBe('devices3 clients logged in');
    });

    it('the login of whoever looks at the log is marked, and cannot be logged off here', () => {
      answer(sessions());
      expect(attemptRows().map((r) => text(r.querySelector('.ll-own')))).toEqual(['', '', 'you', '', '', '', '']);
      expect(buttons()[2].disabled).toBeTrue();
      expect(buttons()[1].disabled).toBeFalse();
      expect(component.logOffHint(component.rows[2])).toBe('This is your own login. Use Logout to end it.');
      expect(component.logOffHint(component.rows[1])).toContain('End this login of aurora1 (from 192.0.2.10)');
      component.logOff(component.rows[2]);
      expect(dialog.open).not.toHaveBeenCalled();
      http.expectNone((r) => r.method === 'POST');
    });

    it('logs a client off once that is confirmed, says what the server says and fetches the log again', () => {
      answer(sessions());
      buttons()[1].click();
      expect(dialog.open).toHaveBeenCalledTimes(1);
      expect(dialog.open.calls.mostRecent().args[0]).toBe(ConfirmationDialogComponent as any);
      expect((dialog.open.calls.mostRecent().args[1] as any).data.text).toContain('Log off aurora1 (from 192.0.2.10, vbs-tool/2.1)?');
      const post = http.expectOne((r) => r.method === 'POST' && r.url === 'https://dres.test/api/v2/login/logoff');
      expect(post.request.body).toEqual({ id: 16 });
      expect(post.request.withCredentials).toBeTrue();
      /* While the request is on its way, no other client can be logged off. */
      fixture.detectChanges();
      expect(buttons().filter((b) => b != null).every((b) => b.disabled)).toBeTrue();
      post.flush({ status: true, description: "'aurora1' was logged off (192.0.2.10)." });
      expect(snackBar.open).toHaveBeenCalledWith("'aurora1' was logged off (192.0.2.10).", null, { duration: 5000 });
      const after = sessions({ sessions: 2 });
      after.attempts[1] = { ...after.attempts[1], active: false };
      after.attempts.unshift({ id: 18, timestamp: T0 + 9500, username: 'aurora1', address: '192.0.2.10', outcome: 'LOGGED_OFF', role: 'PARTICIPANT', by: 'root' });
      answer(after);
      expect(text(attemptRows()[0].querySelector('.ll-chip'))).toBe('Logged off');
      expect(text(attemptRows()[0].querySelector('.ll-by'))).toBe('by root');
      expect(buttons().map((b) => b != null)).toEqual([false, false, false, true, true, false, false, false]);
      expect(text(element().querySelector('.ll-sessions'))).toBe('devices2 clients logged in');
    });

    it('does nothing if the question is answered with no', () => {
      answer(sessions());
      confirmed = false;
      buttons()[3].click();
      expect(dialog.open).toHaveBeenCalledTimes(1);
      http.expectNone((r) => r.method === 'POST');
      expect(snackBar.open).not.toHaveBeenCalled();
    });

    it('says so if the client is not logged in anymore, or cannot be logged off, and fetches the log again', () => {
      answer(sessions());
      component.logOff(component.rows[3]);
      http.expectOne((r) => r.method === 'POST').flush({ status: false, description: 'This client is not logged in anymore.' }, { status: 404, statusText: 'Not Found' });
      expect(snackBar.open.calls.mostRecent().args[0]).toBe("'borealis2' could not be logged off (this client is not logged in anymore).");
      answer(sessions());
      component.logOff(component.rows[3]);
      http.expectOne((r) => r.method === 'POST').flush({ description: 'nope' }, { status: 500, statusText: 'Server Error' });
      expect(snackBar.open.calls.mostRecent().args[0]).toBe("'borealis2' could not be logged off (nope).");
      answer(sessions());
      expect(component.loggingOff).toBeNull();
    });

    it('fetches the log once more if a client was logged off while an answer was on its way', () => {
      answer(sessions());
      jasmine.clock().tick(LoginLogComponent.REFRESH_MS);
      /* The request of the timer is on its way; its answer is from before the client is logged off. */
      const stale = http.expectOne((r) => r.method === 'GET');
      component.logOff(component.rows[1]);
      http.expectOne((r) => r.method === 'POST').flush({ status: true, description: 'done' });
      stale.flush(sessions());
      fixture.detectChanges();
      answer(sessions({ sessions: 2 }));
      http.expectNone((r) => r.method === 'GET');
    });

    it('shows why a login was ended by a later login of the same user', () => {
      answer(sessions());
      expect(text(attemptRows()[0].querySelector('.ll-chip'))).toBe('Ended by a new login');
      expect(attemptRows()[0].classList.contains('ll-REPLACED')).toBeTrue();
      expect(text(attemptRows()[0].querySelector('.ll-note'))).toBe('The user has logged in again, from 192.0.2.10; only the latest login of a user counts.');
      expect(attemptRows()[5].classList.contains('ll-LOGGED_OFF')).toBeTrue();
      /* Neither counts as a failed attempt. */
      expect(text(element().querySelector('.ll-count'))).toContain('1 failed');
    });

    it('asks the server for the logins that have not ended only, if that is switched on', () => {
      answer(sessions());
      component.activeOnly = true;
      component.changed();
      const only = sessions();
      only.attempts = only.attempts.filter((a) => a.active);
      only.matching = 3;
      answer(only, '500', 'true');
      expect(attemptRows().length).toBe(3);
      expect(text(element().querySelector('.ll-count'))).toContain('3 shown (7 kept by the server)');
      jasmine.clock().tick(LoginLogComponent.REFRESH_MS);
      answer(sessions({ attempts: [], sessions: 0, matching: 0 }), '500', 'true');
      expect(text(element().querySelector('.ll-empty'))).toBe('Nobody is logged in.');
      component.activeOnly = false;
      component.changed();
      answer(sessions());
      expect(attemptRows().length).toBe(7);
    });

    it('keeps a row apart from every other by the number of its entry', () => {
      answer(sessions());
      const same = { timestamp: T0, username: 'aurora1', address: '192.0.2.10', outcome: 'SUCCESS' as const };
      expect(component.trackAttempt(0, { ...same, id: 5 })).not.toBe(component.trackAttempt(1, { ...same, id: 6 }));
      /* Entries from before there were numbers are told apart as before. */
      expect(component.trackAttempt(0, same)).toBe(`${T0}|aurora1|192.0.2.10|SUCCESS`);
    });
  });
});
