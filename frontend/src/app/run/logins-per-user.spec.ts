import { LOGINS_PER_USER_OPTIONS, loginsPerUserNote, loginsPerUserOf, loginsPerUserOptions, UNLIMITED_LOGINS } from './logins-per-user';

describe('the number of logins per user', () => {
  it('can be 1, 2, 3, 4 or unlimited', () => {
    expect(LOGINS_PER_USER_OPTIONS.map((o) => o.label)).toEqual(['1', '2', '3', '4', 'unlimited']);
    expect(LOGINS_PER_USER_OPTIONS.map((o) => o.value)).toEqual([1, 2, 3, 4, 0]);
    expect(UNLIMITED_LOGINS).toBe(0);
  });

  it('is one unless the server states otherwise; 0 is any number', () => {
    expect(loginsPerUserOf(null)).toBe(1);
    expect(loginsPerUserOf(undefined)).toBe(1);
    expect(loginsPerUserOf({})).toBe(1);
    expect(loginsPerUserOf({ loginsPerUser: null })).toBe(1);
    expect(loginsPerUserOf({ loginsPerUser: 1 })).toBe(1);
    expect(loginsPerUserOf({ loginsPerUser: 3 })).toBe(3);
    expect(loginsPerUserOf({ loginsPerUser: 0 })).toBe(0);
    expect(loginsPerUserOf({ loginsPerUser: -1 })).toBe(0);
    expect(loginsPerUserOf({ loginsPerUser: NaN })).toBe(0);
    expect(loginsPerUserOf({ loginsPerUser: 2.7 })).toBe(2);
  });

  it('a number that was set some other way is among the choices, in its place', () => {
    expect(loginsPerUserOptions(2)).toBe(LOGINS_PER_USER_OPTIONS);
    expect(loginsPerUserOptions(0)).toBe(LOGINS_PER_USER_OPTIONS);
    expect(loginsPerUserOptions(7).map((o) => o.label)).toEqual(['1', '2', '3', '4', '7', 'unlimited']);
    expect(loginsPerUserOptions(7).map((o) => o.value)).toEqual([1, 2, 3, 4, 7, 0]);
  });

  it('gives the same list with the same entries for the same number, every time (or a page that shows it is rebuilt without end)', () => {
    const first = loginsPerUserOptions(7);
    expect(loginsPerUserOptions(7)).toBe(first);
    loginsPerUserOptions(9);
    expect(loginsPerUserOptions(7)).toBe(first);
    expect(loginsPerUserOptions(7)[4]).toBe(first[4]);
    /* Many different numbers do not pile up, and the list is still right afterwards. */
    for (let n = 100; n < 200; n++) {
      loginsPerUserOptions(n);
    }
    expect(loginsPerUserOptions(7).map((o) => o.value)).toEqual([1, 2, 3, 4, 7, 0]);
    expect(loginsPerUserOptions(7)).toBe(loginsPerUserOptions(7));
  });

  it('says what a change does', () => {
    expect(loginsPerUserNote(1)).toBe('One login per user: of the logins of each user of this evaluation, only the latest one stays.');
    expect(loginsPerUserNote(3)).toBe('3 logins per user: of the logins of each user of this evaluation, the latest 3 stay.');
    expect(loginsPerUserNote(0)).toBe('The users of this evaluation can be logged in from any number of clients at the same time.');
  });
});
