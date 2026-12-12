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

/** The four small flat pages: to-do, calendar, diary and money. */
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

    public static final class ChatEntry {
        public final String title;
        public final Runnable open;

        public ChatEntry(String title, Runnable open) {
            this.title = title;
            this.open = open;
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

    public static Page create(Activity activity, App app, Runnable onHome) {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(activity.getColor(R.color.cream));
        root.setPadding(dp(activity, 20), 0, dp(activity, 20), 0);

        Page page = new Page(root, onHome);
        LinearLayout bar = row(activity);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(0, dp(activity, 16), 0, dp(activity, 12));
        TextView back = label(activity, "BACK", 10, Fonts.bold(), activity.getColor(R.color.muted));
        back.setLetterSpacing(0.18f);
        back.setGravity(Gravity.CENTER_VERTICAL);
        back.setMinHeight(dp(activity, 28));
        back.setClickable(true);
        PressMotion.attach(back);
        back.setOnClickListener(view -> page.onBack.run());
        bar.addView(back, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View spacer = new View(activity);
        bar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
        TextView title = label(activity, titleFor(app), 10, Fonts.bold(), activity.getColor(R.color.ink_soft));
        title.setLetterSpacing(0.16f);
        title.setGravity(Gravity.END);
        bar.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView home = label(activity, "HOME", 10, Fonts.bold(), activity.getColor(R.color.accent));
        home.setLetterSpacing(0.16f);
        home.setGravity(Gravity.CENTER_VERTICAL);
        home.setMinHeight(dp(activity, 28));
        home.setClickable(true);
        PressMotion.attach(home);
        home.setPadding(dp(activity, 12), 0, 0, 0);
        home.setOnClickListener(view -> onHome.run());
        bar.addView(home, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(line(activity), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1)));

        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        root.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        switch (app) {
            case TODO:
                buildTodo(activity, content);
                break;
            case CALENDAR:
                buildCalendar(activity, content);
                break;
            case DIARY:
                buildDiary(activity, content);
                break;
            case LEDGER:
                buildLedger(activity, content, page);
                break;
        }
        return page;
    }

    private static String titleFor(App app) {
        switch (app) {
            case TODO: return "TODOLIST";
            case CALENDAR: return "CALENDAR";
            case DIARY: return "DIARY";
            default: return "MONEY";
        }
    }

    /** Full-height list of every agent conversation, one title per row. */
    public static View createChatHistory(Activity activity, List<ChatEntry> entries,
                                         Runnable onBack) {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(activity.getColor(R.color.cream));
        root.setPadding(dp(activity, 20), 0, dp(activity, 20), 0);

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
        TextView title = label(activity, "AGENT TRACE", 10, Fonts.bold(), activity.getColor(R.color.ink_soft));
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
        list.setPadding(0, dp(activity, 4), 0, 0);
        scroll.addView(list, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        if (entries == null || entries.isEmpty()) {
            addEmpty(activity, list, "NO TRACES");
            return root;
        }
        for (ChatEntry entry : entries) {
            String text = entry.title == null || entry.title.trim().isEmpty()
                    ? "CHAT" : entry.title.trim();
            TextView row = label(activity, text, 18,
                    Fonts.regular(),
                    activity.getColor(R.color.ink));
            row.setMaxLines(1);
            row.setEllipsize(TextUtils.TruncateAt.END);
            row.setPadding(0, dp(activity, 12), 0, dp(activity, 12));
            row.setClickable(true);
            PressMotion.attach(row);
            row.setOnClickListener(view -> entry.open.run());
            list.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            list.addView(line(activity), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1)));
        }
        return root;
    }

    /** A placeholder for the RAG memory store; intentionally empty for now. */
    public static View createDatabase(Activity activity, Runnable onBack) {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(activity.getColor(R.color.cream));
        root.setPadding(dp(activity, 20), 0, dp(activity, 20), 0);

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
        root.setPadding(dp(activity, 20), 0, dp(activity, 20), 0);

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

    /** PROACTIVE: curiosity settings, preference candidates and the timeline. */
    public static View createProactive(Activity activity, Runnable onBack) {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(activity.getColor(R.color.cream));
        root.setPadding(dp(activity, 20), 0, dp(activity, 20), 0);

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
        root.setPadding(dp(activity, 20), 0, dp(activity, 20), 0);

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

    private static void buildTodo(Activity activity, LinearLayout content) {
        MiniAppStore store = new MiniAppStore(activity);

        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(activity, 8), 0, 0);
        scroll.addView(list, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        content.addView(line(activity), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1)));
        LinearLayout input = row(activity);
        input.setGravity(Gravity.CENTER_VERTICAL);
        input.setPadding(0, dp(activity, 8), 0, dp(activity, 8));
        EditText field = edit(activity, "NEW TASK", 18,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        field.setSingleLine(true);
        field.setImeOptions(EditorInfo.IME_ACTION_DONE);
        input.addView(field, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView add = action(activity, "ADD");
        input.addView(add, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Runnable[] reload = new Runnable[1];
        Runnable submit = () -> {
            String text = field.getText().toString().trim();
            if (text.isEmpty()) return;
            store.addTodo(text);
            field.setText("");
            reload[0].run();
        };
        add.setOnClickListener(view -> submit.run());
        field.setOnEditorActionListener((view, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN)) {
                submit.run();
                return true;
            }
            return false;
        });

        reload[0] = () -> {
            list.removeAllViews();
            List<MiniAppStore.Todo> todos = store.todos();
            if (todos.isEmpty()) {
                addEmpty(activity, list, "NO TASKS");
                return;
            }
            for (MiniAppStore.Todo todo : todos) {
                LinearLayout item = row(activity);
                item.setGravity(Gravity.CENTER_VERTICAL);
                item.setPadding(0, dp(activity, 9), 0, dp(activity, 9));
                TextView mark = label(activity, todo.done ? "●" : "○", 19,
                        Fonts.regular(),
                        activity.getColor(R.color.accent));
                mark.setGravity(Gravity.CENTER);
                item.addView(mark, new LinearLayout.LayoutParams(dp(activity, 28),
                        ViewGroup.LayoutParams.WRAP_CONTENT));
                TextView text = label(activity, todo.text, 18,
                        Fonts.regular(),
                        activity.getColor(todo.done ? R.color.muted : R.color.ink));
                text.setMaxLines(2);
                text.setEllipsize(TextUtils.TruncateAt.END);
                if (todo.done) text.setPaintFlags(text.getPaintFlags()
                        | Paint.STRIKE_THRU_TEXT_FLAG);
                item.addView(text, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                TextView delete = label(activity, "×", 20,
                        Fonts.regular(),
                        activity.getColor(R.color.muted));
                delete.setGravity(Gravity.CENTER);
                delete.setClickable(true);
                PressMotion.attach(delete);
                delete.setOnClickListener(view -> {
                    store.removeTodo(todo.id);
                    reload[0].run();
                });
                item.addView(delete, new LinearLayout.LayoutParams(dp(activity, 28),
                        ViewGroup.LayoutParams.WRAP_CONTENT));
                item.setClickable(true);
                PressMotion.attach(item);
                item.setOnClickListener(view -> {
                    store.toggleTodo(todo.id);
                    reload[0].run();
                });
                list.addView(item, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                list.addView(line(activity), new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1)));
            }
        };
        reload[0].run();
    }

    private static void buildCalendar(Activity activity, LinearLayout content) {
        MiniAppStore store = new MiniAppStore(activity);
        YearMonth[] month = {YearMonth.now()};
        LocalDate[] selected = {LocalDate.now()};
        String[] recurrence = {"none"};
        Runnable[] rebuild = new Runnable[1];
        Runnable[] reload = new Runnable[1];

        LinearLayout monthBar = row(activity);
        monthBar.setGravity(Gravity.CENTER_VERTICAL);
        monthBar.setPadding(0, dp(activity, 8), 0, dp(activity, 2));
        TextView previous = label(activity, "‹", 24,
                Fonts.regular(),
                activity.getColor(R.color.accent));
        previous.setGravity(Gravity.CENTER);
        previous.setClickable(true);
        previous.setOnClickListener(view -> {
            month[0] = month[0].minusMonths(1);
            selected[0] = month[0].atDay(1);
            rebuild[0].run();
            reload[0].run();
        });
        monthBar.addView(previous, new LinearLayout.LayoutParams(dp(activity, 34),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView monthLabel = label(activity, "", 15,
                Fonts.bold(),
                activity.getColor(R.color.ink));
        monthLabel.setGravity(Gravity.CENTER);
        monthBar.addView(monthLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView next = label(activity, "›", 24,
                Fonts.regular(),
                activity.getColor(R.color.accent));
        next.setGravity(Gravity.CENTER);
        next.setClickable(true);
        next.setOnClickListener(view -> {
            month[0] = month[0].plusMonths(1);
            selected[0] = month[0].atDay(1);
            rebuild[0].run();
            reload[0].run();
        });
        monthBar.addView(next, new LinearLayout.LayoutParams(dp(activity, 34),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(monthBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout weekdays = row(activity);
        String[] names = {"M", "T", "W", "T", "F", "S", "S"};
        for (String name : names) {
            TextView day = label(activity, name, 9,
                    Fonts.bold(),
                    activity.getColor(R.color.muted));
            day.setGravity(Gravity.CENTER);
            day.setLetterSpacing(0.12f);
            weekdays.addView(day, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        content.addView(weekdays, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout grid = new LinearLayout(activity);
        grid.setOrientation(LinearLayout.VERTICAL);
        content.addView(grid, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView holidaysView = label(activity, "", 9,
                Fonts.bold(),
                activity.getColor(R.color.ink_soft));
        holidaysView.setLetterSpacing(0.04f);
        holidaysView.setLineSpacing(0f, 1.35f);
        holidaysView.setMaxLines(3);
        holidaysView.setEllipsize(TextUtils.TruncateAt.END);
        holidaysView.setPadding(0, dp(activity, 3), 0, dp(activity, 1));
        holidaysView.setVisibility(View.GONE);
        content.addView(holidaysView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView eventsLabel = label(activity, "EVENTS", 9,
                Fonts.bold(),
                activity.getColor(R.color.muted));
        eventsLabel.setLetterSpacing(0.18f);
        eventsLabel.setPadding(0, dp(activity, 8), 0, dp(activity, 2));
        content.addView(eventsLabel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView eventScroll = new ScrollView(activity);
        eventScroll.setVerticalScrollBarEnabled(false);
        LinearLayout eventList = new LinearLayout(activity);
        eventList.setOrientation(LinearLayout.VERTICAL);
        eventScroll.addView(eventList, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(eventScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        content.addView(line(activity), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1)));

        LinearLayout repeatRow = row(activity);
        repeatRow.setGravity(Gravity.CENTER_VERTICAL);
        repeatRow.setPadding(0, dp(activity, 6), 0, dp(activity, 2));
        TextView repeatView = chip(activity, "重复: 不重复");
        repeatRow.addView(repeatView);
        EditText until = edit(activity, "结束日期(可选)", 10, InputType.TYPE_CLASS_TEXT);
        until.setSingleLine(true);
        until.setVisibility(View.GONE);
        LinearLayout.LayoutParams untilParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        untilParams.leftMargin = dp(activity, 12);
        repeatRow.addView(until, untilParams);
        content.addView(repeatRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final String[] repeatValues = {"none", "daily", "weekly", "monthly", "yearly"};
        final String[] repeatLabels = {"不重复", "每天", "每周", "每月", "每年"};
        Runnable updateRepeat = () -> {
            String label = ChinaHolidays.recurrenceLabel(recurrence[0]);
            repeatView.setText("重复: " + (label.isEmpty() ? "不重复" : label));
            boolean repeating = !"none".equals(recurrence[0]);
            until.setVisibility(repeating ? View.VISIBLE : View.GONE);
            if (!repeating) until.setText("");
        };
        repeatView.setOnClickListener(view -> choose(activity, "重复", repeatLabels,
                indexOf(repeatValues, recurrence[0]), (dialog, which) -> {
                    recurrence[0] = repeatValues[which];
                    updateRepeat.run();
                }));
        updateRepeat.run();

        LinearLayout input = row(activity);
        input.setGravity(Gravity.CENTER_VERTICAL);
        input.setPadding(0, dp(activity, 8), 0, dp(activity, 8));
        EditText title = edit(activity, "EVENT", 16,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        title.setSingleLine(true);
        title.setImeOptions(EditorInfo.IME_ACTION_DONE);
        input.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        EditText time = edit(activity, "HH:MM", 12, InputType.TYPE_CLASS_TEXT);
        time.setSingleLine(true);
        time.setGravity(Gravity.CENTER);
        input.addView(time, new LinearLayout.LayoutParams(dp(activity, 56),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView add = action(activity, "ADD");
        input.addView(add, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Runnable[] submit = new Runnable[1];
        submit[0] = () -> {
            String text = title.getText().toString().trim();
            if (text.isEmpty()) return;
            String untilText = until.getText().toString().trim();
            if ("none".equals(recurrence[0])) {
                untilText = "";
            } else if (!untilText.isEmpty()) {
                try {
                    LocalDate end = LocalDate.parse(untilText);
                    if (end.isBefore(selected[0])) {
                        toast(activity, "结束日期不能早于开始日期");
                        return;
                    }
                } catch (Exception error) {
                    toast(activity, "结束日期格式应为 YYYY-MM-DD");
                    return;
                }
            }
            store.addCalendarEvent(selected[0].toString(),
                    time.getText().toString().trim(), text, "",
                    recurrence[0], untilText);
            title.setText("");
            time.setText("");
            until.setText("");
            recurrence[0] = "none";
            updateRepeat.run();
            rebuild[0].run();
            reload[0].run();
        };
        add.setOnClickListener(view -> submit[0].run());
        title.setOnEditorActionListener((view, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN)) {
                submit[0].run();
                return true;
            }
            return false;
        });

        rebuild[0] = () -> {
            monthLabel.setText(MONTH.format(month[0]).toUpperCase(Locale.ROOT));
            Map<String, ChinaHolidays.Holiday> holidays =
                    ChinaHolidays.get(activity, month[0].getYear());
            String holidaySummary = ChinaHolidays.monthSummary(activity, month[0]);
            if (holidaySummary.isEmpty()) {
                holidaysView.setVisibility(View.GONE);
            } else {
                holidaysView.setText("HOLIDAYS  ·  " + holidaySummary);
                holidaysView.setVisibility(View.VISIBLE);
            }
            ChinaHolidays.ensure(activity, month[0].getYear(),
                    () -> activity.runOnUiThread(() -> {
                        if (rebuild[0] != null) {
                            rebuild[0].run();
                            reload[0].run();
                        }
                    }));
            grid.removeAllViews();
            int leading = month[0].atDay(1).getDayOfWeek().getValue() - 1;
            int days = month[0].lengthOfMonth();
            int rows = (leading + days + 6) / 7;
            for (int r = 0; r < rows; r++) {
                LinearLayout row = row(activity);
                for (int c = 0; c < 7; c++) {
                    int number = r * 7 + c - leading + 1;
                    TextView cell = label(activity, "", 12,
                            Fonts.regular(),
                            activity.getColor(R.color.ink));
                    cell.setGravity(Gravity.CENTER);
                    cell.setMinHeight(dp(activity, 33));
                    cell.setLayoutParams(new LinearLayout.LayoutParams(
                            0, dp(activity, 33), 1f));
                    if (number >= 1 && number <= days) {
                        LocalDate date = month[0].atDay(number);
                        ChinaHolidays.Holiday holiday = holidays.get(date.toString());
                        boolean hasEvents = !store.eventsOn(date.toString()).isEmpty();
                        SpannableStringBuilder cellText =
                                new SpannableStringBuilder(String.valueOf(number));
                        if (hasEvents) cellText.append("·");
                        if (holiday != null) {
                            int markStart = cellText.length() + 1;
                            cellText.append(" ").append(holiday.holiday ? "休" : "班");
                            cellText.setSpan(new RelativeSizeSpan(0.58f),
                                    markStart, cellText.length(),
                                    SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE);
                            cellText.setSpan(new ForegroundColorSpan(activity.getColor(
                                            holiday.holiday ? R.color.accent : R.color.muted)),
                                    markStart, cellText.length(),
                                    SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE);
                        }
                        cell.setText(cellText);
                        boolean isSelected = date.equals(selected[0]);
                        if (isSelected) {
                            cell.setTextColor(activity.getColor(R.color.accent));
                            cell.setTypeface(Fonts.bold());
                        } else if (holiday != null && holiday.holiday) {
                            cell.setTextColor(activity.getColor(R.color.accent));
                        } else if (hasEvents) {
                            cell.setTextColor(activity.getColor(R.color.accent));
                        } else if (holiday != null) {
                            cell.setTextColor(activity.getColor(R.color.ink_soft));
                        }
                        cell.setClickable(true);
                        cell.setOnClickListener(view -> {
                            selected[0] = date;
                            rebuild[0].run();
                            reload[0].run();
                        });
                    }
                    row.addView(cell);
                }
                grid.addView(row, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
        };
        reload[0] = () -> {
            eventsLabel.setText("EVENTS  ·  " + PRETTY_DATE.format(selected[0])
                    .toUpperCase(Locale.ROOT));
            eventList.removeAllViews();
            ChinaHolidays.Holiday holiday = ChinaHolidays.day(activity, selected[0]);
            if (holiday != null) {
                LinearLayout item = row(activity);
                item.setGravity(Gravity.CENTER_VERTICAL);
                item.setPadding(0, dp(activity, 8), 0, dp(activity, 8));
                TextView when = label(activity, holiday.holiday ? "休" : "班",
                        10, Fonts.bold(),
                        activity.getColor(holiday.holiday ? R.color.accent : R.color.muted));
                when.setGravity(Gravity.CENTER_VERTICAL);
                item.addView(when, new LinearLayout.LayoutParams(dp(activity, 46),
                        ViewGroup.LayoutParams.WRAP_CONTENT));
                LinearLayout body = new LinearLayout(activity);
                body.setOrientation(LinearLayout.VERTICAL);
                TextView text = label(activity, holiday.name, 15,
                        Fonts.regular(),
                        activity.getColor(R.color.ink));
                text.setMaxLines(2);
                text.setEllipsize(TextUtils.TruncateAt.END);
                body.addView(text);
                String metaText = holiday.holiday
                        ? "法定假期"
                        : "调休上班" + (holiday.target.isEmpty() ? "" : " · " + holiday.target);
                TextView meta = label(activity, metaText, 9,
                        Fonts.bold(),
                        activity.getColor(R.color.muted));
                meta.setPadding(0, dp(activity, 2), 0, 0);
                body.addView(meta);
                item.addView(body, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                eventList.addView(item, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                eventList.addView(line(activity), new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1)));
            }
            List<MiniAppStore.CalendarEvent> events = store.eventsOn(selected[0].toString());
            if (events.isEmpty()) {
                if (holiday == null) addEmpty(activity, eventList, "NO EVENTS");
                return;
            }
            for (MiniAppStore.CalendarEvent event : events) {
                LinearLayout item = row(activity);
                item.setGravity(Gravity.CENTER_VERTICAL);
                item.setPadding(0, dp(activity, 8), 0, dp(activity, 8));
                TextView when = label(activity, event.time.isEmpty() ? "—" : event.time,
                        10, Fonts.bold(),
                        activity.getColor(R.color.accent));
                when.setGravity(Gravity.CENTER_VERTICAL);
                item.addView(when, new LinearLayout.LayoutParams(dp(activity, 46),
                        ViewGroup.LayoutParams.WRAP_CONTENT));
                LinearLayout body = new LinearLayout(activity);
                body.setOrientation(LinearLayout.VERTICAL);
                TextView text = label(activity, event.title, 15,
                        Fonts.regular(),
                        activity.getColor(R.color.ink));
                text.setMaxLines(2);
                text.setEllipsize(TextUtils.TruncateAt.END);
                body.addView(text);
                String repeat = ChinaHolidays.recurrenceLabel(event.recurrence);
                if (!repeat.isEmpty()) {
                    StringBuilder metaText = new StringBuilder(repeat);
                    if (!event.until.isEmpty()) metaText.append(" · 至 ").append(event.until);
                    if (!event.date.equals(selected[0].toString())) {
                        metaText.append(" · 自 ").append(event.date);
                    }
                    TextView meta = label(activity, metaText.toString(), 9,
                            Fonts.bold(),
                            activity.getColor(R.color.muted));
                    meta.setPadding(0, dp(activity, 2), 0, 0);
                    body.addView(meta);
                }
                item.addView(body, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                TextView delete = label(activity, "×", 18,
                        Fonts.regular(),
                        activity.getColor(R.color.muted));
                delete.setGravity(Gravity.CENTER);
                delete.setClickable(true);
                delete.setOnClickListener(view -> {
                    store.removeCalendarEvent(event.id);
                    rebuild[0].run();
                    reload[0].run();
                });
                item.addView(delete, new LinearLayout.LayoutParams(dp(activity, 26),
                        ViewGroup.LayoutParams.WRAP_CONTENT));
                eventList.addView(item, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                eventList.addView(line(activity), new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1)));
            }
        };
        rebuild[0].run();
        reload[0].run();
    }

    private static void buildDiary(Activity activity, LinearLayout content) {
        MiniAppStore store = new MiniAppStore(activity);
        List<String> pendingImages = new ArrayList<>();

        ScrollView scroll = new ScrollView(activity);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout feed = new LinearLayout(activity);
        feed.setOrientation(LinearLayout.VERTICAL);
        feed.setPadding(0, dp(activity, 6), 0, 0);
        scroll.addView(feed, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        content.addView(line(activity), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1)));
        EditText title = edit(activity, "TITLE", 16,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        title.setSingleLine(true);
        content.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        EditText body = edit(activity, "WRITE… 支持 Markdown", 14,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                        | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        body.setGravity(Gravity.TOP | Gravity.START);
        body.setMinLines(2);
        body.setMaxLines(4);
        body.setPadding(0, dp(activity, 4), 0, dp(activity, 4));
        content.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        HorizontalScrollView previewScroll = new HorizontalScrollView(activity);
        previewScroll.setHorizontalScrollBarEnabled(false);
        previewScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout preview = new LinearLayout(activity);
        preview.setOrientation(LinearLayout.HORIZONTAL);
        preview.setPadding(0, dp(activity, 4), 0, dp(activity, 4));
        previewScroll.addView(preview, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        previewScroll.setVisibility(View.GONE);
        content.addView(previewScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout saveRow = row(activity);
        saveRow.setGravity(Gravity.CENTER_VERTICAL);
        saveRow.setPadding(0, dp(activity, 2), 0, dp(activity, 8));
        TextView imageAction = action(activity, "IMAGE");
        imageAction.setMinHeight(dp(activity, 32));
        saveRow.addView(imageAction, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View saveSpacer = new View(activity);
        saveRow.addView(saveSpacer, new LinearLayout.LayoutParams(0, 1, 1f));
        TextView save = action(activity, "SAVE");
        save.setMinHeight(dp(activity, 32));
        saveRow.addView(save, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(saveRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Runnable[] reload = new Runnable[1];
        Runnable[] updatePreview = new Runnable[1];
        updatePreview[0] = () -> {
            preview.removeAllViews();
            if (pendingImages.isEmpty()) {
                previewScroll.setVisibility(View.GONE);
                return;
            }
            previewScroll.setVisibility(View.VISIBLE);
            for (String path : new ArrayList<>(pendingImages)) {
                ImageView image = new ImageView(activity);
                Bitmap bitmap = decodeDiaryImage(path, dp(activity, 72), dp(activity, 72));
                if (bitmap != null) image.setImageBitmap(bitmap);
                image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                image.setContentDescription("移除图片");
                image.setClickable(true);
                image.setOnClickListener(view -> {
                    pendingImages.remove(path);
                    updatePreview[0].run();
                });
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                        dp(activity, 72), dp(activity, 72));
                params.rightMargin = dp(activity, 8);
                preview.addView(image, params);
            }
        };
        imageAction.setOnClickListener(view -> DiaryImages.pick(activity, paths -> {
            if (paths == null || paths.isEmpty()) return;
            pendingImages.addAll(paths);
            updatePreview[0].run();
        }));

        Runnable submit = () -> {
            String t = title.getText().toString().trim();
            String b = body.getText().toString().trim();
            if (t.isEmpty() && b.isEmpty() && pendingImages.isEmpty()) return;
            store.addDiary(MiniAppStore.today(), t, b, new ArrayList<>(pendingImages));
            title.setText("");
            body.setText("");
            pendingImages.clear();
            updatePreview[0].run();
            reload[0].run();
        };
        save.setOnClickListener(view -> submit.run());

        reload[0] = () -> {
            feed.removeAllViews();
            List<MiniAppStore.DiaryEntry> entries = store.diary();
            if (entries.isEmpty()) {
                addEmpty(activity, feed, "NO ENTRIES");
                return;
            }
            int bodyWidth = activity.getResources().getDisplayMetrics().widthPixels
                    - dp(activity, 40);
            for (MiniAppStore.DiaryEntry entry : entries) {
                LinearLayout item = new LinearLayout(activity);
                item.setOrientation(LinearLayout.VERTICAL);
                item.setPadding(0, dp(activity, 10), 0, dp(activity, 10));
                LinearLayout header = row(activity);
                header.setGravity(Gravity.CENTER_VERTICAL);
                TextView date = label(activity, prettyDate(entry.date), 9,
                        Fonts.bold(),
                        activity.getColor(R.color.accent));
                date.setLetterSpacing(0.14f);
                header.addView(date, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                TextView delete = label(activity, "×", 18,
                        Fonts.regular(),
                        activity.getColor(R.color.muted));
                delete.setGravity(Gravity.CENTER);
                delete.setClickable(true);
                delete.setOnClickListener(view -> {
                    store.removeDiary(entry.id);
                    reload[0].run();
                });
                header.addView(delete, new LinearLayout.LayoutParams(dp(activity, 24),
                        ViewGroup.LayoutParams.WRAP_CONTENT));
                item.addView(header, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                TextView titleView = label(activity, entry.title, 20,
                        Fonts.bold(),
                        activity.getColor(R.color.ink));
                titleView.setPadding(0, dp(activity, 4), 0, dp(activity, 2));
                item.addView(titleView, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                if (!entry.body.isEmpty()) {
                    TextView bodyView = new TextView(activity);
                    bodyView.setTextSize(14);
                    bodyView.setTextColor(activity.getColor(R.color.ink_soft));
                    bodyView.setLineSpacing(0f, 1.25f);
                    bodyView.setIncludeFontPadding(false);
                    MarkdownRenderer.setMarkdown(bodyView, entry.body);
                    item.addView(bodyView, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
                }
                for (String path : entry.images) {
                    Bitmap bitmap = decodeDiaryImage(path, bodyWidth, dp(activity, 320));
                    if (bitmap == null) continue;
                    ImageView image = new ImageView(activity);
                    image.setAdjustViewBounds(true);
                    image.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    image.setMaxHeight(dp(activity, 320));
                    image.setImageBitmap(bitmap);
                    image.setPadding(0, dp(activity, 8), 0, 0);
                    item.addView(image, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
                }
                feed.addView(item, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                feed.addView(line(activity), new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1)));
            }
        };
        reload[0].run();
    }

    private static Bitmap decodeDiaryImage(String path, int maxWidth, int maxHeight) {
        if (path == null || path.isEmpty()) return null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        int sample = 1;
        while (bounds.outWidth / (sample * 2) >= maxWidth
                || bounds.outHeight / (sample * 2) >= maxHeight) {
            sample *= 2;
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sample;
        Bitmap bitmap = BitmapFactory.decodeFile(path, options);
        if (bitmap == null) return null;
        try {
            android.media.ExifInterface exif = new android.media.ExifInterface(path);
            int orientation = exif.getAttributeInt(
                    android.media.ExifInterface.TAG_ORIENTATION,
                    android.media.ExifInterface.ORIENTATION_NORMAL);
            if (orientation == android.media.ExifInterface.ORIENTATION_NORMAL) {
                return bitmap;
            }
            android.graphics.Matrix matrix = new android.graphics.Matrix();
            if (orientation == android.media.ExifInterface.ORIENTATION_ROTATE_90) {
                matrix.postRotate(90);
            } else if (orientation == android.media.ExifInterface.ORIENTATION_ROTATE_180) {
                matrix.postRotate(180);
            } else if (orientation == android.media.ExifInterface.ORIENTATION_ROTATE_270) {
                matrix.postRotate(270);
            } else if (orientation == android.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL) {
                matrix.postScale(-1f, 1f);
            } else if (orientation == android.media.ExifInterface.ORIENTATION_FLIP_VERTICAL) {
                matrix.postScale(1f, -1f);
            }
            Bitmap rotated = Bitmap.createBitmap(bitmap, 0, 0,
                    bitmap.getWidth(), bitmap.getHeight(), matrix, true);
            if (rotated != bitmap) bitmap.recycle();
            return rotated;
        } catch (Exception ignored) {
            return bitmap;
        }
    }

    private static void buildLedger(Activity activity, LinearLayout content, Page page) {
        LedgerBook book = new LedgerBook(activity);
        boolean[] reportsOpen = {false};
        YearMonth[] reportMonth = {YearMonth.now()};
        String[] kind = {"expense"};
        String[] accountId = {"cash"};
        String[] toAccountId = {"bank"};
        String[] categoryId = {"other_expense"};

        FrameLayout host = new FrameLayout(activity);
        content.addView(host, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout ledger = new LinearLayout(activity);
        ledger.setOrientation(LinearLayout.VERTICAL);
        LinearLayout reports = new LinearLayout(activity);
        reports.setOrientation(LinearLayout.VERTICAL);
        reports.setVisibility(View.GONE);
        host.addView(ledger, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        host.addView(reports, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Overview: net worth, assets, liabilities, reports link.
        LinearLayout summary = new LinearLayout(activity);
        summary.setOrientation(LinearLayout.VERTICAL);
        summary.setPadding(0, dp(activity, 10), 0, dp(activity, 10));
        TextView netLabel = label(activity, "NET WORTH", 9,
                Fonts.bold(),
                activity.getColor(R.color.muted));
        netLabel.setLetterSpacing(0.18f);
        summary.addView(netLabel);
        TextView netValue = label(activity, "¥0.00", 32,
                Fonts.bold(),
                activity.getColor(R.color.ink));
        summary.addView(netValue);
        LinearLayout totals = row(activity);
        TextView assetsValue = label(activity, "ASSETS  ¥0.00", 10,
                Fonts.bold(),
                activity.getColor(R.color.ink_soft));
        TextView debtValue = label(activity, "LIABILITIES  ¥0.00", 10,
                Fonts.bold(),
                activity.getColor(R.color.accent));
        totals.addView(assetsValue, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        totals.addView(debtValue, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        summary.addView(totals);
        LinearLayout links = row(activity);
        links.setGravity(Gravity.CENTER_VERTICAL);
        View linkSpacer = new View(activity);
        links.addView(linkSpacer, new LinearLayout.LayoutParams(0, 1, 1f));
        TextView reportsLink = action(activity, "REPORTS →");
        links.addView(reportsLink, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        summary.addView(links);
        ledger.addView(summary, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        ledger.addView(line(activity), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1)));

        ScrollView listScroll = new ScrollView(activity);
        listScroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        listScroll.addView(list, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        ledger.addView(listScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        ledger.addView(line(activity), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1)));

        // Add form: type, category, account, amount, note.
        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(0, dp(activity, 8), 0, dp(activity, 8));
        LinearLayout chips = row(activity);
        chips.setGravity(Gravity.CENTER_VERTICAL);
        TextView typeView = chip(activity, "EXPENSE");
        TextView categoryView = chip(activity, "类别: 其他支出");
        TextView accountView = chip(activity, "付款: 现金");
        TextView toView = chip(activity, "到: 银行卡");
        chips.addView(typeView);
        chips.addView(categoryView, chipParams(activity, 10));
        chips.addView(accountView, chipParams(activity, 10));
        chips.addView(toView, chipParams(activity, 10));
        form.addView(chips);
        LinearLayout amountRow = row(activity);
        amountRow.setGravity(Gravity.CENTER_VERTICAL);
        amountRow.setPadding(0, dp(activity, 8), 0, 0);
        EditText amount = edit(activity, "0.00", 18,
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        amount.setSingleLine(true);
        amountRow.addView(amount, new LinearLayout.LayoutParams(dp(activity, 90),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        EditText note = edit(activity, "NOTE", 14, InputType.TYPE_CLASS_TEXT);
        note.setSingleLine(true);
        amountRow.addView(note, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView add = action(activity, "ADD");
        add.setMinHeight(dp(activity, 32));
        amountRow.addView(add, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        form.addView(amountRow);
        ledger.addView(form, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Runnable[] reload = new Runnable[1];
        Runnable[] renderReports = new Runnable[1];

        Runnable showLedger = () -> {
            reportsOpen[0] = false;
            ledger.setVisibility(View.VISIBLE);
            reports.setVisibility(View.GONE);
        };
        Runnable showReports = () -> {
            reportsOpen[0] = true;
            ledger.setVisibility(View.GONE);
            reports.setVisibility(View.VISIBLE);
            renderReports[0].run();
        };
        page.onBack = () -> {
            if (reportsOpen[0]) showLedger.run();
        };

        Runnable updateForm = () -> {
            String k = kind[0];
            typeView.setText(k.toUpperCase(Locale.ROOT));
            if ("income".equals(k)) {
                categoryView.setVisibility(View.VISIBLE);
                toView.setVisibility(View.GONE);
                categoryView.setText("类别: " + LedgerBook.accountName(categoryId[0]));
                accountView.setText("收款: " + LedgerBook.accountName(accountId[0]));
                amount.setHint("0.00");
            } else if ("transfer".equals(k)) {
                categoryView.setVisibility(View.GONE);
                toView.setVisibility(View.VISIBLE);
                accountView.setText("从: " + LedgerBook.accountName(accountId[0]));
                toView.setText("到: " + LedgerBook.accountName(toAccountId[0]));
                amount.setHint("0.00");
            } else if ("balance".equals(k)) {
                categoryView.setVisibility(View.GONE);
                toView.setVisibility(View.GONE);
                accountView.setText("账户: " + LedgerBook.accountName(accountId[0]));
                amount.setHint("目标余额");
            } else {
                categoryView.setVisibility(View.VISIBLE);
                toView.setVisibility(View.GONE);
                categoryView.setText("类别: " + LedgerBook.accountName(categoryId[0]));
                accountView.setText("付款: " + LedgerBook.accountName(accountId[0]));
                amount.setHint("0.00");
            }
        };
        updateForm.run();

        typeView.setOnClickListener(view -> {
            final String[] values = {"expense", "income", "transfer", "balance"};
            final String[] labels = {"支出", "收入", "转账", "调整余额"};
            choose(activity, "类型", labels, indexOf(values, kind[0]), (dialog, which) -> {
                kind[0] = values[which];
                if ("income".equals(kind[0])) {
                    LedgerBook.Account category = LedgerBook.account(categoryId[0]);
                    if (category == null || !category.isIncome()) categoryId[0] = "other_income";
                } else if ("expense".equals(kind[0])) {
                    LedgerBook.Account category = LedgerBook.account(categoryId[0]);
                    if (category == null || !category.isExpense()) categoryId[0] = "other_expense";
                }
                updateForm.run();
            });
        });

        accountView.setOnClickListener(view -> {
            List<LedgerBook.Account> accounts = LedgerBook.moneyAccounts();
            String[] names = new String[accounts.size()];
            int selected = 0;
            for (int i = 0; i < accounts.size(); i++) {
                names[i] = accounts.get(i).name;
                if (accounts.get(i).id.equals(accountId[0])) selected = i;
            }
            choose(activity, "账户", names, selected, (dialog, which) -> {
                accountId[0] = accounts.get(which).id;
                updateForm.run();
            });
        });

        toView.setOnClickListener(view -> {
            List<LedgerBook.Account> accounts = LedgerBook.moneyAccounts();
            String[] names = new String[accounts.size()];
            int selected = 0;
            for (int i = 0; i < accounts.size(); i++) {
                names[i] = accounts.get(i).name;
                if (accounts.get(i).id.equals(toAccountId[0])) selected = i;
            }
            choose(activity, "目标账户", names, selected, (dialog, which) -> {
                toAccountId[0] = accounts.get(which).id;
                updateForm.run();
            });
        });

        categoryView.setOnClickListener(view -> {
            boolean income = "income".equals(kind[0]);
            List<LedgerBook.Account> categories = LedgerBook.accountsOf(
                    income ? LedgerBook.INCOME : LedgerBook.EXPENSE);
            String[] names = new String[categories.size()];
            int selected = 0;
            for (int i = 0; i < categories.size(); i++) {
                names[i] = categories.get(i).name;
                if (categories.get(i).id.equals(categoryId[0])) selected = i;
            }
            choose(activity, "类别", names, selected, (dialog, which) -> {
                categoryId[0] = categories.get(which).id;
                updateForm.run();
            });
        });

        reportsLink.setOnClickListener(view -> showReports.run());

        add.setOnClickListener(view -> {
            double value;
            try {
                value = Double.parseDouble(amount.getText().toString().trim());
            } catch (NumberFormatException error) {
                toast(activity, "金额格式不对");
                return;
            }
            String text = note.getText().toString().trim();
            LedgerBook.Txn txn;
            if ("income".equals(kind[0])) {
                if (value <= 0) {
                    toast(activity, "金额必须大于 0");
                    return;
                }
                txn = book.addIncome(LedgerBook.today(), value, text,
                        accountId[0], categoryId[0]);
            } else if ("transfer".equals(kind[0])) {
                if (value <= 0) {
                    toast(activity, "金额必须大于 0");
                    return;
                }
                txn = book.addTransfer(LedgerBook.today(), value, text,
                        accountId[0], toAccountId[0]);
            } else if ("balance".equals(kind[0])) {
                txn = book.setBalance(LedgerBook.today(), value, text, accountId[0]);
            } else {
                if (value <= 0) {
                    toast(activity, "金额必须大于 0");
                    return;
                }
                txn = book.addExpense(LedgerBook.today(), value, text,
                        accountId[0], categoryId[0]);
            }
            if (txn == null) {
                toast(activity, "无法记账，检查金额、账户，或余额已经相同");
                return;
            }
            amount.setText("");
            note.setText("");
            reload[0].run();
        });

        reload[0] = () -> {
            netValue.setText(LedgerBook.currency(book.netWorth()));
            assetsValue.setText("ASSETS  " + LedgerBook.currency(book.totalAssets()));
            debtValue.setText("LIABILITIES  " + LedgerBook.currency(book.totalLiabilities()));
            list.removeAllViews();
            List<LedgerBook.Txn> txns = book.transactions();
            if (txns.isEmpty()) {
                addEmpty(activity, list, "NO RECORDS");
                return;
            }
            int count = Math.min(120, txns.size());
            for (int i = 0; i < count; i++) {
                LedgerBook.Txn txn = txns.get(i);
                LinearLayout item = row(activity);
                item.setGravity(Gravity.CENTER_VERTICAL);
                item.setPadding(0, dp(activity, 8), 0, dp(activity, 8));
                TextView date = label(activity, prettyDate(txn.date), 9,
                        Fonts.bold(),
                        activity.getColor(R.color.muted));
                item.addView(date, new LinearLayout.LayoutParams(dp(activity, 88),
                        ViewGroup.LayoutParams.WRAP_CONTENT));
                LinearLayout body = new LinearLayout(activity);
                body.setOrientation(LinearLayout.VERTICAL);
                TextView title = label(activity,
                        txn.note.isEmpty() ? ledgerTitle(txn) : txn.note, 14,
                        Fonts.regular(),
                        activity.getColor(R.color.ink));
                title.setMaxLines(1);
                title.setEllipsize(TextUtils.TruncateAt.END);
                body.addView(title);
                TextView meta = label(activity, ledgerMeta(txn), 9,
                        Fonts.bold(),
                        activity.getColor(R.color.muted));
                meta.setLetterSpacing(0.04f);
                meta.setPadding(0, dp(activity, 2), 0, 0);
                body.addView(meta);
                item.addView(body, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                boolean outflow = "expense".equals(txn.kind);
                boolean inflow = "income".equals(txn.kind);
                String sign = outflow ? "−" : inflow ? "+" : "→";
                if ("balance".equals(txn.kind)) sign = "≈";
                TextView value = label(activity, sign + LedgerBook.currency(txn.amount),
                        14, Fonts.bold(),
                        activity.getColor(outflow ? R.color.accent : R.color.ink_soft));
                item.addView(value, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                TextView delete = label(activity, "×", 17,
                        Fonts.regular(),
                        activity.getColor(R.color.muted));
                delete.setGravity(Gravity.CENTER);
                delete.setPadding(dp(activity, 6), 0, 0, 0);
                delete.setClickable(true);
                delete.setOnClickListener(view -> {
                    book.remove(txn.id);
                    reload[0].run();
                });
                item.addView(delete, new LinearLayout.LayoutParams(dp(activity, 22),
                        ViewGroup.LayoutParams.WRAP_CONTENT));
                list.addView(item, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                list.addView(line(activity), new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1)));
            }
        };
        reload[0].run();

        renderReports[0] = () -> {
            reports.removeAllViews();
            LinearLayout top = row(activity);
            top.setGravity(Gravity.CENTER_VERTICAL);
            top.setPadding(0, dp(activity, 10), 0, dp(activity, 10));
            TextView prev = action(activity, "‹");
            TextView next = action(activity, "›");
            TextView monthView = label(activity, LedgerBook.monthLabel(reportMonth[0]),
                    11, Fonts.bold(),
                    activity.getColor(R.color.ink));
            monthView.setLetterSpacing(0.12f);
            top.addView(prev);
            top.addView(monthView, chipParams(activity, 12));
            top.addView(next);
            View spacer = new View(activity);
            top.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
            TextView title = label(activity, "REPORTS", 9,
                    Fonts.bold(),
                    activity.getColor(R.color.muted));
            title.setLetterSpacing(0.18f);
            top.addView(title);
            reports.addView(top, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            reports.addView(line(activity), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1)));

            ScrollView reportScroll = new ScrollView(activity);
            reportScroll.setVerticalScrollBarEnabled(false);
            LinearLayout reportBody = new LinearLayout(activity);
            reportBody.setOrientation(LinearLayout.VERTICAL);
            reportScroll.addView(reportBody, new ScrollView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            reports.addView(reportScroll, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            LedgerBook.Report report = book.report(reportMonth[0]);
            reportSection(activity, reportBody, "BALANCE SHEET");
            reportGroup(activity, reportBody, "ASSETS", report.assets,
                    "TOTAL ASSETS", report.assetTotal);
            reportGroup(activity, reportBody, "LIABILITIES", report.liabilities,
                    "TOTAL LIABILITIES", report.liabilityTotal);
            reportLine(activity, reportBody, "NET WORTH",
                    LedgerBook.currency(report.netWorth), true);

            reportSection(activity, reportBody, "INCOME STATEMENT");
            reportGroup(activity, reportBody, "INCOME", report.incomeRows,
                    "TOTAL INCOME", report.incomeTotal);
            reportGroup(activity, reportBody, "EXPENSES", report.expenseRows,
                    "TOTAL EXPENSES", report.expenseTotal);
            reportLine(activity, reportBody, "PROFIT",
                    LedgerBook.currency(report.profit), true);

            reportSection(activity, reportBody, "CASH FLOW");
            reportLine(activity, reportBody, "OPERATING IN",
                    "+" + LedgerBook.currency(report.operatingIn), false);
            reportLine(activity, reportBody, "OPERATING OUT",
                    "−" + LedgerBook.currency(report.operatingOut), false);
            reportLine(activity, reportBody, "FINANCING IN",
                    "+" + LedgerBook.currency(report.financingIn), false);
            reportLine(activity, reportBody, "FINANCING OUT",
                    "−" + LedgerBook.currency(report.financingOut), false);
            reportLine(activity, reportBody, "NET CASH",
                    LedgerBook.currency(report.cashNet), true);

            prev.setOnClickListener(view -> {
                reportMonth[0] = reportMonth[0].minusMonths(1);
                renderReports[0].run();
            });
            next.setOnClickListener(view -> {
                reportMonth[0] = reportMonth[0].plusMonths(1);
                renderReports[0].run();
            });
        };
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
