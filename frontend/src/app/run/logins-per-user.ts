/** How many logins a user of an evaluation can have at the same time, as the server states it; 0 stands for any number. */
export const UNLIMITED_LOGINS = 0;

export interface LoginsPerUserOption {
  value: number;
  label: string;
}

/** The numbers that can be chosen. */
export const LOGINS_PER_USER_OPTIONS: LoginsPerUserOption[] = [
  { value: 1, label: '1' },
  { value: 2, label: '2' },
  { value: 3, label: '3' },
  { value: 4, label: '4' },
  { value: UNLIMITED_LOGINS, label: 'unlimited' },
];

/** What the setting does, for its tooltip. */
export const LOGINS_PER_USER_HINT =
  'How many logins a user of this evaluation (a member of one of its teams) can have at the same time. With a further login, the earliest login of that user ' +
  'ends, and that client has to log in again: the most recent logins are the ones that count. A viewer in a browser and a retrieval tool that log in separately ' +
  'with the same user are two logins. Administrators, judges and viewers are not affected. The logins that are ended are listed in the login log.';

/**
 * The number of logins per user of an evaluation with the given settings: one, unless the server states otherwise;
 * anything that is not a number of logins (nothing, less than one) stands for any number.
 */
export function loginsPerUserOf(properties: { loginsPerUser?: number | null } | null | undefined): number {
  const value = properties?.loginsPerUser;
  if (value === undefined || value === null) {
    return 1;
  }
  return Number.isFinite(value) && value >= 1 ? Math.floor(value) : UNLIMITED_LOGINS;
}

/** The lists that were put together for numbers that are not among the usual ones. */
const OTHER_OPTIONS = new Map<number, LoginsPerUserOption[]>();

/**
 * The numbers that can be chosen, with the given one among them (a number that was set some other way is shown as it is).
 *
 * For one number, this is always the same list with the same entries: a page that asks for it with every check of
 * its content must not get new entries each time, or its selection box is rebuilt without end.
 */
export function loginsPerUserOptions(current: number): LoginsPerUserOption[] {
  if (LOGINS_PER_USER_OPTIONS.some((option) => option.value === current)) {
    return LOGINS_PER_USER_OPTIONS;
  }
  let options = OTHER_OPTIONS.get(current);
  if (!options) {
    const numbers = [...LOGINS_PER_USER_OPTIONS.filter((option) => option.value !== UNLIMITED_LOGINS), { value: current, label: String(current) }];
    numbers.sort((a, b) => a.value - b.value);
    options = [...numbers, LOGINS_PER_USER_OPTIONS[LOGINS_PER_USER_OPTIONS.length - 1]];
    if (OTHER_OPTIONS.size >= 50) {
      OTHER_OPTIONS.clear();
    }
    OTHER_OPTIONS.set(current, options);
  }
  return options;
}

/** What the page says once the number has been changed. */
export function loginsPerUserNote(value: number): string {
  if (value === UNLIMITED_LOGINS) {
    return 'The users of this evaluation can be logged in from any number of clients at the same time.';
  }
  return value === 1
    ? 'One login per user: of the logins of each user of this evaluation, only the latest one stays.'
    : `${value} logins per user: of the logins of each user of this evaluation, the latest ${value} stay.`;
}
