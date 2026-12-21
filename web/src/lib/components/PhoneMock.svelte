<script lang="ts">
	const recents = [
		{ id: 'three-tps', name: 'Fireball' },
		{ id: 'agent', name: 'Agent' },
		{ id: 'run-tracker', name: 'Runs' },
		{ id: 'store', name: 'Store' }
	];
</script>

<!-- Barebone's home screen on an Android phone. Sizes follow HomeScreen.kt and RecentsDock.kt, a 360 dp wide screen at
     0.82: the wallpaper, the dock of recent apps, and the bar that opens the Agent. -->
<div
	class="relative flex aspect-[9/19.5] w-[310px] shrink-0 flex-col rounded-[34px] border border-line-strong/60 bg-base-300 p-[7px]"
	aria-hidden="true"
>
	<span class="absolute top-36 -right-[4px] h-24 w-[3px] rounded-r bg-line-strong/60"></span>
	<span class="absolute top-64 -right-[4px] h-14 w-[3px] rounded-r bg-line-strong/60"></span>

	<div class="relative flex flex-1 flex-col overflow-hidden rounded-[27px] bg-[#0c0b09] px-5">
		<div class="dot-grid absolute inset-0 opacity-60 [mask-image:radial-gradient(circle_at_50%_36%,black,transparent_62%)]"></div>
		<span class="absolute top-3 left-1/2 size-3 -translate-x-1/2 rounded-full bg-black ring-1 ring-line"></span>
		<div class="relative flex h-9 items-center justify-between text-xs font-medium">
			<span>9:41</span>
			<span class="flex items-center gap-1.5">
				<svg viewBox="0 0 16 12" class="h-2.5 w-3.5 fill-current"><path d="M8 12 0 3a12 12 0 0 1 16 0Z" /></svg>
				<svg viewBox="0 0 12 12" class="size-2.5 fill-current"><path d="M12 0v12H0Z" /></svg>
				<span class="h-2.5 w-5 rounded-[3px] bg-current"></span>
			</span>
		</div>

		<div class="relative mt-auto flex rounded-[23px] border border-white/15 bg-[#191817] px-2.5 py-3">
			{#each recents as app}
				<div class="flex flex-1 flex-col items-center gap-1.5">
					<img src="/screenshots/icon-{app.id}.webp" alt="" width="44" height="44" class="size-11 rounded-xl" />
					<span class="text-[11px] leading-none">{app.name}</span>
				</div>
			{/each}
		</div>
		<div class="relative mt-2 mb-8 flex gap-2">
			<span class="flex h-[43px] flex-1 items-center rounded-full border border-white/20 bg-[#191817] px-4 text-sm text-bone/80">
				Build something...
			</span>
			<span class="grid size-[43px] place-items-center rounded-full border border-white/20 bg-[#191817]">
				<svg viewBox="0 0 24 24" class="size-5 fill-none stroke-current" stroke-width="2" stroke-linecap="round"><rect x="9" y="3" width="6" height="11" rx="3" fill="currentColor" stroke="none" /><path d="M6 11a6 6 0 0 0 12 0M12 17v4" /></svg>
			</span>
		</div>
		<span class="absolute bottom-2 left-1/2 h-1 w-24 -translate-x-1/2 rounded-full bg-ink-muted"></span>
	</div>
</div>
