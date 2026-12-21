export const site = {
	title: 'Barebone',
	tagline: 'Limitless creation is back.',
	description: 'Web apps with real Android powers. Build them with an agent, share them with one link. Each app is secure and only touches what you allow.',
	version: '0.1.0',
	android: 'Android 11+',
	downloadHref: '/deft.apk'
};

export const steps = [
	{
		title: 'Build it.',
		body: 'HTML, JS and a manifest. Or describe it to the agent.'
	},
	{
		title: 'Host it.',
		body: 'One command. Any static host.'
	},
	{
		title: 'Share the link.',
		body: 'Users see what it asks for, then install.'
	}
];

export const capabilities = [
	{ title: 'Contacts', note: 'Read and edit' },
	{ title: 'Files', note: 'Folders you pick' },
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
		asks: ['Bluetooth (scan and advertise)', 'Run in the background', 'Notifications'],
		installHref: 'https://deft.fyi/i#src=https%3A%2F%2Flocalchat.app.acsermely.hu%2F'
	},
	{
		id: 'three-tps',
		name: 'Fireball Duel',
		line: 'A 3D fireball duel between two phones over Bluetooth.',
		asks: ['Bluetooth (scan and advertise)'],
		installHref: 'https://deft.fyi/i#src=https%3A%2F%2Fthree-tps.app.acsermely.hu%2F'
	}
];
