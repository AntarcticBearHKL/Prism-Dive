package com.cream.launcher;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Mem0-style memory service: qwen embeddings + local BM25 + weighted RRF,
 * JEV relevance gating and asynchronous conflict decisions.
 */
final class MemoryService {

    static final class Hit {
        final MemoryStore.Memory memory;
        double rrf;
        double vector;
        double bm25;
        double recency;
        double importance;

        Hit(MemoryStore.Memory memory) {
            this.memory = memory;
        }
    }

    static final class AddResult {
        MemoryStore.Memory memory;
        List<Hit> related = new ArrayList<>();
        String conflictId = "";
    }

    private static final String TAG = "CreamMemory";
    private static final String PREFS = "cream_launcher";
    private static final String PREF_API_KEY = "agent_api_key";
    private static final String EMBED_URL =
            "https://opencode.ai/inference/go/openai/v1/embeddings";
    private static final String JEV_URL =
            "https://opencode.ai/inference/go/systemone/v1/systemone";
    private static final String EMBED_MODEL = "qwen3-embedding-8b";
    private static final String JEV_MODEL = "jev-1.14";
    private static final int EMBED_DIMS = 4096;

    private static volatile MemoryService instance;

    private final Context context;
    private final MemoryStore store;
    private final ExecutorService worker = Executors.newFixedThreadPool(2);
    private final Map<String, float[]> embeddingCache =
            Collections.synchronizedMap(new LinkedHashMap<String, float[]>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, float[]> eldest) {
                    return size() > 64;
                }
            });

    static MemoryService get(Context context) {
        if (instance == null) {
            synchronized (MemoryService.class) {
                if (instance == null) {
                    instance = new MemoryService(context.getApplicationContext());
                }
            }
        }
        return instance;
    }

    private MemoryService(Context context) {
        this.context = context;
        this.store = MemoryStore.get(context);
        worker.execute(this::migrateLegacy);
    }

    MemoryStore store() {
        return store;
    }

    List<MemoryStore.Memory> all() {
        return store.all();
    }

    List<MemoryStore.Conflict> conflicts() {
        return store.conflicts();
    }

    List<MemoryStore.Call> calls(int limit) {
        return store.calls(limit);
    }

    MemoryStore.Memory get(String id) {
        return store.get(id);
    }

    boolean softDelete(String id, String threadId) {
        MemoryStore.Memory memory = store.get(id);
        if (memory == null) return false;
        long started = System.currentTimeMillis();
        store.setStatus(id, "deleted", null);
        store.recordCall(threadId, "DELETE", id,
                clip(memory.content, 160), System.currentTimeMillis() - started);
        return true;
    }

    /**
     * Adds a memory only when the same fact is not already active. Exact
     * duplicates and shorter fragments already contained in an active memory
     * are skipped so notification re-analysis does not flood RagMem.
     */
    AddResult addIfNew(String content, String type, String scope, String source,
                       String threadId) {
        String clean = content == null ? "" : content.trim();
        if (clean.isEmpty()) return null;
        String normalized = normalizeMemoryText(clean);
        if (normalized.isEmpty()) return null;
        for (MemoryStore.Memory existing : store.active()) {
            String other = normalizeMemoryText(existing.content);
            if (other.equals(normalized)) return null;
            if (normalized.length() >= 8 && other.contains(normalized)) return null;
        }
        return add(clean, type, scope, source, threadId);
    }

    private static String normalizeMemoryText(String value) {
        if (value == null) return "";
        return value.toLowerCase(Locale.ROOT)
                .replaceAll("[\\s\\p{Punct}，。；：、？！“”‘’（）【】《》·—…]+", "");
    }

    AddResult add(String content, String type, String scope, String source,
                  String threadId) {
        long started = System.currentTimeMillis();
        AddResult result = new AddResult();
        String clean = content == null ? "" : content.trim();
        if (clean.isEmpty()) return result;

        MemoryStore.Memory memory = new MemoryStore.Memory();
        memory.id = UUID.randomUUID().toString();
        memory.content = clean;
        memory.type = cleanValue(type, "fact");
        memory.scope = cleanValue(scope, "user");
        memory.source = source == null ? "" : clip(source, 160);
        memory.importance = 0.6;
        memory.confidence = 0.8;
        memory.status = "active";
        memory.version = 1;
        memory.createdAt = System.currentTimeMillis();
        memory.updatedAt = memory.createdAt;
        memory.tokens = String.join(" ", tokens(clean));
        memory.embedding = embed(clean);
        memory.embeddingModel = memory.embedding == null ? "" : EMBED_MODEL;
        store.insert(memory);
        result.memory = memory;

        List<Hit> related = searchRaw(clean, 8, false);
        List<MemoryStore.Memory> candidates = new ArrayList<>();
        List<Hit> kept = new ArrayList<>();
        for (Hit hit : related) {
            if (hit.memory.id.equals(memory.id)) continue;
            if (hit.vector >= 0.78 || hit.bm25 >= 0.25) {
                candidates.add(hit.memory);
                kept.add(hit);
                if (candidates.size() >= 3) break;
            }
        }
        result.related = kept;

        if (!candidates.isEmpty()) {
            MemoryStore.Conflict conflict = new MemoryStore.Conflict();
            conflict.id = UUID.randomUUID().toString();
            conflict.newMemoryId = memory.id;
            StringBuilder ids = new StringBuilder();
            for (MemoryStore.Memory candidate : candidates) {
                if (ids.length() > 0) ids.append(',');
                ids.append(candidate.id);
            }
            conflict.oldMemoryIds = ids.toString();
            conflict.status = "open";
            conflict.createdAt = System.currentTimeMillis();
            conflict.updatedAt = conflict.createdAt;
            store.insertConflict(conflict);
            result.conflictId = conflict.id;
            final MemoryStore.Conflict resolving = conflict;
            final List<MemoryStore.Memory> oldMemories = new ArrayList<>(candidates);
            worker.execute(() -> resolveConflict(resolving, memory, oldMemories));
        }

        store.recordCall(threadId, "ADD", clean,
                "id=" + memory.id + " related=" + candidates.size()
                        + " conflict=" + result.conflictId,
                System.currentTimeMillis() - started);
        return result;
    }

    List<Hit> search(String query, int topK, String threadId, boolean gate) {
        long started = System.currentTimeMillis();
        List<Hit> hits = searchRaw(query, Math.max(topK * 4, 16), gate);
        if (hits.size() > topK) hits = new ArrayList<>(hits.subList(0, topK));
        store.recordCall(threadId, "SEARCH", query,
                "hits=" + hits.size(), System.currentTimeMillis() - started);
        for (Hit hit : hits) {
            MemoryStore.Memory memory = hit.memory;
            memory.lastUsedAt = System.currentTimeMillis();
            memory.useCount++;
            store.update(memory);
        }
        return hits;
    }

    private List<Hit> searchRaw(String query, int limit, boolean gate) {
        List<MemoryStore.Memory> memories = store.active();
        List<Hit> hits = new ArrayList<>();
        if (memories.isEmpty()) return hits;

        String cleanQuery = query == null ? "" : query.trim();
        float[] queryVector = cleanQuery.isEmpty() ? null : embed(cleanQuery);
        List<String> queryTokens = tokens(cleanQuery);
        Map<String, Integer> queryCounts = counts(queryTokens);
        int total = memories.size();
        double avgLength = 0;
        int[] lengths = new int[total];
        for (int i = 0; i < total; i++) {
            String tokens = memories.get(i).tokens;
            lengths[i] = tokens == null || tokens.isEmpty()
                    ? tokens(memories.get(i).content).size()
                    : tokens.split(" ").length;
            avgLength += lengths[i];
        }
        avgLength = Math.max(1.0, avgLength / Math.max(1, total));

        Map<String, Integer> documentFrequency = new HashMap<>();
        for (String term : queryCounts.keySet()) {
            int df = 0;
            for (MemoryStore.Memory memory : memories) {
                if (containsToken(memory.tokens, term)) df++;
            }
            documentFrequency.put(term, df);
        }

        long now = System.currentTimeMillis();
        for (int i = 0; i < total; i++) {
            MemoryStore.Memory memory = memories.get(i);
            Hit hit = new Hit(memory);
            hit.vector = queryVector == null ? 0 : cosine(queryVector, memory.embedding);
            hit.bm25 = bm25(memory, queryCounts, documentFrequency, total,
                    lengths[i], avgLength);
            double ageDays = Math.max(0, now - memory.updatedAt) / 86_400_000.0;
            hit.recency = 1.0 / (1.0 + ageDays / 30.0);
            hit.importance = memory.importance * 0.6 + memory.confidence * 0.4;
            hits.add(hit);
        }

        boolean hasVector = queryVector != null;
        double weightVector = hasVector ? 0.50 : 0.0;
        double weightBm25 = hasVector ? 0.30 : 0.60;
        double weightRecency = hasVector ? 0.10 : 0.20;
        double weightImportance = hasVector ? 0.10 : 0.20;

        rank(hits, (a, b) -> Double.compare(b.vector, a.vector));
        for (int i = 0; i < hits.size(); i++) {
            hits.get(i).rrf += weightVector / (60.0 + i + 1);
        }
        rank(hits, (a, b) -> Double.compare(b.bm25, a.bm25));
        for (int i = 0; i < hits.size(); i++) {
            hits.get(i).rrf += weightBm25 / (60.0 + i + 1);
        }
        rank(hits, (a, b) -> Double.compare(b.recency, a.recency));
        for (int i = 0; i < hits.size(); i++) {
            hits.get(i).rrf += weightRecency / (60.0 + i + 1);
        }
        rank(hits, (a, b) -> Double.compare(b.importance, a.importance));
        for (int i = 0; i < hits.size(); i++) {
            hits.get(i).rrf += weightImportance / (60.0 + i + 1);
        }

        rank(hits, (a, b) -> Double.compare(b.rrf, a.rrf));
        if (hits.size() > limit) hits = new ArrayList<>(hits.subList(0, limit));
        if (gate && queryVector != null && !hits.isEmpty()) {
            hits = jevGate(cleanQuery, hits);
        }
        return hits;
    }

    private List<Hit> jevGate(String query, List<Hit> hits) {
        try {
            int count = Math.min(6, hits.size());
            StringBuilder state = new StringBuilder("Query: ").append(query).append('\n');
            JSONObject questions = new JSONObject();
            for (int i = 0; i < count; i++) {
                state.append("Memory ").append(i + 1).append(": ")
                        .append(clip(hits.get(i).memory.content, 280)).append('\n');
                questions.put("m" + i, new JSONObject()
                        .put("type", "noul")
                        .put("instructions", "Is memory " + (i + 1)
                                + " relevant and useful for the query?"));
            }
            JSONObject answers = jev(state.toString(), questions);
            if (answers == null) return hits;
            List<Hit> out = new ArrayList<>();
            for (int i = 0; i < hits.size(); i++) {
                if (i >= count) {
                    out.add(hits.get(i));
                    continue;
                }
                JSONObject answer = answers.optJSONObject("m" + i);
                double probability = answer == null ? 1.0 : answer.optDouble("noul", 1.0);
                if (probability >= 0.45) out.add(hits.get(i));
            }
            return out;
        } catch (Exception error) {
            Log.w(TAG, "JEV gate failed", error);
            return hits;
        }
    }

    private void resolveConflict(MemoryStore.Conflict conflict,
                                 MemoryStore.Memory newMemory,
                                 List<MemoryStore.Memory> oldMemories) {
        long started = System.currentTimeMillis();
        MemoryStore.Memory old = oldMemories.get(0);
        try {
            String state = "New memory:\n" + newMemory.content
                    + "\n\nOld memory:\n" + old.content;
            JSONObject questions = new JSONObject()
                    .put("relation", new JSONObject()
                            .put("type", "choice")
                            .put("instructions", "How do these two memories relate?")
                            .put("criteria", new JSONObject()
                                    .put("duplicate", "They say the same thing.")
                                    .put("refinement", "One adds detail without contradicting.")
                                    .put("contradiction", "They cannot both be true.")
                                    .put("unrelated", "They are about different things.")))
                    .put("action", new JSONObject()
                            .put("type", "choice")
                            .put("instructions", "What should happen to the old memory?")
                            .put("criteria", new JSONObject()
                                    .put("keep_both", "Keep both memories.")
                                    .put("replace_old", "The new memory replaces the old one.")
                                    .put("merge", "Merge the old detail into the new memory.")
                                    .put("delete_old", "The old memory is now wrong and should be removed.")));
            JSONObject answers = jev(state, questions);
            String relation = "unknown";
            String action = "keep_both";
            StringBuilder analysis = new StringBuilder();
            if (answers != null) {
                JSONObject relationAnswer = answers.optJSONObject("relation");
                JSONObject actionAnswer = answers.optJSONObject("action");
                if (relationAnswer != null) {
                    relation = relationAnswer.optString("choice", "unknown");
                    analysis.append("relation: ").append(relation)
                            .append(" (").append(relationAnswer.optDouble("confidence", 0))
                            .append(")\n");
                }
                if (actionAnswer != null) {
                    action = actionAnswer.optString("choice", "keep_both");
                    analysis.append("action: ").append(action)
                            .append(" (").append(actionAnswer.optDouble("confidence", 0))
                            .append(")\n");
                }
                analysis.append(answers.toString());
            }

            if ("replace_old".equals(action)) {
                store.setStatus(old.id, "superseded", newMemory.id);
                newMemory.supersedes = old.id;
                newMemory.updatedAt = System.currentTimeMillis();
                store.update(newMemory);
                conflict.decision = "REPLACE";
            } else if ("merge".equals(action)) {
                String merged = newMemory.content;
                if (!old.content.isEmpty()
                        && !merged.contains(old.content)) {
                    merged = merged + "\n补充：" + old.content;
                }
                newMemory.content = merged;
                newMemory.tokens = String.join(" ", tokens(merged));
                newMemory.embedding = embed(merged);
                newMemory.embeddingModel = newMemory.embedding == null
                        ? "" : EMBED_MODEL;
                newMemory.supersedes = old.id;
                newMemory.updatedAt = System.currentTimeMillis();
                store.update(newMemory);
                store.setStatus(old.id, "superseded", newMemory.id);
                conflict.decision = "MERGE";
            } else if ("delete_old".equals(action)) {
                store.setStatus(old.id, "deleted", newMemory.id);
                conflict.decision = "DELETE_OLD";
            } else {
                conflict.decision = "KEEP_BOTH";
            }
            conflict.status = "resolved";
            conflict.reason = relation;
            conflict.analysis = clip(analysis.toString(), 4000);
        } catch (Exception error) {
            Log.w(TAG, "Conflict resolution failed", error);
            conflict.status = "open";
            conflict.analysis = "JEV failed: " + error.getClass().getSimpleName();
        }
        conflict.updatedAt = System.currentTimeMillis();
        store.updateConflict(conflict);
        store.recordCall("conflict", "CONFLICT", newMemory.id,
                "decision=" + conflict.decision + " relation=" + conflict.reason,
                System.currentTimeMillis() - started);
    }

    private float[] embed(String text) {
        if (text == null || text.trim().isEmpty()) return null;
        String key = clip(text, 4000);
        float[] cached = embeddingCache.get(key);
        if (cached != null) return cached;
        try {
            JSONObject body = new JSONObject()
                    .put("model", EMBED_MODEL)
                    .put("input", new JSONArray().put(key));
            JSONObject root = post(EMBED_URL, body);
            JSONArray data = root.optJSONArray("data");
            if (data == null || data.length() == 0) return null;
            JSONArray values = data.optJSONObject(0).optJSONArray("embedding");
            if (values == null || values.length() == 0) return null;
            float[] embedding = new float[Math.min(EMBED_DIMS, values.length())];
            for (int i = 0; i < embedding.length; i++) {
                embedding[i] = (float) values.optDouble(i);
            }
            embeddingCache.put(key, embedding);
            return embedding;
        } catch (Exception error) {
            Log.w(TAG, "Embedding failed", error);
            return null;
        }
    }

    private JSONObject jev(String state, JSONObject questions) throws Exception {
        JSONObject body = new JSONObject()
                .put("model", JEV_MODEL)
                .put("state", clip(state, 12_000))
                .put("questions", questions);
        JSONObject root = post(JEV_URL, body);
        return root.optJSONObject("answers");
    }

    private JSONObject post(String url, JSONObject body) throws Exception {
        String key = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(PREF_API_KEY, "");
        key = key == null ? "" : key.trim();
        if (key.isEmpty()) throw new IllegalStateException("missing api key");
        byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(20_000);
            connection.setReadTimeout(60_000);
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(payload.length);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("User-Agent", "cream-launcher/1.0");
            connection.setRequestProperty("Authorization", "Bearer " + key);
            connection.setRequestProperty("x-opencode-session", "cream-memory");
            try (OutputStream output = connection.getOutputStream()) {
                output.write(payload);
            }
            int status = connection.getResponseCode();
            InputStream stream = status >= 200 && status < 300
                    ? connection.getInputStream() : connection.getErrorStream();
            String text = readAll(stream);
            if (status < 200 || status >= 300) {
                throw new IllegalStateException("HTTP " + status + ": " + clip(text, 400));
            }
            return new JSONObject(text);
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static String readAll(InputStream stream) throws Exception {
        if (stream == null) return "";
        try (InputStream input = stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) out.write(buffer, 0, read);
            return out.toString("UTF-8");
        }
    }

    private static void rank(List<Hit> hits, Comparator<Hit> comparator) {
        hits.sort(comparator);
    }

    private static double cosine(float[] first, float[] second) {
        if (first == null || second == null) return 0;
        int length = Math.min(first.length, second.length);
        double dot = 0;
        double normA = 0;
        double normB = 0;
        for (int i = 0; i < length; i++) {
            dot += first[i] * second[i];
            normA += first[i] * first[i];
            normB += second[i] * second[i];
        }
        if (normA == 0 || normB == 0) return 0;
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }

    private static double bm25(MemoryStore.Memory memory,
                               Map<String, Integer> queryCounts,
                               Map<String, Integer> documentFrequency,
                               int total, int length, double averageLength) {
        if (queryCounts.isEmpty() || memory.tokens == null || memory.tokens.isEmpty()) {
            return 0;
        }
        Map<String, Integer> counts = new HashMap<>();
        for (String token : memory.tokens.split(" ")) {
            if (token.isEmpty()) continue;
            counts.merge(token, 1, Integer::sum);
        }
        double score = 0;
        double k1 = 1.2;
        double b = 0.75;
        for (Map.Entry<String, Integer> entry : queryCounts.entrySet()) {
            int tf = counts.getOrDefault(entry.getKey(), 0);
            if (tf == 0) continue;
            int df = documentFrequency.getOrDefault(entry.getKey(), 0);
            double idf = Math.log(1.0 + (total - df + 0.5) / (df + 0.5));
            double denominator = tf + k1 * (1 - b + b * length / averageLength);
            score += idf * (tf * (k1 + 1)) / denominator;
        }
        return score;
    }

    private static boolean containsToken(String tokens, String term) {
        if (tokens == null || tokens.isEmpty()) return false;
        for (String token : tokens.split(" ")) {
            if (term.equals(token)) return true;
        }
        return false;
    }

    private static Map<String, Integer> counts(List<String> tokens) {
        Map<String, Integer> out = new HashMap<>();
        for (String token : tokens) out.merge(token, 1, Integer::sum);
        return out;
    }

    private static final Pattern ASCII_WORD = Pattern.compile("[a-z0-9]+");

    static List<String> tokens(String text) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        String lower = text.toLowerCase(Locale.ROOT);
        Matcher matcher = ASCII_WORD.matcher(lower);
        while (matcher.find()) out.add(matcher.group());

        StringBuilder run = new StringBuilder();
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            boolean han = Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN;
            if (han) {
                run.append(c);
            } else if (run.length() > 0) {
                appendHan(out, run);
                run.setLength(0);
            }
        }
        if (run.length() > 0) appendHan(out, run);
        return out;
    }

    private static void appendHan(List<String> out, StringBuilder run) {
        for (int i = 0; i < run.length(); i++) {
            out.add(String.valueOf(run.charAt(i)));
            if (i + 1 < run.length()) {
                out.add(run.substring(i, i + 2));
            }
        }
    }

    private void migrateLegacy() {
        try {
            if (!store.all().isEmpty()) return;
            List<KnowledgeStore.Entry> entries = KnowledgeStore.getInstance(context).list();
            for (KnowledgeStore.Entry entry : entries) {
                MemoryStore.Memory memory = new MemoryStore.Memory();
                memory.id = UUID.randomUUID().toString();
                memory.content = entry.topic + "：" + entry.content;
                memory.type = "fact";
                memory.scope = "user";
                memory.source = entry.source;
                memory.importance = 0.6;
                memory.confidence = 0.8;
                memory.status = "active";
                memory.createdAt = entry.updated > 0 ? entry.updated : System.currentTimeMillis();
                memory.updatedAt = memory.createdAt;
                memory.tokens = String.join(" ", tokens(memory.content));
                memory.embedding = embed(memory.content);
                memory.embeddingModel = memory.embedding == null ? "" : EMBED_MODEL;
                store.insert(memory);
            }
        } catch (Exception error) {
            Log.w(TAG, "Legacy migration failed", error);
        }
    }

    private static String cleanValue(String value, String fallback) {
        if (value == null) return fallback;
        String clean = value.trim().toLowerCase(Locale.ROOT);
        return clean.isEmpty() ? fallback : clip(clean, 40);
    }

    private static String clip(String value, int max) {
        if (value == null) return "";
        String clean = value.trim();
        return clean.length() <= max ? clean : clean.substring(0, max);
    }
}
