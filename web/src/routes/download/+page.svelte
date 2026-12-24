<script lang="ts">
	import { onMount } from 'svelte';
	import mark from '$lib/assets/barebone-mark.svg';
	import InstallCommand from '$lib/components/InstallCommand.svelte';
	import { downloads, site } from '$lib/content';
	import { detectPlatform, platforms, type Platform } from '$lib/install';

	const needs: Record<Platform, string> = {
		android: site.android,
		mac: 'macOS 14 or newer, on a Mac with Apple silicon (M1 or later)',
		linux: 'Ubuntu 24.04, Debian 13 or newer, or Arch, on a 64-bit PC',
		ios: '',
		windows: ''
	};

	// The visitor's own platform comes first; the server render has the usual order.
	let device = $state<Platform | null>(null);
	const usual: Platform[] = ['android', 'mac', 'ios', 'linux', 'windows'];
	const rank = (id: Platform) => (id === device ? -1 : usual.indexOf(id));
	let order = $derived([...platforms].sort((a, b) => rank(a.id) - rank(b.id)));
	// Which downloads are uploaded; null until the check is back.
	let uploaded = $state<string[] | null>(null);
	const files = (id: Platform) => (downloads[id] ?? []).filter((d) => id === 'android' || uploaded?.includes(d.href));

	onMount(async () => {
		device = detectPlatform(navigator.userAgent, navigator.maxTouchPoints);
		const hrefs = [...(downloads.mac ?? []), ...(downloads.linux ?? [])].map((d) => d.href);
		const found = await Promise.all(
			hrefs.map(async (href) => (await fetch(href, { method: 'HEAD' }).catch(() => null))?.ok ?? false)
		);
		uploaded = hrefs.filter((_, i) => found[i]);
	});
</script>

<svelte:head>
	<title>Download · {site.title}</title>
</svelte:head>

<header class="border-b border-line bg-base-100">
	<div class="mx-auto flex h-16 w-full max-w-6xl items-center justify-between px-5">
		<a href="/" class="flex items-center text-bone" aria-label="{site.title} home">
			<img src={mark} alt="" class="size-10" />
		</a>
	</div>
</header>

<main class="mx-auto w-full max-w-2xl flex-1 px-5 py-16 sm:py-20">
	<h1 class="display text-4xl sm:text-5xl">Download Barebone.</h1>

	<div class="mt-10">
		{#each order as p (p.id)}
			{@const ready = files(p.id)}
			<section class="border-t border-line py-8" aria-labelledby="for-{p.id}">
				<h2 id="for-{p.id}" class="text-xl font-semibold">{p.label}</h2>
				{#if needs[p.id]}<p class="mt-1 text-sm text-ink-muted">{needs[p.id]}</p>{/if}

				{#if p.id === 'windows'}
					<p class="mt-3 text-ink-muted">Not supported yet.</p>
				{:else if p.id === 'ios'}
					<p class="mt-3 leading-relaxed text-ink-muted">
						Barebone can't run here. Open an app's install link instead: it shows how to add the app to your Home Screen.
					</p>
				{:else if ready.length === 0}
					<p class="mt-3 text-ink-muted">{uploaded ? 'Coming soon.' : 'Checking…'}</p>
				{:else if p.id === 'linux' || p.id === 'mac'}
					<p class="mt-4 leading-relaxed">Open a terminal, paste this line and press Enter:</p>
					<div class="mt-3"><InstallCommand /></div>
					<p class="mt-3 text-sm leading-relaxed text-ink-muted">
						{p.id === 'mac'
							? 'It installs Barebone and opens it. Barebone finds its own updates.'
							: "It installs Barebone and asks for your password. Updates then come with your system's own."}
					</p>
					<p class="mt-3 text-sm text-ink-muted">
						{p.id === 'mac' ? 'Or without a terminal:' : 'Or download the package:'}
						{#each ready as d, i (d.href)}{i > 0 ? ', ' : ''}<a class="link" href={d.href} download={d.file} rel="external">{d.label}</a>{/each}{#if p.id === 'mac'}. Move it to Applications and open it. macOS blocks it the first time: go to System
							Settings, Privacy &amp; Security, and choose Open Anyway.{/if}
					</p>
				{:else}
					<a class="btn btn-primary btn-lg mt-5 font-semibold" href={ready[0].href} download={ready[0].file} rel="external">{ready[0].label}</a>
					<p class="mt-3 text-sm text-ink-muted">
						Open the downloaded file to install it.
					</p>
				{/if}
			</section>
		{/each}
	</div>
</main>

<footer class="mt-auto border-t border-line">
	<div class="mx-auto w-full max-w-6xl px-5 py-10">
		<p class="text-sm text-ink-muted">{site.tagline}</p>
	</div>
</footer>
