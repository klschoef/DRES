import { ComponentFixture, TestBed } from '@angular/core/testing';
import { CommonModule } from '@angular/common';
import { NO_ERRORS_SCHEMA } from '@angular/core';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting, TestRequest } from '@angular/common/http/testing';
import { MatDialog } from '@angular/material/dialog';
import { AppConfig } from '../../app.config';
import { ChangeLogComponent } from './change-log.component';
import { ChangeLog } from './change-log';
import { ChangeViewDialogComponent } from './change-view-dialog.component';

describe('ChangeLogComponent', () => {
  let fixture: ComponentFixture<ChangeLogComponent>;
  let component: ChangeLogComponent;
  let http: HttpTestingController;
  let dialog: jasmine.SpyObj<MatDialog>;
  const T0 = new Date(2027, 0, 5, 9, 0, 0).getTime();

  const element = () => fixture.nativeElement as HTMLElement;
  const rows = () => Array.from(element().querySelectorAll('tr.cl-change')) as HTMLElement[];
  const text = (e: Element | null) => (e?.textContent ?? '').replace(/\s+/g, ' ').trim();
  const cells = (selector: string) => rows().map((row) => text(row.querySelector(selector)));

  function log(overrides: Partial<ChangeLog> = {}): ChangeLog {
    return {
      changes: [
        { id: 6, timestamp: T0 + 9000, kind: 'EVALUATION', action: 'STOPPED', targetId: 'e1', target: 'VBS 2027 day 1', what: "Task 'kisv-1'", details: 'ended: its time is over' },
        { id: 5, timestamp: T0 + 8000, kind: 'EVALUATION', action: 'STARTED', user: 'klaus', targetId: 'e1', target: 'VBS 2027 day 1', what: "Task 'kisv-1'" },
        { id: 4, timestamp: T0 + 7000, kind: 'EVALUATION', action: 'CREATED', user: 'klaus', targetId: 'e1', target: 'VBS 2027 day 1', what: 'Evaluation', details: "from template 'VBS 2027', synchronous, logins per user: 1" },
        { id: 3, timestamp: T0 + 2000, kind: 'TEMPLATE', action: 'DELETED', user: 'admin', targetId: 't1', target: 'VBS 2027', what: "Task 'old'" },
        { id: 2, timestamp: T0 + 1000, kind: 'TEMPLATE', action: 'MODIFIED', user: 'admin', targetId: 't1', target: 'VBS 2027', what: "Task 'kisv-1'", details: 'duration 300 s → 360 s; hints' },
        { id: 1, timestamp: T0, kind: 'TEMPLATE', action: 'ADDED', user: 'admin', targetId: 't1', target: 'VBS 2027', what: "Task 'kisv-1'", details: "group 'KIS-V', type 'KIS-V', 300 s" },
      ],
      matching: 6,
      total: 6,
      now: T0 + 10000,
      ...overrides,
    };
  }

  function request(): TestRequest {
    return http.expectOne((r) => r.method === 'GET' && r.url === 'https://dres.test/api/v2/change/log');
  }

  /** Answers the request for the log that is on its way. */
  function answer(body: ChangeLog, expected: { limit?: string; filter?: string | null; kind?: string | null } = {}) {
    const open = request();
    expect(open.request.params.get('limit')).toBe(expected.limit ?? '500');
    expect(open.request.params.get('filter')).toBe(expected.filter ?? null);
    expect(open.request.params.get('kind')).toBe(expected.kind ?? null);
    expect(open.request.withCredentials).toBeTrue();
    open.flush(body);
    fixture.detectChanges();
  }

  beforeEach(() => {
    jasmine.clock().install();
    jasmine.clock().mockDate(new Date(T0 + 10000));
    dialog = jasmine.createSpyObj('MatDialog', ['open']);
    TestBed.configureTestingModule({
      declarations: [ChangeLogComponent],
      /* The controls of the header are not part of this test: the page is driven through the component. */
      imports: [CommonModule],
      schemas: [NO_ERRORS_SCHEMA],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: AppConfig, useValue: { resolveApiUrl: (path: string) => 'https://dres.test/api/v2' + path } },
        { provide: MatDialog, useValue: dialog },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(ChangeLogComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
    jasmine.clock().tick(1);
  });

  afterEach(() => {
    fixture.destroy();
    http.verify();
    jasmine.clock().uninstall();
  });

  it('lists the changes, the latest first: when, who, where, what was done to what, and the details', () => {
    answer(log());
    expect(rows().length).toBe(6);
    expect(cells('.cl-time')).toEqual(['2027-01-05 09:00:09', '2027-01-05 09:00:08', '2027-01-05 09:00:07', '2027-01-05 09:00:02', '2027-01-05 09:00:01', '2027-01-05 09:00:00']);
    expect(cells('.cl-user')).toEqual(['server', 'klaus', 'klaus', 'admin', 'admin', 'admin']);
    expect(cells('.cl-kind-chip')).toEqual(['Evaluation', 'Evaluation', 'Evaluation', 'Template', 'Template', 'Template']);
    expect(cells('.cl-name')).toEqual(['VBS 2027 day 1', 'VBS 2027 day 1', 'VBS 2027 day 1', 'VBS 2027', 'VBS 2027', 'VBS 2027']);
    expect(cells('.cl-chip')).toEqual(['stopped', 'started', 'created', 'deleted', 'modified', 'added']);
    expect(cells('.cl-subject')).toEqual(["Task 'kisv-1'", "Task 'kisv-1'", 'Evaluation', "Task 'old'", "Task 'kisv-1'", "Task 'kisv-1'"]);
    expect(cells('.cl-details')[4]).toBe('duration 300 s → 360 s; hints');
    expect(cells('.cl-details')[1]).toBe('');
    expect(text(element().querySelector('.cl-count'))).toBe('6 shown');
    expect(text(element().querySelector('.cl-rule'))).toContain('The server keeps the last 6 changes.');
  });

  it('marks each row by what was done and to what, and what the server did by itself', () => {
    answer(log());
    const classes = rows().map((row) => row.className.split(' ').filter((name) => name.startsWith('cl-') && name !== 'cl-change').join(' '));
    expect(classes).toEqual(['cl-EVALUATION cl-STOPPED', 'cl-EVALUATION cl-STARTED', 'cl-EVALUATION cl-CREATED', 'cl-TEMPLATE cl-DELETED', 'cl-TEMPLATE cl-MODIFIED', 'cl-TEMPLATE cl-ADDED']);
    expect(rows().map((row) => row.querySelector('.cl-user').classList.contains('cl-server'))).toEqual([true, false, false, false, false, false]);
    /* Read out as a sentence. */
    expect(rows()[5].getAttribute('aria-label')).toBe("admin added task 'kisv-1' (group 'KIS-V', type 'KIS-V', 300 s)");
    expect(rows()[0].getAttribute('aria-label')).toBe("server stopped task 'kisv-1' (ended: its time is over)");
  });

  it('links a change of a template to the template, unless the template itself was deleted; an evaluation has no link', () => {
    const body = log();
    body.changes.unshift({ id: 7, timestamp: T0 + 9500, kind: 'TEMPLATE', action: 'DELETED', user: 'admin', targetId: 't9', target: 'Gone', what: 'Template' });
    answer(body);
    expect(component.link(body.changes[0])).toBeNull();
    expect(component.link(body.changes[1])).toBeNull();
    expect(component.link(body.changes[4])).toEqual(['/template/builder', 't1']);
    expect(component.link({ ...body.changes[4], targetId: undefined })).toBeNull();
    expect(rows().map((row) => row.querySelector('a.cl-name') != null)).toEqual([false, false, false, false, true, true, true]);
  });

  it('asks the server with the filter once the typing pauses, and for one kind of changes at once', () => {
    answer(log());
    component.filterValue = 'kis';
    component.filterChanged();
    component.filterValue = 'kisv-1 ';
    component.filterChanged();
    http.expectNone((r) => r.url.endsWith('/change/log'));
    jasmine.clock().tick(ChangeLogComponent.FILTER_DELAY_MS);
    answer(log({ changes: log().changes.filter((c) => c.what.includes('kisv-1')), matching: 4 }), { filter: 'kisv-1' });
    expect(rows().length).toBe(4);
    expect(component.filtered).toBeTrue();

    component.kind = 'TEMPLATE';
    component.refresh();
    answer(log({ changes: log().changes.slice(4), matching: 2 }), { filter: 'kisv-1', kind: 'TEMPLATE' });
    expect(cells('.cl-kind-chip')).toEqual(['Template', 'Template']);

    component.clearFilter();
    answer(log({ changes: log().changes.slice(3), matching: 3 }), { kind: 'TEMPLATE' });
    component.kind = 'ALL';
    component.refresh();
    answer(log());
    expect(component.filtered).toBeFalse();
  });

  it('says how many more there are than it shows', () => {
    answer(log({ matching: 812, total: 4000 }));
    expect(text(element().querySelector('.cl-count'))).toBe('6 shown of 812 kept by the server');
    component.filterValue = 'x';
    component.refresh();
    answer(log({ matching: 40, total: 4000 }), { filter: 'x' });
    expect(text(element().querySelector('.cl-count'))).toBe('6 shown of 40 that match');
    component.limit = 2000;
    component.refresh();
    answer(log(), { filter: 'x', limit: '2000' });
  });

  it('fetches the log again every five seconds, unless that is switched off; one request at a time', () => {
    answer(log());
    jasmine.clock().tick(ChangeLogComponent.REFRESH_MS);
    const open = request();
    jasmine.clock().tick(ChangeLogComponent.REFRESH_MS);
    /* The answer is still on its way: what is asked for again is asked for once it has come. */
    http.expectNone((r) => r.url.endsWith('/change/log'));
    open.flush(log());
    answer(log());
    component.autoRefresh = false;
    jasmine.clock().tick(ChangeLogComponent.REFRESH_MS * 3);
    http.expectNone((r) => r.url.endsWith('/change/log'));
  });

  it('says that nothing has been changed, or that nothing matches', () => {
    answer({ changes: [], matching: 0, total: 0, now: T0 });
    expect(text(element().querySelector('.cl-empty'))).toBe('Nothing has been changed since the log was started.');
    component.filterValue = 'nothing';
    component.refresh();
    answer({ changes: [], matching: 0, total: 9, now: T0 }, { filter: 'nothing' });
    expect(text(element().querySelector('.cl-empty'))).toBe('No change matches.');
    /* An answer that leaves things out. */
    component.clearFilter();
    answer({ now: T0 } as any);
    expect(rows().length).toBe(0);
  });

  it('says so if the log cannot be loaded, and keeps what it has', () => {
    answer(log());
    component.refresh();
    request().flush({ description: 'Unauthorized request!' }, { status: 401, statusText: 'Unauthorized' });
    fixture.detectChanges();
    expect(text(element().querySelector('.cl-error'))).toBe('Only administrators can see the change log.');
    expect(rows().length).toBe(6);
    component.refresh();
    request().flush({ description: 'boom' }, { status: 500, statusText: 'Server Error' });
    fixture.detectChanges();
    expect(text(element().querySelector('.cl-error'))).toBe('The change log could not be loaded (boom).');
    component.refresh();
    answer(log());
    expect(element().querySelector('.cl-error')).toBeNull();
  });

  it('has a button View in every row that opens the details of that entry', () => {
    const body = log();
    body.changes[4].detailed = true;
    answer(body);
    const buttons = rows().map((row) => row.querySelector('button.cl-view') as HTMLButtonElement);
    expect(buttons.every((button) => button != null)).toBeTrue();
    expect(buttons.map((button) => text(button))).toEqual(Array(6).fill('visibility View'));
    expect(buttons[4].getAttribute('aria-label')).toBe("View the details: admin modified task 'kisv-1' (duration 300 s → 360 s; hints)");
    /* The header of the column is there for a screen reader. */
    expect(text(element().querySelector('th.cl-view-head'))).toBe('View');

    buttons[4].click();
    expect(dialog.open).toHaveBeenCalledTimes(1);
    const [what, config] = dialog.open.calls.mostRecent().args as any[];
    expect(what).toBe(ChangeViewDialogComponent);
    expect(config.data.change).toBe(body.changes[4]);
    /* A change of a template that is still there can be opened from the dialog. */
    expect(config.data.link).toEqual(['/template/builder', 't1']);
    expect(config.maxWidth).toBe('96vw');
    /* The page itself asks for nothing: the dialog fetches the details. */
    http.expectNone((r) => r.url.includes('/change/log/'));

    /* An entry without details, and one of an evaluation: the dialog opens for them as well. */
    buttons[0].click();
    expect(dialog.open).toHaveBeenCalledTimes(2);
    const last = dialog.open.calls.mostRecent().args[1] as any;
    expect(last.data.change.id).toBe(6);
    expect(last.data.link).toBeNull();
  });

  it('keeps the button View when nothing is listed: the empty line spans the whole table', () => {
    answer({ changes: [], matching: 0, total: 0, now: T0 });
    expect(element().querySelector('button.cl-view')).toBeNull();
    expect(element().querySelector('.cl-empty td').getAttribute('colspan')).toBe(String(element().querySelectorAll('.cl-table thead th').length));
  });

  it('shows names and texts as they are, whatever they contain', () => {
    answer(log({ changes: [{ id: 9, timestamp: T0, kind: 'TEMPLATE', action: 'ADDED', user: '<img src=x onerror=alert(1)>', target: '<b>bold</b>', what: "Task '<script>alert(2)</script>'", details: '<i>x</i>' }] }));
    expect(text(rows()[0].querySelector('.cl-user'))).toBe('<img src=x onerror=alert(1)>');
    expect(text(rows()[0].querySelector('.cl-name'))).toBe('<b>bold</b>');
    expect(rows()[0].querySelector('img')).toBeNull();
    expect(rows()[0].querySelector('b')).toBeNull();
    expect(rows()[0].querySelector('script')).toBeNull();
    expect(rows()[0].querySelector('i')).toBeNull();
  });

  it('stops fetching when the page is left', () => {
    answer(log());
    fixture.destroy();
    jasmine.clock().tick(ChangeLogComponent.REFRESH_MS * 3);
    http.expectNone((r) => r.url.endsWith('/change/log'));
  });
});
