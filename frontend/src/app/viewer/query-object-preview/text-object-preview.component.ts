import { AfterViewInit, Component, ElementRef, Input, OnDestroy, OnInit, ViewChild } from '@angular/core';
import { Observable, Subscription } from 'rxjs';
import { filter, map } from 'rxjs/operators';
import { AppConfig } from '../../app.config';
import { ApiContentElement } from '../../../../openapi';
import { FitTextView } from '../ranked/ranked-views';

@Component({
    selector: 'app-text-object-preview',
    template: `
    <ng-container *ngIf="!fit">
      <div class="text-container" *ngIf="currentText | async">
        <p class="text" [style.font-size]="fontSize + 'em'" [style.text-align]="'center'" [style.line-height]="'1.5em'">
          {{ currentText | async }}
        </p>
      </div>
    </ng-container>
    <div *ngIf="fit" #fitHost class="rk-fit-area"></div>
  `,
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

  /** Font size in em. TODO: Make configurable. */
  fontSize = 2.5;

  private fitView: FitTextView | null = null;
  private fitSubscription: Subscription | null = null;

  constructor(public config: AppConfig) {}

  ngOnInit(): void {
    this.currentText = this.queryContent.pipe(
      filter((q) => q.contentType === 'TEXT'),
      map((q) => q.content)
    );
  }

  ngAfterViewInit(): void {
    if (!this.fit || this.fitHost == null) {
      return;
    }
    /* The box only takes up space while there is a text to display. */
    const host = this.fitHost.nativeElement;
    host.style.display = 'none';
    this.fitView = new FitTextView(host);
    this.fitSubscription = this.currentText.subscribe((content) => {
      const text = content != null ? content : '';
      host.style.display = text.trim().length > 0 ? '' : 'none';
      this.fitView?.update(text);
    });
  }

  ngOnDestroy(): void {
    this.fitSubscription?.unsubscribe();
    this.fitSubscription = null;
    this.fitView?.destroy();
    this.fitView = null;
  }
}
