package app.morphe.extension.newx.postfilter;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import app.morphe.extension.newx.settings.NewXLogger;
import app.morphe.extension.newx.utils.ToStringParser;
import app.morphe.extension.shared.Utils;

/**
 * Weavivlos fork: "Hide @name from timelines" in a post's ⋮ menu, placed right above "Mute @name".
 *
 * <p>Tapping it adds an account rule without words (every post and repost of the account is
 * hidden from timelines, replies included; see {@link AccountRuleMatcher}), or removes that rule
 * when it already exists.
 * The menu is built by upstream's post-option hooks ({@code newXPostOption}); this class only
 * decides where the item goes, its label and what it does.</p>
 *
 * <ul>
 *   <li>Carrier: {@link #CARRIER}, an existing PostActionType value that never shows in post
 *       menus (upstream already uses None, ServerFeedbackAction, AppealWarning, ProtectedRetweetEdu).</li>
 *   <li>Position: before {@code Mute} / {@code Unmute}; posts without them (your own posts) get no item.</li>
 *   <li>Author: the postAuthor parameter of the PostOptionsState constructor whose
 *       showOptionsDialog parameter is true, read at the constructor's entry (labels get no post).</li>
 * </ul>
 */
public final class AccountTimelineHideOption {
    /** PostActionType carrier; FORK.md's probe checks that it still exists. */
    public static final String CARRIER = "ReactWithVideo";
    private static final String[] ANCHORS = {"Mute", "Unmute"};

    /** Screen name of the post whose ⋮ menu is open (null when unknown). */
    private static volatile String openMenuAuthor;

    private AccountTimelineHideOption() {
    }

    /**
     * Hook: entry of the PostOptionsState constructor, with its showOptionsDialog and postAuthor
     * parameters (not `this`: at the constructor's end R8 reuses that register, and on 12.41.0 the
     * hook got the author object there, so no author was ever recorded).
     *
     * <p>The timeline builds a state for every visible post; only the one whose menu is open
     * (showOptionsDialog = true) names the menu's account. An author without a readable screen
     * name never clears one already recorded.</p>
     */
    public static void onPostOptionsState(boolean open, Object author) {
        if (!open) return;
        try {
            String screenName = screenNameOf(author);
            if (notableLeft-- > 0) diagnose("open menu author=" + screenName);
            if (NewXLogger.isLoggingEnabled()) {
                NewXLogger.printInfo(() -> "Account timeline hide: open menu of " + screenName);
            }
            if (screenName != null) openMenuAuthor = screenName;
        } catch (RuntimeException exception) {
            NewXLogger.printException(() -> "Account timeline hide: reading the menu author failed", exception);
        }
    }

    /** The author's screenName, from its toString (MinimalUser(id=…, screenName=…, …)). */
    static String screenNameOf(Object author) {
        if (author == null) return null;
        String screenName = ToStringParser.fieldValue(String.valueOf(author), "screenName");
        return screenName == null || screenName.isEmpty() ? null : screenName;
    }

    // TEMPORARY (2026/12/9): confirms on a phone that the flagged state arrives; logcat tag PikoFork
    // regardless of Piko's logging setting, a few lines per process. Remove once confirmed.
    private static int notableLeft = 10;
    private static int labelsLeft = 5;

    private static void diagnose(String message) {
        try {
            android.util.Log.i("PikoFork", message);
        } catch (RuntimeException | LinkageError ignored) {
            // Plain JVM unit tests have no android.util.Log implementation.
        }
    }

    /** Tests only: forget what earlier states recorded. */
    static void resetForTest() {
        openMenuAuthor = null;
    }

    public static List<?> addOption(List<?> groups) {
        if (groups == null || groups.isEmpty()) return groups;
        try {
            for (int g = 0; g < groups.size(); g++) {
                Object group = groups.get(g);
                for (Field field : actionListFields(group)) {
                    List<?> actions = (List<?>) field.get(group);
                    int anchor = anchorIndex(actions);
                    Object carrier = carrierFor((Enum<?>) actions.get(anchor));
                    if (carrier == null || actions.contains(carrier)) return groups;
                    List<Object> combined = new ArrayList<>(actions);
                    combined.add(anchor, carrier);
                    Object replaced = newGroup(group, combined);
                    if (replaced == null) {
                        // No (List) constructor: swap the list inside this state's own group.
                        field.set(group, Collections.unmodifiableList(combined));
                        return groups;
                    }
                    List<Object> copy = new ArrayList<>(groups);
                    copy.set(g, replaced);
                    return copy;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException exception) {
            NewXLogger.printException(() -> "Account timeline hide: adding the menu item failed", exception);
        }
        return groups;
    }

    public static String labelFor(Object action, Object originalLabel) {
        if (!isCarrier(action)) return originalLabel instanceof String ? (String) originalLabel : null;
        if (labelsLeft-- > 0) diagnose("label author=" + openMenuAuthor);
        return label(openMenuAuthor, hasEveryPostRule(openMenuAuthor));
    }

    public static boolean usesIcon(Object action) {
        return isCarrier(action);
    }

    public static boolean handleOptionAction(Object presenter, Object action) {
        if (!isCarrier(action)) return false;
        String account = openMenuAuthor;
        if (NewXLogger.isLoggingEnabled()) {
            NewXLogger.printInfo(() -> "Account timeline hide: tapped, author=" + account
                    + " presenter=" + (presenter == null ? null : presenter.getClass().getName()));
        }
        try {
            if (account == null) {
                Utils.showToastShort(japanese() ? "アカウントが分かりませんでした" : "Could not identify the account");
                return true;
            }
            AccountKeywordRuleStore store = AccountKeywordRuleStore.shared();
            List<String> removed = new ArrayList<>();
            for (AccountKeywordRule rule : store.getRules()) {
                if (rule.hidesAllPosts() && sameAccount(rule, account)) removed.add(rule.getId());
            }
            if (!removed.isEmpty()) {
                for (String id : removed) store.remove(id);
                Utils.showToastShort(japanese()
                        ? "@" + account + " さんのTL非表示を解除しました"
                        : "@" + account + " is shown in timelines again");
            } else {
                store.add(account, "");
                // The rule must work right away, even if the screen's master switch was off.
                if (!store.isEnabled()) store.setEnabled(true);
                Utils.showToastShort(japanese()
                        ? "@" + account + " さんをTL非表示にしました(更新すると消えます)"
                        : "@" + account + " is hidden from timelines (refresh to apply)");
            }
        } catch (RuntimeException exception) {
            NewXLogger.printException(() -> "Account timeline hide: updating the rule failed", exception);
            Utils.showToastShort(japanese() ? "ルールを保存できませんでした" : "Could not save the rule");
        }
        return true;
    }

    // ---- pure helpers (unit-tested) ----

    static String openMenuAuthor() {
        return openMenuAuthor;
    }

    static String label(String account, boolean alreadyHidden) {
        String who = account == null ? null : "@" + account;
        if (japanese()) {
            if (who == null) return alreadyHidden ? "このアカウントのTL非表示を解除" : "このアカウントをTL非表示";
            return alreadyHidden ? who + "さんのTL非表示を解除" : who + "さんをTL非表示";
        }
        if (who == null) who = "this account";
        return alreadyHidden ? "Show " + who + " in timelines" : "Hide " + who + " from timelines";
    }

    static int anchorIndex(List<?> actions) {
        for (int i = 0; i < actions.size(); i++) {
            Object action = actions.get(i);
            if (!(action instanceof Enum<?> e)) continue;
            for (String anchor : ANCHORS) if (anchor.equals(e.name())) return i;
        }
        return -1;
    }

    static boolean hasEveryPostRule(String account) {
        if (account == null) return false;
        for (AccountKeywordRule rule : AccountKeywordRuleStore.shared().getRules()) {
            if (rule.isEnabled() && rule.hidesAllPosts() && sameAccount(rule, account)) return true;
        }
        return false;
    }

    private static boolean sameAccount(AccountKeywordRule rule, String account) {
        return rule.getNormalizedAccount().equals(AccountKeywordRule.normalizeAccount(account));
    }

    private static boolean isCarrier(Object action) {
        return action instanceof Enum<?> e && CARRIER.equals(e.name());
    }

    private static boolean japanese() {
        return "ja".equals(Locale.getDefault().getLanguage());
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Object carrierFor(Enum<?> exemplar) {
        try {
            return Enum.valueOf((Class) exemplar.getDeclaringClass(), CARRIER);
        } catch (IllegalArgumentException missing) {
            return null;
        }
    }

    // Same reflection shape as upstream NewXPostOptions (a group is a class holding the action list).
    private static List<Field> actionListFields(Object group) throws ReflectiveOperationException {
        if (group == null) return Collections.emptyList();
        List<Field> fields = new ArrayList<>();
        for (Class<?> type = group.getClass(); type != null; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (!List.class.isAssignableFrom(field.getType())) continue;
                field.setAccessible(true);
                Object value = field.get(group);
                if (value instanceof List<?> list && anchorIndex(list) >= 0) fields.add(field);
            }
        }
        return fields;
    }

    private static Object newGroup(Object exemplar, List<?> actions) throws ReflectiveOperationException {
        for (Constructor<?> constructor : exemplar.getClass().getDeclaredConstructors()) {
            if (constructor.getParameterCount() != 1) continue;
            if (!List.class.isAssignableFrom(constructor.getParameterTypes()[0])) continue;
            constructor.setAccessible(true);
            return constructor.newInstance(actions);
        }
        return null;
    }
}
