package app.morphe.extension.newx.postfilter;

public final class PostFilterMatcher {
    private PostFilterMatcher() {
    }

    /**
     * Weavivlos fork: lazily answers whether the post being matched is a reply to another account.
     * Only asked for authors with an every-post account rule, so it may be slow (toString parsing).
     */
    public interface ReplyProbe {
        boolean isReplyToOtherAccount();
    }

    public static String findMatchReason(
            String postText,
            String authorScreenName,
            PostFilterRuleStore.Snapshot snapshot
    ) {
        return findMatchReason(postText, authorScreenName, snapshot, null);
    }

    public static String findMatchReason(
            String postText,
            String authorScreenName,
            PostFilterRuleStore.Snapshot snapshot,
            ReplyProbe replyProbe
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
        // Weavivlos fork: account-scoped rules. The author of a repost is the account that reposted.
        if (snapshot.hasAccountKeywordRules() && authorScreenName != null && !authorScreenName.isEmpty()) {
            String account = AccountKeywordRule.normalizeAccount(authorScreenName);
            // Every post, repost and quote of the account; replies to other accounts stay visible.
            if (snapshot.hidesAllPostsOf(account)
                    && (replyProbe == null || !replyProbe.isReplyToOtherAccount())) {
                return "ACCOUNT_ALL";
            }
            // Author AND keyword.
            PhraseMatcher accountKeywords = snapshot.accountMatcher(account);
            if (accountKeywords != null && postText != null && !postText.isEmpty()
                    && accountKeywords.matches(PostFilterRule.normalize(postText))) {
                return "ACCOUNT_KEYWORD";
            }
        }
        return null;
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
