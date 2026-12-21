/** The widgets of the four positions of the viewer. A position that is switched off has the value 'null'. */
export interface ViewerLayout {
  left: string;
  center: string;
  right: string;
  bottom: string;
}

/**
 * The layout the viewer opens with: the layout the user has chosen as their default, or else the built-in default.
 *
 * The choice of the user is kept in the local storage of the browser, i.e., it applies to this browser only and is
 * not tied to the user account.
 */
export class ViewerDefaultLayout {
  /** The layout the viewer opens with, unless the user has chosen another one ("Ranked View, fixed team bar"). */
  static readonly BUILT_IN: ViewerLayout = {
    left: 'ranked_group_score',
    center: 'player_fit',
    right: 'ranked_competition_score',
    bottom: 'follow_team_score',
  };

  private static readonly KEY = 'dres.viewer.defaultLayout';
  private static readonly POSITIONS: (keyof ViewerLayout)[] = ['left', 'center', 'right', 'bottom'];

  /** The layout the viewer opens with. */
  static get(): ViewerLayout {
    return ViewerDefaultLayout.stored() ?? { ...ViewerDefaultLayout.BUILT_IN };
  }

  /** The layout the user has chosen as their default, or null. */
  static stored(): ViewerLayout | null {
    try {
      const text = window.localStorage.getItem(ViewerDefaultLayout.KEY);
      const value = text != null ? JSON.parse(text) : null;
      if (value == null || typeof value !== 'object') {
        return null;
      }
      const layout = {} as ViewerLayout;
      for (const position of ViewerDefaultLayout.POSITIONS) {
        if (typeof value[position] !== 'string' || value[position].length === 0) {
          return null;
        }
        layout[position] = value[position];
      }
      return layout;
    } catch (e) {
      return null; /* No local storage (e.g., private mode), or not what this class has stored. */
    }
  }

  /**
   * Makes the given layout the default of the user.
   *
   * @return True, if the layout has been stored.
   */
  static set(layout: Partial<Record<keyof ViewerLayout, string | null>>): boolean {
    const value = {} as ViewerLayout;
    for (const position of ViewerDefaultLayout.POSITIONS) {
      const widget = layout[position];
      value[position] = widget == null ? 'null' : String(widget);
    }
    try {
      window.localStorage.setItem(ViewerDefaultLayout.KEY, JSON.stringify(value));
      return true;
    } catch (e) {
      return false;
    }
  }

  /** Forgets the default of the user; the viewer opens with the built-in default again. */
  static clear(): void {
    try {
      window.localStorage.removeItem(ViewerDefaultLayout.KEY);
    } catch (e) {
      /* Nothing to forget. */
    }
  }
}
