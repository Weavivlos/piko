package app.morphe.extension.newx.postfilter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public class AccountKeywordFilterTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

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

    /** 2026/12/19 本人: timelines hide the replies too; post detail, notifications and profile keep them. */
    @Test
    public void timelineSurfaceHidesRepliesToOthersToo() {
        AccountKeywordRuleStore store = new AccountKeywordRuleStore(new FakePersistence());
        store.add("alice", "");
        PostFilterRuleStore.Snapshot timeline = store.snapshotFor(AccountKeywordRuleStore.Surface.TIMELINE);

        assertEquals("ACCOUNT_ALL", PostFilterMatcher.findMatchReason("@bob thanks", "alice", timeline, () -> {
            throw new AssertionError("timelines must not ask the reply probe");
        }));
        assertNull(PostFilterMatcher.findMatchReason("@alice hi", "carol", timeline, () -> true));
        for (AccountKeywordRuleStore.Surface surface : new AccountKeywordRuleStore.Surface[]{
                AccountKeywordRuleStore.Surface.POST_DETAIL,
                AccountKeywordRuleStore.Surface.NOTIFICATIONS,
                AccountKeywordRuleStore.Surface.PROFILE}) {
            assertSame(store.snapshot(), store.snapshotFor(surface));
            assertNull(PostFilterMatcher.findMatchReason("@bob thanks", "alice", store.snapshotFor(surface), () -> true));
        }
        // Stable identity for the traversal memo until the rules change.
        assertSame(timeline, store.snapshotFor(AccountKeywordRuleStore.Surface.TIMELINE));
        store.add("dave", "");
        PostFilterRuleStore.Snapshot rebuilt = store.snapshotFor(AccountKeywordRuleStore.Surface.TIMELINE);
        assertNotSame(timeline, rebuilt);
        assertEquals("ACCOUNT_ALL", PostFilterMatcher.findMatchReason("@bob hi", "dave", rebuilt, () -> true));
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
    public void menuRulesBelongToTheSignedInAccount() {
        String[] me = {"1"};
        FakePersistence persistence = new FakePersistence();
        AccountKeywordRuleStore store = new AccountKeywordRuleStore(persistence,
                AccountKeywordRuleStore.Exchange.NONE, () -> me[0]);
        assertEquals(Boolean.TRUE, store.toggleEveryPostHere("Bob"));
        assertTrue(store.hidesEveryPostHere("@bob"));
        assertTrue(store.snapshot().hasAccountKeywordRules());
        me[0] = "2";
        assertFalse(store.hidesEveryPostHere("bob"));
        assertFalse(store.snapshot().hasAccountKeywordRules());
        me[0] = "";
        assertEquals(null, store.toggleEveryPostHere("bob"));
        assertFalse(store.snapshot().hasAccountKeywordRules());
        assertEquals("1", new AccountKeywordRuleStore(persistence).getRules().get(0).getViewer());
    }

    @Test
    public void showingASharedRulesAccountKeepsItHiddenForOtherAccounts() {
        String[] me = {"1"};
        AccountKeywordRuleStore store = new AccountKeywordRuleStore(new FakePersistence(),
                AccountKeywordRuleStore.Exchange.NONE, () -> me[0]);
        store.importJson("{\"rules\":[{\"account\":\"bob\"},{\"account\":\"x\",\"viewer\":\"me\"}]}");
        assertEquals(1, store.getRules().size());
        assertEquals(Boolean.FALSE, store.toggleEveryPostHere("bob"));
        assertFalse(store.hidesEveryPostHere("bob"));
        me[0] = "2";
        assertTrue(store.hidesEveryPostHere("bob"));
        me[0] = "1";
        assertEquals(Boolean.TRUE, store.toggleEveryPostHere("bob"));
        assertEquals(1, store.getRules().size());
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

    @Test
    public void importMergeAddsNewRulesAndSkipsDuplicatesAndUnreadable() {
        AccountKeywordRuleStore store = new AccountKeywordRuleStore(new FakePersistence());
        AccountKeywordRule existing = store.add("alice", "spoiler");
        AccountKeywordRuleStore.ImportResult result = store.importJson("{\"version\":1,\"mode\":\"merge\",\"rules\":["
                // same account (case, @) and same words: duplicate
                + "{\"id\":\"x1\",\"account\":\"@ALICE\",\"keywords\":[\"SPOILER\"],\"enabled\":true},"
                // new no-word rule, id taken from the file
                + "{\"id\":\"x2\",\"account\":\"bob\",\"keywords\":[],\"enabled\":true},"
                // words as one string, no id, no enabled: id made, enabled
                + "{\"account\":\"carol\",\"keywords\":\"a\\nb\"},"
                // same id as an existing rule: kept with a new id
                + "{\"id\":\"" + existing.getId() + "\",\"account\":\"dave\",\"keywords\":[]},"
                // unreadable: bad account, no account, not an object
                + "{\"account\":\"bad name\",\"keywords\":[]},{\"keywords\":[]},42]}");

        assertTrue(result.ok);
        assertEquals(3, result.added);
        assertEquals(1, result.duplicate);
        assertEquals(3, result.invalid);
        assertEquals(4, result.total);
        List<AccountKeywordRule> rules = store.getRules();
        assertEquals(existing.getId(), rules.get(0).getId());
        assertEquals("x2", rules.get(1).getId());
        assertTrue(rules.get(1).hidesAllPosts());
        assertEquals(List.of("a", "b"), rules.get(2).getKeywords());
        assertTrue(rules.get(2).isEnabled());
        assertFalse(rules.get(3).getId().equals(existing.getId()));
        assertEquals("ACCOUNT_ALL", PostFilterMatcher.findMatchReason("anything", "bob", store.snapshot()));

        // Importing the same file again changes nothing.
        AccountKeywordRuleStore.ImportResult again = store.importJson(
                "{\"rules\":[{\"account\":\"bob\",\"keywords\":[]}]}");
        assertEquals(0, again.added);
        assertEquals(1, again.duplicate);
        assertEquals(4, store.getRules().size());
    }

    @Test
    public void importMergeRemovesByIdFirst() {
        AccountKeywordRuleStore store = new AccountKeywordRuleStore(new FakePersistence());
        AccountKeywordRule test = store.add("tester", "");
        store.add("keep", "");
        AccountKeywordRuleStore.ImportResult result = store.importJson(
                "{\"version\":1,\"rules\":[],\"remove\":[\"" + test.getId() + "\",\"unknown\"]}");
        assertTrue(result.ok);
        assertEquals(1, result.removed);
        assertEquals(1, store.getRules().size());
        assertEquals("keep", store.getRules().get(0).getAccount());
    }

    @Test
    public void importReplaceSwapsAllButNotWhenARuleIsUnreadable() {
        AccountKeywordRuleStore store = new AccountKeywordRuleStore(new FakePersistence());
        store.add("alice", "one");
        AccountKeywordRuleStore.ImportResult refused = store.importJson("{\"version\":1,\"mode\":\"replace\",\"rules\":["
                + "{\"id\":\"r1\",\"account\":\"bob\",\"keywords\":[],\"enabled\":true},"
                + "{\"account\":\"\",\"keywords\":[]}]}");
        assertFalse(refused.ok);
        assertEquals("alice", store.getRules().get(0).getAccount());

        AccountKeywordRuleStore.ImportResult result = store.importJson("{\"version\":1,\"mode\":\"replace\",\"rules\":["
                + "{\"id\":\"r1\",\"account\":\"bob\",\"keywords\":[],\"enabled\":false},"
                + "{\"id\":\"r1\",\"account\":\"carol\",\"keywords\":[\"x\"],\"enabled\":true}]}");
        assertTrue(result.ok);
        assertEquals(2, result.total);
        assertEquals(1, result.removed);
        assertEquals("bob", store.getRules().get(0).getAccount());
        assertFalse(store.getRules().get(0).isEnabled());
        assertFalse(store.getRules().get(1).getId().equals("r1"));
    }

    @Test
    public void brokenImportChangesNothing() {
        AccountKeywordRuleStore store = new AccountKeywordRuleStore(new FakePersistence());
        store.add("alice", "one");
        for (String broken : List.of("{\"rules\":[", "not json", "{\"version\":2,\"rules\":[]}",
                "{\"mode\":\"wipe\",\"rules\":[]}", "{\"version\":1}")) {
            AccountKeywordRuleStore.ImportResult result = store.importJson(broken);
            assertFalse(broken, result.ok);
            assertTrue(broken, result.error != null);
        }
        assertEquals(1, store.getRules().size());
    }

    @Test
    public void inboxIsAppliedOnReadAndExportFollowsEveryChange() {
        FakeExchange exchange = new FakeExchange();
        AccountKeywordRuleStore store = new AccountKeywordRuleStore(new FakePersistence(), exchange);
        assertTrue(store.getRules().isEmpty());
        assertEquals(1, exchange.exports.size()); // exported once after loading

        exchange.pending = "{\"version\":1,\"mode\":\"merge\",\"rules\":[{\"account\":\"bob\",\"keywords\":[]}]}";
        // Any read (timeline snapshot, settings list) picks the pushed file up.
        assertTrue(store.snapshot().hasAccountKeywordRules());
        assertTrue(exchange.lastResult.ok);
        assertEquals(1, exchange.lastResult.added);
        assertTrue(exchange.lastExport().contains("\"bob\""));

        exchange.pending = "{broken";
        assertEquals(1, store.getRules().size());
        assertFalse(exchange.lastResult.ok);

        store.add("carol", "x");
        assertTrue(exchange.lastExport().contains("\"carol\""));
    }

    @Test
    public void httpResponseParserHandlesPlainChunkedAnd304() throws Exception {
        byte[] plain = ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n\r\n{\"ok\":true,\"rev\":\"abc\"}")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        AccountKeywordRuleExchange.HttpResponse r1 = AccountKeywordRuleExchange.parseHttpResponse(plain);
        assertEquals(200, r1.status);
        assertEquals("{\"ok\":true,\"rev\":\"abc\"}", r1.body);

        byte[] chunked = ("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n6\r\n world\r\n0\r\n\r\n")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        AccountKeywordRuleExchange.HttpResponse r2 = AccountKeywordRuleExchange.parseHttpResponse(chunked);
        assertEquals(200, r2.status);
        assertEquals("hello world", r2.body);

        byte[] notMod = ("HTTP/1.1 304 Not Modified\r\nX-XPM-Rev: abc\r\n\r\n")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        AccountKeywordRuleExchange.HttpResponse r3 = AccountKeywordRuleExchange.parseHttpResponse(notMod);
        assertEquals(304, r3.status);
        assertEquals("", r3.body);
    }

    @Test
    public void remoteListKeepsIdsAndNeverOverwritesANewerChange() {
        AccountKeywordRuleStore store = new AccountKeywordRuleStore(new FakePersistence());
        AccountKeywordRule alice = store.add("alice", "");
        List<AccountKeywordRule> before = store.getRules();
        assertNull(store.applyRemote("{\"rules\":[]}", () -> false));
        assertSame(before, store.getRules());
        // Same rules under other ids: nothing published, our id stays.
        store.applyRemote("{\"rules\":[{\"id\":\"other\",\"account\":\"Alice\",\"keywords\":[]}]}", () -> true);
        assertSame(before, store.getRules());
        store.applyRemote("{\"rules\":[{\"id\":\"other\",\"account\":\"alice\",\"keywords\":[]},"
                + "{\"id\":\"b\",\"account\":\"bob\",\"keywords\":[]}]}", () -> true);
        assertEquals(2, store.getRules().size());
        assertEquals(alice.getId(), store.getRules().get(0).getId());
        store.applyRemote("{\"rules\":[{\"account\":\"bob\",\"keywords\":[]}]}", () -> true);
        assertEquals(1, store.getRules().size());
        assertEquals("bob", store.getRules().get(0).getAccount());
    }

    @Test
    public void changeMadeWhileTheHubIsDownIsSentLater() throws Exception {
        FakeHub hub = new FakeHub("alice");
        FakePersistence persistence = new FakePersistence();
        File dir = temp.newFolder();
        Files.write(new File(dir, "piko-sync.json").toPath(),
                "{\"url\":\"http://hub/api\",\"device\":\"s25\"}".getBytes(StandardCharsets.UTF_8));
        File marker = new File(dir, AccountKeywordRuleExchange.UNSENT_FILE);

        SyncedStore phone = new SyncedStore(dir, persistence, hub);
        assertEquals(Set.of("alice"), phone.accounts()); // read at start
        hub.down = true;
        phone.store.add("bob", "");
        phone.settle();
        assertTrue(marker.isFile());
        assertEquals(1, phone.network.getQueue().size()); // one retry waiting
        assertEquals(Set.of("alice"), hub.accounts);

        // Another device adds a rule, X restarts, the hub is back: nothing is lost on either side.
        phone.network.shutdownNow();
        hub.accounts.add("carol");
        hub.down = false;
        phone = new SyncedStore(dir, persistence, hub);
        assertEquals(Set.of("alice", "bob", "carol"), phone.accounts());
        assertEquals(Set.of("alice", "bob", "carol"), hub.accounts);
        assertFalse(marker.isFile());

        // Without a restart, coming back to the front sends it.
        hub.down = true;
        phone.store.add("dave", "");
        phone.settle();
        hub.down = false;
        phone.exchange.onResumed(dir);
        phone.settle();
        assertTrue(hub.accounts.contains("dave"));
        assertFalse(marker.isFile());
        int posts = hub.posts;
        phone.exchange.onResumed(dir);
        phone.settle();
        assertEquals(posts, hub.posts); // nothing unsent: no more POST
        phone.network.shutdownNow();
    }

    @Test
    public void accountNamesAreReadFromXAndSharedThroughTheHub() throws Exception {
        String post = "ContextualPost(author=MinimalUser(id=1, screenName=Bob, name=ボブ, (仮) a=b, profileImageUrl=u))";
        assertEquals("ボブ, (仮) a=b", AccountNames.nameIn(post, "Bob"));
        assertEquals("Bo", AccountNames.nameIn("MinimalUser(screenName=Bob, name=Bo)", "Bob"));
        assertEquals(null, AccountNames.nameIn("MinimalUser(id=1, screenName=Bobby, name=x)", "Bob"));

        FakeHub hub = new FakeHub("alice", "bob");
        hub.names.put("alice", "ありす");
        FakePersistence persistence = new FakePersistence();
        File dir = temp.newFolder();
        Files.write(new File(dir, "piko-sync.json").toPath(),
                "{\"url\":\"http://hub/api\",\"device\":\"s25\"}".getBytes(StandardCharsets.UTF_8));
        SyncedStore phone = new SyncedStore(dir, persistence, hub);
        phone.accounts();
        assertEquals("ありす", phone.store.names().get("@Alice"));
        assertEquals("", phone.store.names().get("bob"));

        phone.store.names().learn("Bob", post, false);
        assertEquals("ボブ, (仮) a=b", phone.store.names().get("bob"));
        phone.store.add("carol", ""); // the names ride on the next sync
        phone.settle();
        assertEquals("ボブ, (仮) a=b", hub.names.get("bob"));
        assertEquals(null, phone.store.names().unsent());
        phone.network.shutdownNow();

        // Kept over a restart without the hub.
        hub.down = true;
        phone = new SyncedStore(dir, persistence, hub);
        assertEquals("ボブ, (仮) a=b", phone.store.names().get("bob"));
        phone.network.shutdownNow();
    }

    /** A hub that unions what it gets; rev = the sorted list. */
    private static final class FakeHub implements AccountKeywordRuleExchange.Transport {
        final Set<String> accounts = new java.util.TreeSet<>();
        volatile boolean down;
        volatile int posts;
        final Map<String, String> names = new java.util.concurrent.ConcurrentHashMap<>();

        FakeHub(String... start) { accounts.addAll(List.of(start)); }

        @Override
        public AccountKeywordRuleExchange.HttpResponse request(String method, String url, String token,
                String device, String rev, String body) throws IOException {
            if (down) throw new IOException("connection refused");
            try {
                if (url.endsWith("/names")) {
                    JSONObject sent = new JSONObject(body).getJSONObject("names");
                    for (java.util.Iterator<String> it = sent.keys(); it.hasNext(); ) {
                        String account = it.next();
                        if (accounts.contains(account)) names.put(account, sent.getString(account));
                    }
                    return new AccountKeywordRuleExchange.HttpResponse(200,
                            new JSONObject().put("names", new JSONObject(names)).toString());
                }
                if (body != null) {
                    posts++;
                    for (AccountKeywordRule rule : AccountKeywordRuleStore.deserialize(body)) {
                        accounts.add(rule.getNormalizedAccount());
                    }
                }
                org.json.JSONArray rules = new org.json.JSONArray();
                for (String account : accounts) {
                    rules.put(new JSONObject().put("account", account).put("keywords", new org.json.JSONArray()));
                }
                return new AccountKeywordRuleExchange.HttpResponse(200, new JSONObject()
                        .put("rev", String.join(",", accounts))
                        .put("data", new JSONObject().put("rules", rules).put("names", new JSONObject(names))).toString());
            } catch (JSONException exception) {
                throw new IOException(exception);
            }
        }
    }

    private static final class SyncedStore {
        final ScheduledThreadPoolExecutor network = new ScheduledThreadPoolExecutor(1);
        final AccountKeywordRuleExchange exchange;
        final AccountKeywordRuleStore store;

        SyncedStore(File dir, FakePersistence persistence, FakeHub hub) throws Exception {
            AccountKeywordRuleStore[] holder = new AccountKeywordRuleStore[1];
            exchange = new AccountKeywordRuleExchange(dir, hub, () -> holder[0], () -> 0L, network);
            holder[0] = store = new AccountKeywordRuleStore(persistence, exchange);
            store.getRules();
            settle();
        }

        /** Waits for the queued request; a retry that is due later stays in the queue. */
        void settle() throws Exception { network.submit(() -> { }).get(10, TimeUnit.SECONDS); }

        Set<String> accounts() {
            Set<String> names = new java.util.TreeSet<>();
            for (AccountKeywordRule rule : store.getRules()) names.add(rule.getNormalizedAccount());
            return names;
        }
    }

    private static final class FakeExchange implements AccountKeywordRuleStore.Exchange {
        String pending;
        AccountKeywordRuleStore.ImportResult lastResult;
        final List<String> exports = new ArrayList<>();

        @Override public String poll() {
            String value = pending;
            pending = null;
            return value;
        }

        @Override public void finished(AccountKeywordRuleStore.ImportResult result) { lastResult = result; }

        @Override public void export(String serialized) { exports.add(serialized); }

        String lastExport() { return exports.get(exports.size() - 1); }
    }

    private enum SampleType { FOLLOWING }

    private static final class FakePersistence implements AccountKeywordRuleStore.Persistence {
        private String rules;
        private String names = "";
        private final Map<String, Boolean> booleans = new HashMap<>();

        @Override public String readRules() { return rules; }

        @Override public void writeRules(String value) { rules = value; }

        @Override public String readNames() { return names; }

        @Override public void writeNames(String value) { names = value; }

        @Override public boolean readBoolean(String key, boolean defaultValue) {
            return booleans.getOrDefault(key, defaultValue);
        }

        @Override public void writeBoolean(String key, boolean value) { booleans.put(key, value); }
    }
}
