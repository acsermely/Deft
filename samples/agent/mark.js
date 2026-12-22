// The Barebone mark as on the app icon: the button is always the brand orange with its ink arrow, whatever the theme's
// accent; the other dots take the colour of the text around them. The class is on a
// wrapper because dom.js cannot set a changing class on an SVG element.
import { html } from '/_barebone/v1/dom.js';

export const mark = (cls) => html`<span class=${cls}><svg width="100%" height="100%" viewBox="0 0 60 60" aria-hidden="true" fill="currentColor"><g transform="translate(6 6)"><path d="M2,6 a4,4 0 1,0 8,0 a4,4 0 1,0 -8,0 Z M20,6 a4,4 0 1,0 8,0 a4,4 0 1,0 -8,0 Z M38,6 a4,4 0 1,0 8,0 a4,4 0 1,0 -8,0 Z M2,24 a4,4 0 1,0 8,0 a4,4 0 1,0 -8,0 Z M20,24 a4,4 0 1,0 8,0 a4,4 0 1,0 -8,0 Z M38,24 a4,4 0 1,0 8,0 a4,4 0 1,0 -8,0 Z M2,42 a4,4 0 1,0 8,0 a4,4 0 1,0 -8,0 Z M20,42 a4,4 0 1,0 8,0 a4,4 0 1,0 -8,0 Z"/><circle cx="42" cy="42" r="8" fill="#14120F"/><path fill="#E8622C" fill-rule="evenodd" d="M32,42 a10,10 0 1,0 20,0 a10,10 0 1,0 -20,0 Z M38.792,38.545 A1.555,1.555 0 0,1 40.99,36.346 L45.545,40.901 A1.555,1.555 0 0,1 45.545,43.099 L40.99,47.654 A1.555,1.555 0 0,1 38.792,45.455 L42.247,42 Z"/></g></svg></span>`;
