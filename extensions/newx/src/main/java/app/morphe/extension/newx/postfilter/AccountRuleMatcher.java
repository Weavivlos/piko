package app.morphe.extension.newx.postfilter;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Weavivlos fork: matcher for account-scoped rules ({@link AccountKeywordRule}), carried by a
 * {@link PostFilterRuleStore.Snapshot} so the upstream traversal can apply it.
 *
 * <p>Kept in its own class so the upstream files only hold a field and one call each
 * (marked {@code Weavivlos fork}); rebasing on upstream then rarely conflicts.</p>
 *
 * <ul>
 *   <li>Keyword rule: hidden when the author AND a keyword match ({@code ACCOUNT_KEYWORD}).</li>
 *   <li>Rule without keywords: every post, repost and quote of the author is hidden
 *       ({@code ACCOUNT_ALL}). On timelines (home, lists, search...) its replies are hidden too
 *       ({@link #hidingRepliesToOthers()}); on the screens behind a switch (post detail,
 *       notifications, profile) its replies to other accounts stay ({@link AccountKeywordReplies}).
 *       Only the author counts: someone else's reply to the account is not hidden by the rule
 *       (2026/12/19 本人).</li>
 * </ul>
 * The author of a repost is the account that reposted (X's ContextualPost canonical post).
 */
public final class AccountRuleMatcher {
    /** Lazily answers whether the post being matched is a reply to another account. */
    public interface ReplyProbe {
        boolean isReplyToOtherAccount();
    }

    private final Map<String, PhraseMatcher> keywordMatchers;
    private final Set<String> allPostAccounts;
    /** false for timelines: every-post rules hide the account's replies to others as well. */
    private final boolean keepRepliesToOthers;
    private volatile AccountRuleMatcher hidingReplies;

    private AccountRuleMatcher(
            Map<String, PhraseMatcher> keywordMatchers,
            Set<String> allPostAccounts,
            boolean keepRepliesToOthers
    ) {
        this.keywordMatchers = keywordMatchers;
        this.allPostAccounts = allPostAccounts;
        this.keepRepliesToOthers = keepRepliesToOthers;
    }

    /**
     * The same rules for timelines: an every-post rule also hides the account's replies to other
     * accounts (the reply probe is never asked). Cached so the snapshot built from it keeps one
     * identity for the traversal memo.
     */
    public AccountRuleMatcher hidingRepliesToOthers() {
        if (!keepRepliesToOthers) return this;
        AccountRuleMatcher variant = hidingReplies;
        if (variant == null) {
            variant = new AccountRuleMatcher(keywordMatchers, allPostAccounts, false);
            hidingReplies = variant;
        }
        return variant;
    }

    public boolean keepsRepliesToOthers() {
        return keepRepliesToOthers;
    }

    /**
     * @param keywordsByAccount normalized account -> normalized keywords
     * @param allPostAccounts   normalized accounts whose every post is hidden
     * @return null when there is no usable rule
     */
    @Nullable
    public static AccountRuleMatcher of(
            @Nullable Map<String, List<String>> keywordsByAccount,
            @Nullable Set<String> allPostAccounts
    ) {
        Map<String, PhraseMatcher> matchers = new HashMap<>();
        if (keywordsByAccount != null) {
            for (Map.Entry<String, List<String>> entry : keywordsByAccount.entrySet()) {
                if (entry.getKey() == null || entry.getKey().isEmpty()) continue;
                List<String> keywords = new ArrayList<>();
                for (String keyword : entry.getValue()) {
                    if (keyword != null && !keyword.isEmpty()) keywords.add(keyword);
                }
                if (!keywords.isEmpty()) matchers.put(entry.getKey(), PhraseMatcher.of(keywords));
            }
        }
        Set<String> allAccounts = new LinkedHashSet<>();
        if (allPostAccounts != null) {
            for (String account : allPostAccounts) {
                if (account != null && !account.isEmpty()) allAccounts.add(account);
            }
        }
        if (matchers.isEmpty() && allAccounts.isEmpty()) return null;
        return new AccountRuleMatcher(
                Collections.unmodifiableMap(matchers),
                Collections.unmodifiableSet(allAccounts),
                true
        );
    }

    /**
     * @param replyProbe null when the caller cannot tell; the post then counts as not a reply
     * @return "ACCOUNT_ALL", "ACCOUNT_KEYWORD" or null
     */
    @Nullable
    public String findMatchReason(
            @Nullable String postText,
            @Nullable String authorScreenName,
            @Nullable ReplyProbe replyProbe
    ) {
        if (authorScreenName == null || authorScreenName.isEmpty()) return null;
        String account = AccountKeywordRule.normalizeAccount(authorScreenName);
        if (allPostAccounts.contains(account)
                && (!keepRepliesToOthers || replyProbe == null || !replyProbe.isReplyToOtherAccount())) {
            return "ACCOUNT_ALL";
        }
        PhraseMatcher keywords = keywordMatchers.get(account);
        if (keywords != null && postText != null && !postText.isEmpty()
                && keywords.matches(PostFilterRule.normalize(postText))) {
            return "ACCOUNT_KEYWORD";
        }
        return null;
    }
}
