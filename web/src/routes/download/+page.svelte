<script lang="ts">
	import { onMount } from 'svelte';
	import mark from '$lib/assets/barebone-mark.svg';
	import InstallCommand from '$lib/components/InstallCommand.svelte';
	import { downloads, site } from '$lib/content';
	import { detectPlatform, type Platform } from '$lib/install';

	// The Mac and Linux share a section, because one command installs both.
	type Section = Exclude<Platform, 'mac' | 'linux'> | 'desktop';
	const labels: Record<Section, string> = {
		android: 'Android',
		desktop: 'Mac and Linux',
		ios: 'iPhone & iPad',
		windows: 'Windows'
	};

	// The visitor's own platform comes first; the server render has the usual order.
	let device = $state<Section | null>(null);
	const usual: Section[] = ['android', 'desktop', 'ios', 'windows'];
	let order = $derived(device ? [device, ...usual.filter((id) => id !== device)] : usual);
	// Which downloads are uploaded; null until the check is back.
	let uploaded = $state<string[] | null>(null);
	const files = (id: 'mac' | 'linux') => (downloads[id] ?? []).filter((d) => uploaded?.includes(d.href));

	onMount(async () => {
		const platform = detectPlatform(navigator.userAgent, navigator.maxTouchPoints);
		device = platform === 'mac' || platform === 'linux' ? 'desktop' : platform;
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

{#snippet links(id: 'mac' | 'linux')}
	{#each files(id) as d, i (d.href)}{i > 0 ? ', ' : ''}<a class="link" href={d.href} download={d.file} rel="external">{d.label}</a>{/each}
{/snippet}

{#snippet missing()}
	<p class="mt-2 text-sm text-ink-muted">{uploaded ? 'Coming soon.' : 'Checking…'}</p>
{/snippet}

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
		{#each order as id (id)}
			<section class="border-t border-line py-8" aria-labelledby="for-{id}">
				<h2 id="for-{id}" class="text-xl font-semibold">{labels[id]}</h2>

				{#if id === 'windows'}
					<p class="mt-3 text-ink-muted">Not supported yet.</p>
				{:else if id === 'ios'}
					<p class="mt-3 leading-relaxed text-ink-muted">
						Barebone can't run here. Open an app's install link instead: it shows how to add the app to your Home Screen.
					</p>
				{:else if id === 'android'}
					<p class="mt-1 text-sm text-ink-muted">{site.android}</p>
					{#each downloads.android ?? [] as d (d.href)}
						<a class="btn btn-primary btn-lg mt-5 font-semibold" href={d.href} download={d.file} rel="external">{d.label}</a>
					{/each}
					<p class="mt-3 text-sm text-ink-muted">Open the downloaded file to install it.</p>
				{:else}
					<p class="mt-4 leading-relaxed">Open a terminal, paste this line and press Enter:</p>
					<div class="mt-3"><InstallCommand /></div>

					<h3 class="mt-6 font-semibold">Mac</h3>
					<p class="mt-1 text-sm leading-relaxed text-ink-muted">
						macOS 14 or newer, with Apple silicon (M1 or later). Barebone finds its own updates.
					</p>
					{#if files('mac').length > 0}
						<p class="mt-2 text-sm leading-relaxed text-ink-muted">
							Without a terminal: {@render links('mac')}. Move it to Applications and open it. macOS blocks it the first time: go
							to System Settings, Privacy &amp; Security, and choose Open Anyway.
						</p>
					{:else}
						{@render missing()}
					{/if}

					<h3 class="mt-6 font-semibold">Linux</h3>
					<p class="mt-1 text-sm leading-relaxed text-ink-muted">
						Ubuntu 24.04, Debian 13 or newer, or Arch, on a 64-bit PC. It asks for your password, and updates come with your
						system's own.
					</p>
					{#if files('linux').length > 0}
						<p class="mt-2 text-sm leading-relaxed text-ink-muted">Or download the package: {@render links('linux')}.</p>
					{:else}
						{@render missing()}
					{/if}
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
