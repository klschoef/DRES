import { AfterViewInit, Component, ElementRef, Input, NgZone, OnDestroy, OnInit, ViewChild } from "@angular/core";
import { AbstractTemplateBuilderComponent } from "../abstract-template-builder.component";
import { TemplateBuilderService } from "../../template-builder.service";
import {
  ApiEvaluationTemplate,
  ApiHint,
  ApiTarget,
  ApiTaskGroup,
  ApiTaskTemplate,
  ApiTaskType,
  TemplateService
} from "../../../../../../openapi";
import { MatTable } from "@angular/material/table";
import { Observable, Subscription } from "rxjs";
import { SelectionModel } from "@angular/cdk/collections";
import { map, switchMap, tap } from "rxjs/operators";
import {
  ConfirmationDialogComponent,
  ConfirmationDialogComponentData
} from "../../../../shared/confirmation-dialog/confirmation-dialog.component";
import { MatDialog } from "@angular/material/dialog";
import { ActivatedRoute } from "@angular/router";
import { MatSnackBar } from "@angular/material/snack-bar";
import {CdkDragDrop, moveItemInArray} from '@angular/cdk/drag-drop';
import { appended, fitTaskList, scrollToShow, TASK_LIST_TOP_PX } from "./task-list-fit";

export interface TaskTemplateEditorLauncher {
  editTask(taskType: ApiTaskType, taskGroup: ApiTaskGroup, task?: ApiTaskTemplate);
}

@Component({
    selector: "app-task-templates-list",
    templateUrl: "./task-templates-list.component.html",
    styleUrls: ["./task-templates-list.component.scss"],
    standalone: false
})
export class TaskTemplatesListComponent extends AbstractTemplateBuilderComponent implements OnInit, AfterViewInit, OnDestroy {

  @Input()
  editorLauncher: TaskTemplateEditorLauncher;

  // TODO After dynact table fanciness (conditional multi component projection), rewrite to use dynact table

  @ViewChild("taskTable")
  taskTable: MatTable<ApiTaskTemplate>;

  /** The part of the list that scrolls: the table of the tasks. */
  @ViewChild("pane")
  pane: ElementRef<HTMLElement>;
  tasks: Observable<ApiTaskTemplate[]>;
  displayedColumns = ["name", "comment", "group", "type", "duration", "actions"];

  groups: Observable<ApiTaskGroup[]>;

  selection = new SelectionModel(false, [], false);


  private selectedTaskSub: Subscription;

  /** The template and its tasks as they were when the list was last looked at: to tell when tasks have been added at the end. */
  private lastTemplate: ApiEvaluationTemplate = null;
  private lastTasks: ApiTaskTemplate[] = [];

  /** The heights the list has been given (see fit()). */
  private height = -1;
  private flow = -1;

  /** The pending request to fit the list to the window, if any. */
  private frame = 0;
  private observer: ResizeObserver = null;
  private readonly refit = () => this.fitSoon();

  constructor(builder: TemplateBuilderService,
              route: ActivatedRoute,
              templateService: TemplateService,
              snackBar: MatSnackBar,
              private dialog: MatDialog,
              private host: ElementRef<HTMLElement>,
              private zone: NgZone) {
    super(builder,route,templateService,snackBar);
  }

  ngOnInit(): void {
    this.onInit();
    this.tasks = this.builderService.taskTemplatesAsObservable();
    this.groups = this.builderService.taskGroupsAsObservable();
    /* The row that is marked is that of the task that is open in the editor, whoever has opened it. */
    this.selectedTaskSub = this.builderService.selectedTaskTemplateAsObservable().subscribe((t) => {
      if (t) {
        this.selection.select(t);
      } else {
        this.selection.clear();
      }
    });
  }

  ngAfterViewInit(): void {
    /*
     * The list reaches down to the bottom of the window. How much room that is changes with the window, with the page
     * above the list, and when the page is scrolled. None of this needs change detection.
     */
    this.zone.runOutsideAngular(() => {
      window.addEventListener('scroll', this.refit, { passive: true });
      window.addEventListener('resize', this.refit, { passive: true });
      if (typeof ResizeObserver !== 'undefined') {
        /* The list itself: it is laid out when its tab is opened. The page: what is above the list can become higher or lower. */
        this.observer = new ResizeObserver(this.refit);
        this.observer.observe(this.host.nativeElement);
        this.observer.observe(document.body);
      }
    });
    this.fit();
  }

  ngOnDestroy(): void {
    this.onDestroy();
    this.selectedTaskSub?.unsubscribe();
    window.removeEventListener('scroll', this.refit);
    window.removeEventListener('resize', this.refit);
    this.observer?.disconnect();
    this.observer = null;
    if (this.frame) {
      cancelAnimationFrame(this.frame);
      this.frame = 0;
    }
  }

  /** Fits the list to the window before the next frame is drawn; any number of calls until then make one fit. */
  private fitSoon() {
    if (this.frame) {
      return;
    }
    this.frame = requestAnimationFrame(() => {
      this.frame = 0;
      this.fit();
    });
  }

  /**
   * Gives the list the height that is left in the window below its top (see fitTaskList()). The tasks scroll within
   * that height, so that the page does not become as long as the list.
   */
  private fit() {
    const host = this.host.nativeElement;
    if (!host.isConnected) {
      return;
    }
    const box = host.getBoundingClientRect();
    if (box.width === 0 && box.height === 0) {
      return; /* Not on display: another tab of the builder is open. */
    }
    const fit = fitTaskList(window.innerHeight, box.top, window.scrollY);
    if (fit.height !== this.height) {
      this.height = fit.height;
      host.style.setProperty('--tl-height', `${fit.height}px`);
    }
    if (fit.flow !== this.flow) {
      this.flow = fit.flow;
      host.style.setProperty('--tl-flow', `${fit.flow}px`);
    }
  }

  /**
   * Scrolls the list, if necessary, so that the row of the task at the given index is in view. Only the list is
   * scrolled, never the page.
   */
  private reveal(index: number) {
    const pane = this.pane?.nativeElement;
    const row = pane && index >= 0 ? pane.querySelectorAll<HTMLElement>('tr.mat-mdc-row')[index] : null;
    if (!row) {
      return;
    }
    const box = pane.getBoundingClientRect();
    const header = pane.querySelector<HTMLElement>('tr.mat-mdc-header-row')?.getBoundingClientRect().height ?? 0;
    const place = row.getBoundingClientRect();
    const distance = scrollToShow(box.top + header, box.top + pane.clientHeight, place.top, place.bottom);
    if (distance !== 0) {
      pane.scrollTop += distance;
    }
  }

  /**
   * After a task has been opened in the editor: the editor opens at the top of the page, next to the top of this
   * list. If that is out of view (the page has been scrolled down in a long editor), the page is brought back to
   * it, and the row of the task is kept in view in the list.
   */
  private opened(task: ApiTaskTemplate) {
    this.zone.runOutsideAngular(() => setTimeout(() => {
      const host = this.host.nativeElement;
      if (!host.isConnected) {
        return;
      }
      const top = host.getBoundingClientRect().top;
      if (top < 0) {
        window.scrollBy(0, top - TASK_LIST_TOP_PX);
      }
      this.fit();
      this.reveal(this.builderService.hasTemplate() ? this.builderService.getTemplate().tasks.indexOf(task) : -1);
    }));
  }

  public logTasks() {
    console.log("TRIGGER", this.builderService.getTemplate().tasks);
  }

  public addTask(group: ApiTaskGroup) {
    const newTask = new class implements ApiTaskTemplate {
      collectionId: string;
      duration: number;
      hints: Array<ApiHint>;
      id: string;
      name: string;
      targets: Array<ApiTarget>;
      taskGroup: string;
      taskType: string;
      comment: string;
    };
    newTask.taskGroup = group.name;
    newTask.targets = [];
    newTask.hints = [];
    newTask.taskType = this.builderService.findTypeForGroup(group).name;
    this.builderService.selectTaskTemplate(newTask);
    this.opened(newTask);
  }

  public editTask(task: ApiTaskTemplate) {
    this.builderService.selectTaskTemplate(task);
    this.opened(task);
  }

  public copyTask(task: ApiTaskTemplate){
    const copy = JSON.parse(JSON.stringify(task))
    copy.id = undefined;
    const temp = {
      name: "<COPY-TEMPLATE>",
      description: "---Automatically generated template whose elements get copied. If this is seen, there was a programmer's error somewhere---",
      taskTypes: [],
      taskGroups: [],
      tasks: [copy],
      teams: [],
      teamGroups: [],
      judges: [],
      id: "---COPY_TEMPLATE_NO_ID---"
    } as ApiEvaluationTemplate;
    this.builderService.importFrom(temp, "(Copy)")
  }

  public tasksLength() {
    return this.builderService.getTemplate().tasks.length;
  }

  public removeTask(task: ApiTaskTemplate) {
    const dialogRef = this.dialog.open(ConfirmationDialogComponent, {
      data: {
        text: "Really want to delete this task template?",
        color: "warn"
      } as ConfirmationDialogComponentData
    });
    dialogRef.afterClosed().subscribe((result) => {
      if (result === true) {
        this.builderService.removeTask(task);
      }
    });

  }

  onChange() {
    this.taskTable?.renderRows();
    /* Tasks that have been added at the end (a new task, a copy, imported tasks) are shown: the list scrolls to the last one. */
    const template = this.builderService.hasTemplate() ? this.builderService.getTemplate() : null;
    const tasks = template?.tasks ?? [];
    const added = template != null && template === this.lastTemplate && appended(this.lastTasks, tasks);
    this.lastTemplate = template;
    this.lastTasks = tasks.slice();
    if (added) {
      this.zone.runOutsideAngular(() => setTimeout(() => this.reveal(tasks.length - 1)));
    }
  }

  public dropTable(event: CdkDragDrop<any, any>) {
    moveItemInArray(this.builderService.getTemplate().tasks, event.previousIndex, event.currentIndex);
    this.builderService.update();
    this.taskTable.renderRows();
  }
}
