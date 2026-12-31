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
  details?: string;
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

