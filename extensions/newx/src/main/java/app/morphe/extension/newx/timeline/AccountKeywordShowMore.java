package app.morphe.extension.newx.timeline;

/**
 * Weavivlos fork: recognises a conversation thread's "Show more replies" row (Japanese UI
 * 「返信をさらに表示」) inside a timeline module.
 *
 * <p>Why (2026/12/12, intent-ledger.md): when the account filter hides a post, the thread's
 * "Show more replies" row that followed it stayed behind as an orphan and opened the hidden
 * account's thread. NewXTimelineFilter.filterModule drops such a row only when the post
 * right before it in the same module was hidden (same meaning as XPseudoMute's
 * evaluateShowMore on PC). Rows after a visible post, and top-level pagination cursors
 * (Top/Bottom/Gap/ShowMoreThreads), are never touched.</p>
 *
 * <p>Found without obfuscated names: X's cursor model {@code com.x.models.TimelineCursor}
 * prints {@code TimelineCursor(cursorType=<enum name>, value=..., actionText=..., labelText=...)},
 * and the cursor-type enum constant {@code ShowMore} (next to {@code ShowMoreThreads},
 * {@code Bottom}, {@code Gap}) survives obfuscation. Checked in X 12.41.0 / 12.43.0 dex strings.</p>
 */
public final class AccountKeywordShowMore {
    static final String SHOW_MORE_MARKER = "TimelineCursor(cursorType=ShowMore,";

    private AccountKeywordShowMore() {
    }

    /** True for a module child that is a "Show more" cursor (not ShowMoreThreads, not pagination). */
    public static boolean isShowMoreCursor(Object item) {
        if (item == null) return false;
        try {
            String text = item.toString();
            return text != null && text.contains(SHOW_MORE_MARKER);
        } catch (RuntimeException exception) {
            return false;
        }
    }
}
