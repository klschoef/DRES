import { ComponentFixture, TestBed } from '@angular/core/testing';
import { CommonModule } from '@angular/common';
import { Observable, Subject } from 'rxjs';
import { ApiContentElement } from '../../../../openapi';
import { AppConfig } from '../../app.config';
import { TaskTextSize } from './task-text-size';
import { TextObjectPreviewComponent } from './text-object-preview.component';

describe('TextObjectPreviewComponent', () => {
  let fixture: ComponentFixture<TextObjectPreviewComponent>;
  let content: Subject<ApiContentElement>;
  let subscriptions: number;

  const element = () => fixture.nativeElement as HTMLElement;
  const buttons = () => Array.from(element().querySelectorAll('.tq-size-button')) as HTMLButtonElement[];
  const text = (value: string): ApiContentElement => ({ contentType: 'TEXT', content: value, offset: 0 } as ApiContentElement);

  function create(fit: boolean): void {
    fixture = TestBed.createComponent(TextObjectPreviewComponent);
    content = new Subject<ApiContentElement>();
    subscriptions = 0;
    const counted = new Observable<ApiContentElement>((subscriber) => {
      subscriptions++;
      return content.subscribe(subscriber);
    });
    fixture.componentInstance.queryContent = counted;
    fixture.componentInstance.fit = fit;
    if (fit) {
      element().style.cssText = 'display: block; width: 600px;';
    }
    document.body.appendChild(element());
    fixture.detectChanges();
    if (fit) {
      (element().querySelector('.rk-fit-area') as HTMLElement).style.height = '240px';
    }
  }

  function show(value: ApiContentElement): void {
    content.next(value);
    fixture.detectChanges();
  }

  beforeEach(() => {
    window.localStorage.removeItem(TaskTextSize.KEY);
    TestBed.configureTestingModule({
      imports: [CommonModule],
      declarations: [TextObjectPreviewComponent],
      providers: [{ provide: AppConfig, useValue: {} }],
    });
  });

  afterEach(() => {
    fixture?.destroy();
    window.localStorage.removeItem(TaskTextSize.KEY);
  });

  it('has no buttons while there is no text', () => {
    create(false);
    expect(buttons().length).toBe(0);
    show({ contentType: 'VIDEO', content: 'abc', offset: 0 } as ApiContentElement);
    expect(buttons().length).toBe(0);
  });

  it('has a button for a smaller and one for a larger text while there is a text', () => {
    create(false);
    show(text('Find shots of a dog.'));
    expect(buttons().map((b) => [b.textContent.trim(), b.getAttribute('aria-label'), b.disabled])).toEqual([
      ['A−', 'Smaller text', false],
      ['A+', 'Larger text', false],
    ]);
    expect(element().querySelector('p.text').textContent.trim()).toBe('Find shots of a dog.');
    show(text('   '));
    expect(buttons().length).toBe(0);
  });

  it('makes the text of a fixed size larger and smaller', () => {
    create(false);
    show(text('Find shots of a dog.'));
    const size = () => parseFloat((element().querySelector('p.text') as HTMLElement).style.fontSize);
    expect(size()).toBe(2.5);
    buttons()[1].click();
    fixture.detectChanges();
    expect(size()).toBeCloseTo(2.875, 5);
    buttons()[0].click();
    buttons()[0].click();
    fixture.detectChanges();
    expect(size()).toBeCloseTo(2.5 / 1.15, 5);
    expect(buttons()[0].title).toBe('Smaller text (now 87 %)');
  });

  it('makes the text that is fitted to its box larger and smaller', () => {
    create(true);
    show(text('Find shots of a dog.'));
    const size = () => parseFloat((element().querySelector('.rk-fit-text') as HTMLElement).style.fontSize);
    expect(size()).toBe(40);
    buttons()[1].click();
    fixture.detectChanges();
    expect(size()).toBeCloseTo(46, 5);
    buttons()[0].click();
    buttons()[0].click();
    fixture.detectChanges();
    expect(size()).toBeCloseTo(40 / 1.15, 3);
  });

  it('displays the next text with the chosen size, and so does another text of the viewer', () => {
    create(true);
    show(text('Find shots of a dog.'));
    buttons()[1].click();
    buttons()[1].click();
    show(text('Find shots of a cat.'));
    expect(parseFloat((element().querySelector('.rk-fit-text') as HTMLElement).style.fontSize)).toBeCloseTo(40 * 1.15 * 1.15, 3);

    const other = TestBed.createComponent(TextObjectPreviewComponent);
    const otherContent = new Subject<ApiContentElement>();
    other.componentInstance.queryContent = otherContent;
    other.detectChanges();
    otherContent.next(text('The solution.'));
    other.detectChanges();
    expect(parseFloat((other.nativeElement.querySelector('p.text') as HTMLElement).style.fontSize)).toBeCloseTo(2.5 * 1.15 * 1.15, 5);
    other.destroy();
  });

  it('disables the button at the largest and at the smallest size', () => {
    create(false);
    show(text('Find shots of a dog.'));
    for (let i = 0; i < 30; i++) {
      buttons()[1].click();
    }
    fixture.detectChanges();
    expect(buttons().map((b) => b.disabled)).toEqual([false, true]);
    for (let i = 0; i < 30; i++) {
      buttons()[0].click();
    }
    fixture.detectChanges();
    expect(buttons().map((b) => b.disabled)).toEqual([true, false]);
  });

  it('subscribes to the content of the task once, however often it displays it', () => {
    create(false);
    show(text('Find shots of a dog.'));
    expect(subscriptions).toBe(1);
    fixture.destroy();
    fixture = null;
    create(true);
    show(text('Find shots of a dog.'));
    expect(subscriptions).toBe(1);
  });

  it('lets go of the content when it is destroyed', () => {
    create(true);
    show(text('Find shots of a dog.'));
    expect(content.observed).toBeTrue();
    fixture.destroy();
    fixture = null;
    expect(content.observed).toBeFalse();
  });
});
