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
import java.util.function.BooleanSupplier;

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

    /**
     * Back door for rules without the settings screen (see {@link AccountKeywordRuleExchange}):
     * a PC pushes an import file with adb and pulls the export, so no screen lock is needed.
     */
    interface Exchange {
        /** Pending import JSON or null. Called on every rules read, so it must be cheap. */
        @Nullable String poll();
        void finished(ImportResult result);
        /** The current rules as {@link #serialize}d, after loading and after every change. */
        void export(String serialized);

        Exchange NONE = new Exchange() {
            @Override public String poll() { return null; }
            @Override public void finished(ImportResult result) { }
            @Override public void export(String serialized) { }
        };
    }

    /** Outcome of {@link #importJson}; {@code error} is set when nothing was applied. */
    public static final class ImportResult {
        public final boolean ok;
        public final String mode;
        public final int added;
        public final int duplicate;
        public final int removed;
        public final int invalid;
        public final int total;
        @Nullable public final String error;

        ImportResult(boolean ok, String mode, int added, int duplicate, int removed, int invalid,
                     int total, @Nullable String error) {
            this.ok = ok;
            this.mode = mode;
            this.added = added;
            this.duplicate = duplicate;
            this.removed = removed;
            this.invalid = invalid;
            this.total = total;
            this.error = error;
        }

        static ImportResult failed(String mode, String error) {
            return new ImportResult(false, mode, 0, 0, 0, 0, -1, error);
        }
    }

    private final Object lock = new Object();
    private final Persistence persistence;
    private final Exchange exchange;
    private volatile List<AccountKeywordRule> cachedRules;
    private volatile PostFilterRuleStore.Snapshot cachedSnapshot;
    // Timeline variant of cachedSnapshot and the snapshot it was built from (rebuilt when rules change).
    private volatile PostFilterRuleStore.Snapshot cachedTimelineSnapshot;
    private volatile PostFilterRuleStore.Snapshot timelineSnapshotSource;
    private volatile boolean loaded;

    AccountKeywordRuleStore(Persistence persistence) {
        this(persistence, Exchange.NONE);
    }

    AccountKeywordRuleStore(Persistence persistence, Exchange exchange) {
        this.persistence = persistence;
        this.exchange = exchange;
    }

    public static AccountKeywordRuleStore shared() {
        return Holder.INSTANCE;
    }

    public List<AccountKeywordRule> getRules() {
        ensureLoaded();
        checkInbox();
        return cachedRules;
    }

    /** Matcher input for {@link PostFilterMatcher}; identity changes only when rules change. */
    public PostFilterRuleStore.Snapshot snapshot() {
        ensureLoaded();
        checkInbox();
        return cachedSnapshot;
    }

    /**
     * Matcher input for one surface. Timelines hide every-post accounts' replies to others too;
     * post detail, notifications and profile keep them (2026/12/19 本人: TL では返信も隠す、
     * 詳細・通知はスイッチ既定オフで表示、オンにした画面は他人への返信を残す).
     */
    public PostFilterRuleStore.Snapshot snapshotFor(Surface surface) {
        PostFilterRuleStore.Snapshot snapshot = snapshot();
        if (surface != Surface.TIMELINE || snapshot == null || !snapshot.hasAccountKeywordRules()) {
            return snapshot;
        }
        PostFilterRuleStore.Snapshot timeline = cachedTimelineSnapshot;
        if (timeline == null || timelineSnapshotSource != snapshot) {
            timeline = PostFilterRuleStore.Snapshot.forAccountRules(
                    snapshot.accountRules().hidingRepliesToOthers());
            cachedTimelineSnapshot = timeline;
            timelineSnapshotSource = snapshot;
        }
        return timeline;
    }

    /** Applies a pushed import file if there is one (timeline loads, settings screen, ⋮ menu). */
    private void checkInbox() {
        String json;
        try {
            json = exchange.poll();
        } catch (RuntimeException exception) {
            NewXLogger.printException(() -> "Account keyword inbox poll failed", exception);
            return;
        }
        if (json == null) return;
        ImportResult result;
        try {
            result = importJson(json);
        } catch (RuntimeException exception) {
            result = ImportResult.failed("", String.valueOf(exception.getMessage()));
        }
        try {
            exchange.finished(result);
        } catch (RuntimeException exception) {
            NewXLogger.printException(() -> "Account keyword inbox finish failed", exception);
        }
    }

    /**
     * Imports {@code {"version":1,"mode":"merge"|"replace","rules":[...],"remove":["<id>"]}}
     * (the {@link #serialize} shape plus mode/remove; the same meaning as the PC extension
     * XPseudoMute's XPM_IMPORT). merge (default): rules with the same account and the same words
     * as an existing one are skipped, unreadable rules are skipped and counted, ids in
     * {@code remove} are removed first. replace: every rule must be readable or nothing changes
     * (a half-read file must not wipe the list). A broken file changes nothing.
     */
    ImportResult importJson(String json) {
        ensureLoaded();
        String mode = "merge";
        JSONObject root;
        try {
            root = new JSONObject(json);
            mode = root.optString("mode", "merge");
            if (!mode.equals("merge") && !mode.equals("replace")) {
                return ImportResult.failed(mode, "unknown mode: " + mode);
            }
            if (root.has("version") && root.getInt("version") != SCHEMA_VERSION) {
                return ImportResult.failed(mode, "unsupported version: " + root.get("version"));
            }
            JSONArray rawRules = root.optJSONArray("rules");
            if (rawRules == null) return ImportResult.failed(mode, "no rules array");
            List<AccountKeywordRule> incoming = new ArrayList<>();
            int invalid = 0;
            for (int index = 0; index < rawRules.length(); index++) {
                AccountKeywordRule rule = readImportedRule(rawRules.opt(index));
                if (rule == null) invalid++;
                else incoming.add(rule);
            }
            Set<String> removeIds = new LinkedHashSet<>();
            JSONArray rawRemove = root.optJSONArray("remove");
            if (rawRemove != null) {
                for (int index = 0; index < rawRemove.length(); index++) {
                    String id = rawRemove.optString(index, "");
                    if (!id.isEmpty()) removeIds.add(id);
                }
            }
            synchronized (lock) {
                if (mode.equals("replace")) {
                    if (invalid > 0) {
                        return ImportResult.failed(mode, invalid + " unreadable rule(s); replace needs all");
                    }
                    List<AccountKeywordRule> updated = new ArrayList<>();
                    Set<String> ids = new LinkedHashSet<>();
                    for (AccountKeywordRule rule : incoming) {
                        AccountKeywordRule kept = ids.contains(rule.getId()) ? withNewId(rule) : rule;
                        ids.add(kept.getId());
                        updated.add(kept);
                    }
                    int removed = cachedRules.size();
                    publish(updated);
                    return new ImportResult(true, mode, updated.size(), 0, removed, 0, updated.size(), null);
                }
                List<AccountKeywordRule> updated = new ArrayList<>(cachedRules);
                int before = updated.size();
                updated.removeIf(rule -> removeIds.contains(rule.getId()));
                int removed = before - updated.size();
                Set<String> keys = new LinkedHashSet<>();
                Set<String> ids = new LinkedHashSet<>();
                for (AccountKeywordRule rule : updated) {
                    keys.add(ruleKey(rule));
                    ids.add(rule.getId());
                }
                int added = 0;
                int duplicate = 0;
                for (AccountKeywordRule rule : incoming) {
                    if (!keys.add(ruleKey(rule))) {
                        duplicate++;
                        continue;
                    }
                    AccountKeywordRule kept = ids.contains(rule.getId()) ? withNewId(rule) : rule;
                    ids.add(kept.getId());
                    updated.add(kept);
                    added++;
                }
                if (added > 0 || removed > 0) publish(updated);
                return new ImportResult(true, mode, added, duplicate, removed, invalid, updated.size(), null);
            }
        } catch (JSONException exception) {
            return ImportResult.failed(mode, "broken JSON: " + exception.getMessage());
        }
    }

    /**
     * Makes the rules equal to the sync hub's list. {@code stillCurrent} is asked under the store's
     * lock: false (the owner changed a rule while the request was running) changes nothing and
     * returns null, so an unsent change is never overwritten. Existing rules keep their id and
     * place (an open settings screen refers to rules by id); an equal list publishes nothing.
     */
    @Nullable
    ImportResult applyRemote(String json, BooleanSupplier stillCurrent) {
        ensureLoaded();
        String mode = "replace";
        Map<String, AccountKeywordRule> incoming = new LinkedHashMap<>();
        try {
            JSONArray rawRules = new JSONObject(json).optJSONArray("rules");
            if (rawRules == null) return ImportResult.failed(mode, "no rules array");
            for (int index = 0; index < rawRules.length(); index++) {
                AccountKeywordRule rule = readImportedRule(rawRules.opt(index));
                if (rule == null) return ImportResult.failed(mode, "unreadable rule; replace needs all");
                incoming.put(ruleKey(rule), rule);
            }
        } catch (JSONException exception) {
            return ImportResult.failed(mode, "broken JSON: " + exception.getMessage());
        }
        synchronized (lock) {
            if (!stillCurrent.getAsBoolean()) return null;
            List<AccountKeywordRule> updated = new ArrayList<>();
            Set<String> ids = new LinkedHashSet<>();
            boolean changed = false;
            int removed = 0;
            for (AccountKeywordRule rule : cachedRules) {
                AccountKeywordRule remote = incoming.remove(ruleKey(rule));
                if (remote == null) { // deleted elsewhere, or a second copy of the same rule
                    removed++;
                    changed = true;
                    continue;
                }
                if (remote.isEnabled() != rule.isEnabled()) changed = true;
                AccountKeywordRule kept = rule.withEnabled(remote.isEnabled());
                ids.add(kept.getId());
                updated.add(kept);
            }
            int added = incoming.size();
            for (AccountKeywordRule rule : incoming.values()) {
                AccountKeywordRule kept = ids.contains(rule.getId()) ? withNewId(rule) : rule;
                ids.add(kept.getId());
                updated.add(kept);
            }
            if (changed || added > 0) publish(updated);
            return new ImportResult(true, mode, added, 0, removed, 0, updated.size(), null);
        }
    }

    /** One imported rule, or null when unreadable. keywords may be an array or one string. */
    @Nullable
    private static AccountKeywordRule readImportedRule(@Nullable Object raw) {
        if (!(raw instanceof JSONObject value)) return null;
        Object rawAccount = value.opt("account");
        if (!(rawAccount instanceof String account)) return null;
        List<String> keywords = new ArrayList<>();
        Object rawKeywords = value.opt("keywords");
        if (rawKeywords instanceof JSONArray array) {
            for (int index = 0; index < array.length(); index++) {
                Object keyword = array.opt(index);
                if (keyword instanceof String text) keywords.add(text);
            }
        } else if (rawKeywords instanceof String text) {
            keywords.addAll(AccountKeywordRule.splitKeywords(text));
        }
        String id = value.optString("id", "");
        AccountKeywordRule rule = new AccountKeywordRule(
                id.isEmpty() ? UUID.randomUUID().toString() : id,
                account,
                keywords,
                value.optBoolean("enabled", true)
        );
        try {
            validate(rule);
        } catch (ValidationException exception) {
            return null;
        }
        return rule;
    }

    private static AccountKeywordRule withNewId(AccountKeywordRule rule) {
        return new AccountKeywordRule(UUID.randomUUID().toString(), rule.getAccount(),
                rule.getKeywords(), rule.isEnabled());
    }

    /** Same rule = same account and the same set of words (XPseudoMute's ruleKey). */
    static String ruleKey(AccountKeywordRule rule) {
        List<String> words = new ArrayList<>(rule.getNormalizedKeywords());
        Collections.sort(words);
        return rule.getNormalizedAccount() + '\u0000' + String.join("\u0001", words);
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
            exportQuietly(serialize(rules));
        }
    }

    private void exportQuietly(String serialized) {
        try {
            exchange.export(serialized);
        } catch (RuntimeException exception) {
            NewXLogger.printException(() -> "Account keyword export failed", exception);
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
        String serialized = serialize(frozen);
        persistence.writeRules(serialized);
        cachedRules = frozen;
        cachedSnapshot = buildSnapshot(frozen);
        exportQuietly(serialized);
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
                new AccountKeywordRuleStore(new SharedPreferencesPersistence(),
                        new AccountKeywordRuleExchange());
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
