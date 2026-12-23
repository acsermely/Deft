<script lang="ts">
	import type { PictureKind } from '$lib/install';

	// Drawings of the one thing to tap in each install step, in the site's own colours. They are not screenshots and
	// do not copy any platform's artwork. The step text says the same thing, so the picture is hidden from screen readers.
	let { kind, name, iconUrl }: { kind: PictureKind; name: string; iconUrl: string } = $props();
</script>

<div class="w-full max-w-80 overflow-hidden rounded-box border border-line bg-base-200" aria-hidden="true">
	{#if kind === 'ios-share'}
		<svg viewBox="0 0 280 180" class="block h-auto w-full" role="presentation">
			<rect x="0" y="0" width="280" height="180" class="fill-base-300" />
			<rect x="28" y="16" width="224" height="26" rx="13" class="fill-base-200" />
			<rect x="110" y="25" width="60" height="8" rx="4" class="fill-ink-muted/50" />
			<rect x="16" y="60" width="248" height="8" rx="4" class="fill-ink-muted/30" />
			<rect x="16" y="78" width="200" height="8" rx="4" class="fill-ink-muted/30" />
			<rect x="16" y="96" width="232" height="8" rx="4" class="fill-ink-muted/30" />
			<rect x="0" y="130" width="280" height="50" class="fill-base-200" />
			<line x1="0" y1="130" x2="280" y2="130" class="stroke-line" stroke-width="1" />
			<path d="M36 147 L28 155 L36 163" fill="none" class="stroke-ink-muted" stroke-width="2" />
			<path d="M244 147 L252 155 L244 163" fill="none" class="stroke-ink-muted/50" stroke-width="2" />
			<rect x="177" y="146" width="22" height="18" rx="3" fill="none" class="stroke-ink-muted" stroke-width="2" />
			<line x1="188" y1="158" x2="188" y2="140" class="stroke-ink-muted" stroke-width="2" />
			<polyline points="182,146 188,140 194,146" fill="none" class="stroke-ink-muted" stroke-width="2" />
			<rect x="164" y="136" width="48" height="36" rx="9" fill="none" class="stroke-bone" stroke-width="2" />
		</svg>
	{:else if kind === 'ios-menu'}
		<svg viewBox="0 0 280 180" class="block h-auto w-full" role="presentation">
			<rect x="0" y="0" width="280" height="180" class="fill-base-300" />
			<rect x="20" y="20" width="240" height="144" rx="14" class="fill-base-200" />
			<line x1="20" y1="64" x2="260" y2="64" class="stroke-line" stroke-width="1" />
			<line x1="20" y1="106" x2="260" y2="106" class="stroke-line" stroke-width="1" />
			<text x="34" y="48" font-size="14" class="fill-ink-muted">Copy</text>
			<text x="34" y="90" font-size="14" class="fill-ink-muted">Add to Bookmarks</text>
			<text x="34" y="132" font-size="14" class="fill-bone">Add to Home Screen</text>
			<rect x="26" y="116" width="228" height="32" rx="8" fill="none" class="stroke-bone" stroke-width="2" />
			<rect x="226" y="121" width="18" height="18" rx="4" fill="none" class="stroke-bone" stroke-width="1.6" />
			<line x1="235" y1="125" x2="235" y2="135" class="stroke-bone" stroke-width="1.6" />
			<line x1="230" y1="130" x2="240" y2="130" class="stroke-bone" stroke-width="1.6" />
		</svg>
	{:else if kind === 'ios-add'}
		<div class="flex flex-col gap-4 p-4">
			<div class="flex items-center justify-between text-sm">
				<span class="text-ink-muted">Cancel</span>
				<span class="rounded-full border-2 border-bone px-3 py-0.5 font-semibold text-bone">Add</span>
			</div>
			<div class="flex items-center gap-3">
				{#if iconUrl}
					<img src={iconUrl} alt="" class="size-12 shrink-0 rounded-xl border border-line" />
				{:else}
					<span class="size-12 shrink-0 rounded-xl border border-line bg-base-300"></span>
				{/if}
				<span class="min-w-0 truncate text-sm font-medium text-bone">{name}</span>
			</div>
			<div class="flex items-center justify-between rounded-box bg-base-300 px-3 py-2 text-sm">
				<span class="text-ink-muted">Open as Web App</span>
				<span class="relative inline-block h-5 w-9 rounded-full bg-bone">
					<span class="absolute top-0.5 right-0.5 size-4 rounded-full bg-base-100"></span>
				</span>
			</div>
		</div>
	{/if}
</div>
