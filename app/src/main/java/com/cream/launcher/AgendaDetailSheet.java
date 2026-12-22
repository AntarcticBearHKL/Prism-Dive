package com.cream.launcher;

import android.app.Activity;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;

import java.time.ZoneId;
import java.time.format.TextStyle;
import java.util.Locale;

/**
 * Bottom-sheet popup opened by tapping a home agenda item. It shows that item's
 * own details: ordinary items as text, reports/replies as rendered Markdown,
 * and agent surfaces through the shared surface renderer.
 */
final class AgendaDetailSheet {

    interface Listener {
        void onSheetClosed();

        void onItemAction(AgendaFeed.Item item);

        void onSurfaceAction(AgentSurface surface, String actionId, String value);

        void onSurfaceOpen(AgentSurface surface);

        void onSurfaceDismiss(AgentSurface surface);

        void onSurfaceHtml(AgentSurface surface, String html, String title);
    }

    private final Activity activity;
    private final Listener listener;
    private final FrameLayout root;
    private final View scrim;
    private final MaxHeightScrollView sheet;
    private final LinearLayout content;
    private final TextView kindView;
    private final TextView whenView;
    private final TextView titleView;
    private final LinearLayout bodyView;
    private final TextView metaView;
    private final TextView actionButton;

    private AgendaFeed.Item current;
    private String currentWeather = "";
    private boolean showing;

    AgendaDetailSheet(Activity activity, FrameLayout parent, Listener listener) {
        this.activity = activity;
        this.listener = listener;
        root = new FrameLayout(activity);
        root.setVisibility(View.GONE);
        root.setClickable(true);

        scrim = new View(activity);
        scrim.setBackgroundColor(0x6B18110C);
        root.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        scrim.setOnClickListener(v -> hide());

        sheet = new MaxHeightScrollView(activity);
        sheet.setVerticalScrollBarEnabled(false);
        sheet.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sheet.setFillViewport(false);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setColor(0xFFFFFDF8);
        float r = dp(30);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        sheet.setBackground(bg);
        sheet.setElevation(dp(18));

        content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(12), dp(12), dp(12), dp(34));
        sheet.addView(content, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View handle = new View(activity);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setColor(0x331C1816);
        handleBg.setCornerRadius(dp(2));
        handle.setBackground(handleBg);
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(dp(64), dp(4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.bottomMargin = dp(14);
        content.addView(handle, handleLp);

        LinearLayout head = new LinearLayout(activity);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        kindView = new TextView(activity);
        kindView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
        kindView.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        kindView.setLetterSpacing(0.1f);
        kindView.setTextColor(0xFF6E6458);
        kindView.setBackground(rounded(0xFFF1EADF, 12));
        kindView.setPadding(dp(10), dp(5), dp(10), dp(5));
        head.addView(kindView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(head, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        whenView = new TextView(activity);
        whenView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        whenView.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        whenView.setLetterSpacing(0.14f);
        whenView.setTextColor(0xFFA0978A);
        whenView.setSingleLine(true);
        whenView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams whenLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        whenLp.topMargin = dp(16);
        content.addView(whenView, whenLp);

        titleView = new TextView(activity);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f);
        titleView.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        titleView.setLetterSpacing(-0.03f);
        titleView.setLineSpacing(0f, 1.15f);
        titleView.setTextColor(0xFF1C1816);
        titleView.setIncludeFontPadding(false);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.topMargin = dp(8);
        content.addView(titleView, titleLp);

        bodyView = new LinearLayout(activity);
        bodyView.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bodyLp.topMargin = dp(12);
        content.addView(bodyView, bodyLp);

        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        metaView = new TextView(activity);
        metaView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        metaView.setTextColor(0xFFA0978A);
        metaView.setSingleLine(true);
        metaView.setEllipsize(TextUtils.TruncateAt.END);
        footer.addView(metaView, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        actionButton = new TextView(activity);
        actionButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        actionButton.setTypeface(Fonts.bold());
        actionButton.setTextColor(0xFFFFF8EE);
        actionButton.setGravity(Gravity.CENTER);
        actionButton.setPadding(dp(24), 0, dp(24), 0);
        actionButton.setBackground(rounded(0xFF1C1816, 21));
        actionButton.setClickable(true);
        actionButton.setFocusable(true);
        PressMotion.attach(actionButton, 0.96f, 0.7f);
        actionButton.setOnClickListener(v -> {
            AgendaFeed.Item item = current;
            if (item == null) return;
            hide();
            if (listener != null) listener.onItemAction(item);
        });
        LinearLayout.LayoutParams actionLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(42));
        actionLp.leftMargin = dp(12);
        footer.addView(actionButton, actionLp);
        LinearLayout.LayoutParams footerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        footerLp.topMargin = dp(24);
        content.addView(footer, footerLp);

        FrameLayout.LayoutParams sheetLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sheetLp.gravity = Gravity.BOTTOM;
        root.addView(sheet, sheetLp);
        root.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        parent.addView(root);
    }

    View getRoot() {
        return root;
    }

    boolean isShowing() {
        return showing;
    }

    void show(AgendaFeed.Item item, String dayWeather) {
        if (item == null) return;
        current = item;
        currentWeather = dayWeather == null ? "" : dayWeather;
        bind(item, currentWeather);
        showing = true;
        cancelSheetAnimations();
        resetSheetVisuals();
        root.setVisibility(View.VISIBLE);
        root.setAlpha(0f);
        root.animate().alpha(1f).setDuration(200L).start();
        sheet.setTranslationY(dp(36));
        sheet.setAlpha(0f);
        sheet.animate().translationY(0f).alpha(1f)
                .setDuration(280L)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(1.4f))
                .start();
    }

    void hide() {
        if (!showing) return;
        showing = false;
        current = null;
        cancelSheetAnimations();
        sheet.animate().translationY(dp(40)).alpha(0f)
                .setDuration(200L)
                .setInterpolator(new android.view.animation.AccelerateInterpolator(1.3f))
                .withEndAction(() -> {
                    if (!showing) {
                        root.setVisibility(View.GONE);
                        resetSheetVisuals();
                    }
                })
                .start();
        root.animate().alpha(0f).setDuration(180L).start();
        if (listener != null) listener.onSheetClosed();
    }

    private void cancelSheetAnimations() {
        sheet.animate().cancel();
        scrim.animate().cancel();
        root.animate().cancel();
    }

    private void resetSheetVisuals() {
        sheet.setTranslationY(0f);
        sheet.setAlpha(1f);
        scrim.setAlpha(1f);
        root.setAlpha(1f);
    }

    private void snapBackFromDrag() {
        cancelSheetAnimations();
        sheet.animate().translationY(0f)
                .setDuration(200L)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(1.4f))
                .start();
        scrim.animate().alpha(1f).setDuration(180L).start();
    }

    private void dismissFromDrag() {
        if (!showing) return;
        showing = false;
        current = null;
        cancelSheetAnimations();
        float target = Math.max(sheet.getHeight() * 0.75f, sheet.getTranslationY() + dp(140));
        sheet.animate().translationY(target).alpha(0f)
                .setDuration(190L)
                .setInterpolator(new android.view.animation.AccelerateInterpolator(1.2f))
                .withEndAction(() -> {
                    if (!showing) {
                        root.setVisibility(View.GONE);
                        resetSheetVisuals();
                    }
                })
                .start();
        scrim.animate().alpha(0f).setDuration(170L).start();
        root.animate().alpha(0f).setDuration(160L).start();
        if (listener != null) listener.onSheetClosed();
    }

    /** Re-binds the currently shown surface (e.g. after an action changed its state). */
    void refreshSurface(AgentSurface surface) {
        if (!showing || current == null || surface == null) return;
        if (current.surface == null || !surface.id.equals(current.surface.id)) return;
        if (current.kind == AgendaFeed.KIND_REPORT || current.kind == AgendaFeed.KIND_REPLY) {
            AgendaFeed.Item refreshed = AgendaFeed.archiveItem(surface);
            if (refreshed != null) {
                current.title = refreshed.title;
                current.subtitle = refreshed.subtitle;
                current.markdown = refreshed.markdown;
                current.body = refreshed.body;
                current.meta = refreshed.meta;
            }
        }
        current.surface = surface;
        bind(current, currentWeather);
    }

    private void bind(AgendaFeed.Item item, String dayWeather) {
        ZoneId zone = ZoneId.systemDefault();
        String weekday = item.date == null ? "" : item.date.getDayOfWeek()
                .getDisplayName(TextStyle.FULL, Locale.ENGLISH).toUpperCase(Locale.ENGLISH);
        String when = weekday;
        if (item.date != null) {
            when += " · " + AgendaFeed.monthAbbr(item.date) + " " + item.date.getDayOfMonth();
        }
        if (item.label != null && !item.label.isEmpty()) when += " · " + item.label;
        whenView.setText(when);

        String kind;
        switch (item.kind) {
            case AgendaFeed.KIND_TODO: kind = "待办"; break;
            case AgendaFeed.KIND_EVENT: kind = "日程"; break;
            case AgendaFeed.KIND_NOTIFICATION: kind = "通知"; break;
            case AgendaFeed.KIND_REPORT: kind = "报告"; break;
            case AgendaFeed.KIND_REPLY: kind = "回复"; break;
            default: kind = item.meta == null || item.meta.isEmpty() ? "条目" : item.meta; break;
        }
        kindView.setText(kind);
        String titleText = item.title == null ? "" : item.title;
        titleView.setText(titleText);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, titleText.length() > 16 ? 20f : 26f);
        bodyView.removeAllViews();

        boolean surfaceItem = item.kind == AgendaFeed.KIND_SURFACE && item.surface != null;
        boolean reportItem = (item.kind == AgendaFeed.KIND_REPORT || item.kind == AgendaFeed.KIND_REPLY)
                && item.surface != null;
        if (surfaceItem) {
            AgentSurface surface = currentSurface(item.surface.id);
            AgentSurface latest = surface == null ? item.surface : surface;
            item.surface = latest;
            View rendered = AgentSurfaceRenderer.render(activity, latest,
                    AgentSurfaceRenderer.Mode.INLINE, new AgentSurfaceRenderer.Callbacks() {
                        @Override
                        public void onAction(AgentSurface s, String actionId, String value) {
                            if (listener != null) listener.onSurfaceAction(s, actionId, value);
                        }

                        @Override
                        public void onOpen(AgentSurface s) {
                            if (listener != null) listener.onSurfaceOpen(s);
                        }

                        @Override
                        public void onDismiss(AgentSurface s) {
                            hide();
                            if (listener != null) listener.onSurfaceDismiss(s);
                        }

                        @Override
                        public void onHtml(AgentSurface s, String html, String title) {
                            if (listener != null) listener.onSurfaceHtml(s, html, title);
                        }
                    });
            bodyView.addView(rendered, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            actionButton.setVisibility(View.GONE);
        } else if (reportItem) {
            AgentSurface latestSurface = item.surface.id == null
                    ? item.surface : currentSurface(item.surface.id);
            if (latestSurface == null) latestSurface = item.surface;
            String markdown = ReportMarkdown.markdownFor(latestSurface);
            if (markdown.trim().isEmpty()) {
                markdown = item.markdown == null ? "" : item.markdown;
            }
            markdown = stripLeadingTitle(markdown, item.title);
            TextView markdownView = new TextView(activity);
            markdownView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
            markdownView.setTextColor(activity.getColor(R.color.ink_soft));
            markdownView.setLineSpacing(0f, 1.35f);
            markdownView.setTextIsSelectable(true);
            MarkdownRenderer.setMarkdown(markdownView, markdown);
            bodyView.addView(markdownView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            actionButton.setVisibility(View.VISIBLE);
            actionButton.setText("归档");
        } else {
            String body = item.body == null ? "" : item.body.trim();
            if (!body.isEmpty() && !body.equals(item.title)) {
                TextView bodyText = new TextView(activity);
                bodyText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
                bodyText.setTextColor(0xFF5F574E);
                bodyText.setLineSpacing(0f, 1.38f);
                bodyText.setTextIsSelectable(true);
                bodyText.setText(body);
                bodyView.addView(bodyText, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            if (item.kind == AgendaFeed.KIND_NOTIFICATION) {
                addFoldedNotifications(item);
                actionButton.setVisibility(View.VISIBLE);
                actionButton.setText("知道了");
            } else if (item.kind == AgendaFeed.KIND_TODO && !item.todoSummary
                    && item.refId != null && !item.refId.isEmpty()) {
                actionButton.setVisibility(View.VISIBLE);
                actionButton.setText(item.done ? "恢复待办" : "完成待办");
            } else {
                actionButton.setVisibility(View.GONE);
            }
        }

        String meta = item.meta == null ? "" : item.meta;
        if (item.kind == AgendaFeed.KIND_TODO) {
            meta = "待办";
        } else if (item.kind == AgendaFeed.KIND_REPORT) {
            meta = "报告";
        } else if (item.kind == AgendaFeed.KIND_REPLY) {
            meta = "回复";
        } else if (item.kind == AgendaFeed.KIND_NOTIFICATION && item.groupCount > 1) {
            String folded = item.groupCount + " 条";
            meta = meta.isEmpty() ? folded : meta + " · " + folded;
        }
        if (dayWeather != null && !dayWeather.trim().isEmpty()) {
            meta = meta.isEmpty() ? dayWeather : meta + " · " + dayWeather;
        }
        metaView.setText(meta);
    }

    /** Lists the older notifications that were folded into this home entry. */
    private void addFoldedNotifications(AgendaFeed.Item item) {
        if (item.groupedNotices == null || item.groupedNotices.size() <= 1) return;
        int total = item.groupedNotices.size();
        View divider = new View(activity);
        divider.setBackgroundColor(activity.getColor(R.color.line));
        LinearLayout.LayoutParams dividerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        dividerLp.topMargin = dp(20);
        bodyView.addView(divider, dividerLp);

        TextView header = new TextView(activity);
        header.setText("其余 " + (total - 1) + " 条通知");
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        header.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        header.setLetterSpacing(0.08f);
        header.setTextColor(0xFFA0978A);
        LinearLayout.LayoutParams headerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        headerLp.topMargin = dp(14);
        bodyView.addView(header, headerLp);

        ZoneId zone = ZoneId.systemDefault();
        int limit = Math.min(total, 41);
        for (int i = 1; i < limit; i++) {
            NotificationCenter.Item notice = item.groupedNotices.get(i);
            if (notice == null) continue;
            String foldedBody = notice.body == null ? "" : notice.body.trim();
            if (foldedBody.isEmpty()) continue;
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setBaselineAligned(false);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.topMargin = dp(12);

            TextView timeView = new TextView(activity);
            timeView.setText(AgendaFeed.formatNotificationStamp(notice.postTime, zone));
            timeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
            timeView.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            timeView.setTextColor(0xFFA9A9A9);
            timeView.setIncludeFontPadding(false);
            row.addView(timeView, new LinearLayout.LayoutParams(
                    dp(76), ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView textView = new TextView(activity);
            textView.setText(foldedBody);
            textView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            textView.setTextColor(0xFF6C6C6C);
            textView.setLineSpacing(0f, 1.25f);
            row.addView(textView, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            bodyView.addView(row, rowLp);
        }
        if (total > limit) {
            TextView more = new TextView(activity);
            more.setText("…还有 " + (total - limit) + " 条");
            more.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            more.setTextColor(0xFFA0978A);
            LinearLayout.LayoutParams moreLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            moreLp.topMargin = dp(12);
            bodyView.addView(more, moreLp);
        }
    }

    /** Drops a leading "# title" heading when the sheet already shows that title. */
    private static String stripLeadingTitle(String markdown, String title) {
        if (markdown == null) return "";
        String trimmed = markdown.trim();
        String heading = title == null ? "" : title.trim();
        if (heading.isEmpty() || !trimmed.startsWith("# ")) return trimmed;
        int newline = trimmed.indexOf('\n');
        String first = (newline >= 0 ? trimmed.substring(2, newline) : trimmed.substring(2)).trim();
        if (!first.equals(heading)) return trimmed;
        return newline >= 0 ? trimmed.substring(newline + 1).trim() : "";
    }

    private AgentSurface currentSurface(String id) {
        if (id == null || activity == null) return null;
        AgentSurfaceStore store = AgentSurfaceStore.getInstance(activity);
        return store == null ? null : store.get(id);
    }

    private GradientDrawable rounded(int color, float radiusDp) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(radiusDp));
        return bg;
    }

    private int dp(float value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }

    /** Caps the bottom sheet at 82% of the screen while keeping its content scrollable. */
    private final class MaxHeightScrollView extends ScrollView {
        private final int dragTouchSlop;
        private float dragDownX;
        private float dragDownY;
        private float dragStartTranslation;
        private boolean canDragSheet;
        private boolean draggingSheet;
        @Nullable
        private VelocityTracker dragTracker;

        MaxHeightScrollView(Activity context) {
            super(context);
            dragTouchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int width = MeasureSpec.getSize(widthMeasureSpec);
            int height = MeasureSpec.getSize(heightMeasureSpec);
            int max = Math.round(activity.getResources().getDisplayMetrics().heightPixels * 0.82f);
            int mode = MeasureSpec.getMode(heightMeasureSpec);
            if (mode == MeasureSpec.UNSPECIFIED || height <= 0) {
                height = max;
            } else {
                height = Math.min(height, max);
            }
            super.onMeasure(widthMeasureSpec,
                    MeasureSpec.makeMeasureSpec(height, MeasureSpec.AT_MOST));
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                    canDragSheet = getScrollY() <= 0 && showing;
                    draggingSheet = false;
                    dragDownX = event.getRawX();
                    dragDownY = event.getRawY();
                    dragStartTranslation = sheet.getTranslationY();
                    sheet.animate().cancel();
                    scrim.animate().cancel();
                    recycleDragTracker();
                    if (canDragSheet) {
                        dragTracker = VelocityTracker.obtain();
                        dragTracker.addMovement(event);
                    }
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (canDragSheet && dragTracker != null) dragTracker.addMovement(event);
                    if (!draggingSheet && canDragSheet && getScrollY() <= 0) {
                        float dx = event.getRawX() - dragDownX;
                        float dy = event.getRawY() - dragDownY;
                        if (dy > dragTouchSlop && dy > Math.abs(dx) * 1.2f) {
                            draggingSheet = true;
                            sheet.setAlpha(1f);
                            root.setAlpha(1f);
                            if (getParent() != null) {
                                getParent().requestDisallowInterceptTouchEvent(true);
                            }
                        }
                    }
                    if (draggingSheet) {
                        float offset = Math.max(0f,
                                dragStartTranslation + (event.getRawY() - dragDownY));
                        sheet.setTranslationY(offset);
                        float fadeStart = Math.max(1f, dp(220));
                        scrim.setAlpha(Math.max(0f, 1f - offset / fadeStart));
                        return true;
                    }
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (draggingSheet) {
                        float velocityY = 0f;
                        if (dragTracker != null) {
                            dragTracker.computeCurrentVelocity(1000);
                            velocityY = dragTracker.getYVelocity();
                        }
                        recycleDragTracker();
                        draggingSheet = false;
                        float offset = sheet.getTranslationY();
                        float dy = event.getRawY() - dragDownY;
                        boolean canceled = action == MotionEvent.ACTION_CANCEL;
                        if (!canceled && (offset > dp(84)
                                || (dy > dp(24) && velocityY > 650f))) {
                            dismissFromDrag();
                        } else {
                            snapBackFromDrag();
                        }
                        return true;
                    }
                    recycleDragTracker();
                    break;
                default:
                    break;
            }
            return super.onTouchEvent(event);
        }

        private void recycleDragTracker() {
            if (dragTracker != null) {
                dragTracker.recycle();
                dragTracker = null;
            }
        }
    }
}
