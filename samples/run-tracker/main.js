// Run Tracker (sample): records a run with the screen off. Starts a foreground service of
// type location (foreground.start), watches the location while that service runs (location.watchBackground, part of `location`),
// draws the route as an SVG polyline and adds up the distance. The track is kept in localStorage.
import '/_barebone/v1/motion.js';
import { on } from '/_barebone/v1/bridge.js';
import { state, hasBridge, start, stop, clear, onFix, onStopped } from './recorder.js';
import { draw, show, log } from './view.js';

const $ = (id) => document.getElementById(id);

$('start').addEventListener('click', () => start());
$('stop').addEventListener('click', () => stop());
$('clear').addEventListener('click', () => clear());

if (hasBridge()) {
  on('location.fix', onFix);
  on('foreground.stopped', onStopped);
} else {
  log('No barebone: open this app in Barebone.');
}

draw(state.track);
show(state.track, state.running);
