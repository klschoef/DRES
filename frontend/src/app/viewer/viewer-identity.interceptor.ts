import { Injectable } from '@angular/core';
import { HttpEvent, HttpHandler, HttpInterceptor, HttpRequest } from '@angular/common/http';
import { Observable } from 'rxjs';

/**
 * Identity of the viewer running in this browser tab.
 *
 * A user may only have one viewer open per evaluation. The server tells viewers apart by a random ID that is generated
 * once per page load and sent along with the state polls of the viewer; the viewer that was opened last replaces the others.
 */
export class ViewerIdentity {
  /** Name of the HTTP header used to transmit the viewer ID. Must match ViewerRegistry.HEADER in the backend. */
  static readonly HEADER = 'X-Viewer-Id';

  /** The random ID of this browser tab. */
  static readonly id: string = ViewerIdentity.randomId();

  /** True while a viewer is displayed in this tab. */
  static active = false;

  private static randomId(): string {
    const bytes = new Uint8Array(16);
    crypto.getRandomValues(bytes);
    return Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
  }
}

/**
 * Adds the viewer ID to the state polls of the viewer.
 */
@Injectable()
export class ViewerIdentityInterceptor implements HttpInterceptor {
  private static readonly STATE_URL = /\/evaluation\/[^/]+\/state(\?.*)?$/;

  intercept(req: HttpRequest<any>, next: HttpHandler): Observable<HttpEvent<any>> {
    if (ViewerIdentity.active && ViewerIdentityInterceptor.STATE_URL.test(req.url)) {
      return next.handle(req.clone({ setHeaders: { [ViewerIdentity.HEADER]: ViewerIdentity.id } }));
    }
    return next.handle(req);
  }
}
