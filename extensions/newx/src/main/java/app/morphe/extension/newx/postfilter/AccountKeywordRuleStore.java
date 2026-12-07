package app.morphe.extension.newx.postfilter;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import app.morphe.extension.newx.settings.NewXLogger;
import app.morphe.extension.shared.settings.BooleanSetting;
import app.morphe.extension.shared.settings.StringSetting;

/**
 * Persists account-scoped keyword rules (see {@link AccountKeywordRule}) in Piko's settings,
 * so they survive restarts and are part of Piko's settings backup.
 */
public final class AccountKeywordRuleStore {
    static final String ENABLED_KEY = "newx.content.account_keyword_filtering.enabled";
    static final String RULES_KEY = "newx.content.account_keyword_filtering.rules";
    // Surfaces other than ordinary timelines are opt-in: by default only home, lists,
    // search and similar timelines are filtered.
    static final String NOTIFICATIONS_KEY = "newx.content.account_keyword_filtering.notifications";
    static final String PROFILE_KEY = "newx.content.account_keyword_filtering.profile";
    static final String POST_DETAIL_KEY = "newx.content.account_keyword_filtering.post_detail";
    private static final int SCHEMA_VERSION = 1;

    public enum Surface {
        TIMELINE,
        NOTIFICATIONS,
        PROFILE,
        POST_DETAIL,
    }

    public enum ValidationError {
        BLANK_ACCOUNT,
        INVALID_ACCOUNT,
    }

    public static final class ValidationException extends IllegalArgumentException {
        private final ValidationError error;

        ValidationException(ValidationError error) {
            super(error.name());
            this.error = error;
        }

        public ValidationError getError() {
            return error;
        }
    }

    interface Persistence {
        @Nullable String readRules();
        void writeRules(String value);
        boolean readBoolean(String key, boolean defaultValue);
        void writeBoolean(String key, boolean value);
    }

    private final Object lock = new Object();
    private final Persistence persistence;
    private volatile List<AccountKeywordRule> cachedRules;
    private volatile PostFilterRuleStore.Snapshot cachedSnapshot;
    private volatile boolean loaded;

    AccountKeywordRuleStore(Persistence persistence) {
        this.persistence = persistence;
    }

    public static AccountKeywordRuleStore shared() {
        return Holder.INSTANCE;
    }

    public List<AccountKeywordRule> getRules() {
        ensureLoaded();
        return cachedRules;
    }

    /** Matcher input for {@link PostFilterMatcher}; identity changes only when rules change. */
    public PostFilterRuleStore.Snapshot snapshot() {
        ensureLoaded();
        return cachedSnapshot;
    }

    public boolean isEnabled() {
        return persistence.readBoolean(ENABLED_KEY, true);
    }

    public void setEnabled(boolean enabled) {
        persistence.writeBoolean(ENABLED_KEY, enabled);
    }

    public boolean isSurfaceEnabled(Surface surface) {
        return switch (surface) {
            case TIMELINE -> true;
            case NOTIFICATIONS -> persistence.readBoolean(NOTIFICATIONS_KEY, false);
            case PROFILE -> persistence.readBoolean(PROFILE_KEY, false);
            case POST_DETAIL -> persistence.readBoolean(POST_DETAIL_KEY, false);
        };
    }

    public void setSurfaceEnabled(Surface surface, boolean enabled) {
        switch (surface) {
            case TIMELINE -> {
                // Ordinary timelines are always filtered while the feature is on.
            }
            case NOTIFICATIONS -> persistence.writeBoolean(NOTIFICATIONS_KEY, enabled);
            case PROFILE -> persistence.writeBoolean(PROFILE_KEY, enabled);
            case POST_DETAIL -> persistence.writeBoolean(POST_DETAIL_KEY, enabled);
        }
    }

    public AccountKeywordRule add(String account, String keywords) {
        return save(null, account, keywords);
    }

    public AccountKeywordRule update(String id, String account, String keywords) {
        return save(id, account, keywords);
    }

    public void remove(String id) {
        ensureLoaded();
        synchronized (lock) {
            List<AccountKeywordRule> updated = new ArrayList<>(cachedRules);
            if (!updated.removeIf(rule -> rule.getId().equals(id))) return;
            publish(updated);
        }
    }

    public void setRuleEnabled(String id, boolean enabled) {
        ensureLoaded();
        synchronized (lock) {
            List<AccountKeywordRule> updated = new ArrayList<>(cachedRules);
            for (int index = 0; index < updated.size(); index++) {
                AccountKeywordRule rule = updated.get(index);
                if (!rule.getId().equals(id)) continue;
                if (rule.isEnabled() == enabled) return;
                updated.set(index, rule.withEnabled(enabled));
                publish(updated);
                return;
            }
        }
    }

    private AccountKeywordRule save(@Nullable String id, String account, String keywords) {
        ensureLoaded();
        AccountKeywordRule candidate = new AccountKeywordRule(
                id == null ? UUID.randomUUID().toString() : id,
                account == null ? "" : account,
                AccountKeywordRule.splitKeywords(keywords),
                true
        );
        validate(candidate);
        synchronized (lock) {
            List<AccountKeywordRule> updated = new ArrayList<>(cachedRules);
            int existingIndex = id == null ? -1 : indexOf(updated, id);
            if (id != null && existingIndex < 0) {
                throw new IllegalArgumentException("Unknown account keyword rule: " + id);
            }
            AccountKeywordRule saved = existingIndex < 0
                    ? candidate
                    : candidate.withEnabled(updated.get(existingIndex).isEnabled());
            if (existingIndex < 0) {
                updated.add(saved);
            } else {
                updated.set(existingIndex, saved);
            }
            publish(updated);
            return saved;
        }
    }

    static void validate(AccountKeywordRule rule) {
        String account = rule.getNormalizedAccount();
        if (account.isEmpty()) throw new ValidationException(ValidationError.BLANK_ACCOUNT);
        // X screen names: letters, digits and underscore only.
        if (!account.matches("[a-z0-9_]{1,50}")) {
            throw new ValidationException(ValidationError.INVALID_ACCOUNT);
        }
        // No keywords is valid: the rule hides every post of the account (see AccountKeywordRule).
    }

    private void ensureLoaded() {
        if (loaded) return;
        synchronized (lock) {
            if (loaded) return;
            List<AccountKeywordRule> rules = loadRules();
            cachedRules = rules;
            cachedSnapshot = buildSnapshot(rules);
            loaded = true;
        }
    }

    private List<AccountKeywordRule> loadRules() {
        String serialized = persistence.readRules();
        if (serialized == null || serialized.isEmpty()) return Collections.emptyList();
        try {
            return deserialize(serialized);
        } catch (JSONException | IllegalArgumentException exception) {
            NewXLogger.printException(() -> "Failed to read NewX account keyword rules", exception);
            return Collections.emptyList();
        }
    }

    private void publish(List<AccountKeywordRule> rules) {
        List<AccountKeywordRule> frozen = Collections.unmodifiableList(new ArrayList<>(rules));
        persistence.writeRules(serialize(frozen));
        cachedRules = frozen;
        cachedSnapshot = buildSnapshot(frozen);
    }

    /**
     * Merges rules per account so two rules for the same account both apply; a rule without
     * keywords puts the account in the every-post set.
     */
    static PostFilterRuleStore.Snapshot buildSnapshot(List<AccountKeywordRule> rules) {
        Map<String, List<String>> byAccount = new LinkedHashMap<>();
        Set<String> allPostAccounts = new LinkedHashSet<>();
        for (AccountKeywordRule rule : rules) {
            if (!rule.isEnabled()) continue;
            if (rule.getNormalizedAccount().isEmpty()) continue;
            if (rule.hidesAllPosts()) {
                allPostAccounts.add(rule.getNormalizedAccount());
                continue;
            }
            byAccount.computeIfAbsent(rule.getNormalizedAccount(), ignored -> new ArrayList<>())
                    .addAll(rule.getNormalizedKeywords());
        }
        return PostFilterRuleStore.Snapshot.forAccountRules(AccountRuleMatcher.of(byAccount, allPostAccounts));
    }

    static String serialize(List<AccountKeywordRule> rules) {
        try {
            JSONObject root = new JSONObject();
            root.put("version", SCHEMA_VERSION);
            JSONArray serializedRules = new JSONArray();
            for (AccountKeywordRule rule : rules) {
                JSONObject value = new JSONObject();
                value.put("id", rule.getId());
                value.put("account", rule.getAccount());
                JSONArray keywords = new JSONArray();
                for (String keyword : rule.getKeywords()) keywords.put(keyword);
                value.put("keywords", keywords);
                value.put("enabled", rule.isEnabled());
                serializedRules.put(value);
            }
            root.put("rules", serializedRules);
            return root.toString();
        } catch (JSONException exception) {
            throw new IllegalStateException("Could not serialize account keyword rules", exception);
        }
    }

    static List<AccountKeywordRule> deserialize(String serialized) throws JSONException {
        JSONObject root = new JSONObject(serialized);
        int version = root.getInt("version");
        if (version != SCHEMA_VERSION) {
            throw new IllegalArgumentException("Unsupported account keyword schema version: " + version);
        }
        JSONArray serializedRules = root.getJSONArray("rules");
        List<AccountKeywordRule> rules = new ArrayList<>();
        for (int index = 0; index < serializedRules.length(); index++) {
            JSONObject value = serializedRules.getJSONObject(index);
            JSONArray serializedKeywords = value.getJSONArray("keywords");
            List<String> keywords = new ArrayList<>();
            for (int k = 0; k < serializedKeywords.length(); k++) keywords.add(serializedKeywords.getString(k));
            AccountKeywordRule rule = new AccountKeywordRule(
                    value.getString("id"),
                    value.getString("account"),
                    keywords,
                    value.getBoolean("enabled")
            );
            if (rule.getId().isEmpty()) throw new IllegalArgumentException("Invalid account keyword rule");
            validate(rule);
            rules.add(rule);
        }
        return Collections.unmodifiableList(rules);
    }

    private static int indexOf(List<AccountKeywordRule> rules, String id) {
        for (int index = 0; index < rules.size(); index++) {
            if (rules.get(index).getId().equals(id)) return index;
        }
        return -1;
    }

    private static final class Holder {
        private static final AccountKeywordRuleStore INSTANCE =
                new AccountKeywordRuleStore(new SharedPreferencesPersistence());
    }

    private static final class SharedPreferencesPersistence implements Persistence {
        // Settings are created eagerly so Piko's backup sees them once the store is loaded.
        private static final StringSetting RULES_SETTING = new StringSetting(RULES_KEY, "");
        private static final BooleanSetting ENABLED_SETTING = new BooleanSetting(ENABLED_KEY, true);
        private static final BooleanSetting NOTIFICATIONS_SETTING =
                new BooleanSetting(NOTIFICATIONS_KEY, false);
        private static final BooleanSetting PROFILE_SETTING = new BooleanSetting(PROFILE_KEY, false);
        private static final BooleanSetting POST_DETAIL_SETTING =
                new BooleanSetting(POST_DETAIL_KEY, false);

        @Override
        public String readRules() {
            String value = RULES_SETTING.get();
            return value.isEmpty() ? null : value;
        }

        @Override
        public void writeRules(String value) {
            RULES_SETTING.save(value);
        }

        @Override
        public boolean readBoolean(String key, boolean defaultValue) {
            BooleanSetting setting = settingFor(key);
            return setting == null ? defaultValue : setting.get();
        }

        @Override
        public void writeBoolean(String key, boolean value) {
            BooleanSetting setting = settingFor(key);
            if (setting != null) setting.save(value);
        }

        @Nullable
        private static BooleanSetting settingFor(String key) {
            return switch (key) {
                case ENABLED_KEY -> ENABLED_SETTING;
                case NOTIFICATIONS_KEY -> NOTIFICATIONS_SETTING;
                case PROFILE_KEY -> PROFILE_SETTING;
                case POST_DETAIL_KEY -> POST_DETAIL_SETTING;
                default -> null;
            };
        }
    }
}
