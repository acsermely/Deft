// barebone-component empty@1.0.0 author=local sha256=bundled
import { html } from '/_barebone/v1/dom.js';

export function empty(title, body) {
  return html`<section class="bb-empty"><h2>${title}</h2><p>${body}</p></section>`;
}
