# Intent ledger (Weavivlos fork)

Why each behaviour of the account filter exists, so later changes keep it. One entry per request.

| Date | Intent | Conditions to keep | How to check |
|---|---|---|---|
| 2026/12/7 | Hide posts of one account only when they contain given words (not every post with the word, not every post of the account) | Author AND keyword; several rules per account merge; timelines always, notifications/profiles/post detail opt-in | `AccountKeywordFilterTest.hidesOnlyWhenAuthorAndKeywordBothMatch`, `surfacesDefaultToTimelinesOnly` |
| 2026/12/7 | Also hide **everything** an account posts or reposts on the timeline, but keep its replies to other people visible | Rule with no words = every post, repost (judged by the reposting account) and quote hidden; replies to other accounts kept; self-thread replies hidden; keyword rules unchanged | `AccountKeywordFilterTest.ruleWithoutKeywordsHidesEveryPostButRepliesToOthers`, `AccountKeywordTraversalTest` |
| 2026/12/7 | (inferred) Keep rebasing on upstream cheap | Fork logic lives in fork-only classes (`AccountRuleMatcher`, `AccountKeywordReplies`); upstream files get a field / one call per spot, each marked `Weavivlos fork` | `git diff $(git merge-base HEAD upstream/x-lite) --stat` on the upstream files stays small |
| 2026/12/7 | Re-adapting to a new X costs few tokens: follow upstream, never re-port from scratch | `build.py upstream` / `merge` / `probe` each end with one `NEXT` line; merge (not rebase) so no force push; FORK.md keeps the upstream touch-point map and the symptom table | `python -X utf8 fork-tools/build.py --selftest`; `build.py probe` on the current APKM prints `anchors=N/N` |
| 2026/12/9 | Hide an account from timelines straight from a post, without opening the settings screen | ⋮ menu item right above Mute: "@nameさんをTL非表示" adds the no-word rule (and turns the filter on); on an account with that rule it reads "…のTL非表示を解除" and removes it; own posts get no item | `AccountTimelineHideOptionTest`; on a phone, open ⋮ on someone else's post |
