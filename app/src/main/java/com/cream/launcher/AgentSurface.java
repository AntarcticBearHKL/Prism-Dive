package com.cream.launcher;

import org.json.JSONObject;

import java.util.UUID;

/**
 * One thing the agent chose to put on the home stage or in a thread.
 * A surface is the unit of presentation and interaction: it can be a report,
 * a question, a confirmation, a checklist, progress, a form, and so on.
 */
public final class AgentSurface {

    public static final String STATUS_WAITING = "waiting";
    public static final String STATUS_ACTIVE = "active";
    public static final String STATUS_ANSWERED = "answered";
    public static final String STATUS_DISMISSED = "dismissed";
    public static final String STATUS_SUPERSEDED = "superseded";
    public static final String STATUS_EXPIRED = "expired";
    public static final String STATUS_DEFERRED = "deferred";
    public static final String STATUS_ARCHIVED = "archived";

    public static final String SCOPE_HOME = "home";
    public static final String SCOPE_THREAD = "thread";

    public static final String TYPE_QUESTION = "question";
    public static final String TYPE_CONFIRMATION = "confirmation";
    public static final String TYPE_FORM = "form";
    public static final String TYPE_REPORT = "report";
    public static final String TYPE_CHECKLIST = "checklist";
    public static final String TYPE_PROGRESS = "progress";
    public static final String TYPE_TIMELINE = "timeline";
    public static final String TYPE_COMPARISON = "comparison";
    public static final String TYPE_ALERT = "alert";
    public static final String TYPE_ARTIFACT = "artifact";
    public static final String TYPE_HTML = "html";
    public static final String TYPE_NOTIFICATION = "notification";
    public static final String TYPE_NOTIFICATION_DIGEST = "notification_digest";
    public static final String TYPE_REPLY = "reply";

    public String id = UUID.randomUUID().toString();
    public String conversationId = "";
    public String callId = "";
    public String type = TYPE_REPORT;
    public String title = "";
    public String subtitle = "";
    public JSONObject payload = new JSONObject();
    public JSONObject state = new JSONObject();
    public String status = STATUS_ACTIVE;
    public String scope = SCOPE_HOME;
    public boolean blocking;
    public int priority;
    public long createdAt = System.currentTimeMillis();
    public long updatedAt = createdAt;

    public boolean isWaiting() {
        return blocking && STATUS_WAITING.equals(status);
    }

    public boolean isOpen() {
        return STATUS_WAITING.equals(status) || STATUS_ACTIVE.equals(status);
    }

    public String answerLabel() {
        return state.optString("answer_label", "");
    }

    public void markAnswered(String actionId, String value, String label) {
        status = STATUS_ANSWERED;
        updatedAt = System.currentTimeMillis();
        try {
            state.put("action_id", actionId == null ? "" : actionId);
            state.put("value", value == null ? "" : value);
            state.put("answer_label", label == null ? "" : label);
            state.put("answered_at", updatedAt);
        } catch (Exception ignored) {
        }
    }

    public void markDismissed(String reason) {
        status = STATUS_DISMISSED;
        updatedAt = System.currentTimeMillis();
        try {
            state.put("dismissed_at", updatedAt);
            if (reason != null && !reason.isEmpty()) state.put("dismiss_reason", reason);
        } catch (Exception ignored) {
        }
    }

    /** Reports/replies leave the home timeline only through archive. */
    public void markArchived() {
        status = STATUS_ARCHIVED;
        updatedAt = System.currentTimeMillis();
        try {
            state.put("archived_at", updatedAt);
        } catch (Exception ignored) {
        }
    }

    public void markSuperseded(String note) {
        status = STATUS_SUPERSEDED;
        updatedAt = System.currentTimeMillis();
        try {
            state.put("superseded_at", updatedAt);
            if (note != null && !note.isEmpty()) state.put("supersede_note", note);
        } catch (Exception ignored) {
        }
    }

    public JSONObject toJson() {
        JSONObject json = new JSONObject();
        try {
            json.put("id", id);
            json.put("conversation_id", conversationId);
            json.put("call_id", callId);
            json.put("type", type);
            json.put("title", title);
            json.put("subtitle", subtitle);
            json.put("payload", payload);
            json.put("state", state);
            json.put("status", status);
            json.put("scope", scope);
            json.put("blocking", blocking);
            json.put("priority", priority);
            json.put("created_at", createdAt);
            json.put("updated_at", updatedAt);
        } catch (Exception ignored) {
        }
        return json;
    }

    public static AgentSurface fromJson(JSONObject json) {
        if (json == null) return null;
        AgentSurface surface = new AgentSurface();
        surface.id = json.optString("id", UUID.randomUUID().toString());
        surface.conversationId = json.optString("conversation_id", "");
        surface.callId = json.optString("call_id", "");
        surface.type = json.optString("type", TYPE_REPORT);
        surface.title = json.optString("title", "");
        surface.subtitle = json.optString("subtitle", "");
        surface.payload = json.optJSONObject("payload");
        if (surface.payload == null) surface.payload = new JSONObject();
        surface.state = json.optJSONObject("state");
        if (surface.state == null) surface.state = new JSONObject();
        surface.status = json.optString("status", STATUS_ACTIVE);
        surface.scope = json.optString("scope", SCOPE_HOME);
        surface.blocking = json.optBoolean("blocking", false);
        surface.priority = json.optInt("priority", 0);
        surface.createdAt = json.optLong("created_at", System.currentTimeMillis());
        surface.updatedAt = json.optLong("updated_at", surface.createdAt);
        return surface;
    }
}
