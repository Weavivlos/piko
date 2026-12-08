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

    /** toString shape of X's PostOptionsState. */
    static final class State {
        final boolean open;
        final String screenName;

        State(boolean open, String screenName) {
            this.open = open;
            this.screenName = screenName;
        }

        @Override
        public String toString() {
            return "PostOptionsState(showOptionsDialog=" + open + ", postAuthor=User(id=1, name=Chia, screenName="
                    + screenName + ", isVerified=false), options=[Group(actions=[Mute])], feedbackPrompts={})";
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

    /** toString of a state whose options already carry the item (menu built, flag not set). */
    static final class CarrierState {
        final String text;

        CarrierState(String screenName) {
            text = "PostOptionsState(showOptionsDialog=false, postAuthor=MinimalUser(id=2, screenName=" + screenName
                    + ", name=X (仮, profileImageUrl=https://a/b.jpg, verifiedType=None), options=[Group(actions="
                    + "[ReactWithVideo, Mute])], feedbackPrompts={})";
        }

        @Override
        public String toString() {
            return text;
        }
    }

    @Test
    public void withoutTheOpenFlagTheStateCarryingTheItemGivesTheAuthor() {
        AccountTimelineHideOption.resetForTest();
        AccountTimelineHideOption.onPostOptionsState(new State(false, "nobody"));
        assertEquals(null, AccountTimelineHideOption.openMenuAuthor());
        AccountTimelineHideOption.onPostOptionsState(new CarrierState("_ryu15_"));
        assertEquals("_ryu15_", AccountTimelineHideOption.openMenuAuthor());
        // Once the flag is seen, only flagged states count.
        AccountTimelineHideOption.onPostOptionsState(new State(true, "tiamituki"));
        AccountTimelineHideOption.onPostOptionsState(new CarrierState("other"));
        assertEquals("tiamituki", AccountTimelineHideOption.openMenuAuthor());
    }

    @Test
    public void aStateWithoutAuthorKeepsTheRecordedOne() {
        AccountTimelineHideOption.resetForTest();
        AccountTimelineHideOption.onPostOptionsState(new State(true, "tiamituki"));
        AccountTimelineHideOption.onPostOptionsState(new Object() {
            @Override
            public String toString() {
                return "PostOptionsState(showOptionsDialog=true, postAuthor=null, options=[])";
            }
        });
        assertEquals("tiamituki", AccountTimelineHideOption.openMenuAuthor());
    }

    @Test
    public void recordsTheAuthorOfTheOpenMenuOnly() {
        AccountTimelineHideOption.resetForTest();
        AccountTimelineHideOption.onPostOptionsState(new State(true, "tiamituki"));
        assertEquals("tiamituki", AccountTimelineHideOption.openMenuAuthor());
        AccountTimelineHideOption.onPostOptionsState(new State(false, "someone_else"));
        assertEquals("tiamituki", AccountTimelineHideOption.openMenuAuthor());
        AccountTimelineHideOption.onPostOptionsState(null);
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
