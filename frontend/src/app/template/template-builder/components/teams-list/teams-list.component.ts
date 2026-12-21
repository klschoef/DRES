import { AfterViewInit, Component, ElementRef, OnDestroy, OnInit, ViewChild } from "@angular/core";
import { AbstractTemplateBuilderComponent } from "../abstract-template-builder.component";
import { ApiTeam, TemplateService, UserService } from "../../../../../../openapi";
import { MatTable, MatTableDataSource } from "@angular/material/table";
import { Observable, Subscription } from "rxjs";
import { TemplateBuilderService } from "../../template-builder.service";
import { MatDialog } from "@angular/material/dialog";
import { AppConfig } from "../../../../app.config";
import { filter, map, tap } from "rxjs/operators";
import { TeamBuilderDialogComponent } from "../team-builder-dialog/team-builder-dialog.component";
import { TeamBulkImportDialogComponent, TeamBulkImportOutcome } from "../team-bulk-import-dialog/team-bulk-import-dialog.component";
import { applyBulkImport } from "../team-bulk-import-dialog/team-bulk-plan";
import { ConfirmationDialogComponent, ConfirmationDialogComponentData } from "../../../../shared/confirmation-dialog/confirmation-dialog.component";
import { TeamLogoUpdateDialogComponent, TeamLogoUpdateResult } from "../team-logo-update-dialog/team-logo-update-dialog.component";
import { ActivatedRoute } from "@angular/router";
import { MatSnackBar } from "@angular/material/snack-bar";
import { MatSort } from "@angular/material/sort";

@Component({
    selector: 'app-teams-list',
    templateUrl: './teams-list.component.html',
    styleUrls: ['./teams-list.component.scss'],
    standalone: false
})
export class TeamsListComponent extends AbstractTemplateBuilderComponent implements OnInit, OnDestroy, AfterViewInit {

  displayedColumns = ['logo', 'name', 'action'];

  dataSource: MatTableDataSource<ApiTeam>

  @ViewChild('teamTable')
  teamTable: MatTable<ApiTeam>;
  @ViewChild(MatSort) sort: MatSort;

  private updateSub: Subscription;
  private afterInitComplete = false;

  constructor(
    builderService: TemplateBuilderService,
    route: ActivatedRoute,
    templateService: TemplateService,
    snackBar: MatSnackBar,
    private userService: UserService,
    private dialog: MatDialog,
    private config: AppConfig,
    private elementRef: ElementRef
  ) {
    super(builderService, route, templateService, snackBar);
    this.dataSource = new MatTableDataSource()
  }

  ngOnInit(): void {
    this.onInit();
  }

  ngAfterViewInit() {
    this.dataSource.sort = this.sort;
    this.afterInitComplete = true;
  }

  /* Called by the base class for every change of the template; must not subscribe again (would leak a subscription per change). */
  onChange() {
    const t = this.builderService.getTemplate();
    if(t){
      this.dataSource.data = t.teams;
      /* The elementRef.nativeElement.offsetParent checks if this component is visible */
      if(this.afterInitComplete && this.elementRef.nativeElement.offsetParent){
        this.teamTable?.renderRows();
      }
    }
  }

  ngOnDestroy() {
    this.onDestroy();
    this.updateSub?.unsubscribe();
  }

  /**
   * Generates a URL for the logo of the team.
   */
  public teamLogo(team: ApiTeam): string {
    if ( team.logoData != null) {
      return team.logoData;
    } else {
      return this.config.resolveApiUrl(`/template/logo/${team.id}`);
    }
  }

  public trackByTeamId(index: number, team: ApiTeam){
    return team.id;
  }

  public addTeam(){
    const dialogRef = this.dialog.open(TeamBuilderDialogComponent, {width: '600px',closeOnNavigation: false});
    dialogRef.afterClosed().pipe(filter((t) => t != null)).subscribe((t) => {
      this.builderService.getTemplate().teams.push(t);
      this.builderService.update();
      this.teamTable.renderRows();
    })
  }

  /**
   * Opens the dialog to add many teams at once from a CSV file (and a ZIP file with logos) and adds them to the
   * template. A team of the template with the same name is replaced, and a user the CSV file assigns to a team is
   * removed from all other teams of the template.
   */
  public addTeamsBulk(){
    const dialogRef = this.dialog.open(TeamBulkImportDialogComponent, {width: '900px', closeOnNavigation: false});
    dialogRef.afterClosed().pipe(filter((r) => r != null)).subscribe((outcome: TeamBulkImportOutcome) => {
      const template = this.builderService.getTemplate();
      applyBulkImport(template.teams, outcome.results, outcome.remove);
      /* Also remove the removed teams from all team groups. */
      outcome.remove.forEach((team) => {
        template.teamGroups.forEach(g => g.teams = g.teams.filter(t => team.id ? t.id !== team.id : t.name !== team.name));
      });
      this.builderService.update();
      this.teamTable.renderRows();
      const removed = outcome.remove.length > 0 ? `, ${outcome.remove.length} removed` : '';
      this.snackBar.open(`${outcome.results.length} team(s) added or replaced${removed}. Save the template to keep the changes.`, null, {duration: 5000});
    })
  }

  /**
   * Opens the dialog to update the logos of the teams of the template from a ZIP file and sets the new logos.
   * Nothing else about the teams is changed.
   */
  public updateLogos(){
    const dialogRef = this.dialog.open(TeamLogoUpdateDialogComponent, {width: '800px', closeOnNavigation: false});
    dialogRef.afterClosed().pipe(filter((r) => r != null)).subscribe((results: TeamLogoUpdateResult[]) => {
      results.forEach((result) => {
        result.team.logoData = result.logoData;
      });
      this.builderService.update();
      this.teamTable.renderRows();
      this.snackBar.open(`${results.length} logo(s) updated. Save the template to keep them.`, null, {duration: 5000});
    })
  }

  /**
   * Removes all teams from the template, after the user has confirmed it. The teams are also removed from all team
   * groups; the team groups themselves stay.
   */
  public removeAllTeams(){
    const template = this.builderService.getTemplate();
    const count = template?.teams?.length ?? 0;
    if (count === 0) {
      this.snackBar.open('This template has no teams.', null, {duration: 3000});
      return;
    }
    const dialogRef = this.dialog.open(ConfirmationDialogComponent, {
      data: {
        text: `Remove all ${count} team(s) from this template? Their users, colours and logos are removed from the template as well. Nothing is deleted on the server until you save the template.`,
        color: 'warn',
      } as ConfirmationDialogComponentData,
    });
    dialogRef.afterClosed().pipe(filter((confirmed) => confirmed === true)).subscribe(() => {
      template.teams.splice(0, template.teams.length);
      /* Also remove the teams from all team groups. */
      template.teamGroups.forEach(g => g.teams = []);
      this.builderService.update();
      this.teamTable.renderRows();
      this.snackBar.open(`${count} team(s) removed. Save the template to keep the change.`, null, {duration: 5000});
    })
  }

  public editTeam(team: ApiTeam){
    const index = this.builderService.getTemplate().teams.indexOf(team);
    if(index > -1){
      const dialogRef = this.dialog.open(TeamBuilderDialogComponent, {data: team, width: '600px',closeOnNavigation: false});
      dialogRef.afterClosed().pipe(filter((t) => t != null)).subscribe((t)=>{
        this.builderService.getTemplate().teams[index] = t;
        this.builderService.update();
        this.teamTable.renderRows();
      })
    }
  }

  public removeTeam(team: ApiTeam){
    const template = this.builderService.getTemplate();
    const idx = template.teams.indexOf(team);
    if (idx < 0) {
      return;
    }
    template.teams.splice(idx, 1);
    /* Also remove the team from all team groups. */
    template.teamGroups.forEach(g => g.teams = g.teams.filter(t => team.id ? t.id !== team.id : t.name !== team.name));
    this.builderService.update();
    this.teamTable.renderRows();
  }

}
