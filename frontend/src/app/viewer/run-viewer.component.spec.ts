import { RunViewerComponent } from './run-viewer.component';

describe('RunViewerComponent', () => {
  describe('what a failed request for the state says about the connection to the server', () => {
    it('401: the server does not know the user anymore', () => {
      expect(RunViewerComponent.problemOf(401)).toBe('LOGIN');
    });

    it('no answer at all, or none from a proxy in front of the server: the server cannot be reached', () => {
      [0, 502, 503, 504].forEach((status) => expect(RunViewerComponent.problemOf(status)).withContext(`status ${status}`).toBe('OFFLINE'));
    });

    it('anything else is an error of its own, which is reported as before', () => {
      [400, 403, 404, 409, 500, 200, null, undefined].forEach((status) => expect(RunViewerComponent.problemOf(status)).withContext(`status ${status}`).toBeNull());
    });

    it('is tried again every three seconds', () => {
      expect(RunViewerComponent.RETRY_EVERY).toBe(3);
    });
  });

  describe('why the user has to log in again', () => {
    it('is what the server says, if the login was ended by an administrator or by a later login of the same user', () => {
      const replaced = 'You have been logged off, because this user has logged in again elsewhere. Only the latest login of a user counts.';
      expect(RunViewerComponent.reasonOf({ status: 401, error: { status: false, description: replaced } })).toBe(replaced);
      expect(RunViewerComponent.reasonOf({ status: 401, error: { description: '  You have been logged off by an administrator. You need to log in again. ' } })).toBe(
        'You have been logged off by an administrator. You need to log in again.'
      );
    });

    it('is nothing if the server says nothing of its own (restarted, logged out)', () => {
      [null, undefined, {}, { status: 401 }, { status: 401, error: null }, { error: '' }, { error: { description: '' } }, { error: { description: '   ' } }, { error: { description: 'Unauthorized request!' } }, { error: { description: 7 } }].forEach(
        (err) => expect(RunViewerComponent.reasonOf(err)).withContext(JSON.stringify(err)).toBeNull()
      );
    });

    it('is never longer than a few lines', () => {
      expect(RunViewerComponent.reasonOf({ error: { description: 'x'.repeat(5000) } }).length).toBe(300);
    });
  });
});
