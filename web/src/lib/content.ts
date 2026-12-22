const version = '0.3.5';

export const site = {
	title: 'Barebone',
	tagline: 'Limitless creation is back.',
	description: 'Web apps with real Android powers. Build them with an agent, share them with one link. Each app is secure and only touches what you allow.',
	version,
	android: 'Android 11+',
	// Cloudflare keeps a copy of each address for hours; the version makes a new release a new address.
	downloadHref: `/barebone.apk?v=${version}`
};

export const capabilities = [
	{ title: 'Contacts', note: 'Read and edit' },
	{ title: 'Files', note: 'One folder, or all' },
	{ title: 'Calendar', note: 'Events on the device' },
	{ title: 'Alarms', note: 'Ring when the app is closed' },
	{ title: 'Camera & mic', note: 'Photos, video, voice' },
	{ title: 'Location', note: 'Where you are' },
	{ title: 'NFC / BT / USB', note: 'Tags, devices, accessories' },
	{ title: 'Notify', note: 'Real Android notifications' },
	{ title: 'Background', note: 'Runs on triggers you allow' },
	{ title: 'Secure keys', note: 'Kept in the phone’s hardware' }
];

export const tryApps = [
	{
		id: 'localchat',
		name: 'localchat',
		line: 'Chat with nearby phones over Bluetooth, no internet needed.',
		installHref: 'https://barebone.dev/i#src=https%3A%2F%2Flocalchat.app.acsermely.hu%2F'
	},
	{
		id: 'three-tps',
		name: 'Fireball Duel',
		line: 'A 3D fireball duel between two phones over Bluetooth.',
		installHref: 'https://barebone.dev/i#src=https%3A%2F%2Fthree-tps.app.acsermely.hu%2F'
	}
];
