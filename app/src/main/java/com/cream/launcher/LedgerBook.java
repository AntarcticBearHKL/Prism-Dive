package com.cream.launcher;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * A small double-entry book behind the ordinary MONEY screen. Every movement
 * has balanced postings; the UI and the agent only talk about assets,
 * liabilities, income, expense and net worth.
 */
public final class LedgerBook {
    public static final String ASSET = "asset";
    public static final String LIABILITY = "liability";
    public static final String EQUITY = "equity";
    public static final String INCOME = "income";
    public static final String EXPENSE = "expense";

    private static final String PREFS = "mini_apps";
    private static final String KEY_TXNS = "ledger_txns";
    private static final String KEY_MIGRATED = "ledger_migrated_v2";
    private static final String OLD_KEY = "ledger";
    private static final Object LOCK = new Object();

    private static final DateTimeFormatter MONTH =
            DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH);

    public static final class Account {
        public final String id;
        public final String name;
        public final String type;

        Account(String id, String name, String type) {
            this.id = id;
            this.name = name;
            this.type = type;
        }

        public boolean isAsset() {
            return ASSET.equals(type);
        }

        public boolean isLiability() {
            return LIABILITY.equals(type);
        }

        public boolean isIncome() {
            return INCOME.equals(type);
        }

        public boolean isExpense() {
            return EXPENSE.equals(type);
        }
    }

    private static final Account[] ACCOUNTS = new Account[]{
            new Account("cash", "现金", ASSET),
            new Account("bank", "银行卡", ASSET),
            new Account("wechat", "微信", ASSET),
            new Account("alipay", "支付宝", ASSET),
            new Account("credit", "信用卡", LIABILITY),
            new Account("huabei", "花呗", LIABILITY),
            new Account("loan", "借款", LIABILITY),
            new Account("opening", "期初权益", EQUITY),
            new Account("salary", "工资", INCOME),
            new Account("bonus", "奖金", INCOME),
            new Account("other_income", "其他收入", INCOME),
            new Account("food", "餐饮", EXPENSE),
            new Account("transport", "交通", EXPENSE),
            new Account("shopping", "购物", EXPENSE),
            new Account("housing", "居住", EXPENSE),
            new Account("entertainment", "娱乐", EXPENSE),
            new Account("medical", "医疗", EXPENSE),
            new Account("other_expense", "其他支出", EXPENSE)
    };

    private static final Map<String, Account> BY_ID = new LinkedHashMap<>();

    static {
        for (Account account : ACCOUNTS) BY_ID.put(account.id, account);
    }

    public static final class Posting {
        public final String accountId;
        public final double debit;
        public final double credit;

        Posting(String accountId, double debit, double credit) {
            this.accountId = accountId;
            this.debit = debit;
            this.credit = credit;
        }

        JSONObject toJson() {
            try {
                return new JSONObject().put("account", accountId)
                        .put("debit", debit).put("credit", credit);
            } catch (Exception error) {
                return new JSONObject();
            }
        }

        static Posting from(JSONObject object) {
            if (object == null) return null;
            return new Posting(object.optString("account"),
                    object.optDouble("debit", 0), object.optDouble("credit", 0));
        }
    }

    public static final class Txn {
        public final String id;
        public final String date;
        public final String kind;
        public final String note;
        public final String accountId;
        public final String toAccountId;
        public final String categoryId;
        public final double amount;
        public final long created;
        public final List<Posting> postings;

        Txn(String id, String date, String kind, String note, String accountId,
            String toAccountId, String categoryId, double amount, long created,
            List<Posting> postings) {
            this.id = id;
            this.date = date;
            this.kind = kind;
            this.note = note == null ? "" : note;
            this.accountId = accountId;
            this.toAccountId = toAccountId;
            this.categoryId = categoryId;
            this.amount = amount;
            this.created = created;
            this.postings = postings;
        }

        JSONObject toJson() {
            try {
                JSONArray array = new JSONArray();
                for (Posting posting : postings) array.put(posting.toJson());
                return new JSONObject().put("id", id).put("date", date).put("kind", kind)
                        .put("note", note).put("account", accountId)
                        .put("to_account", toAccountId).put("category", categoryId)
                        .put("amount", amount).put("created", created)
                        .put("postings", array);
            } catch (Exception error) {
                return new JSONObject();
            }
        }

        static Txn from(JSONObject object) {
            if (object == null) return null;
            List<Posting> postings = new ArrayList<>();
            JSONArray array = object.optJSONArray("postings");
            if (array != null) {
                for (int i = 0; i < array.length(); i++) {
                    Posting posting = Posting.from(array.optJSONObject(i));
                    if (posting != null) postings.add(posting);
                }
            }
            return new Txn(object.optString("id"), object.optString("date"),
                    object.optString("kind"), object.optString("note"),
                    object.optString("account"), object.optString("to_account"),
                    object.optString("category"), object.optDouble("amount", 0),
                    object.optLong("created"), postings);
        }
    }

    public static final class BalanceRow {
        public final String id;
        public final String name;
        public final double amount;

        BalanceRow(String id, String name, double amount) {
            this.id = id;
            this.name = name;
            this.amount = amount;
        }
    }

    public static final class Report {
        public final YearMonth month;
        public final List<BalanceRow> assets = new ArrayList<>();
        public final List<BalanceRow> liabilities = new ArrayList<>();
        public final List<BalanceRow> incomeRows = new ArrayList<>();
        public final List<BalanceRow> expenseRows = new ArrayList<>();
        public double assetTotal;
        public double liabilityTotal;
        public double netWorth;
        public double incomeTotal;
        public double expenseTotal;
        public double profit;
        public double operatingIn;
        public double operatingOut;
        public double financingIn;
        public double financingOut;
        public double cashNet;

        Report(YearMonth month) {
            this.month = month;
        }
    }

    private final SharedPreferences preferences;

    public LedgerBook(Context context) {
        preferences = context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        migrateIfNeeded();
    }

    public static List<Account> accounts() {
        return new ArrayList<>(BY_ID.values());
    }

    public static List<Account> accountsOf(String type) {
        List<Account> out = new ArrayList<>();
        for (Account account : ACCOUNTS) {
            if (type == null || type.equals(account.type)) out.add(account);
        }
        return out;
    }

    public static List<Account> moneyAccounts() {
        List<Account> out = new ArrayList<>();
        for (Account account : ACCOUNTS) {
            if (account.isAsset() || account.isLiability()) out.add(account);
        }
        return out;
    }

    public static Account account(String idOrName) {
        if (idOrName == null) return null;
        String value = idOrName.trim();
        if (value.isEmpty()) return null;
        Account direct = BY_ID.get(value.toLowerCase(Locale.ROOT));
        if (direct != null) return direct;
        for (Account account : ACCOUNTS) {
            if (account.name.equals(value)) return account;
        }
        for (Account account : ACCOUNTS) {
            if (account.name.contains(value) || value.contains(account.name)) return account;
        }
        return null;
    }

    public static String accountName(String id) {
        Account account = BY_ID.get(id);
        return account == null ? id : account.name;
    }

    public List<Txn> transactions() {
        synchronized (LOCK) {
            List<Txn> out = new ArrayList<>();
            JSONArray array = loadTxns();
            for (int i = 0; i < array.length(); i++) {
                Txn txn = Txn.from(array.optJSONObject(i));
                if (txn != null && !txn.postings.isEmpty()) out.add(txn);
            }
            out.sort((a, b) -> {
                int byDate = b.date.compareTo(a.date);
                if (byDate != 0) return byDate;
                return Long.compare(b.created, a.created);
            });
            return out;
        }
    }

    public List<Txn> transactionsIn(YearMonth month) {
        String prefix = month.toString();
        List<Txn> out = new ArrayList<>();
        for (Txn txn : transactions()) {
            if (txn.date.startsWith(prefix)) out.add(txn);
        }
        return out;
    }

    public Txn addExpense(String date, double amount, String note,
                          String sourceAccount, String category) {
        Account source = resolveMoney(sourceAccount, "cash");
        Account expense = resolveExpense(category);
        List<Posting> postings = postings(
                new Posting(expense.id, amount, 0),
                new Posting(source.id, 0, amount));
        return create(date, "expense", note, source.id, null, expense.id, amount, postings);
    }

    public Txn addIncome(String date, double amount, String note,
                         String account, String category) {
        Account destination = resolveMoney(account, "cash");
        Account income = resolveIncome(category);
        List<Posting> postings = postings(
                new Posting(destination.id, amount, 0),
                new Posting(income.id, 0, amount));
        return create(date, "income", note, destination.id, null, income.id, amount, postings);
    }

    public Txn addTransfer(String date, double amount, String note,
                           String fromAccount, String toAccount) {
        Account from = resolveMoney(fromAccount, "cash");
        Account to = resolveMoney(toAccount, "bank");
        if (from.id.equals(to.id)) return null;
        List<Posting> postings = postings(
                new Posting(to.id, amount, 0),
                new Posting(from.id, 0, amount));
        return create(date, "transfer", note, from.id, to.id, null, amount, postings);
    }

    public Txn setBalance(String date, double target, String note, String account) {
        if (target < 0 || Double.isNaN(target) || Double.isInfinite(target)) return null;
        Account targetAccount = resolveMoney(account, "cash");
        double current = balance(targetAccount.id);
        double delta = target - current;
        if (Math.abs(delta) < 0.005) return null;
        List<Posting> postings = new ArrayList<>();
        if (targetAccount.isAsset()) {
            if (delta > 0) {
                postings.add(new Posting(targetAccount.id, delta, 0));
                postings.add(new Posting("opening", 0, delta));
            } else {
                double value = -delta;
                postings.add(new Posting(targetAccount.id, 0, value));
                postings.add(new Posting("opening", value, 0));
            }
        } else {
            if (delta > 0) {
                postings.add(new Posting(targetAccount.id, 0, delta));
                postings.add(new Posting("opening", delta, 0));
            } else {
                double value = -delta;
                postings.add(new Posting(targetAccount.id, value, 0));
                postings.add(new Posting("opening", 0, value));
            }
        }
        return create(date, "balance", note, targetAccount.id, null, null,
                Math.abs(delta), postings);
    }

    public boolean remove(String id) {
        synchronized (LOCK) {
            JSONArray array = loadTxns();
            for (int i = 0; i < array.length(); i++) {
                JSONObject object = array.optJSONObject(i);
                if (object != null && id.equals(object.optString("id"))) {
                    array.remove(i);
                    saveTxns(array);
                    return true;
                }
            }
            return false;
        }
    }

    public double balance(String accountId) {
        double debit = 0;
        double credit = 0;
        for (Txn txn : transactions()) {
            for (Posting posting : txn.postings) {
                if (!accountId.equals(posting.accountId)) continue;
                debit += posting.debit;
                credit += posting.credit;
            }
        }
        Account account = BY_ID.get(accountId);
        if (account == null) return debit - credit;
        if (account.isAsset() || account.isExpense()) return debit - credit;
        return credit - debit;
    }

    public double totalAssets() {
        double total = 0;
        for (Account account : ACCOUNTS) {
            if (account.isAsset()) total += balance(account.id);
        }
        return total;
    }

    public double totalLiabilities() {
        double total = 0;
        for (Account account : ACCOUNTS) {
            if (account.isLiability()) total += balance(account.id);
        }
        return total;
    }

    public double netWorth() {
        return totalAssets() - totalLiabilities();
    }

    public Report report(YearMonth month) {
        Report report = new Report(month);
        for (Account account : ACCOUNTS) {
            if (!account.isAsset() && !account.isLiability()) continue;
            double value = balance(account.id);
            if (Math.abs(value) < 0.005) continue;
            BalanceRow row = new BalanceRow(account.id, account.name, value);
            if (account.isAsset()) {
                report.assets.add(row);
                report.assetTotal += value;
            } else {
                report.liabilities.add(row);
                report.liabilityTotal += value;
            }
        }
        report.netWorth = report.assetTotal - report.liabilityTotal;

        String prefix = month.toString();
        for (Txn txn : transactions()) {
            if (!txn.date.startsWith(prefix)) continue;
            if ("income".equals(txn.kind)) {
                addPeriodRow(report.incomeRows, txn.categoryId, txn.amount);
                report.incomeTotal += txn.amount;
                Account destination = BY_ID.get(txn.accountId);
                if (destination != null && destination.isAsset()) {
                    report.operatingIn += txn.amount;
                }
            } else if ("expense".equals(txn.kind)) {
                addPeriodRow(report.expenseRows, txn.categoryId, txn.amount);
                report.expenseTotal += txn.amount;
                Account source = BY_ID.get(txn.accountId);
                if (source != null && source.isAsset()) {
                    report.operatingOut += txn.amount;
                }
            } else if ("transfer".equals(txn.kind)) {
                Account from = BY_ID.get(txn.accountId);
                Account to = BY_ID.get(txn.toAccountId);
                if (from == null || to == null) continue;
                if (from.isAsset() && to.isAsset()) continue;
                if (from.isAsset() && to.isLiability()) {
                    report.financingOut += txn.amount;
                } else if (from.isLiability() && to.isAsset()) {
                    report.financingIn += txn.amount;
                }
            }
        }
        report.profit = report.incomeTotal - report.expenseTotal;
        report.cashNet = report.operatingIn + report.financingIn
                - report.operatingOut - report.financingOut;
        return report;
    }

    private static void addPeriodRow(List<BalanceRow> rows, String id, double value) {
        for (int i = 0; i < rows.size(); i++) {
            BalanceRow row = rows.get(i);
            if (row.id.equals(id)) {
                rows.set(i, new BalanceRow(row.id, row.name, row.amount + value));
                return;
            }
        }
        rows.add(new BalanceRow(id, accountName(id), value));
    }

    public static String kindLabel(String kind) {
        if ("income".equals(kind)) return "收入";
        if ("expense".equals(kind)) return "支出";
        if ("transfer".equals(kind)) return "转账";
        if ("balance".equals(kind)) return "余额调整";
        return kind;
    }

    public static String monthLabel(YearMonth month) {
        return MONTH.format(month).toUpperCase(Locale.ROOT);
    }

    public static YearMonth parseMonth(String value) {
        try {
            if (value != null && value.matches("\\d{4}-\\d{2}")) {
                return YearMonth.parse(value);
            }
        } catch (Exception ignored) {
        }
        return YearMonth.now();
    }

    public static String today() {
        return LocalDate.now().toString();
    }

    public static String money(double amount) {
        return String.format(Locale.US, "%.2f", amount);
    }

    public static String currency(double amount) {
        return "¥" + money(amount);
    }

    // ------------------------------------------------------------------

    private Txn create(String date, String kind, String note, String account,
                       String toAccount, String category, double amount,
                       List<Posting> postings) {
        if (amount <= 0 || Double.isNaN(amount) || Double.isInfinite(amount)) return null;
        if (postings == null || postings.size() < 2) return null;
        double debit = 0;
        double credit = 0;
        for (Posting posting : postings) {
            debit += posting.debit;
            credit += posting.credit;
        }
        if (Math.abs(debit - credit) > 0.005) return null;
        Txn txn = new Txn(UUID.randomUUID().toString(),
                date == null || date.isEmpty() ? today() : date,
                kind, note, account, toAccount, category, amount,
                System.currentTimeMillis(), postings);
        synchronized (LOCK) {
            JSONArray array = loadTxns();
            array.put(txn.toJson());
            saveTxns(array);
        }
        return txn;
    }

    private static List<Posting> postings(Posting first, Posting second) {
        List<Posting> out = new ArrayList<>();
        out.add(first);
        out.add(second);
        return out;
    }

    private static Account resolveMoney(String value, String fallback) {
        Account account = account(value);
        if (account != null && (account.isAsset() || account.isLiability())) {
            return account;
        }
        return BY_ID.get(fallback);
    }

    private static Account resolveIncome(String value) {
        Account account = account(value);
        return account != null && account.isIncome()
                ? account : BY_ID.get("other_income");
    }

    private static Account resolveExpense(String value) {
        Account account = account(value);
        return account != null && account.isExpense()
                ? account : BY_ID.get("other_expense");
    }

    private void migrateIfNeeded() {
        synchronized (LOCK) {
            if (preferences.getBoolean(KEY_MIGRATED, false)) return;
            JSONArray old;
            try {
                old = new JSONArray(preferences.getString(OLD_KEY, "[]"));
            } catch (Exception error) {
                old = new JSONArray();
            }
            JSONArray target = loadTxns();
            for (int i = 0; i < old.length(); i++) {
                JSONObject object = old.optJSONObject(i);
                if (object == null) continue;
                double amount = object.optDouble("amount", 0);
                if (amount <= 0) continue;
                boolean income = "income".equals(object.optString("type"));
                String category = income ? "other_income" : "other_expense";
                List<Posting> postings = income
                        ? postings(new Posting("cash", amount, 0),
                        new Posting(category, 0, amount))
                        : postings(new Posting(category, amount, 0),
                        new Posting("cash", 0, amount));
                Txn txn = new Txn(UUID.randomUUID().toString(),
                        object.optString("date"), income ? "income" : "expense",
                        object.optString("note"), "cash", null, category,
                        amount, object.optLong("created", System.currentTimeMillis()),
                        postings);
                target.put(txn.toJson());
            }
            saveTxns(target);
            preferences.edit().putBoolean(KEY_MIGRATED, true).apply();
        }
    }

    private JSONArray loadTxns() {
        try {
            return new JSONArray(preferences.getString(KEY_TXNS, "[]"));
        } catch (Exception ignored) {
            return new JSONArray();
        }
    }

    private void saveTxns(JSONArray array) {
        preferences.edit().putString(KEY_TXNS, array.toString()).apply();
    }
}
