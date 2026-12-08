package com.cream.launcher;

import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** One independently scrollable row of oversized app names. */
public final class HomeAppAdapter extends RecyclerView.Adapter<HomeAppAdapter.Holder> {

    public static final int LOOP_ITEM_COUNT = 20_000_000;

    public interface Listener {
        void onOpen(AppEntry entry);
    }

    private final Listener listener;
    private final List<AppEntry> apps = new ArrayList<>();
    private boolean looping;
    private boolean loading = true;

    public HomeAppAdapter(Listener listener) {
        this.listener = listener;
    }

    public void setLooping(boolean value) {
        looping = value;
        notifyDataSetChanged();
    }

    public void submitApps(List<AppEntry> next) {
        apps.clear();
        apps.addAll(next);
        loading = next.isEmpty();
        notifyDataSetChanged();
    }

    public void clear() {
        apps.clear();
        loading = true;
        notifyDataSetChanged();
    }

    public int getAppCount() {
        return apps.size();
    }

    @Override
    public int getItemCount() {
        if (apps.isEmpty()) return loading ? LOOP_ITEM_COUNT : 0;
        return looping ? LOOP_ITEM_COUNT : apps.size();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_home_app, parent, false);
        PressMotion.attach(view);
        Holder holder = new Holder(view);
        view.setOnClickListener(clicked -> {
            int position = holder.getBindingAdapterPosition();
            if (position == RecyclerView.NO_POSITION || apps.isEmpty()) return;
            listener.onOpen(apps.get(position % apps.size()));
        });
        return holder;
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        if (apps.isEmpty()) {
            holder.name.setText("Loading");
            holder.name.setTextColor(holder.name.getContext().getColor(R.color.cream));
            holder.separator.setVisibility(View.GONE);
            holder.itemView.setAlpha(1f);
            holder.itemView.setTranslationY(0f);
            return;
        }

        AppEntry app = apps.get(position % apps.size());
        holder.name.setText(app.label.toUpperCase(Locale.ROOT));
        holder.name.setTextColor(holder.name.getContext().getColor(R.color.cream));
        boolean showSeparator = looping || position < apps.size() - 1;
        holder.separator.setVisibility(showSeparator ? View.VISIBLE : View.GONE);
        holder.itemView.setAlpha(1f);
        holder.itemView.setTranslationY(0f);
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final TextView name;
        final ImageView separator;

        Holder(@NonNull View itemView) {
            super(itemView);
            name = itemView.findViewById(R.id.home_app_name);
            separator = itemView.findViewById(R.id.home_app_separator);
            separator.setImageDrawable(new AppChevronDrawable(
                    name.getTextSize(), Color.BLACK));
        }
    }
}
