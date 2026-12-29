import { AfterViewInit, Component, ElementRef, Input, OnDestroy, OnInit, ViewChild } from '@angular/core';
import { Observable, Subscription } from 'rxjs';
import { filter, map, shareReplay } from 'rxjs/operators';
import { AppConfig } from '../../app.config';
import { ApiContentElement } from '../../../../openapi';
import { FitTextView } from '../ranked/ranked-views';
import { TaskTextSize } from './task-text-size';

@Component({
    selector: 'app-text-object-preview',
    template: `
    <div class="tq-size" *ngIf="hasText" role="group" aria-label="Size of the text of the task">
      <button
        type="button"
        class="tq-size-button tq-smaller"
        (click)="size.smaller()"
        [disabled]="!size.canShrink"
        aria-label="Smaller text"
        [title]="'Smaller text (now ' + size.percent + ' %)'"
      >
        <span aria-hidden="true">A−</span>
      </button>
      <button
        type="button"
        class="tq-size-button tq-larger"
        (click)="size.larger()"
        [disabled]="!size.canGrow"
        aria-label="Larger text"
        [title]="'Larger text (now ' + size.percent + ' %)'"
      >
        <span aria-hidden="true">A+</span>
      </button>
    </div>
    <ng-container *ngIf="!fit">
      <div class="text-container" *ngIf="currentText | async">
        <p class="text" [style.font-size]="fontSize * (size.factor | async) + 'em'" [style.text-align]="'center'" [style.line-height]="'1.5em'">
          {{ currentText | async }}
        </p>
      </div>
    </ng-container>
    <div *ngIf="fit" #fitHost class="rk-fit-area"></div>
  `,
    styles: [
      `
      /* In the top left corner of the box of the task (the top right one belongs to the buttons of the full-screen mode). */
      .tq-size {
        position: absolute;
        top: 6px;
        left: 8px;
        z-index: 5;
        display: flex;
        column-gap: 4px;
        opacity: 0.45;
        transition: opacity 0.15s ease;
      }

      .tq-size:hover,
      .tq-size:focus-within {
        opacity: 1;
      }

      .tq-size-button {
        min-width: 34px;
        height: 28px;
        padding: 0 6px;
        border: 1px solid rgba(255, 255, 255, 0.45);
        border-radius: 6px;
        background: rgba(40, 40, 46, 0.85);
        color: #ffffff;
        font: inherit;
        font-size: 14px;
        font-weight: 600;
        line-height: 1;
        cursor: pointer;
        -webkit-user-select: none;
        user-select: none;
      }

      .tq-larger {
        font-size: 17px;
      }

      .tq-size-button:hover:not(:disabled) {
        background: rgba(90, 90, 100, 0.95);
      }

      .tq-size-button:focus-visible {
        outline: 2px solid #ffffff;
        outline-offset: 1px;
      }

      .tq-size-button:disabled {
        opacity: 0.4;
        cursor: default;
      }
      `,
    ],
    standalone: false
})
export class TextObjectPreviewComponent implements OnInit, AfterViewInit, OnDestroy {
  /** Observable of current {@link QueryContentElement} that should be displayed. */
  @Input() queryContent: Observable<ApiContentElement>;

  /**
   * True to display the text in a box of a fixed height, as large as it fits; a text that is too long for the box
   * scrolls slowly (see FitTextView). False (the default) to display the text with a fixed font size.
   */
  @Input() fit = false;

  @ViewChild('fitHost') fitHost: ElementRef<HTMLElement>;

  /** Current text to display. */
  currentText: Observable<string>;

  /** True while there is a text on display: only then are there buttons for its size. */
  hasText = false;

  /** Font size in em, before the reader makes it larger or smaller (see {@link TaskTextSize}). */
  fontSize = 2.5;

  private fitView: FitTextView | null = null;
  private fitSubscription: Subscription | null = null;
  private sizeSubscription: Subscription | null = null;
  private textSubscription: Subscription | null = null;

  constructor(public config: AppConfig, public size: TaskTextSize) {}

  ngOnInit(): void {
    this.currentText = this.queryContent.pipe(
      filter((q) => q.contentType === 'TEXT'),
      map((q) => q.content),
      /* One subscription to the content, however many parts of this component display it. */
      shareReplay({ bufferSize: 1, refCount: true })
    );
    this.textSubscription = this.currentText.subscribe((content) => (this.hasText = (content ?? '').trim().length > 0));
  }

  ngAfterViewInit(): void {
    if (!this.fit || this.fitHost == null) {
      return;
    }
    /* The box only takes up space while there is a text to display. */
    const host = this.fitHost.nativeElement;
    host.style.display = 'none';
    this.fitView = new FitTextView(host);
    this.sizeSubscription = this.size.factor.subscribe((factor) => this.fitView?.setScale(factor));
    this.fitSubscription = this.currentText.subscribe((content) => {
      const text = content != null ? content : '';
      host.style.display = text.trim().length > 0 ? '' : 'none';
      this.fitView?.update(text);
    });
  }

  ngOnDestroy(): void {
    this.textSubscription?.unsubscribe();
    this.textSubscription = null;
    this.sizeSubscription?.unsubscribe();
    this.sizeSubscription = null;
    this.fitSubscription?.unsubscribe();
    this.fitSubscription = null;
    this.fitView?.destroy();
    this.fitView = null;
  }
}
