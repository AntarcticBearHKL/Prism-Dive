package com.cream.launcher;

import android.app.Activity;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;

/** Agent tools for the four local mini apps. */
public final class AgentLifeToolbox {

    private AgentLifeToolbox() {
    }

    public static AgentToolbox.Result run(Activity activity, String name, JSONObject args) {
        MiniAppStore store = new MiniAppStore(activity);
        String action = AgentToolbox.str(args, "action", "list");
        if ("remove".equals(action)
                && !AgentToolbox.confirm(activity, "删除本地数据",
                "确定要删除这条记录吗？")) {
            return AgentToolbox.err("用户取消");
        }
        switch (name) {
            case "todo":
                return todo(store, args);
            case "local_calendar":
                return calendar(store, args);
            case "diary":
                return diary(store, args);
            case "ledger":
                return ledger(store, args);
            default:
                return AgentToolbox.err("未知本地工具: " + name);
        }
    }

    private static AgentToolbox.Result todo(MiniAppStore store, JSONObject args) {
        String action = AgentToolbox.str(args, "action", "list");
        switch (action) {
            case "add": {
                String text = AgentToolbox.str(args, "text", "").trim();
                MiniAppStore.Todo todo = store.addTodo(text);
                if (todo == null) return AgentToolbox.err("待办内容不能为空");
                return AgentToolbox.ok("已添加待办：" + todo.text,
                        AgentToolbox.safeJson("item", json(todo)));
            }
            case "toggle": {
                String id = AgentToolbox.str(args, "id", "");
                MiniAppStore.Todo todo = store.toggleTodo(id);
                if (todo == null) return AgentToolbox.err("没有找到该待办");
                return AgentToolbox.ok(todo.done ? "已标记完成：" + todo.text
                                : "已标记未完成：" + todo.text,
                        AgentToolbox.safeJson("item", json(todo)));
            }
            case "remove": {
                String id = AgentToolbox.str(args, "id", "");
                if (!store.removeTodo(id)) return AgentToolbox.err("没有找到该待办");
                return AgentToolbox.ok("已删除待办", AgentToolbox.safeJson("removed", true));
            }
            default: {
                List<MiniAppStore.Todo> todos = store.todos();
                JSONArray items = new JSONArray();
                for (MiniAppStore.Todo todo : todos) items.put(json(todo));
                return AgentToolbox.ok("当前有 " + todos.size() + " 条待办",
                        AgentToolbox.safeJson("count", todos.size(), "items", items));
            }
        }
    }

    private static AgentToolbox.Result calendar(MiniAppStore store, JSONObject args) {
        String action = AgentToolbox.str(args, "action", "list");
        switch (action) {
            case "add": {
                String title = AgentToolbox.str(args, "title", "").trim();
                if (title.isEmpty()) return AgentToolbox.err("事件标题不能为空");
                String date = date(args, true);
                if (date == null) return AgentToolbox.err("日期格式应为 YYYY-MM-DD");
                MiniAppStore.CalendarEvent event = store.addCalendarEvent(date,
                        AgentToolbox.str(args, "time", ""),
                        title, AgentToolbox.str(args, "note", ""));
                if (event == null) return AgentToolbox.err("无法保存事件");
                return AgentToolbox.ok("已添加 " + event.date
                                + (event.time.isEmpty() ? "" : " " + event.time)
                                + "：" + event.title,
                        AgentToolbox.safeJson("item", json(event)));
            }
            case "remove": {
                String id = AgentToolbox.str(args, "id", "");
                if (!store.removeCalendarEvent(id)) return AgentToolbox.err("没有找到该事件");
                return AgentToolbox.ok("已删除事件", AgentToolbox.safeJson("removed", true));
            }
            default: {
                String date = date(args, false);
                String from = AgentToolbox.str(args, "from", "").trim();
                String to = AgentToolbox.str(args, "to", "").trim();
                JSONArray items = new JSONArray();
                int count = 0;
                for (MiniAppStore.CalendarEvent event : store.calendarEvents()) {
                    if (date != null && !date.equals(event.date)) continue;
                    if (!from.isEmpty() && event.date.compareTo(from) < 0) continue;
                    if (!to.isEmpty() && event.date.compareTo(to) > 0) continue;
                    items.put(json(event));
                    count++;
                }
                return AgentToolbox.ok("找到 " + count + " 个本地日程",
                        AgentToolbox.safeJson("count", count, "items", items));
            }
        }
    }

    private static AgentToolbox.Result diary(MiniAppStore store, JSONObject args) {
        String action = AgentToolbox.str(args, "action", "list");
        switch (action) {
            case "add": {
                String date = date(args, true);
                if (date == null) return AgentToolbox.err("日期格式应为 YYYY-MM-DD");
                MiniAppStore.DiaryEntry entry = store.addDiary(date,
                        AgentToolbox.str(args, "title", ""),
                        AgentToolbox.str(args, "body", ""));
                if (entry == null) return AgentToolbox.err("标题和正文不能同时为空");
                return AgentToolbox.ok("已保存日记：" + entry.title,
                        AgentToolbox.safeJson("item", json(entry, true)));
            }
            case "remove": {
                String id = AgentToolbox.str(args, "id", "");
                if (!store.removeDiary(id)) return AgentToolbox.err("没有找到该日记");
                return AgentToolbox.ok("已删除日记", AgentToolbox.safeJson("removed", true));
            }
            default: {
                List<MiniAppStore.DiaryEntry> entries = store.diary();
                JSONArray items = new JSONArray();
                int count = Math.min(20, entries.size());
                for (int i = 0; i < count; i++) items.put(json(entries.get(i), false));
                return AgentToolbox.ok("最近有 " + entries.size() + " 篇日记",
                        AgentToolbox.safeJson("count", entries.size(), "items", items));
            }
        }
    }

    private static AgentToolbox.Result ledger(MiniAppStore store, JSONObject args) {
        String action = AgentToolbox.str(args, "action", "list");
        switch (action) {
            case "add": {
                double amount;
                try {
                    amount = Double.parseDouble(AgentToolbox.str(args, "amount", "0"));
                } catch (NumberFormatException error) {
                    return AgentToolbox.err("金额格式不对");
                }
                if (amount <= 0) return AgentToolbox.err("金额必须大于 0");
                String date = date(args, true);
                if (date == null) return AgentToolbox.err("日期格式应为 YYYY-MM-DD");
                MiniAppStore.LedgerEntry entry = store.addLedger(date,
                        AgentToolbox.str(args, "type", "expense"),
                        AgentToolbox.str(args, "note", ""), amount);
                if (entry == null) return AgentToolbox.err("无法保存记账");
                return AgentToolbox.ok((entry.type.equals("income") ? "已记收入 " : "已记支出 ")
                                + MiniAppStore.money(entry.amount),
                        AgentToolbox.safeJson("item", json(entry)));
            }
            case "remove": {
                String id = AgentToolbox.str(args, "id", "");
                if (!store.removeLedger(id)) return AgentToolbox.err("没有找到该记录");
                return AgentToolbox.ok("已删除记录", AgentToolbox.safeJson("removed", true));
            }
            case "summary": {
                return AgentToolbox.ok("当前余额 " + MiniAppStore.money(store.balance()),
                        AgentToolbox.safeJson("balance", store.balance(),
                                "income", store.incomeTotal(),
                                "expense", store.expenseTotal()));
            }
            default: {
                List<MiniAppStore.LedgerEntry> entries = store.ledger();
                JSONArray items = new JSONArray();
                for (MiniAppStore.LedgerEntry entry : entries) items.put(json(entry));
                return AgentToolbox.ok("共 " + entries.size() + " 笔记录，余额 "
                                + MiniAppStore.money(store.balance()),
                        AgentToolbox.safeJson("count", entries.size(),
                                "balance", store.balance(),
                                "income", store.incomeTotal(),
                                "expense", store.expenseTotal(),
                                "items", items));
            }
        }
    }

    private static String date(JSONObject args, boolean defaultToday) {
        String value = AgentToolbox.str(args, "date", "").trim();
        if (value.isEmpty()) return defaultToday ? MiniAppStore.today() : null;
        try {
            LocalDate.parse(value);
            return value;
        } catch (DateTimeParseException error) {
            return null;
        }
    }

    private static JSONObject json(MiniAppStore.Todo todo) {
        try {
            return new JSONObject().put("id", todo.id).put("text", todo.text)
                    .put("done", todo.done);
        } catch (Exception error) {
            return new JSONObject();
        }
    }

    private static JSONObject json(MiniAppStore.CalendarEvent event) {
        try {
            return new JSONObject().put("id", event.id).put("date", event.date)
                    .put("time", event.time).put("title", event.title)
                    .put("note", event.note);
        } catch (Exception error) {
            return new JSONObject();
        }
    }

    private static JSONObject json(MiniAppStore.DiaryEntry entry, boolean full) {
        try {
            String body = entry.body;
            if (!full && body.length() > 400) {
                body = body.substring(0, 400) + "…";
            }
            return new JSONObject().put("id", entry.id).put("date", entry.date)
                    .put("title", entry.title).put("body", body);
        } catch (Exception error) {
            return new JSONObject();
        }
    }

    private static JSONObject json(MiniAppStore.LedgerEntry entry) {
        try {
            return new JSONObject().put("id", entry.id).put("date", entry.date)
                    .put("type", entry.type).put("note", entry.note)
                    .put("amount", entry.amount);
        } catch (Exception error) {
            return new JSONObject();
        }
    }
}
