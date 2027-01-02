import { appended, fitTaskList, scrollToShow, TASK_LIST_BELOW_PX, TASK_LIST_MIN_HEIGHT_PX } from './task-list-fit';

describe('The list of tasks in the template builder', () => {
  describe('keeps to the window', () => {
    it('reaches from its top to the bottom of the window, less the space below', () => {
      const fit = fitTaskList(900, 262, 0);
      expect(fit.height).toBe(900 - 262 - TASK_LIST_BELOW_PX);
      expect(fit.flow).toBe(fit.height);
    });

    it('becomes higher when the page is scrolled and the list moves up with it', () => {
      const atTop = fitTaskList(900, 262, 0);
      const scrolled = fitTaskList(900, 162, 100);
      expect(scrolled.height).toBe(atTop.height + 100);
    });

    it('counts in the page with the height it has when the page is not scrolled, wherever the page is', () => {
      const atTop = fitTaskList(900, 262, 0);
      for (const scrolled of [0, 1, 50, 100, 262, 263, 500, 3000]) {
        expect(fitTaskList(900, 262 - scrolled, scrolled).flow).withContext(`scrolled by ${scrolled}`).toBe(atTop.flow);
      }
    });

    it('is never higher than the window, also when its top is above the window', () => {
      expect(fitTaskList(900, -1, 263).height).toBe(900 - TASK_LIST_BELOW_PX);
      expect(fitTaskList(900, -2000, 2262).height).toBe(900 - TASK_LIST_BELOW_PX);
    });

    it('never counts for more in the page than it is high', () => {
      for (const [height, top, scrolled] of [[900, 262, 0], [900, 12, 250], [900, -300, 562], [400, 262, 0], [400, 100, 162], [1400, 262, 0]]) {
        const fit = fitTaskList(height, top, scrolled);
        expect(fit.flow).withContext(`window ${height}, top ${top}`).toBeLessThanOrEqual(fit.height);
      }
    });

    it('keeps a few tasks in view in a window that is very low', () => {
      const fit = fitTaskList(400, 262, 0);
      expect(fit.height).toBe(TASK_LIST_MIN_HEIGHT_PX);
      expect(fit.flow).toBe(TASK_LIST_MIN_HEIGHT_PX);
    });

    it('gives whole pixels', () => {
      const fit = fitTaskList(900.5, 261.75, 0.4);
      expect(Number.isInteger(fit.height)).toBeTrue();
      expect(Number.isInteger(fit.flow)).toBeTrue();
    });
  });

  describe('shows a row', () => {
    it('that is in view without scrolling', () => {
      expect(scrollToShow(100, 700, 100, 160)).toBe(0);
      expect(scrollToShow(100, 700, 640, 700)).toBe(0);
      expect(scrollToShow(100, 700, 300, 360)).toBe(0);
    });

    it('that is above by scrolling up to its top', () => {
      expect(scrollToShow(100, 700, 40, 100)).toBe(-60);
      expect(scrollToShow(100, 700, -500, -440)).toBe(-600);
      expect(scrollToShow(100, 700, 99, 159)).toBe(-1);
    });

    it('that is below by scrolling down to its bottom', () => {
      expect(scrollToShow(100, 700, 660, 720)).toBe(20);
      expect(scrollToShow(100, 700, 2000, 2060)).toBe(1360);
    });

    it('that is higher than the pane from its beginning', () => {
      expect(scrollToShow(100, 200, 150, 400)).toBe(50);
    });
  });

  describe('tells when tasks have been added at the end', () => {
    const a = { name: 'a' }, b = { name: 'b' }, c = { name: 'c' };

    it('for a new task, a copy or imported tasks', () => {
      expect(appended([a, b], [a, b, c])).toBeTrue();
      expect(appended([a], [a, b, c])).toBeTrue();
      expect(appended([], [a])).toBeTrue();
    });

    it('not when nothing was added, a task was removed or the tasks were put into another order', () => {
      expect(appended([a, b], [a, b])).toBeFalse();
      expect(appended([a, b, c], [a, b])).toBeFalse();
      expect(appended([a, b], [b, a])).toBeFalse();
      expect(appended([a, b], [b, a, c])).toBeFalse();
    });

    it('not when the tasks are others that look the same (the template was loaded again)', () => {
      expect(appended([a, b], [{ name: 'a' }, { name: 'b' }, c])).toBeFalse();
    });
  });
});
