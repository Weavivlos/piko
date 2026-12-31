package app.morphe.extension.newx.postfilter;

import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Iterator;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Weavivlos fork: display names of the accounts that have rules, for the rule list only
 * ("name" over "@account"; owner's request 2027/1/1). Rules themselves never hold a name.
 *
 * <p>Known names come from the sync hub and are kept in Piko's settings. Names read from X here
 * (a hidden post's author, the open ⋮ menu's author) win over them and are sent at the next sync;
 * they live in memory only, because the next post of the account teaches them again.</p>
 */
final class AccountNames {
    interface Persistence {
        String read();
        void write(String value);
    }

    private static final int MAX_LENGTH = 100;
    // End of the name in X's toString: the next field. A name may hold commas and brackets.
    private static final Pattern NEXT_FIELD = Pattern.compile(", [a-zA-Z]+=|\\)");

    private final Persistence persistence;
    @Nullable private Map<String, String> known;
    private final Map<String, String> seen = new TreeMap<>();

    AccountNames(Persistence persistence) {
        this.persistence = persistence;
    }

    /** Display name of the account, "" when unknown. */
    synchronized String get(String account) {
        String key = AccountKeywordRule.normalizeAccount(account);
        String name = seen.get(key);
        if (name == null) name = known().get(key);
        return name == null ? "" : name;
    }

    /**
     * Reads the author's name out of a post or author object. The object's toString is long, so a
     * timeline asks only once per account and process ({@code again} = false).
     */
    synchronized void learn(@Nullable String account, @Nullable Object source, boolean again) {
        if (account == null || source == null) return;
        String key = AccountKeywordRule.normalizeAccount(account);
        if (key.isEmpty() || (!again && seen.containsKey(key))) return;
        String name = nameIn(String.valueOf(source), account);
        if (name != null) seen.put(key, name);
    }

    /** {@code {"account":"name"}} of the names the hub does not have yet, null when there are none. */
    @Nullable
    synchronized String unsent() {
        Map<String, String> fresh = new TreeMap<>(seen);
        fresh.entrySet().removeAll(known().entrySet());
        return fresh.isEmpty() ? null : new JSONObject(fresh).toString();
    }

    /** The hub's names. null (an older hub) keeps the ones we have. */
    synchronized void applyRemote(@Nullable JSONObject names) {
        if (names == null) return;
        Map<String, String> next = parse(names);
        if (next.equals(known())) return;
        known = next;
        persistence.write(new JSONObject(next).toString());
    }

    private Map<String, String> known() {
        if (known == null) {
            try {
                String stored = persistence.read();
                known = stored == null || stored.isEmpty() ? new TreeMap<>() : parse(new JSONObject(stored));
            } catch (JSONException exception) {
                known = new TreeMap<>();
            }
        }
        return known;
    }

    private static Map<String, String> parse(JSONObject names) {
        Map<String, String> result = new TreeMap<>();
        for (Iterator<String> keys = names.keys(); keys.hasNext(); ) {
            String key = keys.next();
            String name = names.optString(key, "").trim();
            if (!name.isEmpty()) result.put(AccountKeywordRule.normalizeAccount(key), name);
        }
        return result;
    }

    /** From "...MinimalUser(id=1, screenName=abc, name=Some, one (x), profileImageUrl=...". */
    @Nullable
    static String nameIn(String text, String account) {
        String prefix = "screenName=" + account + ", name=";
        int start = text.indexOf(prefix);
        if (start < 0) return null;
        start += prefix.length();
        int end = text.indexOf(", profileImageUrl=", start);
        if (end < 0) {
            Matcher next = NEXT_FIELD.matcher(text);
            end = next.find(start) ? next.start() : text.length();
        }
        String name = text.substring(start, end).replaceAll("\\p{Cntrl}+", " ").trim();
        if (name.isEmpty() || name.equals("null")) return null;
        return name.codePointCount(0, name.length()) <= MAX_LENGTH ? name
                : name.substring(0, name.offsetByCodePoints(0, MAX_LENGTH));
    }
}
