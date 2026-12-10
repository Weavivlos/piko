# Weavivlos/piko fork — when X updates

Moved from FORK.md on 2026/12/10 (headings and text unchanged). Using it, files, how the target code is found and the build are in FORK.md.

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
