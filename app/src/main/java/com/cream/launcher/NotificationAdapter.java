package com.cream.launcher;

import android.app.Notification;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Bundle;
import android.service.notification.StatusBarNotification;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The notification carousel on the desktop. */
public final class NotificationAdapter extends RecyclerView.Adapter<NotificationAdapter.Holder> {

    public interface Listener {
        void onOpen(StatusBarNotification notification);
    }

    private final Context context;
    private final Listener listener;
    private final List<StatusBarNotification> notifications = new ArrayList<>();
    private final Map<String, String> appLabels = new HashMap<>();

    public NotificationAdapter(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    public void submit(List<StatusBarNotification> next) {
        notifications.clear();
        notifications.addAll(next);
        notifyDataSetChanged();
    }

    @Override
    public int getItemCount() {
        return notifications.size();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_notification, parent, false);
        PressMotion.attach(view);
        Holder holder = new Holder(view);
        view.setOnClickListener(clicked -> {
            int position = holder.getBindingAdapterPosition();
            if (position == RecyclerView.NO_POSITION || position >= notifications.size()) return;
            listener.onOpen(notifications.get(position));
        });
        return holder;
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        StatusBarNotification sbn = notifications.get(position);
        Notification notification = sbn.getNotification();
        Bundle extras = notification == null ? null : notification.extras;

        String title = extras == null ? "" : textOf(extras.getCharSequence(Notification.EXTRA_TITLE));
        if (title.isEmpty() && extras != null) {
            title = textOf(extras.getCharSequence(Notification.EXTRA_TITLE_BIG));
        }
        String body = extras == null ? "" : textOf(extras.getCharSequence(Notification.EXTRA_TEXT));
        if (body.isEmpty() && extras != null) {
            body = textOf(extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
        }
        if (body.isEmpty() && extras != null) {
            body = textOf(extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT));
        }

        holder.index.setText(String.format(Locale.ENGLISH, "%02d", position + 1));
        holder.app.setText(appLabel(sbn.getPackageName()));
        holder.title.setText(title);
        holder.title.setVisibility(title.isEmpty() ? View.GONE : View.VISIBLE);
        holder.body.setText(body);
        holder.body.setVisibility(body.isEmpty() ? View.GONE : View.VISIBLE);
        if (notifications.size() > 1) {
            holder.count.setText(String.format(Locale.ENGLISH, "%02d / %02d",
                    position + 1, notifications.size()));
            holder.count.setVisibility(View.VISIBLE);
        } else if (notification != null && notification.number > 1) {
            holder.count.setText(notification.number + " MESSAGES");
            holder.count.setVisibility(View.VISIBLE);
        } else {
            holder.count.setVisibility(View.GONE);
        }
    }

    private String appLabel(String packageName) {
        String cached = appLabels.get(packageName);
        if (cached != null) return cached;
        String label = packageName;
        try {
            ApplicationInfo info = context.getPackageManager().getApplicationInfo(packageName, 0);
            label = context.getPackageManager().getApplicationLabel(info).toString();
        } catch (Exception ignored) {
            // Keep the package name when no label is available.
        }
        label = label.toUpperCase(Locale.getDefault());
        appLabels.put(packageName, label);
        return label;
    }

    private static String textOf(CharSequence value) {
        return value == null ? "" : value.toString().trim();
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final TextView index;
        final TextView app;
        final TextView count;
        final TextView title;
        final TextView body;

        Holder(@NonNull View itemView) {
            super(itemView);
            index = itemView.findViewById(R.id.notification_index);
            app = itemView.findViewById(R.id.notification_app);
            count = itemView.findViewById(R.id.notification_count);
            title = itemView.findViewById(R.id.notification_title);
            body = itemView.findViewById(R.id.notification_body);
        }
    }
}
