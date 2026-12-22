package com.cream.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Locale;
import java.util.Map;

/** Internal pages opened from the drawer shortcuts: RAG memory, proactive preferences, settings and the report archive. */
public final class MiniApps {

    public enum App {
        TODO, CALENDAR, DIARY, LEDGER
    }

    /** A mini app feels like its own page: Back stays inside, Home exits. */
    public static final class Page {
        public final View view;
        public final Runnable onHome;
        public Runnable onBack = () -> {
        };

        Page(View view, Runnable onHome) {
            this.view = view;
            this.onHome = onHome;
        }
    }

    public static final class ReportEntry {
        public final String type;
        public final String title;
        public final String subtitle;
        public final String status;
        public final long time;
        public final Runnable open;

        public ReportEntry(String type, String title, String subtitle, String status,
                           long time, Runnable open) {
            this.type = type == null ? "" : type;
            this.title = title == null ? "" : title;
            this.subtitle = subtitle == null ? "" : subtitle;
            this.status = status == null ? "" : status;
            this.time = time;
            this.open = open;
        }
    }

    private static final DateTimeFormatter MONTH =
            DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter PRETTY_DATE =
            DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter RECORD_TIME =
            DateTimeFormatter.ofPattern("MMM d, HH:mm", Locale.ENGLISH);

    private MiniApps() {
    }

    /** A placeholder for the RAG memory store; intentionally empty for now. */
    public static View createDatabase(Activity activity, Runnable onBack) {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(activity.getColor(R.color.cream));
        root.setPadding(dp(activity, 10), 0, dp(activity, 10), 0);

        LinearLayout bar = row(activity);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(0, dp(activity, 16), 0, dp(activity, 12));
        TextView back = label(activity, "BACK", 10, Fonts.bold(), activity.getColor(R.color.muted));
        back.setLetterSpacing(0.18f);
        back.setGravity(Gravity.CENTER_VERTICAL);
        back.setClickable(true);
        PressMotion.attach(back);
        back.setOnClickListener(view -> onBack.run());
        bar.addView(back, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View spacer = new View(activity);
        bar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
        TextView title = label(activity, "DATABASE", 10, Fonts.bold(),
                activity.getColor(R.color.ink_soft));
        title.setLetterSpacing(0.16f);
        title.setGravity(Gravity.END);
        bar.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(line(activity), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1)));

        ScrollView scroll = new ScrollView(activity);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setClipToPadding(false);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, dp(activity, 4), 0, dp(activity, 24));
        scroll.addView(body, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        List<KnowledgeStore.Entry> entries = KnowledgeStore.getInstance(activity).list();
        if (entries.isEmpty()) {
            addEmpty(activity, body, "EMPTY");
            TextView hint = label(activity, "Long-lived notification memories appear here.", 12,
                    Fonts.regular(), activity.getColor(R.color.muted));
            hint.setPadding(0, dp(activity, 10), 0, 0);
            body.addView(hint, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return root;
        }

        final int[] remaining = {entries.size()};
        final TextView count = label(activity, remaining[0] + " MEMORIES", 9,
                Fonts.bold(), activity.getColor(R.color.muted));
        count.setLetterSpacing(0.18f);
        count.setPadding(0, dp(activity, 12), 0, dp(activity, 4));
        body.addView(count, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final TextView empty = label(activity, "EMPTY", 10,
                Fonts.bold(), activity.getColor(R.color.muted));
        empty.setLetterSpacing(0.18f);
        empty.setPadding(0, dp(activity, 18), 0, 0);
        empty.setVisibility(View.GONE);
        body.addView(empty, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        for (KnowledgeStore.Entry entry : entries) {
            final LinearLayout item = new LinearLayout(activity);
            item.setOrientation(LinearLayout.VERTICAL);

            LinearLayout header = row(activity);
            header.setGravity(Gravity.CENTER_VERTICAL);
            TextView topic = label(activity, entry.topic, 10,
                    Fonts.bold(), activity.getColor(R.color.ink_soft));
            topic.setLetterSpacing(0.06f);
            topic.setPadding(0, dp(activity, 14), 0, 0);
            header.addView(topic, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            final TextView delete = label(activity, "DELETE", 11,
                    Fonts.bold(), activity.getColor(R.color.muted));
            delete.setLetterSpacing(0.16f);
            delete.setGravity(Gravity.CENTER);
            delete.setMinWidth(dp(activity, 92));
            delete.setPadding(dp(activity, 16), dp(activity, 10),
                    dp(activity, 16), dp(activity, 10));
            delete.setClickable(true);
            PressMotion.attach(delete);
            final Runnable reset = () -> {
                delete.setTag(null);
                delete.setText("DELETE");
                delete.setTextColor(activity.getColor(R.color.muted));
            };
            delete.setOnClickListener(view -> {
                if (!"armed".equals(delete.getTag())) {
                    delete.setTag("armed");
                    delete.setText("CONFIRM");
                    delete.setTextColor(activity.getColor(R.color.accent));
                    delete.postDelayed(reset, 3000L);
                    return;
                }
                delete.removeCallbacks(reset);
                KnowledgeStore.getInstance(activity).apply(
                        "delete", entry.topic, "", "database");
                body.removeView(item);
                remaining[0] = Math.max(0, remaining[0] - 1);
                count.setText(remaining[0] + " MEMORIES");
                if (remaining[0] == 0) empty.setVisibility(View.VISIBLE);
            });
            header.addView(delete);
            item.addView(header, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView content = label(activity, entry.content, 12,
                    Fonts.regular(), activity.getColor(R.color.ink_soft));
            content.setLineSpacing(0f, 1.35f);
            content.setPadding(0, dp(activity, 4), 0, 0);
            item.addView(content, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            if (!entry.source.isEmpty()) {
                TextView source = label(activity, entry.source, 9,
                        Fonts.bold(), activity.getColor(R.color.muted));
                source.setPadding(0, dp(activity, 4), 0, 0);
                item.addView(source, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            View divider = line(activity);
            LinearLayout.LayoutParams dividerParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1));
            dividerParams.topMargin = dp(activity, 12);
            item.addView(divider, dividerParams);
            body.addView(item);
        }
        return root;
    }

    /** RagMem: the memory manager, conflicts and the memory-call log. */
    public static View createRagMem(Activity activity, Runnable onBack) {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(activity.getColor(R.color.cream));
        root.setPadding(dp(activity, 10), 0, dp(activity, 10), 0);

        LinearLayout bar = row(activity);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(0, dp(activity, 16), 0, dp(activity, 12));
        TextView back = label(activity, "BACK", 10, Fonts.bold(),
                activity.getColor(R.color.muted));
        back.setLetterSpacing(0.18f);
        back.setClickable(true);
        PressMotion.attach(back);
        back.setOnClickListener(view -> onBack.run());
        bar.addView(back, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View spacer = new View(activity);
        bar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
        TextView title = label(activity, "RAGMEM", 10, Fonts.bold(),
                activity.getColor(R.color.ink_soft));
        title.setLetterSpacing(0.16f);
        bar.addView(title);
        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(line(activity), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1)));

        ScrollView scroll = new ScrollView(activity);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setClipToPadding(false);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, dp(activity, 6), 0, dp(activity, 24));
        scroll.addView(body, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        final MemoryService memory = MemoryService.get(activity);
        final Handler handler = new Handler(Looper.getMainLooper());

        sectionLabel(activity, body, "MEMORIES");
        final TextView count = label(activity, "", 9, Fonts.bold(),
                activity.getColor(R.color.muted));
        count.setLetterSpacing(0.18f);
        count.setPadding(0, dp(activity, 4), 0, dp(activity, 4));
        body.addView(count, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final EditText search = new EditText(activity);
        search.setHint("SEARCH MEMORY");
        search.setSingleLine(true);
        search.setBackground(null);
        search.setTextSize(14f);
        search.setHintTextColor(activity.getColor(R.color.faint));
        search.setTextColor(activity.getColor(R.color.ink));
        search.setInputType(InputType.TYPE_CLASS_TEXT);
        search.setPadding(0, dp(activity, 8), 0, dp(activity, 8));
        body.addView(search, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final LinearLayout memoryList = new LinearLayout(activity);
        memoryList.setOrientation(LinearLayout.VERTICAL);
        body.addView(memoryList, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final Runnable[] refresh = new Runnable[1];
        refresh[0] = () -> renderMemoryRows(activity, memory, memoryList, count,
                memory.store().visible(), refresh[0]);

        final Runnable searchRun = () -> {
            String query = search.getText().toString().trim();
            if (query.isEmpty()) {
                refresh[0].run();
                return;
            }
            new Thread(() -> {
                List<MemoryService.Hit> hits = memory.search(query, 20, "ragmem", false);
                final List<MemoryStore.Memory> list = new ArrayList<>();
                for (MemoryService.Hit hit : hits) list.add(hit.memory);
                handler.post(() -> renderMemoryRows(activity, memory, memoryList, count,
                        list, refresh[0]));
            }, "ragmem-search").start();
        };
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                handler.removeCallbacks(searchRun);
                handler.postDelayed(searchRun, 350L);
            }
        });
        refresh[0].run();

        sectionLabel(activity, body, "CONFLICTS");
        List<MemoryStore.Conflict> conflicts = memory.conflicts();
        if (conflicts.isEmpty()) {
            addEmpty(activity, body, "NO CONFLICTS");
        } else {
            for (MemoryStore.Conflict conflict : conflicts) {
                body.addView(conflictRow(activity, memory, conflict),
                        new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT));
            }
        }

        sectionLabel(activity, body, "CALLS");
        List<MemoryStore.Call> calls = memory.calls(50);
        if (calls.isEmpty()) {
            addEmpty(activity, body, "NO CALLS");
        } else {
            SimpleDateFormat timeFormat = new SimpleDateFormat("MM-dd HH:mm", Locale.ENGLISH);
            for (MemoryStore.Call call : calls) {
                TextView row = label(activity,
                        timeFormat.format(new Date(call.createdAt)) + "  "
                                + call.action.toUpperCase(Locale.ROOT) + "  "
                                + shortText(call.query, 80) + "\n"
                                + shortText(call.detail, 140)
                                + "  ·  " + call.latencyMs + " ms",
                        11, Fonts.regular(), activity.getColor(R.color.ink_soft));
                row.setLineSpacing(0f, 1.3f);
                row.setPadding(0, dp(activity, 8), 0, dp(activity, 2));
                body.addView(row, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
            }
        }
        return root;
    }

    private static void renderMemoryRows(Activity activity, MemoryService service,
                                         LinearLayout list, TextView count,
                                         List<MemoryStore.Memory> memories,
                                         Runnable refresh) {
        list.removeAllViews();
        count.setText(memories.size() + " MEMORIES");
        if (memories.isEmpty()) {
            addEmpty(activity, list, "EMPTY");
            return;
        }
        for (final MemoryStore.Memory memory : memories) {
            LinearLayout item = new LinearLayout(activity);
            item.setOrientation(LinearLayout.VERTICAL);
            TextView content = label(activity, memory.content, 14,
                    Fonts.regular(), activity.getColor(R.color.ink));
            content.setLineSpacing(0f, 1.35f);
            content.setMaxLines(6);
            content.setEllipsize(TextUtils.TruncateAt.END);
            item.addView(content, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout metaRow = row(activity);
            metaRow.setGravity(Gravity.CENTER_VERTICAL);
            metaRow.setPadding(0, dp(activity, 4), 0, dp(activity, 2));
            String metaText = memory.type.toUpperCase(Locale.ROOT) + " · " + memory.status
                    + (memory.source.isEmpty() ? "" : " · " + memory.source);
            TextView meta = label(activity, metaText, 9, Fonts.bold(),
                    activity.getColor(R.color.muted));
            meta.setLetterSpacing(0.08f);
            metaRow.addView(meta, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            final TextView delete = label(activity, "DELETE", 10,
                    Fonts.bold(), activity.getColor(R.color.muted));
            delete.setLetterSpacing(0.16f);
            delete.setGravity(Gravity.CENTER);
            delete.setMinWidth(dp(activity, 92));
            delete.setPadding(dp(activity, 14), dp(activity, 8),
                    dp(activity, 14), dp(activity, 8));
            delete.setClickable(true);
            PressMotion.attach(delete);
            final boolean[] armed = {false};
            final Runnable reset = () -> {
                armed[0] = false;
                delete.setText("DELETE");
                delete.setTextColor(activity.getColor(R.color.muted));
            };
            delete.setOnClickListener(view -> {
                if (!armed[0]) {
                    armed[0] = true;
                    delete.setText("CONFIRM");
                    delete.setTextColor(activity.getColor(R.color.accent));
                    delete.postDelayed(reset, 3000L);
                    return;
                }
                delete.removeCallbacks(reset);
                service.softDelete(memory.id, "ragmem");
                refresh.run();
            });
            metaRow.addView(delete);
            item.addView(metaRow, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));

            View divider = line(activity);
            LinearLayout.LayoutParams dividerParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1));
            dividerParams.topMargin = dp(activity, 10);
            item.addView(divider, dividerParams);
            list.addView(item);
        }
    }

    private static TextView conflictRow(Activity activity, MemoryService service,
                                        MemoryStore.Conflict conflict) {
        StringBuilder preview = new StringBuilder();
        MemoryStore.Memory fresh = service.get(conflict.newMemoryId);
        preview.append("NEW  ").append(RichText.excerpt(
                fresh == null ? "" : fresh.content, 120));
        String[] oldIds = conflict.oldMemoryIds.split(",");
        if (oldIds.length > 0) {
            MemoryStore.Memory old = service.get(oldIds[0]);
            preview.append("\nOLD  ").append(RichText.excerpt(
                    old == null ? "" : old.content, 120));
        }
        TextView row = label(activity,
                conflict.status.toUpperCase(Locale.ROOT) + " · "
                        + (conflict.decision.isEmpty() ? "PENDING" : conflict.decision)
                        + "\n" + preview,
                12, Fonts.regular(), activity.getColor(R.color.ink_soft));
        row.setLineSpacing(0f, 1.35f);
        row.setPadding(0, dp(activity, 10), 0, dp(activity, 10));
        row.setClickable(true);
        PressMotion.attach(row);
        row.setOnClickListener(view -> showConflictDialog(activity, service, conflict));
        return row;
    }

    private static void showConflictDialog(Activity activity, MemoryService service,
                                           MemoryStore.Conflict conflict) {
        StringBuilder details = new StringBuilder();
        MemoryStore.Memory fresh = service.get(conflict.newMemoryId);
        details.append("NEW MEMORY\n").append(fresh == null ? "" : fresh.content).append("\n\n");
        details.append("OLD MEMORIES\n");
        for (String id : conflict.oldMemoryIds.split(",")) {
            if (id.isEmpty()) continue;
            MemoryStore.Memory old = service.get(id);
            if (old == null) continue;
            details.append("- ").append(old.content).append("\n");
        }
        details.append("\nDECISION\n").append(conflict.status.toUpperCase(Locale.ROOT))
                .append(" · ").append(conflict.decision).append("\n");
        details.append("RELATION\n").append(conflict.reason).append("\n\n");
        details.append("ANALYSIS\n").append(conflict.analysis);

        TextView view = new TextView(activity);
        view.setText(details.toString());
        view.setTextSize(13f);
        view.setTextColor(activity.getColor(R.color.ink_soft));
        view.setLineSpacing(0f, 1.35f);
        view.setPadding(dp(activity, 16), dp(activity, 8),
                dp(activity, 16), dp(activity, 8));
        view.setTextIsSelectable(true);
        ScrollView scroll = new ScrollView(activity);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(view, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        new AlertDialog.Builder(activity)
                .setTitle("CONFLICT ANALYSIS")
                .setView(scroll)
                .setPositiveButton("CLOSE", null)
                .show();
    }

    private static void sectionLabel(Activity activity, LinearLayout parent, String value) {
        TextView label = label(activity, value, 9, Fonts.bold(),
                activity.getColor(R.color.accent));
        label.setLetterSpacing(0.24f);
        label.setPadding(0, dp(activity, 22), 0, dp(activity, 4));
        parent.addView(label, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private static String shortText(String value, int max) {
        if (value == null) return "";
        String clean = value.replace('\n', ' ').trim();
        return clean.length() <= max ? clean : clean.substring(0, max) + "…";
    }

    /** SETTINGS: LLM Provider, AR Provider and Live Provider are configured separately. */
    public static View createSettings(Activity activity, Runnable onBack,
                                      Runnable openLlmProvider, Runnable openArProvider,
                                      Runnable openLiveProvider) {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(activity.getColor(R.color.cream));
        root.setPadding(dp(activity, 10), 0, dp(activity, 10), 0);

        LinearLayout bar = row(activity);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(0, dp(activity, 16), 0, dp(activity, 12));
        TextView back = label(activity, "BACK", 10, Fonts.bold(),
                activity.getColor(R.color.muted));
        back.setLetterSpacing(0.18f);
        back.setClickable(true);
        PressMotion.attach(back);
        back.setOnClickListener(view -> onBack.run());
        bar.addView(back, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View spacer = new View(activity);
        bar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
        TextView title = label(activity, "SETTINGS", 10, Fonts.bold(),
                activity.getColor(R.color.ink_soft));
        title.setLetterSpacing(0.16f);
        bar.addView(title);
        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(line(activity), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1)));

        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, dp(activity, 6), 0, dp(activity, 24));
        scroll.addView(body, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        sectionLabel(activity, body, "PROVIDERS");
        addSettingsEntry(activity, body, "LLM Provider",
                ProviderStore.summary(activity, ProviderStore.MODE_LLM), openLlmProvider);
        View divider = line(activity);
        body.addView(divider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1)));
        addSettingsEntry(activity, body, "AR Provider",
                ProviderStore.summary(activity, ProviderStore.MODE_AR), openArProvider);
        View dividerLive = line(activity);
        body.addView(dividerLive, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1)));
        addSettingsEntry(activity, body, "Live Provider",
                ProviderStore.summary(activity, ProviderStore.MODE_LIVE), openLiveProvider);
        return root;
    }

    private static void addSettingsEntry(Activity activity, LinearLayout parent,
                                         String titleText, String summaryText,
                                         Runnable onClick) {
        LinearLayout entry = row(activity);
        entry.setGravity(Gravity.CENTER_VERTICAL);
        entry.setPadding(0, dp(activity, 12), 0, dp(activity, 12));
        entry.setClickable(true);
        entry.setFocusable(true);
        PressMotion.attach(entry, 0.99f, 0.7f);

        LinearLayout text = new LinearLayout(activity);
        text.setOrientation(LinearLayout.VERTICAL);
        TextView name = label(activity, titleText, 17, Fonts.bold(),
                activity.getColor(R.color.ink));
        text.addView(name, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView summary = label(activity, summaryText == null ? "" : summaryText, 11.5f,
                Fonts.regular(), activity.getColor(R.color.muted));
        summary.setPadding(0, dp(activity, 5), 0, 0);
        summary.setSingleLine(true);
        summary.setEllipsize(TextUtils.TruncateAt.END);
        text.addView(summary, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        entry.addView(text, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView arrow = label(activity, "›", 20, Fonts.regular(),
                activity.getColor(R.color.muted));
        LinearLayout.LayoutParams arrowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        arrowLp.leftMargin = dp(activity, 10);
        entry.addView(arrow, arrowLp);

        entry.setOnClickListener(view -> onClick.run());
        parent.addView(entry, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /** PROACTIVE: curiosity settings, preference candidates and the timeline. */
    public static View createProactive(Activity activity, Runnable onBack) {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(activity.getColor(R.color.cream));
        root.setPadding(dp(activity, 10), 0, dp(activity, 10), 0);

        LinearLayout bar = row(activity);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(0, dp(activity, 16), 0, dp(activity, 12));
        TextView back = label(activity, "BACK", 10, Fonts.bold(),
                activity.getColor(R.color.muted));
        back.setLetterSpacing(0.18f);
        back.setClickable(true);
        PressMotion.attach(back);
        back.setOnClickListener(view -> onBack.run());
        bar.addView(back, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View spacer = new View(activity);
        bar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
        TextView title = label(activity, "PROACTIVE", 10, Fonts.bold(),
                activity.getColor(R.color.ink_soft));
        title.setLetterSpacing(0.16f);
        bar.addView(title);
        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(line(activity), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1)));

        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, dp(activity, 6), 0, dp(activity, 24));
        scroll.addView(body, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        final MemoryService memory = MemoryService.get(activity);
        final MemoryStore store = memory.store();
        final android.content.SharedPreferences prefs =
                activity.getSharedPreferences("cream_launcher", Activity.MODE_PRIVATE);
        final Runnable[] render = new Runnable[1];
        render[0] = () -> {
            body.removeAllViews();

            sectionLabel(activity, body, "CURIOSITY");
            boolean curiosity = prefs.getBoolean("pref_curiosity", true);
            TextView toggle = label(activity,
                    "ASK ABOUT PREFERENCES   " + (curiosity ? "ON" : "OFF"),
                    12, Fonts.bold(),
                    activity.getColor(curiosity ? R.color.accent : R.color.muted));
            toggle.setLetterSpacing(0.06f);
            toggle.setPadding(0, dp(activity, 8), 0, dp(activity, 8));
            toggle.setClickable(true);
            PressMotion.attach(toggle);
            toggle.setOnClickListener(view -> {
                boolean next = !prefs.getBoolean("pref_curiosity", true);
                prefs.edit().putBoolean("pref_curiosity", next).apply();
                render[0].run();
            });
            body.addView(toggle, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            TextView note = label(activity,
                    "At most one question a day. A muted category stays quiet.",
                    11, Fonts.regular(), activity.getColor(R.color.muted));
            note.setLineSpacing(0f, 1.35f);
            body.addView(note, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            sectionLabel(activity, body, "PENDING");
            List<MemoryStore.Preference> pending = store.pendingPreferences();
            if (pending.isEmpty()) {
                addEmpty(activity, body, "NO PENDING QUESTIONS");
            } else {
                for (final MemoryStore.Preference preference : pending) {
                    TextView meta = label(activity,
                            preference.attribute.toUpperCase(Locale.ROOT) + "  ·  "
                                    + Math.round(preference.confidence * 100) + "%",
                            9, Fonts.bold(), activity.getColor(R.color.accent));
                    meta.setLetterSpacing(0.14f);
                    meta.setPadding(0, dp(activity, 12), 0, 0);
                    body.addView(meta, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
                    TextView question = label(activity,
                            preference.question == null || preference.question.isEmpty()
                                    ? preference.value : preference.question,
                            14, Fonts.regular(), activity.getColor(R.color.ink));
                    question.setLineSpacing(0f, 1.35f);
                    question.setPadding(0, dp(activity, 4), 0, 0);
                    body.addView(question, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
                    TextView value = label(activity, "REMEMBER: " + preference.value, 10,
                            Fonts.regular(), activity.getColor(R.color.ink_soft));
                    value.setLineSpacing(0f, 1.3f);
                    value.setPadding(0, dp(activity, 4), 0, 0);
                    body.addView(value, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
                    if (!preference.evidence.isEmpty()) {
                        TextView evidence = label(activity, "WHY: " + preference.evidence, 10,
                                Fonts.regular(), activity.getColor(R.color.muted));
                        evidence.setPadding(0, dp(activity, 4), 0, 0);
                        body.addView(evidence, new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT));
                    }

                    LinearLayout actions = row(activity);
                    actions.setGravity(Gravity.CENTER_VERTICAL);
                    actions.setPadding(0, dp(activity, 6), 0, 0);
                    actions.addView(proactiveAction(activity, "REMEMBER", true, () -> {
                        store.setPreferenceStatus(preference.id, "confirmed");
                        prefs.edit().remove("pref_active").apply();
                        String content = preference.attribute == null
                                || preference.attribute.isEmpty()
                                ? preference.value
                                : preference.attribute + "：" + preference.value;
                        new Thread(() -> memory.add(content, "preference",
                                "user", "asked", "proactive"), "preference-add").start();
                        render[0].run();
                    }), new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    actions.addView(proactiveAction(activity, "NOT QUITE", false, () -> {
                        store.setPreferenceStatus(preference.id, "rejected");
                        prefs.edit().remove("pref_active").apply();
                        render[0].run();
                    }), new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    actions.addView(proactiveAction(activity, "MUTE", false, () -> {
                        store.mutePreferenceAttribute(preference.attribute);
                        java.util.Set<String> muted = new java.util.HashSet<>(
                                prefs.getStringSet("pref_muted_attributes",
                                        new java.util.HashSet<>()));
                        muted.add(preference.attribute.toLowerCase(Locale.ROOT));
                        prefs.edit().putStringSet("pref_muted_attributes", muted).apply();
                        prefs.edit().remove("pref_active").apply();
                        render[0].run();
                    }), new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    body.addView(actions, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
                    View divider = line(activity);
                    LinearLayout.LayoutParams dividerParams = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1));
                    dividerParams.topMargin = dp(activity, 10);
                    body.addView(divider, dividerParams);
                }
            }

            sectionLabel(activity, body, "ANSWERS");
            List<MemoryStore.Preference> all = store.preferences();
            int answered = 0;
            for (MemoryStore.Preference preference : all) {
                if ("pending".equals(preference.status)) continue;
                TextView row = label(activity,
                        preference.status.toUpperCase(Locale.ROOT) + "  ·  "
                                + preference.attribute + "：" + preference.value,
                        11, Fonts.regular(), activity.getColor(R.color.ink_soft));
                row.setLineSpacing(0f, 1.3f);
                row.setPadding(0, dp(activity, 6), 0, 0);
                body.addView(row, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
                answered++;
            }
            if (answered == 0) addEmpty(activity, body, "NOTHING YET");

            sectionLabel(activity, body, "ACTIVITY");
            List<MemoryStore.Call> calls = memory.calls(30);
            if (calls.isEmpty()) {
                addEmpty(activity, body, "NO ACTIVITY");
            } else {
                SimpleDateFormat timeFormat = new SimpleDateFormat(
                        "MM-dd HH:mm", Locale.ENGLISH);
                for (MemoryStore.Call call : calls) {
                    TextView row = label(activity,
                            timeFormat.format(new Date(call.createdAt)) + "  "
                                    + call.action.toUpperCase(Locale.ROOT) + "  "
                                    + shortText(call.query, 70) + "\n"
                                    + shortText(call.detail, 120),
                            11, Fonts.regular(), activity.getColor(R.color.ink_soft));
                    row.setLineSpacing(0f, 1.3f);
                    row.setPadding(0, dp(activity, 8), 0, 0);
                    body.addView(row, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
                }
            }
        };
        render[0].run();
        return root;
    }

    private static TextView proactiveAction(Activity activity, String value,
                                             boolean primary, Runnable action) {
        TextView view = label(activity, value, 9, Fonts.bold(),
                activity.getColor(primary ? R.color.accent : R.color.muted));
        view.setLetterSpacing(0.14f);
        view.setPadding(0, dp(activity, 10), 0, dp(activity, 10));
        view.setClickable(true);
        PressMotion.attach(view);
        view.setOnClickListener(clicked -> action.run());
        return view;
    }

    /** The report log: every reply, report, approval, form and notice in one list. */
    public static View createReportLog(Activity activity, List<ReportEntry> entries,
                                       Runnable onBack) {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(activity.getColor(R.color.cream));
        root.setPadding(dp(activity, 10), 0, dp(activity, 10), 0);

        LinearLayout bar = row(activity);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(0, dp(activity, 16), 0, dp(activity, 12));
        TextView back = label(activity, "BACK", 10, Fonts.bold(), activity.getColor(R.color.muted));
        back.setLetterSpacing(0.18f);
        back.setGravity(Gravity.CENTER_VERTICAL);
        back.setMinHeight(dp(activity, 28));
        back.setClickable(true);
        PressMotion.attach(back);
        back.setOnClickListener(view -> onBack.run());
        bar.addView(back, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View spacer = new View(activity);
        bar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
        TextView title = label(activity, "REPORT LOG", 10, Fonts.bold(), activity.getColor(R.color.ink_soft));
        title.setLetterSpacing(0.16f);
        title.setGravity(Gravity.END);
        bar.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(line(activity), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1)));

        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(activity, 2), 0, dp(activity, 8));
        scroll.addView(list, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        if (entries == null || entries.isEmpty()) {
            addEmpty(activity, list, "NO REPORTS YET");
            return root;
        }
        for (ReportEntry entry : entries) {
            LinearLayout item = new LinearLayout(activity);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setPadding(0, dp(activity, 10), 0, dp(activity, 10));
            item.setClickable(true);
            item.setFocusable(true);
            PressMotion.attach(item);
            item.setOnClickListener(view -> {
                if (entry.open != null) entry.open.run();
            });

            LinearLayout meta = row(activity);
            meta.setGravity(Gravity.CENTER_VERTICAL);
            TextView type = label(activity, entry.type, 9, Fonts.bold(), activity.getColor(R.color.accent));
            type.setLetterSpacing(0.14f);
            meta.addView(type);
            if (!entry.status.isEmpty()) {
                TextView status = label(activity, entry.status, 9, Fonts.bold(),
                        activity.getColor("WAITING".equals(entry.status)
                                ? R.color.accent : R.color.muted));
                status.setLetterSpacing(0.12f);
                status.setPadding(dp(activity, 10), 0, 0, 0);
                meta.addView(status);
            }
            View spacer2 = new View(activity);
            meta.addView(spacer2, new LinearLayout.LayoutParams(0, 1, 1f));
            TextView time = label(activity, recordTime(entry.time), 9, Fonts.bold(), activity.getColor(R.color.muted));
            time.setLetterSpacing(0.06f);
            meta.addView(time);
            item.addView(meta);

            TextView headline = label(activity, entry.title, 16, Fonts.regular(), activity.getColor(R.color.ink));
            headline.setMaxLines(2);
            headline.setEllipsize(TextUtils.TruncateAt.END);
            headline.setPadding(0, dp(activity, 5), 0, 0);
            item.addView(headline);
            if (!entry.subtitle.isEmpty()) {
                TextView subtitle = label(activity, entry.subtitle, 11, Fonts.regular(), activity.getColor(R.color.ink_soft));
                subtitle.setMaxLines(3);
                subtitle.setEllipsize(TextUtils.TruncateAt.END);
                subtitle.setLineSpacing(0f, 1.3f);
                subtitle.setPadding(0, dp(activity, 4), 0, 0);
                item.addView(subtitle);
            }
            list.addView(item, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            list.addView(line(activity), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1)));
        }
        return root;
    }

    private static String recordTime(long millis) {
        if (millis <= 0L) return "";
        try {
            return Instant.ofEpochMilli(millis)
                    .atZone(ZoneId.systemDefault())
                    .format(RECORD_TIME)
                    .toUpperCase(Locale.ROOT);
        } catch (Exception ignored) {
            return "";
        }
    }

    private static TextView chip(Activity activity, String text) {
        TextView view = label(activity, text, 9,
                Fonts.bold(),
                activity.getColor(R.color.ink_soft));
        view.setLetterSpacing(0.06f);
        view.setMinHeight(dp(activity, 24));
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setClickable(true);
        PressMotion.attach(view);
        return view;
    }

    private static LinearLayout.LayoutParams chipParams(Activity activity, int margin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.leftMargin = dp(activity, margin);
        return params;
    }

    private static void choose(Activity activity, String title, String[] labels,
                               int selected, DialogInterface.OnClickListener listener) {
        new AlertDialog.Builder(activity)
                .setTitle(title)
                .setSingleChoiceItems(labels, selected, (dialog, which) -> {
                    listener.onClick(dialog, which);
                    dialog.dismiss();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static int indexOf(String[] values, String value) {
        for (int i = 0; i < values.length; i++) {
            if (values[i].equals(value)) return i;
        }
        return 0;
    }

    private static void toast(Activity activity, String text) {
        Toast.makeText(activity, text, Toast.LENGTH_SHORT).show();
    }

    private static String ledgerTitle(LedgerBook.Txn txn) {
        if ("income".equals(txn.kind) || "expense".equals(txn.kind)) {
            return LedgerBook.accountName(txn.categoryId);
        }
        if ("transfer".equals(txn.kind)) return "转账";
        if ("balance".equals(txn.kind)) return "余额调整";
        return "记录";
    }

    private static String ledgerMeta(LedgerBook.Txn txn) {
        if ("income".equals(txn.kind) || "expense".equals(txn.kind)) {
            return LedgerBook.accountName(txn.categoryId) + " · "
                    + LedgerBook.accountName(txn.accountId);
        }
        if ("transfer".equals(txn.kind)) {
            return LedgerBook.accountName(txn.accountId) + " → "
                    + LedgerBook.accountName(txn.toAccountId);
        }
        if ("balance".equals(txn.kind)) {
            return "调整余额 · " + LedgerBook.accountName(txn.accountId);
        }
        return "";
    }

    private static void reportSection(Activity activity, LinearLayout parent, String title) {
        TextView view = label(activity, title, 9,
                Fonts.bold(),
                activity.getColor(R.color.accent));
        view.setLetterSpacing(0.18f);
        view.setPadding(0, dp(activity, 18), 0, dp(activity, 4));
        parent.addView(view);
    }

    private static void reportGroup(Activity activity, LinearLayout parent, String title,
                                    List<LedgerBook.BalanceRow> rows,
                                    String totalLabel, double total) {
        TextView heading = label(activity, title, 10,
                Fonts.bold(),
                activity.getColor(R.color.ink_soft));
        heading.setLetterSpacing(0.08f);
        heading.setPadding(0, dp(activity, 8), 0, dp(activity, 2));
        parent.addView(heading);
        if (rows.isEmpty()) {
            reportLine(activity, parent, "—", "¥0.00", false);
        } else {
            for (LedgerBook.BalanceRow row : rows) {
                reportLine(activity, parent, row.name,
                        LedgerBook.currency(row.amount), false);
            }
        }
        reportLine(activity, parent, totalLabel, LedgerBook.currency(total), true);
    }

    private static void reportLine(Activity activity, LinearLayout parent, String name,
                                   String amount, boolean total) {
        LinearLayout line = row(activity);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(0, dp(activity, 5), 0, dp(activity, 5));
        TextView label = label(activity, name, total ? 11 : 10,
                total ? Fonts.bold() : Fonts.regular(),
                activity.getColor(total ? R.color.ink : R.color.ink_soft));
        line.addView(label, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView value = label(activity, amount, total ? 12 : 11,
                Fonts.bold(),
                activity.getColor(total ? R.color.ink : R.color.ink_soft));
        line.addView(value);
        parent.addView(line);
        parent.addView(line(activity), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1)));
    }

    private static String prettyDate(String iso) {
        try {
            return PRETTY_DATE.format(LocalDate.parse(iso)).toUpperCase(Locale.ROOT);
        } catch (Exception ignored) {
            return iso;
        }
    }

    private static LinearLayout row(Activity activity) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        return row;
    }

    private static View line(Activity activity) {
        View line = new View(activity);
        line.setBackgroundColor(activity.getColor(R.color.line));
        return line;
    }

    private static TextView label(Activity activity, String text, float size,
                                  Typeface typeface, int color) {
        TextView view = new TextView(activity);
        view.setText(text);
        view.setTextSize(size);
        view.setTypeface(typeface);
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        return view;
    }

    private static EditText edit(Activity activity, String hint, float size, int inputType) {
        EditText view = new EditText(activity);
        view.setHint(hint);
        view.setTextSize(size);
        view.setTextColor(activity.getColor(R.color.ink));
        view.setHintTextColor(activity.getColor(R.color.faint));
        view.setTypeface(Fonts.regular());
        view.setBackground(null);
        view.setInputType(inputType);
        view.setPadding(0, 0, 0, 0);
        view.setIncludeFontPadding(false);
        view.setImportantForAutofill(android.view.View.IMPORTANT_FOR_AUTOFILL_NO);
        return view;
    }

    private static TextView action(Activity activity, String text) {
        TextView view = label(activity, text, 11,
                Fonts.bold(),
                activity.getColor(R.color.accent));
        view.setLetterSpacing(0.16f);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setClickable(true);
        PressMotion.attach(view);
        return view;
    }

    private static void addEmpty(Activity activity, LinearLayout parent, String text) {
        TextView empty = label(activity, text, 10,
                Fonts.bold(),
                activity.getColor(R.color.muted));
        empty.setLetterSpacing(0.18f);
        empty.setPadding(0, dp(activity, 18), 0, 0);
        parent.addView(empty, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    static int dp(Activity activity, float value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }

    private static int sp(Activity activity, float value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().scaledDensity);
    }
}
