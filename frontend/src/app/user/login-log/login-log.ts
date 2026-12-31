/**
 * How an attempt to log in has ended (as the server reports it). Three of them are no attempts: a lock that was lifted,
 * and a login that was ended from outside, by an administrator (LOGGED_OFF) or by a later login of the same user
 * (REPLACED).
 */
export type LoginOutcome = 'SUCCESS' | 'WRONG_PASSWORD' | 'UNKNOWN_USER' | 'LOCKED' | 'UNLOCKED' | 'LOGGED_OFF' | 'REPLACED';

/** An attempt to log in. The server leaves out what has its usual value: no role, one attempt, not logged in anymore. */
export interface LoginAttempt {
  /** The number of the entry; entries from before there were numbers have none. */
  id?: number;
  timestamp: number;
  username: string;
  address: string;
  outcome: LoginOutcome;
  role?: string;
  client?: string;
  repeats?: number;
  last?: number;
  by?: string;
  /** Why a login was ended (REPLACED). */
  note?: string;
  /** True for a login that has not ended: its client is logged in and can be logged off. */
  active?: boolean;
  /** True for the login of whoever looks at the log. */
  own?: boolean;
}

/** A user name for which logins from an address are refused at the moment. */
export interface LoginLock {
  username: string;
  address: string;
  failures: number;
  since: number;
  until: number;
}

/** The login log as the server hands it out. */
export interface LoginLog {
  attempts: LoginAttempt[];
  locks: LoginLock[];
  total: number;
  maxAttempts: number;
  lockSeconds: number;
  now: number;
  /** The number of clients that are logged in (left out if none). */
  sessions?: number;
}

/** What the page says for each outcome. */
export const OUTCOME_LABELS: { [outcome: string]: string } = {
  SUCCESS: 'Logged in',
  WRONG_PASSWORD: 'Wrong password',
  UNKNOWN_USER: 'Unknown user',
  LOCKED: 'Refused (locked)',
  UNLOCKED: 'Lock lifted',
  LOGGED_OFF: 'Logged off',
  REPLACED: 'Ended by a new login',
};

/** True for the outcomes of an attempt that did not get in. */
export function isFailure(outcome: LoginOutcome): boolean {
  return outcome === 'WRONG_PASSWORD' || outcome === 'UNKNOWN_USER' || outcome === 'LOCKED';
}

/**
 * The attempts the page shows: those that contain the text of the filter (in the user name, the address, the role,
 * the outcome or the client) and, if asked for, only what did not get in.
 */
export function filterAttempts(attempts: LoginAttempt[], filter: string, failedOnly: boolean): LoginAttempt[] {
  const needle = (filter ?? '').trim().toLowerCase();
  return (attempts ?? []).filter((a) => {
    if (failedOnly && !isFailure(a.outcome)) {
      return false;
    }
    if (needle.length === 0) {
      return true;
    }
    return [a.username, a.address, a.role, OUTCOME_LABELS[a.outcome] ?? a.outcome, a.client, a.by, a.note].some((text) => (text ?? '').toLowerCase().includes(needle));
  });
}

/**
 * What the page asks before a client is logged off: whose login it is, from where, and what follows. The table moves
 * while new entries arrive, so the question names the row that was clicked.
 */
export function logoffQuestion(attempt: LoginAttempt): string {
  const client = describeClient(attempt.client);
  return (
    `Log off ${attempt.username} (from ${attempt.address}${client ? ', ' + client : ''})? ` +
    `This client then has to log in again. Until it does, what it sends is refused, submissions included.`
  );
}

/** A time span as m:ss (or h:mm:ss); nothing left is 0:00. */
export function formatSpan(milliseconds: number): string {
  const seconds = Math.max(0, Math.ceil((milliseconds ?? 0) / 1000));
  const h = Math.floor(seconds / 3600);
  const m = Math.floor((seconds % 3600) / 60);
  const s = seconds % 60;
  const two = (n: number) => (n < 10 ? '0' + n : '' + n);
  return h > 0 ? `${h}:${two(m)}:${two(s)}` : `${m}:${two(s)}`;
}

/** A time span in words: "5 minutes", "90 seconds", "1 hour 30 minutes". */
export function describeSpan(seconds: number): string {
  const total = Math.max(0, Math.round(seconds ?? 0));
  const plural = (n: number, unit: string) => `${n} ${unit}${n === 1 ? '' : 's'}`;
  if (total < 120 && total % 60 !== 0) {
    return plural(total, 'second');
  }
  const h = Math.floor(total / 3600);
  const m = Math.floor((total % 3600) / 60);
  const s = total % 60;
  const parts = [];
  if (h > 0) parts.push(plural(h, 'hour'));
  if (m > 0) parts.push(plural(m, 'minute'));
  if (s > 0) parts.push(plural(s, 'second'));
  return parts.length > 0 ? parts.join(' ') : plural(0, 'second');
}

/**
 * What a client says it is, in a few words: the browser and the system for a browser, the name of the program for
 * anything else (the whole text is available as a tooltip).
 */
export function describeClient(client: string | null | undefined): string {
  const text = (client ?? '').trim();
  if (text.length === 0) {
    return '';
  }
  if (!/^Mozilla\//.test(text)) {
    return text.split(/\s+/)[0].slice(0, 40);
  }
  const browser =
    /Edg\//.test(text) ? 'Edge' : /OPR\//.test(text) ? 'Opera' : /Firefox\//.test(text) ? 'Firefox' : /Chrome\//.test(text) ? 'Chrome' : /Safari\//.test(text) ? 'Safari' : 'Browser';
  const system =
    /Windows/.test(text) ? 'Windows' : /Android/.test(text) ? 'Android' : /iPhone|iPad/.test(text) ? 'iOS' : /Mac OS X/.test(text) ? 'macOS' : /Linux/.test(text) ? 'Linux' : '';
  return system ? `${browser} on ${system}` : browser;
}
