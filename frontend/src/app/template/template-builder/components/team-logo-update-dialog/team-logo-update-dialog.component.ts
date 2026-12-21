import { Component, NgZone } from "@angular/core";
import { MatDialogRef } from "@angular/material/dialog";
import { ApiTeam } from "../../../../../../openapi";
import { TemplateBuilderService } from "../../template-builder.service";
import { AppConfig } from "../../../../app.config";
import { findTeamLogo, readTeamLogos, TeamLogo } from "../team-bulk-import-dialog/team-logo-zip";

/** A team of the template, as it is displayed in the preview of the dialog. */
export interface TeamLogoUpdateRow {
  /** The team of the template. */
  team: ApiTeam;
  /** URL of the current logo of the team, or null, if the team has none that can be displayed. */
  currentLogo: string | null;
  /** The logo for the team from the ZIP file, or null, if the ZIP file has none for the team. */
  logo: TeamLogo | null;
}

/** A team of the template and its new logo (as data URL). */
export interface TeamLogoUpdateResult {
  team: ApiTeam;
  logoData: string;
}

/**
 * Dialog to update the logos of the teams of an evaluation template from a ZIP file. The ZIP file has the same
 * format as in the dialog to add teams from a CSV file: one folder per team, named like the team, with the logo
 * of the team in it. Only teams with a logo in the ZIP file are changed; nothing else about a team is changed.
 */
@Component({
    selector: 'app-team-logo-update-dialog',
    templateUrl: './team-logo-update-dialog.component.html',
    styleUrls: ['./team-logo-update-dialog.component.scss'],
    standalone: false
})
export class TeamLogoUpdateDialogComponent {

  /** Example of the content of the ZIP file shown in the dialog. */
  readonly zipExample = 'logos.zip\n  prakvit/logo.png\n  multiXview/logo.png\n  vibro/vibro-logo.jpg';

  /** The teams of the template, as displayed in the preview. */
  rows: TeamLogoUpdateRow[] = [];

  /** Number of teams that get a new logo. */
  updateCount = 0;

  /** Name of the selected ZIP file with the logos, or null. */
  zipName: string | null = null;

  /** Number of logos found in the ZIP file. */
  logoCount = 0;

  /** What is wrong with the selected ZIP file, or null. */
  zipProblem: string | null = null;

  /** Folders of the ZIP file with a logo that no team uses. */
  unusedLogos: string[] = [];

  /** The logos of the selected ZIP file by the lower-case name of their folder. */
  private logos = new Map<string, TeamLogo>();

  constructor(
    private dialogRef: MatDialogRef<TeamLogoUpdateDialogComponent>,
    private builder: TemplateBuilderService,
    private config: AppConfig,
    private zone: NgZone
  ) {
    this.refresh();
  }

  /**
   * Reads the logos from the selected ZIP file. A ZIP file selected earlier is replaced.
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
   * Closes the dialog without changing logos.
   */
  close(): void {
    this.dialogRef.close(null);
  }

  /**
   * Closes the dialog and returns the teams that get a new logo.
   */
  save(): void {
    const result: TeamLogoUpdateResult[] = this.rows
      .filter((row) => row.logo != null)
      .map((row) => ({ team: row.team, logoData: row.logo.data } as TeamLogoUpdateResult));
    this.dialogRef.close(result);
  }

  /**
   * Returns the URL of the current logo of a team, or null, if the team has none that can be displayed.
   */
  private currentLogo(team: ApiTeam): string | null {
    if (team.logoData != null) {
      return team.logoData;
    } else if (team.id != null) {
      return this.config.resolveApiUrl(`/template/logo/${team.id}`);
    } else {
      return null;
    }
  }

  /**
   * Builds the preview from the teams of the template and the logos of the selected ZIP file.
   */
  private refresh(): void {
    const teams: ApiTeam[] = [...(this.builder.getTemplate()?.teams ?? [])];
    teams.sort((a, b) => (a.name ?? '').localeCompare(b.name ?? ''));

    const used = new Set<string>();
    this.rows = teams.map((team) => {
      const logo = findTeamLogo(this.logos, team.name ?? '');
      if (logo != null) {
        used.add(logo.folder.toLowerCase());
      }
      return { team: team, currentLogo: this.currentLogo(team), logo: logo } as TeamLogoUpdateRow;
    });
    this.updateCount = this.rows.filter((row) => row.logo != null).length;
    this.unusedLogos = [];
    this.logos.forEach((logo, folder) => {
      if (!used.has(folder)) {
        this.unusedLogos.push(logo.folder);
      }
    });
  }
}
