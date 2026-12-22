package com.cream.launcher;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Durable store for agent surfaces. It is the bridge between a paused tool call,
 * the home stage, and the conversation thread: every answer carries only a
 * surface id, and this store resolves who owns it.
 */
public final class AgentSurfaceStore {
    private static final String TAG = "CreamSurfaces";
    private static final String FILE_NAME = "agent_surfaces.json";
    private static final int MAX_SURFACES = 200;

    public interface Listener {
        void onSurfacesChanged();
    }

    private static volatile AgentSurfaceStore instance;

    private final Context context;
    private final AtomicFile file;
    private final ConversationDb db;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final LinkedHashMap<String, AgentSurface> surfaces = new LinkedHashMap<>();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();

    public static AgentSurfaceStore getInstance(Context context) {
        if (instance == null) {
            synchronized (AgentSurfaceStore.class) {
                if (instance == null) {
                    instance = new AgentSurfaceStore(context.getApplicationContext());
                }
            }
        }
        return instance;
    }

    private AgentSurfaceStore(Context context) {
        this.context = context.getApplicationContext();
        file = new AtomicFile(new File(this.context.getFilesDir(), FILE_NAME));
        db = ConversationDb.get(this.context);
        load();
    }

    public void addListener(Listener value) {
        if (value == null) return;
        if (!listeners.contains(value)) listeners.add(value);
        value.onSurfacesChanged();
    }

    public void removeListener(Listener value) {
        if (value != null) listeners.remove(value);
    }

    public synchronized void put(AgentSurface surface) {
        if (surface == null) return;
        surfaces.put(surface.id, surface);
        trim();
        save();
        notifyChanged();
    }

    public synchronized void update(AgentSurface surface) {
        if (surface == null) return;
        surface.updatedAt = System.currentTimeMillis();
        surfaces.put(surface.id, surface);
        save();
        notifyChanged();
    }

    @Nullable
    public synchronized AgentSurface get(String id) {
        return id == null ? null : surfaces.get(id);
    }

    @Nullable
    public synchronized AgentSurface waitingForConversation(String conversationId) {
        AgentSurface best = null;
        for (AgentSurface surface : surfaces.values()) {
            if (!surface.isWaiting()) continue;
            if (conversationId != null && !conversationId.equals(surface.conversationId)) {
                continue;
            }
            if (best == null || surface.updatedAt > best.updatedAt) best = surface;
        }
        return best;
    }

    public synchronized List<AgentSurface> forConversation(String conversationId) {
        List<AgentSurface> result = new ArrayList<>();
        for (AgentSurface surface : surfaces.values()) {
            if (conversationId == null || conversationId.equals(surface.conversationId)) {
                result.add(surface);
            }
        }
        result.sort(Comparator.comparingLong(surface -> surface.createdAt));
        return result;
    }

    /** Every surface ever kept, newest first, for the report log. */
    public synchronized List<AgentSurface> allSurfaces() {
        List<AgentSurface> result = new ArrayList<>(surfaces.values());
        result.sort(Comparator.comparingLong(
                (AgentSurface surface) -> surface.updatedAt).reversed());
        return result;
    }

    /** Waiting questions/confirmations first; otherwise the newest home report. */
    @Nullable
    public synchronized AgentSurface activeHomeSurface() {
        List<AgentSurface> all = activeHomeSurfaces();
        return all.isEmpty() ? null : all.get(0);
    }

    /**
     * Every live home surface, waiting first, then newest report first. This
     * is the order the home deck pages through.
     */
    public synchronized List<AgentSurface> activeHomeSurfaces() {
        List<AgentSurface> waiting = new ArrayList<>();
        List<AgentSurface> active = new ArrayList<>();
        for (AgentSurface surface : surfaces.values()) {
            if (!AgentSurface.SCOPE_HOME.equals(surface.scope)) continue;
            if (surface.isWaiting()) {
                waiting.add(surface);
            } else if (AgentSurface.STATUS_ACTIVE.equals(surface.status)) {
                active.add(surface);
            }
        }
        Comparator<AgentSurface> newestFirst =
                Comparator.comparingLong((AgentSurface surface) -> surface.updatedAt).reversed();
        waiting.sort(newestFirst);
        active.sort(newestFirst);
        waiting.addAll(active);
        return waiting;
    }

    public synchronized void markAnswered(AgentSurface surface, String actionId,
                                          String value, String label) {
        if (surface == null) return;
        surface.markAnswered(actionId, value, label);
        surfaces.put(surface.id, surface);
        save();
        notifyChanged();
    }

    public synchronized void dismiss(AgentSurface surface, String reason) {
        if (surface == null) return;
        surface.markDismissed(reason);
        surfaces.put(surface.id, surface);
        save();
        notifyChanged();
    }

    /** Archives one or more report/reply surfaces (they stay in the archive page). */
    public synchronized void archiveAll(List<AgentSurface> targets) {
        if (targets == null || targets.isEmpty()) return;
        boolean changed = false;
        for (AgentSurface target : targets) {
            if (target == null || target.id == null) continue;
            AgentSurface current = surfaces.get(target.id);
            if (current == null) continue;
            if (AgentSurface.STATUS_ARCHIVED.equals(current.status)) continue;
            current.markArchived();
            changed = true;
        }
        if (changed) {
            save();
            notifyChanged();
        }
    }

    /** Restores a surface's previous status (used by the home undo action). */
    public synchronized void restoreStatus(String id, String status, long updatedAt) {
        if (id == null) return;
        AgentSurface surface = surfaces.get(id);
        if (surface == null) return;
        surface.status = status == null || status.isEmpty()
                ? AgentSurface.STATUS_ACTIVE : status;
        surface.updatedAt = updatedAt;
        try {
            surface.state.remove("archived_at");
        } catch (Exception ignored) {
        }
        save();
        notifyChanged();
    }

    public synchronized void supersede(AgentSurface surface, String note) {
        if (surface == null) return;
        surface.markSuperseded(note);
        surfaces.put(surface.id, surface);
        save();
        notifyChanged();
    }

    public synchronized void removeForConversation(String conversationId) {
        if (conversationId == null) return;
        boolean changed = false;
        for (AgentSurface surface : new ArrayList<>(surfaces.values())) {
            if (!conversationId.equals(surface.conversationId)) continue;
            if (surface.isWaiting()) {
                surface.markDismissed("conversation removed");
            } else {
                surface.markSuperseded("conversation removed");
            }
            surfaces.put(surface.id, surface);
            changed = true;
        }
        if (changed) {
            save();
            notifyChanged();
        }
    }

    public synchronized void remove(String id) {
        if (id == null) return;
        if (surfaces.remove(id) != null) {
            save();
            notifyChanged();
        }
    }

    private void trim() {
        if (surfaces.size() <= MAX_SURFACES) return;
        List<AgentSurface> old = new ArrayList<>();
        for (AgentSurface surface : surfaces.values()) {
            if (!surface.isWaiting()) old.add(surface);
        }
        old.sort(Comparator.comparingLong(surface -> surface.updatedAt));
        for (AgentSurface surface : old) {
            if (surfaces.size() <= MAX_SURFACES) break;
            surfaces.remove(surface.id);
        }
    }

    private void notifyChanged() {
        for (Listener value : listeners) {
            mainHandler.post(value::onSurfacesChanged);
        }
    }

    private void load() {
        JSONArray saved = db.loadSurfaces();
        boolean legacyLoaded = false;
        if (saved.length() == 0 && file.getBaseFile().exists()) {
            // One-time migration of the legacy JSON surface file into SQLite.
            FileInputStream input = null;
            try {
                input = file.openRead();
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    output.write(buffer, 0, read);
                }
                saved = new JSONArray(output.toString(StandardCharsets.UTF_8.name()));
                legacyLoaded = saved.length() > 0;
            } catch (Exception error) {
                Log.w(TAG, "Unable to read legacy surfaces", error);
                saved = new JSONArray();
            } finally {
                if (input != null) {
                    try {
                        input.close();
                    } catch (Exception ignored) {
                    }
                }
            }
        }
        boolean changed = false;
        try {
            for (int i = 0; i < saved.length(); i++) {
                AgentSurface surface = AgentSurface.fromJson(saved.optJSONObject(i));
                if (surface != null) {
                    // Older reports could be created with scope=thread. Reports
                    // are answers and belong on the home stage; migrate them so
                    // they are not stranded in a conversation.
                    if (AgentSurface.TYPE_REPORT.equals(surface.type)
                            && AgentSurface.SCOPE_THREAD.equals(surface.scope)
                            && AgentSurface.STATUS_ACTIVE.equals(surface.status)) {
                        surface.scope = AgentSurface.SCOPE_HOME;
                        changed = true;
                    }
                    surfaces.put(surface.id, surface);
                }
            }
            if (changed || legacyLoaded) save();
            if (legacyLoaded && surfaces.size() > 0) {
                file.getBaseFile().delete();
            }
            if (surfaces.isEmpty() && saved.length() == 0) {
                // Self-heal: rebuild tool-created surfaces from the conversation
                // database (each surface carries its original id + tool call id).
                if (rebuildFromConversations()) save();
            }
        } catch (Exception error) {
            Log.w(TAG, "Unable to load surfaces", error);
        }
    }

    /**
     * Rebuilds surfaces from recorded conversation tool calls. This keeps the
     * home stage derivable from the database alone: tool call -> surface.
     */
    private boolean rebuildFromConversations() {
        JSONArray calls = db.chatToolCalls();
        if (calls.length() == 0) return false;
        boolean added = false;
        for (int i = 0; i < calls.length(); i++) {
            JSONObject call = calls.optJSONObject(i);
            if (call == null) continue;
            String name = call.optString("name", "");
            if (!AgentSurfaceTools.isSurfaceTool(name)) continue;
            String callId = call.optString("id", "");
            String conversationId = call.optString("conversation_id", "");
            String arguments = call.optString("arguments", "{}");
            String resultText = call.optString("result", "");
            long createdAt = call.optLong("created_at", System.currentTimeMillis());
            JSONObject args = parseObject(arguments);
            JSONObject result = parseObject(resultText);
            if (AgentSurfaceTools.DISMISS_SURFACE.equals(name)) {
                String surfaceId = result.optString("surface_id", args.optString("surface_id", ""));
                AgentSurface existing = surfaces.get(surfaceId);
                if (existing != null) {
                    existing.markDismissed(args.optString("reason", "agent"));
                    added = true;
                }
                continue;
            }
            if (AgentSurfaceTools.UPDATE_SURFACE.equals(name)) {
                String surfaceId = result.optString("surface_id", args.optString("surface_id", ""));
                AgentSurface existing = surfaces.get(surfaceId);
                if (existing != null) {
                    if (args.has("title")) existing.title = args.optString("title", existing.title);
                    if (args.has("note")) existing.subtitle = args.optString("note", existing.subtitle);
                    if (args.has("percent")) {
                        try {
                            existing.payload.put("percent", args.optInt("percent", 0));
                        } catch (Exception ignored) {
                        }
                    }
                    existing.updatedAt = Math.max(existing.updatedAt, createdAt);
                    added = true;
                }
                continue;
            }
            String surfaceId = result.optString("surface_id", "");
            if (surfaceId.isEmpty()) continue;
            AgentSurfaceTools.BuildResult built = AgentSurfaceTools.create(
                    context, name, args, conversationId, callId);
            if (built.surface == null) continue;
            AgentSurface surface = built.surface;
            surface.id = surfaceId;
            surface.conversationId = conversationId;
            surface.callId = callId;
            surface.createdAt = createdAt;
            surface.updatedAt = createdAt;
            if (surface.blocking && "done".equals(call.optString("status", ""))) {
                surface.status = AgentSurface.STATUS_ANSWERED;
            }
            AgentSurface previous = surfaces.get(surface.id);
            if (previous != null && previous.isWaiting() && !surface.isWaiting()) {
                // Keep the resolved status recovered earlier.
                surface.status = previous.status;
                surface.state = previous.state;
            }
            surfaces.put(surface.id, surface);
            added = true;
        }
        return added;
    }

    private static JSONObject parseObject(String text) {
        if (text == null || text.trim().isEmpty()) return new JSONObject();
        try {
            return new JSONObject(text);
        } catch (Exception ignored) {
            return new JSONObject();
        }
    }

    private void save() {
        JSONArray array = new JSONArray();
        for (AgentSurface surface : surfaces.values()) array.put(surface.toJson());
        try {
            db.saveSurfaces(array);
        } catch (Exception error) {
            Log.w(TAG, "Unable to save surfaces", error);
        }
    }
}
