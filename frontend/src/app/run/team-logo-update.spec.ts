import { describeLogoUpdate } from './team-logo-update';

describe('What is said after the logos of the teams of an evaluation have been updated', () => {
  const base = { templateId: 't1', templateName: 'VBS 2027' };

  describe('the status message', () => {
    it('names the teams that have received another logo', () => {
      const report = describeLogoUpdate({ ...base, updated: ['vibro', 'visione', 'divexplore'], unchanged: ['a', 'b'] });
      expect(report.changed).toBeTrue();
      expect(report.status).toBe('Logos updated for these 3 teams: vibro, visione, divexplore.');
      expect(report.notes[0]).toBe("Taken from template 'VBS 2027'. The logos of the other 2 teams were up to date.");
      expect(report.notes).toContain('Viewers that are open show the new logos once their page is loaded again.');
    });

    it('is in the singular for one team', () => {
      const report = describeLogoUpdate({ ...base, updated: ['vibro'], unchanged: ['a'] });
      expect(report.status).toBe('Logos updated for this team: vibro.');
      expect(report.notes[0]).toBe("Taken from template 'VBS 2027'. The logos of the other 1 team were up to date.");
    });

    it('says that there are no new logos when every logo is the one of the template', () => {
      const report = describeLogoUpdate({ ...base, unchanged: ['a', 'b', 'c'] });
      expect(report.changed).toBeFalse();
      expect(report.status).toBe("There are no new logos: the teams have the logos of template 'VBS 2027'.");
      expect(report.notes).toEqual([]);
      expect(report.warning).toBeNull();
      expect(report.differences).toEqual([]);
      expect(report.advice).toBeNull();
    });

    it('says so when no team has a logo at all, and lists the teams without one', () => {
      const report = describeLogoUpdate({ ...base, withoutLogo: ['a', 'b'] });
      expect(report.status).toBe("There are no new logos: no team has a logo in template 'VBS 2027'.");
      expect(report.notes).toEqual(['Still without a logo (2 teams): a, b.']);
    });

    it('lists the teams that still have no logo next to those that have a new one', () => {
      const report = describeLogoUpdate({ ...base, updated: ['a'], withoutLogo: ['z'] });
      expect(report.notes[0]).toBe("Taken from template 'VBS 2027'. No other team had a logo to compare.");
      expect(report.notes[report.notes.length - 1]).toBe('Still without a logo (1 team): z.');
    });

    it('says when none of the teams of the evaluation is in the template', () => {
      const report = describeLogoUpdate({ ...base, onlyInEvaluation: ['a'], onlyInTemplate: ['b'] });
      expect(report.changed).toBeFalse();
      expect(report.status).toBe("No logo has been updated: none of the teams of this evaluation is in template 'VBS 2027'.");
    });
  });

  describe('the warning', () => {
    it('is there when the template has other teams than the evaluation, and says which', () => {
      const report = describeLogoUpdate({ ...base, updated: ['a'], unchanged: ['b'], onlyInEvaluation: ['old'], onlyInTemplate: ['new1', 'new2'] });
      expect(report.warning).toBe("The teams of template 'VBS 2027' are not the teams of this evaluation anymore.");
      expect(report.differences).toEqual([
        'Not in the template (anymore): old. Its logo has not been touched.',
        'Only in the template, not in this evaluation: new1, new2.',
      ]);
      expect(report.advice).toContain('create a new evaluation from the template');
    });

    it('is there when a team has another name in the template', () => {
      const report = describeLogoUpdate({ ...base, updated: ['vibro'], renamed: [{ from: 'vibro', to: 'VIBRO' }] });
      expect(report.warning).not.toBeNull();
      expect(report.differences).toEqual(['Another name in the template: vibro → VIBRO. The logo of this team is taken over all the same; its name in this evaluation stays.']);
      const two = describeLogoUpdate({ ...base, renamed: [{ from: 'a', to: 'A' }, { from: 'b', to: 'b2' }], unchanged: ['a', 'b'] });
      expect(two.differences).toEqual(['Another name in the template: a → A, b → b2. The logos of these teams are taken over all the same; their names in this evaluation stay.']);
    });

    it('is there when a team has other members in the template', () => {
      const report = describeLogoUpdate({ ...base, unchanged: ['a'], membersChanged: ['a'] });
      expect(report.warning).not.toBeNull();
      expect(report.differences).toEqual(['Other members in the template: a.']);
      expect(report.status).toBe("There are no new logos: the teams have the logos of template 'VBS 2027'.");
    });

    it('speaks of several teams that the template no longer has in the plural', () => {
      const report = describeLogoUpdate({ ...base, onlyInEvaluation: ['x', 'y'], unchanged: ['a'] });
      expect(report.differences).toEqual(['Not in the template (anymore): x, y. Their logos have not been touched.']);
    });

    it('is not there when the teams are the same', () => {
      expect(describeLogoUpdate({ ...base, updated: ['a'], unchanged: ['b'], withoutLogo: ['c'] }).warning).toBeNull();
    });
  });

  it('copes with an answer in which the lists without an entry are missing, or that has no name of the template', () => {
    const report = describeLogoUpdate({ updated: ['a'] });
    expect(report.status).toBe('Logos updated for this team: a.');
    expect(report.notes[0]).toBe('Taken from the evaluation template. No other team had a logo to compare.');
    expect(report.warning).toBeNull();
    expect(describeLogoUpdate({} as any).status).toContain('No logo has been updated');
  });
});
