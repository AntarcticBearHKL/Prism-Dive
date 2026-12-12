package com.cream.launcher;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/** SQLite-backed RAG memory: versions, conflicts, calls and vectors. */
final class MemoryStore extends SQLiteOpenHelper {

    private static final String DB_NAME = "ragmem.db";
    private static final int DB_VERSION = 1;
    private static volatile MemoryStore instance;

    static final class Memory {
        String id = "";
        String content = "";
        String type = "fact";
        String scope = "user";
        String source = "";
        double importance = 0.5;
        double confidence = 0.8;
        String status = "active";
        int version = 1;
        String supersedes = "";
        long createdAt;
        long updatedAt;
        long lastUsedAt;
        int useCount;
        String tokens = "";
        float[] embedding;
        String embeddingModel = "";
    }

    static final class Conflict {
        String id = "";
        String newMemoryId = "";
        String oldMemoryIds = "";
        String status = "open";
        String decision = "";
        String reason = "";
        String analysis = "";
        long createdAt;
        long updatedAt;
    }

    static final class Call {
        long id;
        String threadId = "";
        String action = "";
        String query = "";
        String detail = "";
        long latencyMs;
        long createdAt;
    }

    static synchronized MemoryStore get(Context context) {
        if (instance == null) {
            instance = new MemoryStore(context.getApplicationContext());
        }
        return instance;
    }

    private MemoryStore(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE memories ("
                + "id TEXT PRIMARY KEY, content TEXT, type TEXT, scope TEXT, source TEXT,"
                + "importance REAL, confidence REAL, status TEXT, version INTEGER,"
                + "supersedes TEXT, created_at INTEGER, updated_at INTEGER,"
                + "last_used_at INTEGER, use_count INTEGER, tokens TEXT,"
                + "embedding BLOB, embedding_model TEXT)");
        db.execSQL("CREATE INDEX idx_memory_status ON memories(status)");
        db.execSQL("CREATE TABLE conflicts ("
                + "id TEXT PRIMARY KEY, new_memory_id TEXT, old_memory_ids TEXT,"
                + "status TEXT, decision TEXT, reason TEXT, analysis TEXT,"
                + "created_at INTEGER, updated_at INTEGER)");
        db.execSQL("CREATE TABLE memory_calls ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT, thread_id TEXT, action TEXT,"
                + "query TEXT, detail TEXT, latency_ms INTEGER, created_at INTEGER)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // v1 has no migrations yet.
    }

    synchronized void insert(Memory memory) {
        ContentValues values = values(memory);
        getWritableDatabase().insertWithOnConflict(
                "memories", null, values, SQLiteDatabase.CONFLICT_REPLACE);
    }

    synchronized void update(Memory memory) {
        getWritableDatabase().update("memories", values(memory),
                "id=?", new String[]{memory.id});
    }

    private ContentValues values(Memory memory) {
        ContentValues values = new ContentValues();
        values.put("id", memory.id);
        values.put("content", memory.content);
        values.put("type", memory.type);
        values.put("scope", memory.scope);
        values.put("source", memory.source);
        values.put("importance", memory.importance);
        values.put("confidence", memory.confidence);
        values.put("status", memory.status);
        values.put("version", memory.version);
        values.put("supersedes", memory.supersedes == null ? "" : memory.supersedes);
        values.put("created_at", memory.createdAt);
        values.put("updated_at", memory.updatedAt);
        values.put("last_used_at", memory.lastUsedAt);
        values.put("use_count", memory.useCount);
        values.put("tokens", memory.tokens);
        values.put("embedding", floatsToBytes(memory.embedding));
        values.put("embedding_model", memory.embeddingModel == null
                ? "" : memory.embeddingModel);
        return values;
    }

    synchronized Memory get(String id) {
        if (id == null || id.isEmpty()) return null;
        try (Cursor cursor = getReadableDatabase().query("memories", null,
                "id=?", new String[]{id}, null, null, null, "1")) {
            return cursor.moveToFirst() ? read(cursor) : null;
        }
    }

    synchronized List<Memory> active() {
        return queryMemories("status IN ('active','disputed')");
    }

    synchronized List<Memory> all() {
        return queryMemories(null);
    }

    synchronized List<Memory> visible() {
        return queryMemories("status != 'deleted'");
    }

    synchronized List<Memory> searchable() {
        return queryMemories("status IN ('active','disputed') AND embedding IS NOT NULL");
    }

    private List<Memory> queryMemories(String where) {
        List<Memory> out = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query("memories", null,
                where, null, null, null, "updated_at DESC")) {
            while (cursor.moveToNext()) out.add(read(cursor));
        }
        return out;
    }

    synchronized void setStatus(String id, String status, String supersedes) {
        ContentValues values = new ContentValues();
        values.put("status", status);
        values.put("updated_at", System.currentTimeMillis());
        if (supersedes != null) values.put("supersedes", supersedes);
        getWritableDatabase().update("memories", values, "id=?", new String[]{id});
    }

    synchronized int activeCount() {
        try (Cursor cursor = getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM memories WHERE status IN ('active','disputed')", null)) {
            return cursor.moveToFirst() ? cursor.getInt(0) : 0;
        }
    }

    synchronized void recordCall(String threadId, String action, String query,
                                 String detail, long latencyMs) {
        ContentValues values = new ContentValues();
        values.put("thread_id", threadId == null ? "" : threadId);
        values.put("action", action == null ? "" : action);
        values.put("query", query == null ? "" : query);
        values.put("detail", detail == null ? "" : detail);
        values.put("latency_ms", latencyMs);
        values.put("created_at", System.currentTimeMillis());
        getWritableDatabase().insert("memory_calls", null, values);
    }

    synchronized List<Call> calls(int limit) {
        List<Call> out = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query("memory_calls", null,
                null, null, null, null, "id DESC", String.valueOf(Math.max(1, limit)))) {
            while (cursor.moveToNext()) {
                Call call = new Call();
                call.id = cursor.getLong(cursor.getColumnIndexOrThrow("id"));
                call.threadId = cursor.getString(cursor.getColumnIndexOrThrow("thread_id"));
                call.action = cursor.getString(cursor.getColumnIndexOrThrow("action"));
                call.query = cursor.getString(cursor.getColumnIndexOrThrow("query"));
                call.detail = cursor.getString(cursor.getColumnIndexOrThrow("detail"));
                call.latencyMs = cursor.getLong(cursor.getColumnIndexOrThrow("latency_ms"));
                call.createdAt = cursor.getLong(cursor.getColumnIndexOrThrow("created_at"));
                out.add(call);
            }
        }
        return out;
    }

    synchronized void insertConflict(Conflict conflict) {
        ContentValues values = conflictValues(conflict);
        getWritableDatabase().insertWithOnConflict(
                "conflicts", null, values, SQLiteDatabase.CONFLICT_REPLACE);
    }

    synchronized void updateConflict(Conflict conflict) {
        getWritableDatabase().update("conflicts", conflictValues(conflict),
                "id=?", new String[]{conflict.id});
    }

    private ContentValues conflictValues(Conflict conflict) {
        ContentValues values = new ContentValues();
        values.put("id", conflict.id);
        values.put("new_memory_id", conflict.newMemoryId);
        values.put("old_memory_ids", conflict.oldMemoryIds);
        values.put("status", conflict.status);
        values.put("decision", conflict.decision);
        values.put("reason", conflict.reason);
        values.put("analysis", conflict.analysis);
        values.put("created_at", conflict.createdAt);
        values.put("updated_at", conflict.updatedAt);
        return values;
    }

    synchronized List<Conflict> conflicts() {
        List<Conflict> out = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query("conflicts", null,
                null, null, null, null, "created_at DESC")) {
            while (cursor.moveToNext()) {
                Conflict conflict = new Conflict();
                conflict.id = cursor.getString(cursor.getColumnIndexOrThrow("id"));
                conflict.newMemoryId = cursor.getString(
                        cursor.getColumnIndexOrThrow("new_memory_id"));
                conflict.oldMemoryIds = cursor.getString(
                        cursor.getColumnIndexOrThrow("old_memory_ids"));
                conflict.status = cursor.getString(cursor.getColumnIndexOrThrow("status"));
                conflict.decision = cursor.getString(cursor.getColumnIndexOrThrow("decision"));
                conflict.reason = cursor.getString(cursor.getColumnIndexOrThrow("reason"));
                conflict.analysis = cursor.getString(cursor.getColumnIndexOrThrow("analysis"));
                conflict.createdAt = cursor.getLong(
                        cursor.getColumnIndexOrThrow("created_at"));
                conflict.updatedAt = cursor.getLong(
                        cursor.getColumnIndexOrThrow("updated_at"));
                out.add(conflict);
            }
        }
        return out;
    }

    private Memory read(Cursor cursor) {
        Memory memory = new Memory();
        memory.id = cursor.getString(cursor.getColumnIndexOrThrow("id"));
        memory.content = cursor.getString(cursor.getColumnIndexOrThrow("content"));
        memory.type = cursor.getString(cursor.getColumnIndexOrThrow("type"));
        memory.scope = cursor.getString(cursor.getColumnIndexOrThrow("scope"));
        memory.source = cursor.getString(cursor.getColumnIndexOrThrow("source"));
        memory.importance = cursor.getDouble(cursor.getColumnIndexOrThrow("importance"));
        memory.confidence = cursor.getDouble(cursor.getColumnIndexOrThrow("confidence"));
        memory.status = cursor.getString(cursor.getColumnIndexOrThrow("status"));
        memory.version = cursor.getInt(cursor.getColumnIndexOrThrow("version"));
        memory.supersedes = cursor.getString(cursor.getColumnIndexOrThrow("supersedes"));
        memory.createdAt = cursor.getLong(cursor.getColumnIndexOrThrow("created_at"));
        memory.updatedAt = cursor.getLong(cursor.getColumnIndexOrThrow("updated_at"));
        memory.lastUsedAt = cursor.getLong(cursor.getColumnIndexOrThrow("last_used_at"));
        memory.useCount = cursor.getInt(cursor.getColumnIndexOrThrow("use_count"));
        memory.tokens = cursor.getString(cursor.getColumnIndexOrThrow("tokens"));
        memory.embedding = bytesToFloats(cursor.getBlob(
                cursor.getColumnIndexOrThrow("embedding")));
        memory.embeddingModel = cursor.getString(
                cursor.getColumnIndexOrThrow("embedding_model"));
        return memory;
    }

    static byte[] floatsToBytes(float[] floats) {
        if (floats == null || floats.length == 0) return null;
        ByteBuffer buffer = ByteBuffer.allocate(floats.length * 4);
        for (float value : floats) buffer.putFloat(value);
        return buffer.array();
    }

    static float[] bytesToFloats(byte[] bytes) {
        if (bytes == null || bytes.length < 4) return null;
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        float[] floats = new float[bytes.length / 4];
        for (int i = 0; i < floats.length; i++) floats[i] = buffer.getFloat();
        return floats;
    }
}
