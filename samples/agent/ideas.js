// What the first empty chat offers: the button's words, and the fuller request it sends. They show what a web app here
// can do (3D, motion, sound, the phone's radios), so each asks for something a plain web page or a to-do list would not.
const POWERFUL = [
  ['A 3D space shooter I steer by tilting', 'Build a 3D space shooter in three.js. I steer the ship by tilting the phone and tap to fire. Asteroids and enemies come faster over time, with explosions, sound, a score and a saved high score. Dragging steers too when there is no tilt.'],
  ['A solar system I can fly through', 'Build a 3D solar system in three.js that I can fly through with touch: drag to look, pinch to speed up. Planets orbit with moons and rings, and tapping one flies me there and shows facts about it.'],
  ['A synth I play with my fingers', 'Build a full-screen multi-touch synth with Web Audio. Where I touch sets the pitch and the filter, each finger is a voice, and glowing trails follow my fingers. Add a few sounds, a scale lock and a loop recorder.'],
  ['A radar for Bluetooth near me', 'Build an animated radar that scans for Bluetooth devices near me and shows each as a blip, closer to the centre when its signal is stronger. Tapping a blip shows its name, signal and history.'],
];

// Free models are smaller, and a big request ends in long thinking and broken files. These still move, sound or react to
// the phone, but each is one screen with a few rules, without a library or a permission.
const LIGHT = [
  ['Fireworks wherever I tap', 'Build a full-screen fireworks app on one canvas: each tap launches a firework that bursts into falling, fading sparks in a random colour. Keep the code short and simple, without libraries.'],
  ['A drum pad', 'Build a drum pad with eight big coloured pads. Each plays its own drum sound made with Web Audio and lights up when I tap it. Keep the code short and simple, without libraries or sound files.'],
  ['A marble I roll by tilting', 'Build a game on one canvas where I tilt the phone to roll a marble to a goal. Reaching the goal adds a point and moves it to a random place. Dragging moves the marble when there is no tilt. Keep the code short and simple, without libraries.'],
  ['A snake game I swipe', 'Build a snake game on one canvas. I swipe to turn, eating food makes the snake longer and a little faster, and hitting a wall or itself ends the game. Show the score and a restart button. Keep the code short and simple, without libraries.'],
];

export const ideasFor = (free) => (free ? LIGHT : POWERFUL);
