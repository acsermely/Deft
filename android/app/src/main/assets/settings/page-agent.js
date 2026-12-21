// Agent: a sign-in card when signed out; otherwise the account, model list, effort, switches and limits.
import { html, repeat } from '/_barebone/v1/dom.js';
import { request } from './client.js';
import { action, notice, askNumber, cap, cellText, dangerButton, group, note, page, plain, run, section, segmented, sure, toggle } from './ui.js';

function signIn() {
  return html`<article class="bb-card" data-key="agent-signin"><div class="bb-card-body set-stack"><h2 class="bb-title3">Sign in to use the agent</h2><p class="bb-body">The agent writes and edits web apps for you. Your key is stored encrypted on this phone and is never shown here.</p></div><div class="bb-card-actions"><button class="bb-btn" data-primary type="button" @click=${() => run('agent.signIn')}>Sign in with OpenRouter</button><button class="bb-btn bb-btn-soft" type="button" @click=${() => run('agent.pasteKey')}>Paste a key</button></div></article>`;
}

function modelRow(m, current) {
  const on = m.id === current;
  return html`<button class="bb-cell" type="button" role="radio" data-bb-press aria-checked=${on ? 'true' : 'false'} @click=${() => run('agent.set', { model: m.id })}>${cellText(m.label, m.free ? 'Free' : '')}<bb-icon class="set-check" name="check" aria-hidden="true" ?hidden=${!on}></bb-icon></button>`;
}

export async function view() {
  const a = (await request('state.get')).agent;
  if (!a.signedIn) return { title: 'Agent', back: true, body: page('Agent', signIn()) };
  const account = group([
    plain({ title: a.keySource === 'pasted' ? 'Pasted API key' : 'Signed in', sub: a.keySource === 'pasted' ? 'Stored encrypted on this phone' : 'Signed in with your account' }),
    plain({ title: 'Sign out', sub: 'Removes the key from this phone', end: dangerButton('Sign out', 'log-out', () => sure('Sign out of the agent? You will need to sign in again to use it.', { destructive: true, ok: 'Sign out' }, () => run('agent.signOut'))) }),
  ]);
  const models = html`<div class="bb-group" role="radiogroup" aria-label="Model" data-key="model">${repeat(a.models, (m) => m.id, (m) => modelRow(m, a.model))}</div>`;
  return {
    title: 'Agent',
    back: true,
    body: page('Agent', html`
      ${section('Account', account)}
      ${section('Model', html`${models}${a.freeNote ? note(a.freeNote) : null}${a.modelKnown ? null : notice('warning', 'alert-triangle', `The model ${a.model} is not in the list.`)}`)}
      ${section('Effort', segmented('Effort', a.efforts.map((e) => [e, cap(e)]), a.effort, (v) => run('agent.set', { effort: v }), 'effort'))}
      ${section('Behaviour', group([
        toggle({ title: 'Fast mode', sub: 'Quicker replies from the same model', key: 'fast', on: a.fast, change: (on) => run('agent.set', { fast: on }) }),
        toggle({ title: 'Read the web', sub: a.webLabel, key: 'web-read', on: a.webRead, change: (on) => run('agent.set', { webRead: on }) }),
        action({ title: 'Max output tokens', sub: 'Longest single reply', value: `${a.maxTokens}`, key: 'max-tokens', onClick: async () => {
          const n = await askNumber('Max output tokens', a.maxTokens);
          if (n !== null) run('agent.set', { maxTokens: n }, { done: 'Saved' });
        } }),
        action({ title: 'Context window', sub: 'How much of a conversation the agent sees', value: `${a.contextWindow}`, key: 'context', onClick: async () => {
          const n = await askNumber('Context window (tokens)', a.contextWindow);
          if (n !== null) run('agent.set', { contextWindow: n }, { done: 'Saved' });
        } }),
      ]))}`),
  };
}

