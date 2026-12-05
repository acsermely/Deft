<script lang="ts">
	import { onMount } from 'svelte';
	import mark from '$lib/assets/deft-mark.svg';
	import { site } from '$lib/content';

	type Capability = { id: string; reason: string };
	type Preview = {
		name: string;
		version: string;
		iconUrl: string;
		capabilities: Capability[];
		network: string[];
		signed: boolean;
		installLabel: string | null;
	};

	let src = $state<string | null>(null);
	let base = $state<string | null>(null);
	let host = $state<string | null>(null);
	let preview = $state<Preview | null>(null);
	let installHref = $state('/');

	// The site folder, the way the phone reads an install link (Kotlin InstallLink.siteBase): https
	// only, query and fragment dropped, a last segment that names a file dropped, always a trailing '/'.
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

	function readSource(hash: string): URL | null {
		const value = new URLSearchParams(hash.replace(/^#/, '')).get('src');
		return value ? siteBase(value) : null;
	}

	// Install size from deft-package.json: every entry needs a numeric size, else no label.
	function installLabel(listing: unknown): string | null {
		const manifest = listing && typeof listing === 'object' && 'manifest' in listing ? listing.manifest : null;
		const files = manifest && typeof manifest === 'object' && 'files' in manifest ? manifest.files : null;
		if (!Array.isArray(files) || files.length === 0) return null;
		let bytes = 0;
		for (const entry of files) {
			const size = entry && typeof entry === 'object' && 'size' in entry ? entry.size : undefined;
			if (typeof size !== 'number' || !Number.isFinite(size) || size < 0) return null;
			bytes += size;
		}
		// 1 MB is 1,000,000 bytes here.
		const amount = bytes >= 1_000_000 ? `${(bytes / 1_000_000).toFixed(1)} MB` : `${Math.round(bytes / 1_000)} KB`;
		return `${amount} · ${files.length} ${files.length === 1 ? 'file' : 'files'}`;
	}

	async function getJson(url: string): Promise<unknown> {
		const response = await fetch(url);
		if (!response.ok) throw new Error(`${url} returned ${response.status}`);
		return response.json();
	}

	// Any failure here keeps the host-only view.
	async function loadPreview(folder: URL): Promise<Preview> {
		const [manifest, listing] = await Promise.all([
			getJson(new URL('manifest.json', folder).href),
			getJson(new URL('deft-package.json', folder).href)
		]);
		if (!manifest || typeof manifest !== 'object') throw new Error('manifest.json is not an object');
		const m = manifest as Record<string, unknown>;

		const capabilities: Capability[] = Array.isArray(m.capabilities)
			? m.capabilities
					.filter((c: unknown): c is { id: unknown; reason?: unknown } => !!c && typeof c === 'object')
					.map((c: { id: unknown; reason?: unknown }) => ({
						id: String(c.id ?? ''),
						reason: typeof c.reason === 'string' ? c.reason : ''
					}))
			: [];
		const network: string[] = Array.isArray(m.network)
			? m.network.filter((o: unknown): o is string => typeof o === 'string')
			: [];
		const iconUrl =
			typeof m.icon === 'string' && m.icon.length > 0 ? new URL(m.icon, folder).href : '';

		return {
			name: typeof m.name === 'string' ? m.name : 'Untitled app',
			version: typeof m.version === 'string' ? m.version : '',
			iconUrl,
			capabilities,
			network,
			signed: !!listing && typeof listing === 'object' && 'publicKey' in listing && !!listing.publicKey,
			installLabel: installLabel(listing)
		};
	}

	onMount(() => {
		let cancelled = false;
		const folder = readSource(location.hash);
		src = folder?.href ?? null;
		if (!folder) return;

		base = folder.href;
		host = folder.host;
		// No package= here: it would pin the link to the release app, and the debug build (app.deft.debug) could not open it.
		installHref = `intent://install?src=${encodeURIComponent(folder.href)}#Intent;scheme=deft;S.browser_fallback_url=${encodeURIComponent(location.href)};end`;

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
	<title>Open in Deft · {site.title}</title>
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
		<p class="mt-4 leading-relaxed text-ink-muted">Ask for the install link again, or go to the Deft home page.</p>
		<a class="btn btn-ghost btn-sm mt-8 font-medium" href="/">Deft home</a>
	{:else}
		<p class="micro text-ink-muted">Install link</p>
		<h1 class="display mt-4 text-4xl sm:text-5xl">
			{#if preview}{preview.name}{:else}A Deft app from {host}{/if}
		</h1>
		{#if preview}
			<p class="mt-3 text-ink-muted">
				{#if preview.version}Version {preview.version}, from {host}{:else}From {host}{/if}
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

			<div class="mt-10">
				<p class="font-semibold">Network</p>
				{#if preview.network.length === 0}
					<p class="mt-2 text-sm text-ink-muted">No network access</p>
				{:else}
					<ul class="mt-2 space-y-1 font-mono text-sm text-ink-muted">
						{#each preview.network as origin}
							<li class="break-all">{origin}</li>
						{/each}
					</ul>
				{/if}
			</div>

			<p class="mt-10 text-sm font-medium">
				{preview.signed ? 'Signed (Deft checks the signature before installing)' : 'Not signed'}{#if preview.installLabel} · {preview.installLabel}{/if}
			</p>
		{/if}

		<div class="mt-12 flex flex-wrap items-center gap-3">
			<a class="btn btn-primary btn-lg font-semibold" href={installHref}>Open in Deft</a>
			<a class="btn btn-ghost btn-lg font-medium" href={site.downloadHref} download="Deft.apk" rel="external">
				Get Deft
			</a>
			<a class="btn btn-ghost btn-lg font-medium" href={base} rel="external">Open in browser</a>
		</div>
		<p class="mt-8 text-sm leading-relaxed text-ink-muted">Deft runs web apps on Android with real phone powers.</p>
	{/if}
</main>

<footer class="mt-auto border-t border-line">
	<div class="mx-auto w-full max-w-6xl px-5 py-10">
		<p class="text-sm text-ink-muted">{site.tagline}</p>
	</div>
</footer>
