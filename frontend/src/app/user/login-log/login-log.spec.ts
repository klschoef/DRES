import { describeClient, describeSpan, filterAttempts, formatSpan, isFailure, LoginAttempt, logoffQuestion, OUTCOME_LABELS } from './login-log';

describe('login log (what the page makes of the log)', () => {
  const attempts: LoginAttempt[] = [
    { timestamp: 5, username: 'admin', address: '198.51.100.7', outcome: 'LOCKED', role: 'ADMIN', repeats: 12 },
    { timestamp: 4, username: 'admin', address: '198.51.100.7', outcome: 'WRONG_PASSWORD', role: 'ADMIN', client: 'curl/8.5.0' },
    { timestamp: 3, username: 'aurora1', address: '192.0.2.10', outcome: 'SUCCESS', role: 'PARTICIPANT' },
    { timestamp: 2, username: 'nobody', address: '192.0.2.11', outcome: 'UNKNOWN_USER' },
    { timestamp: 1, username: 'aurora2', address: '192.0.2.10', outcome: 'UNLOCKED', by: 'root' },
  ];

  it('tells failed attempts from the rest', () => {
    expect(attempts.map((a) => isFailure(a.outcome))).toEqual([true, true, false, true, false]);
  });

  it('a login that was ended from outside is no attempt that failed, and has a name of its own', () => {
    expect(isFailure('LOGGED_OFF')).toBeFalse();
    expect(isFailure('REPLACED')).toBeFalse();
    expect(OUTCOME_LABELS['LOGGED_OFF']).toBe('Logged off');
    expect(OUTCOME_LABELS['REPLACED']).toBe('Ended by a new login');
    const ended: LoginAttempt[] = [
      { id: 9, timestamp: 9, username: 'aurora1', address: '192.0.2.10', outcome: 'REPLACED', note: 'The user has logged in again, from 203.0.113.5; only the latest login of a user counts.' },
      { id: 8, timestamp: 8, username: 'borealis2', address: '192.0.2.11', outcome: 'LOGGED_OFF', by: 'root' },
    ];
    expect(filterAttempts(ended, '', true)).toEqual([]);
    /* Found by the reason, by who did it and by what the page calls it. */
    expect(filterAttempts(ended, '203.0.113.5', false).map((a) => a.id)).toEqual([9]);
    expect(filterAttempts(ended, 'root', false).map((a) => a.id)).toEqual([8]);
    expect(filterAttempts(ended, 'new login', false).map((a) => a.id)).toEqual([9]);
    expect(filterAttempts(ended, 'logged off', false).map((a) => a.id)).toEqual([8]);
  });

  it('asks before a client is logged off, naming the user, the address and the client', () => {
    expect(logoffQuestion({ id: 3, timestamp: 1, username: 'aurora1', address: '192.0.2.10', outcome: 'SUCCESS', active: true, client: 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0 Safari/537.36' })).toBe(
      'Log off aurora1 (from 192.0.2.10, Chrome on Windows)? This client then has to log in again. Until it does, what it sends is refused, submissions included.'
    );
    expect(logoffQuestion({ id: 4, timestamp: 1, username: 'aurora2', address: '2001:db8::7', outcome: 'SUCCESS', active: true })).toContain('Log off aurora2 (from 2001:db8::7)?');
  });

  it('shows everything without a filter', () => {
    expect(filterAttempts(attempts, '', false)).toEqual(attempts);
    expect(filterAttempts(attempts, '   ', false).length).toBe(5);
    expect(filterAttempts(null, 'x', true)).toEqual([]);
  });

  it('filters by user, address, role, result, client and who has lifted a lock, whatever the case', () => {
    expect(filterAttempts(attempts, 'AURORA', false).map((a) => a.username)).toEqual(['aurora1', 'aurora2']);
    expect(filterAttempts(attempts, '198.51', false).length).toBe(2);
    expect(filterAttempts(attempts, 'participant', false).map((a) => a.username)).toEqual(['aurora1']);
    expect(filterAttempts(attempts, 'wrong pass', false).map((a) => a.timestamp)).toEqual([4]);
    expect(filterAttempts(attempts, 'refused', false).map((a) => a.timestamp)).toEqual([5]);
    expect(filterAttempts(attempts, 'curl', false).map((a) => a.timestamp)).toEqual([4]);
    expect(filterAttempts(attempts, 'root', false).map((a) => a.username)).toEqual(['aurora2']);
    expect(filterAttempts(attempts, 'no such thing', false)).toEqual([]);
  });

  it('shows only what did not get in, if asked to', () => {
    expect(filterAttempts(attempts, '', true).map((a) => a.outcome)).toEqual(['LOCKED', 'WRONG_PASSWORD', 'UNKNOWN_USER']);
    expect(filterAttempts(attempts, 'admin', true).length).toBe(2);
    expect(filterAttempts(attempts, 'aurora', true)).toEqual([]);
  });

  it('writes how long a lock still lasts', () => {
    expect(formatSpan(272000)).toBe('4:32');
    expect(formatSpan(271001)).toBe('4:32');
    expect(formatSpan(9000)).toBe('0:09');
    expect(formatSpan(0)).toBe('0:00');
    expect(formatSpan(-5000)).toBe('0:00');
    expect(formatSpan(3723000)).toBe('1:02:03');
    expect(formatSpan(undefined)).toBe('0:00');
  });

  it('writes a lock time in words', () => {
    expect(describeSpan(300)).toBe('5 minutes');
    expect(describeSpan(60)).toBe('1 minute');
    expect(describeSpan(90)).toBe('90 seconds');
    expect(describeSpan(1)).toBe('1 second');
    expect(describeSpan(150)).toBe('2 minutes 30 seconds');
    expect(describeSpan(5400)).toBe('1 hour 30 minutes');
    expect(describeSpan(0)).toBe('0 seconds');
  });

  it('says in a few words what a client is', () => {
    expect(describeClient('Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36')).toBe('Chrome on Windows');
    expect(describeClient('Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Safari/605.1.15')).toBe('Safari on macOS');
    expect(describeClient('Mozilla/5.0 (X11; Linux x86_64; rv:128.0) Gecko/20100101 Firefox/128.0')).toBe('Firefox on Linux');
    expect(describeClient('Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36 Edg/131.0.0.0')).toBe('Edge on Windows');
    expect(describeClient('python-requests/2.32.3')).toBe('python-requests/2.32.3');
    expect(describeClient('curl/8.5.0')).toBe('curl/8.5.0');
    expect(describeClient('okhttp/4.12.0 some more')).toBe('okhttp/4.12.0');
    expect(describeClient('')).toBe('');
    expect(describeClient(undefined)).toBe('');
  });
});
