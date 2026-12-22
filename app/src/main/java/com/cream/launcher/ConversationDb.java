package com.cream.launcher;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * SQLite source of truth for AI conversations. The backend loop (AgentRun,
 * notification analysis, ...) writes conversation metadata, messages, trace
 * events and tool calls here; frontends (conversation page, chat list) only
 * read from this database and refresh when notified. Every user-visible AI
 * artifact (report, reply, question, ...) is produced by a tool call recorded
 * in {@code tool_calls} and resolved through its surface id.
 */
final class ConversationDb extends SQLiteOpenHelper {
    private static final String TAG = "CreamAiDb";
    private static final String DB_NAME = "ai_conversations.db";
    private static final int DB_VERSION = 1;

    static final String KIND_CHAT = "chat";
    static final String KIND_NOTIFICATION = "notification";

    interface Listener {
        void onConversationChanged(String conversationId);
    }

    private static volatile ConversationDb instance;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();

    static synchronized ConversationDb get(Context context) {
        if (instance == null) {
            instance = new ConversationDb(context.getApplicationContext());
        }
        return instance;
    }

    private ConversationDb(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
    }

    void addListener(Listener listener) {
        if (listener == null) return;
        if (!listeners.contains(listener)) listeners.add(listener);
    }

    void removeListener(Listener listener) {
        if (listener != null) listeners.remove(listener);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE conversations ("
                + "id TEXT PRIMARY KEY,"
                + "title TEXT,"
                + "kind TEXT,"
                + "state INTEGER,"
                + "created_at INTEGER,"
                + "updated_at INTEGER,"
                + "meta_json TEXT)");
        db.execSQL("CREATE TABLE messages ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "conversation_id TEXT NOT NULL,"
                + "seq INTEGER NOT NULL,"
                + "role TEXT,"
                + "content TEXT,"
                + "reasoning TEXT,"
                + "tool_calls TEXT,"
                + "tool_call_id TEXT,"
                + "name TEXT,"
                + "hidden INTEGER,"
                + "raw_json TEXT,"
                + "created_at INTEGER)");
        db.execSQL("CREATE INDEX idx_messages_conv ON messages(conversation_id, seq)");
        db.execSQL("CREATE TABLE events ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "conversation_id TEXT NOT NULL,"
                + "seq INTEGER NOT NULL,"
                + "type TEXT,"
                + "payload TEXT,"
                + "created_at INTEGER)");
        db.execSQL("CREATE INDEX idx_events_conv ON events(conversation_id, seq)");
        db.execSQL("CREATE TABLE tool_calls ("
                + "id TEXT PRIMARY KEY,"
                + "conversation_id TEXT NOT NULL,"
                + "seq INTEGER,"
                + "name TEXT,"
                + "arguments TEXT,"
                + "result TEXT,"
                + "status TEXT,"
                + "surface_id TEXT,"
                + "created_at INTEGER,"
                + "updated_at INTEGER)");
        db.execSQL("CREATE INDEX idx_tool_calls_conv ON tool_calls(conversation_id, seq)");
        db.execSQL("CREATE TABLE surfaces ("
                + "id TEXT PRIMARY KEY,"
                + "conversation_id TEXT,"
                + "call_id TEXT,"
                + "type TEXT,"
                + "status TEXT,"
                + "scope TEXT,"
                + "created_at INTEGER,"
                + "updated_at INTEGER,"
                + "raw_json TEXT)");
        db.execSQL("CREATE INDEX idx_surfaces_conv ON surfaces(conversation_id)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
    }

    /** Persists one AgentRun snapshot (meta, messages, events, tool calls). */
    synchronized void saveAgentRun(JSONObject snapshot) {
        if (snapshot == null) return;
        String id = snapshot.optString("id", "");
        if (id.isEmpty()) return;
        JSONObject meta = new JSONObject();
        try {
            Iterator<String> keys = snapshot.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                if ("messages".equals(key) || "events".equals(key)) continue;
                meta.put(key, snapshot.opt(key));
            }
        } catch (Exception ignored) {
        }
        long now = System.currentTimeMillis();
        writeBundle(id,
                snapshot.optString("title", ""),
                snapshot.optString("kind", KIND_CHAT),
                snapshot.optInt("state", 0),
                snapshot.optLong("created", now),
                snapshot.optLong("updated", now),
                meta,
                snapshot.optJSONArray("messages"),
                snapshot.optJSONArray("events"));
    }

    /**
     * Records a notification-analysis conversation (same schema as chat
     * conversations). Messages and tool calls are stored; trace events are
     * derived from the message stream so every conversation is uniform.
     */
    synchronized void saveNotificationConversation(String id, String title, long createdAt,
                                                   long updatedAt, JSONObject meta,
                                                   JSONArray messages) {
        if (id == null || id.isEmpty()) return;
        JSONArray events = new JSONArray();
        if (messages != null) {
            for (int i = 0; i < messages.length(); i++) {
                JSONObject message = messages.optJSONObject(i);
                if (message == null) continue;
                String role = message.optString("role", "");
                try {
                    if ("user".equals(role)) {
                        events.put(new JSONObject().put("type", "user")
                                .put("text", message.optString("content", "")));
                    } else if ("assistant".equals(role)) {
                        String text = message.optString("content", "");
                        if (!text.trim().isEmpty()) {
                            events.put(new JSONObject().put("type", "assistant").put("text", text));
                        }
                        JSONArray calls = message.optJSONArray("tool_calls");
                        if (calls != null) {
                            for (int j = 0; j < calls.length(); j++) {
                                JSONObject call = calls.optJSONObject(j);
                                if (call == null) continue;
                                JSONObject fn = call.optJSONObject("function");
                                if (fn == null) fn = call;
                                events.put(new JSONObject().put("type", "tool_call")
                                        .put("name", fn.optString("name", "tool"))
                                        .put("arguments", fn.optString("arguments", "{}")));
                            }
                        }
                    } else if ("tool".equals(role)) {
                        events.put(new JSONObject().put("type", "tool_result")
                                .put("name", message.optString("name", "tool"))
                                .put("content", message.optString("content", "{}")));
                    }
                } catch (Exception ignored) {
                }
            }
        }
        writeBundle(id, title == null ? "" : title, KIND_NOTIFICATION, 0,
                createdAt, updatedAt, meta == null ? new JSONObject() : meta, messages, events);
    }

    private void writeBundle(String id, String title, String kind, int state,
                             long createdAt, long updatedAt, JSONObject meta,
                             @Nullable JSONArray messages, @Nullable JSONArray events) {
        SQLiteDatabase db = getWritableDatabase();
        long now = System.currentTimeMillis();
        db.beginTransaction();
        try {
            ContentValues conv = new ContentValues();
            conv.put("id", id);
            conv.put("title", title == null ? "" : title);
            conv.put("kind", kind == null || kind.isEmpty() ? KIND_CHAT : kind);
            conv.put("state", state);
            conv.put("created_at", createdAt);
            conv.put("updated_at", updatedAt);
            conv.put("meta_json", meta == null ? "{}" : meta.toString());
            db.insertWithOnConflict("conversations", null, conv, SQLiteDatabase.CONFLICT_REPLACE);

            db.delete("messages", "conversation_id=?", new String[]{id});
            Map<String, JSONObject> calls = new LinkedHashMap<>();
            int messageCount = messages == null ? 0 : messages.length();
            for (int i = 0; i < messageCount; i++) {
                JSONObject message = messages.optJSONObject(i);
                if (message == null) continue;
                String role = message.optString("role", "");
                ContentValues row = new ContentValues();
                row.put("conversation_id", id);
                row.put("seq", i);
                row.put("role", role);
                row.put("content", message.optString("content", ""));
                row.put("reasoning", message.optString("ui_reasoning", ""));
                JSONArray toolCalls = message.optJSONArray("tool_calls");
                row.put("tool_calls", toolCalls == null ? "" : toolCalls.toString());
                row.put("tool_call_id", message.optString("tool_call_id", ""));
                row.put("name", message.optString("name", ""));
                row.put("hidden", message.optBoolean("ui_hidden", false) ? 1 : 0);
                row.put("raw_json", message.toString());
                row.put("created_at", message.optLong("ui_time", now));
                db.insert("messages", null, row);

                if ("assistant".equals(role) && toolCalls != null) {
                    for (int j = 0; j < toolCalls.length(); j++) {
                        JSONObject call = toolCalls.optJSONObject(j);
                        if (call == null) continue;
                        JSONObject fn = call.optJSONObject("function");
                        if (fn == null) fn = call;
                        String callId = call.optString("id", "");
                        if (callId.isEmpty()) callId = id + "#call#" + i + "#" + j;
                        JSONObject entry = new JSONObject();
                        try {
                            entry.put("id", callId);
                            entry.put("seq", i);
                            entry.put("name", fn.optString("name", ""));
                            entry.put("arguments", fn.optString("arguments", "{}"));
                            entry.put("result", "");
                            entry.put("status", "called");
                            entry.put("surface_id", "");
                            entry.put("created_at", now);
                        } catch (Exception ignored) {
                        }
                        calls.put(callId, entry);
                    }
                } else if ("tool".equals(role)) {
                    String callId = message.optString("tool_call_id", "");
                    JSONObject entry = calls.get(callId);
                    if (entry == null) {
                        entry = new JSONObject();
                        try {
                            entry.put("id", callId.isEmpty() ? id + "#tool#" + i : callId);
                            entry.put("seq", i);
                            entry.put("name", message.optString("name", ""));
                            entry.put("arguments", "{}");
                            entry.put("result", "");
                            entry.put("status", "done");
                            entry.put("surface_id", "");
                            entry.put("created_at", now);
                        } catch (Exception ignored) {
                        }
                        calls.put(callId, entry);
                    }
                    String content = message.optString("content", "");
                    try {
                        entry.put("result", content);
                        entry.put("status", "done");
                        JSONObject parsed = new JSONObject(content);
                        String surfaceId = parsed.optString("surface_id", "");
                        if (!surfaceId.isEmpty()) entry.put("surface_id", surfaceId);
                        if (parsed.has("error")) entry.put("status", "error");
                    } catch (Exception ignored) {
                    }
                    entry.put("updated_at", now);
                }
            }

            db.delete("tool_calls", "conversation_id=?", new String[]{id});
            int callIndex = 0;
            for (JSONObject entry : calls.values()) {
                try {
                    ContentValues row = new ContentValues();
                    row.put("id", entry.optString("id", id + "#call#" + callIndex));
                    row.put("conversation_id", id);
                    row.put("seq", entry.optInt("seq", callIndex));
                    row.put("name", entry.optString("name", ""));
                    row.put("arguments", entry.optString("arguments", "{}"));
                    row.put("result", entry.optString("result", ""));
                    row.put("status", entry.optString("status", "called"));
                    row.put("surface_id", entry.optString("surface_id", ""));
                    row.put("created_at", entry.optLong("created_at", now));
                    row.put("updated_at", entry.optLong("updated_at", entry.optLong("created_at", now)));
                    db.insertWithOnConflict("tool_calls", null, row, SQLiteDatabase.CONFLICT_REPLACE);
                } catch (Exception ignored) {
                }
                callIndex++;
            }

            db.delete("events", "conversation_id=?", new String[]{id});
            int eventCount = events == null ? 0 : events.length();
            for (int i = 0; i < eventCount; i++) {
                JSONObject event = events.optJSONObject(i);
                if (event == null) continue;
                ContentValues row = new ContentValues();
                row.put("conversation_id", id);
                row.put("seq", i);
                row.put("type", event.optString("type", ""));
                row.put("payload", event.toString());
                row.put("created_at", now);
                db.insert("events", null, row);
            }
            db.setTransactionSuccessful();
        } catch (Exception error) {
            Log.w(TAG, "Unable to save conversation " + id, error);
        } finally {
            db.endTransaction();
        }
        notifyConversationChanged(id);
    }

    /** Rebuilds AgentRun snapshots (messages + events from their own tables). */
    synchronized List<JSONObject> loadAgentSnapshots() {
        List<JSONObject> out = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query("conversations", null,
                "kind=?", new String[]{KIND_CHAT}, null, null, "updated_at ASC")) {
            while (cursor.moveToNext()) {
                JSONObject snapshot = snapshotFromCursor(cursor);
                if (snapshot != null) out.add(snapshot);
            }
        } catch (Exception error) {
            Log.w(TAG, "Unable to load conversations", error);
        }
        return out;
    }

    @Nullable
    private JSONObject snapshotFromCursor(Cursor cursor) {
        try {
            String id = cursor.getString(cursor.getColumnIndexOrThrow("id"));
            JSONObject base = new JSONObject(cursor.getString(cursor.getColumnIndexOrThrow("meta_json")));
            base.put("id", id);
            base.put("title", cursor.getString(cursor.getColumnIndexOrThrow("title")));
            base.put("kind", cursor.getString(cursor.getColumnIndexOrThrow("kind")));
            base.put("state", cursor.getInt(cursor.getColumnIndexOrThrow("state")));
            base.put("created", cursor.getLong(cursor.getColumnIndexOrThrow("created_at")));
            base.put("updated", cursor.getLong(cursor.getColumnIndexOrThrow("updated_at")));
            JSONArray messages = new JSONArray();
            try (Cursor rows = getReadableDatabase().query("messages", new String[]{"raw_json"},
                    "conversation_id=?", new String[]{id}, null, null, "seq ASC")) {
                while (rows.moveToNext()) {
                    try {
                        messages.put(new JSONObject(rows.getString(0)));
                    } catch (Exception ignored) {
                    }
                }
            }
            JSONArray events = events(id, -1);
            base.put("messages", messages);
            base.put("events", events);
            return base;
        } catch (Exception error) {
            Log.w(TAG, "Unable to rebuild conversation snapshot", error);
            return null;
        }
    }

    /** Event rows with seq greater than {@code afterSeq} (-1 returns all). */
    JSONArray events(String conversationId, int afterSeq) {
        JSONArray out = new JSONArray();
        if (conversationId == null || conversationId.isEmpty()) return out;
        try (Cursor cursor = getReadableDatabase().query("events", new String[]{"seq", "payload"},
                "conversation_id=? AND seq>?", new String[]{conversationId, String.valueOf(afterSeq)},
                null, null, "seq ASC")) {
            while (cursor.moveToNext()) {
                try {
                    JSONObject event = new JSONObject(cursor.getString(1));
                    event.put("_seq", cursor.getInt(0));
                    out.put(event);
                } catch (Exception ignored) {
                }
            }
        } catch (Exception error) {
            Log.w(TAG, "Unable to load events", error);
        }
        return out;
    }

    /** Canonical messages of one conversation, oldest first. */
    JSONArray messages(String conversationId) {
        JSONArray out = new JSONArray();
        if (conversationId == null || conversationId.isEmpty()) return out;
        try (Cursor cursor = getReadableDatabase().query("messages", new String[]{"raw_json"},
                "conversation_id=?", new String[]{conversationId}, null, null, "seq ASC")) {
            while (cursor.moveToNext()) {
                try {
                    out.put(new JSONObject(cursor.getString(0)));
                } catch (Exception ignored) {
                }
            }
        } catch (Exception error) {
            Log.w(TAG, "Unable to load messages", error);
        }
        return out;
    }

    /** Tool calls of one conversation, in call order. */
    JSONArray toolCalls(String conversationId) {
        JSONArray out = new JSONArray();
        if (conversationId == null || conversationId.isEmpty()) return out;
        try (Cursor cursor = getReadableDatabase().query("tool_calls", null,
                "conversation_id=?", new String[]{conversationId}, null, null, "seq ASC, created_at ASC")) {
            while (cursor.moveToNext()) {
                JSONObject row = new JSONObject();
                try {
                    row.put("id", cursor.getString(cursor.getColumnIndexOrThrow("id")));
                    row.put("name", cursor.getString(cursor.getColumnIndexOrThrow("name")));
                    row.put("arguments", cursor.getString(cursor.getColumnIndexOrThrow("arguments")));
                    row.put("result", cursor.getString(cursor.getColumnIndexOrThrow("result")));
                    row.put("status", cursor.getString(cursor.getColumnIndexOrThrow("status")));
                    row.put("surface_id", cursor.getString(cursor.getColumnIndexOrThrow("surface_id")));
                } catch (Exception ignored) {
                }
                out.put(row);
            }
        } catch (Exception error) {
            Log.w(TAG, "Unable to load tool calls", error);
        }
        return out;
    }

    /** Every tool call of chat conversations, oldest first (for surface rebuild). */
    JSONArray chatToolCalls() {
        JSONArray out = new JSONArray();
        String sql = "SELECT tc.id, tc.conversation_id, tc.name, tc.arguments, tc.result,"
                + " tc.status, tc.created_at, tc.seq FROM tool_calls tc"
                + " JOIN conversations c ON c.id = tc.conversation_id"
                + " WHERE c.kind=? ORDER BY tc.created_at ASC, tc.seq ASC";
        try (Cursor cursor = getReadableDatabase().rawQuery(sql,
                new String[]{KIND_CHAT})) {
            while (cursor.moveToNext()) {
                try {
                    JSONObject row = new JSONObject();
                    row.put("id", cursor.getString(0));
                    row.put("conversation_id", cursor.getString(1));
                    row.put("name", cursor.getString(2));
                    row.put("arguments", cursor.getString(3));
                    row.put("result", cursor.getString(4));
                    row.put("status", cursor.getString(5));
                    row.put("created_at", cursor.getLong(6));
                    row.put("seq", cursor.getInt(7));
                    out.put(row);
                } catch (Exception ignored) {
                }
            }
        } catch (Exception error) {
            Log.w(TAG, "Unable to load chat tool calls", error);
        }
        return out;
    }

    /**
     * Mirrors every tool-created surface (report, reply, question, ...) into
     * the database. Each row keeps conversation_id and call_id so the home
     * stage can always be traced back to the tool call that produced it.
     */
    synchronized void saveSurfaces(JSONArray surfaces) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("surfaces", null, null);
            if (surfaces != null) {
                for (int i = 0; i < surfaces.length(); i++) {
                    JSONObject surface = surfaces.optJSONObject(i);
                    if (surface == null) continue;
                    String id = surface.optString("id", "");
                    if (id.isEmpty()) continue;
                    ContentValues row = new ContentValues();
                    row.put("id", id);
                    row.put("conversation_id", surface.optString("conversation_id", ""));
                    row.put("call_id", surface.optString("call_id", ""));
                    row.put("type", surface.optString("type", ""));
                    row.put("status", surface.optString("status", ""));
                    row.put("scope", surface.optString("scope", ""));
                    row.put("created_at", surface.optLong("created_at", now()));
                    row.put("updated_at", surface.optLong("updated_at", surface.optLong("created_at", now())));
                    row.put("raw_json", surface.toString());
                    db.insertWithOnConflict("surfaces", null, row, SQLiteDatabase.CONFLICT_REPLACE);
                }
            }
            db.setTransactionSuccessful();
        } catch (Exception error) {
            Log.w(TAG, "Unable to save surfaces", error);
        } finally {
            db.endTransaction();
        }
    }

    synchronized JSONArray loadSurfaces() {
        JSONArray out = new JSONArray();
        try (Cursor cursor = getReadableDatabase().query("surfaces", new String[]{"raw_json"},
                null, null, null, null, "created_at ASC, rowid ASC")) {
            while (cursor.moveToNext()) {
                try {
                    out.put(new JSONObject(cursor.getString(0)));
                } catch (Exception ignored) {
                }
            }
        } catch (Exception error) {
            Log.w(TAG, "Unable to load surfaces", error);
        }
        return out;
    }

    private static long now() {
        return System.currentTimeMillis();
    }

    synchronized void deleteConversation(String conversationId) {
        if (conversationId == null || conversationId.isEmpty()) return;
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("conversations", "id=?", new String[]{conversationId});
            db.delete("messages", "conversation_id=?", new String[]{conversationId});
            db.delete("events", "conversation_id=?", new String[]{conversationId});
            db.delete("tool_calls", "conversation_id=?", new String[]{conversationId});
            db.setTransactionSuccessful();
        } catch (Exception error) {
            Log.w(TAG, "Unable to delete conversation", error);
        } finally {
            db.endTransaction();
        }
        notifyConversationChanged(conversationId);
    }

    private void notifyConversationChanged(String conversationId) {
        for (Listener listener : listeners) {
            mainHandler.post(() -> {
                try {
                    listener.onConversationChanged(conversationId);
                } catch (Exception error) {
                    Log.w(TAG, "Conversation listener failed", error);
                }
            });
        }
    }
}
