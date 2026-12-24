// The tools the model may call. Each maps to bridge calls (fs-tools.js, web.js). `kind` decides the safety path:
// read runs at once, write keeps a copy for Undo first (file-undo.js), ask shows a card with a button because the call
// needs a real tap (picking a folder, copying to the clipboard), build starts a new app and ends the turn (new-app.js).
// The definitions live in tool-schemas.js; DEV_TOOLS is taken from develop-tools.js, where it is re-exported.
import { TOOLS } from './tool-schemas.js?v=38';
import { DEV_TOOLS } from './develop-tools.js?v=38';

export { TOOLS };

/** The tool set of a workspace: files and documents for Home, the staged app for an app workspace. */
export const toolsFor = (ws) => (ws && ws !== 'home' ? DEV_TOOLS : TOOLS);
export const find = (name, ws) => toolsFor(ws).find((t) => t.name === name);
export const forApi = (ws) => toolsFor(ws).map((t) => ({ type: 'function', function: { name: t.name, description: t.description, parameters: t.parameters } }));
