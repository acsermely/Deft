<script lang="ts">
	import { installCommand } from '$lib/install';

	let copied = $state(false);

	async function copy() {
		await navigator.clipboard.writeText(installCommand);
		copied = true;
		setTimeout(() => (copied = false), 2000);
	}
</script>

<div class="flex w-fit max-w-full items-center gap-1 rounded-box border border-line bg-base-200 p-1 pl-4">
	<code class="min-w-0 flex-1 overflow-x-auto [scrollbar-width:none] py-2 font-mono text-sm whitespace-nowrap">{installCommand}</code>
	<button type="button" class="btn btn-square min-h-11 min-w-11 shrink-0 btn-ghost" aria-label="Copy the command" title="Copy" onclick={copy}>
		<svg viewBox="0 0 24 24" class="size-5" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
			{#if copied}
				<path d="m5 12.5 4.5 4.5L19 7.5" />
			{:else}
				<rect x="9" y="9" width="11" height="11" rx="2" />
				<path d="M5 15a1 1 0 0 1-1-1V6a2 2 0 0 1 2-2h8a1 1 0 0 1 1 1" />
			{/if}
		</svg>
	</button>
	<span class="sr-only" aria-live="polite">{copied ? 'Copied' : ''}</span>
</div>
