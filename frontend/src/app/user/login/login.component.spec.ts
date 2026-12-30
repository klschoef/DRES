import { ComponentFixture, TestBed } from '@angular/core/testing';
import { NO_ERRORS_SCHEMA } from '@angular/core';
import { ActivatedRoute, Router } from '@angular/router';
import { MatSnackBar } from '@angular/material/snack-bar';
import { BehaviorSubject, of, throwError } from 'rxjs';
import { AuthenticationService } from '../../services/session/authentication.sevice';
import { LoginComponent } from './login.component';

describe('LoginComponent', () => {
  let fixture: ComponentFixture<LoginComponent>;
  let component: LoginComponent;
  let authentication: { login: jasmine.Spy; isLoggedIn: BehaviorSubject<boolean> };
  let router: { navigate: jasmine.Spy; navigateByUrl: jasmine.Spy };
  let snackBar: jasmine.SpyObj<MatSnackBar>;

  const message = () => (fixture.nativeElement as HTMLElement).querySelector('.login-message') as HTMLElement | null;

  function attempt(username: string, password: string) {
    component.form.setValue({ username, password });
    component.submit();
    fixture.detectChanges();
  }

  beforeEach(() => {
    authentication = { login: jasmine.createSpy('login'), isLoggedIn: new BehaviorSubject<boolean>(false) };
    router = { navigate: jasmine.createSpy('navigate').and.returnValue(Promise.resolve(true)), navigateByUrl: jasmine.createSpy('navigateByUrl').and.returnValue(Promise.resolve(true)) };
    snackBar = jasmine.createSpyObj('MatSnackBar', ['open']);
    TestBed.configureTestingModule({
      declarations: [LoginComponent],
      schemas: [NO_ERRORS_SCHEMA],
      providers: [
        { provide: AuthenticationService, useValue: authentication },
        { provide: Router, useValue: router },
        { provide: ActivatedRoute, useValue: { snapshot: { queryParams: { returnUrl: '/evaluation/viewer/abc' } } } },
        { provide: MatSnackBar, useValue: snackBar },
      ],
    });
    fixture = TestBed.createComponent(LoginComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  afterEach(() => fixture.destroy());

  it('says nothing before the first attempt', () => {
    expect(message()).toBeNull();
  });

  it('shows what the server says about wrong credentials, until the next attempt', () => {
    const text = 'Invalid credentials. Please try again! (2 more attempts before logins as this user from your address are refused for 5 minutes.)';
    authentication.login.and.returnValue(throwError(() => ({ status: 401, error: { description: text } })));
    attempt('aurora1', 'wrong');
    expect(authentication.login).toHaveBeenCalledOnceWith('aurora1', 'wrong');
    expect(message()?.textContent).toBe(text);
    expect(snackBar.open).toHaveBeenCalledWith(text, null, { duration: 5000 });
    expect(router.navigateByUrl).not.toHaveBeenCalled();

    authentication.login.and.returnValue(of({ username: 'aurora1' }));
    attempt('aurora1', 'right');
    expect(message()).toBeNull();
    expect(router.navigateByUrl).toHaveBeenCalledOnceWith('/evaluation/viewer/abc');
  });

  it('shows that logins are refused after too many failed attempts, for longer', () => {
    const text = 'Too many failed login attempts. Logins as this user from your address are refused for another 4 minutes 58 seconds.';
    authentication.login.and.returnValue(throwError(() => ({ status: 429, error: { description: text } })));
    attempt('aurora1', 'whatever');
    expect(message()?.textContent).toBe(text);
    expect(snackBar.open).toHaveBeenCalledWith(text, null, { duration: 10000 });
  });

  it('says so if the server does not answer, or answers without a reason', () => {
    authentication.login.and.returnValue(throwError(() => ({ status: 0 })));
    attempt('aurora1', 'x');
    expect(message()?.textContent).toBe('Login failed: the server does not answer.');
    authentication.login.and.returnValue(throwError(() => ({ status: 502 })));
    attempt('aurora1', 'x');
    expect(message()?.textContent).toBe('Login failed (502).');
  });

  it('goes on to where the user wanted to go if a login is there already', () => {
    authentication.isLoggedIn.next(true);
    expect(router.navigate).toHaveBeenCalledWith(['/evaluation/viewer/abc']);
  });
});
