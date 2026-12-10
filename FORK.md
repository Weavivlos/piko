# Weavivlos/piko — account keyword filter fork

Fork of [crimera/piko](https://github.com/crimera/piko) (branch `x-lite`, the NewX patches that
are released as [crimera/piko-newx](https://github.com/crimera/piko-newx)) with one extra patch:

**NewX: Filter posts by account keyword** — hide posts written by a specific account that contain
specific words, e.g. `@A`: "foo", "bar" / `@B`: "baz"; or, with no words, every post and repost
of the account except its replies to other accounts (`@C`: all).

Upstream's *Filter posts by keyword* (Piko settings > Content > Post filtering) matches a phrase
against **every** post, or against **every** username (OR). It cannot say "only @A's posts that
contain foo" (issue [#2364](https://github.com/crimera/piko/issues/2364) was closed as
"already exists", but that only covers the global filter). The old-UI fork
[totto357/piko `feature/timeline-mute-filter`](https://github.com/totto357/piko/tree/feature/timeline-mute-filter)
targets the old X (12.19, `extensions/twitter`) and is also global, so this fork builds on
upstream `x-lite`.

Nicknames (the owner's words for features):
- 「疑似ミュート」(pseudo-mute) = the no-word rule / the ⋮ item *Hide @name from timelines*: the
  account disappears from timelines like X's mute, but its replies stay visible.

## Using it

- X > Settings and privacy > Piko Settings > Content > **Account keyword filtering** (Piko Settings is the LAST row of the settings list: scroll down; the settings search finds it but its result opens the About page. Verified on S25, 2026/12/9. adb `input text` cannot type Japanese: search ASCII "Piko" only.)
  (Japanese UI: アカウント別キーワードフィルター).
- `+` adds a rule: one account (`@name`) and its words, one per line (`,` `、` also split).
  Several rules for the same account are merged. Each rule has an on/off switch; tap to edit or remove.
- **Leave the words empty** to hide every post, repost and quote of the account (list shows
  "All posts and reposts"). Replies to other accounts stay visible; replies to itself (self-thread
  continuations) are hidden as part of its own post. A keyword rule for the same account still
  applies to its replies.
- **From a post**: the post's ⋮ menu has *Hide @name from timelines* (Japanese: @nameさんをTL非表示)
  right above *Mute @name*. It adds the no-word rule for that account (and turns the filter on);
  on an account that already has one it reads *Show @name in timelines* and removes it.
  Own posts (no Mute item) get no entry.
- Matching: author screen name ignores `@` and case; words are literal, case-insensitive,
  NFKC-normalized substrings (same normalizer as upstream post filtering). Reposts and
  contextual posts are judged by the canonical post's author — in X's model
  `ContextualPost(canonicalPost=<reposting account's post>, rePostedPost=RePostedPost(canonicalPost=<original>))`,
  so a repost is judged by **the account that reposted**.
- Reply detection (`AccountKeywordReplies`): `repliedPostId` bridge (upstream) → if set, the
  timeline item's toString `CanonicalPost(..., repliedToUserScreenName=...)` (first `canonicalPost`)
  is compared with the author. Unknown target = reply to someone else (kept). Runs only for
  replies by accounts with a no-word rule.
- Where it applies: home (Following / For you), lists, search, communities, bookmarks and every
  other timeline **always**. Three switches (off by default) extend it to
  notifications, profiles (`USER_PROFILE_*`) and post detail/replies (`CONVERSATION`).
- Rules are stored in Piko's settings (`newx.content.account_keyword_filtering.*`), so they survive
  restarts and are included in Piko's *Backup and restore* file.
- Hidden posts disappear from newly loaded timelines (pull to refresh after editing rules).

### Back door: rules by file, without the settings screen (2026/12/10)

Folder: X's app-specific external folder `/sdcard/Android/data/com.twitter.android/files/`
(`AccountKeywordRuleExchange`). Only X and adb (shell, group `ext_data_rw`) can write there on
Android 11+, so no other app can inject rules, and `adb push` / `adb exec-out cat` move no screen
(no phone lock needed).

| File | Who writes | Content |
|---|---|---|
| `piko-account-rules.import.json` | PC (`adb push` to `….part`, then `adb shell mv`) | `{"version":1,"mode":"merge"\|"replace","rules":[{id,account,keywords,enabled}],"remove":["<id>"]}` |
| `piko-account-rules.json` | X, after loading and after every change | the stored rules (`AccountKeywordRuleStore.serialize`, same as XPseudoMute's XPM_EXPORT) |
| `piko-account-rules.import-result.json` | X, after each import | `{ok, mode, added, duplicate, removed, invalid, total, error?, filterEnabled, at}` |

- When: at the next rules read (timeline load, the settings screen, the post ⋮ menu) and whenever
  an X screen comes back to the front (`onActivityResumed`), at most one `stat` per 2 s. X not
  running → imported when it next starts. X in front and idle (e.g. a settings screen left open) →
  waits for the next resume or timeline load (no timer, no file observer). Applied → the import
  file is deleted. Broken JSON / unknown mode / version ≠ 1 / no `rules` → nothing changes, the
  file stays, `error` in the result, not re-read until the file changes.
- merge (default) = XPseudoMute's XPM_IMPORT: same account + same word set → skipped (duplicate);
  unreadable rules skipped and counted (`invalid`); `id` kept unless taken; `keywords` may be one
  string (split like the settings screen); `remove` ids are removed first.
  replace: every rule must be readable, else nothing changes (a half-read file must not wipe the list).
- The import does not turn the filter on; the result's `filterEnabled` says whether it is on.
- PC side: `my-tools/private/XPseudoMute/xpm.py push|pull|remove|sync <s25|s26|s11>` (private repo).

## Files

| Part | File |
|---|---|
| Patch (hook + settings screen registration) | `patches/src/main/kotlin/app/crimera/patches/newx/timeline/postfilter/AccountKeywordFilterPatch.kt` |
| Hook entry, surface decision | `extensions/newx/src/main/java/app/morphe/extension/newx/postfilter/AccountKeywordTimelineFilter.java` |
| Rule, store (JSON in Piko settings) | `.../postfilter/AccountKeywordRule.java`, `AccountKeywordRuleStore.java` |
| Settings screen | `.../postfilter/AccountKeywordFilterFragment.java`, `AccountKeywordRuleAdapter.java` |
| Back door (import/export files; import logic is `AccountKeywordRuleStore.importJson`) | `.../postfilter/AccountKeywordRuleExchange.java` (PC side: private `my-tools/private/XPseudoMute/xpm.py`) |
| Header Grok hidden (post model flag false) + "Ask Grok" in ⋮ (carrier `SendToGrokBot`) | `patches/.../misc/grokmenu/PostHeaderGrokMenuPatch.kt`, `extensions/.../newx/grok/GrokPostOption.java` |
| Matching (keyword AND author; every post except replies to others) | `.../postfilter/AccountRuleMatcher.java` |
| Reply-to-others decision for no-word rules | `.../postfilter/AccountKeywordReplies.java` |
| Post ⋮ menu item (above Mute; carrier `ReactWithVideo`; author from `PostOptionsState`) | `.../postfilter/AccountTimelineHideOption.java` (registered with upstream's `newXPostOption`, state hook in `AccountKeywordFilterPatch.kt`) |
| Why each behaviour exists (read before changing it) | `intent-ledger.md` |
| Upstream files touched (a few lines each, every line marked `Weavivlos fork`) | `PostFilterRuleStore.java` (Snapshot carries an `AccountRuleMatcher`: field, `forAccountRules`, `has*Rules`), `PostFilterMatcher.java` (one delegating line + the overload taking a `ReplyProbe`), `NewXTimelineFilter.java` (`filterItem` passes the `ReplyProbe`, built only when account rules exist), `NewXSettingsHost.java` (backup), `values/newx/strings.xml` |
| Japanese strings | `patches/src/main/resources/addresources/values-ja-rJP/newx/strings.xml` |
| Tests | `extensions/newx/src/test/java/app/morphe/extension/newx/postfilter/AccountKeywordFilterTest.java`, `.../timeline/AccountKeywordTraversalTest.java` (through the real traversal) |
| CI (tests + `.mpp`) | `.github/workflows/fork_build.yml` |

## How the target code is found (no obfuscated names)

X is obfuscated and class names change every release (12.41.0: the timeline result class is
`com.x.urt.g2`, the timeline-type enum is `com.x.models.timelines.v`). Nothing here depends on them:

1. **Hook point** — `NewXTimelineSuccessFingerprint` (upstream, shared with the global filter):
   a class under `Lcom/x/urt/` whose `toString()` uses the literals `"Success(timelineType="` and
   `", timelineItems="`; its constructor with 5 parameters `(Object, Object, Object, boolean, boolean)`.
   Parameter 1 = timeline type, parameter 2 = timeline items. The patch inserts
   `AccountKeywordTimelineFilter.filter(p1, p2)` at the top and writes the result back to `p2`.
2. **Which screen** — the timeline type is an enum; enum **constant names survive obfuscation**
   (`FOLLOWING`, `FOR_YOU`, `LIST_POSTS`, `SEARCH_TOP`, `NOTIFICATIONS`, `USER_PROFILE_POSTS_ONLY`,
   `CONVERSATION`, ...). `AccountKeywordTimelineFilter.surfaceOf()` maps names by prefix; unknown or
   new names count as ordinary timelines.
3. **Post text / author** — reused from upstream: `NewXTimelineFilter.getPostTextForFilter` /
   `getPostAuthorScreenName` are bridge stubs whose bodies `TimelineTextModelAdapterPatch` writes at
   patch time, locating fields by `toString()` labels such as `", screenName="`.
4. **Traversal** — reused from upstream: `NewXTimelineFilter.filterPostsByKeyword(items, true, snapshot)`
   with a snapshot that holds only account rules, so modules, conversations and immutable lists are
   handled exactly like the global filter.

## When X updates (re-adapting)

**Never re-port from scratch.** Upstream (crimera/piko `x-lite`) adapts all NewX patches to new X
versions; the fork only follows upstream and re-checks the few things it adds. Each command below
prints `OK`/`NG` lines and one `NEXT` line — follow `NEXT` instead of reading code.

| # | Step | Command | Done when |
|---|---|---|---|
| 1 | Where do we stand? (new upstream commits, X versions upstream supports, upstream files the fork touches that upstream also changed) | `python -X utf8 fork-tools/build.py upstream` | `NEXT` says what is missing |
| 2 | Upstream does not list the new X yet | — wait; do not bump `Constants.kt` yourself (every upstream fingerprint may need work) | upstream's `COMPATIBILITY_NEW_X` lists it |
| 3 | Take upstream | `python -X utf8 fork-tools/build.py merge` (a merge, not a rebase: the branch is published, so a rebase would need a force push) | `OK merged`; on `NG merge conflicts` keep both sides using [Upstream touch points](#upstream-touch-points) |
| 4 | Tests + `.mpp` | `git push` → CI *Fork build* (`gh run watch`, ~4 min) | green |
| 5 | Get the APKM of the newest supported X into the work dir as `x-<version>.apkm` | APKMirror (`.apkm` bundle, arm64) | `build.py upstream` lists it under local APKM |
| 6 | Do the strings the fork relies on still exist in the new X? (catches the silent breaks that a green build does not) | `python -X utf8 fork-tools/build.py probe --apkm <apkm>` | `anchors=N/N` |
| 7 | Patch + sign | `python -X utf8 fork-tools/build.py all --apkm <apkm>` | `account-keyword=yes`, `OK signed` |
| 8 | On the phone: install over the existing X (same key), pull to refresh a timeline with a rule's account | — | its posts/reposts are gone, its replies to others remain |

### Symptom → where to look

| Symptom | Cause | Fix |
|---|---|---|
| `build.py apk`: patch "NewX timeline success constructor (account keyword filter)" failed | the URT `Success(timelineType=, timelineItems=)` class changed | find it: `probe` anchor 1–2; `unzip base.apk 'classes*.dex'` → `grep -l -a "Success(timelineType=" classes*.dex` → `dexdump -d classesN.dex`. Constructor must still be 5 params, type first and items second; upstream's `NewXTimelineSuccessFingerprint` normally gets fixed upstream first |
| `probe`: missing `repliedToUserScreenName=` / `canonicalPost=` | X renamed the reply/post model fields | no-word rules then treat every reply as "to someone else" (self-thread continuations start showing), or read a reposted/quoted post's target; find the new label in the post model's `toString` and update `AccountKeywordReplies` + `AccountKeywordFilterTest` |
| `probe`: missing an enum name (`CONVERSATION`, `USER_PROFILE_POSTS_ONLY`, ...) | timeline types renamed | list names in the enum class whose static fields include `USER_PROFILE_PHOTOS`; update `surfaceOf()` and `surfacesDefaultToTimelinesOnly` (unknown names count as ordinary timelines, so notifications/profiles may start being filtered) |
| `probe`: missing `, screenName=` | upstream's author bridge | upstream's own *Post filtering* breaks too — take upstream's fix |
| Build fine, nothing hidden on the phone | rules off / not refreshed / author not read | pull to refresh; Piko's log (`NewXLogger`) for "Account keyword filter failed"; check upstream *Post filtering* with a global word — if that also fails, it is upstream's bridge |
| Everything of the account is hidden, replies to others too | reply detection | `AccountKeywordReplies` reads `repliedPostId` (upstream bridge) then the toString label — see `probe` |
| CI red after merge, in fork tests only | upstream changed `PostFilterRuleStore.Snapshot` / `filterTimelineItems` signatures | re-apply the touch point by meaning (table below), not by line |

### Upstream touch points

Everything else is in fork-only files (copied as is through any upstream change). If upstream
restructures post filtering, re-create these by meaning; `AccountKeywordTraversalTest` checks the
result end-to-end. `build.py upstream` counts the marked lines (16 at 12.43, across 7 files).

| Upstream file | Fork lines (`// Weavivlos fork`) | Why |
|---|---|---|
| `postfilter/PostFilterRuleStore.java` | `Snapshot.accountRules` field, `forAccountRules(AccountRuleMatcher)`, `accountRules()`, `hasAccountKeywordRules()`; `hasEnabledRules`/`needsText`/`needsAuthor` also true when account rules exist | lets a snapshot carry account rules through upstream's traversal unchanged |
| `postfilter/PostFilterMatcher.java` | one line delegating to `snapshot.accountRules().findMatchReason(...)`; overload taking a `ReplyProbe` | account rules match author AND words instead of upstream's OR |
| `timeline/NewXTimelineFilter.java` (`filterTimelineItems`) | builds an `AccountRuleMatcher.ReplyProbe` (only when account rules exist) and passes it | every-post rules keep replies to others; no allocation on the hot path otherwise |
| `settings/NewXSettingsHost.java` | `AccountKeywordRuleStore.shared().getRules()` | rules are loaded before Piko's backup/restore runs |
| `values/newx/strings.xml` | the `piko_newx_account_keyword_filtering_*` strings | English UI (Japanese lives in the fork-only `values-ja-rJP`) |
| `README.md`, `.gitignore` | pointer to this file; build outputs | — |

Patch-level dependencies on upstream (in `AccountKeywordFilterPatch.kt`): `newXTimelineTextModelAdapterPatch`,
`newXTimelineFilterPatch`, `NewXTimelineSuccessFingerprint`, `newXSettings`/`customScreen`, `COMPATIBILITY_NEW_X`.
If upstream renames one of these, the compile error in CI names it.

### Lessons from building this fork (cost time before)

- Local `./gradlew` fails with 401 from `maven.pkg.github.com` unless the token has `read:packages`;
  CI's token has it — push and let CI build.
- The `.mpp` download takes ~3 min; `build.py mpp` keeps the run ID and skips the same run.
- Sign with Morphe Manager's key or the APK cannot update the installed X (uninstall = login and
  Piko settings lost). Manager 2.6.0 exports `Morphe.p12` (alias `morphe`), older ones `Morphe.keystore`.
- Keep upstream files to marked one-liners; put logic in fork-only classes (`AccountRuleMatcher`,
  `AccountKeywordReplies`). A review of the first version found 47 changed lines in upstream files
  marked only at the top of each block — a larger conflict surface for every merge.
- Parse external outputs (CI list, Morphe CLI result, `Constants.kt`, APKM `info.json`) once in
  `build.py`'s `parse_*` functions with recorded inputs in `fork-tools/fixtures/`; when a format
  changes, record the new one and extend the parser.

## Build

Gradle needs GitHub Packages (Morphe and Piko libraries), which require a token with
`read:packages`. CI (`Fork build`, runs on push to `feat/**`) uses the Actions token, runs the
tests and uploads `patches-bundle` (`patches/build/libs/*.mpp`).

Patched APK with Morphe CLI (from [MorpheApp/morphe-desktop](https://github.com/MorpheApp/morphe-desktop) releases),
one command (`fork-tools/build.py`, work dir `%LOCALAPPDATA%\PikoNewX`):

```sh
python -X utf8 fork-tools/build.py all      # latest green CI .mpp -> Morphe CLI patch -> zipalign + apksigner
python -X utf8 fork-tools/build.py status   # what is present (APKM, CLI jar, keystore, .mpp, APKs)
python -X utf8 fork-tools/build.py --selftest
```

It stops with `NG ...` if any patch fails or if *Filter posts by account keyword* was not applied.
Morphe CLI's result format is parsed once (`parse_patch_result`); recorded outputs live in
`fork-tools/fixtures/` — when Morphe CLI changes its output, record the new one there.

Use Morphe Manager's keystore (Settings > Backup > Signing key > Export → `Morphe.p12` with
Manager 2.6.0, alias `morphe`; older versions `Morphe.keystore`, alias `Morphe`; password `Morphe`)
so the APK updates the installed app in place (same signature);
a different signature means uninstalling X, which loses the login and Piko settings.
Keep the keystore out of Git.

## Notes: the post header Grok button (2026/12/9: spaced from ⋮ by `PostHeaderGrokSpacingPatch`; off by default since 2026/12/10)

**2026/12/10: the header Grok button is hidden and "Ask Grok" (Japanese 「Grokに聞く」) is in the ⋮
menu** — `misc/grokmenu/PostHeaderGrokMenuPatch.kt` (every `iget-boolean` of the post model's
`isGrokAnalysisButtonEnabled` flag is followed by false (`Z` on 12.41 → `const/4 vA, 0`; a nullable
`java.lang.Boolean` `v0.F` on 12.43, printed through a helper `w(sb, Long, label, Boolean, nextLabel)` →
`sget-object vA, Boolean.FALSE`) = X draws the post as one the server gave no Grok button; a first try with `return-void` at the header button composable's entry left the
timeline with NO posts on 12.43 — never stub a composable) + `extensions/.../newx/grok/GrokPostOption.java`
(carrier `SendToGrokBot`, X's own PostActionType that the menu never lists; opens
`https://x.com/i/grok?text=<post URL>` inside X = Grok screen with the link in the input).

**2026/12/10: `PostHeaderGrokSpacingPatch` is `default = false`.** On X 12.43 its `offset(x=-16dp)`
moved the whole post column ~45px left (avatars cut at the left edge; S25 screenshots with and
without the patch) and the Grok–⋮ gap stayed the same — like the padding attempt. Any change to the
header button's Modifier is taken off the post column's width in this layout, so do not retry
offset/padding there; the planned alternative is hiding the header button (intent-ledger, on hold).

Goal asked for: move the Grok button next to the post time ("@a · 42m [Grok]") so it is not right
beside ⋮ (mis-taps). Findings in X 12.41.0 (names are obfuscated; how they were found is the stable part):

- Icon: drawable `ic_vector_grok_icon` (0x7f08059e) → `com.x.icons.a.A4` (`<clinit>` of the icon holder
  assigns each drawable id to a field). The composables that `sget` it include
  `com.x.ui.common.ports.appbar.k.a(a6 post, y2 RowScope, g6, Function0 onClick, Modifier, Composer, int)`
  — the animated header button. It sits in the header row's trailing slot next to ⋮.
- The server decides whether it shows: post model `com.x.models.v0` field `F`
  (toString label `, isGrokAnalysisButtonEnabled=`; GraphQL `grok_analysis_button`), read by
  `com.x.ui.common.media.attribution.h.y(...)`.
- `com/x/urt/items/post/grok/` is the "Download Grok" / "Edit with Grok" CTAs under posts, not this button.
- Upstream has the string `piko_newx_hide_grok_*` ("Hide Grok buttons") but no patch using it on this branch.

Chosen: space (2026/12/9). `misc/grokspacing/PostHeaderGrokSpacingPatch.kt` finds the button by the Grok
icon field + the string `timeline_post` + the parameter tail (Function0, Modifier, Composer, Int), and makes
the composable's *local copy* of its Modifier `offset(x = -16.dp)`: drawing and touch area move left, layout
does not, so a 16dp dead zone opens before ⋮. Never the parameter: the restart lambda passes it back, so
changing it there would stack per recomposition.
`padding(end = 16.dp)` was tried first and did NOT work: X's post layout took the width off the whole post
column (Grok, ⋮ and text all moved 45px left, gap stayed 24px). Measured with `adb shell setprop debug.layout
true` + `service call activity 1599295570` (layout bounds), before/after APKs via `build.py apk --disable`.
`offset` = static (Modifier,F,F)Modifier in foundation.layout whose element (F,F,Z,Function1) gets rtlAware = 1.
If X reshapes the header: `build.py probe` flags `timeline_post`; the patch fails loudly on 0 or 2+ matches.
Not taken: hide via the model flag (smallest, if spacing is not enough); move after the time (largest).