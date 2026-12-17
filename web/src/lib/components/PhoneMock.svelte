<script lang="ts">
	const asks = [
		{ name: 'Bluetooth', reason: 'To find phones near you' },
		{ name: 'Run in the background', reason: 'To receive messages while closed' },
		{ name: 'Notifications', reason: 'To tell you a message arrived' }
	];
</script>

<div
	class="relative h-[620px] w-[300px] shrink-0 overflow-hidden rounded-[48px] border-[7px] border-base-200 bg-base-100 outline outline-1 outline-line"
	aria-hidden="true"
>
	<div class="absolute top-3 left-1/2 h-6 w-24 -translate-x-1/2 rounded-full bg-base-200"></div>
	<div class="h-full">
		<div class="flex h-full flex-col px-4 pt-11 pb-5">
			<div class="micro flex items-center justify-between text-ink-muted">
				<span>9:41</span>
				<span>Barebone</span>
			</div>
			<p class="display mt-6 text-3xl leading-none">Install</p>
			<p class="mt-2 text-xs text-ink-muted">deft.fyi</p>

			<div class="mt-6 rounded-box border border-line bg-base-200 p-4">
				<p class="font-semibold">localchat</p>
				<p class="mt-1 text-sm text-ink-muted">Chat with nearby phones over Bluetooth.</p>
			</div>

			<p class="mt-5 text-xs text-ink-muted">Asks for</p>
			<ul class="mt-2 space-y-3">
				{#each asks as ask}
					<li>
						<p class="text-sm font-medium">{ask.name}</p>
						<p class="text-xs text-ink-muted">{ask.reason}</p>
					</li>
				{/each}
			</ul>

			<div class="mt-auto flex gap-2">
				<span class="btn btn-sm flex-1 border-0 bg-ember font-medium text-ink">Install</span>
				<span class="btn btn-ghost btn-sm font-medium text-ink-muted">Cancel</span>
			</div>
		</div>
	</div>
</div>
