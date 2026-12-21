import { Component, NgZone } from "@angular/core";
import { MatDialogRef } from "@angular/material/dialog";
import { ApiTeam, ApiUser, UserService } from "../../../../../../openapi";
import { TemplateBuilderService } from "../../template-builder.service";
import { findTeamLogo, readTeamLogos, TeamLogo } from "./team-logo-zip";

/** A line of the CSV file, as it is displayed in the preview of the dialog. */
export interface TeamBulkImportRow {
  /** Name of the team. */
  name: string;
  /** The usernames given for the team (or the name of the team, if none are given). */
  usernames: string[];
  /** The users that will be assigned to the team. */
  users: ApiUser[];
  /** The colour given for the team, or null. */
  color: string | null;
  /** Path of the logo in the ZIP file that is used for the team, or null. */
  logoFile: string | null;
  /** The logo as data URL, or null. */
  logoData: string | null;
  /** The team of the template with the same name, which will be updated, or null for a new team. */
  existing: ApiTeam | null;
  /** What is wrong with the line. */
  problems: string[];
  /** True, if the line cannot be imported at all. */
  skip: boolean;
}

/** A team to add to the template (existing is null) or to replace an existing team of the template with. */
export interface TeamBulkImportResult {
  team: ApiTeam;
  existing: ApiTeam | null;
}

/**
 * Dialog to add many teams to an evaluation template at once, from a CSV file and a ZIP file with logos.
 *
 * CSV format: one line per team with the columns team, users and color; see the description in the dialog.
 * ZIP file: one folder per team, named like the team, with the logo of the team in it.
 */
@Component({
    selector: 'app-team-bulk-import-dialog',
    templateUrl: './team-bulk-import-dialog.component.html',
    styleUrls: ['./team-bulk-import-dialog.component.scss'],
    standalone: false
})
export class TeamBulkImportDialogComponent {

  /** Example shown in the dialog. */
  readonly example = 'team,users,color\nprakvit1,prakvit1,#5FBF00\nprakvit2,prakvit2,\nvibro,vibro1 vibro2,#0085BF';

  /** Example of the content of the ZIP file shown in the dialog. */
  readonly zipExample = 'logos.zip\n  prakvit1/logo.png\n  prakvit2/logo.png\n  vibro/vibro-logo.jpg';

  /** Colours for teams without a colour in the CSV file (same palette as in the dialog for a single team). */
  private static readonly PALETTE = [
    '#BF0000', '#BF3900', '#BF7200', '#BFAC00', '#99BF00', '#5FBF00', '#26BF00', '#00BF13', '#00BF4C', '#00BF85',
    '#00BFBF', '#0085BF', '#004CBF', '#0013BF', '#2600BF', '#5F00BF', '#9800BF', '#BF00AC', '#BF0072',
  ];

  /** The CSV text, from the selected file or typed into the text area. */
  csvText = '';

  /** The lines of the CSV text, as displayed in the preview. */
  rows: TeamBulkImportRow[] = [];

  /** Number of lines that will be imported. */
  importCount = 0;

  /** Name of the selected ZIP file with the logos, or null. */
  zipName: string | null = null;

  /** Number of logos found in the ZIP file. */
  logoCount = 0;

  /** What is wrong with the selected ZIP file, or null. */
  zipProblem: string | null = null;

  /** Folders of the ZIP file with a logo that no team uses. */
  unusedLogos: string[] = [];

  /** All users of DRES; null until they are loaded. */
  private allUsers: ApiUser[] | null = null;

  /** The logos of the selected ZIP file by the lower-case name of their folder. */
  private logos = new Map<string, TeamLogo>();

  constructor(
    private dialogRef: MatDialogRef<TeamBulkImportDialogComponent>,
    private userService: UserService,
    private builder: TemplateBuilderService,
    private zone: NgZone
  ) {
    this.userService.getApiV2UserList().subscribe((users) => {
      this.allUsers = users;
      this.refresh();
    });
  }

  /**
   * Splits CSV text into lines and cells. Empty lines and lines starting with '#' are ignored. The cells of a line
   * are separated by comma, semicolon or tab, whichever occurs most often in the first line; cells can be quoted.
   */
  static parseCsv(text: string): string[][] {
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
    return lines.map((line) => TeamBulkImportDialogComponent.splitLine(line, delimiter));
  }

  /** Splits a line of a CSV file into its (trimmed) cells. */
  private static splitLine(line: string, delimiter: string): string[] {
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
   * Reads the selected CSV file into the text area.
   */
  processCsv(event: Event): void {
    const input = event.target as HTMLInputElement;
    const file = input.files != null && input.files.length > 0 ? input.files[0] : null;
    if (file == null) {
      return;
    }
    const reader = new FileReader();
    reader.onload = () => {
      this.csvText = reader.result as string;
      this.refresh();
    };
    reader.readAsText(file);
    input.value = '';
  }

  /**
   * Takes over text typed or pasted into the text area.
   */
  onCsvInput(text: string): void {
    this.csvText = text;
    this.refresh();
  }

  /**
   * Reads the logos from the selected ZIP file: for every folder, the first image in it (by name) is the logo of
   * the team named like the folder. A ZIP file selected earlier is replaced.
   */
  processZip(event: Event): void {
    const input = event.target as HTMLInputElement;
    const file = input.files != null && input.files.length > 0 ? input.files[0] : null;
    input.value = '';
    if (file == null) {
      return;
    }
    this.zipName = file.name;
    this.zipProblem = null;
    this.logos = new Map<string, TeamLogo>();
    this.logoCount = 0;
    this.refresh();
    /* The results are applied inside the Angular zone, so that the dialog is updated when reading has finished. */
    readTeamLogos(file)
      .then((logos) => {
        this.zone.run(() => {
          this.logos = logos;
          this.logoCount = this.logos.size;
          if (this.logoCount === 0) {
            this.zipProblem = 'The ZIP file contains no folder with an image in it.';
          }
          this.refresh();
        });
      })
      .catch((error) => {
        this.zone.run(() => {
          this.zipProblem = error?.message ?? 'The ZIP file cannot be read.';
          this.refresh();
        });
      });
  }

  /**
   * Closes the dialog without adding teams.
   */
  close(): void {
    this.dialogRef.close(null);
  }

  /**
   * Closes the dialog and returns the teams to add to or to update in the template.
   */
  save(): void {
    const palette = TeamBulkImportDialogComponent.PALETTE;
    const result: TeamBulkImportResult[] = this.rows
      .filter((row) => !row.skip)
      .map((row, index) => {
        const existing = row.existing;
        const team = {
          id: existing?.id,
          name: existing?.name ?? row.name,
          color: row.color ?? existing?.color ?? palette[index % palette.length],
          /* An existing team keeps its users, if none of the users in the CSV file can be assigned. */
          users: row.users.length > 0 || existing == null ? row.users : existing.users,
          logoData: row.logoData ?? existing?.logoData,
        } as ApiTeam;
        return { team: team, existing: existing } as TeamBulkImportResult;
      });
    this.dialogRef.close(result);
  }

  /**
   * Builds the preview from the CSV text, the users of DRES, the selected logos and the teams of the template.
   */
  private refresh(): void {
    const cells = TeamBulkImportDialogComponent.parseCsv(this.csvText);
    const teams: ApiTeam[] = this.builder.getTemplate()?.teams ?? [];
    const users: ApiUser[] = this.allUsers ?? [];

    /* Columns: by the header line, if there is one, else team, users, color. */
    let columns = { team: 0, users: 1, color: 2 };
    let first = 0;
    if (cells.length > 0) {
      const header = cells[0].map((cell) => cell.toLowerCase());
      const team = header.findIndex((cell) => cell === 'team' || cell === 'name' || cell === 'teamname');
      if (team > -1) {
        columns = {
          team: team,
          users: header.findIndex((cell) => cell === 'users' || cell === 'user' || cell === 'usernames' || cell === 'members'),
          color: header.findIndex((cell) => cell === 'color' || cell === 'colour'),
        };
        first = 1;
      }
    }
    const cellOf = (line: string[], column: number) => (column > -1 && column < line.length ? line[column] : '');

    /* Names of the teams in the CSV file; the users of the teams of the template with these names are replaced. */
    const names = cells.slice(first).map((line) => cellOf(line, columns.team).toLowerCase());

    /* Users that are members of a team already: user ID to name of the team. */
    const taken = new Map<string, string>();
    teams
      .filter((team) => !names.includes((team.name ?? '').toLowerCase()))
      .forEach((team) => (team.users ?? []).forEach((user) => taken.set(user.id, team.name)));

    const seen = new Set<string>();
    const usedLogos = new Set<string>();
    const rows: TeamBulkImportRow[] = [];
    for (const line of cells.slice(first)) {
      const name = cellOf(line, columns.team);
      const key = name.toLowerCase();
      const problems: string[] = [];
      let skip = false;
      if (name.length < 3) {
        problems.push('The name of a team must consist of at least three characters.');
        skip = true;
      } else if (seen.has(key)) {
        problems.push('The team is listed more than once; only the first line is used.');
        skip = true;
      }
      seen.add(key);

      /* Users: separated by space, comma, semicolon or |; without users, the user named like the team. */
      let usernames = cellOf(line, columns.users).split(/[\s,;|]+/).filter((username) => username.length > 0);
      if (usernames.length === 0) {
        usernames = [name];
      }
      const members: ApiUser[] = [];
      if (!skip) {
        for (const username of usernames) {
          const user = users.find((u) => u.username === username) ?? users.find((u) => (u.username ?? '').toLowerCase() === username.toLowerCase());
          if (this.allUsers == null) {
            problems.push('The users of DRES are not loaded yet.');
            break;
          } else if (user == null) {
            problems.push(`There is no user '${username}'.`);
          } else if (user.role !== 'PARTICIPANT' && user.role !== 'ADMIN') {
            problems.push(`User '${username}' is neither a participant nor an administrator.`);
          } else if (taken.has(user.id)) {
            problems.push(`User '${username}' is a member of team '${taken.get(user.id)}' already.`);
          } else {
            members.push(user);
            taken.set(user.id, name);
          }
        }
      }

      /* Colour. */
      let color: string | null = cellOf(line, columns.color);
      if (color.length === 0) {
        color = null;
      } else if (!/^#[0-9a-fA-F]{6}$/.test(color)) {
        problems.push(`'${color}' is not a colour like #BF0000; a colour is chosen automatically.`);
        color = null;
      }

      /* Logo: from the folder of the ZIP file that is named like the team. */
      const logo = skip ? null : findTeamLogo(this.logos, name);
      if (logo != null) {
        usedLogos.add(logo.folder.toLowerCase());
      } else if (!skip && this.logoCount > 0) {
        problems.push(`The ZIP file has no folder '${name}' with a logo.`);
      }

      rows.push({
        name: name,
        usernames: usernames,
        users: members,
        color: color,
        logoFile: logo?.name ?? null,
        logoData: logo?.data ?? null,
        existing: skip ? null : teams.find((team) => (team.name ?? '').toLowerCase() === key) ?? null,
        problems: problems,
        skip: skip,
      });
    }

    this.rows = rows;
    this.importCount = rows.filter((row) => !row.skip).length;
    this.unusedLogos = [];
    this.logos.forEach((logo, folder) => {
      if (!usedLogos.has(folder)) {
        this.unusedLogos.push(logo.folder);
      }
    });
  }
}
