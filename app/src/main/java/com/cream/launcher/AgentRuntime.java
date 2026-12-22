package com.cream.launcher;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Process-wide runtime for generative agent runs. Every conversation lives
 * here independent of any Activity; the launcher page is only a viewer.
 */
public final class AgentRuntime {
    private static final String TAG = "CreamRuntime";
    private static volatile AgentRuntime instance;

    public interface Listener {
        void onRunsChanged();
    }

    private final Context appContext;
    private final File runDir;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService writer = Executors.newSingleThreadExecutor();
    private final Map<String, AgentRun> runs = new LinkedHashMap<>();
    private final Map<String, AtomicLong> writeGeneration = new LinkedHashMap<>();
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private JSONArray baseToolDefinitions;
    private long revision;

    private final AgentHost hostProxy = new AgentHost() {
        @Override
        public List<AppEntry> searchApps(String query, int limit) {
            MainActivity activity = MainActivity.current();
            return activity == null || activity.agentHost() == null
                    ? new ArrayList<>() : activity.agentHost().searchApps(query, limit);
        }

        @Override
        public boolean openAppByPackage(String packageName) {
            MainActivity activity = MainActivity.current();
            return activity != null && activity.agentHost() != null
                    && activity.agentHost().openAppByPackage(packageName);
        }

        @Override
        public boolean playGlyphSequence(List<GlyphController.Step> steps) {
            MainActivity activity = MainActivity.current();
            return activity != null && activity.agentHost() != null
                    && activity.agentHost().playGlyphSequence(steps);
        }

        @Override
        public int appCount() {
            MainActivity activity = MainActivity.current();
            return activity == null || activity.agentHost() == null
                    ? 0 : activity.agentHost().appCount();
        }

        @Override
        public void openToolsDirectory() {
            MainActivity activity = MainActivity.current();
            if (activity != null && activity.agentHost() != null) {
                activity.agentHost().openToolsDirectory();
            }
        }

        @Override
        public void openSurfaceFull(AgentSurface surface) {
            MainActivity activity = MainActivity.current();
            if (activity != null && activity.agentHost() != null) {
                activity.agentHost().openSurfaceFull(surface);
            }
        }

        @Override
        public void openHtmlFull(String title, String html) {
            MainActivity activity = MainActivity.current();
            if (activity != null && activity.agentHost() != null) {
                activity.agentHost().openHtmlFull(title, html);
            }
        }
    };

    private AgentRuntime(Context context) {
        appContext = context.getApplicationContext();
        runDir = new File(appContext.getFilesDir(), "agent_runs");
        if (!runDir.exists()) runDir.mkdirs();
        loadRuns();
    }

    public static AgentRuntime get(Context context) {
        if (instance == null) {
            synchronized (AgentRuntime.class) {
                if (instance == null) {
                    instance = new AgentRuntime(context);
                }
            }
        }
        return instance;
    }

    public Context context() {
        return appContext;
    }

    public AgentHost host() {
        return hostProxy;
    }

    synchronized JSONArray baseToolDefinitions(MainActivity activity) {
        if (baseToolDefinitions == null && activity != null) {
            try {
                baseToolDefinitions = new AgentToolbox(activity, hostProxy).definitions();
            } catch (Exception error) {
                Log.w(TAG, "Unable to build tool definitions", error);
            }
        }
        if (baseToolDefinitions == null) return new JSONArray();
        try {
            return new JSONArray(baseToolDefinitions.toString());
        } catch (Exception error) {
            return new JSONArray();
        }
    }

    public void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) listeners.add(listener);
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    private void loadRuns() {
        ConversationDb db = ConversationDb.get(appContext);
        // 1. Database is the canonical store for conversations.
        for (JSONObject json : db.loadAgentSnapshots()) {
            try {
                AgentRun run = AgentRun.fromJson(this, json);
                if (run != null && run.getTaskId() != null && !run.getTaskId().isEmpty()) {
                    runs.put(run.getTaskId(), run);
                }
            } catch (Exception error) {
                Log.w(TAG, "Unable to load conversation " + json.optString("id"), error);
            }
        }
        // 2. One-time migration of legacy JSON run files into the database.
        File[] files = runDir.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file == null || !file.getName().endsWith(".json")) continue;
            try (FileInputStream in = new FileInputStream(file)) {
                byte[] data = in.readAllBytes();
                JSONObject json = new JSONObject(new String(data, StandardCharsets.UTF_8));
                String id = json.optString("id", "");
                if (!id.isEmpty() && !runs.containsKey(id)) {
                    AgentRun run = AgentRun.fromJson(this, json);
                    if (run != null && run.getTaskId() != null && !run.getTaskId().isEmpty()) {
                        runs.put(run.getTaskId(), run);
                        db.saveAgentRun(json);
                    }
                }
                file.delete();
            } catch (Exception error) {
                Log.w(TAG, "Unable to migrate run " + file.getName(), error);
            }
        }
    }

    @Nullable
    public synchronized AgentRun getRun(String taskId) {
        if (taskId == null) return null;
        return runs.get(taskId);
    }

    public synchronized AgentRun getOrCreateRun(String taskId, String title) {
        AgentRun existing = runs.get(taskId);
        if (existing != null) {
            if (title != null && !title.isEmpty()) existing.ensureTitle(title);
            return existing;
        }
        AgentRun run = new AgentRun(this, taskId, title == null ? "" : title);
        runs.put(taskId, run);
        saveRunAsync(run);
        return run;
    }

    public synchronized List<AgentRun> allRuns() {
        return new ArrayList<>(runs.values());
    }

    public void removeRun(String taskId) {
        if (taskId == null) return;
        AgentRun run;
        synchronized (this) {
            run = runs.remove(taskId);
        }
        if (run != null) {
            run.shutdown();
        }
        final File file = new File(runDir, taskId + ".json");
        writer.execute(() -> {
            if (file.exists()) file.delete();
            ConversationDb.get(appContext).deleteConversation(taskId);
        });
        notifyChanged();
        syncService();
    }

    public void onRunChanged(AgentRun run) {
        if (run != null) {
            run.markUpdated();
            saveRunAsync(run);
        }
        notifyChanged();
        syncService();
    }

    private void notifyChanged() {
        revision++;
        final List<Listener> copy = new ArrayList<>(listeners);
        Runnable deliver = () -> {
            for (Listener listener : copy) {
                try {
                    listener.onRunsChanged();
                } catch (Exception error) {
                    Log.w(TAG, "Listener failed", error);
                }
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) deliver.run();
        else mainHandler.post(deliver);
    }

    public void saveRunAsync(AgentRun run) {
        if (run == null || run.getTaskId() == null) return;
        final String taskId = run.getTaskId();
        final AtomicLong generation;
        synchronized (writeGeneration) {
            generation = writeGeneration.computeIfAbsent(taskId, k -> new AtomicLong());
        }
        final long serial = generation.incrementAndGet();
        try {
            writer.execute(() -> {
                if (generation.get() != serial) return;
                // Serialize on the writer thread: runs can hold large conversations
                // and doing this on the main thread froze the launcher UI. The
                // backend loop output lands in ConversationDb; frontends only read it.
                final JSONObject snapshot;
                try {
                    snapshot = run.snapshotJson();
                } catch (Exception error) {
                    Log.w(TAG, "Unable to snapshot run", error);
                    return;
                }
                try {
                    ConversationDb.get(appContext).saveAgentRun(snapshot);
                } catch (Exception error) {
                    Log.w(TAG, "Unable to save conversation", error);
                }
            });
        } catch (RuntimeException error) {
            Log.w(TAG, "Writer unavailable", error);
        }
    }

    public boolean hasActiveWork() {
        for (AgentRun run : allRuns()) {
            if (run.isWorking()) return true;
        }
        return false;
    }

    public boolean hasWorkingTaskForeground() {
        for (AgentRun run : allRuns()) {
            if (run.isWorking() || run.isWaitingForUser()) return true;
        }
        return false;
    }

    public void syncService() {
        try {
            AgentBackgroundService.sync(appContext);
        } catch (Exception error) {
            Log.w(TAG, "Unable to sync background service", error);
        }
    }

    /** Called when the launcher returns to the foreground: resume paused/interrupted runs now. */
    public void resumePending() {
        mainHandler.post(() -> {
            boolean any = false;
            for (AgentRun run : allRuns()) {
                if (run.resumePendingIfNeeded()) any = true;
            }
            if (any) {
                notifyChanged();
                syncService();
            }
        });
    }

    public void stopAllByUser() {
        mainHandler.post(() -> {
            for (AgentRun run : allRuns()) {
                run.stopByUser("stop_all");
            }
            notifyChanged();
            syncService();
        });
    }

    public String activeSummary() {
        int working = 0;
        String title = "";
        for (AgentRun run : allRuns()) {
            if (!run.isWorking()) continue;
            working++;
            if (title.isEmpty()) title = run.getTitle();
        }
        if (working <= 0) return "";
        return working == 1 ? title : working + " 个任务运行中";
    }
}
