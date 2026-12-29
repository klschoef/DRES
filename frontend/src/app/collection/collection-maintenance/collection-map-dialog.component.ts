import { AfterViewInit, Component, ElementRef, Inject, NgZone, OnDestroy, ViewChild } from '@angular/core';
import { MAT_DIALOG_DATA, MatDialog, MatDialogRef } from '@angular/material/dialog';
import { Observable, of, Subject, Subscription, timer } from 'rxjs';
import { catchError, filter, switchMap, takeUntil } from 'rxjs/operators';
import { ApiMediaMapStatus, CollectionService } from '../../../../openapi';
import { AppConfig } from '../../app.config';
import {
  ConfirmationDialogComponent,
  ConfirmationDialogComponentData,
} from '../../shared/confirmation-dialog/confirmation-dialog.component';
import { VideoMapArrangement } from '../../viewer/map/video-map-geometry';
import { videoMapSources } from '../../viewer/map/video-map-sources';
import { VideoMapView } from '../../viewer/map/video-map-view';

export interface CollectionMapDialogData {
  collectionId: string;
  collectionName: string;
}

/** How often the state of the map is asked for, in milliseconds. */
const POLL_INTERVAL = 1500;

/**
 * Dialog for the video map of a media collection: a grid with one thumbnail per video, which the viewer can show
 * with the submissions on it. The dialog starts, follows and cancels the generation of the map, which runs on the
 * server (also when the dialog is closed), and shows the map that exists, in either of its two arrangements: in the
 * order of the names of the videos, or arranged by the colours of their thumbnails.
 */
@Component({
  selector: 'app-collection-map-dialog',
  templateUrl: './collection-map-dialog.component.html',
  styleUrls: ['./collection-maintenance.scss', './collection-map-dialog.component.scss'],
  standalone: false,
})
export class CollectionMapDialogComponent implements AfterViewInit, OnDestroy {
  /** The map and its generation, as the server reports them; null until the first answer. */
  status: ApiMediaMapStatus = null;

  /** What went wrong with the last request, if anything. */
  error: string = null;

  /** True while a request to start, cancel or delete is on its way. */
  working = false;

  @ViewChild('map') mapHost: ElementRef<HTMLElement>;

  private view: VideoMapView | null = null;
  private polling: Subscription | null = null;
  private readonly destroyed = new Subject<void>();

  /** The arrangement of the map the user wants to see. */
  arrangement: VideoMapArrangement = 'NAME';

  /** The version of the map whose names have been loaded or are being loaded. */
  private namesOf: string | null = null;

  /** The names of the videos of that version in the order of their names, and where they are in the arrangement by colour. */
  private index: { version: string; names: string[]; colorOrder: number[] | null } | null = null;

  /** The map that is shown (version and arrangement), to tell when its names have to be set again. */
  private shown: string | null = null;

  /** The progress when this dialog first saw the current phase of the generation, to estimate the time that is left. */
  private since: { phase: string; started: number; time: number; done: number } | null = null;

  constructor(
    private collectionService: CollectionService,
    private config: AppConfig,
    private dialog: MatDialog,
    private zone: NgZone,
    public dialogRef: MatDialogRef<CollectionMapDialogComponent>,
    @Inject(MAT_DIALOG_DATA) public data: CollectionMapDialogData
  ) {}

  ngAfterViewInit(): void {
    this.zone.runOutsideAngular(() => {
      this.view = new VideoMapView(this.mapHost.nativeElement, videoMapSources(this.config), { tilted: false, interactive: true });
    });
    this.polling = timer(0, POLL_INTERVAL)
      .pipe(
        switchMap(() =>
          this.collectionService.getApiV2CollectionByCollectionIdMapStatus(this.data.collectionId).pipe(
            catchError((e) => {
              this.error = e?.error?.description ?? e?.message ?? 'The state of the map could not be loaded.';
              return of(null as ApiMediaMapStatus);
            })
          )
        ),
        filter((status) => status != null),
        takeUntil(this.destroyed)
      )
      .subscribe((status) => this.update(status));
  }

  ngOnDestroy(): void {
    this.destroyed.next();
    this.destroyed.complete();
    this.polling?.unsubscribe();
    this.view?.destroy();
    this.view = null;
  }

  /** True while the map of this collection is being generated. */
  get running(): boolean {
    return this.status?.job?.state === 'RUNNING';
  }

  /** The progress of the current phase in per cent. */
  get progress(): number {
    const job = this.status?.job;
    return job?.total ? (100 * job.done) / job.total : 0;
  }

  /** What the generation is doing. */
  get phase(): string {
    switch (this.status?.job?.phase) {
      case 'TILES':
        return 'Putting the map together, in both arrangements…';
      case 'COLORS':
        return 'Arranging the videos by colour…';
      default:
        return 'Reading a frame from every video…';
    }
  }

  /** The arrangement that is shown: the one the user wants, if the map exists in it. */
  get shownArrangement(): VideoMapArrangement {
    return this.arrangement === 'COLOR' && this.status?.map?.color ? 'COLOR' : 'NAME';
  }

  setArrangement(arrangement: VideoMapArrangement) {
    this.arrangement = arrangement === 'COLOR' ? 'COLOR' : 'NAME';
    this.showMap();
  }

  /** True, if the collection has other videos than when the map was generated (by their number). */
  get outdated(): boolean {
    return this.status?.map != null && this.status.items !== this.status.map.items;
  }

  /** An estimate of the time the current phase still takes, from the progress this dialog has seen. */
  get remaining(): string {
    const job = this.status?.job;
    if (job == null || this.since == null || !job.total) {
      return '';
    }
    const elapsed = (Date.now() - this.since.time) / 1000;
    const done = job.done - this.since.done;
    if (elapsed < 4 || done < 10) {
      return '';
    }
    const seconds = ((job.total - job.done) * elapsed) / done;
    if (seconds < 50) {
      return 'less than a minute left';
    }
    const minutes = Math.round(seconds / 60);
    return minutes < 90 ? `about ${minutes} min left` : `about ${(seconds / 3600).toFixed(1)} h left`;
  }

  /** How long the last generation took. */
  get duration(): string {
    const job = this.status?.job;
    if (job?.finished == null) {
      return '';
    }
    const seconds = Math.max(0, Math.round((job.finished - job.started) / 1000));
    return seconds < 90 ? `${seconds} s` : `${Math.round(seconds / 60)} min`;
  }

  /**
   * Starts the generation of the map.
   *
   * @param fresh True to make all thumbnails anew; false to keep the existing ones and add what is missing.
   */
  generate(fresh: boolean) {
    this.send(this.collectionService.postApiV2CollectionByCollectionIdMapGenerate(this.data.collectionId, { fresh }));
  }

  cancel() {
    this.send(this.collectionService.postApiV2CollectionByCollectionIdMapCancel(this.data.collectionId));
  }

  delete() {
    this.dialog
      .open(ConfirmationDialogComponent, {
        data: {
          text: `Delete the video map of "${this.data.collectionName}" and its thumbnails? The videos are not touched. The map can be generated again.`,
          color: 'warn',
        } as ConfirmationDialogComponentData,
      })
      .afterClosed()
      .pipe(filter((confirmed) => !!confirmed))
      .subscribe(() => {
        this.working = true;
        this.error = null;
        this.collectionService.deleteApiV2CollectionByCollectionIdMap(this.data.collectionId).subscribe({
          next: () => this.reload(),
          error: (e) => {
            this.working = false;
            this.error = e?.error?.description ?? e.message;
          },
        });
      });
  }

  close() {
    this.dialogRef.close();
  }

  private send(request: Observable<ApiMediaMapStatus>) {
    this.working = true;
    this.error = null;
    request.subscribe({
      next: (status) => {
        this.working = false;
        this.update(status);
      },
      error: (e) => {
        this.working = false;
        this.error = e?.error?.description ?? e.message;
      },
    });
  }

  /** Asks for the state at once, e.g. after the map has been deleted. */
  private reload() {
    this.collectionService.getApiV2CollectionByCollectionIdMapStatus(this.data.collectionId).subscribe({
      next: (status) => {
        this.working = false;
        this.update(status);
      },
      error: (e) => {
        this.working = false;
        this.error = e?.error?.description ?? e.message;
      },
    });
  }

  private update(status: ApiMediaMapStatus) {
    this.status = status;
    const job = status.job;
    if (job?.state === 'RUNNING') {
      if (this.since == null || this.since.phase !== job.phase || this.since.started !== job.started) {
        this.since = { phase: job.phase, started: job.started, time: Date.now(), done: job.done };
      }
    } else {
      this.since = null;
    }

    /* The map itself, and the names of its videos for the pointer. */
    const map = status.map ?? null;
    this.showMap();
    if (map == null) {
      this.namesOf = null;
      this.index = null;
    } else if (this.namesOf !== map.version) {
      this.namesOf = map.version;
      this.collectionService
        .getApiV2CollectionByCollectionIdMapIndex(this.data.collectionId)
        .pipe(takeUntil(this.destroyed))
        .subscribe({
          next: (index) => {
            if (index.version === this.namesOf) {
              this.index = { version: index.version, names: index.names, colorOrder: index.colorOrder ?? null };
              this.showNames();
            }
          },
          error: () => (this.namesOf = null) /* Tried again with the next state. */,
        });
    }
  }

  /** Shows the map in the arrangement that is wanted, if the map exists in it. */
  private showMap() {
    const map = this.status?.map ?? null;
    const arrangement = this.shownArrangement;
    const shown = map != null ? `${map.version}|${arrangement}` : null;
    this.zone.runOutsideAngular(() => this.view?.setMap(map != null ? { ...map, arrangement } : null));
    if (shown !== this.shown) {
      this.shown = shown;
      this.showNames(); /* A map that is new to the view has no names yet. */
    }
  }

  /** Tells the view the names of the videos in the order of the cells of the arrangement that is shown. */
  private showNames() {
    const map = this.status?.map ?? null;
    const index = this.index;
    if (this.view == null || map == null || index == null || index.version !== map.version) {
      return;
    }
    const byColor = this.shownArrangement === 'COLOR' && index.colorOrder != null && index.colorOrder.length === index.names.length;
    this.view.setNames(byColor ? index.colorOrder.map((item) => index.names[item]) : index.names);
  }
}
