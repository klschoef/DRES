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

  /**
   * Returns the name of the team a user belongs to, i.e., the name without its trailing number
   * (e.g., "divexplore" for "divexplore01"). Must match TeamGrouping.groupName in the backend.
   */
  static groupName(name: string): string {
    const trimmed = (name ?? '').trim();
    const group = trimmed.replace(/\d+$/, '').replace(/[ \-_.]+$/, '');
    return group.length > 0 ? group : trimmed;
  }

  /** The key users of the same team have in common (the name of the team regardless of upper and lower case). */
  private static groupKey(name: string): string {
    return ScoreScope.groupName(name).toLowerCase();
  }

  /**
   * Returns the entries to display for the given list of users (the "teams" of the evaluation): all of them while
   * user scores are displayed; one entry per team, named after the team, while team scores are displayed. The entry
   * of a team is a copy of its first user, so its ID can be used to look up the score, colour and logo of the team.
   */
  static displayTeams<T extends { id?: string; name?: string }>(teams: T[]): T[] {
    if (!ScoreScope.team || teams == null) {
      return teams;
    }
    const seen = new Set<string>();
    const result: T[] = [];
    for (const team of teams) {
      const key = ScoreScope.groupKey(team.name);
      if (!seen.has(key)) {
        seen.add(key);
        result.push({ ...team, name: ScoreScope.groupName(team.name) });
      }
    }
    return result;
  }

  /**
   * Returns the IDs of the users whose submissions are displayed for the given entry: the entry itself while user
   * scores are displayed, all users of its team while team scores are displayed.
   */
  static memberIds<T extends { id?: string; name?: string }>(team: T, teams: T[]): string[] {
    if (!ScoreScope.team || teams == null) {
      return [team.id];
    }
    const key = ScoreScope.groupKey(team.name);
    return teams.filter((t) => ScoreScope.groupKey(t.name) === key).map((t) => t.id);
  }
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
