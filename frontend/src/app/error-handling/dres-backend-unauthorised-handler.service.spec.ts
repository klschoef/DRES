import { HttpErrorResponse, HttpEvent, HttpHandler, HttpRequest, HttpResponse } from '@angular/common/http';
import { Observable, of, throwError } from 'rxjs';
import { DresBackendUnauthorisedHandlerService } from './dres-backend-unauthorised-handler.service';

describe('DresBackendUnauthorisedHandlerService', () => {
  let router: { url: string; parseUrl: jasmine.Spy; navigateByUrl: jasmine.Spy };
  let service: DresBackendUnauthorisedHandlerService;

  const handler = (response: Observable<HttpEvent<any>>): HttpHandler => ({ handle: () => response });
  const failure = (status: number, url: string) => throwError(() => new HttpErrorResponse({ status, url, error: { description: 'what the server says' } }));

  /** Sends a request that fails and reports what the caller gets to know: the error, or that nothing came. */
  function outcome(method: string, url: string, status: number): { error: any; completed: boolean } {
    const result = { error: null as any, completed: false };
    service.intercept(new HttpRequest(method as any, url, method === 'POST' ? {} : undefined), handler(failure(status, url))).subscribe({
      error: (e) => (result.error = e),
      complete: () => (result.completed = true),
    });
    return result;
  }

  beforeEach(() => {
    spyOn(console, 'log');
    router = {
      url: '/evaluation/viewer/abc',
      parseUrl: jasmine.createSpy('parseUrl').and.callFake((u: string) => u),
      navigateByUrl: jasmine.createSpy('navigateByUrl'),
    };
    service = new DresBackendUnauthorisedHandlerService({ get: () => router } as any);
    /* The configuration is what the application loads first; it says where the server is. */
    service
      .intercept(new HttpRequest('GET', 'config.json?random=1'), handler(of(new HttpResponse({ body: { endpoint: { host: 'dres.test', port: 443, tls: true } } }))))
      .subscribe();
  });

  it('a session that has run out leads to the login page, and back from there', () => {
    const result = outcome('GET', 'https://dres.test/api/v2/evaluation/abc/state', 401);
    expect(router.navigateByUrl).toHaveBeenCalledOnceWith('/login?returnUrl=/evaluation/viewer/abc');
    expect(result.error).toBeNull();
    expect(result.completed).toBeTrue();
  });

  it('a login that is refused is reported to the login page, which stays where it is', () => {
    router.url = '/login?returnUrl=/evaluation/list';
    const result = outcome('POST', 'https://dres.test/api/v2/login', 401);
    expect(router.navigateByUrl).not.toHaveBeenCalled();
    expect(result.error?.status).toBe(401);
    expect(result.error?.error?.description).toBe('what the server says');
  });

  it('a login that is refused after too many failed attempts is reported as well', () => {
    const result = outcome('POST', 'https://dres.test/api/v2/login', 429);
    expect(router.navigateByUrl).not.toHaveBeenCalled();
    expect(result.error?.status).toBe(429);
  });

  it('only the login itself is treated that way', () => {
    expect(outcome('GET', 'https://dres.test/api/v2/login/log', 401).error).toBeNull();
    expect(outcome('POST', 'https://dres.test/api/v2/login/unlock', 401).error).toBeNull();
    expect(outcome('GET', 'https://dres.test/api/v2/login', 401).error).toBeNull();
    expect(router.navigateByUrl).toHaveBeenCalledTimes(3);
  });

  it('other errors and other servers are none of its business', () => {
    expect(outcome('GET', 'https://dres.test/api/v2/evaluation/abc/state', 403).error?.status).toBe(403);
    expect(outcome('GET', 'https://elsewhere.test/api/v2/user', 401).error?.status).toBe(401);
    expect(router.navigateByUrl).not.toHaveBeenCalled();
  });
});
