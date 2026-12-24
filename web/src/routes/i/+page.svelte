<script lang="ts">
	import { onMount } from 'svelte';
	import mark from '$lib/assets/barebone-mark.svg';
	import { downloads, site } from '$lib/content';
	import { detectPlatform, installHref as hrefFor, iosSteps, missingOnIos, platforms, type Platform } from '$lib/install';
	import InstallPicture from '$lib/components/InstallPicture.svelte';
	import InstallCommand from '$lib/components/InstallCommand.svelte';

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
	// `device` is the visitor's platform and only sets the action buttons. `shown` is the platform whose steps are on
	// screen; the switcher changes it and nothing else. Both start as Android (the server render) and become the
	// detected device in onMount.
	let device = $state<Platform>('android');
	let shown = $state<Platform>('android');
	let pageUrl = $state('');
	// Downloads that are not uploaded: their buttons would lead to an error page.
	let unavailable = $state<string[]>([]);
	// Install was pressed and Barebone did not open.
	let notFound = $state(false);
	let ready = $derived((downloads[device] ?? []).filter((d) => !unavailable.includes(d.href)));
	let missing = $derived(missingOnIos(preview?.capabilities ?? []));
	let href = $derived(src ? hrefFor(device, src, pageUrl) : '/');

	// A browser does not say whether anything opened a barebone: or intent: link. When something does, this page loses the
	// focus or is hidden; if it is still in front after a moment, Barebone is most likely not installed. The browser's own
	// "Open Barebone?" question can look the same, so this only adds a button and never calls it an error.
	const TRIED = 'barebone-install-tried';
	function watchInstall() {
		// Without Barebone, Android opens the link's fallback address, this page, which may load it anew: leave a note.
		if (device === 'android') sessionStorage.setItem(TRIED, String(Date.now()));
		const stop = () => {
			clearTimeout(timer);
			removeEventListener('blur', stop);
			document.removeEventListener('visibilitychange', stop);
			sessionStorage.removeItem(TRIED);
		};
		const timer = setTimeout(() => {
			stop();
			notFound = true;
		}, 2000);
		addEventListener('blur', stop);
		document.addEventListener('visibilitychange', stop);
	}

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

	// The manifest the page links with <link rel="manifest">, resolved against the page (or its <base href>).
	// Reading the page cross-origin needs the site to send CORS headers on its HTML too, which few do, so this is
	// only the fallback when there is no manifest.json next to the page.
	async function linkedManifest(page: string): Promise<{ manifest: unknown; url: string }> {
		const response = await fetch(page);
		if (!response.ok) throw new Error(`${page} returned ${response.status}`);
		const doc = new DOMParser().parseFromString(await response.text(), 'text/html');
		const href = doc.querySelector('link[rel~="manifest" i][href]')?.getAttribute('href');
		if (!href) throw new Error('no <link rel="manifest">');
		const baseHref = doc.querySelector('base[href]')?.getAttribute('href');
		const url = new URL(href, baseHref ? new URL(baseHref, response.url || page) : response.url || page).href;
		return { manifest: await getJson(url), url };
	}

	// Any failure here keeps the host-only view.
	async function loadPreview(folder: URL, page: string): Promise<Preview> {
		let found: { manifest: unknown; url: string };
		try {
			const url = new URL('manifest.json', folder).href;
			found = { manifest: await getJson(url), url };
		} catch {
			found = await linkedManifest(page);
		}
		const manifest = found.manifest;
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
		// Manifest URLs resolve against the manifest's own address.
		const iconUrl = icon ? new URL((icon as { src: string }).src, found.url).href : '';
		const name = typeof m.name === 'string' ? m.name : typeof m.short_name === 'string' ? m.short_name : 'Untitled app';

		return { name, iconUrl, capabilities };
	}

	onMount(() => {
		let cancelled = false;
		pageUrl = location.href;
		device = detectPlatform(navigator.userAgent, navigator.maxTouchPoints);
		shown = device;
		if (device === 'android') {
			notFound = Date.now() - Number(sessionStorage.getItem(TRIED) ?? 0) < 10_000;
			sessionStorage.removeItem(TRIED);
		}
		const raw = new URLSearchParams(location.hash.replace(/^#/, '')).get('src');
		const folder = raw ? siteBase(raw) : null;
		src = folder ? raw : null;
		if (!folder || !raw) return;

		base = raw;
		host = folder.host;

		for (const { href } of [...(downloads.mac ?? []), ...(downloads.linux ?? [])]) {
			fetch(href, { method: 'HEAD' })
				.then((r) => {
					if (!r.ok) unavailable.push(href);
				})
				.catch(() => {
					// Offline: keep the button, the download itself will say what is wrong.
				});
		}

		loadPreview(folder, raw)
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

		<!-- Install where Barebone runs, the browser where it does not. iPhone has no install to offer: its button comes
		after the steps. -->
		{#if device === 'windows'}
			<a class="btn btn-primary btn-lg mt-10 font-semibold" href={base} rel="external">Open in browser</a>
		{:else if device !== 'ios'}
			<div class="mt-10 flex flex-wrap items-center gap-3" aria-live="polite">
				<a class="btn btn-primary btn-lg font-semibold" href={href} onclick={watchInstall}>Install</a>
				{#if notFound}
					{#if ready.length === 1 && device !== 'mac'}
						<a class="btn btn-lg border-line-strong btn-secondary font-medium" href={ready[0].href} download={ready[0].file} rel="external">Get Barebone</a>
					{:else}
						<!-- A command, several packages to choose from, or none yet: How to install shows which. -->
						<button
							type="button"
							class="btn btn-lg border-line-strong btn-secondary font-medium"
							onclick={() => {
								shown = device;
								document.getElementById('how-to-install')?.scrollIntoView();
							}}
						>
							Get Barebone
						</button>
					{/if}
				{/if}
			</div>
		{/if}

		<section class="mt-14" aria-labelledby="how-to-install">
			<h2 id="how-to-install" class="font-semibold">How to install</h2>
			<div role="group" aria-label="See the steps for another device" class="mt-4 flex flex-wrap gap-2">
				{#each platforms as p (p.id)}
					<button
						type="button"
						class="btn min-h-11 btn-sm font-medium {shown === p.id ? 'btn-secondary border-line-strong' : 'btn-ghost'}"
						aria-pressed={shown === p.id}
						onclick={() => (shown = p.id)}
					>
						{p.label}
					</button>
				{/each}
			</div>

			{#if shown === 'ios'}
				<p class="mt-6 leading-relaxed">
					{device === 'ios' ? 'Open the app in Safari with the button below, then:' : 'Open the app in Safari, then:'}
				</p>
			{:else if shown === 'windows'}
				<p class="mt-6 leading-relaxed">Not supported yet.</p>
			{:else}
				{@const files = (downloads[shown] ?? []).filter((d) => !unavailable.includes(d.href))}
				{@const byCommand = (shown === 'linux' || shown === 'mac') && files.length > 0}
				<p class="mt-6 leading-relaxed">
					{byCommand ? 'Paste this into a terminal' : 'Get Barebone'}, then {shown === device ? 'press Install above' : 'open this link there'}.
				</p>
				{#if byCommand}
					<div class="mt-4"><InstallCommand /></div>
					<p class="mt-4 text-sm text-ink-muted">
						Or download it:
						{#each files as d, i (d.href)}{i > 0 ? ', ' : ''}<a class="link" href={d.href} download={d.file} rel="external">{d.label}</a>{/each}
					</p>
				{:else}
					<div class="mt-4 flex flex-wrap gap-3">
						{#each files as d (d.href)}
							<a class="btn btn-lg border-line-strong btn-secondary font-medium" href={d.href} download={d.file} rel="external">{d.label}</a>
						{:else}
							<p class="text-ink-muted">Download coming soon.</p>
						{/each}
					</div>
				{/if}
			{/if}

			{#if shown === 'ios'}
				<ol class="mt-5 list-decimal space-y-5 pl-5 leading-relaxed">
					{#each iosSteps as step}
						<li>
							{step.text}
							{#if step.picture}
								<div class="mt-3">
									<InstallPicture kind={step.picture} name={preview?.name ?? host ?? ''} iconUrl={preview?.iconUrl ?? ''} />
								</div>
							{/if}
						</li>
					{/each}
				</ol>
			{/if}

			<!-- The browser installs the page that is open: Add to Home Screen here would install barebone.dev, not the app. So
			the visitor reads the steps first and leaves for the app's own site after them. -->
			{#if device === 'ios' && shown === 'ios'}
				<a class="btn btn-primary btn-lg mt-10 font-semibold" href={href} rel="external">Install with these steps</a>
			{/if}

			{#if missing.length > 0 && shown === 'ios'}
				<div class="mt-10 rounded-box border border-warning bg-warning/10 p-5">
					<h3 class="flex items-center gap-2.5 text-lg font-semibold text-warning">
						<svg viewBox="0 0 24 24" class="size-6 shrink-0" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
							<path d="M12 3.5 2.5 20h19L12 3.5ZM12 10v4.5M12 17.2v.1" />
						</svg>
						What you're missing on iPhone
					</h3>
					<p class="mt-3 leading-relaxed">
						Apple doesn't give web apps access to these, so they won't work:
					</p>
					<ul class="mt-3 space-y-2">
						{#each missing as cap}
							<li class="flex gap-2.5"><span class="text-warning" aria-hidden="true">✕</span>{cap.reason || cap.id}</li>
						{/each}
					</ul>
				</div>
			{/if}
		</section>
	{/if}
</main>

<footer class="mt-auto border-t border-line">
	<div class="mx-auto w-full max-w-6xl px-5 py-10">
		<p class="text-sm text-ink-muted">{site.tagline}</p>
	</div>
</footer>
