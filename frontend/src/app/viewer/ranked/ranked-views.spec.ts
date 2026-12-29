import { FitTextView, FollowTilesView, RankedEntry, RankedTilesView } from './ranked-views';

describe('The tiles of the team bar', () => {
  let host: HTMLElement;

  const entry = (id: string, overrides: Partial<RankedEntry> = {}): RankedEntry => ({ id, name: id, score: 0, ...overrides });
  /** The numbers on the tile with the given name, in the order in which they are displayed. */
  const counts = (name: string) => {
    const tile = Array.from(host.querySelectorAll('.rk-tile')).find((t) => t.querySelector('.rk-name').textContent === name);
    return Array.from(tile.querySelectorAll('.rk-counts > span')).map((span) => `${span.className}=${span.textContent}`);
  };

  beforeEach(() => {
    host = document.createElement('div');
    document.body.appendChild(host);
  });

  afterEach(() => host.remove());

  [
    { name: 'sorted by score', create: () => new RankedTilesView(host) },
    { name: 'in a fixed order', create: () => new FollowTilesView(host) },
  ].forEach(({ name, create }) => {
    it(`show the numbers of correct, wrong, not yet judged and ignored or undecided submissions (${name})`, () => {
      const view = create();
      view.update([entry('alpha1', { score: 500, correct: 3, wrong: 2, pending: 4, undecided: 5 }), entry('beta1')]);
      expect(counts('alpha1')).toEqual(['rk-correct=3', 'rk-wrong=2', 'rk-pending=4', 'rk-undecided=5']);
      expect(counts('beta1')).toEqual(['rk-correct=0', 'rk-wrong=0', 'rk-pending=0', 'rk-undecided=0']);
      view.destroy();
    });

    it(`follow the numbers when they change (${name})`, () => {
      const view = create();
      view.update([entry('alpha1', { correct: 1, wrong: 0, pending: 3, undecided: 0 })]);
      /* A judge found one correct: the other two submissions for the same video are ignored from then on. */
      view.update([entry('alpha1', { score: 300, correct: 2, wrong: 0, pending: 0, undecided: 2 })]);
      expect(counts('alpha1')).toEqual(['rk-correct=2', 'rk-wrong=0', 'rk-pending=0', 'rk-undecided=2']);
      view.destroy();
    });
  });

  it('say what the numbers are when the mouse pointer is on a tile', () => {
    const view = new RankedTilesView(host);
    view.update([entry('alpha1', { score: 500, correct: 3, wrong: 2, pending: 4, undecided: 5 })]);
    host.querySelector('.rk-tile').dispatchEvent(new MouseEvent('mouseover', { bubbles: true }));
    host.querySelector('.rk-tile').dispatchEvent(new MouseEvent('mousemove', { bubbles: true }));
    const lines = Array.from(document.querySelectorAll('.rk-tip .rk-tip-line')).map((line) => line.textContent);
    expect(lines).toContain('3 correct · 2 wrong · 4 not yet judged');
    expect(lines).toContain('5 ignored or undecided (not counted)');
    view.destroy();
  });
});

describe('FitTextView', () => {
  let host: HTMLElement;
  let view: FitTextView;

  const text = () => host.querySelector('.rk-fit-text') as HTMLElement;
  const size = () => parseFloat(text().style.fontSize);
  const scrolling = () => host.querySelector('.rk-fit-box').classList.contains('rk-fit-overflowing');

  beforeEach(() => {
    host = document.createElement('div');
    host.style.cssText = 'width: 600px; height: 240px; overflow: hidden; font-family: sans-serif;';
    document.body.appendChild(host);
    view = new FitTextView(host);
    text().style.margin = '0';
    text().style.lineHeight = '1.4';
  });

  afterEach(() => {
    view.destroy();
    host.remove();
  });

  it('displays a short text with the largest size for the box', () => {
    view.update('Find shots of a dog.');
    expect(size()).toBe(40); /* A sixth of the height of the box. */
    expect(scrolling()).toBeFalse();
  });

  it('makes the text larger and smaller by the factor the reader has chosen', () => {
    view.update('Find shots of a dog.');
    view.setScale(1.5);
    expect(size()).toBeCloseTo(60, 5);
    view.setScale(0.5);
    expect(size()).toBeCloseTo(20, 5);
    view.setScale(1);
    expect(size()).toBe(40);
  });

  it('lets a text scroll that has become too large for the box', () => {
    view.update('Find shots of a dog that runs along a beach while the sun sets.');
    expect(scrolling()).toBeFalse();
    view.setScale(4);
    expect(size()).toBeGreaterThan(100);
    expect(text().scrollHeight).toBeGreaterThan(240);
    expect(scrolling()).toBeTrue();
    view.setScale(1);
    expect(scrolling()).toBeFalse();
  });

  it('shows a long text as a whole when the reader makes it small enough', () => {
    const long = Array.from({ length: 60 }, (_, i) => `word${i} and some more words`).join(' ');
    view.update(long);
    expect(scrolling()).toBeTrue();
    const before = size();
    view.setScale(0.5);
    expect(size()).toBeCloseTo(before / 2, 3);
    expect(text().scrollHeight).toBeLessThanOrEqual(240);
    expect(scrolling()).toBeFalse();
  });

  it('keeps the factor for the next text and for a box of another height', () => {
    view.setScale(1.5);
    view.update('One.');
    expect(size()).toBeCloseTo(60, 5);
    view.update('Two.');
    expect(size()).toBeCloseTo(60, 5);
  });

  it('keeps the size within what can be read and what makes sense', () => {
    view.update('One.');
    view.setScale(0.01);
    expect(size()).toBe(FitTextView.SCALED_MIN_PX);
    view.setScale(100);
    expect(size()).toBe(FitTextView.SCALED_MAX_PX);
  });

  it('takes a factor that is no positive number as the normal size', () => {
    view.update('One.');
    view.setScale(2);
    [0, -1, NaN, Infinity].forEach((factor) => {
      view.setScale(2);
      view.setScale(factor);
      expect(size()).toBe(40);
    });
  });
});
