// The todo tool of an app workspace. The list lives in the call's own arguments (the chat shows them), so nothing is
// stored here: this checks the list and answers with a one-line summary and the list.
export const TODO_STATUS = ['pending', 'in_progress', 'completed'];
const MAX_TODOS = 30;
const MAX_TEXT = 200;

/** Returns the list as { content, status } rows, or throws an Error that names the todo at fault. */
export function checkTodos(list) {
  if (!Array.isArray(list)) throw new Error('todos must be a list of { content, status }.');
  if (list.length > MAX_TODOS) throw new Error(`At most ${MAX_TODOS} todos. Group the small steps.`);
  let active = 0;
  const todos = list.map((t, i) => {
    const n = `todo ${i + 1}`;
    if (!t || typeof t !== 'object' || Array.isArray(t)) throw new Error(`${n}: must be an object with content and status.`);
    const content = typeof t.content === 'string' ? t.content.trim() : '';
    if (!content) throw new Error(`${n}: content is empty.`);
    if (content.length > MAX_TEXT) throw new Error(`${n}: content is longer than ${MAX_TEXT} characters.`);
    if (!TODO_STATUS.includes(t.status)) throw new Error(`${n}: status must be pending, in_progress or completed.`);
    if (t.status === 'in_progress') active++;
    return { content, status: t.status };
  });
  if (active > 1) throw new Error('Only one todo can be in_progress at a time.');
  return todos;
}

const MARK = { completed: '[x]', in_progress: '[~]', pending: '[ ]' };

/** One summary line, then one line per todo. */
export function todoReport(todos) {
  const count = (s) => todos.filter((t) => t.status === s).length;
  const head = `Todo: ${count('completed')} done, ${count('in_progress')} in progress, ${count('pending')} pending.`;
  return [head, ...todos.map((t) => `${MARK[t.status]} ${t.content}`)].join('\n');
}
