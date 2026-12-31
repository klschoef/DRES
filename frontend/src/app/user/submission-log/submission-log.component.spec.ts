import { ComponentFixture, TestBed } from '@angular/core/testing';
import { NO_ERRORS_SCHEMA } from '@angular/core';
import { CommonModule } from '@angular/common';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting, TestRequest } from '@angular/common/http/testing';
import { AppConfig } from '../../app.config';
import { SubmissionLogComponent } from './submission-log.component';
import { SubmissionLog } from './submission-log';
import { MatDialog } from '@angular/material/dialog';

describe('SubmissionLogComponent', () => {
  let fixture: ComponentFixture<SubmissionLogComponent>;
  let component: SubmissionLogComponent;
  let http: HttpTestingController;
  let dialog: jasmine.SpyObj<MatDialog>;
  const T0 = new Date(2027, 0, 5, 9, 0, 0).getTime();

  const element = () => fixture.nativeElement as HTMLElement;
  const rows = () => Array.from(element().querySelectorAll('tr.sl-entry')) as HTMLElement[];
  const text = (e: Element | null) => (e?.textContent ?? '').replace(/\s+/g, ' ').trim();
  const cells = (selector: string) => rows().map((row) => text(row.querySelector(selector)));

  function log(overrides: Partial<SubmissionLog> = {}): SubmissionLog {
    return {
      entries: [
        { id: 6, timestamp: T0 + 9000, outcome: 'REJECTED', address: '198.51.100.7', evaluationId: 'e-1', evaluation: 'VBS 2027', code: 401, reason: 'Not logged in: the request states no session.', repeats: 37, last: T0 + 40000, client: 'python-requests/2.32' },
        { id: 5, timestamp: T0 + 8000, outcome: 'REJECTED', address: '192.0.2.10', evaluationId: 'e-1', evaluation: 'VBS 2027', taskId: 't-1', task: 'kis-1', user: 'aurora1', team: 'aurora', answers: [{ item: 'video_00017', start: 10000, end: 12000 }], code: 412, reason: 'Duplicate submission received.' },
        { id: 4, timestamp: T0 + 7000, outcome: 'ACCEPTED', address: '192.0.2.11', evaluationId: 'e-1', evaluation: 'VBS 2027', taskId: 't-2', task: 'avs-1', user: 'borealis2', team: 'borealis', verdict: 'INDETERMINATE', verdictNow: 'CORRECT', verdictChanged: T0 + 30000, submissionId: 's-4', hidden: true },
        { id: 3, timestamp: T0 + 2123, outcome: 'ACCEPTED', address: '192.0.2.10', evaluationId: 'e-1', evaluation: 'VBS 2027', taskId: 't-1', task: 'kis-1', user: 'aurora1', team: 'aurora', answers: [{ item: 'video_00017', start: 10000, end: 12000 }], verdict: 'CORRECT', submissionId: 's-3', client: 'Mozilla/5.0 (X11; Linux x86_64) Chrome/131.0 Safari/537.36' },
        { id: 2, timestamp: T0 + 1000, outcome: 'ACCEPTED', address: '192.0.2.12', evaluationId: 'e-1', evaluation: 'VBS 2027', taskId: 't-1', task: 'kis-1', user: 'solo', team: 'solo', answers: [{ text: 'A red bicycle' }, { text: 'second' }], moreAnswers: 3, verdict: 'UNDECIDABLE', reason: 'Ignored: the user already has a correct submission for this item.', submissionId: 's-2' },
        { id: 1, timestamp: T0, outcome: 'REJECTED', address: '192.0.2.10', evaluationId: 'no-such-evaluation', user: 'aurora1', code: 404, reason: "Evaluation with ID 'no-such-evaluation' could not be found." },
      ],
      matching: 6,
      total: 6,
      accepted: 3,
      rejected: 39,
      now: T0 + 36500,
      ...overrides,
    };
  }

  /** The request for the log that is on its way. */
  function request(): TestRequest {
    return http.expectOne((r) => r.method === 'GET' && r.url === 'https://dres.test/api/v2/submission/log');
  }

  /** Answers the request for the log that is on its way. */
  function answer(body: SubmissionLog, expected: { limit?: string; filter?: string | null; rejected?: string | null } = {}) {
    const open = request();
    expect(open.request.params.get('limit')).toBe(expected.limit ?? '500');
    expect(open.request.params.get('filter')).toBe(expected.filter ?? null);
    expect(open.request.params.get('rejected')).toBe(expected.rejected ?? null);
    expect(open.request.withCredentials).toBeTrue();
    open.flush(body);
    fixture.detectChanges();
  }

  beforeEach(() => {
    dialog = jasmine.createSpyObj('MatDialog', ['open']);
    jasmine.clock().install();
    jasmine.clock().mockDate(new Date(T0 + 36500));
    TestBed.configureTestingModule({
      declarations: [SubmissionLogComponent],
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
    fixture = TestBed.createComponent(SubmissionLogComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
    jasmine.clock().tick(1);
  });

  afterEach(() => {
    fixture.destroy();
    http.verify();
    jasmine.clock().uninstall();
  });

  it('lists the attempts, the latest first, with time, evaluation and task, user, what was submitted and the result', () => {
    answer(log());
    expect(rows().length).toBe(6);
    expect(cells('.sl-time')).toEqual([
      '2027-01-05 09:00:09.000',
      '2027-01-05 09:00:08.000',
      '2027-01-05 09:00:07.000',
      '2027-01-05 09:00:02.123',
      '2027-01-05 09:00:01.000',
      '2027-01-05 09:00:00.000',
    ]);
    expect(cells('.sl-target')).toEqual(['VBS 2027', 'VBS 2027 · kis-1', 'VBS 2027 · avs-1', 'VBS 2027 · kis-1', 'VBS 2027 · kis-1', 'no-such-evaluation']);
    expect(cells('.sl-user')).toEqual(['', 'aurora1', 'borealis2', 'aurora1', 'solo', 'aurora1']);
    expect(cells('.sl-team')).toEqual(['', 'aurora', 'borealis', 'aurora', '', '']);
    expect(cells('.sl-chip')).toEqual(['Rejected', 'Rejected', 'Awaiting verdict', 'Correct', 'Undecidable', 'Rejected']);
    expect(cells('.sl-address')).toEqual(['198.51.100.7', '192.0.2.10', '192.0.2.11', '192.0.2.10', '192.0.2.12', '192.0.2.10']);
    expect(rows().map((row) => row.className.split(' ').find((name) => name.startsWith('sl-') && name !== 'sl-entry'))).toEqual([
      'sl-REJECTED',
      'sl-REJECTED',
      'sl-INDETERMINATE',
      'sl-CORRECT',
      'sl-UNDECIDABLE',
      'sl-REJECTED',
    ]);
    expect(text(rows()[3].querySelector('.sl-answers'))).toBe('video_00017 · 0:10.000 – 0:12.000');
    expect(Array.from(rows()[4].querySelectorAll('.sl-answer')).map(text)).toEqual(['“A red bicycle”', '“second”', '… and 3 more']);
    expect(cells('.sl-client')).toEqual(['python-requests/2.32', '', '', 'Chrome on Linux', '', '']);
  });

  it('says why an attempt was rejected, with the status of the answer, and how often it was', () => {
    answer(log());
    expect(cells('.sl-code')).toEqual(['401', '412', '', '', '', '404']);
    expect(text(rows()[0].querySelector('.sl-reason'))).toBe('401 Not logged in: the request states no session.');
    expect(text(rows()[1].querySelector('.sl-reason'))).toBe('412 Duplicate submission received.');
    expect(text(rows()[0].querySelector('.sl-repeats'))).toBe('× 37');
    expect(rows()[1].querySelector('.sl-repeats')).toBeNull();
    /* Nobody was logged in: the row says so, instead of a name. */
    expect(text(rows()[0].querySelector('.sl-nobody'))).toBe('not logged in');
    expect(rows()[1].querySelector('.sl-nobody')).toBeNull();
    /* An evaluation the user is not part of is shown by the ID that was asked for, marked as unknown. */
    expect(rows()[5].querySelector('.sl-evaluation').classList.contains('sl-unknown')).toBeTrue();
    expect(rows()[1].querySelector('.sl-evaluation').classList.contains('sl-unknown')).toBeFalse();
    /* A remark of a submission that was taken stands where the reasons are. */
    expect(text(rows()[4].querySelector('.sl-reason'))).toBe('Ignored: the user already has a correct submission for this item.');
  });

  it('shows the verdict a submission has by now next to the one it arrived with', () => {
    answer(log());
    expect(text(rows()[2].querySelector('.sl-now'))).toBe('→ Correct');
    expect(rows()[2].querySelector('.sl-now').classList.contains('sl-now-CORRECT')).toBeTrue();
    expect(rows()[3].querySelector('.sl-now')).toBeNull();
  });

  it('says that what was submitted is hidden while a task with hidden results is running', () => {
    answer(log());
    expect(text(rows()[2].querySelector('.sl-submitted'))).toBe('Hidden until the task ends');
    expect(rows()[2].querySelector('.sl-answer')).toBeNull();
    expect(rows()[3].querySelector('.sl-hidden')).toBeNull();
  });

  it('says how many entries are shown, how many attempts they stand for and what the server keeps', () => {
    answer(log({ matching: 1200, total: 20000, accepted: 18000, rejected: 4100 }));
    expect(text(element().querySelector('.sl-count'))).toBe('6 shown of 1200 kept by the server, standing for 42 attempts');
    expect(text(element().querySelector('.sl-rule'))).toContain('The server keeps the last 20000 entries (18000 submissions taken, 4100 attempts rejected).');
    expect(component.attempts).toBe(42);

    component.refresh();
    answer(log({ entries: log().entries.slice(3, 5), matching: 2, total: 20000 }));
    expect(text(element().querySelector('.sl-count'))).toBe('2 shown');
  });

  it('lets the server filter: by text, once the typing pauses, and by rejected attempts', () => {
    answer(log());
    component.filterValue = ' aur';
    component.filterChanged();
    jasmine.clock().tick(100);
    component.filterValue = ' aurora ';
    component.filterChanged();
    jasmine.clock().tick(SubmissionLogComponent.FILTER_DELAY_MS - 1);
    http.expectNone((r) => r.url.endsWith('/submission/log'));
    jasmine.clock().tick(1);
    answer(log({ entries: log().entries.filter((e) => e.user === 'aurora1'), matching: 3 }), { filter: 'aurora' });
    expect(cells('.sl-user')).toEqual(['aurora1', 'aurora1', 'aurora1']);
    expect(component.filtered).toBeTrue();

    component.rejectedOnly = true;
    component.refresh();
    answer(log({ entries: [], matching: 0 }), { filter: 'aurora', rejected: 'true' });
    expect(rows().length).toBe(0);
    expect(text(element().querySelector('.sl-empty'))).toBe('No attempt matches.');

    component.rejectedOnly = false;
    component.clearFilter();
    answer(log());
    expect(component.filtered).toBeFalse();
    expect(rows().length).toBe(6);
  });

  it('says so when nobody has submitted anything yet', () => {
    answer(log({ entries: [], matching: 0, total: 0, accepted: 0, rejected: 0 }));
    expect(text(element().querySelector('.sl-empty'))).toBe('Nobody has tried to submit since the log was started.');
    /* The server leaves out what is empty. */
    component.refresh();
    answer({ matching: 0, total: 0, accepted: 0, rejected: 0, now: T0 } as SubmissionLog);
    expect(rows().length).toBe(0);
    expect(component.log.entries).toEqual([]);
  });

  it('fetches the log again every three seconds, unless that is switched off, and with the number of entries that is chosen', () => {
    answer(log());
    jasmine.clock().tick(SubmissionLogComponent.REFRESH_MS - 2);
    http.expectNone((r) => r.url.endsWith('/submission/log'));
    jasmine.clock().tick(2);
    answer(log({ entries: log().entries.slice(0, 2) }));
    expect(rows().length).toBe(2);

    component.autoRefresh = false;
    jasmine.clock().tick(SubmissionLogComponent.REFRESH_MS * 3);
    http.expectNone((r) => r.url.endsWith('/submission/log'));

    component.limit = 2000;
    component.refresh();
    answer(log(), { limit: '2000' });
    expect(rows().length).toBe(6);
  });

  it('does not send a second request while one is on its way, and asks again afterwards if what is asked for has changed', () => {
    const first = request();
    component.filterValue = 'borealis';
    component.refresh();
    component.refresh();
    http.expectNone((r) => r.params.has('filter'));
    first.flush(log());
    fixture.detectChanges();
    /* The answer to the old question is not the last word. */
    answer(log({ entries: [log().entries[2]], matching: 1 }), { filter: 'borealis' });
    expect(cells('.sl-user')).toEqual(['borealis2']);
    jasmine.clock().tick(10);
    http.expectNone((r) => r.url.endsWith('/submission/log'));
  });

  it('keeps what it shows and says what went wrong when the log cannot be fetched', () => {
    answer(log());
    component.refresh();
    request().flush({ description: 'Unauthorized request!' }, { status: 401, statusText: 'Unauthorized' });
    fixture.detectChanges();
    expect(text(element().querySelector('.sl-error'))).toBe('Only administrators can see the submission log.');
    expect(rows().length).toBe(6);

    component.refresh();
    request().flush({ description: 'Internal server error' }, { status: 500, statusText: 'Server Error' });
    fixture.detectChanges();
    expect(text(element().querySelector('.sl-error'))).toBe('The submission log could not be loaded (Internal server error).');

    component.refresh();
    answer(log());
    expect(element().querySelector('.sl-error')).toBeNull();
  });

  it('shows names and texts as they are, whatever they contain', () => {
    const odd = log();
    odd.entries = [{ ...odd.entries[3], user: '<img src=x onerror=alert(1)>', answers: [{ text: '<b>bold</b>' }], reason: '<script>alert(2)</script>' }];
    answer(odd);
    expect(text(rows()[0].querySelector('.sl-user'))).toBe('<img src=x onerror=alert(1)>');
    expect(text(rows()[0].querySelector('.sl-answer'))).toBe('“<b>bold</b>”');
    expect(rows()[0].querySelector('img')).toBeNull();
    expect(rows()[0].querySelector('b')).toBeNull();
    expect(rows()[0].querySelector('script')).toBeNull();
  });

  it('has a button that shows what was submitted wherever there is something to show', () => {
    const body = log();
    body.entries = [
      { ...body.entries[3], id: 31, answers: [{ item: 'v_00123', start: 10000, end: 12500 }] },
      { ...body.entries[3], id: 32, outcome: 'REJECTED', code: 412, verdict: undefined, answers: [{ item: 'v_00007' }], reason: 'Task is not running.' },
      { ...body.entries[3], id: 33, answers: [{ text: 'a red car' }] },
      { ...body.entries[3], id: 34, answers: [], hidden: true },
      { ...body.entries[3], id: 35, outcome: 'REJECTED', code: 400, verdict: undefined, answers: [] },
    ];
    answer(body);
    const buttons = rows().map((row) => row.querySelector('button.sl-view') as HTMLButtonElement | null);
    expect(buttons.map((b) => b != null)).toEqual([true, true, true, false, false]);
    expect(text(buttons[0])).toBe('visibility View');
    expect(buttons[0].getAttribute('aria-label')).toBe('View what aurora1 has submitted');

    buttons[1].click();
    expect(dialog.open).toHaveBeenCalledTimes(1);
    const [what, config] = dialog.open.calls.mostRecent().args as any[];
    expect(what.name).toBe('SubmissionViewDialogComponent');
    /* Looking only: nothing can be rated from the log. */
    expect(config.data.rate).toBeUndefined();
    expect(config.data.title).toContain('aurora1');
    expect(config.data.title).toContain('v_00007');
    /* The server is asked for the entry by its number when the dialog loads. */
    http.expectNone((r) => r.url.includes('/view'));
    let view: any = null;
    config.data.load().subscribe((v: any) => (view = v));
    const fetch = http.expectOne((r) => r.method === 'GET' && r.url === 'https://dres.test/api/v2/submission/log/32/view');
    expect(fetch.request.withCredentials).toBeTrue();
    fetch.flush({ evaluationId: 'e', answerSet: { id: '', status: 'INDETERMINATE', taskId: '', answers: [] }, note: 'This attempt was rejected: Task is not running.' });
    expect(view.note).toBe('This attempt was rejected: Task is not running.');

    /* Where there is nothing to show, nothing is opened. */
    component.view(body.entries[3]);
    component.view(body.entries[4]);
    expect(dialog.open).toHaveBeenCalledTimes(1);
  });

  it('stops fetching when the page is left', () => {
    answer(log());
    fixture.destroy();
    jasmine.clock().tick(SubmissionLogComponent.REFRESH_MS * 3);
    http.expectNone((r) => r.url.endsWith('/submission/log'));
  });
});
