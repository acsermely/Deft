// Which install steps and link the /i page shows for a visitor's device.

export type Platform = 'android' | 'ios' | 'mac' | 'linux' | 'windows';

export const platforms: { id: Platform; label: string }[] = [
	{ id: 'android', label: 'Android' },
	{ id: 'ios', label: 'iPhone & iPad' },
	{ id: 'mac', label: 'Mac' },
	{ id: 'linux', label: 'Linux' },
	{ id: 'windows', label: 'Windows' }
];

// Order matters: Android's user agent also says Linux, and iPadOS Safari says Macintosh.
export function detectPlatform(userAgent: string, maxTouchPoints: number): Platform {
	if (/Android/i.test(userAgent)) return 'android';
	if (/iPhone|iPad|iPod/i.test(userAgent)) return 'ios';
	if (/Macintosh/i.test(userAgent)) return maxTouchPoints > 1 ? 'ios' : 'mac';
	if (/Windows/i.test(userAgent)) return 'windows';
	return 'linux';
}

export function installHref(platform: Platform, src: string, pageUrl: string): string {
	switch (platform) {
		case 'android':
			// No package= here: it would pin the link to the release app, and the debug build (app.barebone.debug) could not open it.
			// intent: links exist only on Android; the Mac and Linux apps take the scheme themselves.
			return `intent://install?src=${encodeURIComponent(src)}#Intent;scheme=barebone;S.browser_fallback_url=${encodeURIComponent(pageUrl)};end`;
		case 'mac':
		case 'linux':
			return `barebone://install?src=${encodeURIComponent(src)}`;
		case 'ios':
		case 'windows':
			// Barebone does not exist there, so the site itself opens in the browser.
			return src;
	}
}

// For the Mac and Linux: works out which and installs Barebone (static/install.sh).
export const installCommand = 'curl -fsSL https://barebone.dev/install.sh | sh';

export type PictureKind = 'ios-share' | 'ios-menu' | 'ios-add';

export type Step = { text: string; picture?: PictureKind };

// Only iPhone and iPad take the web app route, because Barebone cannot be there, and only they need steps.
export const iosSteps: Step[] = [
	{ text: 'Tap Share. On newer iPhones, ••• first.', picture: 'ios-share' },
	{ text: 'Tap Add to Home Screen.', picture: 'ios-menu' },
	{ text: 'Tap Add.', picture: 'ios-add' }
];

// Capabilities a web app on the iPhone Home Screen can get another way, through Safari's own web APIs or plain links.
// Everything else in the catalog has no counterpart there, so the page names it as missing.
const iosHas = new Set([
	'camera', 'microphone', 'wasm', 'media.drm', 'media.session', 'clipboard.read', 'location', 'notifications.post', 'push',
	'passkeys', 'payments.request', 'auth.session', 'speech.tts', 'sensors', 'display', 'android.intents.open'
]);

export function missingOnIos<T extends { id: string }>(capabilities: T[]): T[] {
	return capabilities.filter((c) => !iosHas.has(c.id));
}
