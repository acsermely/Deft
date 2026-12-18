// Which catalog apps are installed, through the apps.web capability (asked the first time).
import { ready, call, inLauncher } from '/_barebone/v1/bridge.js';

export const origin = (app) => new URL(app.url).origin;

/** A Set of the installed apps' origins, or null outside Barebone or without the grant (every app keeps Install). */
export async function installedOrigins(apps) {
  if (!inLauncher()) return null;
  try {
    await ready();
    return new Set(await call('apps.webInstalled', { origins: apps.map(origin) }));
  } catch {
    return null;
  }
}
