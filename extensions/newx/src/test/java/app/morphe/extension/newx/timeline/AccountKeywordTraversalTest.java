package app.morphe.extension.newx.timeline;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import app.morphe.extension.newx.postfilter.AccountRuleMatcher;
import app.morphe.extension.newx.postfilter.PostFilterRuleStore;

/**
 * Weavivlos fork: every-post account rules through the real timeline traversal
 * (NewXTimelineFilter.filterItem -> PostFilterMatcher -> AccountKeywordReplies).
 */
public class AccountKeywordTraversalTest {
    private static final TimelineModelAccess MODELS = new TimelineModelAccess() {
        @Override boolean isPost(Object value) { return value instanceof Post; }
        @Override String getPostText(Object post) { return ((Post) post).text; }
        @Override String getPostAuthorScreenName(Object post) { return ((Post) post).author; }
        @Override Object getPostRepliedPostId(Object post) { return ((Post) post).repliedPostId; }
    };

    @Test
    public void hidesPostsAndRepostsOfTheAccountButKeepsItsRepliesToOthers() {
        PostFilterRuleStore.Snapshot snapshot =
                PostFilterRuleStore.Snapshot.forAccountRules(AccountRuleMatcher.of(Map.of(), Set.of("alice")));
        Post own = new Post("alice", "hello", null, null);
        Post repost = new Post("alice", "RT original", null, null); // author = reposting account
        Post selfThread = new Post("alice", "part 2", 10L, "alice");
        Post replyToBob = new Post("alice", "@bob thanks", 11L, "bob");
        Post replyUnknownTarget = new Post("alice", "@x hi", 12L, null);
        Post other = new Post("carol", "hello", null, null);

        List<Object> input = new ArrayList<>(List.of(own, repost, selfThread, replyToBob, replyUnknownTarget, other));
        Object filtered = NewXTimelineFilter.filterPostsByKeyword(input, true, snapshot, MODELS);

        assertEquals(List.of(replyToBob, replyUnknownTarget, other), filtered);
    }

    /** Timelines (home, lists, search...): the account's replies to others are hidden too (2026/12/19). */
    @Test
    public void timelinesHideEveryPostOfTheAccountIncludingRepliesToOthers() {
        PostFilterRuleStore.Snapshot snapshot = PostFilterRuleStore.Snapshot.forAccountRules(
                AccountRuleMatcher.of(Map.of(), Set.of("alice")).hidingRepliesToOthers());
        Post own = new Post("alice", "hello", null, null);
        Post selfThread = new Post("alice", "part 2", 10L, "alice");
        Post replyToBob = new Post("alice", "@bob thanks", 11L, "bob");
        Post replyUnknownTarget = new Post("alice", "@x hi", 12L, null);
        // Only the author counts: carol's reply to alice stays.
        Post carolToAlice = new Post("carol", "@alice hi", 13L, "alice");
        Post other = new Post("carol", "hello", null, null);

        List<Object> input = new ArrayList<>(List.of(own, selfThread, replyToBob, replyUnknownTarget, carolToAlice, other));
        Object filtered = NewXTimelineFilter.filterPostsByKeyword(input, true, snapshot, MODELS);

        assertEquals(List.of(carolToAlice, other), filtered);
    }

    @Test
    public void keywordRulesKeepTheirBehaviour() {
        PostFilterRuleStore.Snapshot snapshot =
                PostFilterRuleStore.Snapshot.forAccountRules(AccountRuleMatcher.of(Map.of("alice", List.of("spoiler")), Set.of()));
        Post spoiler = new Post("alice", "a spoiler", null, null);
        Post replySpoiler = new Post("alice", "@bob spoiler", 11L, "bob");
        Post plain = new Post("alice", "hello", null, null);

        List<Object> input = new ArrayList<>(List.of(spoiler, replySpoiler, plain));
        assertEquals(List.of(plain), NewXTimelineFilter.filterPostsByKeyword(input, true, snapshot, MODELS));
    }

    /** toString mirrors X's UrtTimelinePost so AccountKeywordReplies reads the reply target. */
    private static final class Post {
        final String author;
        final String text;
        final Long repliedPostId;
        final String repliedTo;

        Post(String author, String text, Long repliedPostId, String repliedTo) {
            this.author = author;
            this.text = text;
            this.repliedPostId = repliedPostId;
            this.repliedTo = repliedTo;
        }

        @Override
        public String toString() {
            return "UrtTimelinePost(postResult=ContextualPost(canonicalPost=CanonicalPost(id=1, text=" + text
                    + ", author=MinimalUser(screenName=" + author + "), repliedPostId=" + repliedPostId
                    + ", repliedToUserScreenName=" + repliedTo + "), rePostedPost=null), promotedMetadata=null)";
        }
    }
}
