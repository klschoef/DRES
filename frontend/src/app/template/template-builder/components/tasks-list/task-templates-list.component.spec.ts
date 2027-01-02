import { ElementRef, NgZone } from '@angular/core';
import { of } from 'rxjs';
import { TaskTemplatesListComponent } from './task-templates-list.component';
import { TemplateBuilderService } from '../../template-builder.service';
import { ApiEvaluationTemplate, ApiTaskGroup, ApiTaskTemplate } from '../../../../../../openapi';

function task(name: string): ApiTaskTemplate {
  return { name, taskGroup: 'G', taskType: 'T', duration: 60, collectionId: 'c', targets: [], hints: [] } as ApiTaskTemplate;
}

describe('TaskTemplatesListComponent: the row that is marked', () => {
  let builder: TemplateBuilderService;
  let list: TaskTemplatesListComponent;

  beforeEach(() => {
    builder = new TemplateBuilderService();
    builder.initialise({
      id: 't1', name: 'template', taskTypes: [{ name: 'T' }], taskGroups: [{ name: 'G', type: 'T' }],
      tasks: [task('a'), task('b'), task('c')], teams: [], teamGroups: [], judges: []
    } as unknown as ApiEvaluationTemplate);
    const zone = { runOutsideAngular: (work: () => any) => work() } as unknown as NgZone;
    list = new TaskTemplatesListComponent(builder, { params: of({}) } as any, null, null, null, new ElementRef(document.createElement('div')), zone);
    list.ngOnInit();
  });

  afterEach(() => {
    list.ngOnDestroy();
  });

  const marked = () => builder.getTemplate().tasks.filter((t) => list.selection.isSelected(t)).map((t) => t.name);

  it('is that of the task that is opened for editing', () => {
    list.editTask(builder.getTemplate().tasks[1]);
    expect(marked()).toEqual(['b']);
    list.editTask(builder.getTemplate().tasks[2]);
    expect(marked()).toEqual(['c']);
  });

  it('stays marked when the task is opened again (it lost its mark while the editor stayed open)', () => {
    const second = builder.getTemplate().tasks[1];
    list.editTask(second);
    list.editTask(second);
    expect(marked()).toEqual(['b']);
    expect(builder.getSelectedTaskTemplate()).toBe(second);
  });

  it('is that of a task that has been added', () => {
    list.addTask({ name: 'G', type: 'T' } as ApiTaskGroup);
    const tasks = builder.getTemplate().tasks;
    expect(tasks.length).toBe(4);
    expect(list.selection.isSelected(tasks[3])).toBeTrue();
    expect(marked().length).toBe(1);
  });

  it('follows the editor when somebody else opens a task in it (the builder after saving)', () => {
    builder.selectTaskTemplate(builder.getTemplate().tasks[0]);
    expect(marked()).toEqual(['a']);
  });

  it('is none when the editor is closed or its task is removed', () => {
    list.editTask(builder.getTemplate().tasks[0]);
    builder.selectTaskTemplate(null);
    expect(marked()).toEqual([]);

    const second = builder.getTemplate().tasks[1];
    list.editTask(second);
    builder.removeTask(second);
    expect(marked()).toEqual([]);
    expect(builder.getTemplate().tasks.map((t) => t.name)).toEqual(['a', 'c']);
  });
});
