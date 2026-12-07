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
        PostFilterRuleStore.Snapshot snapshot = PostFilterRuleStore.Snapshot.forAccountKeywords(byAccount);
        assertTrue(snapshot.hasEnabledRules());
        assertTrue(snapshot.hasContentRules());
        assertTrue(snapshot.hasUsernameRules());
        assertTrue(snapshot.getRules().isEmpty());
        assertFalse(PostFilterRuleStore.Snapshot.forAccountKeywords(new HashMap<>()).hasEnabledRules());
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
        assertEquals(AccountKeywordRuleStore.ValidationError.NO_KEYWORDS,
                assertThrows(AccountKeywordRuleStore.ValidationException.class,
                        () -> store.add("alice", " ,\n ")).getError());
        assertTrue(store.getRules().isEmpty());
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
                new AccountKeywordRule("2", "bob", List.of("c"), false)
        );
        List<AccountKeywordRule> restored =
                AccountKeywordRuleStore.deserialize(AccountKeywordRuleStore.serialize(source));
        assertEquals(2, restored.size());
        assertEquals(List.of("a", "b"), restored.get(0).getKeywords());
        assertFalse(restored.get(1).isEnabled());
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
