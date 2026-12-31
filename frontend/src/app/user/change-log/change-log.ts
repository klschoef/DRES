/** What a change was made to: an evaluation template, or an evaluation (a run). */
export type ChangeKind = 'TEMPLATE' | 'EVALUATION';

/** What was done, in one word (as the server reports it). */
export type ChangeAction = 'CREATED' | 'ADDED' | 'MODIFIED' | 'DELETED' | 'STARTED' | 'STOPPED' | 'SWITCHED';

/** An entry of the change log. The server leaves out what there is nothing to say about. */
export interface Change {
  id: number;
  timestamp: number;
  kind: ChangeKind;
  action: ChangeAction;
  /** Who made the change; missing for what the server did by itself (a task whose time was over). */
  user?: string;
  targetId?: string;
  /** The name of the template or evaluation. */
  target?: string;
  /** What the change was made to, e.g., "Task 'kis-v-3'". */
  what: string;
  /** What of it is different, in a line. Targets and hints of tasks are only named here. */
  details?: string;
  /** True, if the server has kept what was changed in detail (see ChangeDetails). */
  detailed?: boolean;
}

/**
 * One line of the details of a change: something that was changed, with what it was before and what it is after (one of
 * them is missing for what was added or deleted), or something there is to know about the change (value).
 */
export interface ChangeField {
  name: string;
  before?: string;
  after?: string;
  value?: string;
}

/** A change with its details, as the server returns it for one entry. */
export interface ChangeDetails {
  change: Change;
  fields: ChangeField[];
}

/** How the details of a change are laid out: side by side as before and after, or as a plain list. */
export type ChangeLayout = 'compare' | 'list';

/** True for a line that says something about the change, rather than what was changed. */
export function isFact(field: ChangeField): boolean {
  return field.before == null && field.after == null;
}

/**
 * The layout that fits the details of a change. What was modified is compared: before on one side, after on the other.
 * So is anything else that has both for some line (the task an evaluation was switched from and to). What was added,
 * created, deleted, started or stopped is a list: there is only one side to it.
 */
export function layoutOf(change: Change | null | undefined, fields: ChangeField[]): ChangeLayout {
  const changed = fields.filter((f) => !isFact(f));
  if (changed.some((f) => f.before != null && f.after != null)) {
    return 'compare';
  }
  if (changed.length > 0 && (change?.action === 'MODIFIED' || (changed.some((f) => f.before != null) && changed.some((f) => f.after != null)))) {
    return 'compare';
  }
  return 'list';
}

/** What a line of a list says: the fact, or what was added, or what was deleted. */
export function valueOf(field: ChangeField): string {
  return field.value ?? field.after ?? field.before ?? '';
}

/** What stands above the list of the details, by what was done. */
export function captionOf(change: Change | null | undefined, fields: ChangeField[]): string | null {
  if (fields.length === 0 || fields.every((f) => isFact(f))) {
    return null;
  }
  switch (change?.action) {
    case 'ADDED':
      return 'What was added:';
    case 'CREATED':
      return 'What was created:';
    case 'DELETED':
      return 'What was deleted:';
    default:
      return null;
  }
}

/** The change log as the server returns it. */
export interface ChangeLog {
  changes: Change[];
  matching: number;
  total: number;
  now: number;
}

export const KIND_LABELS: Record<string, string> = {
  TEMPLATE: 'Template',
  EVALUATION: 'Evaluation',
};

/** What was done, as the page says it: "admin added Task 'kis-v-3'". */
export const ACTION_LABELS: Record<string, string> = {
  CREATED: 'created',
  ADDED: 'added',
  MODIFIED: 'modified',
  DELETED: 'deleted',
  STARTED: 'started',
  STOPPED: 'stopped',
  SWITCHED: 'switched to',
};

export function actionLabel(change: Change): string {
  return ACTION_LABELS[change.action] ?? String(change.action ?? '').toLowerCase();
}

export function kindLabel(change: Change): string {
  return KIND_LABELS[change.kind] ?? String(change.kind ?? '');
}

/** Who made a change: the user, or the server itself. */
export function userOf(change: Change): string {
  return change.user && change.user.trim().length > 0 ? change.user : 'server';
}

/** True, if the server made the change by itself (a task whose time was over). */
export function isAutomatic(change: Change): boolean {
  return !(change.user && change.user.trim().length > 0);
}

/**
 * A change in one sentence, as it would be said: "admin added Task 'kis-v-3' (group 'KIS-V', 300 s)". The subject of a
 * change is written in lower case there, except for what is a name.
 */
export function sentence(change: Change): string {
  const what = change.what ?? '';
  /* "Task 'x'" → "task 'x'"; the name in quotes stays as it is. */
  const subject = what.length > 0 ? what.charAt(0).toLowerCase() + what.slice(1) : 'something';
  const details = change.details ? ` (${change.details})` : '';
  return `${userOf(change)} ${actionLabel(change)} ${subject}${details}`;
}

