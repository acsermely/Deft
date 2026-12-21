# Handoff (temporary): delete this folder once picked up

Left by the previous Claude session on branch `barebone` before switching computers. On pickup:
copy `handoff/*.md` (except this README) back into `todo/` (git-ignored), act on the list below, then
`git rm -r handoff` in your first commit.

## State
- Everything up to here is committed on `barebone` (one commit). `bun scripts/check.ts` passed.
- Installed on the phone (Galaxy A16, Android 16) with `installRelease` over the existing build. Never uninstall
  or clear app data: the user's workspaces live there.
- Samples Worker last deployed with the web Agent at `?v=17`.

## Waiting on the user (phone tests)
1. Preview: open it from a workspace (eye button). It must stay live (timers ran frozen before: fixed by
   `DevelopPreviewActivity` counting as a host in `WebViewHostRuntime`).
2. Preview camera/mic for an applied app: same prompt as the real app (`webview/WebMediaGrants.kt`, shared with
   `WebViewHostActivity`).
3. After Preview, ask the web Agent to run `app_debug`: it should list Preview's log.
4. Timer app: "Drop the time from the notification body", run 1-minute timer, leave: notification must vanish at 0.
5. Samsung Live notifications: Android sets PROMOTED_ONGOING + shortCriticalText, but One UI shows no chip. User to
   check Settings > Notifications > Live notifications and the Now Bar. Standard Android API only, no Samsung code.

## Open bug: web Agent's dictation mic refused
`speech.recognize` refused with `not_granted` and no `BareboneAsk` log line, so it's the "not declared" branch in
`BridgeService.invoke`: the stored copy of the Agent website's manifest lacks `speech.recognize`, though the
deployed `https://agent.app.acsermely.hu/manifest.json` has it. `WebsiteApps.refresh` only runs on open, at most
every 10 min (`REFRESH_MS`). Asked the user to swipe the Agent away and reopen. If still refused: check why
refresh doesn't store it. Worth considering: refresh a website's manifest when a call hits "not declared" for a
capability the cached copy may predate.

## Not built (offered, user hasn't approved)
Web Agent tools: undo/checkpoints, eval in the off-screen app (needs `develop.eval`), `net.test`, verify with
scripted steps + screenshot + bridge mocks, scratch files for long output, debug hint line. Also possible purely in
the web app: web search, plan/todo tool, subagents, per-workspace memory, git (isomorphic-git), MCP over HTTPS.
Details in `agent-port-plan.md` / `agent-port-audit.md`.

## Open decisions (user's)
Retire the built-in native Agent? Add launcher-changing tools? Migrate old-format apps (phase10-buddy, dust)?
Termux/shell and `android.role.assistant`: deferred.

## How the user works
Mostly over a voice call (transcripts can be misheard). Delegate to subagents, keep replies brief. Don't
deploy/install while they're testing unless asked. Play `paplay /usr/share/sounds/freedesktop/stereo/complete.oga`
when done.
