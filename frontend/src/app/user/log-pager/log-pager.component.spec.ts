import { ComponentFixture, TestBed } from '@angular/core/testing';
import { NO_ERRORS_SCHEMA } from '@angular/core';
import { CommonModule } from '@angular/common';
import { LogPagerComponent } from './log-pager.component';

describe('LogPagerComponent', () => {
  let fixture: ComponentFixture<LogPagerComponent>;
  let component: LogPagerComponent;

  const element = () => fixture.nativeElement as HTMLElement;
  const button = (name: string) => element().querySelector('button.lp-' + name) as HTMLButtonElement | null;
  const text = (e: Element | null) => (e?.textContent ?? '').replace(/\s+/g, ' ').trim();

  function show(values: Partial<LogPagerComponent>) {
    Object.assign(component, values);
    fixture.detectChanges();
  }

  beforeEach(() => {
    TestBed.configureTestingModule({ declarations: [LogPagerComponent], imports: [CommonModule], schemas: [NO_ERRORS_SCHEMA] });
    fixture = TestBed.createComponent(LogPagerComponent);
    component = fixture.componentInstance;
  });

  it('is not there while everything fits on one page', () => {
    show({ newer: 0, shown: 40, matching: 40, latest: true });
    expect(element().querySelector('.log-pager')).toBeNull();
    show({ newer: 0, shown: 0, matching: 0, latest: true });
    expect(element().querySelector('.log-pager')).toBeNull();
  });

  it('on the first of several pages: which entries are on display, and the way to the earlier ones', () => {
    show({ newer: 0, shown: 500, matching: 100000, latest: true, noun: 'attempts' });
    expect(text(element().querySelector('.lp-range'))).toBe('Attempts 1 – 500 of 100,000');
    expect(button('older').disabled).toBeFalse();
    expect(button('newer').disabled).toBeTrue();
    expect(button('latest').disabled).toBeTrue();
    expect(element().querySelector('.lp-held')).toBeNull();
    expect(element().querySelector('nav').getAttribute('aria-label')).toBe('Pages of the attempts');
  });

  it('on a page of earlier entries: the way back, and a note that the page stays as it is', () => {
    show({ newer: 500, shown: 500, matching: 100000, latest: false, noun: 'attempts' });
    expect(text(element().querySelector('.lp-range'))).toBe('Attempts 501 – 1,000 of 100,000');
    expect(button('older').disabled).toBeFalse();
    expect(button('newer').disabled).toBeFalse();
    expect(button('latest').disabled).toBeFalse();
    expect(text(element().querySelector('.lp-held'))).toBe('push_pin earlier attempts');
  });

  it('on the last page there is nothing to go on to; it is still there, also with nothing on it', () => {
    show({ newer: 99500, shown: 500, matching: 100000, latest: false });
    expect(button('older').disabled).toBeTrue();
    expect(button('newer').disabled).toBeFalse();
    show({ newer: 40, shown: 0, matching: 40, latest: false });
    expect(element().querySelector('.log-pager')).not.toBeNull();
    expect(text(element().querySelector('.lp-range'))).toBe('Entries none of 40');
    expect(button('older').disabled).toBeTrue();
    expect(button('latest').disabled).toBeFalse();
  });

  it('says what was clicked', () => {
    show({ newer: 500, shown: 500, matching: 100000, latest: false });
    const clicked: string[] = [];
    component.older.subscribe(() => clicked.push('older'));
    component.back.subscribe(() => clicked.push('newer'));
    component.toLatest.subscribe(() => clicked.push('latest'));
    button('older').click();
    button('newer').click();
    button('latest').click();
    expect(clicked).toEqual(['older', 'newer', 'latest']);
  });
});
