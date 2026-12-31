import { arrangeTiles, isOfState, matchesFilter, OVERVIEW_SORTS, OVERVIEW_STATES, stateRank } from './judgement-overview-arrange';
import { OverviewTile } from './judgement-replay';

describe('sorting and filtering the judgement overview', () => {
  function tile(id: string, overrides: Partial<OverviewTile> = {}): OverviewTile {
    return { id, user: 'aurora1', team: 'aurora', task: 'avs-1', item: 'v_00010', start: 1000, end: 3000, waiting: 5000, ...overrides };
  }

  /** In the order of their arrival. */
  const tiles: OverviewTile[] = [
    tile('a', { user: 'comet2', team: 'comet', item: 'v_00100', start: 8000, end: 9000 }),
    tile('b', { user: 'aurora1', team: 'aurora', item: 'v_00009', start: 2000, end: 4000, judge: 'judge2', judgeFor: 1000 }),
    tile('c', { user: 'Borealis1', team: 'borealis', item: 'v_00100', start: 1000, end: 2000, verdict: 'CORRECT', how: 'VERDICT', by: 'judge1', resolvedFor: 500 }),
    tile('d', { user: 'aurora2', team: 'aurora', item: null, start: null, end: null, text: 'a red car', task: 'qa-1' }),
    tile('e', { user: 'comet1', team: 'comet', item: 'v_00100', start: 1000, end: 1500, judge: 'judge1', judgeFor: 200 }),
    tile('f', { user: 'aurora1', team: 'aurora', item: 'V_00020', start: 0, end: 500 }),
  ];
  const ids = (list: OverviewTile[]) => list.map((t) => t.id).join('');

  it('offers the orders and the states by name', () => {
    expect(OVERVIEW_SORTS.map((s) => s.label)).toEqual(['Arrival', 'Submitted item', 'User', 'Team', 'Task', 'State', 'Judge']);
    expect(OVERVIEW_STATES.map((s) => s.label)).toEqual(['All', 'Waiting for a judge', 'With a judge', 'With a verdict']);
  });

  it('keeps the order of arrival unless told otherwise; reversed, the latest comes first', () => {
    expect(ids(arrangeTiles(tiles, 'arrival', false, '', 'all'))).toBe('abcdef');
    expect(ids(arrangeTiles(tiles, 'arrival', true, '', 'all'))).toBe('fedcba');
    /* The list that is handed in stays as it is. */
    expect(ids(tiles)).toBe('abcdef');
  });

  it('sorts by the submitted item: by its name as people read it, then by the start of the segment; texts last', () => {
    /* v_00009 < V_00020 < v_00100 (three of them, by start and then by end); the text comes last. */
    expect(ids(arrangeTiles(tiles, 'item', false, '', 'all'))).toBe('bfecad');
    expect(ids(arrangeTiles(tiles, 'item', true, '', 'all'))).toBe('dacefb');
  });

  it('sorts by user, team, task, state and judge; what is equal stays in the order of arrival', () => {
    expect(ids(arrangeTiles(tiles, 'user', false, '', 'all'))).toBe('bfdcea');
    expect(ids(arrangeTiles(tiles, 'team', false, '', 'all'))).toBe('bfdcea');
    expect(ids(arrangeTiles(tiles, 'task', false, '', 'all'))).toBe('abcefd');
    /* Waiting for a judge, then with a judge, then with a verdict. */
    expect(ids(arrangeTiles(tiles, 'state', false, '', 'all'))).toBe('adfbec');
    expect(ids(arrangeTiles(tiles, 'state', true, '', 'all'))).toBe('cbeadf');
    /* judge1 (who has rated one and is looking at another), judge2, then those without a judge. */
    expect(ids(arrangeTiles(tiles, 'judge', false, '', 'all'))).toBe('cebadf');
  });

  it('filters by what is on a tile: every word has to be there, whatever the case', () => {
    expect(ids(arrangeTiles(tiles, 'arrival', false, 'v_00100', 'all'))).toBe('ace');
    expect(ids(arrangeTiles(tiles, 'arrival', false, 'AURORA', 'all'))).toBe('bdf');
    expect(ids(arrangeTiles(tiles, 'arrival', false, '  comet   v_00100 ', 'all'))).toBe('ae');
    expect(ids(arrangeTiles(tiles, 'arrival', false, 'red car', 'all'))).toBe('d');
    expect(ids(arrangeTiles(tiles, 'arrival', false, 'judge1', 'all'))).toBe('ce');
    expect(ids(arrangeTiles(tiles, 'arrival', false, 'qa-1', 'all'))).toBe('d');
    expect(ids(arrangeTiles(tiles, 'arrival', false, 'nothing like this', 'all'))).toBe('');
    expect(matchesFilter(tiles[0], null)).toBeTrue();
    expect(matchesFilter(tiles[0], '   ')).toBeTrue();
  });

  it('filters by the state of a submission, together with the text and the order', () => {
    expect(tiles.map(stateRank)).toEqual([0, 1, 2, 0, 1, 0]);
    expect(ids(arrangeTiles(tiles, 'arrival', false, '', 'waiting'))).toBe('adf');
    expect(ids(arrangeTiles(tiles, 'arrival', false, '', 'judge'))).toBe('be');
    expect(ids(arrangeTiles(tiles, 'arrival', false, '', 'verdict'))).toBe('c');
    expect(ids(arrangeTiles(tiles, 'item', false, 'v_00100', 'judge'))).toBe('e');
    expect(ids(arrangeTiles(tiles, 'item', true, 'aurora', 'waiting'))).toBe('df');
    expect(isOfState(tiles[2], 'all')).toBeTrue();
  });

  it('copes with nothing', () => {
    expect(arrangeTiles([], 'item', false, 'x', 'waiting')).toEqual([]);
    expect(ids(arrangeTiles([tile('x', { item: undefined, text: undefined, user: undefined as any })], 'user', false, '', 'all'))).toBe('x');
  });
});
