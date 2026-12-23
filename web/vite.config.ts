import { existsSync, createReadStream, readdirSync, statSync } from 'node:fs';
import { resolve } from 'node:path';
import adapter from '@sveltejs/adapter-cloudflare';
import { sveltekit } from '@sveltejs/kit/vite';
import tailwindcss from '@tailwindcss/vite';
import { defineConfig, type Plugin } from 'vite';

const apkCandidates = [
	// The one Barebone build barebone.dev offers: the release APK if built, else the debug one.
	resolve(import.meta.dirname, '../android/app/build/outputs/apk/release/app-release.apk'),
	resolve(import.meta.dirname, '../android/app/build/outputs/apk/debug/app-debug.apk')
];

// The desktop packages built on this machine, under the names barebone.dev/download/ serves them.
const desktopDist = resolve(import.meta.dirname, '../desktop/dist');
const desktopFiles: Record<string, RegExp> = {
	'barebone.deb': /^barebone_.*_amd64\.deb$/,
	'barebone.pkg.tar.zst': /^barebone-\d.*-x86_64\.pkg\.tar\.zst$/,
	'Barebone-mac.zip': /^Barebone-mac\.zip$/
};

function localDesktopDev(): Plugin {
	return {
		name: 'barebone-local-desktop',
		configureServer(server) {
			server.middlewares.use((req, res, next) => {
				const name = req.url?.split('?')[0].match(/^\/download\/([^/]+)$/)?.[1] ?? '';
				if (!Object.hasOwn(desktopFiles, name)) return next();
				const built = existsSync(desktopDist) ? readdirSync(desktopDist).filter((f) => desktopFiles[name].test(f)) : [];
				if (built.length === 0) {
					res.statusCode = 404;
					res.end('Not built on this machine yet. See desktop/scripts/');
					return;
				}
				const file = resolve(desktopDist, built.sort().at(-1)!);
				res.setHeader('content-type', 'application/octet-stream');
				res.setHeader('content-disposition', `attachment; filename="${name}"`);
				res.setHeader('content-length', String(statSync(file).size));
				if (req.method === 'HEAD') res.end();
				else createReadStream(file).pipe(res);
			});
		}
	};
}

function localApkDev(): Plugin {
	return {
		name: 'barebone-local-apk',
		configureServer(server) {
			server.middlewares.use((req, res, next) => {
				if (req.url?.split('?')[0] !== '/barebone.apk') return next();
				const file = apkCandidates.find((path) => existsSync(path));
				if (!file) {
					res.statusCode = 404;
					res.setHeader('content-type', 'text/plain; charset=utf-8');
					res.end('No APK on this machine yet. Build one with ./gradlew :app:assembleDebug');
					return;
				}
				res.statusCode = 200;
				res.setHeader('content-type', 'application/vnd.android.package-archive');
				res.setHeader('content-disposition', 'attachment; filename="Barebone.apk"');
				res.setHeader('content-length', String(statSync(file).size));
				createReadStream(file).pipe(res);
			});
		}
	};
}

// The adapter turns every static file into one _routes.json exclude rule, and Pages allows 100 rules in all. The
// coding-agent skill (static/skill, from scripts/build-app-skill.ts) is about 70 files, so the static folders and
// files are excluded by their top-level name instead: the same files stay static, with far fewer rules.
const staticExcludes = readdirSync(resolve(import.meta.dirname, 'static'), { withFileTypes: true }).map((e) =>
	e.isDirectory() ? `/${e.name}/*` : `/${e.name}`
);

export default defineConfig({
	plugins: [
		localApkDev(),
		localDesktopDev(),
		tailwindcss(),
		sveltekit({
			adapter: adapter({
				fallback: 'plaintext',
				routes: {
					include: ['/*'],
					exclude: ['<build>', '<prerendered>', ...staticExcludes]
				}
			}),
			prerender: {
				handleHttpError: ({ path, message }) => {
					if (path === '/barebone.apk') return;
					throw new Error(message);
				}
			},
			compilerOptions: {
				runes: ({ filename }) =>
					filename.split(/[/\\]/).includes('node_modules') ? undefined : true
			}
		})
	]
});
