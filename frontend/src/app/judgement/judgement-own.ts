import { ApiAnswer, ApiOwnJudgement, ApiVerdictStatus } from '../../../openapi';

/**
 * What the page of a judge's own verdicts says and shows about a verdict; see JudgementOwnComponent.
 */

/** How the verdicts are named, marked and coloured: as the buttons of the judge view and its flash. */
export const OWN_VERDICTS: { [verdict: string]: { word: string; symbol: string; style: string } } = {
  CORRECT: { word: 'Right', symbol: '✓', style: 'correct' },
  WRONG: { word: 'Wrong', symbol: '✗', style: 'wrong' },
  UNDECIDABLE: { word: 'Unclear', symbol: '?', style: 'unclear' },
  INDETERMINATE: { word: 'Not judged', symbol: '…', style: 'pending' },
};

/** The word for the given verdict. */
export function verdictWord(verdict: ApiVerdictStatus | string | null | undefined): string {
  return OWN_VERDICTS[verdict as string]?.word ?? String(verdict ?? '');
}

/** The name of the style (colour) of the given verdict. */
export function verdictStyle(verdict: ApiVerdictStatus | string | null | undefined): string {
  return OWN_VERDICTS[verdict as string]?.style ?? 'pending';
}

/** A time within a video in minutes and seconds, with tenths of a second if it has any: 1:05 or 0:01.4. */
export function formatMoment(milliseconds: number): string {
  const total = Math.max(0, Math.round((milliseconds ?? 0) / 100));
  const minutes = Math.floor(total / 600);
  const seconds = Math.floor((total % 600) / 10);
  const tenths = total % 10;
  return `${minutes}:${String(seconds).padStart(2, '0')}${tenths > 0 ? '.' + tenths : ''}`;
}

/** What was submitted, in a line: the video with its segment, the media item, or the text. */
export function describeAnswer(answer: ApiAnswer | null | undefined): string {
  if (answer == null) {
    return 'Empty submission';
  }
  if (answer.item != null) {
    const name = answer.item.name ?? 'Media item';
    if (answer.start != null && answer.end != null) {
      return `${name} · ${formatMoment(answer.start)} – ${formatMoment(answer.end)}`;
    }
    return name;
  }
  const text = (answer.text ?? '').trim();
  return text.length > 0 ? text : 'Empty submission';
}

/**
 * The path of the preview picture of an answer below the API: the frame in the middle of its segment, or the
 * picture of its media item. Null for an answer without a media item (a text).
 */
export function previewPath(answer: ApiAnswer | null | undefined): string | null {
  const id = answer?.item?.mediaItemId;
  if (id == null) {
    return null;
  }
  if (answer.start != null && answer.end != null) {
    return `/preview/${id}/${Math.max(0, Math.round((answer.start + answer.end) / 2))}`;
  }
  return `/preview/${id}`;
}

/**
 * True, if a picture of the given size is the one the server sends while the preview is still being made (an
 * hourglass of 57 by 100 pixels; a preview is far larger). The picture is then asked for again a moment later.
 */
export function isWaitingPicture(width: number, height: number): boolean {
  return width === 57 && height === 100;
}

/** The time of day at which a verdict was given, for a verdict given so many milliseconds before the given moment. */
export function clockOf(ago: number, now: number): string {
  const date = new Date(now - Math.max(0, ago ?? 0));
  const two = (value: number) => String(value).padStart(2, '0');
  return `${two(date.getHours())}:${two(date.getMinutes())}:${two(date.getSeconds())}`;
}

/** How many other submissions have their verdict from a judgement, in words; null if none. */
export function othersNote(others: number | null | undefined): string | null {
  const n = Math.max(0, Math.round(others ?? 0)) || 0;
  return n === 0 ? null : `+ ${n} other submission${n === 1 ? '' : 's'} with this verdict`;
}

/** What somebody else has done to a verdict of the judge since; null if nothing. */
export function changedNote(entry: Pick<ApiOwnJudgement, 'verdict' | 'current'>): string | null {
  if (entry.current === entry.verdict) {
    return null;
  }
  return `An administrator has changed it: now ${verdictWord(entry.current).toLowerCase()}`;
}

/**
 * What the change of a verdict has done, in a sentence for the judge.
 *
 * @param verdict The new verdict.
 * @param same How many other submissions have followed the change (the same segment, or one that overlaps enough).
 * @param ignored How many submissions a rule ignores now because of the new verdict.
 * @param returned How many submissions a rule had ignored because of the old verdict and are back in the queue.
 */
export function changeNote(verdict: ApiVerdictStatus | string, same?: number | null, ignored?: number | null, returned?: number | null): string {
  const count = (value: number | null | undefined) => Math.max(0, Math.round(value ?? 0)) || 0;
  const plural = (n: number) => `${n} other submission${n === 1 ? '' : 's'}`;
  const parts: string[] = [];
  if (count(same) > 0) {
    parts.push(`${plural(count(same))} followed`);
  }
  if (count(ignored) > 0) {
    parts.push(`${plural(count(ignored))} ${count(ignored) === 1 ? 'is' : 'are'} ignored now by a rule`);
  }
  if (count(returned) > 0) {
    parts.push(`${plural(count(returned))} that a rule had ignored ${count(returned) === 1 ? 'is' : 'are'} back in the queue`);
  }
  const head = `Your verdict is now: ${verdictWord(verdict).toLowerCase()}.`;
  return parts.length === 0 ? head : `${head} ${parts.join('; ').replace(/^./, (c) => c.toUpperCase())}.`;
}
