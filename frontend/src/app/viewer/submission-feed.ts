import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable } from '@angular/core';
import { Observable } from 'rxjs';
import { finalize, map, share } from 'rxjs/operators';
import { ApiSubmission } from '../../../openapi';
import { AppConfig } from '../app.config';

/** What the feed keeps about the submissions of an evaluation. */
export class SubmissionFeedState {
  /** What the server has handed out last; stated with the next request, so that the server only sends what is new. */
  token: string | null = null;

  /** The submissions of the current task by ID. */
  readonly submissions = new Map<string, ApiSubmission>();

  /** The request that is on its way, if any; everybody who asks in the meantime gets its answer. */
  pending: Observable<ApiSubmission[]> | null = null;
}

/**
 * The submissions of the current task of an evaluation, for everything in a viewer that displays them (the tiles of
 * the teams, the sounds, the list of recent submissions).
 *
 * A viewer asks for the submissions every other second. A task with thousands of submissions means megabytes each
 * time, although only a few submissions have been added or have received their verdict in the meantime, and with a
 * hundred viewers the server and the network did little else. So the feed keeps what it has received and tells the
 * server what that is (the token of the last answer); the server then only sends what has been added or changed
 * since, and the feed merges it into what it has. Whenever that is not possible (another task, another user, the
 * server has been restarted), the server sends everything, which replaces what the feed has.
 *
 * The parts of a viewer share the feed: if several of them ask at the same time, there is one request.
 */
@Injectable({ providedIn: 'root' })
export class SubmissionFeed {
  /** Header of the answer: what to state with the next request. */
  static readonly TOKEN_HEADER = 'X-Submissions-Token';

  /** Header of the answer: 'false', if the answer only holds what was added or changed since the stated token. */
  static readonly COMPLETE_HEADER = 'X-Submissions-Complete';

  private readonly states = new Map<string, SubmissionFeedState>();

  constructor(private http: HttpClient, private config: AppConfig) {}

  /**
   * Loads the submissions of the current task of the given evaluation.
   *
   * @param evaluationId The ID of the evaluation.
   * @return All submissions of the current task, in the order of submission.
   */
  load(evaluationId: string): Observable<ApiSubmission[]> {
    let state = this.states.get(evaluationId);
    if (state == null) {
      state = new SubmissionFeedState();
      this.states.set(evaluationId, state);
    }
    if (state.pending != null) {
      return state.pending;
    }
    const current = state;
    let params = new HttpParams();
    if (current.token != null) {
      params = params.set('since', current.token);
    }
    const url = this.config.resolveApiUrl(`/evaluation/${encodeURIComponent(evaluationId)}/submission/list`);
    const request: Observable<ApiSubmission[]> = this.http
      .get<ApiSubmission[]>(url, { params, observe: 'response', withCredentials: true })
      .pipe(
        map((response) =>
          SubmissionFeed.merge(
            current,
            response.body ?? [],
            response.headers.get(SubmissionFeed.TOKEN_HEADER),
            response.headers.get(SubmissionFeed.COMPLETE_HEADER)
          )
        ),
        finalize(() => {
          if (current.pending === request) {
            current.pending = null;
          }
        }),
        share()
      );
    current.pending = request;
    return request;
  }

  /** Forgets what has been received for the given evaluation (or for all evaluations); everything is loaded anew. */
  reset(evaluationId?: string): void {
    if (evaluationId == null) {
      this.states.clear();
    } else {
      this.states.delete(evaluationId);
    }
  }

  /**
   * Takes an answer of the server into what the feed has.
   *
   * @param state What the feed has.
   * @param received The submissions of the answer.
   * @param token The token of the answer (header X-Submissions-Token); null if the server has not sent one.
   * @param complete The header X-Submissions-Complete of the answer. Only 'false' (together with a token) means
   * that the answer adds to what the feed has; in all other cases, it replaces it.
   * @return All submissions, in the order of submission.
   */
  static merge(state: SubmissionFeedState, received: ApiSubmission[], token: string | null, complete: string | null): ApiSubmission[] {
    const partial = token != null && complete != null && complete.toLowerCase() === 'false';
    if (!partial) {
      state.submissions.clear();
    }
    for (const submission of received ?? []) {
      if (submission?.submissionId != null) {
        state.submissions.set(submission.submissionId, submission);
      }
    }
    state.token = token;
    const all = Array.from(state.submissions.values());
    /* New submissions are added at the end; sorting keeps the order of submission whatever has arrived when. */
    all.sort((a, b) => (a.timestamp ?? 0) - (b.timestamp ?? 0) || (a.submissionId < b.submissionId ? -1 : a.submissionId > b.submissionId ? 1 : 0));
    return all;
  }
}
