import { OverviewTile } from './judgement-replay';

/** What the tiles of the judgement overview can be sorted by. */
export type OverviewSort = 'arrival' | 'item' | 'user' | 'team' | 'task' | 'state' | 'judge';

/** Which tiles are shown, by what has become of the submission so far. */
export type OverviewState = 'all' | 'waiting' | 'judge' | 'verdict';

export const OVERVIEW_SORTS: { value: OverviewSort; label: string; hint: string }[] = [
  { value: 'arrival', label: 'Arrival', hint: 'In the order in which the submissions have arrived' },
  { value: 'item', label: 'Submitted item', hint: 'By the name of the submitted video (or picture), then by the start of the segment; texts come last' },
  { value: 'user', label: 'User', hint: 'By the name of the user who has submitted' },
  { value: 'team', label: 'Team', hint: 'By the name of the team, then of the user' },
  { value: 'task', label: 'Task', hint: 'By the name of the task' },
  { value: 'state', label: 'State', hint: 'Waiting for a judge first, then those a judge is looking at, then those with a verdict' },
  { value: 'judge', label: 'Judge', hint: 'By the name of the judge who is looking at the submission or has rated it; those without a judge come last' },
];

export const OVERVIEW_STATES: { value: OverviewState; label: string }[] = [
  { value: 'all', label: 'All' },
  { value: 'waiting', label: 'Waiting for a judge' },
  { value: 'judge', label: 'With a judge' },
  { value: 'verdict', label: 'With a verdict' },
];

/** Names are compared as people read them: without regard to case, and "v_9" before "v_10". */
const collator = new Intl.Collator(undefined, { numeric: true, sensitivity: 'base' });

function compareText(a: string | null | undefined, b: string | null | undefined): number {
  /* What has no name comes after everything that has one. */
  const first = a ?? '';
  const second = b ?? '';
  if (first === '' || second === '') {
    return first === second ? 0 : first === '' ? 1 : -1;
  }
  return collator.compare(first, second);
}

/** 0: waits for a judge; 1: a judge is looking at it; 2: it has its verdict. */
export function stateRank(tile: OverviewTile): number {
  return tile.verdict ? 2 : tile.judge ? 1 : 0;
}

function compareBy(sort: OverviewSort, a: OverviewTile, b: OverviewTile): number {
  switch (sort) {
    case 'item':
      return compareText(a.item, b.item) || (a.start ?? 0) - (b.start ?? 0) || (a.end ?? 0) - (b.end ?? 0) || compareText(a.text, b.text);
    case 'user':
      return compareText(a.user, b.user);
    case 'team':
      return compareText(a.team, b.team) || compareText(a.user, b.user);
    case 'task':
      return compareText(a.task, b.task);
    case 'state':
      return stateRank(a) - stateRank(b);
    case 'judge':
      return compareText(a.judge ?? a.by, b.judge ?? b.by);
    default:
      return 0;
  }
}

/** True, if the tile is of the given state. */
export function isOfState(tile: OverviewTile, state: OverviewState): boolean {
  switch (state) {
    case 'waiting':
      return stateRank(tile) === 0;
    case 'judge':
      return stateRank(tile) === 1;
    case 'verdict':
      return stateRank(tile) === 2;
    default:
      return true;
  }
}

/**
 * True, if the tile contains every word of the filter: in the user, the team, the task, the submitted item or text,
 * or the judge. Upper and lower case do not matter.
 */
export function matchesFilter(tile: OverviewTile, filter: string | null | undefined): boolean {
  const words = (filter ?? '').toLowerCase().split(/\s+/).filter((word) => word.length > 0);
  if (words.length === 0) {
    return true;
  }
  const text = [tile.user, tile.team, tile.task, tile.item, tile.text, tile.judge, tile.by].filter((part) => !!part).join('\n').toLowerCase();
  return words.every((word) => text.includes(word));
}

/**
 * The tiles as the overview shows them: those that match the filter and the state, in the chosen order. Tiles that
 * are equal in what they are sorted by stay in the order of their arrival (which is the order they come in).
 *
 * @param tiles The tiles in the order of their arrival.
 * @param descending True for the reverse order (for the arrival: the latest first).
 */
export function arrangeTiles(tiles: OverviewTile[], sort: OverviewSort, descending: boolean, filter: string | null | undefined, state: OverviewState): OverviewTile[] {
  const shown = tiles.map((tile, index) => ({ tile, index })).filter(({ tile }) => isOfState(tile, state) && matchesFilter(tile, filter));
  const direction = descending ? -1 : 1;
  if (sort === 'arrival') {
    return (descending ? shown.reverse() : shown).map(({ tile }) => tile);
  }
  shown.sort((a, b) => direction * compareBy(sort, a.tile, b.tile) || a.index - b.index);
  return shown.map(({ tile }) => tile);
}
