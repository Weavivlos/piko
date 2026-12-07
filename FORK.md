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

## Using it

- X > Settings and privacy > Piko Settings > Content > **Account keyword filtering**
  (Japanese UI: アカウント別キーワードフィルター).
- `+` adds a rule: one account (`@name`) and its words, one per line (`,` `、` also split).
  Several rules for the same account are merged. Each rule has an on/off switch; tap to edit or remove.
- **Leave the words empty** to hide every post, repost and quote of the account (list shows
  "All posts and reposts"). Replies to other accounts stay visible; replies to itself (self-thread
  continuations) are hidden as part of its own post. A keyword rule for the same account still
  applies to its replies.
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

## Files

| Part | File |
|---|---|
| Patch (hook + settings screen registration) | `patches/src/main/kotlin/app/crimera/patches/newx/timeline/postfilter/AccountKeywordFilterPatch.kt` |
| Hook entry, surface decision | `extensions/newx/src/main/java/app/morphe/extension/newx/postfilter/AccountKeywordTimelineFilter.java` |
| Rule, store (JSON in Piko settings) | `.../postfilter/AccountKeywordRule.java`, `AccountKeywordRuleStore.java` |
| Settings screen | `.../postfilter/AccountKeywordFilterFragment.java`, `AccountKeywordRuleAdapter.java` |
| Matching (keyword AND author; every post except replies to others) | `.../postfilter/AccountRuleMatcher.java` |
| Reply-to-others decision for no-word rules | `.../postfilter/AccountKeywordReplies.java` |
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

1. Get the new X APKM (APKMirror, same way as before) and check upstream first:
   `git fetch upstream x-lite` — if upstream already supports the new X version
   (`COMPATIBILITY_NEW_X` in `patches/src/main/kotlin/app/crimera/patches/newx/utils/Constants.kt`),
   rebase: `git rebase upstream/x-lite` (conflicts, if any, are in the five upstream files above;
   keep both sides — the fork lines are marked `Weavivlos fork`). Push → CI builds the `.mpp`.
2. If the build or patching fails with "NewX timeline success constructor (account keyword filter)",
   find the class again in the new APK:
   ```sh
   unzip -o base.apk 'classes*.dex' -d dex
   grep -l -a "Success(timelineType=" dex/classes*.dex          # which dex
   dexdump -d dex/classesN.dex | grep -n "Success(timelineType="  # then read the class above it
   ```
   Check the constructor still has 5 parameters with the timeline type first and the items second,
   and adjust `NewXTimelineSuccessFingerprint` (upstream file) if it changed.
3. If timelines show but nothing is hidden, list the enum names in the new APK
   (the class whose static fields include `USER_PROFILE_PHOTOS`) and update `surfaceOf()` and its test.
4. If upstream's text/author bridges break, upstream's own *Post filtering* breaks too —
   wait for / take upstream's fix.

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

Use Morphe Manager's keystore (Settings > Signing key > Export → `Morphe.keystore`, alias and
password `Morphe`) so the APK updates the installed app in place (same signature);
a different signature means uninstalling X, which loses the login and Piko settings.
Keep the keystore out of Git.
