// barebone-component notice@1.0.0 author=local sha256=bundled
import { html } from '/_barebone/v1/dom.js';

export function notice(text) {
  return html`<p class="bb-alert" role="status">${text}</p>`;
}
