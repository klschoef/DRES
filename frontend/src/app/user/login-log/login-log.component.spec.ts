import { ComponentFixture, TestBed } from '@angular/core/testing';
import { NO_ERRORS_SCHEMA } from '@angular/core';
import { CommonModule } from '@angular/common';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { MatSnackBar } from '@angular/material/snack-bar';
import { AppConfig } from '../../app.config';
import { LoginLogComponent } from './login-log.component';
import { LoginLog } from './login-log';

describe('LoginLogComponent', () => {
  let fixture: ComponentFixture<LoginLogComponent>;
  let component: LoginLogComponent;
  let http: HttpTestingController;
  let snackBar: jasmine.SpyObj<MatSnackBar>;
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
      maxAttempts: 5,
      lockSeconds: 300,
      now: T0 + 36500,
      ...overrides,
    };
  }

  /** Answers the request for the log that is on its way. */
  function answer(body: LoginLog, limit = '500') {
    const request = http.expectOne((r) => r.method === 'GET' && r.url === 'https://dres.test/api/v2/login/log');
    expect(request.request.params.get('limit')).toBe(limit);
    expect(request.request.withCredentials).toBeTrue();
    request.flush(body);
    fixture.detectChanges();
  }

  beforeEach(() => {
    jasmine.clock().install();
    jasmine.clock().mockDate(new Date(T0 + 36500));
    snackBar = jasmine.createSpyObj('MatSnackBar', ['open']);
    TestBed.configureTestingModule({
      declarations: [LoginLogComponent],
      /* The controls of the header are not part of this test: the page is driven through the component. */
      imports: [CommonModule],
      schemas: [NO_ERRORS_SCHEMA],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: MatSnackBar, useValue: snackBar },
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

  it('filters, and shows failed attempts only if asked to', () => {
    answer(log());
    component.filterValue = 'aurora';
    component.applyFilter();
    fixture.detectChanges();
    expect(attemptRows().map((r) => text(r.querySelector('.ll-user')))).toEqual(['aurora1']);
    expect(text(element().querySelector('.ll-count'))).toContain('1 shown of 4 loaded');
    component.failedOnly = true;
    component.applyFilter();
    fixture.detectChanges();
    expect(attemptRows().length).toBe(0);
    expect(text(element().querySelector('.ll-empty'))).toBe('No attempt matches the filter.');
    component.filterValue = '';
    component.applyFilter();
    fixture.detectChanges();
    expect(attemptRows().length).toBe(3);
    /* The filter stays when the log is fetched again. */
    jasmine.clock().tick(LoginLogComponent.REFRESH_MS);
    answer(log());
    expect(attemptRows().length).toBe(3);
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
  });
});
