// Preview's real Bluetooth on the Agent's side: decides whether this Preview answers ble.* on the real radio (preview-phone.js
// holds the rules) and wires the realPhone to the bridge. Kept out of sandbox.js, which runs the frames.
import { call, capabilities, inLauncher, on, supports } from '/_barebone/v1/bridge.js';
import { realPhone, realPrefixes } from './preview-phone.js?v=39';

/**
 * The real-device answers for a Preview of an app with these capability ids: { declaresBle, real (the prefixes), phone (the
 * realPhone, or null) }. `forward` posts a message to the frame. The Agent's own ble.central state decides: without a grant
 * or a way to ask for one, the frame keeps its sample devices.
 */
// DEVICE-UNCHECKED (preview bluetooth): on a phone with a Bluetooth LE radio, a Preview of an app that declares ble.central
// scans and connects for real, and its events reach the frame; check that the clean-up on close leaves no scan or connection.
export async function realFor(ids, forward) {
  const declaresBle = ids.includes('ble.central');
  const bridge = inLauncher();
  const supportsBleState = bridge && supports('ble.state');
  const caps = declaresBle && supportsBleState ? await capabilities().catch(() => []) : [];
  const agentState = (Array.isArray(caps) ? caps : []).find((c) => c?.id === 'ble.central')?.state;
  const real = realPrefixes({ declaresBle, bridge, supportsBleState, agentState });
  return { declaresBle, real, phone: real.length ? realPhone({ send: call, on, forward }) : null };
}
