// What the frame is told before its app runs: the bridge methods the app may call (its capabilities' methods) and the
// Agent's own answer for the frame, in the config the frame's boot reads. Shared by Preview, app_verify and app_look.
import { catalog } from './lint.js?v=39';

/** The bridge methods as the frame's stand-in phone needs them: [arguments, required ones, kind of answer]. */
async function methods() {
  const out = {};
  for (const [name, m] of Object.entries((await catalog()).methods)) {
    const args = Object.keys(m.args || {});
    const returns = String(m.returns || '');
    out[name] = [args, args.filter((a) => !String(m.args[a]).endsWith('?')), returns.endsWith('[]') ? 'list' : returns === 'null' ? 'null' : 'object'];
  }
  return out;
}

// outcome: how actions end in a check (succeed or fail). real: the method prefixes the frame answers on the real device.
export async function config(ids, check, { outcome = 'succeed', real = [] } = {}) {
  const cat = await catalog();
  const allowed = ids.flatMap((id) => cat.capabilities[id]?.methods || []);
  // gated: the methods that need a capability, so the frame refuses the ones this app did not declare, as the launcher does.
  const gated = Object.values(cat.capabilities).flatMap((c) => c.methods || []);
  return { check, wasm: ids.includes('wasm'), capabilities: ids, build: Object.keys(cat.capabilities), allowed, gated, methods: await methods(), outcome, real };
}
