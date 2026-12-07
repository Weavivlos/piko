package app.morphe.extension.newx.postfilter;

public final class PostFilterMatcher {
    private PostFilterMatcher() {
    }

    public static String findMatchReason(
            String postText,
            String authorScreenName,
            PostFilterRuleStore.Snapshot snapshot
    ) {
        if (snapshot == null || !snapshot.hasEnabledRules()) return null;
        PhraseMatcher content = snapshot.contentMatcher();
        if (!content.isEmpty() && postText != null && !postText.isEmpty()
                && content.matches(PostFilterRule.normalize(postText))) {
            return "KEYWORD_MAIN_TEXT";
        }
        PhraseMatcher usernames = snapshot.usernameMatcher();
        if (!usernames.isEmpty() && authorScreenName != null && !authorScreenName.isEmpty()
                && usernames.matches(PostFilterRule.normalize(authorScreenName))) {
            return "KEYWORD_USERNAME";
        }
        if (snapshot.hasAccountKeywordRules()) return snapshot.accountRules().findMatchReason(postText, authorScreenName, null); // Weavivlos fork
        return null;
    }

    // Weavivlos fork: the traversal passes a ReplyProbe for account rules (account snapshots hold no upstream phrases).
    public static String findMatchReason(String postText, String authorScreenName, PostFilterRuleStore.Snapshot snapshot, AccountRuleMatcher.ReplyProbe replyProbe) {
        if (snapshot == null || !snapshot.hasAccountKeywordRules()) return findMatchReason(postText, authorScreenName, snapshot);
        return snapshot.accountRules().findMatchReason(postText, authorScreenName, replyProbe);
    }

    public static String findMatchReason(
            String postText,
            PostFilterRuleStore.Snapshot snapshot
    ) {
        return findMatchReason(postText, null, snapshot);
    }

    public static String normalize(String value) {
        return PostFilterRule.normalize(value);
    }
}
