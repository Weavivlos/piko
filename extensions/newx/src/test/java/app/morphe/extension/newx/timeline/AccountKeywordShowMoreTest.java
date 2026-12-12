package app.morphe.extension.newx.timeline;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import app.morphe.extension.newx.postfilter.AccountRuleMatcher;
import app.morphe.extension.newx.postfilter.PostFilterRuleStore;

/**
 * Weavivlos fork: a thread's "Show more replies" cursor right after a post the account filter hid
 * goes with it; after a visible post it stays (same meaning as XPseudoMute's evaluateShowMore).
 */
public class AccountKeywordShowMoreTest {
    private static final PostFilterRuleStore.Snapshot HIDE_ALICE =
            PostFilterRuleStore.Snapshot.forAccountRules(AccountRuleMatcher.of(Map.of(), Set.of("alice")));

    private static final TimelineModelAccess MODELS = new TimelineModelAccess() {
        @Override boolean isModuleItem(Object value) { return value instanceof Item; }
        @Override boolean isModule(Object value) { return value instanceof Module; }
        @Override Object getModuleItem(Object wrapper) { return ((Item) wrapper).item; }
        @Override boolean isModuleItemDispensable(Object wrapper) { return false; }
        @Override Object copyModuleItem(Object wrapper, Object item, boolean dispensable) { return new Item(item); }
        @Override List<?> getModuleChildren(Object module) { return ((Module) module).children; }
        @Override Object getModuleDisplayType(Object module) { return null; }
        @Override Object copyModule(Object module, List<?> children, Object displayType) {
            List<Item> copied = new ArrayList<>();
            for (Object child : children) copied.add((Item) child);
            return new Module(copied);
        }
        @Override String getModuleEntryId(Object module) { return "conversationthread-1"; }
        @Override boolean isPost(Object value) { return value instanceof Post; }
        @Override Object getPostId(Object post) { return ((Post) post).id; }
        @Override String getPostText(Object post) { return ((Post) post).text; }
        @Override String getPostAuthorScreenName(Object post) { return ((Post) post).author; }
        @Override Object getPostRepliedPostId(Object post) { return null; }
    };

    @Test
    public void recognisesOnlyTheShowMoreCursor() {
        assertTrue(AccountKeywordShowMore.isShowMoreCursor(new Cursor("ShowMore")));
        assertFalse(AccountKeywordShowMore.isShowMoreCursor(new Cursor("ShowMoreThreads")));
        assertFalse(AccountKeywordShowMore.isShowMoreCursor(new Cursor("Bottom")));
        assertFalse(AccountKeywordShowMore.isShowMoreCursor(null));
    }

    @Test
    public void dropsShowMoreAfterAHiddenPost() {
        Post hidden = new Post(1L, "alice", "hello");
        Post bob = new Post(2L, "bob", "hi");
        Cursor more = new Cursor("ShowMore");
        Module module = new Module(List.of(new Item(hidden), new Item(more), new Item(bob)));

        List<?> out = (List<?>) NewXTimelineFilter.filterPostsByKeyword(new ArrayList<>(List.of(module)), true, HIDE_ALICE, MODELS);

        assertEquals(1, out.size());
        assertEquals(List.of(bob), ((Module) out.get(0)).items());
    }

    @Test
    public void keepsShowMoreAfterAVisiblePost() {
        Post bob = new Post(2L, "bob", "hi");
        Cursor more = new Cursor("ShowMore");
        Module module = new Module(List.of(new Item(bob), new Item(more)));
        List<Object> input = new ArrayList<>(List.of(module));

        assertSame(input, NewXTimelineFilter.filterPostsByKeyword(input, true, HIDE_ALICE, MODELS));
    }

    @Test
    public void removesAThreadLeftWithOnlyItsShowMore() {
        Post hidden = new Post(1L, "alice", "hello");
        Post other = new Post(3L, "carol", "x");
        Module module = new Module(List.of(new Item(hidden), new Item(new Cursor("ShowMore"))));

        List<?> out = (List<?>) NewXTimelineFilter.filterPostsByKeyword(new ArrayList<>(List.of(module, other)), true, HIDE_ALICE, MODELS);

        assertEquals(List.of(other), out);
    }

    @Test
    public void leavesOtherCursorsAfterAHiddenPost() {
        Post hidden = new Post(1L, "alice", "hello");
        Cursor bottom = new Cursor("Bottom");
        Module module = new Module(List.of(new Item(hidden), new Item(bottom)));

        List<?> out = (List<?>) NewXTimelineFilter.filterPostsByKeyword(new ArrayList<>(List.of(module)), true, HIDE_ALICE, MODELS);

        assertEquals(List.of(bottom), ((Module) out.get(0)).items());
    }

    private record Post(Object id, String author, String text) {
        @Override public String toString() {
            return "UrtTimelinePost(postResult=ContextualPost(canonicalPost=CanonicalPost(id=" + id + ", text=" + text
                    + ", author=MinimalUser(screenName=" + author + "), repliedPostId=null, repliedToUserScreenName=null)))";
        }
    }

    /** toString mirrors X's com.x.models.TimelineCursor inside its timeline item. */
    private record Cursor(String type) {
        @Override public String toString() {
            return "UrtTimelineCursor(cursor=TimelineCursor(cursorType=" + type + ", value=abc, actionText=Show more replies, labelText=null))";
        }
    }

    private record Item(Object item) { }

    private record Module(List<Item> children) {
        List<Object> items() {
            List<Object> out = new ArrayList<>();
            for (Item child : children) out.add(child.item);
            return out;
        }
    }
}
