package com.cream.launcher;

import android.app.Activity;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/** The four small flat pages: to-do, calendar, diary and money. */
public final class MiniApps {

    public enum App {
        TODO, CALENDAR, DIARY, LEDGER
    }

    public static final class ChatEntry {
        public final String title;
        public final Runnable open;

        public ChatEntry(String title, Runnable open) {
            this.title = title;
            this.open = open;
        }
    }

    private static final DateTimeFormatter MONTH =
            DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter PRETTY_DATE =
            DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH);

    private MiniApps() {
    }

    public static View create(Activity activity, App app, Runnable onBack) {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(activity.getColor(R.color.cream));
        root.setPadding(dp(activity, 20), 0, dp(activity, 20), 0);

        LinearLayout bar = row(activity);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(0, dp(activity, 16), 0, dp(activity, 12));
        TextView back = label(activity, "BACK", 10, Typeface.create(
                "sans-serif-medium", Typeface.NORMAL), activity.getColor(R.color.muted));
        back.setLetterSpacing(0.18f);
        back.setGravity(Gravity.CENTER_VERTICAL);
        back.setClickable(true);
        PressMotion.attach(back);
        back.setOnClickListener(view -> onBack.run());
        bar.addView(back, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View spacer = new View(activity);
        bar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
        TextView title = label(activity, titleFor(app), 10, Typeface.create(
                "sans-serif-medium", Typeface.NORMAL), activity.getColor(R.color.ink_soft));
        title.setLetterSpacing(0.16f);
        title.setGravity(Gravity.END);
        bar.addView(title, new LinearLayout.LayoutParams(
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
                buildLedger(activity, content);
                break;
        }
        return root;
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
        TextView back = label(activity, "BACK", 10, Typeface.create(
                "sans-serif-medium", Typeface.NORMAL), activity.getColor(R.color.muted));
        back.setLetterSpacing(0.18f);
        back.setGravity(Gravity.CENTER_VERTICAL);
        back.setClickable(true);
        PressMotion.attach(back);
        back.setOnClickListener(view -> onBack.run());
        bar.addView(back, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View spacer = new View(activity);
        bar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
        TextView title = label(activity, "AGENT TRACE", 10, Typeface.create(
                "sans-serif-medium", Typeface.NORMAL), activity.getColor(R.color.ink_soft));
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
                    Typeface.create("sans-serif-light", Typeface.NORMAL),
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
                        Typeface.create("sans-serif", Typeface.NORMAL),
                        activity.getColor(R.color.accent));
                mark.setGravity(Gravity.CENTER);
                item.addView(mark, new LinearLayout.LayoutParams(dp(activity, 28),
                        ViewGroup.LayoutParams.WRAP_CONTENT));
                TextView text = label(activity, todo.text, 18,
                        Typeface.create("sans-serif-light", Typeface.NORMAL),
                        activity.getColor(todo.done ? R.color.muted : R.color.ink));
                text.setMaxLines(2);
                text.setEllipsize(TextUtils.TruncateAt.END);
                if (todo.done) text.setPaintFlags(text.getPaintFlags()
                        | Paint.STRIKE_THRU_TEXT_FLAG);
                item.addView(text, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                TextView delete = label(activity, "×", 20,
                        Typeface.create("sans-serif-light", Typeface.NORMAL),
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
        Runnable[] rebuild = new Runnable[1];
        Runnable[] reload = new Runnable[1];

        LinearLayout monthBar = row(activity);
        monthBar.setGravity(Gravity.CENTER_VERTICAL);
        monthBar.setPadding(0, dp(activity, 8), 0, dp(activity, 2));
        TextView previous = label(activity, "‹", 24,
                Typeface.create("sans-serif-light", Typeface.NORMAL),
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
                Typeface.create("sans-serif-black", Typeface.NORMAL),
                activity.getColor(R.color.ink));
        monthLabel.setGravity(Gravity.CENTER);
        monthBar.addView(monthLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView next = label(activity, "›", 24,
                Typeface.create("sans-serif-light", Typeface.NORMAL),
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
                    Typeface.create("sans-serif-medium", Typeface.NORMAL),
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

        TextView eventsLabel = label(activity, "EVENTS", 9,
                Typeface.create("sans-serif-medium", Typeface.NORMAL),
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
            store.addCalendarEvent(selected[0].toString(),
                    time.getText().toString().trim(), text, "");
            title.setText("");
            time.setText("");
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
            grid.removeAllViews();
            int leading = month[0].atDay(1).getDayOfWeek().getValue() - 1;
            int days = month[0].lengthOfMonth();
            int rows = (leading + days + 6) / 7;
            for (int r = 0; r < rows; r++) {
                LinearLayout row = row(activity);
                for (int c = 0; c < 7; c++) {
                    int number = r * 7 + c - leading + 1;
                    TextView cell = label(activity, "", 12,
                            Typeface.create("sans-serif-light", Typeface.NORMAL),
                            activity.getColor(R.color.ink));
                    cell.setGravity(Gravity.CENTER);
                    cell.setMinHeight(dp(activity, 33));
                    cell.setLayoutParams(new LinearLayout.LayoutParams(
                            0, dp(activity, 33), 1f));
                    if (number >= 1 && number <= days) {
                        LocalDate date = month[0].atDay(number);
                        boolean hasEvents = !store.eventsOn(date.toString()).isEmpty();
                        cell.setText(hasEvents ? number + "·" : String.valueOf(number));
                        boolean isSelected = date.equals(selected[0]);
                        if (isSelected) {
                            cell.setTextColor(activity.getColor(R.color.accent));
                            cell.setTypeface(Typeface.create("sans-serif-black",
                                    Typeface.NORMAL));
                        } else if (hasEvents) {
                            cell.setTextColor(activity.getColor(R.color.accent));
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
            List<MiniAppStore.CalendarEvent> events = store.eventsOn(selected[0].toString());
            if (events.isEmpty()) {
                addEmpty(activity, eventList, "NO EVENTS");
                return;
            }
            for (MiniAppStore.CalendarEvent event : events) {
                LinearLayout item = row(activity);
                item.setGravity(Gravity.CENTER_VERTICAL);
                item.setPadding(0, dp(activity, 8), 0, dp(activity, 8));
                TextView when = label(activity, event.time.isEmpty() ? "—" : event.time,
                        10, Typeface.create("sans-serif-medium", Typeface.NORMAL),
                        activity.getColor(R.color.accent));
                when.setGravity(Gravity.CENTER_VERTICAL);
                item.addView(when, new LinearLayout.LayoutParams(dp(activity, 46),
                        ViewGroup.LayoutParams.WRAP_CONTENT));
                TextView text = label(activity, event.title, 15,
                        Typeface.create("sans-serif-light", Typeface.NORMAL),
                        activity.getColor(R.color.ink));
                text.setMaxLines(2);
                text.setEllipsize(TextUtils.TruncateAt.END);
                item.addView(text, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                TextView delete = label(activity, "×", 18,
                        Typeface.create("sans-serif-light", Typeface.NORMAL),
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
        EditText body = edit(activity, "WRITE…", 14,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                        | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        body.setGravity(Gravity.TOP | Gravity.START);
        body.setMinLines(2);
        body.setMaxLines(4);
        body.setPadding(0, dp(activity, 4), 0, dp(activity, 4));
        content.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout saveRow = row(activity);
        saveRow.setGravity(Gravity.END);
        saveRow.setPadding(0, dp(activity, 2), 0, dp(activity, 8));
        TextView save = action(activity, "SAVE");
        saveRow.addView(save, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(saveRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Runnable[] reload = new Runnable[1];
        Runnable submit = () -> {
            String t = title.getText().toString().trim();
            String b = body.getText().toString().trim();
            if (t.isEmpty() && b.isEmpty()) return;
            store.addDiary(MiniAppStore.today(), t, b);
            title.setText("");
            body.setText("");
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
            for (MiniAppStore.DiaryEntry entry : entries) {
                LinearLayout item = new LinearLayout(activity);
                item.setOrientation(LinearLayout.VERTICAL);
                item.setPadding(0, dp(activity, 10), 0, dp(activity, 10));
                LinearLayout header = row(activity);
                header.setGravity(Gravity.CENTER_VERTICAL);
                TextView date = label(activity, prettyDate(entry.date), 9,
                        Typeface.create("sans-serif-medium", Typeface.NORMAL),
                        activity.getColor(R.color.accent));
                date.setLetterSpacing(0.14f);
                header.addView(date, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                TextView delete = label(activity, "×", 18,
                        Typeface.create("sans-serif-light", Typeface.NORMAL),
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
                        Typeface.create("sans-serif-black", Typeface.NORMAL),
                        activity.getColor(R.color.ink));
                titleView.setPadding(0, dp(activity, 4), 0, dp(activity, 2));
                item.addView(titleView, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                if (!entry.body.isEmpty()) {
                    TextView bodyView = label(activity, entry.body, 14,
                            Typeface.create("sans-serif-light", Typeface.NORMAL),
                            activity.getColor(R.color.ink_soft));
                    bodyView.setLineSpacing(0, 1.25f);
                    bodyView.setMaxLines(8);
                    bodyView.setEllipsize(TextUtils.TruncateAt.END);
                    item.addView(bodyView, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                }
                feed.addView(item, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                feed.addView(line(activity), new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1)));
            }
        };
        reload[0].run();
    }

    private static void buildLedger(Activity activity, LinearLayout content) {
        MiniAppStore store = new MiniAppStore(activity);
        boolean[] expense = {true};

        LinearLayout summary = new LinearLayout(activity);
        summary.setOrientation(LinearLayout.VERTICAL);
        summary.setPadding(0, dp(activity, 10), 0, dp(activity, 10));
        TextView balanceLabel = label(activity, "BALANCE", 9,
                Typeface.create("sans-serif-medium", Typeface.NORMAL),
                activity.getColor(R.color.muted));
        balanceLabel.setLetterSpacing(0.18f);
        summary.addView(balanceLabel);
        TextView balance = label(activity, "$0.00", 32,
                Typeface.create("sans-serif-black", Typeface.NORMAL),
                activity.getColor(R.color.ink));
        summary.addView(balance);
        LinearLayout totals = row(activity);
        TextView income = label(activity, "IN  +0.00", 10,
                Typeface.create("sans-serif-medium", Typeface.NORMAL),
                activity.getColor(R.color.ink_soft));
        TextView spent = label(activity, "OUT  −0.00", 10,
                Typeface.create("sans-serif-medium", Typeface.NORMAL),
                activity.getColor(R.color.accent));
        totals.addView(income, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        totals.addView(spent, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        summary.addView(totals);
        content.addView(summary, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(line(activity), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1)));

        ScrollView scroll = new ScrollView(activity);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        content.addView(line(activity), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1)));
        LinearLayout input = row(activity);
        input.setGravity(Gravity.CENTER_VERTICAL);
        input.setPadding(0, dp(activity, 8), 0, dp(activity, 8));
        EditText amount = edit(activity, "0.00", 18,
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        amount.setSingleLine(true);
        input.addView(amount, new LinearLayout.LayoutParams(dp(activity, 74),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView type = label(activity, "EXPENSE", 9,
                Typeface.create("sans-serif-medium", Typeface.NORMAL),
                activity.getColor(R.color.accent));
        type.setLetterSpacing(0.12f);
        type.setGravity(Gravity.CENTER);
        type.setClickable(true);
        type.setPadding(dp(activity, 4), 0, dp(activity, 4), 0);
        type.setOnClickListener(view -> {
            expense[0] = !expense[0];
            type.setText(expense[0] ? "EXPENSE" : "INCOME");
            type.setTextColor(activity.getColor(expense[0]
                    ? R.color.accent : R.color.ink_soft));
        });
        input.addView(type, new LinearLayout.LayoutParams(dp(activity, 74),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        EditText note = edit(activity, "NOTE", 14, InputType.TYPE_CLASS_TEXT);
        note.setSingleLine(true);
        input.addView(note, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView add = action(activity, "ADD");
        input.addView(add, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Runnable[] reload = new Runnable[1];
        Runnable submit = () -> {
            double value;
            try {
                value = Double.parseDouble(amount.getText().toString().trim());
            } catch (NumberFormatException error) {
                return;
            }
            if (value <= 0) return;
            String text = note.getText().toString().trim();
            store.addLedger(MiniAppStore.today(), expense[0] ? "expense" : "income",
                    text, value);
            amount.setText("");
            note.setText("");
            reload[0].run();
        };
        add.setOnClickListener(view -> submit.run());

        reload[0] = () -> {
            balance.setText("$" + MiniAppStore.money(store.balance()));
            income.setText("IN  +" + MiniAppStore.money(store.incomeTotal()));
            spent.setText("OUT  −" + MiniAppStore.money(store.expenseTotal()));
            list.removeAllViews();
            List<MiniAppStore.LedgerEntry> entries = store.ledger();
            if (entries.isEmpty()) {
                addEmpty(activity, list, "NO RECORDS");
                return;
            }
            for (MiniAppStore.LedgerEntry entry : entries) {
                LinearLayout item = row(activity);
                item.setGravity(Gravity.CENTER_VERTICAL);
                item.setPadding(0, dp(activity, 8), 0, dp(activity, 8));
                TextView date = label(activity, prettyDate(entry.date), 9,
                        Typeface.create("sans-serif-medium", Typeface.NORMAL),
                        activity.getColor(R.color.muted));
                item.addView(date, new LinearLayout.LayoutParams(dp(activity, 88),
                        ViewGroup.LayoutParams.WRAP_CONTENT));
                TextView text = label(activity, entry.note, 14,
                        Typeface.create("sans-serif-light", Typeface.NORMAL),
                        activity.getColor(R.color.ink));
                text.setMaxLines(2);
                text.setEllipsize(TextUtils.TruncateAt.END);
                item.addView(text, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                boolean isIncome = "income".equals(entry.type);
                TextView value = label(activity,
                        (isIncome ? "+" : "−") + MiniAppStore.money(entry.amount),
                        14, Typeface.create("sans-serif-medium", Typeface.NORMAL),
                        activity.getColor(isIncome ? R.color.ink_soft : R.color.accent));
                item.addView(value, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                TextView delete = label(activity, "×", 17,
                        Typeface.create("sans-serif-light", Typeface.NORMAL),
                        activity.getColor(R.color.muted));
                delete.setGravity(Gravity.CENTER);
                delete.setPadding(dp(activity, 6), 0, 0, 0);
                delete.setClickable(true);
                delete.setOnClickListener(view -> {
                    store.removeLedger(entry.id);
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
        view.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        view.setBackground(null);
        view.setInputType(inputType);
        view.setPadding(0, 0, 0, 0);
        view.setIncludeFontPadding(false);
        view.setImportantForAutofill(android.view.View.IMPORTANT_FOR_AUTOFILL_NO);
        return view;
    }

    private static TextView action(Activity activity, String text) {
        TextView view = label(activity, text, 11,
                Typeface.create("sans-serif-medium", Typeface.NORMAL),
                activity.getColor(R.color.accent));
        view.setLetterSpacing(0.16f);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setClickable(true);
        PressMotion.attach(view);
        return view;
    }

    private static void addEmpty(Activity activity, LinearLayout parent, String text) {
        TextView empty = label(activity, text, 10,
                Typeface.create("sans-serif-medium", Typeface.NORMAL),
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
