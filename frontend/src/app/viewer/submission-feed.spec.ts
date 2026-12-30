import { HttpClient, provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { ApiSubmission } from '../../../openapi';
import { AppConfig } from '../app.config';
import { SubmissionFeed, SubmissionFeedState } from './submission-feed';

describe('SubmissionFeed', () => {
  const submission = (id: string, timestamp: number, status = 'INDETERMINATE'): ApiSubmission =>
    ({ submissionId: id, teamId: 't', timestamp, answers: [{ status }] } as any);

  describe('merge', () => {
    it('an answer without a token replaces what is there', () => {
      const state = new SubmissionFeedState();
      SubmissionFeed.merge(state, [submission('a', 1), submission('b', 2)], 't1', 'true');
      const all = SubmissionFeed.merge(state, [submission('c', 3)], null, null);
      expect(all.map((s) => s.submissionId)).toEqual(['c']);
      expect(state.token).toBeNull();
    });

    it('a complete answer replaces what is there', () => {
      const state = new SubmissionFeedState();
      SubmissionFeed.merge(state, [submission('a', 1), submission('b', 2)], 't1', 'true');
      const all = SubmissionFeed.merge(state, [submission('b', 2)], 't2', 'true');
      expect(all.map((s) => s.submissionId)).toEqual(['b']);
      expect(state.token).toBe('t2');
    });

    it('a partial answer adds new submissions and replaces those that have changed', () => {
      const state = new SubmissionFeedState();
      SubmissionFeed.merge(state, [submission('a', 1), submission('b', 2)], 't1', 'true');
      const all = SubmissionFeed.merge(state, [submission('a', 1, 'CORRECT'), submission('c', 3)], 't2', 'false');
      expect(all.map((s) => s.submissionId)).toEqual(['a', 'b', 'c']);
      expect(all.map((s) => s.answers[0].status)).toEqual(['CORRECT', 'INDETERMINATE', 'INDETERMINATE']);
      expect(state.token).toBe('t2');
    });

    it('an empty partial answer leaves everything as it is', () => {
      const state = new SubmissionFeedState();
      SubmissionFeed.merge(state, [submission('a', 1), submission('b', 2)], 't1', 'true');
      expect(SubmissionFeed.merge(state, [], 't1', 'false').map((s) => s.submissionId)).toEqual(['a', 'b']);
    });

    it('the submissions are in the order of submission, whatever has arrived when', () => {
      const state = new SubmissionFeedState();
      SubmissionFeed.merge(state, [submission('late', 30), submission('x', 10)], 't1', 'true');
      const all = SubmissionFeed.merge(state, [submission('middle', 20), submission('first', 5), submission('y', 10)], 't2', 'False');
      expect(all.map((s) => s.submissionId)).toEqual(['first', 'x', 'y', 'middle', 'late']);
    });

    it('"false" without a token does not count as partial', () => {
      const state = new SubmissionFeedState();
      SubmissionFeed.merge(state, [submission('a', 1)], 't1', 'true');
      expect(SubmissionFeed.merge(state, [submission('b', 2)], null, 'false').map((s) => s.submissionId)).toEqual(['b']);
    });
  });

  describe('load', () => {
    let feed: SubmissionFeed;
    let http: HttpTestingController;
    const url = 'http://dres.test/api/v2/evaluation/eval1/submission/list';
    const headers = (token: string, complete: boolean) => ({ 'X-Submissions-Token': token, 'X-Submissions-Complete': String(complete) });

    beforeEach(() => {
      TestBed.configureTestingModule({
        providers: [
          provideHttpClient(),
          provideHttpClientTesting(),
          { provide: AppConfig, useValue: { resolveApiUrl: (path: string) => `http://dres.test/api/v2${path}` } },
        ],
      });
      feed = TestBed.inject(SubmissionFeed);
      http = TestBed.inject(HttpTestingController);
    });

    afterEach(() => http.verify());

    it('asks for everything first and then for what has changed since', () => {
      let result: ApiSubmission[] = null;
      feed.load('eval1').subscribe((r) => (result = r));
      const first = http.expectOne((r) => r.url === url);
      expect(first.request.params.has('since')).toBeFalse();
      expect(first.request.withCredentials).toBeTrue();
      first.flush([submission('a', 1), submission('b', 2)], { headers: headers('e-a-2', true) });
      expect(result.map((s) => s.submissionId)).toEqual(['a', 'b']);

      feed.load('eval1').subscribe((r) => (result = r));
      const second = http.expectOne((r) => r.url === url);
      expect(second.request.params.get('since')).toBe('e-a-2');
      second.flush([submission('b', 2, 'WRONG'), submission('c', 3)], { headers: headers('e-a-4', false) });
      expect(result.map((s) => `${s.submissionId}:${s.answers[0].status}`)).toEqual(['a:INDETERMINATE', 'b:WRONG', 'c:INDETERMINATE']);

      feed.load('eval1').subscribe((r) => (result = r));
      const third = http.expectOne((r) => r.url === url);
      expect(third.request.params.get('since')).toBe('e-a-4');
      /* Another task: the server answers with everything. */
      third.flush([submission('z', 9)], { headers: headers('f-a-1', true) });
      expect(result.map((s) => s.submissionId)).toEqual(['z']);
    });

    it('several parts of a viewer that ask at the same time share one request', () => {
      const results: string[][] = [];
      feed.load('eval1').subscribe((r) => results.push(r.map((s) => s.submissionId)));
      feed.load('eval1').subscribe((r) => results.push(r.map((s) => s.submissionId)));
      const request = http.expectOne((r) => r.url === url);
      request.flush([submission('a', 1)], { headers: headers('e-a-1', true) });
      expect(results).toEqual([['a'], ['a']]);
      /* The next one is a request of its own. */
      feed.load('eval1').subscribe();
      http.expectOne((r) => r.url === url).flush([], { headers: headers('e-a-1', false) });
    });

    it('a request that fails or is given up changes nothing; the next one asks again with the same token', () => {
      let result: ApiSubmission[] = null;
      feed.load('eval1').subscribe((r) => (result = r));
      http.expectOne((r) => r.url === url).flush([submission('a', 1)], { headers: headers('e-a-1', true) });

      let failed = false;
      feed.load('eval1').subscribe({ error: () => (failed = true) });
      http.expectOne((r) => r.url === url).flush('no', { status: 500, statusText: 'Server Error' });
      expect(failed).toBeTrue();

      const abandoned = feed.load('eval1').subscribe();
      const open = http.expectOne((r) => r.url === url);
      abandoned.unsubscribe();
      expect(open.cancelled).toBeTrue();

      feed.load('eval1').subscribe((r) => (result = r));
      const again = http.expectOne((r) => r.url === url);
      expect(again.request.params.get('since')).toBe('e-a-1');
      again.flush([submission('b', 2)], { headers: headers('e-a-2', false) });
      expect(result.map((s) => s.submissionId)).toEqual(['a', 'b']);
    });

    it('evaluations are kept apart, and a reset loads everything anew', () => {
      feed.load('eval1').subscribe();
      http.expectOne((r) => r.url === url).flush([submission('a', 1)], { headers: headers('e-a-1', true) });
      feed.load('eval2').subscribe();
      const other = http.expectOne((r) => r.url === 'http://dres.test/api/v2/evaluation/eval2/submission/list');
      expect(other.request.params.has('since')).toBeFalse();
      other.flush([], { headers: headers('g-a-0', true) });
      feed.reset('eval1');
      feed.load('eval1').subscribe();
      const fresh = http.expectOne((r) => r.url === url);
      expect(fresh.request.params.has('since')).toBeFalse();
      fresh.flush([], { headers: headers('e-a-1', true) });
    });
  });
});
