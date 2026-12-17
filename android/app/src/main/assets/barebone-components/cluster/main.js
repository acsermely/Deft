// barebone-component cluster@1.0.0 author=local sha256=bundled
import { html } from '/_barebone/v1/dom.js';

export function cluster(title, action) {
  return html`<header class="bb-cluster"><h1>${title}</h1>${action}</header>`;
}
