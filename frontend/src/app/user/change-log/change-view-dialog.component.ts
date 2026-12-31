import { Component, Inject, OnDestroy, OnInit } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { MAT_DIALOG_DATA, MatDialogRef } from '@angular/material/dialog';
import { Subscription } from 'rxjs';
import { AppConfig } from '../../app.config';
import { actionLabel, captionOf, Change, ChangeDetails, ChangeField, ChangeLayout, isAutomatic, isFact, kindLabel, layoutOf, userOf, valueOf } from './change-log';

/** What the dialog is opened with: the entry of the change log whose details are to be shown. */
export interface ChangeViewDialogData {
  change: Change;
  /** The address of the builder of the template the change was made to, if it still has one. */
  link?: string[] | null;
}

/**
 * Shows an entry of the change log in detail, for an administrator: who has changed what and when, and line by line
 * what was changed, with what it was before and what it is after. The entry itself is shown at once (the page has it);
 * its details are fetched from the server.
 */
@Component({
  selector: 'app-change-view-dialog',
  templateUrl: './change-view-dialog.component.html',
  styleUrls: ['./change-view-dialog.component.scss'],
  standalone: false,
})
export class ChangeViewDialogComponent implements OnInit, OnDestroy {
  change: Change;
  /** The details; null as long as they are on their way (or could not be loaded). */
  fields: ChangeField[] | null = null;
  /** What went wrong when the details were fetched, if anything. */
  failure: string | null = null;
  layout: ChangeLayout = 'list';
  caption: string | null = null;

  private request: Subscription | null = null;

  constructor(
    private http: HttpClient,
    private config: AppConfig,
    private ref: MatDialogRef<ChangeViewDialogComponent>,
    @Inject(MAT_DIALOG_DATA) public data: ChangeViewDialogData
  ) {
    this.change = data.change;
  }

  ngOnInit(): void {
    this.request = this.http.get<ChangeDetails>(this.config.resolveApiUrl(`/change/log/${encodeURIComponent(String(this.change.id))}`), { withCredentials: true }).subscribe({
      next: (details) => {
        /* The entry as the server has it (the page may have an older answer); the server leaves out what is empty. */
        this.change = { ...this.change, ...(details?.change ?? {}) };
        this.fields = (details?.fields ?? []).filter((f) => !!f && typeof f.name === 'string');
        this.layout = layoutOf(this.change, this.fields);
        this.caption = captionOf(this.change, this.fields);
      },
      error: (err) => {
        this.failure =
          err?.status === 404
            ? 'The server does not keep this entry anymore, so its details are gone.'
            : err?.status === 401 || err?.status === 403
            ? 'Only administrators can see the details of a change.'
            : `The details could not be loaded (${err?.error?.description ?? err?.status ?? 'no answer'}).`;
      },
    });
  }

  ngOnDestroy(): void {
    this.request?.unsubscribe();
    this.request = null;
  }

  action = actionLabel;
  kindOf = kindLabel;
  user = userOf;
  automatic = isAutomatic;
  fact = isFact;
  value = valueOf;

  trackField(index: number, field: ChangeField): string {
    return `${index}:${field.name}`;
  }

  close(): void {
    this.ref.close();
  }
}
