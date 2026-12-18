# Pocket Assistant — Laura update: durable brief for Qwen

Owner: Charles Hartmann. Supervisor/tester: Sakura. You (Qwen) write ALL code.
Sakura does device testing with screenshots; you cannot see images, so never
claim visual verification. English only in code, commits, and reports (Spanish
string resources are of course Spanish).

Repo: /Users/a1/code/pocket-assistant on the Mac mini.
Branch: `laura/offline-ai-tasks` from master 7886114. Branch ONLY.
Never merge to master, never open a Play submission, never create Play Console
products, never email anyone. Push only this branch.

Toolchain (set in every command you run; the server does not set these):
- `export PATH=/opt/homebrew/bin:$PATH`
- `JAVA_HOME=/opt/homebrew/opt/openjdk@17`
- `ANDROID_HOME=/opt/homebrew/share/android-commandlinetools`
- `local.properties` may contain only `sdk.dir=/opt/homebrew/share/android-commandlinetools`
  (do not commit local.properties; debug then uses Google test AdMob IDs).

## Why: a real user email (Dec 17, 2026)

"Hello Charles, can your Android assistant list, create, edit, reschedule,
complete and delete existing tasks in bulk through local AI? Can it
import/export 222 tasks preserving exact times, annual recurrence and notes?
Do alarms sound and vibrate offline on a locked phone? Is Spanish supported,
is AI unlimited and is premium a lifetime purchase? Thank you, Laura."

She has 222 tasks somewhere else and is deciding whether to migrate. Every
answer must become honestly "yes" in the shipped app, proven on a real phone.

## Known gaps (Sakura read the code; verify, don't rediscover slowly)

1. `TaskEntity` (data/db/entity/Entities.kt) has only id, itemId, title,
   details, dueAt, isDone, createdAt. No recurrence, timezone, updatedAt,
   completedAt. Room migration comes BEFORE import/export or AI ops.
2. Alarms are notifications. `ReminderScheduler` schedules exact alarms when
   permitted, but the receiver only posts a notification: no alarm-stream
   sound, no full-screen intent, manifest lacks VIBRATE, USE_FULL_SCREEN_INTENT,
   RECEIVE_BOOT_COMPLETED. No boot rescheduling exists.
3. Spanish: resources hold ~one string; ~88 hardcoded `Text("...")` calls plus
   strings passed as arguments. Move every user-visible string to resources
   first, then values-es.
4. No billing code. There IS a rewarded-ad credit system (ui/rewards/
   RewardsScreen.kt: watch ads, earn credits, redeem ad-free hours). It gates
   ads, NOT AI. Do not rip it out, do not wire AI to it. Entitled (paying)
   users must never load rewarded ads; existing credits must not silently vanish.
5. AdMob stays in the free tier. Never remove ads as a fix.

## Pricing (Charles decided; do not change)

- Free: AdMob + unlimited local AI (no cap, no credits for AI, ever).
- `ad_free_monthly`: $1.99/month subscription, base plan `monthly`.
  JUST ad-free — do not bundle features into it.
- `premium_lifetime`: $19.99 one-time non-consumable, ad-free included,
  plus premium conveniences Sakura approves in the billing round.
- Prices displayed MUST come from Play Billing product details as localized
  strings. Hardcoded "$1.99"/"$19.99" in shipped UI is a failure (Spanish
  markets see converted prices). Debug fallback must be impossible to ship.
- Lifetime outranks subscription: never offer monthly to a lifetime owner;
  if a subscriber buys lifetime, tell them plainly to cancel in Play (Play
  will not do it for them). Subscription copy: period, auto-renewal, how to
  cancel, in English AND Spanish.
- Cached entitlement expires properly, re-verifies when network returns,
  respects grace period/account hold. Restore purchases covers both products.
- Ad-free means ads stop LOADING (banner, interstitial, rewarded, app-open),
  provable in logcat — not merely hidden.

## Checklist (each must pass on a real Pixel 8 Pro; Sakura tests)

A. Bulk local-AI ops on EXISTING tasks: list, create, edit, reschedule,
   complete, delete, many tasks from one instruction. Grounded: the app
   resolves real candidate tasks and the model selects from real ones; never
   trust hallucinated IDs. Destructive/mass ops need preview + confirmation
   + undo. Parse failures surface honestly and change nothing.
B. 222-task import/export round-trip, diffed field by field. Lossless native
   JSON (exact seconds, timezone, annual recurrence incl. Feb 29 non-leap
   policy, multiline unicode notes, completed state/timestamps) plus ICS
   and CSV with honest in-app limits for what they cannot preserve.
   Sakura's dataset: 222 tasks, 77 annual, 4 Feb 29, 37 completed,
   55 Spanish, America/New_York + Europe/Madrid.
C. Alarms sound AND vibrate offline on a locked phone: alarm-stream audio,
   vibration, full-screen lock-screen UI, exact-alarm permission flow,
   boot rescheduling, snooze/dismiss. Airplane mode must not matter.
D. Full Spanish UI (every screen) + Spanish AI task commands working.
   Per-app locale support (localeConfig) so users can switch in Android
   settings, plus an in-app language choice if clean.
E. No artificial cap on local AI. Honest copy about real limits (model
   size, device speed). No "unlimited" marketing claim Play would flag.
F. Both billing tiers above, tested as far as billing test tools allow.

## Milestone order

1. Baseline build + task model migration (recurrence/timezone/timestamps,
   migration tests, recurrence engine with Feb 29 policy).
2. Import/export (JSON lossless, ICS, CSV) + round-trip unit tests on 222.
3. Real alarms (sound/vibrate/full-screen/boot) + settings.
4. Bulk AI task ops with grounding, preview, undo.
5. String extraction + Spanish UI + Spanish AI commands.
6. Billing (both tiers, entitlement, ad gating, rewards coexistence).
7. Hardening: full regression, lint, release build, docs/store copy honesty.

## Rules for every round

- Fresh session each round; read this brief and _progress/ first.
- Todo list first (todo tool), one in_progress at a time.
- No vision: never read or attach image files. Verify via tests/logs/UI dumps.
- "Done" means: `./gradlew testDebugUnitTest lintDebug assembleDebug` results
  counted from test XML (not "tests passed" vibes), commit hashes, and
  `_progress/round-N.md` updated with what changed, what you proved, and what
  Sakura must test on device. If something fails, say so with the error.
- Small commits per logical change. Never commit local.properties, keystores,
  tokens, or model files.
- Do not poll GitHub/CI in a loop for hours. Push the branch, check CI once
  or twice over a few minutes, record the run id/status, then stop.
- When your round's work is committed and reported, STOP. Sakura tests and
  sends the next round. Do not start the next milestone unasked.
