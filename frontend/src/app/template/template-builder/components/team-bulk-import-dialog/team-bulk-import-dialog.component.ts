import { Component, NgZone } from "@angular/core";
import { MatDialogRef } from "@angular/material/dialog";
import { ApiTeam, ApiUser, UserService } from "../../../../../../openapi";
import { TemplateBuilderService } from "../../template-builder.service";
import { readTeamLogos, TeamLogo } from "./team-logo-zip";
import { BulkRow, planBulkImport, PlanTeam } from "./team-bulk-plan";

/** A team to add to the template (existing is null) or to replace an existing team of the template with. */
export interface TeamBulkImportResult {
  team: ApiTeam;
  existing: ApiTeam | null;
  /** IDs of the users the CSV file assigns to the team. They are removed from all other teams of the template. */
  assignedUserIds: string[];
}

/** What the dialog returns: the teams to add or replace, and the teams of the template to remove. */
export interface TeamBulkImportOutcome {
  results: TeamBulkImportResult[];
  remove: ApiTeam[];
}

/**
 * Dialog to add many teams to an evaluation template at once, from a CSV file and a ZIP file with logos.
 *
 * CSV format: one line per team with the team, its users and optionally a colour; see the description in the dialog.
 * ZIP file: one folder per team, named like the team, with the logo of the team in it.
 *
 * The CSV file is authoritative: a team of the template with the same name is replaced, and a user is moved to the
 * team the CSV file lists the user for. What happens is worked out by planBulkImport() and shown as a preview.
 */
@Component({
    selector: 'app-team-bulk-import-dialog',
    templateUrl: './team-bulk-import-dialog.component.html',
    styleUrls: ['./team-bulk-import-dialog.component.scss'],
    standalone: false
})
export class TeamBulkImportDialogComponent {

  /** Example shown in the dialog. */
  readonly example = 'team,user1,user2,color\ndivexplore,divexplore01,divexplore02,#5FBF00\nvibro,vibro1,vibro2,';

  /** Example of the content of the ZIP file shown in the dialog. */
  readonly zipExample = 'logos.zip\n  divexplore/logo.png\n  vibro/vibro-logo.jpg';

  /** Colours for teams without a colour in the CSV file (same palette as in the dialog for a single team). */
  private static readonly PALETTE = [
    '#BF0000', '#BF3900', '#BF7200', '#BFAC00', '#99BF00', '#5FBF00', '#26BF00', '#00BF13', '#00BF4C', '#00BF85',
    '#00BFBF', '#0085BF', '#004CBF', '#0013BF', '#2600BF', '#5F00BF', '#9800BF', '#BF00AC', '#BF0072',
  ];

  /** The CSV text, from the selected file or typed into the text area. */
  csvText = '';

  /** The lines of the CSV text, as displayed in the preview. */
  rows: BulkRow[] = [];

  /** Number of lines that will be imported. */
  importCount = 0;

  /** Number of lines with a problem. */
  problemCount = 0;

  /** Number of teams that will be imported without any user. */
  withoutUsersCount = 0;

  /** True, if every user of a line of the CSV file becomes a team of their own (see BulkOptions.teamPerUser). */
  teamPerUser = false;

  /** True, if the teams of the template that have no users after the import are removed. */
  removeEmptyTeams = false;

  /** Teams of the template that are not in the CSV file and have no users after the import. */
  emptyTeams: PlanTeam[] = [];

  /** The names of the emptyTeams, for display. */
  emptyTeamNames = '';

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
   * Sets, whether every user of a line of the CSV file becomes a team of their own.
   */
  setTeamPerUser(value: boolean): void {
    this.teamPerUser = value;
    this.refresh();
  }

  /**
   * Sets, whether the teams of the template that have no users after the import are removed.
   */
  setRemoveEmptyTeams(value: boolean): void {
    this.removeEmptyTeams = value;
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
   * Closes the dialog and returns the teams to add to the template or to replace teams of the template with, and
   * the teams of the template to remove.
   */
  save(): void {
    const palette = TeamBulkImportDialogComponent.PALETTE;
    const results: TeamBulkImportResult[] = this.rows
      .filter((row) => !row.skip)
      .map((row, index) => {
        const existing = row.existing as ApiTeam | null;
        const users = row.users as ApiUser[];
        const team = {
          id: existing?.id,
          name: existing?.name ?? row.name,
          /* Colour and logo of an existing team are replaced, if the CSV and the ZIP file have new ones. */
          color: row.color ?? existing?.color ?? palette[index % palette.length],
          users: row.keepsUsers ? existing.users : users,
          logoData: row.logoData ?? existing?.logoData,
        } as ApiTeam;
        return { team: team, existing: existing, assignedUserIds: users.map((user) => user.id) } as TeamBulkImportResult;
      });
    const remove = this.removeEmptyTeams ? (this.emptyTeams as ApiTeam[]) : [];
    this.dialogRef.close({ results: results, remove: remove } as TeamBulkImportOutcome);
  }

  /**
   * Builds the preview from the CSV text, the users of DRES, the selected logos and the teams of the template.
   */
  private refresh(): void {
    const plan = planBulkImport(this.csvText, this.allUsers, this.builder.getTemplate()?.teams ?? [], this.logos, {
      teamPerUser: this.teamPerUser,
    });
    this.rows = plan.rows;
    this.unusedLogos = plan.unusedLogos;
    this.emptyTeams = plan.rows.length > 0 ? plan.emptyTeams : [];
    this.emptyTeamNames = this.emptyTeams.map((team) => team.name).join(', ');
    this.importCount = plan.rows.filter((row) => !row.skip).length;
    this.problemCount = plan.rows.filter((row) => row.problems.length > 0).length;
    this.withoutUsersCount = plan.rows.filter((row) => !row.skip && !row.keepsUsers && row.users.length === 0).length;
  }
}
