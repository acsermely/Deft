// Static index of the settings, used by the search field on the top-level page. k is the data-key of the row to highlight.
export const SEARCH = [
  { r: 'apps', k: 'apps', t: 'Apps & permissions', g: 'Settings', w: 'apps websites permissions grants' },
  { r: 'appearance', k: 'accent', t: 'Accent color', g: 'Appearance', w: 'theme colour palette preset' },
  { r: 'appearance', k: 'appearance', t: 'Dark mode', g: 'Appearance', w: 'light dark auto theme' },
  { r: 'appearance', k: 'reduce-transparency', t: 'Reduce transparency', g: 'Appearance', w: 'blur glass solid' },
  { r: 'appearance', k: 'monochrome', t: 'Monochrome icons', g: 'Appearance', w: 'icons grey colour' },
  { r: 'home', k: 'text-size', t: 'Text size', g: 'Home & dock', w: 'font type scale' },
  { r: 'home', k: 'recents', t: 'Recent apps', g: 'Home & dock', w: 'recents dock count' },
  { r: 'home', k: 'wallpaper', t: 'Wallpaper colour', g: 'Home & dock', w: 'background hex' },
  { r: 'home', k: 'search-center', t: 'Search at the centre', g: 'Home & dock', w: 'search bar position' },
  { r: 'defaults', k: 'home-app', t: 'Home app', g: 'Default apps & links', w: 'launcher home set up' },
  { r: 'defaults', k: 'default-apps', t: 'Default apps', g: 'Default apps & links', w: 'browser sms dialer roles' },
  { r: 'defaults', k: 'custom-tabs', t: 'Open links in Custom Tabs', g: 'Default apps & links', w: 'browser tabs web links' },
  { r: 'defaults', k: 'fallback-browser', t: 'Fallback browser', g: 'Default apps & links', w: 'browser package' },
  { r: 'agent', k: 'agent-signin', t: 'Sign in to the agent', g: 'Agent', w: 'api key account' },
  { r: 'agent', k: 'model', t: 'Model', g: 'Agent', w: 'ai llm quick balanced deep' },
  { r: 'agent', k: 'effort', t: 'Effort', g: 'Agent', w: 'reasoning low medium high' },
  { r: 'agent', k: 'web-read', t: 'Read the web', g: 'Agent', w: 'internet fetch pages' },
  { r: 'agent', k: 'max-tokens', t: 'Max output tokens', g: 'Agent', w: 'reply length' },
  { r: 'privacy', k: 'activity', t: 'Activity log', g: 'Privacy & activity', w: 'calls history log use' },
  { r: 'storage', k: 'limits', t: 'File and app limits', g: 'Storage & limits', w: 'size max files bytes' },
  { r: 'advanced', k: 'config-files', t: 'Edit config files', g: 'Advanced', w: 'toml raw settings' },
  { r: 'advanced', k: 'reset', t: 'Reset settings', g: 'Advanced', w: 'defaults restore backup' },
  { r: 'about', k: 'version', t: 'Version', g: 'About', w: 'build release debug' },
];

/** True when every word of the query appears in the entry's title, group or keywords. */
export function matches(e, q) {
  const hay = `${e.t} ${e.g} ${e.w}`.toLowerCase();
  return q.toLowerCase().split(/\s+/).every((word) => hay.includes(word));
}
