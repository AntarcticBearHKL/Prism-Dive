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

    private final AtomicFile file;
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
        file = new AtomicFile(new File(context.getFilesDir(), FILE_NAME));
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
                AgentSurface surface = AgentSurface.fromJson(saved.optJSONObject(i));
                if (surface != null) surfaces.put(surface.id, surface);
            }
        } catch (Exception error) {
            Log.w(TAG, "Unable to load surfaces", error);
        } finally {
            if (input != null) {
                try {
                    input.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private void save() {
        JSONArray array = new JSONArray();
        for (AgentSurface surface : surfaces.values()) array.put(surface.toJson());
        FileOutputStream output = null;
        try {
            output = file.startWrite();
            output.write(array.toString().getBytes(StandardCharsets.UTF_8));
            file.finishWrite(output);
        } catch (Exception error) {
            if (output != null) file.failWrite(output);
            Log.w(TAG, "Unable to save surfaces", error);
        }
    }
}
