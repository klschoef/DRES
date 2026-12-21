import { findTeamLogo, TeamLogo } from "./team-logo-zip";

/**
 * The logic of the bulk import of teams from a CSV file, independent of the dialog: reading the CSV text, working
 * out what happens to every team (planBulkImport) and changing the teams of a template (applyBulkImport).
 *
 * The CSV file is authoritative: a team of the template with the same name is replaced, and a user listed for a
 * team is moved to that team, if the user is a member of another team of the template.
 */

/** A user of DRES, as far as the import is concerned. */
export interface PlanUser {
  id?: string;
  username?: string;
  role?: string;
}

/** A team of an evaluation template, as far as the import is concerned. */
export interface PlanTeam {
  id?: string;
  name?: string;
  color?: string;
  users?: PlanUser[];
  logoData?: string;
}

/** A line of the CSV file and what happens to its team. */
export interface BulkRow {
  /** Name of the team. */
  name: string;
  /** The usernames given for the team (or the name of the team, if none are given). */
  usernames: string[];
  /** The users that will be the members of the team. */
  users: PlanUser[];
  /** True, if none of the given users can be assigned and the existing team therefore keeps its members. */
  keepsUsers: boolean;
  /** The colour given for the team, or null. */
  color: string | null;
  /** Path of the logo in the ZIP file that is used for the team, or null. */
  logoFile: string | null;
  /** The logo as data URL, or null. */
  logoData: string | null;
  /** The team of the template with the same name, which will be replaced, or null for a new team. */
  existing: PlanTeam | null;
  /** What is wrong with the line. */
  problems: string[];
  /** What else happens because of the line (e.g., a user is moved from another team). */
  notes: string[];
  /** True, if the line cannot be imported at all. */
  skip: boolean;
}

/** The result of planBulkImport(). */
export interface BulkPlan {
  rows: BulkRow[];
  /** Folders of the ZIP file with a logo that no team uses. */
  unusedLogos: string[];
}

/** A team to add to a template (existing is null) or to replace an existing team of the template with. */
export interface BulkResult {
  team: PlanTeam;
  existing: PlanTeam | null;
  /** IDs of the users the CSV file assigns to the team. They are removed from all other teams of the template. */
  assignedUserIds: string[];
}

/**
 * Splits CSV text into lines and cells. Empty lines and lines starting with '#' are ignored. The cells of a line
 * are separated by comma, semicolon or tab, whichever occurs most often in the first line; cells can be quoted.
 */
export function parseCsv(text: string): string[][] {
  const lines = (text ?? '')
    .replace(/^\uFEFF/, '')
    .split(/\r\n|\n|\r/)
    .filter((line) => line.trim().length > 0 && !line.trim().startsWith('#'));
  if (lines.length === 0) {
    return [];
  }
  let delimiter = ',';
  let most = 0;
  for (const candidate of [',', ';', '\t']) {
    const count = lines[0].split(candidate).length - 1;
    if (count > most) {
      most = count;
      delimiter = candidate;
    }
  }
  return lines.map((line) => splitLine(line, delimiter));
}

/** Splits a line of a CSV file into its (trimmed) cells. */
function splitLine(line: string, delimiter: string): string[] {
  const cells: string[] = [];
  let cell = '';
  let quoted = false;
  for (let i = 0; i < line.length; i++) {
    const c = line.charAt(i);
    if (quoted) {
      if (c === '"' && line.charAt(i + 1) === '"') {
        cell += '"';
        i++;
      } else if (c === '"') {
        quoted = false;
      } else {
        cell += c;
      }
    } else if (c === '"') {
      quoted = true;
    } else if (c === delimiter) {
      cells.push(cell.trim());
      cell = '';
    } else {
      cell += c;
    }
  }
  cells.push(cell.trim());
  return cells;
}

/**
 * Finds the columns of the CSV file by its header line. A line is a header line, if one of its cells names the
 * team column ("team", "teamname", "team name" or "name").
 *
 * @return The indices of the columns (-1 for a missing one), or null, if the line is not a header line.
 */
function columnsOf(line: string[]): { team: number; users: number; color: number } | null {
  const header = line.map((cell) => cell.toLowerCase().replace(/[\s_\-()]/g, ''));
  const users = header.findIndex((cell) => cell.includes('user') || cell.includes('member'));
  const team = header.findIndex((cell, index) => index !== users && (cell.startsWith('team') || cell === 'name'));
  if (team < 0) {
    return null;
  }
  return { team: team, users: users, color: header.findIndex((cell) => cell.startsWith('colo')) };
}

/**
 * Works out what the import of the given CSV text does.
 *
 * @param csvText The CSV text: one line per team with the columns team, users and color.
 * @param allUsers All users of DRES, or null, if they are not known yet.
 * @param teams The teams of the template.
 * @param logos The logos from the ZIP file by the lower-case name of their folder.
 */
export function planBulkImport(csvText: string, allUsers: PlanUser[] | null, teams: PlanTeam[], logos: Map<string, TeamLogo>): BulkPlan {
  const cells = parseCsv(csvText);
  const users: PlanUser[] = allUsers ?? [];

  /* Columns: by the header line, if there is one, else team, users, color. */
  let columns = { team: 0, users: 1, color: 2 };
  let first = 0;
  const header = cells.length > 0 ? columnsOf(cells[0]) : null;
  if (header != null) {
    columns = header;
    first = 1;
  }
  const cellOf = (line: string[], column: number) => (column > -1 && column < line.length ? line[column] : '');

  /* Names of the teams in the CSV file; the teams of the template with these names are replaced. */
  const names = cells.slice(first).map((line) => cellOf(line, columns.team).toLowerCase());

  /* Members of the teams of the template that are not replaced: user ID to name of the team. */
  const memberOf = new Map<string, string>();
  teams
    .filter((team) => !names.includes((team.name ?? '').toLowerCase()))
    .forEach((team) => (team.users ?? []).forEach((user) => memberOf.set(user.id, team.name)));

  /* Users assigned by an earlier line of the CSV file: user ID to name of the team. */
  const assigned = new Map<string, string>();

  const seen = new Set<string>();
  const usedLogos = new Set<string>();
  const rows: BulkRow[] = [];
  for (const line of cells.slice(first)) {
    const name = cellOf(line, columns.team);
    const key = name.toLowerCase();
    const problems: string[] = [];
    const notes: string[] = [];
    let skip = false;
    if (name.length < 3) {
      problems.push('The name of a team must consist of at least three characters.');
      skip = true;
    } else if (seen.has(key)) {
      problems.push('The team is listed more than once; only the first line is used.');
      skip = true;
    }
    seen.add(key);
    const existing = skip ? null : teams.find((team) => (team.name ?? '').toLowerCase() === key) ?? null;

    /* Users: separated by space, comma, semicolon or |; without users, the user named like the team. */
    let usernames = cellOf(line, columns.users).split(/[\s,;|]+/).filter((username) => username.length > 0);
    if (usernames.length === 0) {
      usernames = [name];
    }
    const members: PlanUser[] = [];
    if (!skip) {
      for (const username of usernames) {
        const user = users.find((u) => u.username === username) ?? users.find((u) => (u.username ?? '').toLowerCase() === username.toLowerCase());
        if (allUsers == null) {
          problems.push('The users of DRES are not loaded yet.');
          break;
        } else if (user == null) {
          problems.push(`There is no user '${username}' in DRES.`);
        } else if (user.role !== 'PARTICIPANT' && user.role !== 'ADMIN') {
          problems.push(`User '${username}' is neither a participant nor an administrator.`);
        } else if (assigned.has(user.id)) {
          if (assigned.get(user.id) !== name) {
            problems.push(`User '${username}' is assigned to team '${assigned.get(user.id)}' by an earlier line.`);
          }
        } else {
          members.push(user);
          assigned.set(user.id, name);
          if (memberOf.has(user.id)) {
            notes.push(`User '${username}' is moved here from team '${memberOf.get(user.id)}'.`);
          }
        }
      }
    }
    const keepsUsers = !skip && members.length === 0 && existing != null && (existing.users ?? []).length > 0;
    if (keepsUsers) {
      problems.push('None of the users can be assigned; the team keeps its current users.');
    } else if (!skip && members.length === 0) {
      problems.push('The team has no users.');
    }

    /* Colour. */
    let color: string | null = cellOf(line, columns.color);
    if (color.length === 0) {
      color = null;
    } else if (!/^#[0-9a-fA-F]{6}$/.test(color)) {
      problems.push(`'${color}' is not a colour like #BF0000; ${existing != null ? 'the team keeps its colour' : 'a colour is chosen automatically'}.`);
      color = null;
    }

    /* Logo: from the folder of the ZIP file that is named like the team. */
    const logo = skip ? null : findTeamLogo(logos, name);
    if (logo != null) {
      usedLogos.add(logo.folder.toLowerCase());
    } else if (!skip && logos.size > 0) {
      problems.push(`The ZIP file has no folder '${name}' with a logo${existing != null ? '; the team keeps its logo' : ''}.`);
    }

    rows.push({
      name: name,
      usernames: usernames,
      users: members,
      keepsUsers: keepsUsers,
      color: color,
      logoFile: logo?.name ?? null,
      logoData: logo?.data ?? null,
      existing: existing,
      problems: problems,
      notes: notes,
      skip: skip,
    });
  }

  const unusedLogos: string[] = [];
  logos.forEach((logo, folder) => {
    if (!usedLogos.has(folder)) {
      unusedLogos.push(logo.folder);
    }
  });
  return { rows: rows, unusedLogos: unusedLogos };
}

/**
 * Changes the teams of a template according to the results of the import: new teams are added, existing teams are
 * replaced, and a user the CSV file assigns to a team is removed from all other teams.
 *
 * @param teams The teams of the template; the array is changed.
 * @param results The teams to add or to replace existing teams with.
 */
export function applyBulkImport(teams: PlanTeam[], results: BulkResult[]): void {
  const owner = new Map<string, PlanTeam>();
  results.forEach((result) => result.assignedUserIds.forEach((id) => owner.set(id, result.team)));

  results.forEach((result) => {
    const index = result.existing != null ? teams.indexOf(result.existing) : -1;
    if (index > -1) {
      teams[index] = result.team;
    } else {
      teams.push(result.team);
    }
  });

  teams.forEach((team) => {
    if (team.users != null && team.users.some((user) => owner.has(user.id) && owner.get(user.id) !== team)) {
      team.users = team.users.filter((user) => !owner.has(user.id) || owner.get(user.id) === team);
    }
  });
}
