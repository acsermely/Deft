// Streams Barebone for Mac and Linux from R2, under the names scripts/publish-desktop.sh uploads. The APK has its own
// address, /barebone.apk. A file that is not uploaded yet answers 404, and the install page then does not offer it.
import { error } from '@sveltejs/kit';
import type { RequestHandler } from './$types';

export const prerender = false;

const TYPES: Record<string, string> = {
	'barebone.deb': 'application/vnd.debian.binary-package',
	'barebone.pkg.tar.zst': 'application/zstd',
	'Barebone-mac.zip': 'application/zip',
	// The newest version, its checksum and signature: what installed copies read (desktop/src/update.rs).
	'Barebone-mac.json': 'application/json',
	// The same for Android (update/AppUpdate.kt); the APK itself is at /barebone.apk.
	'Barebone-android.json': 'application/json'
};

export const GET: RequestHandler = async ({ params, platform }) => {
	const type = Object.hasOwn(TYPES, params.file) ? TYPES[params.file] : undefined;
	if (!type) error(404, 'No such download');
	const bucket = platform?.env?.APK;
	if (!bucket) error(503, 'Download storage is not configured');
	const object = await bucket.get(params.file);
	// Cloudflare caches .zip and .zst by their name, also a 404, which would hide a new release for hours.
	if (!object) return new Response('Not published yet', { status: 404, headers: { 'cache-control': 'no-store' } });
	return new Response(object.body as unknown as ReadableStream, {
		headers: {
			'content-type': type,
			'content-length': String(object.size),
			'content-disposition': `attachment; filename="${params.file}"`,
			'cache-control': 'no-cache',
			etag: object.httpEtag
		}
	});
};
