package app.morphe.extension.newx.postfilter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import org.junit.After;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Weavivlos fork: the "Hide @name from timelines" post-menu item (AccountTimelineHideOption). */
public class AccountTimelineHideOptionTest {
    /** Stand-in for X's PostActionType; names are what matter. */
    enum Action { Bookmark, AddRemoveFromList, Mute, Unmute, Block, Report, ReactWithVideo }

    /** Stand-in for X's option group: one List field, a (List) constructor. */
    static final class Group {
        final List<?> actions;

        Group(List<?> actions) {
            this.actions = actions;
        }
    }

    /** toString shape of X 12.41.0's postAuthor (com.x.models MinimalUser), recorded on a phone; names made up. */
    static final class User {
        final String screenName;

        User(String screenName) {
            this.screenName = screenName;
        }

        @Override
        public String toString() {
            return "MinimalUser(id=1974444469870309376, screenName=" + screenName + ", name=X (仮, profileImageUrl="
                    + "https://pbs.twimg.com/profile_images/1/a_normal.jpg, verifiedType=NotVerified, userLabel=null, "
                    + "isProtected=false, friendship=Friendship(isFollowedByMe=true, isFollowingMe=true, "
                    + "isMutedByMe=false, canDM=true))";
        }
    }

    private final Locale saved = Locale.getDefault();

    @After
    public void restoreLocale() {
        Locale.setDefault(saved);
    }

    @Test
    public void insertsRightAboveMute() {
        List<?> groups = Arrays.asList(
                new Group(Arrays.asList(Action.Bookmark)),
                new Group(Arrays.asList(Action.AddRemoveFromList, Action.Mute, Action.Block, Action.Report)));
        List<?> result = AccountTimelineHideOption.addOption(groups);
        assertEquals(Arrays.asList(Action.AddRemoveFromList, Action.ReactWithVideo, Action.Mute, Action.Block,
                Action.Report), ((Group) result.get(1)).actions);
        assertSame(groups.get(0), result.get(0));
    }

    @Test
    public void insertsAboveUnmuteForMutedAccounts() {
        List<?> result = AccountTimelineHideOption.addOption(
                Arrays.asList(new Group(Arrays.asList(Action.Unmute, Action.Block))));
        assertEquals(Arrays.asList(Action.ReactWithVideo, Action.Unmute, Action.Block), ((Group) result.get(0)).actions);
    }

    @Test
    public void ownPostsWithoutMuteGetNoItemAndItIsNeverAddedTwice() {
        List<?> own = Arrays.asList(new Group(Arrays.asList(Action.Bookmark, Action.Report)));
        assertSame(own, AccountTimelineHideOption.addOption(own));
        List<?> already = Arrays.asList(new Group(Arrays.asList(Action.ReactWithVideo, Action.Mute)));
        assertSame(already, AccountTimelineHideOption.addOption(already));
    }

    @Test
    public void readsTheScreenNameFromTheRecordedAuthorShape() {
        assertEquals("example_user", AccountTimelineHideOption.screenNameOf(new User("example_user")));
        assertEquals(null, AccountTimelineHideOption.screenNameOf(null));
        assertEquals(null, AccountTimelineHideOption.screenNameOf("UnavailableUser(id=1, reason=Suspended)"));
    }

    @Test
    public void recordsTheAuthorOfTheOpenMenuOnly() {
        AccountTimelineHideOption.resetForTest();
        // The timeline builds closed states for every visible post; they never name the menu.
        AccountTimelineHideOption.onPostOptionsState(false, new User("nobody"));
        assertEquals(null, AccountTimelineHideOption.openMenuAuthor());
        AccountTimelineHideOption.onPostOptionsState(true, new User("tiamituki"));
        assertEquals("tiamituki", AccountTimelineHideOption.openMenuAuthor());
        AccountTimelineHideOption.onPostOptionsState(false, new User("someone_else"));
        assertEquals("tiamituki", AccountTimelineHideOption.openMenuAuthor());
        // An open state without a readable author keeps the recorded one.
        AccountTimelineHideOption.onPostOptionsState(true, null);
        assertEquals("tiamituki", AccountTimelineHideOption.openMenuAuthor());
    }

    @Test
    public void labels() {
        Locale.setDefault(Locale.JAPAN);
        assertEquals("@tiamitukiさんをTL非表示", AccountTimelineHideOption.label("tiamituki", false));
        assertEquals("@tiamitukiさんのTL非表示を解除", AccountTimelineHideOption.label("tiamituki", true));
        assertEquals("このアカウントをTL非表示", AccountTimelineHideOption.label(null, false));
        Locale.setDefault(Locale.US);
        assertEquals("Hide @a_b from timelines", AccountTimelineHideOption.label("a_b", false));
        assertEquals("Show @a_b in timelines", AccountTimelineHideOption.label("a_b", true));
    }
}
