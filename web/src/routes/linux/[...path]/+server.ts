// The apt and pacman repositories, from R2 under the same names (scripts/publish-desktop.sh uploads them).
import { error } from '@sveltejs/kit';
import type { RequestHandler } from './$types';

export const prerender = false;

export const GET: RequestHandler = async ({ params, platform, request }) => {
	const bucket = platform?.env?.APK;
	if (!bucket) error(503, 'Download storage is not configured');
	const name = params.path.split('/').at(-1) ?? '';
	// Packages carry their version in the name and by-hash files their hash, so those never change. The rest is asked for
	// again every time: an old index next to a new signature is an error for apt and pacman.
	const fixed = /\.(deb|pkg\.tar\.zst)(\.sig)?$/.test(name) || params.path.includes('/by-hash/');
	const etag = request.headers.get('if-none-match');
	const object = await bucket.get(`linux/${params.path}`);
	if (!object) error(404, 'No such file');
	const headers = {
		'content-type': 'application/octet-stream',
		'last-modified': object.uploaded.toUTCString(),
		// no-transform: a signed file has to arrive byte for byte.
		'cache-control': fixed ? 'public, max-age=31536000, immutable, no-transform' : 'no-cache, no-transform',
		etag: object.httpEtag
	};
	const since = Date.parse(request.headers.get('if-modified-since') ?? '');
	const same = etag ? etag === object.httpEtag : since >= Math.floor(object.uploaded.getTime() / 1000) * 1000;
	if (same) {
		await object.body.cancel();
		return new Response(null, { status: 304, headers });
	}
	return new Response(object.body as unknown as ReadableStream, {
		headers: { ...headers, 'content-length': String(object.size) }
	});
};
