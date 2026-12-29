package app.morphe.extension.newx.postfilter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * One account-scoped rule: hide posts written by {@link #getAccount()} whose text contains any of
 * {@link #getKeywords()}; with no keywords, hide every post, repost and quote of the account, on
 * timelines its replies too (switch screens keep its replies to other accounts, see
 * {@link AccountRuleMatcher} and {@link AccountKeywordReplies}).
 *
 * <p>Unlike {@link PostFilterRule}, which matches a phrase against every post or every
 * username, a keyword rule only fires when both the author and the keyword match (AND).
 * Accounts are compared by screen name, ignoring a leading '@' and case.</p>
 */
public final class AccountKeywordRule {
    private final String id;
    private final String account;
    private final String normalizedAccount;
    private final List<String> keywords;
    private final List<String> normalizedKeywords;
    private final boolean enabled;
    private final String viewer;

    public AccountKeywordRule(String id, String account, List<String> keywords, boolean enabled) {
        this(id, account, keywords, enabled, "");
    }

    /**
     * @param viewer numeric user id of the signed-in account the rule is for; "" = every account.
     *               For the same target the signed-in account's rule wins over the shared one, so a
     *               disabled one shows an account that a shared rule hides.
     */
    public AccountKeywordRule(String id, String account, List<String> keywords, boolean enabled, String viewer) {
        this.id = Objects.requireNonNull(id);
        this.account = stripAt(Objects.requireNonNull(account).trim());
        this.normalizedAccount = normalizeAccount(account);
        List<String> cleaned = new ArrayList<>();
        List<String> normalized = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String keyword : Objects.requireNonNull(keywords)) {
            if (keyword == null) continue;
            String trimmed = keyword.trim();
            String norm = PostFilterRule.normalize(trimmed);
            if (norm.isEmpty() || !seen.add(norm)) continue;
            cleaned.add(trimmed);
            normalized.add(norm);
        }
        this.keywords = Collections.unmodifiableList(cleaned);
        this.normalizedKeywords = Collections.unmodifiableList(normalized);
        this.enabled = enabled;
        this.viewer = viewer == null ? "" : viewer.trim();
    }

    /** Signed-in account (numeric user id) this rule is for, "" = every account. */
    public String getViewer() {
        return viewer;
    }

    public String getId() {
        return id;
    }

    /** Screen name without the leading '@', as the user typed it. */
    public String getAccount() {
        return account;
    }

    public String getNormalizedAccount() {
        return normalizedAccount;
    }

    public List<String> getKeywords() {
        return keywords;
    }

    public List<String> getNormalizedKeywords() {
        return normalizedKeywords;
    }

    public boolean isEnabled() {
        return enabled;
    }

    /** A rule without keywords hides every post of the account (replies to others excepted). */
    public boolean hidesAllPosts() {
        return normalizedKeywords.isEmpty();
    }

    public AccountKeywordRule withEnabled(boolean newEnabled) {
        return new AccountKeywordRule(id, account, keywords, newEnabled, viewer);
    }

    /** "@Name" / " name " / "＠Name" all become "name". */
    public static String normalizeAccount(String value) {
        if (value == null) return "";
        return stripAt(PostFilterRule.normalize(value)).toLowerCase(Locale.ROOT);
    }

    /**
     * Splits the dialog's keyword field: one keyword per line; commas (ASCII and Japanese)
     * also separate, so "A, B" and "A、B" both give two keywords.
     */
    public static List<String> splitKeywords(String value) {
        List<String> result = new ArrayList<>();
        if (value == null) return result;
        for (String part : value.split("[\\r\\n,、，]+")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) result.add(trimmed);
        }
        return result;
    }

    private static String stripAt(String value) {
        String result = value.trim();
        while (result.startsWith("@") || result.startsWith("＠")) result = result.substring(1).trim();
        return result;
    }
}
