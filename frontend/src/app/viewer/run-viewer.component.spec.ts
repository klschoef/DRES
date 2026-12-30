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
});
