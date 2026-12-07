package app.morphe.extension.newx.postfilter;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;

import app.morphe.extension.shared.StringRef;
import app.morphe.extension.newx.settings.NewXSettingsActivity;
import app.morphe.extension.crimera.settings.SettingsUi;
import app.morphe.extension.crimera.ui.ButtonView;
import app.morphe.extension.crimera.ui.DialogView;
import app.morphe.extension.newx.ui.Theme;
import app.morphe.extension.crimera.settings.CustomScreenFragment;

/**
 * Piko settings screen for account-scoped keyword rules. Same building blocks and layout as
 * {@link PostFilterFragment}: master switch, per-surface switches, rule list, add button.
 */
@SuppressWarnings("deprecation")
public final class AccountKeywordFilterFragment extends CustomScreenFragment
        implements AccountKeywordRuleAdapter.Listener {
    private final AccountKeywordRuleStore store = AccountKeywordRuleStore.shared();
    private AccountKeywordRuleAdapter adapter;
    private TextView emptyState;
    private FrameLayout rulesContainer;
    private View addButton;
    private SettingsUi.SwitchRow masterSwitch;
    private final List<SettingsUi.SwitchRow> surfaceSwitches = new ArrayList<>();

    @Override
    public View onCreateView(
            LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState
    ) {
        Context context = requireContext();
        FrameLayout root = new FrameLayout(context);
        root.setBackgroundColor(SettingsUi.backgroundColor(context));

        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        root.addView(content, matchParent());

        masterSwitch = SettingsUi.switchRow(
                context,
                StringRef.str("piko_newx_account_keyword_filtering_enabled_title"),
                null,
                store.isEnabled()
        );
        masterSwitch.setOnCheckedChangeListener(this::setFilteringEnabled);
        content.addView(masterSwitch, new LinearLayout.LayoutParams(-1, -2));
        content.addView(SettingsUi.divider(context));

        surfaceSwitches.clear();
        addSurfaceSwitch(context, content, AccountKeywordRuleStore.Surface.NOTIFICATIONS,
                "piko_newx_account_keyword_filtering_surface_notifications");
        addSurfaceSwitch(context, content, AccountKeywordRuleStore.Surface.PROFILE,
                "piko_newx_account_keyword_filtering_surface_profile");
        addSurfaceSwitch(context, content, AccountKeywordRuleStore.Surface.POST_DETAIL,
                "piko_newx_account_keyword_filtering_surface_post_detail");
        content.addView(SettingsUi.divider(context));

        rulesContainer = new FrameLayout(context);
        content.addView(rulesContainer, new LinearLayout.LayoutParams(-1, 0, 1f));

        ListView list = new ListView(context);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setClipToPadding(false);
        list.setPadding(0, Theme.dpToPx(context, 4f), 0, Theme.dpToPx(context, 96f));
        adapter = new AccountKeywordRuleAdapter(context, this);
        list.setAdapter(adapter);
        rulesContainer.addView(list, matchParent());

        emptyState = new TextView(context);
        emptyState.setText(StringRef.str("piko_newx_account_keyword_filtering_empty"));
        emptyState.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        emptyState.setTextColor(Theme.secondaryText(context));
        emptyState.setGravity(Gravity.CENTER);
        int emptyPadding = Theme.dpToPx(context, 32f);
        emptyState.setPadding(emptyPadding, emptyPadding, emptyPadding, emptyPadding);
        rulesContainer.addView(emptyState, matchParent());

        addButton = SettingsUi.floatingActionButton(
                context,
                StringRef.str("piko_newx_account_keyword_filtering_add"),
                ignored -> showRuleDialog(null)
        );
        FrameLayout.LayoutParams addParams = new FrameLayout.LayoutParams(
                Theme.dpToPx(context, 56f),
                Theme.dpToPx(context, 56f)
        );
        addParams.gravity = Gravity.BOTTOM | Gravity.END;
        addParams.setMargins(0, 0, Theme.dpToPx(context, 20f), Theme.dpToPx(context, 20f));
        root.addView(addButton, addParams);

        refreshRules();
        return root;
    }

    private void addSurfaceSwitch(
            Context context,
            LinearLayout content,
            AccountKeywordRuleStore.Surface surface,
            String titleResource
    ) {
        SettingsUi.SwitchRow row = SettingsUi.switchRow(
                context,
                StringRef.str(titleResource),
                StringRef.str(titleResource + "_summary"),
                store.isSurfaceEnabled(surface)
        );
        row.setOnCheckedChangeListener(checked -> store.setSurfaceEnabled(surface, checked));
        content.addView(row, new LinearLayout.LayoutParams(-1, -2));
        surfaceSwitches.add(row);
    }

    @Override
    public void onResume() {
        super.onResume();
        Activity activity = getActivity();
        if (activity instanceof NewXSettingsActivity settingsActivity) {
            settingsActivity.setPageTitle(StringRef.str("piko_newx_account_keyword_filtering_title"));
        }
        refreshRules();
    }

    @Override
    public void edit(AccountKeywordRule rule) {
        showRuleDialog(rule);
    }

    @Override
    public void setEnabled(AccountKeywordRule rule, boolean enabled) {
        store.setRuleEnabled(rule.getId(), enabled);
        refreshRules();
    }

    private void showRuleDialog(@Nullable AccountKeywordRule editingRule) {
        Context context = requireContext();
        LinearLayout form = new LinearLayout(context);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(Theme.dpToPx(context, 24f), Theme.dpToPx(context, 8f), Theme.dpToPx(context, 24f), 0);

        EditText account = SettingsUi.textInput(
                context,
                StringRef.str("piko_newx_account_keyword_filtering_account_hint"),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI
        );
        if (editingRule != null) account.setText("@" + editingRule.getAccount());
        form.addView(account, new LinearLayout.LayoutParams(-1, -2));

        EditText keywords = SettingsUi.textInput(
                context,
                StringRef.str("piko_newx_account_keyword_filtering_keywords_hint"),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
        );
        keywords.setSingleLine(false);
        keywords.setMinLines(3);
        keywords.setGravity(Gravity.TOP | Gravity.START);
        if (editingRule != null) keywords.setText(String.join("\n", editingRule.getKeywords()));
        LinearLayout.LayoutParams keywordParams = new LinearLayout.LayoutParams(-1, -2);
        keywordParams.topMargin = Theme.dpToPx(context, 12f);
        form.addView(keywords, keywordParams);

        TextView validation = SettingsUi.summaryText(context);
        validation.setTextColor(Color.rgb(244, 33, 46));
        validation.setPadding(0, Theme.dpToPx(context, 8f), 0, 0);
        validation.setVisibility(View.GONE);
        form.addView(validation, new LinearLayout.LayoutParams(-1, -2));

        DialogView dialog = new DialogView(context)
                .setTitle(StringRef.str(editingRule == null
                        ? "piko_newx_account_keyword_filtering_add_title"
                        : "piko_newx_account_keyword_filtering_edit_title"))
                .setScrollableBodyView(form);
        dialog.getDialog().setCanceledOnTouchOutside(true);

        ButtonView cancel = new ButtonView(
                context,
                ButtonView.ButtonStyle.TEXT,
                StringRef.str("piko_newx_post_filtering_cancel")
        );
        cancel.setOnClickListener(ignored -> dialog.dismiss());

        ButtonView save = new ButtonView(
                context,
                ButtonView.ButtonStyle.TEXT,
                StringRef.str("piko_newx_post_filtering_save")
        );
        save.setOnClickListener(ignored -> {
            try {
                if (editingRule == null) {
                    store.add(account.getText().toString(), keywords.getText().toString());
                } else {
                    store.update(editingRule.getId(), account.getText().toString(), keywords.getText().toString());
                }
                refreshRules();
                dialog.dismiss();
            } catch (AccountKeywordRuleStore.ValidationException exception) {
                validation.setText(validationMessage(exception.getError()));
                validation.setVisibility(View.VISIBLE);
            }
        });

        dialog.addButton(cancel);
        if (editingRule != null) {
            ButtonView remove = new ButtonView(
                    context,
                    ButtonView.ButtonStyle.TEXT,
                    StringRef.str("piko_newx_post_filtering_remove")
            );
            remove.setTextColor(Color.rgb(244, 33, 46));
            remove.setOnClickListener(ignored -> {
                store.remove(editingRule.getId());
                refreshRules();
                dialog.dismiss();
            });
            dialog.addButton(remove);
        }
        dialog.addButton(save).show();
    }

    private CharSequence validationMessage(AccountKeywordRuleStore.ValidationError error) {
        return switch (error) {
            case BLANK_ACCOUNT -> StringRef.str("piko_newx_account_keyword_filtering_error_blank_account");
            case INVALID_ACCOUNT -> StringRef.str("piko_newx_account_keyword_filtering_error_invalid_account");
            case NO_KEYWORDS -> StringRef.str("piko_newx_account_keyword_filtering_error_no_keywords");
        };
    }

    private void refreshRules() {
        if (adapter == null || emptyState == null) return;
        List<AccountKeywordRule> rules = store.getRules();
        adapter.submit(rules);
        emptyState.setVisibility(rules.isEmpty() ? View.VISIBLE : View.GONE);
        boolean enabled = store.isEnabled();
        if (masterSwitch != null && masterSwitch.isChecked() != enabled) {
            masterSwitch.setOnCheckedChangeListener(null);
            masterSwitch.setChecked(enabled, false);
            masterSwitch.setOnCheckedChangeListener(this::setFilteringEnabled);
        }
        applyFilteringEnabled(enabled);
    }

    private void setFilteringEnabled(boolean enabled) {
        store.setEnabled(enabled);
        applyFilteringEnabled(enabled);
    }

    private void applyFilteringEnabled(boolean enabled) {
        if (rulesContainer == null || addButton == null || adapter == null) return;
        adapter.setInteractionsEnabled(enabled);
        rulesContainer.setEnabled(enabled);
        rulesContainer.setAlpha(enabled ? 1f : 0.45f);
        addButton.setEnabled(enabled);
        addButton.setAlpha(enabled ? 1f : 0.45f);
        for (SettingsUi.SwitchRow row : surfaceSwitches) {
            row.setEnabled(enabled);
            row.setAlpha(enabled ? 1f : 0.45f);
        }
    }

    private Context requireContext() {
        Context context = getActivity();
        if (context == null) throw new IllegalStateException("Account keyword filter activity is missing");
        return context;
    }

    private static FrameLayout.LayoutParams matchParent() {
        return new FrameLayout.LayoutParams(-1, -1);
    }
}
