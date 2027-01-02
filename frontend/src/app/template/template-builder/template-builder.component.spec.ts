import { NO_ERRORS_SCHEMA } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { ActivatedRoute, Router } from '@angular/router';
import { MatDialog } from '@angular/material/dialog';
import { MatSnackBar } from '@angular/material/snack-bar';
import { of } from 'rxjs';
import { TemplateBuilderComponent } from './template-builder.component';
import { TemplateBuilderService } from './template-builder.service';
import { ApiEvaluationTemplate, ApiTaskTemplate, DownloadService, TemplateService, UserService } from '../../../../openapi';

function task(id: string | undefined, name: string): ApiTaskTemplate {
  return { id, name, taskGroup: 'G', taskType: 'T', duration: 60, collectionId: 'c', targets: [], hints: [] } as ApiTaskTemplate;
}

describe('TemplateBuilderComponent', () => {
  let fixture: ComponentFixture<TemplateBuilderComponent>;
  let component: TemplateBuilderComponent;
  let builder: TemplateBuilderService;
  /** The template as the server has it. */
  let server: ApiEvaluationTemplate;
  /** What has been sent to the server, save by save. */
  let saved: ApiEvaluationTemplate[];

  const copy = <T>(value: T): T => JSON.parse(JSON.stringify(value));

  beforeEach(async () => {
    server = {
      id: 't1', name: 'template', taskTypes: [{ name: 'T' }], taskGroups: [{ name: 'G', type: 'T' }],
      tasks: [task('id-a', 'a'), task('id-b', 'b'), task('id-c', 'c')], teams: [], teamGroups: [], judges: []
    } as unknown as ApiEvaluationTemplate;
    saved = [];
    let counter = 0;
    const templates = jasmine.createSpyObj<TemplateService>('TemplateService', ['getApiV2TemplateByTemplateId', 'patchApiV2TemplateByTemplateId', 'getApiV2TemplateList']);
    /* The server hands out the template anew each time, and gives the tasks that are new their IDs. */
    templates.getApiV2TemplateByTemplateId.and.callFake((() => of(copy(server))) as any);
    templates.patchApiV2TemplateByTemplateId.and.callFake(((id: string, body: ApiEvaluationTemplate) => {
      saved.push(copy(body));
      server = copy(body);
      server.tasks.forEach((t) => { t.id = t.id ?? `new-${++counter}`; });
      return of({ status: true, description: 'saved' });
    }) as any);

    await TestBed.configureTestingModule({
      declarations: [TemplateBuilderComponent],
      schemas: [NO_ERRORS_SCHEMA],
      providers: [
        TemplateBuilderService,
        { provide: TemplateService, useValue: templates },
        { provide: UserService, useValue: {} },
        { provide: DownloadService, useValue: { getApiV2DownloadTemplateByTemplateId: () => of('') } },
        { provide: ActivatedRoute, useValue: { params: of({ templateId: 't1' }) } },
        { provide: Router, useValue: { navigate: () => Promise.resolve(true) } },
        { provide: MatDialog, useValue: { open: () => ({ afterClosed: () => of(null) }) } },
        { provide: MatSnackBar, useValue: { open: () => null } }
      ]
    }).compileComponents();

    fixture = TestBed.createComponent(TemplateBuilderComponent);
    component = fixture.componentInstance;
    builder = TestBed.inject(TemplateBuilderService);
    fixture.detectChanges();
    /* The editor is not part of this test; its form is taken to be valid. */
    component.taskEditor = { isFormValid: () => true } as any;
  });

  afterEach(() => {
    fixture.destroy();
  });

  describe('after saving', () => {
    it('keeps the task that is open in the editor open, as the task the template has now', () => {
      const before = builder.getTemplate().tasks[1];
      builder.selectTaskTemplate(before);
      before.name = 'b1'; /* What the editor does when something is typed: it writes to the task it was opened with. */
      component.save();

      const open = builder.getSelectedTaskTemplate();
      expect(open).not.toBe(before);
      expect(open).toBe(builder.getTemplate().tasks[1]);
      expect(open.id).toBe('id-b');
      expect(open.name).toBe('b1');
      expect(component.isSaving).toBeFalse();
      expect(builder.isDirty()).toBeFalse();
    });

    it('saves what is changed in the editor afterwards (it was lost: the editor wrote to a task the template no longer had)', () => {
      builder.selectTaskTemplate(builder.getTemplate().tasks[0]);
      builder.getSelectedTaskTemplate().name = 'a1';
      component.save();
      builder.getSelectedTaskTemplate().name = 'a2';
      builder.markDirty();
      component.save();

      expect(saved.length).toBe(2);
      expect(saved[1].tasks[0].name).toBe('a2');
      expect(server.tasks.map((t) => t.name)).toEqual(['a2', 'b', 'c']);
      expect(builder.getSelectedTaskTemplate()).toBe(builder.getTemplate().tasks[0]);
    });

    it('keeps a task open that was new and has its ID only now', () => {
      const added = task(undefined, 'new');
      builder.selectTaskTemplate(added); /* A new task joins the template when it is opened. */
      expect(builder.getTemplate().tasks.length).toBe(4);
      component.save();

      const open = builder.getSelectedTaskTemplate();
      expect(open).toBe(builder.getTemplate().tasks[3]);
      expect(open.name).toBe('new');
      expect(open.id).toBe('new-1');
      open.name = 'new, edited';
      component.save();
      expect(server.tasks[3].name).toBe('new, edited');
      expect(server.tasks.length).toBe(4);
    });

    it('keeps the task open that was moved to another place before', () => {
      const tasks = builder.getTemplate().tasks;
      const moved = tasks[2];
      builder.selectTaskTemplate(moved);
      tasks.splice(2, 1);
      tasks.unshift(moved);
      builder.update();
      component.save();

      expect(server.tasks.map((t) => t.name)).toEqual(['c', 'a', 'b']);
      expect(builder.getSelectedTaskTemplate()).toBe(builder.getTemplate().tasks[0]);
      expect(builder.getSelectedTaskTemplate().id).toBe('id-c');
    });

    it('leaves the editor closed if it was closed', () => {
      builder.getTemplate().tasks[0].name = 'a1';
      component.save();
      expect(builder.getSelectedTaskTemplate()).toBeNull();
      expect(server.tasks[0].name).toBe('a1');
    });

    it('closes the editor if its task cannot be found again', () => {
      const open = builder.getTemplate().tasks[1];
      builder.selectTaskTemplate(open);
      /* The server answers with a template that does not have the task (anymore). */
      (TestBed.inject(TemplateService).patchApiV2TemplateByTemplateId as jasmine.Spy).and.callFake(((id: string, body: ApiEvaluationTemplate) => {
        server = copy(body);
        server.tasks = server.tasks.filter((t) => t.id !== 'id-b');
        return of({ status: true, description: 'saved' });
      }) as any);
      component.save();
      expect(builder.getSelectedTaskTemplate()).toBeNull();
      expect(builder.getTemplate().tasks.length).toBe(2);
    });
  });

  describe('refresh', () => {
    it('closes the editor: the changes are given up', () => {
      builder.selectTaskTemplate(builder.getTemplate().tasks[0]);
      component.refresh();
      expect(builder.getSelectedTaskTemplate()).toBeNull();
    });
  });

  describe('finding a task again', () => {
    const tasks = [task('1', 'a'), task('2', 'b'), task('3', 'c')];

    it('goes by the ID, wherever the task is and whatever it is called now', () => {
      expect(TemplateBuilderComponent.sameTask(tasks, task('2', 'renamed'), 0)).toBe(tasks[1]);
      expect(TemplateBuilderComponent.sameTask(tasks, task('3', 'c'), -1)).toBe(tasks[2]);
    });

    it('finds a task that had no ID at its place, by its name', () => {
      expect(TemplateBuilderComponent.sameTask(tasks, task(undefined, 'c'), 2)).toBe(tasks[2]);
    });

    it('finds nothing if the ID is gone, or if the task at the place has another name or there is none', () => {
      expect(TemplateBuilderComponent.sameTask(tasks, task('9', 'a'), 0)).toBeNull();
      expect(TemplateBuilderComponent.sameTask(tasks, task(undefined, 'x'), 1)).toBeNull();
      expect(TemplateBuilderComponent.sameTask(tasks, task(undefined, 'c'), 3)).toBeNull();
      expect(TemplateBuilderComponent.sameTask(tasks, task(undefined, 'a'), -1)).toBeNull();
      expect(TemplateBuilderComponent.sameTask([], task(undefined, 'a'), 0)).toBeNull();
    });
  });
});
