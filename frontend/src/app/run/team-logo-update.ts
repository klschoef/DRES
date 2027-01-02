/*
 * What an administrator is told after the logos of the teams of an evaluation have been updated from its evaluation
 * template (the button in the admin view of an evaluation). Kept apart from the component: these are plain texts
 * made from the answer of the server.
 */

/** The answer of the server, as far as it is used here (see ApiLogoUpdate). Lists without an entry may be missing. */
export interface LogoUpdateAnswer {
  templateId?: string;
  templateName?: string;
  updated?: string[] | null;
  unchanged?: string[] | null;
  withoutLogo?: string[] | null;
  onlyInEvaluation?: string[] | null;
  onlyInTemplate?: string[] | null;
  renamed?: { from: string; to: string }[] | null;
  membersChanged?: string[] | null;
}

/** What is shown after an update of the logos. */
export interface LogoUpdateReport {
  /** True, if at least one team has received another logo. */
  changed: boolean;
  /** The status message: which teams have received another logo, or that there was none to take over. */
  status: string;
  /** What else there is to know: the template, the teams that still have no logo, what open viewers need. */
  notes: string[];
  /** What the warning begins with; null, if the teams of the template are those of the evaluation. */
  warning: string | null;
  /** The differences between the teams of the template and those of the evaluation, one per entry. */
  differences: string[];
  /** What the warning ends with: what these differences mean for the evaluation. */
  advice: string | null;
}

function teams(count: number): string {
  return count === 1 ? '1 team' : `${count} teams`;
}

/**
 * Puts the answer of the server into words.
 *
 * @param answer The answer of the server to the request to update the logos.
 */
export function describeLogoUpdate(answer: LogoUpdateAnswer): LogoUpdateReport {
  const updated = answer?.updated ?? [];
  const unchanged = answer?.unchanged ?? [];
  const without = answer?.withoutLogo ?? [];
  const onlyHere = answer?.onlyInEvaluation ?? [];
  const onlyThere = answer?.onlyInTemplate ?? [];
  const renamed = answer?.renamed ?? [];
  const members = answer?.membersChanged ?? [];
  const template = answer?.templateName ? `template '${answer.templateName}'` : 'the evaluation template';

  let status: string;
  if (updated.length > 0) {
    status = `Logos updated for ${updated.length === 1 ? 'this team' : `these ${updated.length} teams`}: ${updated.join(', ')}.`;
  } else if (unchanged.length + without.length === 0) {
    status = `No logo has been updated: none of the teams of this evaluation is in ${template}.`;
  } else {
    status = `There are no new logos: ${unchanged.length === 0 ? 'no team has a logo in' : 'the teams have the logos of'} ${template}.`;
  }

  const notes: string[] = [];
  if (updated.length > 0) {
    notes.push(`Taken from ${template}. ${unchanged.length === 0 ? 'No other team had a logo to compare.' : `The logos of the other ${teams(unchanged.length)} were up to date.`}`);
    notes.push('Viewers that are open show the new logos once their page is loaded again.');
  }
  if (without.length > 0) {
    notes.push(`Still without a logo (${teams(without.length)}): ${without.join(', ')}.`);
  }

  const differences: string[] = [];
  if (renamed.length > 0) {
    differences.push(
      `Another name in the template: ${renamed.map((r) => `${r.from} → ${r.to}`).join(', ')}. ` +
        (renamed.length === 1
          ? 'The logo of this team is taken over all the same; its name in this evaluation stays.'
          : 'The logos of these teams are taken over all the same; their names in this evaluation stay.')
    );
  }
  if (onlyHere.length > 0) {
    differences.push(`Not in the template (anymore): ${onlyHere.join(', ')}. ${onlyHere.length === 1 ? 'Its logo has' : 'Their logos have'} not been touched.`);
  }
  if (onlyThere.length > 0) {
    differences.push(`Only in the template, not in this evaluation: ${onlyThere.join(', ')}.`);
  }
  if (members.length > 0) {
    differences.push(`Other members in the template: ${members.join(', ')}.`);
  }
  const differ = differences.length > 0;

  return {
    changed: updated.length > 0,
    status,
    notes,
    warning: differ ? `The teams of ${template} are not the teams of this evaluation anymore.` : null,
    differences,
    advice: differ
      ? 'An evaluation keeps the teams, names and members it was created with; only logos are taken over. For the other changes to take effect, create a new evaluation from the template.'
      : null,
  };
}
