/*
 * How the list of tasks in the template builder keeps to the window, so that the page does not become as long as the
 * list and the editor next to it (which opens at the top of the page) stays in view. Kept apart from the component:
 * these are plain calculations.
 */

/**
 * Space that is left free below the list, in pixels: a little more than the padding of the tab the list is on, so
 * that the list by itself never makes the page scroll.
 */
export const TASK_LIST_BELOW_PX = 32;

/** The list is not made lower than this, however low the window is: a few tasks must be in view. */
export const TASK_LIST_MIN_HEIGHT_PX = 260;

/** Where the top of the list and of the editor is put in the window when a task is opened and their top is out of view. */
export const TASK_LIST_TOP_PX = 12;

/** The heights of the list of tasks; see {@link fitTaskList}. */
export interface TaskListFit {
  /** What the list may have right now: from where it is in the window down to the bottom of the window. */
  height: number;
  /** What the list counts for in the page: what it may have when the page is not scrolled. */
  flow: number;
}

/**
 * Determines how high the list of tasks may be.
 *
 * The list reaches from where it is down to the bottom of the window. When the page is scrolled (an editor that is
 * longer than the window), the list moves up with the page and may therefore become higher. In the page, however, it
 * only counts with the height it has when the page is not scrolled: otherwise a page whose longest part is the list
 * would become longer as it is scrolled, and shorter as it is scrolled back, and never come to rest.
 *
 * @param windowHeight The inner height of the window.
 * @param top Where the top of the list is in the window right now; negative if it is above the window.
 * @param scrolled How far the page is scrolled down.
 */
export function fitTaskList(windowHeight: number, top: number, scrolled: number): TaskListFit {
  const room = (from: number) => Math.max(TASK_LIST_MIN_HEIGHT_PX, Math.floor(windowHeight - Math.max(from, 0) - TASK_LIST_BELOW_PX));
  const height = room(top);
  return { height, flow: Math.min(height, room(top + Math.max(scrolled, 0))) };
}

/**
 * Determines how far a pane has to be scrolled so that a row is in view.
 *
 * @param paneTop The top of the part of the pane in which rows can be seen (below the names of the columns).
 * @param paneBottom The bottom of the pane.
 * @param rowTop The top of the row.
 * @param rowBottom The bottom of the row.
 * @return The distance: negative to scroll up, positive to scroll down, 0 if the row is in view.
 */
export function scrollToShow(paneTop: number, paneBottom: number, rowTop: number, rowBottom: number): number {
  if (rowTop < paneTop) {
    return rowTop - paneTop;
  }
  if (rowBottom > paneBottom) {
    /* Not further than the top of the row: of a row that is higher than the pane, the beginning is shown. */
    return Math.min(rowBottom - paneBottom, rowTop - paneTop);
  }
  return 0;
}

/**
 * Tells if a list is an earlier one with entries added at its end (a new task, a copy, imported tasks).
 *
 * @param before The earlier list.
 * @param now The list as it is now.
 */
export function appended<T>(before: T[], now: T[]): boolean {
  return now.length > before.length && before.every((entry, index) => now[index] === entry);
}
