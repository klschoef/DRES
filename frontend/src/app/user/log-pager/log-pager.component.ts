import { Component, EventEmitter, Input, Output } from '@angular/core';
import { describeRange, hasOlder } from './log-pages';

/**
 * The buttons that lead through the pages of a log: to the entries before those on display, back again, and to the
 * most recent ones; between them, which entries are on display. It is shown as soon as there is more than one page.
 */
@Component({
  selector: 'app-log-pager',
  templateUrl: './log-pager.component.html',
  styleUrls: ['./log-pager.component.scss'],
  standalone: false,
})
export class LogPagerComponent {
  /** The number of matching entries that are more recent than those on display. */
  @Input() newer = 0;
  /** The number of entries on display. */
  @Input() shown = 0;
  /** The number of entries that match what was asked for. */
  @Input() matching = 0;
  /** True, if the most recent entries are on display. */
  @Input() latest = true;
  /** What the entries are called, e.g., "attempts". */
  @Input() noun = 'entries';

  @Output() older = new EventEmitter<void>();
  @Output() back = new EventEmitter<void>();
  @Output() toLatest = new EventEmitter<void>();

  /** True, if there is more than one page, or another page than the first one is on display. */
  get visible(): boolean {
    return !this.latest || this.more;
  }

  /** True, if there are entries before those on display. */
  get more(): boolean {
    return hasOlder(this.newer, this.shown, this.matching);
  }

  get range(): string {
    return describeRange(this.newer, this.shown, this.matching);
  }
}
