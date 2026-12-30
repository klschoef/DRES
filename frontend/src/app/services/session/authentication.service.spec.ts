import { firstValueFrom, of, throwError } from 'rxjs';
import { AuthenticationService } from './authentication.sevice';

describe('AuthenticationService', () => {
  const router = { parseUrl: (url: string) => url } as any;

  it('knows a user the server knows as logged in', async () => {
    const service = new AuthenticationService({ getApiV2User: () => of({ id: 'u1', username: 'admin', role: 'ADMIN' }) } as any, router);
    expect(await firstValueFrom(service.isLoggedIn)).toBeTrue();
  });

  it('takes note that the server does not know the session anymore', async () => {
    const service = new AuthenticationService({ getApiV2User: () => of({ id: 'u1', username: 'admin', role: 'ADMIN' }) } as any, router);
    const seen: boolean[] = [];
    service.isLoggedIn.subscribe((value) => seen.push(value));
    service.sessionLost();
    service.sessionLost();
    expect(seen).toEqual([true, false]);
    expect(await firstValueFrom(service.user)).toBeNull();
  });

  it('changes nothing for a user who is not logged in', async () => {
    const service = new AuthenticationService({ getApiV2User: () => throwError(() => ({ status: 401 })) } as any, router);
    const seen: boolean[] = [];
    service.isLoggedIn.subscribe((value) => seen.push(value));
    service.sessionLost();
    expect(seen).toEqual([false]);
  });
});
