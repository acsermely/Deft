// Sample content and the starting state of the desktop-preview mock.
export const SAMPLE = [
  '## Plan\n\nI will add a **timer** screen to `notes`, then check it. Steps:\n\n1. Create `timer.js` with the countdown\n2. Link it from the *main* page\n   - keep the existing tabs\n   - add a `bb-tabbar` entry\n3. Run the app and look at it\n\n',
  '```js\nimport { signal } from \'/_barebone/v1/core.js\';\nexport const left = signal(60);\nexport function tick() {\n  left.value = Math.max(0, left.value - 1);\n}\n```\n\n',
  '| File | Change |\n| --- | --- |\n| `timer.js` | new |\n| `index.html` | link added |\n\n',
  '> The timer survives a screen turn. It stops when the app is closed.\n\nMore in the [design notes](https://barebone.example/notes) or at https://example.com/docs, not <script>alert(1)</script> or [bad](' + 'java' + 'script:alert(1)).\n',
].join('');

const SAVED_MODELS = [
  { id: 'anthropic/claude-sonnet-5.5', label: 'Claude Sonnet 5.5', free: false },
  { id: 'anthropic/claude-haiku-5.5', label: 'Claude Haiku 5.5', free: false },
  { id: 'openrouter/free-model', label: 'Free model', free: true },
];

export function fail(code, message) {
  return Object.assign(new Error(message), { code });
}

export const dot = (c) => `data:image/svg+xml;utf8,${encodeURIComponent(`<svg xmlns="http://www.w3.org/2000/svg" width="56" height="56"><rect width="56" height="56" fill="${c}"/></svg>`)}`;

export function createDb() {
  const q = new URLSearchParams(location.search);
  let nextId = 100;
  const id = (p) => `${p}${nextId++}`;
  const session = (title, saved = true) => ({ id: id('s'), title, updatedAt: Date.now() - 3600000, busy: false, pending: false, unread: false, saved });
  const mkTab = (tid, ws, title, extra = {}) => ({
    id: tid, workspaceId: ws, title, empty: false, busy: false, pending: false, hasProposal: false, snippet: null, state: 'idle', error: null,
    sessionId: null, sessionTitle: '', sessionBlank: true, unread: false, unreadOther: false, contextTokens: 0,
    sessions: [], lines: [], pendingTools: [], staged: [], ...extra,
  });
  const home = mkTab('home', 'home', 'Home');
  const s0 = session('Home chat');
  Object.assign(home, { sessionId: s0.id, sessionTitle: 'Home chat', sessions: [s0], sessionBlank: false, contextTokens: 6200,
    lines: [
      { id: 'l1', role: 'user', text: 'What apps do I have?', attachments: [] },
      { id: 'l2', role: 'assistant', text: 'You have **two** workspaces: `notes` and `clock`.\n\nAsk me to change either one.', attachments: [] },
    ] });
  const notes = mkTab('notes', 'notes', 'notes');
  const n1 = session('Dark mode');
  const n2 = session('Timer screen', false);
  Object.assign(notes, { sessionId: n2.id, sessionTitle: 'Timer screen', sessions: [n2, n1], contextTokens: 71000 });
  const clock = mkTab('clock', 'clock', 'clock', { state: 'working', snippet: 'Editing alarm.js' });
  const c1 = session('Alarm tweaks');
  Object.assign(clock, { sessionId: c1.id, sessionTitle: 'Alarm tweaks', sessions: [c1], unread: true, sessionBlank: false });
  const empty = mkTab('empty1', 'empty1', 'New', { empty: true });
  return {
    selectedId: q.has('empty') ? 'empty1' : 'home',
    tabs: [home, notes, clock, empty],
    drafts: {},
    refused: q.has('refused') ? 'The app declares the capability "teleport", which this build does not have.' : null,
    signedIn: !q.has('signedout'),
    agent: { model: 'anthropic/claude-sonnet-5.5', modelLabel: 'Claude Sonnet 5.5', models: SAVED_MODELS, effort: 'medium', efforts: ['minimal', 'low', 'medium', 'high'], fast: false, contextWindow: 200000, freeNote: 'Free model: your prompts may be used for training.', compactFromPercent: 50 },
    listening: false, partial: null, previewOpen: false, previewSlug: null, notificationsAllowed: false,
    workspaces: { recent: [{ slug: 'notes', name: 'notes', path: '/notes' }, { slug: 'clock', name: 'clock', path: '/clock' }], all: [{ slug: 'recipes', name: 'recipes', path: '/recipes' }, { slug: 'budget', name: 'budget', path: '/budget' }], shared: { available: true, canRead: true, root: '/storage/emulated/0/Documents/myapps', folders: [{ slug: 'garden', name: 'garden', path: 'Documents/myapps/garden' }] } },
    maxAttachments: 4,
    _id: id,
    _err: q.has('error'),
  };
}

