package app.morphe.extension.newx.grok;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.List;
import java.util.Locale;

import app.morphe.extension.newx.misc.NewXPostOptions;
import app.morphe.extension.newx.settings.NewXLogger;
import app.morphe.extension.newx.utils.NewXUtils;
import app.morphe.extension.shared.Utils;

/**
 * Weavivlos fork: "Ask Grok" in a post's ⋮ menu, replacing the post header Grok button that sat
 * right beside ⋮ (mis-taps). The header button is hidden by PostHeaderGrokMenuPatch.
 *
 * <p>Tapping it opens X's own Grok screen with the post's link in the input
 * ({@code https://x.com/i/grok?text=<post URL>}, an in-app deep link; verified on S11 12.43).
 * Carrier: {@link #CARRIER}, X's PostActionType for sending a post to Grok, which the post menu does
 * not list by itself; fork-tools/build.py probe checks that it still exists.</p>
 */
public final class GrokPostOption {
    public static final String CARRIER = "SendToGrokBot";
    private static final String URT_POST_CLASS = "com.x.models.timelines.items.UrtTimelinePost";

    private GrokPostOption() {
    }

    public static List<?> addOption(List<?> groups) {
        return NewXPostOptions.addOption(groups, CARRIER, true);
    }

    public static String labelFor(Object action, Object originalLabel) {
        if (!NewXPostOptions.isAction(action, CARRIER)) {
            return originalLabel instanceof String ? (String) originalLabel : null;
        }
        return label(japanese());
    }

    public static boolean usesIcon(Object action) {
        return NewXPostOptions.isAction(action, CARRIER);
    }

    public static boolean handleOptionAction(Object presenter, Object action) {
        if (!NewXPostOptions.isAction(action, CARRIER)) return false;
        try {
            NewXUtils.PresenterData presenterData = NewXUtils.findPresenterData(presenter, URT_POST_CLASS);
            Context context = presenterData.getContext();
            Object post = presenterData.getValue();
            if (context == null || post == null) return fail();
            String postId = NewXUtils.identifierToString(NewXUtils.invoke(post, "getId"));
            if (postId == null || postId.isEmpty()) return fail();
            Activity activity = NewXUtils.findUsableActivity(context);
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(grokUrl(postId)))
                    .setPackage(context.getPackageName());
            if (activity == null) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            Context starter = activity != null ? activity : context;
            NewXUtils.runOnUiThread(() -> starter.startActivity(intent));
        } catch (Exception exception) {
            NewXLogger.printException(() -> "Ask Grok: opening Grok failed", exception);
            return fail();
        }
        return true;
    }

    // ---- pure helpers (unit-tested) ----

    static String grokUrl(String postId) {
        try {
            return "https://x.com/i/grok?text=" + URLEncoder.encode("https://x.com/i/status/" + postId, "UTF-8");
        } catch (UnsupportedEncodingException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static String label(boolean japanese) {
        return japanese ? "Grokに聞く" : "Ask Grok";
    }

    private static boolean fail() {
        Utils.showToastShort(japanese() ? "Grok を開けませんでした" : "Could not open Grok");
        return true;
    }

    private static boolean japanese() {
        return "ja".equals(Locale.getDefault().getLanguage());
    }
}
