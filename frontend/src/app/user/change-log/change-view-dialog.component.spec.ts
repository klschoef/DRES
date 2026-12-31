import { ComponentFixture, TestBed } from '@angular/core/testing';
import { CommonModule } from '@angular/common';
import { NO_ERRORS_SCHEMA } from '@angular/core';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting, TestRequest } from '@angular/common/http/testing';
import { MAT_DIALOG_DATA, MatDialogRef } from '@angular/material/dialog';
import { AppConfig } from '../../app.config';
import { Change, ChangeDetails, ChangeField } from './change-log';
import { ChangeViewDialogComponent, ChangeViewDialogData } from './change-view-dialog.component';

describe('ChangeViewDialogComponent', () => {
  let fixture: ComponentFixture<ChangeViewDialogComponent>;
  let component: ChangeViewDialogComponent;
  let http: HttpTestingController;
  let ref: jasmine.SpyObj<MatDialogRef<ChangeViewDialogComponent>>;
  const T0 = new Date(2027, 0, 5, 9, 0, 0).getTime();

  const element = () => fixture.nativeElement as HTMLElement;
  const text = (e: Element | null) => (e?.textContent ?? '').replace(/\s+/g, ' ').trim();
  const all = (selector: string) => Array.from(element().querySelectorAll(selector)) as HTMLElement[];
  const entry = () => all('.cv-entry .cv-entry-line').map((line) => `${text(line.querySelector('dt'))}: ${text(line.querySelector('dd'))}`);

  const modified: Change = { id: 12, timestamp: T0, kind: 'TEMPLATE', action: 'MODIFIED', user: 'admin', targetId: 't1', target: 'VBS 2027', what: "Task 'kisv-1'", details: 'duration 300 s → 360 s; target; hints', detailed: true };

  function open(data: ChangeViewDialogData) {
    ref = jasmine.createSpyObj('MatDialogRef', ['close']);
    TestBed.configureTestingModule({
      declarations: [ChangeViewDialogComponent],
      imports: [CommonModule],
      schemas: [NO_ERRORS_SCHEMA],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: AppConfig, useValue: { resolveApiUrl: (path: string) => 'https://dres.test/api/v2' + path } },
        { provide: MatDialogRef, useValue: ref },
        { provide: MAT_DIALOG_DATA, useValue: data },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(ChangeViewDialogComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  }

  function request(id: number): TestRequest {
    const sent = http.expectOne((r) => r.method === 'GET' && r.url === `https://dres.test/api/v2/change/log/${id}`);
    expect(sent.request.withCredentials).toBeTrue();
    return sent;
  }

  function answer(change: Change, fields: ChangeField[]) {
    request(change.id).flush({ change, fields } as ChangeDetails);
    fixture.detectChanges();
  }

  afterEach(() => {
    fixture.destroy();
    http.verify();
  });

  it('shows the entry at once and its details once they have come: before and after, side by side', () => {
    open({ change: modified, link: ['/template/builder', 't1'] });
    expect(text(element().querySelector('.cv-chip'))).toBe('modified');
    expect(text(element().querySelector('.cv-title-text'))).toBe("Task 'kisv-1'");
    expect(entry()).toEqual(['Time: 2027-01-05 09:00:00', 'User: admin', 'Template: VBS 2027', 'In short: duration 300 s → 360 s; target; hints']);
    expect(text(element().querySelector('.cv-loading'))).toBe('Loading …');
    expect(element().querySelector('.cv-table')).toBeNull();

    answer(modified, [
      { name: 'Duration', before: '300 s', after: '360 s' },
      { name: 'Target', before: 'Media item v_00101, 0:01.000 – 0:09.000', after: 'Media item v_09999, 0:01.000 – 0:09.000' },
      { name: 'Hint 1', before: 'Text “Find the red car.”\nshown from the start of the task until the task ends', after: 'Text “Find the blue car.”\nshown from the start of the task until 360 s' },
      { name: 'Hint 2', before: 'Text “It is night.”\nshown from 60 s until the task ends' },
      { name: 'Hint 3', after: 'Nothing\nshown from 90 s until 100 s' },
    ]);
    expect(element().querySelector('.cv-loading')).toBeNull();
    expect(element().querySelector('.cv-caption')).toBeNull();
    expect(element().querySelector('.cv-table').classList.contains('cv-compare')).toBeTrue();
    expect(all('.cv-compare thead th').map((th) => text(th))).toEqual(['What', 'Before', 'After']);
    const rows = all('.cv-compare tbody tr');
    expect(rows.map((row) => text(row.querySelector('th.cv-name')))).toEqual(['Duration', 'Target', 'Hint 1', 'Hint 2', 'Hint 3']);
    expect(rows.map((row) => text(row.querySelector('td.cv-before')))).toEqual([
      '300 s',
      'Media item v_00101, 0:01.000 – 0:09.000',
      'Text “Find the red car.” shown from the start of the task until the task ends',
      'Text “It is night.” shown from 60 s until the task ends',
      '–not there',
    ]);
    expect(text(rows[2].querySelector('td.cv-after'))).toBe('Text “Find the blue car.” shown from the start of the task until 360 s');
    /* The lines of a value stay lines. */
    expect(rows[2].querySelector('td.cv-after').textContent).toContain('“Find the blue car.”\nshown');
    /* What was not there before, or is not there anymore, is marked as such and has no tint. */
    expect(rows.map((row) => row.querySelector('td.cv-before').classList.contains('cv-none'))).toEqual([false, false, false, false, true]);
    expect(rows.map((row) => row.querySelector('td.cv-after').classList.contains('cv-none'))).toEqual([false, false, false, true, false]);
    expect(text(rows[3].querySelector('td.cv-after'))).toBe('–not there');
    expect(rows[3].querySelector('td.cv-after .cv-not-there').getAttribute('title')).toBe('Not there');
    /* The template can be opened from here. */
    expect(text(element().querySelector('a.cv-open'))).toBe('Open the template');
  });

  it('lists what was added, with a caption, and what the server says about an evaluation', () => {
    const added: Change = { id: 3, timestamp: T0, kind: 'TEMPLATE', action: 'ADDED', user: 'admin', targetId: 't1', target: 'VBS 2027', what: "Task 'kisv-3'", details: "group 'KIS-V', type 'KIS-V', 300 s", detailed: true };
    open({ change: added, link: null });
    answer(added, [
      { name: 'Name', after: 'kisv-3' },
      { name: 'Duration', after: '300 s' },
      { name: 'Target', after: 'Media item v_00202, 0:01.000 – 0:09.000' },
    ]);
    expect(text(element().querySelector('.cv-caption'))).toBe('What was added:');
    expect(element().querySelector('.cv-table').classList.contains('cv-list')).toBeTrue();
    expect(element().querySelector('.cv-table thead')).toBeNull();
    expect(all('.cv-list tbody tr').map((row) => `${text(row.querySelector('th'))} = ${text(row.querySelector('td'))}`)).toEqual([
      'Name = kisv-3',
      'Duration = 300 s',
      'Target = Media item v_00202, 0:01.000 – 0:09.000',
    ]);
    expect(all('.cv-list tbody tr').every((row) => row.classList.contains('cv-added'))).toBeTrue();
    expect(element().querySelector('a.cv-open')).toBeNull();
  });

  it('lists what was deleted as what it was', () => {
    const deleted: Change = { id: 4, timestamp: T0, kind: 'TEMPLATE', action: 'DELETED', user: 'admin', targetId: 't1', target: 'VBS 2027', what: "Task 'old'", detailed: true };
    open({ change: deleted });
    answer(deleted, [
      { name: 'Name', before: 'old' },
      { name: 'Duration', before: '300 s' },
    ]);
    expect(text(element().querySelector('.cv-caption'))).toBe('What was deleted:');
    expect(all('.cv-list tbody tr').map((row) => text(row.querySelector('td')))).toEqual(['old', '300 s']);
    expect(all('.cv-list tbody tr').every((row) => row.classList.contains('cv-removed'))).toBeTrue();
    /* No line "In short" for an entry without one. */
    expect(entry()).toEqual(['Time: 2027-01-05 09:00:00', 'User: admin', 'Template: VBS 2027']);
  });

  it('shows what the server did by itself, and facts next to what was changed', () => {
    const ended: Change = { id: 9, timestamp: T0, kind: 'EVALUATION', action: 'STOPPED', targetId: 'e1', target: 'VBS 2027 day 1', what: "Task 'kisv-1'", details: 'ended: its time is over', detailed: true };
    open({ change: ended });
    answer(ended, [
      { name: 'Task', value: 'kisv-1' },
      { name: 'Position', value: '1 of 6' },
      { name: 'How it ended', value: 'Its time was over (ended by the server)' },
    ]);
    expect(text(element().querySelector('.cv-chip'))).toBe('stopped');
    expect(entry()).toEqual(['Time: 2027-01-05 09:00:00', 'User: the server, by itself', 'Evaluation: VBS 2027 day 1', 'In short: ended: its time is over']);
    expect(element().querySelector('.cv-who dd').classList.contains('cv-server')).toBeTrue();
    expect(element().querySelector('.cv-caption')).toBeNull();
    expect(all('.cv-list tbody tr').every((row) => row.classList.contains('cv-fact'))).toBeTrue();
    expect(all('.cv-list tbody tr').map((row) => text(row.querySelector('td')))).toEqual(['kisv-1', '1 of 6', 'Its time was over (ended by the server)']);
  });

  it('puts a fact across both sides where things are compared', () => {
    const switched: Change = { id: 10, timestamp: T0, kind: 'EVALUATION', action: 'SWITCHED', user: 'klaus', targetId: 'e1', target: 'VBS 2027 day 1', what: "Task 'kisv-2'", details: 'next task', detailed: true };
    open({ change: switched });
    answer(switched, [
      { name: 'Current task', before: 'kisv-1 (task 1 of 6)', after: 'kisv-2 (task 2 of 6)' },
      { name: 'Duration', value: '300 s' },
    ]);
    expect(text(element().querySelector('.cv-chip'))).toBe('switched to');
    const rows = all('.cv-compare tbody tr');
    expect(rows[0].classList.contains('cv-fact')).toBeFalse();
    expect(rows[1].classList.contains('cv-fact')).toBeTrue();
    expect(rows[1].querySelector('td.cv-value').getAttribute('colspan')).toBe('2');
    expect(text(rows[1].querySelector('td.cv-value'))).toBe('300 s');
    expect(rows[1].querySelector('td.cv-before')).toBeNull();
  });

  it('says so if the server has kept no details of an entry', () => {
    const old: Change = { id: 2, timestamp: T0, kind: 'TEMPLATE', action: 'MODIFIED', user: 'admin', targetId: 't1', target: 'VBS 2027', what: "Task 'kisv-1'", details: 'target; hints' };
    open({ change: old });
    answer(old, []);
    expect(text(element().querySelector('.cv-nothing'))).toBe('The server has kept no further details of this change. (It keeps them for changes made since it was updated to do so.)');
    expect(element().querySelector('.cv-table')).toBeNull();
    /* The entry is still there. */
    expect(entry()[3]).toBe('In short: target; hints');
  });

  it('takes the entry as the server has it, and an answer that leaves things out', () => {
    open({ change: { ...modified, details: 'an older line' } });
    answer(modified, [{ name: 'Duration', before: '300 s', after: '360 s' }, null as any, { before: 'no name' } as any]);
    expect(entry()[3]).toBe('In short: duration 300 s → 360 s; target; hints');
    expect(all('.cv-compare tbody tr').length).toBe(1);
  });

  it('copes with an answer without fields', () => {
    open({ change: modified });
    request(12).flush({ change: modified } as any);
    fixture.detectChanges();
    expect(element().querySelector('.cv-nothing')).not.toBeNull();
  });

  it('says so if the details cannot be loaded, and keeps the entry', () => {
    open({ change: modified });
    request(12).flush({ description: 'The change log has no entry 12 (anymore).' }, { status: 404, statusText: 'Not Found' });
    fixture.detectChanges();
    expect(text(element().querySelector('.cv-error'))).toBe('The server does not keep this entry anymore, so its details are gone.');
    expect(element().querySelector('.cv-error').getAttribute('role')).toBe('alert');
    expect(element().querySelector('.cv-loading')).toBeNull();
    expect(element().querySelector('.cv-nothing')).toBeNull();
    expect(entry().length).toBe(4);
  });

  it('says who may see the details, and what else went wrong', () => {
    open({ change: modified });
    request(12).flush({ description: 'Unauthorized request!' }, { status: 401, statusText: 'Unauthorized' });
    fixture.detectChanges();
    expect(text(element().querySelector('.cv-error'))).toBe('Only administrators can see the details of a change.');
    fixture.destroy();
    TestBed.resetTestingModule();
    open({ change: modified });
    request(12).flush({ description: 'boom' }, { status: 500, statusText: 'Server Error' });
    fixture.detectChanges();
    expect(text(element().querySelector('.cv-error'))).toBe('The details could not be loaded (boom).');
  });

  it('shows names and texts as they are, whatever they contain', () => {
    const odd: Change = { id: 7, timestamp: T0, kind: 'TEMPLATE', action: 'MODIFIED', user: '<img src=x onerror=alert(1)>', target: '<b>bold</b>', what: "Task '<script>alert(2)</script>'", details: '<i>x</i>' };
    open({ change: odd });
    answer(odd, [{ name: '<u>Name</u>', before: '<img src=x onerror=alert(3)>', after: '<script>alert(4)</script>' }]);
    expect(text(element().querySelector('.cv-title-text'))).toBe("Task '<script>alert(2)</script>'");
    expect(text(element().querySelector('td.cv-before'))).toBe('<img src=x onerror=alert(3)>');
    expect(text(element().querySelector('td.cv-after'))).toBe('<script>alert(4)</script>');
    for (const tag of ['img', 'script', 'b', 'i', 'u']) {
      expect(element().querySelector(tag)).toBeNull();
    }
  });

  it('closes with its buttons, and stops waiting when it is closed', () => {
    open({ change: modified });
    (element().querySelector('button.cv-close-button') as HTMLButtonElement).click();
    expect(ref.close).toHaveBeenCalledTimes(1);
    (element().querySelector('button.cv-close') as HTMLButtonElement).click();
    expect(ref.close).toHaveBeenCalledTimes(2);
    const waiting = request(12);
    fixture.destroy();
    expect(waiting.cancelled).toBeTrue();
  });
});
