package app.morphe.extension.newx.postfilter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.json.JSONException;
import org.junit.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class AccountKeywordFilterTest {
    @Test
    public void hidesOnlyWhenAuthorAndKeywordBothMatch() {
        AccountKeywordRuleStore store = new AccountKeywordRuleStore(new FakePersistence());
        store.add("@Alice", "spoiler\nネタバレ");
        store.add("bob", "giveaway");
        PostFilterRuleStore.Snapshot snapshot = store.snapshot();

        assertEquals("ACCOUNT_KEYWORD",
                PostFilterMatcher.findMatchReason("Big SPOILER inside", "alice", snapshot));
        assertEquals("ACCOUNT_KEYWORD",
                PostFilterMatcher.findMatchReason("今日のネタバレ注意", "ALICE", snapshot));
        // Same keyword, other account: kept.
        assertNull(PostFilterMatcher.findMatchReason("Big spoiler inside", "carol", snapshot));
        // Right account, keyword of another account's rule: kept.
        assertNull(PostFilterMatcher.findMatchReason("giveaway time", "alice", snapshot));
        assertEquals("ACCOUNT_KEYWORD",
                PostFilterMatcher.findMatchReason("GIVEAWAY time", "Bob", snapshot));
        // No author or no text: kept.
        assertNull(PostFilterMatcher.findMatchReason("spoiler", null, snapshot));
        assertNull(PostFilterMatcher.findMatchReason(null, "alice", snapshot));
    }

    @Test
    public void disabledRulesAndEmptyStoreDoNotFilter() {
        AccountKeywordRuleStore store = new AccountKeywordRuleStore(new FakePersistence());
        assertFalse(store.snapshot().hasEnabledRules());
        AccountKeywordRule rule = store.add("alice", "spoiler");
        assertTrue(store.snapshot().hasAccountKeywordRules());
        store.setRuleEnabled(rule.getId(), false);
        assertFalse(store.snapshot().hasEnabledRules());
        assertNull(PostFilterMatcher.findMatchReason("spoiler", "alice", store.snapshot()));
    }

    @Test
    public void twoRulesForSameAccountAreMerged() {
        AccountKeywordRuleStore store = new AccountKeywordRuleStore(new FakePersistence());
        store.add("alice", "one");
        store.add("@ALICE", "two");
        assertEquals("ACCOUNT_KEYWORD", PostFilterMatcher.findMatchReason("two!", "alice", store.snapshot()));
        assertEquals("ACCOUNT_KEYWORD", PostFilterMatcher.findMatchReason("one!", "alice", store.snapshot()));
    }

    @Test
    public void snapshotFlagsRequestTextAndAuthorForAccountRules() {
        Map<String, List<String>> byAccount = new HashMap<>();
        byAccount.put("alice", List.of("x"));
        PostFilterRuleStore.Snapshot snapshot =
                PostFilterRuleStore.Snapshot.forAccountRules(AccountRuleMatcher.of(byAccount, Set.of()));
        assertTrue(snapshot.hasEnabledRules());
        assertTrue(snapshot.hasContentRules());
        assertTrue(snapshot.hasUsernameRules());
        assertTrue(snapshot.getRules().isEmpty());
        assertNull(AccountRuleMatcher.of(new HashMap<>(), Set.of()));
        assertFalse(PostFilterRuleStore.Snapshot.forAccountRules(null).hasEnabledRules());
        // An every-post rule alone still asks the traversal for the author.
        PostFilterRuleStore.Snapshot allOnly =
                PostFilterRuleStore.Snapshot.forAccountRules(AccountRuleMatcher.of(null, Set.of("alice")));
        assertTrue(allOnly.hasEnabledRules());
        assertTrue(allOnly.hasUsernameRules());
        assertTrue(allOnly.hasAccountKeywordRules());
    }

    @Test
    public void ruleWithoutKeywordsHidesEveryPostButRepliesToOthers() {
        AccountKeywordRuleStore store = new AccountKeywordRuleStore(new FakePersistence());
        AccountKeywordRule rule = store.add("@Alice", " \n ");
        assertTrue(rule.hidesAllPosts());
        PostFilterRuleStore.Snapshot snapshot = store.snapshot();

        // Posts, reposts (author = the reposting account) and quotes: hidden, text or not.
        assertEquals("ACCOUNT_ALL", PostFilterMatcher.findMatchReason("anything", "alice", snapshot, () -> false));
        assertEquals("ACCOUNT_ALL", PostFilterMatcher.findMatchReason(null, "ALICE", snapshot, () -> false));
        // Callers without reply information hide the post.
        assertEquals("ACCOUNT_ALL", PostFilterMatcher.findMatchReason("anything", "alice", snapshot));
        // Replies to other accounts: kept.
        assertNull(PostFilterMatcher.findMatchReason("@bob thanks", "alice", snapshot, () -> true));
        // Other accounts: kept, and the probe is not even asked.
        assertNull(PostFilterMatcher.findMatchReason("anything", "carol", snapshot, () -> {
            throw new AssertionError("probe asked for an unruled account");
        }));
        // A keyword rule for the same account still catches its replies.
        store.add("alice", "spoiler");
        assertEquals("ACCOUNT_KEYWORD",
                PostFilterMatcher.findMatchReason("@bob spoiler", "alice", store.snapshot(), () -> true));
    }

    @Test
    public void replyToOtherAccountIsReadFromTheCanonicalPost() {
        String selfReply = "UrtTimelinePost(postResult=ContextualPost(canonicalPost=CanonicalPost(id=2, "
                + "text=part 2, author=MinimalUser(id=1, screenName=Alice), repliedPostId=1, "
                + "repliedToUserId=1, repliedToUserScreenName=alice), quotedPost=null, rePostedPost=null), "
                + "promotedMetadata=null)";
        String replyToBob = selfReply.replace("repliedToUserScreenName=alice", "repliedToUserScreenName=bob");
        String unknownTarget = selfReply.replace(", repliedToUserScreenName=alice", "");
        // Not a reply (repost, quote, ordinary post): never a reply to others.
        assertFalse(AccountKeywordReplies.isReplyToOtherAccount(null, "alice", replyToBob));
        // Self-thread continuation: part of the account's own post, hidden.
        assertFalse(AccountKeywordReplies.isReplyToOtherAccount(1L, "@Alice", selfReply));
        assertTrue(AccountKeywordReplies.isReplyToOtherAccount(1L, "alice", replyToBob));
        // Unknown target: treated as a reply to someone else (kept visible).
        assertTrue(AccountKeywordReplies.isReplyToOtherAccount(1L, "alice", unknownTarget));
        // The reposted original's reply target is not the reposting account's.
        String repostOfReply = "UrtTimelinePost(postResult=ContextualPost(canonicalPost=CanonicalPost(id=3, "
                + "author=MinimalUser(screenName=alice), repliedPostId=null, repliedToUserScreenName=null), "
                + "rePostedPost=RePostedPost(canonicalPost=CanonicalPost(id=4, repliedPostId=9, "
                + "repliedToUserScreenName=bob))))";
        assertFalse(AccountKeywordReplies.isReplyToOtherAccount(null, "alice", repostOfReply));
    }

    @Test
    public void upstreamSnapshotsHaveNoAccountRules() {
        PostFilterRuleStore.Snapshot upstream = PostFilterRuleStore.snapshotOf(List.of(
                new PostFilterRule("1", "word", true, false, true)
        ));
        assertFalse(upstream.hasAccountKeywordRules());
        assertFalse(upstream.hasUsernameRules());
        assertEquals("KEYWORD_MAIN_TEXT", PostFilterMatcher.findMatchReason("a word", "alice", upstream));
    }

    @Test
    public void keywordFieldSplitsOnLinesAndCommas() {
        assertEquals(List.of("a", "b c", "d", "e"), AccountKeywordRule.splitKeywords(" a \nb c, d、e\n\n"));
        AccountKeywordRule rule = new AccountKeywordRule("1", " @Alice ", List.of("X", "x", " "), true);
        assertEquals("Alice", rule.getAccount());
        assertEquals("alice", rule.getNormalizedAccount());
        assertEquals(List.of("X"), rule.getKeywords());
        assertEquals("alice", AccountKeywordRule.normalizeAccount("＠ALICE"));
    }

    @Test
    public void validationRejectsBadInput() {
        AccountKeywordRuleStore store = new AccountKeywordRuleStore(new FakePersistence());
        assertEquals(AccountKeywordRuleStore.ValidationError.BLANK_ACCOUNT,
                assertThrows(AccountKeywordRuleStore.ValidationException.class,
                        () -> store.add("@", "x")).getError());
        assertEquals(AccountKeywordRuleStore.ValidationError.INVALID_ACCOUNT,
                assertThrows(AccountKeywordRuleStore.ValidationException.class,
                        () -> store.add("bad name", "x")).getError());
        assertTrue(store.getRules().isEmpty());
        // No keywords is an every-post rule, not an error.
        assertTrue(store.add("alice", " ,\n ").hidesAllPosts());
    }

    @Test
    public void rulesPersistAcrossStoreInstances() {
        FakePersistence persistence = new FakePersistence();
        AccountKeywordRuleStore first = new AccountKeywordRuleStore(persistence);
        AccountKeywordRule saved = first.add("alice", "one\ntwo");
        first.update(saved.getId(), "alice", "one\nthree");

        AccountKeywordRuleStore reopened = new AccountKeywordRuleStore(persistence);
        assertEquals(1, reopened.getRules().size());
        assertEquals(List.of("one", "three"), reopened.getRules().get(0).getKeywords());
        assertEquals("ACCOUNT_KEYWORD",
                PostFilterMatcher.findMatchReason("three", "alice", reopened.snapshot()));

        reopened.remove(saved.getId());
        assertTrue(new AccountKeywordRuleStore(persistence).getRules().isEmpty());
    }

    @Test
    public void serializationRoundTripsAndRejectsUnknownVersion() throws JSONException {
        List<AccountKeywordRule> source = List.of(
                new AccountKeywordRule("1", "alice", List.of("a", "b"), true),
                new AccountKeywordRule("2", "bob", List.of("c"), false),
                new AccountKeywordRule("3", "carol", List.of(), true)
        );
        List<AccountKeywordRule> restored =
                AccountKeywordRuleStore.deserialize(AccountKeywordRuleStore.serialize(source));
        assertEquals(3, restored.size());
        assertEquals(List.of("a", "b"), restored.get(0).getKeywords());
        assertFalse(restored.get(1).isEnabled());
        assertTrue(restored.get(2).hidesAllPosts());
        assertThrows(IllegalArgumentException.class,
                () -> AccountKeywordRuleStore.deserialize("{\"version\":2,\"rules\":[]}"));
    }

    @Test
    public void surfacesDefaultToTimelinesOnly() {
        AccountKeywordRuleStore store = new AccountKeywordRuleStore(new FakePersistence());
        assertTrue(store.isEnabled());
        assertTrue(store.isSurfaceEnabled(AccountKeywordRuleStore.Surface.TIMELINE));
        assertFalse(store.isSurfaceEnabled(AccountKeywordRuleStore.Surface.NOTIFICATIONS));
        assertFalse(store.isSurfaceEnabled(AccountKeywordRuleStore.Surface.PROFILE));
        assertFalse(store.isSurfaceEnabled(AccountKeywordRuleStore.Surface.POST_DETAIL));
        store.setSurfaceEnabled(AccountKeywordRuleStore.Surface.PROFILE, true);
        assertTrue(store.isSurfaceEnabled(AccountKeywordRuleStore.Surface.PROFILE));
    }

    @Test
    public void timelineTypesMapToSurfaces() {
        assertEquals(AccountKeywordRuleStore.Surface.TIMELINE, AccountKeywordTimelineFilter.surfaceOf("FOLLOWING"));
        assertEquals(AccountKeywordRuleStore.Surface.TIMELINE, AccountKeywordTimelineFilter.surfaceOf("FOR_YOU"));
        assertEquals(AccountKeywordRuleStore.Surface.TIMELINE, AccountKeywordTimelineFilter.surfaceOf("LIST_POSTS"));
        assertEquals(AccountKeywordRuleStore.Surface.TIMELINE, AccountKeywordTimelineFilter.surfaceOf("SEARCH_LATEST"));
        assertEquals(AccountKeywordRuleStore.Surface.TIMELINE, AccountKeywordTimelineFilter.surfaceOf("SOMETHING_NEW"));
        assertEquals(AccountKeywordRuleStore.Surface.NOTIFICATIONS,
                AccountKeywordTimelineFilter.surfaceOf("NOTIFICATIONS"));
        assertEquals(AccountKeywordRuleStore.Surface.NOTIFICATIONS,
                AccountKeywordTimelineFilter.surfaceOf("NOTIFICATION_DETAIL"));
        assertEquals(AccountKeywordRuleStore.Surface.PROFILE,
                AccountKeywordTimelineFilter.surfaceOf("USER_PROFILE_POSTS_ONLY"));
        assertEquals(AccountKeywordRuleStore.Surface.POST_DETAIL,
                AccountKeywordTimelineFilter.surfaceOf("CONVERSATION"));
        assertEquals("FOLLOWING", AccountKeywordTimelineFilter.timelineTypeName(SampleType.FOLLOWING));
        assertEquals("", AccountKeywordTimelineFilter.timelineTypeName(null));
    }

    private enum SampleType { FOLLOWING }

    private static final class FakePersistence implements AccountKeywordRuleStore.Persistence {
        private String rules;
        private final Map<String, Boolean> booleans = new HashMap<>();

        @Override public String readRules() { return rules; }

        @Override public void writeRules(String value) { rules = value; }

        @Override public boolean readBoolean(String key, boolean defaultValue) {
            return booleans.getOrDefault(key, defaultValue);
        }

        @Override public void writeBoolean(String key, boolean value) { booleans.put(key, value); }
    }
}
