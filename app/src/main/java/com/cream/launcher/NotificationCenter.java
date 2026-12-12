package com.cream.launcher;

import android.app.Notification;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcelable;
import android.service.notification.StatusBarNotification;
import android.util.AtomicFile;
import android.util.Log;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Notifications are captured here and removed from the system shade. This
 * store is what the home notification report reads, so a notification keeps
 * existing after its system copy is gone.
 */
public final class NotificationCenter {
    private static final String TAG = "CreamNotifications";
    private static final String FILE_NAME = "notification_cards.json";
    private static final String HISTORY_FILE = "notification_history.json";
    private static final int MAX_ITEMS = 200;
    private static final int MAX_HISTORY = 800;

    public interface Listener {
        void onNotificationsChanged();
    }

    public static final class Item {
        public String id = "";
        public String key = "";
        public String packageName = "";
        public String appLabel = "";
        public String title = "";
        public String body = "";
        public String category = "";
        public long postTime;
        public int number;

        JSONObject toJson() {
            JSONObject json = new JSONObject();
            try {
                json.put("id", id);
                json.put("key", key);
                json.put("package", packageName);
                json.put("app", appLabel);
                json.put("title", title);
                json.put("body", body);
                json.put("category", category);
                json.put("post_time", postTime);
                json.put("number", number);
            } catch (Exception ignored) {
            }
            return json;
        }

        static Item fromJson(JSONObject json) {
            if (json == null) return null;
            Item item = new Item();
            item.id = json.optString("id", "");
            item.key = json.optString("key", "");
            if (item.id.isEmpty()) item.id = item.key;
            item.packageName = json.optString("package", "");
            item.appLabel = json.optString("app", "");
            item.title = json.optString("title", "");
            item.body = json.optString("body", "");
            item.category = json.optString("category", "");
            item.postTime = json.optLong("post_time", 0L);
            item.number = json.optInt("number", 0);
            return item.id.isEmpty() ? null : item;
        }
    }

    private static volatile NotificationCenter instance;

    private final Context context;
    private final AtomicFile file;
    private final AtomicFile historyFile;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService saveExecutor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean itemsSavePending = new AtomicBoolean(false);
    private final AtomicBoolean historySavePending = new AtomicBoolean(false);
    private final Object saveLock = new Object();
    private final LinkedHashMap<String, Item> items = new LinkedHashMap<>();
    private final LinkedHashMap<String, Item> history = new LinkedHashMap<>();
    private final Map<String, StatusBarNotification> live = new HashMap<>();
    private final Map<String, String> labels = new HashMap<>();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private long captureCounter;

    public static NotificationCenter getInstance(Context context) {
        if (instance == null) {
            synchronized (NotificationCenter.class) {
                if (instance == null) {
                    instance = new NotificationCenter(context.getApplicationContext());
                }
            }
        }
        return instance;
    }

    private NotificationCenter(Context context) {
        this.context = context;
        file = new AtomicFile(new File(context.getFilesDir(), FILE_NAME));
        historyFile = new AtomicFile(new File(context.getFilesDir(), HISTORY_FILE));
        load();
        loadHistory();
        if (history.isEmpty() && !items.isEmpty()) {
            history.putAll(items);
            scheduleHistorySave();
        }
    }

    public void addListener(Listener value) {
        if (value == null) return;
        if (!listeners.contains(value)) listeners.add(value);
        value.onNotificationsChanged();
    }

    public void removeListener(Listener value) {
        if (value != null) listeners.remove(value);
    }

    /** Parse one posted notification into a report row, then it can be cancelled. */
    public Item capture(StatusBarNotification sbn) {
        if (sbn == null) return null;
        Notification notification = sbn.getNotification();
        if (notification == null) return null;

        Item item = new Item();
        item.key = sbn.getKey();
        item.packageName = sbn.getPackageName();
        item.appLabel = appLabel(item.packageName);
        item.postTime = sbn.getPostTime() > 0L
                ? sbn.getPostTime() : System.currentTimeMillis();
        item.number = notification.number;
        item.category = notification.category == null ? "" : notification.category;

        Bundle extras = notification.extras;
        if (extras != null) {
            item.title = textOf(extras.getCharSequence(Notification.EXTRA_TITLE));
            if (item.title.isEmpty()) {
                item.title = textOf(extras.getCharSequence(Notification.EXTRA_TITLE_BIG));
            }
            item.body = textOf(extras.getCharSequence(Notification.EXTRA_TEXT));
            if (item.body.isEmpty()) {
                item.body = textOf(extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
            }
            if (item.body.isEmpty()) {
                item.body = textOf(extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT));
            }
            if (item.body.isEmpty()) {
                CharSequence[] lines = extras.getCharSequenceArray(
                        Notification.EXTRA_TEXT_LINES);
                if (lines != null) {
                    StringBuilder builder = new StringBuilder();
                    for (int i = 0; i < lines.length && i < 2; i++) {
                        String line = textOf(lines[i]);
                        if (line.isEmpty()) continue;
                        if (builder.length() > 0) builder.append("  ·  ");
                        builder.append(line);
                    }
                    item.body = builder.toString();
                }
            }
            if (item.body.isEmpty()) {
                Parcelable[] messages = extras.getParcelableArray(
                        Notification.EXTRA_MESSAGES);
                if (messages != null && messages.length > 0) {
                    Parcelable last = messages[messages.length - 1];
                    if (last instanceof Bundle) {
                        Bundle message = (Bundle) last;
                        String sender = textOf(message.getCharSequence("sender"));
                        String text = textOf(message.getCharSequence("text"));
                        item.body = sender.isEmpty() ? text : sender + "：" + text;
                    }
                }
            }
        }
        if (item.title.isEmpty() && item.body.isEmpty()) return null;

        synchronized (this) {
            // Every new state is kept. Only an exact repost inside five
            // seconds is ignored so progress updates do not double up.
            Item previous = latestForKey(item.key);
            if (previous != null && sameContent(previous, item)
                    && Math.abs(item.postTime - previous.postTime) < 5_000L) {
                return null;
            }
            item.id = item.key + "#" + item.postTime + "#" + (++captureCounter);
            items.put(item.id, item);
            history.put(item.id, item);
            live.put(item.id, sbn);
            trim();
            trimHistory();
        }
        scheduleSave();
        scheduleHistorySave();
        notifyChanged();
        return item;
    }

    private Item latestForKey(String key) {
        Item latest = null;
        for (Item item : items.values()) {
            if (!key.equals(item.key)) continue;
            if (latest == null || item.postTime >= latest.postTime) latest = item;
        }
        return latest;
    }

    private static boolean sameContent(Item first, Item second) {
        return first.title.equals(second.title) && first.body.equals(second.body);
    }

    public synchronized List<Item> list() {
        List<Item> copy = new ArrayList<>(items.values());
        copy.sort(Comparator.comparingLong((Item item) -> item.postTime).reversed());
        return copy;
    }

    /** Everything ever captured for the report log, even after the card is cleared. */
    public synchronized List<Item> history() {
        List<Item> copy = new ArrayList<>(history.values());
        copy.sort(Comparator.comparingLong((Item item) -> item.postTime).reversed());
        return copy;
    }

    @Nullable
    public synchronized StatusBarNotification live(String id) {
        return id == null ? null : live.get(id);
    }

    public void remove(String id) {
        if (id == null) return;
        synchronized (this) {
            if (items.remove(id) == null && live.remove(id) == null) return;
            live.remove(id);
        }
        scheduleSave();
        notifyChanged();
    }

    public void clear() {
        synchronized (this) {
            if (items.isEmpty() && live.isEmpty()) return;
            items.clear();
            live.clear();
        }
        scheduleSave();
        notifyChanged();
    }

    private void trim() {
        if (items.size() <= MAX_ITEMS) return;
        List<Map.Entry<String, Item>> sorted = new ArrayList<>(items.entrySet());
        sorted.sort(Comparator.comparingLong(entry -> entry.getValue().postTime));
        int remove = items.size() - MAX_ITEMS;
        for (int i = 0; i < remove && i < sorted.size(); i++) {
            String key = sorted.get(i).getKey();
            items.remove(key);
            live.remove(key);
        }
    }

    private void trimHistory() {
        if (history.size() <= MAX_HISTORY) return;
        List<Map.Entry<String, Item>> sorted = new ArrayList<>(history.entrySet());
        sorted.sort(Comparator.comparingLong(entry -> entry.getValue().postTime));
        int remove = history.size() - MAX_HISTORY;
        for (int i = 0; i < remove && i < sorted.size(); i++) {
            history.remove(sorted.get(i).getKey());
        }
    }

    private void notifyChanged() {
        for (Listener listener : listeners) {
            mainHandler.post(listener::onNotificationsChanged);
        }
    }

    private void scheduleSave() {
        // Keep the row in memory immediately, but write off the main thread.
        if (!itemsSavePending.compareAndSet(false, true)) return;
        try {
            saveExecutor.execute(() -> {
                try {
                    saveNow();
                } finally {
                    itemsSavePending.set(false);
                }
            });
        } catch (Exception error) {
            itemsSavePending.set(false);
        }
    }

    private void saveNow() {
        JSONArray array = new JSONArray();
        synchronized (this) {
            for (Item item : items.values()) array.put(item.toJson());
        }
        synchronized (saveLock) {
            FileOutputStream output = null;
            try {
                output = file.startWrite();
                output.write(array.toString().getBytes(StandardCharsets.UTF_8));
                file.finishWrite(output);
            } catch (Exception error) {
                if (output != null) file.failWrite(output);
                Log.w(TAG, "Unable to save notification report", error);
            }
        }
    }

    private void scheduleHistorySave() {
        if (!historySavePending.compareAndSet(false, true)) return;
        try {
            saveExecutor.execute(() -> {
                try {
                    saveHistoryNow();
                } finally {
                    historySavePending.set(false);
                }
            });
        } catch (Exception error) {
            historySavePending.set(false);
        }
    }

    private void saveHistoryNow() {
        JSONArray array = new JSONArray();
        synchronized (this) {
            for (Item item : history.values()) array.put(item.toJson());
        }
        synchronized (saveLock) {
            FileOutputStream output = null;
            try {
                output = historyFile.startWrite();
                output.write(array.toString().getBytes(StandardCharsets.UTF_8));
                historyFile.finishWrite(output);
            } catch (Exception error) {
                if (output != null) historyFile.failWrite(output);
                Log.w(TAG, "Unable to save notification history", error);
            }
        }
    }

    private void load() {
        if (!file.getBaseFile().exists()) return;
        FileInputStream input = null;
        try {
            input = file.openRead();
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
            JSONArray saved = new JSONArray(output.toString(StandardCharsets.UTF_8.name()));
            for (int i = 0; i < saved.length(); i++) {
                Item item = Item.fromJson(saved.optJSONObject(i));
                if (item != null) items.put(item.key, item);
            }
        } catch (Exception error) {
            Log.w(TAG, "Unable to load notification report", error);
        } finally {
            if (input != null) {
                try {
                    input.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private void loadHistory() {
        if (!historyFile.getBaseFile().exists()) return;
        FileInputStream input = null;
        try {
            input = historyFile.openRead();
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
            JSONArray saved = new JSONArray(output.toString(StandardCharsets.UTF_8.name()));
            for (int i = 0; i < saved.length(); i++) {
                Item item = Item.fromJson(saved.optJSONObject(i));
                if (item != null) history.put(item.key, item);
            }
        } catch (Exception error) {
            Log.w(TAG, "Unable to load notification history", error);
        } finally {
            if (input != null) {
                try {
                    input.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private String appLabel(String packageName) {
        synchronized (labels) {
            String cached = labels.get(packageName);
            if (cached != null) return cached;
        }
        String label = packageName;
        try {
            ApplicationInfo info = context.getPackageManager()
                    .getApplicationInfo(packageName, 0);
            label = context.getPackageManager().getApplicationLabel(info).toString();
        } catch (Exception ignored) {
            // Keep the package name when no label is available.
        }
        label = label.toUpperCase(Locale.ROOT);
        synchronized (labels) {
            labels.put(packageName, label);
        }
        return label;
    }

    private static String textOf(CharSequence value) {
        return value == null ? "" : value.toString().trim();
    }
}
