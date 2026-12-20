import { Injectable } from '@angular/core';
import { HttpEvent, HttpHandler, HttpInterceptor, HttpRequest } from '@angular/common/http';
import { Observable } from 'rxjs';

/**
 * The scores the viewer in this browser tab displays.
 *
 * In an evaluation in which every user takes part as a team of their own, the viewer shows either the score of every
 * user (default) or, for every user, the score of the team the user belongs to (users whose names only differ in their
 * trailing number, e.g., "divexplore01" and "divexplore02").
 */
export class ScoreScope {
  /** True, if the viewer displays team scores instead of user scores. */
  static team = false;
}

/**
 * Asks the server for team scores instead of user scores, while the viewer displays team scores.
 */
@Injectable()
export class ScoreScopeInterceptor implements HttpInterceptor {
  /** The scores of the current task and the overall scores of an evaluation. */
  private static readonly SCORE_URL = /\/score\/evaluation\/[^/?]+(\/current)?(\?.*)?$/;

  intercept(req: HttpRequest<any>, next: HttpHandler): Observable<HttpEvent<any>> {
    if (ScoreScope.team && req.method === 'GET' && ScoreScopeInterceptor.SCORE_URL.test(req.url)) {
      return next.handle(req.clone({ setParams: { scope: 'team' } }));
    }
    return next.handle(req);
  }
}
