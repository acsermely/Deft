<script lang="ts">
	import PhoneMock from '$lib/components/PhoneMock.svelte';
	import { capabilities, site, tryApps } from '$lib/content';
	import wordmark from '$lib/assets/barebone-wordmark.svg?raw';

	const install = ['Download the APK.', 'Install.', 'Complete the setup.', 'Build with your agent.'];
</script>

<header class="sticky top-0 z-20 border-b border-line bg-base-100">
	<div class="mx-auto flex h-16 w-full max-w-6xl items-center justify-between px-5">
		<a href="/" class="block h-6 text-bone [&>svg]:h-full [&>svg]:w-auto" aria-label="{site.title} home">{@html wordmark}</a>
		<nav class="flex items-center gap-1">
			<a class="btn btn-ghost btn-sm font-medium" href="#try">Apps</a>
			<a class="btn btn-ghost btn-sm font-medium" href="#install">Install</a>
		</nav>
	</div>
</header>

<main>
	<section class="relative overflow-hidden border-b border-line">
		<div
			class="dot-grid pointer-events-none absolute inset-y-0 right-0 w-full opacity-40 [mask-image:linear-gradient(to_left,black_25%,transparent_85%)] lg:w-3/4"
			aria-hidden="true"
		></div>
		<div
			class="relative mx-auto grid min-h-[calc(100dvh-4rem)] w-full max-w-6xl items-center gap-14 px-5 py-12 md:grid-cols-[1fr_auto] lg:grid-cols-[1.15fr_0.85fr]"
		>
			<div>
				<h1 class="display text-6xl leading-[0.95] sm:text-7xl lg:text-8xl">
					<span class="text-ink-muted">The web,</span><br />
					<span class="dot-text">gone</span><br />
					<span class="text-ember-text">native.</span>
				</h1>
				<p class="mt-8 max-w-md text-lg leading-relaxed text-ink-muted">
					{site.description}
				</p>
				<div class="mt-10 flex flex-wrap items-center gap-3">
					<a class="btn btn-primary btn-lg font-semibold" href="#try">Try an app</a>
					<a
						class="btn btn-outline btn-lg border-line-strong font-medium"
						href={site.downloadHref}
						download="Barebone.apk"
						rel="external"
					>
						Download APK
					</a>
				</div>
			</div>
			<div class="hidden justify-end [zoom:0.85] md:flex">
				<PhoneMock />
			</div>
		</div>
	</section>

	<section id="try" class="mx-auto w-full max-w-6xl scroll-mt-16 px-5 py-16 lg:py-20">
		<h2 class="display text-4xl">Try an app.</h2>
		<p class="mt-4 leading-relaxed text-ink-muted">
			Needs <a class="link" href="#install">Barebone</a> on your phone.
		</p>
		<div class="mt-8 grid gap-4 md:grid-cols-2">
			{#each tryApps as app}
				<article class="flex flex-col overflow-hidden rounded-box border border-line bg-base-200">
					<div class="h-80 overflow-hidden border-b border-line bg-base-100 px-8 pt-8">
						<img
							src="/screenshots/{app.id}.webp"
							alt="{app.name} on a phone"
							width="780"
							height="1240"
							loading="lazy"
							class="mx-auto w-full max-w-72 rounded-t-3xl border border-b-0 border-line"
						/>
					</div>
					<div class="flex flex-1 flex-wrap items-end justify-between gap-5 p-6">
						<div>
							<h3 class="text-lg font-semibold">{app.name}</h3>
							<p class="mt-1 max-w-72 leading-relaxed text-ink-muted">{app.line}</p>
						</div>
						<a class="btn btn-primary font-semibold" href={app.installHref} rel="external">Install</a>
					</div>
				</article>
			{/each}
		</div>
	</section>

	<section id="can" class="scroll-mt-16 border-t border-line">
		<div class="mx-auto grid w-full max-w-6xl gap-8 px-5 py-16 lg:grid-cols-[1fr_2fr] lg:gap-16 lg:py-20">
			<div>
				<h2 class="display text-4xl">What apps can do.</h2>
				<p class="mt-4 max-w-xs leading-relaxed text-ink-muted">Only after you say yes, one permission at a time.</p>
			</div>
			<dl class="grid sm:grid-cols-2 sm:gap-x-12">
				{#each capabilities as cap}
					<div class="flex items-baseline justify-between gap-4 border-b border-line py-3">
						<dt class="font-medium">{cap.title}</dt>
						<dd class="text-right text-sm text-ink-muted">{cap.note}</dd>
					</div>
				{/each}
			</dl>
		</div>
	</section>

	<section id="install" class="scroll-mt-16 border-t border-line">
		<div class="mx-auto grid w-full max-w-6xl gap-8 px-5 py-16 lg:grid-cols-[1fr_2fr] lg:gap-16 lg:py-20">
			<div>
				<h2 class="display text-4xl">Install it.</h2>
				<p class="mt-4 leading-relaxed text-ink-muted">{site.android}. Not a ROM. No root.</p>
				<a class="btn btn-primary mt-6 font-semibold" href={site.downloadHref} download="Barebone.apk" rel="external">
					Download APK
				</a>
			</div>
			<ol>
				{#each install as step, i}
					<li class="flex items-center gap-6 border-b border-line py-4">
						<span class="font-dot w-6 shrink-0 text-3xl leading-none font-black text-ink-muted" aria-hidden="true">{i + 1}</span>
						<span class="font-medium">{step}</span>
					</li>
				{/each}
				<li class="flex items-start gap-6 border-b border-line py-4">
					<span class="font-dot w-6 shrink-0 text-3xl leading-none font-black text-ink-muted" aria-hidden="true">{install.length + 1}</span>
					<div class="font-medium">
						<p>Run your apps on any platform.</p>
						<p class="mt-2 text-sm text-ink-muted">
							In a browser, or in the Barebone runtime<br />to
							<a class="font-semibold underline-offset-4 hover:underline" href="#can"
								><span class="text-ink-muted">use</span>
								<span class="dot-text-sm">special</span>
								<span class="text-ember-text">capabilities.</span></a
							>
						</p>
					</div>
				</li>
			</ol>
		</div>
	</section>
</main>

<footer class="mt-auto border-t border-line">
	<div class="mx-auto flex w-full max-w-6xl items-center justify-between px-5 py-8">
		<span class="block h-5 text-bone [&>svg]:h-full [&>svg]:w-auto" role="img" aria-label={site.title}>{@html wordmark}</span>
		<p class="text-sm text-ink-muted">Version {site.version}</p>
	</div>
</footer>
