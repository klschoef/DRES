import { UntypedFormControl, UntypedFormGroup, Validators } from '@angular/forms';
import { TaskTemplateEditorComponent } from './task-template-editor.component';
import { TemplateBuilderService } from '../../template-builder.service';
import { ApiEvaluationTemplate, ApiTaskTemplate } from '../../../../../../openapi';

function task(name: string): ApiTaskTemplate {
  return { name, taskGroup: 'G', taskType: 'T', duration: 60, collectionId: 'c', targets: [], hints: [] } as ApiTaskTemplate;
}

describe('TaskTemplateEditorComponent: the form and saving the template', () => {
  let builder: TemplateBuilderService;
  let editor: TaskTemplateEditorComponent;

  /** Gives the editor the form of the given task, as if the task had been opened: a form that is valid only with a name. */
  function opened(t: ApiTaskTemplate, name: string) {
    builder.selectTaskTemplate(t);
    (editor as any).task = t;
    (editor as any).formTask = t;
    editor.form = new UntypedFormGroup({ name: new UntypedFormControl(name, Validators.required) });
  }

  beforeEach(() => {
    builder = new TemplateBuilderService();
    builder.initialise({
      id: 't1', name: 'template', taskTypes: [{ name: 'T' }], taskGroups: [{ name: 'G', type: 'T' }],
      tasks: [task('a'), task('b')], teams: [], teamGroups: [], judges: []
    } as unknown as ApiEvaluationTemplate);
    editor = new TaskTemplateEditorComponent(builder, null, null, null, null);
  });

  it('is valid as long as no task has been opened', () => {
    expect(editor.isFormValid()).toBeTrue();
  });

  it('is what the form of the open task says', () => {
    opened(builder.getTemplate().tasks[0], 'a');
    expect(editor.isFormValid()).toBeTrue();
    opened(builder.getTemplate().tasks[1], '');
    expect(editor.isFormValid()).toBeFalse();
  });

  it('still counts after the editor has been closed: the task is part of the template', () => {
    opened(builder.getTemplate().tasks[1], '');
    builder.selectTaskTemplate(null);
    expect(editor.isFormValid()).toBeFalse();
  });

  it('does not count anymore once the task has been removed (a task added by mistake kept the template from being saved)', () => {
    const added = task('');
    opened(added, ''); /* A new task joins the template when it is opened. */
    expect(builder.getTemplate().tasks.length).toBe(3);
    expect(editor.isFormValid()).toBeFalse();

    builder.removeTask(added);
    expect(builder.getTemplate().tasks.length).toBe(2);
    expect(editor.isFormValid()).toBeTrue();
  });

  it('does not count anymore once the task has been removed after the editor was closed', () => {
    const added = task('');
    opened(added, '');
    builder.selectTaskTemplate(null);
    expect(editor.isFormValid()).toBeFalse();
    builder.removeTask(added);
    expect(editor.isFormValid()).toBeTrue();
  });

  it('does not count anymore once the template has been loaded again', () => {
    opened(builder.getTemplate().tasks[1], '');
    builder.initialise({ id: 't1', name: 'template', taskTypes: [], taskGroups: [], tasks: [task('a'), task('b')], teams: [], teamGroups: [], judges: [] } as unknown as ApiEvaluationTemplate);
    expect(editor.isFormValid()).toBeTrue();
  });
});
