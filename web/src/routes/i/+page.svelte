<script lang="ts">
	import { onMount } from 'svelte';
	import mark from '$lib/assets/barebone-mark.svg';
	import { site } from '$lib/content';

	type Capability = { id: string; reason: string };
	type Preview = {
		name: string;
		iconUrl: string;
		capabilities: Capability[];
	};

	let src = $state<string | null>(null);
	let base = $state<string | null>(null);
	let host = $state<string | null>(null);
	let preview = $state<Preview | null>(null);
	let installHref = $state('/');

	// The site folder the preview reads manifest.json from: https only, query and fragment dropped, a last
	// segment that names a file dropped, always a trailing '/'. The phone itself gets the address as given.
	function siteBase(value: string): URL | null {
		let url: URL;
		try {
			url = new URL(value);
		} catch {
			return null;
		}
		if (url.protocol !== 'https:' || url.username || url.password) return null;
		url.search = '';
		url.hash = '';
		const path = url.pathname;
		const last = path.slice(path.lastIndexOf('/') + 1);
		if (path.endsWith('/')) return url;
		url.pathname = last.includes('.') ? path.slice(0, path.lastIndexOf('/') + 1) : `${path}/`;
		return url;
	}

	async function getJson(url: string): Promise<unknown> {
		const response = await fetch(url);
		if (!response.ok) throw new Error(`${url} returned ${response.status}`);
		return response.json();
	}

	// Any failure here keeps the host-only view.
	async function loadPreview(folder: URL): Promise<Preview> {
		const manifest = await getJson(new URL('manifest.json', folder).href);
		if (!manifest || typeof manifest !== 'object') throw new Error('manifest.json is not an object');
		const m = manifest as Record<string, unknown>;
		// A W3C web app manifest; Barebone reads phone capabilities from its `barebone` member.
		const barebone = m.barebone && typeof m.barebone === 'object' ? (m.barebone as Record<string, unknown>) : {};

		const capabilities: Capability[] = Array.isArray(barebone.capabilities)
			? barebone.capabilities
					.filter((c: unknown): c is { id: unknown; reason?: unknown } => !!c && typeof c === 'object')
					.map((c: { id: unknown; reason?: unknown }) => ({
						id: String(c.id ?? ''),
						reason: typeof c.reason === 'string' ? c.reason : ''
					}))
			: [];
		const icons = Array.isArray(m.icons) ? m.icons : [];
		const icon = icons.find((i: unknown) => !!i && typeof i === 'object' && typeof (i as { src?: unknown }).src === 'string');
		const iconUrl = icon ? new URL((icon as { src: string }).src, folder).href : '';
		const name = typeof m.name === 'string' ? m.name : typeof m.short_name === 'string' ? m.short_name : 'Untitled app';

		return { name, iconUrl, capabilities };
	}

	onMount(() => {
		let cancelled = false;
		const raw = new URLSearchParams(location.hash.replace(/^#/, '')).get('src');
		const folder = raw ? siteBase(raw) : null;
		src = folder ? raw : null;
		if (!folder || !raw) return;

		base = raw;
		host = folder.host;
		// No package= here: it would pin the link to the release app, and the debug build (app.barebone.debug) could not open it.
		installHref = `intent://install?src=${encodeURIComponent(raw)}#Intent;scheme=barebone;S.browser_fallback_url=${encodeURIComponent(location.href)};end`;

		loadPreview(folder)
			.then((result) => {
				if (!cancelled) preview = result;
			})
			.catch(() => {
				// CORS, network or bad JSON: keep the host-only view.
			});

		return () => {
			cancelled = true;
		};
	});
</script>

<svelte:head>
	<title>Open in Barebone · {site.title}</title>
	<meta name="robots" content="noindex" />
</svelte:head>

<header class="border-b border-line bg-base-100">
	<div class="mx-auto flex h-16 w-full max-w-6xl items-center justify-between px-5">
		<a href="/" class="flex items-center text-bone" aria-label="{site.title} home">
			<img src={mark} alt="" class="size-10" />
		</a>
	</div>
</header>

<main class="mx-auto w-full max-w-2xl flex-1 px-5 py-20">
	{#if !src}
		<h1 class="display text-4xl">This link has no app in it.</h1>
		<p class="mt-4 leading-relaxed text-ink-muted">Ask for the install link again, or go to the Barebone home page.</p>
		<a class="btn btn-ghost btn-sm mt-8 font-medium" href="/">Barebone home</a>
	{:else}
		<p class="micro text-ink-muted">Install link</p>
		<h1 class="display mt-4 text-4xl sm:text-5xl">
			{#if preview}{preview.name}{:else}A web app from {host}{/if}
		</h1>
		{#if preview}
			<p class="mt-3 text-ink-muted">
				From {host}
			</p>

			<div class="mt-10 flex items-start gap-5">
				{#if preview.iconUrl}
					<img src={preview.iconUrl} alt="" class="size-20 shrink-0 rounded-box border border-line" />
				{/if}
				<div class="min-w-0">
					<p class="font-semibold">Capabilities</p>
					{#if preview.capabilities.length === 0}
						<p class="mt-2 text-sm text-ink-muted">No phone capabilities requested.</p>
					{:else}
						<ul class="mt-2 space-y-3">
							{#each preview.capabilities as cap}
								<li>
									<p class="font-mono text-sm">{cap.id}</p>
									{#if cap.reason}<p class="text-sm text-ink-muted">{cap.reason}</p>{/if}
								</li>
							{/each}
						</ul>
					{/if}
				</div>
			</div>
		{/if}

		<div class="mt-12 flex flex-wrap items-center gap-3">
			<a class="btn btn-primary btn-lg font-semibold" href={installHref}>Open in Barebone</a>
			<a class="btn btn-ghost btn-lg font-medium" href={site.downloadHref} download="Barebone.apk" rel="external">
				Get Barebone
			</a>
			<a class="btn btn-ghost btn-lg font-medium" href={base} rel="external">Open in browser</a>
		</div>
		<p class="mt-8 text-sm leading-relaxed text-ink-muted">Barebone runs web apps on Android with real phone powers.</p>
	{/if}
</main>

<footer class="mt-auto border-t border-line">
	<div class="mx-auto w-full max-w-6xl px-5 py-10">
		<p class="text-sm text-ink-muted">{site.tagline}</p>
	</div>
</footer>
