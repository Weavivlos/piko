package app.morphe.extension.newx.postfilter;

import app.morphe.extension.newx.settings.NewXLogger;
import app.morphe.extension.newx.timeline.NewXTimelineFilter;

/**
 * Entry point called by the "Filter posts by account keyword" patch from the URT timeline
 * success constructor, with that constructor's timeline type and item list.
 *
 * <p>The timeline type is X's (obfuscated) timeline-type enum; only its constant names are used
 * (HOME/FOLLOWING/LIST_POSTS/SEARCH_TOP/NOTIFICATIONS/USER_PROFILE_POSTS_ONLY/CONVERSATION...),
 * because enum constant names survive obfuscation while class names change every release.</p>
 */
public final class AccountKeywordTimelineFilter {
    private AccountKeywordTimelineFilter() {
    }

    public static Object filter(Object timelineType, Object timelineItems) {
        if (timelineItems == null) return null;
        try {
            AccountKeywordRuleStore store = AccountKeywordRuleStore.shared();
            if (!store.isEnabled()) return timelineItems;
            if (!store.snapshot().hasAccountKeywordRules()) return timelineItems;
            AccountKeywordRuleStore.Surface surface = surfaceOf(timelineTypeName(timelineType));
            if (!store.isSurfaceEnabled(surface)) return timelineItems;
            // Timelines hide every-post accounts' replies too; switch screens keep replies to others.
            PostFilterRuleStore.Snapshot snapshot = store.snapshotFor(surface);
            return NewXTimelineFilter.filterPostsByKeyword(timelineItems, true, snapshot);
        } catch (RuntimeException exception) {
            // Never break the timeline: on any failure show it unfiltered.
            NewXLogger.printException(() -> "Account keyword filter failed", exception);
            return timelineItems;
        }
    }

    static String timelineTypeName(Object timelineType) {
        if (timelineType == null) return "";
        if (timelineType instanceof Enum<?> value) return value.name();
        return String.valueOf(timelineType);
    }

    /** Unknown or future timeline types count as ordinary timelines. */
    static AccountKeywordRuleStore.Surface surfaceOf(String timelineTypeName) {
        if (timelineTypeName == null) return AccountKeywordRuleStore.Surface.TIMELINE;
        String name = timelineTypeName;
        if (name.startsWith("NOTIFICATION")) return AccountKeywordRuleStore.Surface.NOTIFICATIONS;
        if (name.startsWith("USER_PROFILE_") || name.equals("IMMERSIVE_MEDIA_PLAYER_PROFILE")) {
            return AccountKeywordRuleStore.Surface.PROFILE;
        }
        if (name.equals("CONVERSATION") || name.equals("HIDDEN_REPLIES") || name.equals("EDIT_HISTORY")) {
            return AccountKeywordRuleStore.Surface.POST_DETAIL;
        }
        return AccountKeywordRuleStore.Surface.TIMELINE;
    }
}
