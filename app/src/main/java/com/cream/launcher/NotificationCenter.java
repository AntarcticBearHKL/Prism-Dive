package com.cream.launcher;

import android.app.Notification;
import android.content.Context;
import android.content.SharedPreferences;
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
    private static final String PREFS = "notification_read_state";
    private static final String KEY_READ_BASELINE = "read_baseline_v1";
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
    private final AtomicBoolean itemsSaveDirty = new AtomicBoolean(false);
    private final AtomicBoolean historySaveDirty = new AtomicBoolean(false);
    private final Object saveLock = new Object();
    private final LinkedHashMap<String, Item> items = new LinkedHashMap<>();
    private final LinkedHashMap<String, Item> history = new LinkedHashMap<>();
    private final Map<String, NotificationArchive.ReadMarker> readMarkers = new HashMap<>();
    private final Map<String, StatusBarNotification> live = new HashMap<>();
    private final Map<String, String> labels = new HashMap<>();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private long captureCounter;
    private volatile String foregroundPackage = "";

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
        readMarkers.putAll(NotificationArchive.get(context).readMarkers());
        if (history.isEmpty() && !items.isEmpty()) {
            history.putAll(items);
            scheduleHistorySave();
        }
        if (!history.isEmpty()) {
            NotificationArchive archive = NotificationArchive.get(context);
            for (Item item : history.values()) archive.record(item);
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
        NotificationArchive.get(context).record(item);
        NotificationRelay.get(context).onCaptured(item);
        if (item.packageName != null && !item.packageName.isEmpty()
                && item.packageName.equals(foregroundPackage)) {
            // The user is already inside this app, so its new notification is
            // seen immediately and should not pile up on the home timeline.
            markPackageReadInternal(item.packageName);
        }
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

    /** Snapshot of the latest read notification per group, keyed by group key. */
    public synchronized Map<String, NotificationArchive.ReadMarker> readMarkers() {
        return new HashMap<>(readMarkers);
    }

    /**
     * Records that the user acknowledged a notification group ("知道了") up to
     * {@code readId}. Notifications that arrive after this marker accumulate
     * into a fresh stack on the home timeline; older ones stay hidden.
     */
    public void markGroupRead(String groupKey, String readId, long readPostTime) {
        if (groupKey == null || groupKey.isEmpty() || readId == null || readId.isEmpty()) {
            return;
        }
        Item target = null;
        synchronized (this) {
            target = items.get(readId);
            if (target == null) target = history.get(readId);
        }
        long now = System.currentTimeMillis();
        NotificationArchive.ReadMarker marker = target != null
                ? markerFor(groupKey, target, now)
                : newReadMarker(groupKey, readId, readPostTime, now);
        if (target != null && marker.readPostTime <= 0L) marker.readPostTime = readPostTime;
        NotificationArchive.get(context).markRead(marker);
        boolean advanced = false;
        synchronized (this) {
            NotificationArchive.ReadMarker existing = readMarkers.get(groupKey);
            if (existing == null || marker.readPostTime >= existing.readPostTime) {
                readMarkers.put(groupKey, marker);
                advanced = true;
            }
        }
        if (advanced) notifyChanged();
    }

    /**
     * One-time baseline for the read-marker feature: every notification group
     * that already exists when this version first runs is marked as read, so
     * only notifications arriving afterwards show up on the home timeline.
     */
    public void ensureReadBaseline() {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (prefs.getBoolean(KEY_READ_BASELINE, false)) return;
        Map<String, Item> latestByGroup = new HashMap<>();
        synchronized (this) {
            for (Item item : history.values()) collectLatestByGroup(latestByGroup, item);
            for (Item item : items.values()) collectLatestByGroup(latestByGroup, item);
        }
        long now = System.currentTimeMillis();
        List<NotificationArchive.ReadMarker> markers = new ArrayList<>();
        for (Map.Entry<String, Item> entry : latestByGroup.entrySet()) {
            Item item = entry.getValue();
            if (item == null) continue;
            markers.add(markerFor(entry.getKey(), item, now));
        }
        if (!markers.isEmpty()) {
            NotificationArchive archive = NotificationArchive.get(context);
            for (NotificationArchive.ReadMarker marker : markers) archive.markRead(marker);
            synchronized (this) {
                for (NotificationArchive.ReadMarker marker : markers) {
                    readMarkers.put(marker.groupKey, marker);
                }
            }
        }
        prefs.edit().putBoolean(KEY_READ_BASELINE, true).commit();
        if (!markers.isEmpty()) notifyChanged();
    }

    /**
     * Called when {@code packageName} comes to the foreground. Every notification
     * group belonging to that app is marked read up to its latest notification,
     * so opening a chat app clears all of its notifications from the timeline.
     */
    public void noteForegroundPackage(String packageName) {
        if (packageName == null) return;
        String pkg = packageName.trim();
        if (pkg.isEmpty()) return;
        if (pkg.equals(context.getPackageName()) || "com.android.systemui".equals(pkg)
                || "android".equals(pkg)) {
            foregroundPackage = "";
            return;
        }
        boolean same = pkg.equals(foregroundPackage);
        foregroundPackage = pkg;
        if (same) return;
        try {
            saveExecutor.execute(() -> markPackageReadInternal(pkg));
        } catch (Exception ignored) {
            markPackageReadInternal(pkg);
        }
    }

    /** Marks every notification group of one package as read (latest item). */
    public void markPackageRead(String packageName) {
        if (packageName == null) return;
        String pkg = packageName.trim();
        if (pkg.isEmpty() || pkg.equals(context.getPackageName())) return;
        markPackageReadInternal(pkg);
    }

    private void markPackageReadInternal(String packageName) {
        Map<String, Item> latestByGroup = new HashMap<>();
        synchronized (this) {
            for (Item item : history.values()) {
                if (item != null && packageName.equals(item.packageName)) {
                    collectLatestByGroup(latestByGroup, item);
                }
            }
            for (Item item : items.values()) {
                if (item != null && packageName.equals(item.packageName)) {
                    collectLatestByGroup(latestByGroup, item);
                }
            }
        }
        if (latestByGroup.isEmpty()) return;
        long now = System.currentTimeMillis();
        boolean changed = false;
        NotificationArchive archive = NotificationArchive.get(context);
        for (Map.Entry<String, Item> entry : latestByGroup.entrySet()) {
            Item item = entry.getValue();
            if (item == null) continue;
            NotificationArchive.ReadMarker marker = markerFor(entry.getKey(), item, now);
            boolean advance;
            synchronized (this) {
                NotificationArchive.ReadMarker existing = readMarkers.get(entry.getKey());
                advance = existing == null || marker.readPostTime >= existing.readPostTime;
            }
            if (!advance) continue;
            archive.markRead(marker);
            synchronized (this) {
                NotificationArchive.ReadMarker existing = readMarkers.get(entry.getKey());
                if (existing == null || marker.readPostTime >= existing.readPostTime) {
                    readMarkers.put(entry.getKey(), marker);
                    changed = true;
                }
            }
        }
        if (changed) notifyChanged();
    }

    private static void collectLatestByGroup(Map<String, Item> latestByGroup, Item item) {
        if (item == null || item.postTime <= 0L) return;
        String title = item.title == null ? "" : item.title.trim();
        String body = item.body == null ? "" : item.body.trim();
        if (title.isEmpty() && body.isEmpty()) return;
        String key = NotificationArchive.groupKey(item.packageName, item.appLabel, item.title);
        Item current = latestByGroup.get(key);
        if (current == null || item.postTime > current.postTime) {
            latestByGroup.put(key, item);
        }
    }

    private static NotificationArchive.ReadMarker markerFor(String groupKey, Item item, long now) {
        NotificationArchive.ReadMarker marker = new NotificationArchive.ReadMarker();
        marker.groupKey = groupKey;
        marker.packageName = item.packageName == null ? "" : item.packageName;
        String app = item.appLabel == null ? "" : item.appLabel.trim();
        String title = item.title == null ? "" : item.title.trim();
        marker.title = title.isEmpty() ? app : title;
        marker.readId = item.id == null ? "" : item.id;
        marker.readPostTime = item.postTime;
        marker.readAt = now;
        return marker;
    }

    private static NotificationArchive.ReadMarker newReadMarker(String groupKey, String readId,
                                                                long readPostTime, long now) {
        NotificationArchive.ReadMarker marker = new NotificationArchive.ReadMarker();
        marker.groupKey = groupKey;
        marker.readId = readId;
        marker.readPostTime = readPostTime;
        marker.readAt = now;
        return marker;
    }

    /** Adds a local demo notification without touching the system shade. */
    public boolean addSimulated(String id, String packageName, String appLabel,
                                String title, String body, long postTime) {
        if (id == null || id.isEmpty()) return false;
        Item item = new Item();
        item.id = id;
        item.key = "sim:" + id;
        item.packageName = packageName == null ? "" : packageName;
        item.appLabel = appLabel == null ? "" : appLabel;
        item.title = title == null ? "" : title;
        item.body = body == null ? "" : body;
        item.postTime = postTime > 0L ? postTime : System.currentTimeMillis();
        item.number = 1;
        synchronized (this) {
            if (items.containsKey(id) || history.containsKey(id)) return false;
            items.put(item.id, item);
            history.put(item.id, item);
            trim();
            trimHistory();
        }
        scheduleSave();
        scheduleHistorySave();
        notifyChanged();
        NotificationArchive.get(context).record(item);
        return true;
    }

    @Nullable
    public synchronized StatusBarNotification live(String id) {
        return id == null ? null : live.get(id);
    }

    public void remove(String id) {
        if (id == null) return;
        Item removed = null;
        synchronized (this) {
            removed = items.remove(id);
            if (removed == null && live.remove(id) == null) return;
            live.remove(id);
        }
        scheduleSave();
        notifyChanged();
        if (removed != null) {
            NotificationRelay.get(context).cancelIfEmpty(
                    removed.packageName, removed.title);
        }
    }

    public void clear() {
        synchronized (this) {
            if (items.isEmpty() && live.isEmpty()) return;
            items.clear();
            live.clear();
        }
        scheduleSave();
        notifyChanged();
        NotificationRelay.get(context).cancelAll();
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
        // Mark dirty so every change is flushed even when several removals or
        // additions land while one write is already in flight.
        itemsSaveDirty.set(true);
        if (!itemsSavePending.compareAndSet(false, true)) return;
        try {
            saveExecutor.execute(() -> {
                try {
                    while (itemsSaveDirty.getAndSet(false)) {
                        saveNow();
                    }
                } finally {
                    itemsSavePending.set(false);
                    if (itemsSaveDirty.get()) scheduleSave();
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
        historySaveDirty.set(true);
        if (!historySavePending.compareAndSet(false, true)) return;
        try {
            saveExecutor.execute(() -> {
                try {
                    while (historySaveDirty.getAndSet(false)) {
                        saveHistoryNow();
                    }
                } finally {
                    historySavePending.set(false);
                    if (historySaveDirty.get()) scheduleHistorySave();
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
                if (item != null) items.put(item.id, item);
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
                if (item != null) history.put(item.id, item);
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
