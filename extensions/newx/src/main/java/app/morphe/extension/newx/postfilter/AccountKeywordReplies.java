package app.morphe.extension.newx.postfilter;

import app.morphe.extension.newx.utils.NewXUtils;
import app.morphe.extension.newx.utils.ToStringParser;

/**
 * Decides, for an account rule without keywords ("hide every post of @A"), whether a post by @A is
 * a reply to another account and therefore stays visible.
 *
 * <ul>
 *   <li>Not a reply (no replied-to post ID): hidden. Reposts and quotes are not replies.</li>
 *   <li>Reply to @A itself (a self-thread continuation): hidden, it is part of @A's own post.</li>
 *   <li>Reply to someone else, or the replied-to account is unknown: kept.</li>
 * </ul>
 *
 * <p>The replied-to account is read from the timeline item's toString
 * ({@code UrtTimelinePost(postResult=ContextualPost(canonicalPost=CanonicalPost(...,
 * repliedToUserScreenName=...)))}); the first {@code canonicalPost} is the post itself (for a
 * repost, the reposting account's post). Labels survive obfuscation; this runs only for replies
 * by accounts with an every-post rule, so the toString cost stays off the hot path.</p>
 */
public final class AccountKeywordReplies {
    private AccountKeywordReplies() {
    }

    public static boolean isReplyToOtherAccount(
            Object repliedPostId,
            String authorScreenName,
            Object timelineItem
    ) {
        if (NewXUtils.identifierToString(repliedPostId) == null) return false;
        String description = timelineItem == null ? null : String.valueOf(timelineItem);
        String canonical = ToStringParser.fieldValue(description, "canonicalPost");
        String repliedTo = ToStringParser.fieldValue(
                canonical != null ? canonical : description,
                "repliedToUserScreenName"
        );
        if (repliedTo == null || repliedTo.isEmpty()) return true;
        String author = AccountKeywordRule.normalizeAccount(authorScreenName);
        return author.isEmpty() || !author.equals(AccountKeywordRule.normalizeAccount(repliedTo));
    }
}
