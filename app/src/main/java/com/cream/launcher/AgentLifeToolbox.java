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
                return ledger(activity, args);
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
                String repeat = AgentToolbox.str(args, "repeat",
                        AgentToolbox.str(args, "recurrence", "none"));
                String until = AgentToolbox.str(args, "until", "").trim();
                if (!until.isEmpty()) {
                    try {
                        java.time.LocalDate end = java.time.LocalDate.parse(until);
                        java.time.LocalDate start = java.time.LocalDate.parse(date);
                        if (end.isBefore(start)) return AgentToolbox.err("结束日期不能早于开始日期");
                    } catch (Exception error) {
                        return AgentToolbox.err("until 格式应为 YYYY-MM-DD");
                    }
                }
                MiniAppStore.CalendarEvent event = store.addCalendarEvent(date,
                        AgentToolbox.str(args, "time", ""),
                        title, AgentToolbox.str(args, "note", ""), repeat, until);
                if (event == null) return AgentToolbox.err("无法保存事件");
                String repeatText = ChinaHolidays.recurrenceLabel(event.recurrence);
                return AgentToolbox.ok("已添加 " + event.date
                                + (event.time.isEmpty() ? "" : " " + event.time)
                                + "：" + event.title
                                + (repeatText.isEmpty() ? "" : "（" + repeatText + "）"),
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
                if (date != null) {
                    for (MiniAppStore.CalendarEvent event : store.eventsOn(date)) {
                        JSONObject item = json(event);
                        try {
                            item.put("occurrence_date", date);
                        } catch (Exception ignored) {
                        }
                        items.put(item);
                        count++;
                    }
                } else if (!from.isEmpty() || !to.isEmpty()) {
                    String start = from.isEmpty() ? date(args, true) : from;
                    String end = to.isEmpty() ? start : to;
                    if (start == null) start = MiniAppStore.today();
                    for (MiniAppStore.CalendarOccurrence occurrence
                            : store.calendarOccurrences(start, end)) {
                        JSONObject item = json(occurrence.event);
                        try {
                            item.put("occurrence_date", occurrence.date);
                        } catch (Exception ignored) {
                        }
                        items.put(item);
                        count++;
                    }
                } else {
                    for (MiniAppStore.CalendarEvent event : store.calendarEvents()) {
                        items.put(json(event));
                        count++;
                    }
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

    private static AgentToolbox.Result ledger(Activity activity, JSONObject args) {
        LedgerBook book = new LedgerBook(activity);
        String action = AgentToolbox.str(args, "action", "list");
        if ("add".equals(action)) {
            String kind = AgentToolbox.str(args, "type",
                    AgentToolbox.str(args, "kind", "expense")).toLowerCase(java.util.Locale.ROOT);
            double amount;
            try {
                amount = Double.parseDouble(AgentToolbox.str(args, "amount", "0"));
            } catch (NumberFormatException error) {
                return AgentToolbox.err("金额格式不对");
            }
            String date = date(args, true);
            if (date == null) return AgentToolbox.err("日期格式应为 YYYY-MM-DD");
            String note = AgentToolbox.str(args, "note", "");
            String account = AgentToolbox.str(args, "account", "");
            String toAccount = AgentToolbox.str(args, "to_account", "");
            String category = AgentToolbox.str(args, "category", "");
            LedgerBook.Txn txn;
            if ("income".equals(kind)) {
                if (amount <= 0) return AgentToolbox.err("金额必须大于 0");
                txn = book.addIncome(date, amount, note, account, category);
            } else if ("transfer".equals(kind) || "move".equals(kind)) {
                if (amount <= 0) return AgentToolbox.err("金额必须大于 0");
                txn = book.addTransfer(date, amount, note, account, toAccount);
            } else if ("balance".equals(kind) || "opening".equals(kind)) {
                txn = book.setBalance(date, amount, note, account);
            } else {
                if (amount <= 0) return AgentToolbox.err("金额必须大于 0");
                txn = book.addExpense(date, amount, note, account, category);
            }
            if (txn == null) {
                return AgentToolbox.err("记账失败：检查金额、账户，或余额已经相同");
            }
            return AgentToolbox.ok(transactionMessage(txn),
                    AgentToolbox.safeJson("item", transactionJson(txn)));
        }
        if ("remove".equals(action)) {
            String id = AgentToolbox.str(args, "id", "");
            if (!book.remove(id)) return AgentToolbox.err("没有找到该记录");
            return AgentToolbox.ok("已删除记录", AgentToolbox.safeJson("removed", true));
        }
        if ("summary".equals(action) || "report".equals(action)) {
            java.time.YearMonth month = LedgerBook.parseMonth(
                    AgentToolbox.str(args, "month", ""));
            LedgerBook.Report report = book.report(month);
            return AgentToolbox.ok(
                    "净资产 " + LedgerBook.currency(report.netWorth)
                            + "；本月收入 " + LedgerBook.currency(report.incomeTotal)
                            + "，支出 " + LedgerBook.currency(report.expenseTotal)
                            + "，结余 " + LedgerBook.currency(report.profit),
                    AgentToolbox.safeJson("report", reportJson(report)));
        }
        List<LedgerBook.Txn> txns = book.transactions();
        JSONArray items = new JSONArray();
        int count = Math.min(200, txns.size());
        for (int i = 0; i < count; i++) items.put(transactionJson(txns.get(i)));
        return AgentToolbox.ok("当前有 " + txns.size() + " 笔记录",
                AgentToolbox.safeJson("count", txns.size(), "items", items));
    }

    private static JSONObject transactionJson(LedgerBook.Txn txn) {
        try {
            JSONObject out = new JSONObject()
                    .put("id", txn.id)
                    .put("date", txn.date)
                    .put("type", txn.kind)
                    .put("type_label", LedgerBook.kindLabel(txn.kind))
                    .put("amount", txn.amount)
                    .put("note", txn.note)
                    .put("account", txn.accountId)
                    .put("account_name", LedgerBook.accountName(txn.accountId));
            if (txn.toAccountId != null && !txn.toAccountId.isEmpty()) {
                out.put("to_account", txn.toAccountId)
                        .put("to_account_name", LedgerBook.accountName(txn.toAccountId));
            }
            if (txn.categoryId != null && !txn.categoryId.isEmpty()) {
                out.put("category", txn.categoryId)
                        .put("category_name", LedgerBook.accountName(txn.categoryId));
            }
            return out;
        } catch (Exception error) {
            return new JSONObject();
        }
    }

    private static String transactionMessage(LedgerBook.Txn txn) {
        String amount = LedgerBook.currency(txn.amount);
        if ("income".equals(txn.kind)) {
            return "已记收入 " + amount + " · "
                    + LedgerBook.accountName(txn.categoryId) + " · "
                    + LedgerBook.accountName(txn.accountId);
        }
        if ("expense".equals(txn.kind)) {
            return "已记支出 " + amount + " · "
                    + LedgerBook.accountName(txn.categoryId) + " · "
                    + LedgerBook.accountName(txn.accountId);
        }
        if ("transfer".equals(txn.kind)) {
            return "已转账 " + amount + " · "
                    + LedgerBook.accountName(txn.accountId) + " → "
                    + LedgerBook.accountName(txn.toAccountId);
        }
        if ("balance".equals(txn.kind)) {
            return "已调整 " + LedgerBook.accountName(txn.accountId)
                    + " 的余额 " + amount;
        }
        return "已记账 " + amount;
    }

    private static JSONObject reportJson(LedgerBook.Report report) {
        try {
            JSONArray assets = new JSONArray();
            for (LedgerBook.BalanceRow row : report.assets) {
                assets.put(new JSONObject().put("name", row.name).put("amount", row.amount));
            }
            JSONArray liabilities = new JSONArray();
            for (LedgerBook.BalanceRow row : report.liabilities) {
                liabilities.put(new JSONObject().put("name", row.name).put("amount", row.amount));
            }
            JSONArray income = new JSONArray();
            for (LedgerBook.BalanceRow row : report.incomeRows) {
                income.put(new JSONObject().put("name", row.name).put("amount", row.amount));
            }
            JSONArray expense = new JSONArray();
            for (LedgerBook.BalanceRow row : report.expenseRows) {
                expense.put(new JSONObject().put("name", row.name).put("amount", row.amount));
            }
            return new JSONObject()
                    .put("period", report.month.toString())
                    .put("currency", "CNY")
                    .put("assets", assets)
                    .put("asset_total", report.assetTotal)
                    .put("liabilities", liabilities)
                    .put("liability_total", report.liabilityTotal)
                    .put("net_worth", report.netWorth)
                    .put("income", income)
                    .put("income_total", report.incomeTotal)
                    .put("expense", expense)
                    .put("expense_total", report.expenseTotal)
                    .put("profit", report.profit)
                    .put("cash_flow", new JSONObject()
                            .put("operating_in", report.operatingIn)
                            .put("operating_out", report.operatingOut)
                            .put("financing_in", report.financingIn)
                            .put("financing_out", report.financingOut)
                            .put("net", report.cashNet));
        } catch (Exception error) {
            return new JSONObject();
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
                    .put("note", event.note).put("repeat", event.recurrence)
                    .put("until", event.until);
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
            org.json.JSONArray images = new org.json.JSONArray();
            for (String image : entry.images) images.put(image);
            return new JSONObject().put("id", entry.id).put("date", entry.date)
                    .put("title", entry.title).put("body", body)
                    .put("images", images);
        } catch (Exception error) {
            return new JSONObject();
        }
    }

}
