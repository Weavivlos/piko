package app.morphe.extension.newx.postfilter;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Collections;
import java.util.List;

import app.morphe.extension.shared.StringRef;
import app.morphe.extension.crimera.settings.SettingsUi;
import app.morphe.extension.newx.ui.Theme;

/** Rows of the account keyword screen: display name, "@account" and "keyword / keyword", plus an on/off switch. */
@SuppressWarnings("deprecation")
final class AccountKeywordRuleAdapter extends BaseAdapter {
    interface Listener {
        void edit(AccountKeywordRule rule);
        void setEnabled(AccountKeywordRule rule, boolean enabled);
    }

    private final Context context;
    private final Listener listener;
    private List<AccountKeywordRule> rules = Collections.emptyList();
    private boolean interactionsEnabled = true;

    AccountKeywordRuleAdapter(Context context, Listener listener) {
        this.context = context;
        this.listener = listener;
    }

    void submit(List<AccountKeywordRule> updatedRules) {
        rules = updatedRules;
        notifyDataSetChanged();
    }

    void setInteractionsEnabled(boolean enabled) {
        if (interactionsEnabled == enabled) return;
        interactionsEnabled = enabled;
        notifyDataSetChanged();
    }

    @Override
    public int getCount() {
        return rules.size();
    }

    @Override
    public AccountKeywordRule getItem(int position) {
        return rules.get(position);
    }

    @Override
    public long getItemId(int position) {
        return getItem(position).getId().hashCode();
    }

    @Override
    public View getView(int position, View reusableView, ViewGroup parent) {
        Row row;
        if (reusableView instanceof LinearLayout && reusableView.getTag() instanceof Row existing) {
            row = existing;
        } else {
            row = createRow();
            reusableView = row.root;
            reusableView.setTag(row);
        }

        AccountKeywordRule rule = getItem(position);
        String scope = rule.getViewer().isEmpty() ? "shared"
                : rule.getViewer().equals(CurrentAccount.id()) ? "this_account" : "other_account";
        String handle = "@" + rule.getAccount() + "  ("
                + StringRef.str("piko_newx_account_keyword_filtering_scope_" + scope) + ")";
        String words = rule.hidesAllPosts()
                ? StringRef.str("piko_newx_account_keyword_filtering_all_posts")
                : String.join(" / ", rule.getKeywords());
        String name = AccountKeywordRuleStore.shared().names().get(rule.getAccount());
        row.account.setText(name.isEmpty() ? handle : name);
        row.keywords.setText(name.isEmpty() ? words : handle + "\n" + words);
        row.enabled.setOnCheckedChangeListener(null);
        row.enabled.setChecked(rule.isEnabled(), false);
        row.enabled.setEnabled(interactionsEnabled);
        row.enabled.setOnCheckedChangeListener(checked -> {
            if (interactionsEnabled) listener.setEnabled(rule, checked);
        });
        reusableView.setEnabled(interactionsEnabled);
        reusableView.setOnClickListener(interactionsEnabled ? ignored -> listener.edit(rule) : null);
        return reusableView;
    }

    private Row createRow() {
        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.CENTER_VERTICAL);
        root.setMinimumHeight(Theme.dpToPx(context, 72f));
        root.setPadding(
                Theme.dpToPx(context, 20f),
                Theme.dpToPx(context, 10f),
                Theme.dpToPx(context, 16f),
                Theme.dpToPx(context, 10f)
        );
        SettingsUi.applyRippleBackground(root);

        LinearLayout labels = new LinearLayout(context);
        labels.setOrientation(LinearLayout.VERTICAL);
        TextView account = SettingsUi.titleText(context);
        TextView keywords = SettingsUi.summaryText(context);
        keywords.setPadding(0, Theme.dpToPx(context, 5f), 0, 0);
        labels.addView(account);
        labels.addView(keywords);
        LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(0, -2, 1f);
        labelParams.setMarginEnd(Theme.dpToPx(context, 12f));
        root.addView(labels, labelParams);

        SettingsUi.SwitchControl enabled = new SettingsUi.SwitchControl(context);
        enabled.setInteractive(true);
        enabled.setContentDescription(StringRef.str("piko_newx_account_keyword_filtering_rule_enabled"));
        root.addView(enabled, new LinearLayout.LayoutParams(
                Theme.dpToPx(context, 52f),
                Theme.dpToPx(context, 32f)
        ));
        return new Row(root, account, keywords, enabled);
    }

    private static final class Row {
        final LinearLayout root;
        final TextView account;
        final TextView keywords;
        final SettingsUi.SwitchControl enabled;

        Row(LinearLayout root, TextView account, TextView keywords, SettingsUi.SwitchControl enabled) {
            this.root = root;
            this.account = account;
            this.keywords = keywords;
            this.enabled = enabled;
        }
    }
}
