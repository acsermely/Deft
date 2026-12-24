import { test, assert } from '/_barebone/v1/test.js';
import { TOOLS, DEV_TOOLS } from './tool-schemas.js';

const KINDS = ['read', 'write', 'stage', 'ask', 'build'];
const HOME = ['build_app', 'places', 'ls', 'read', 'stat', 'grep', 'glob', 'write', 'edit', 'append', 'mkdir', 'move', 'copy', 'rename', 'delete', 'pick_folder', 'web_fetch', 'notify', 'copy_to_clipboard'];
const APP = ['app_files', 'app_read', 'app_grep', 'app_glob', 'app_write', 'app_edit', 'app_delete', 'app_diff', 'app_lint', 'app_verify', 'app_look', 'app_debug', 'docs_read', 'todo', 'web_fetch', 'question', 'notify'];

const valid = (tool) => {
  assert.equal(typeof tool.description, 'string', tool.name);
  assert.equal(KINDS.includes(tool.kind), true, `${tool.name} kind ${tool.kind}`);
  assert.equal(tool.parameters.type, 'object', tool.name);
  const props = Object.keys(tool.parameters.properties);
  for (const r of tool.parameters.required || []) assert.equal(props.includes(r), true, `${tool.name} requires ${r}`);
  for (const [k, p] of Object.entries(tool.parameters.properties)) {
    assert.equal(typeof p.type, 'string', `${tool.name}.${k} type`);
    if (p.type === 'array') assert.equal(!!p.items, true, `${tool.name}.${k} items`);
  }
};

test('the home tool names are unchanged', () => {
  assert.equal(TOOLS.map((t) => t.name).join(','), HOME.join(','));
});

test('the app tool names are unchanged and the new todo tool is there', () => {
  assert.equal(DEV_TOOLS.map((t) => t.name).join(','), APP.join(','));
});

test('every schema is valid and every required argument is declared', () => {
  for (const t of [...TOOLS, ...DEV_TOOLS]) valid(t);
});

test('edit and app_edit take old_text, new_text and edits; only path is required', () => {
  for (const name of ['edit', 'app_edit']) {
    const tool = [...TOOLS, ...DEV_TOOLS].find((t) => t.name === name);
    assert.equal(tool.parameters.required.join(','), 'path', name);
    assert.equal(tool.parameters.properties.edits.items.required.join(','), 'old_text,new_text', name);
  }
});

test('todo takes a list of content and status, with the three statuses', () => {
  const todo = DEV_TOOLS.find((t) => t.name === 'todo');
  assert.equal(todo.parameters.required.join(','), 'todos');
  assert.equal(todo.parameters.properties.todos.items.properties.status.enum.join(','), 'pending,in_progress,completed');
});
