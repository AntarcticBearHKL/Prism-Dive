package com.cream.launcher;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;

/** Ranked search suggestions. */
public class AppAdapter extends ListAdapter<AppEntry, AppAdapter.Holder> {

    public interface Listener {
        void onOpen(AppEntry entry);
    }

    private static final DiffUtil.ItemCallback<AppEntry> DIFF =
            new DiffUtil.ItemCallback<AppEntry>() {
                @Override
                public boolean areItemsTheSame(@NonNull AppEntry oldItem, @NonNull AppEntry newItem) {
                    return oldItem.component.equals(newItem.component);
                }

                @Override
                public boolean areContentsTheSame(@NonNull AppEntry oldItem, @NonNull AppEntry newItem) {
                    return oldItem.label.equals(newItem.label);
                }
            };

    private final Listener listener;

    public AppAdapter(Listener listener) {
        super(DIFF);
        this.listener = listener;
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_search_result, parent, false);
        Holder holder = new Holder(view);
        view.setOnClickListener(v -> {
            int position = holder.getBindingAdapterPosition();
            if (position != RecyclerView.NO_POSITION && position < getItemCount()) {
                listener.onOpen(getItem(position));
            }
        });
        return holder;
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        AppEntry entry = getItem(position);
        holder.label.setText(entry.label);
        holder.icon.setImageDrawable(entry.icon);
    }

    static class Holder extends RecyclerView.ViewHolder {
        final ImageView icon;
        final TextView label;

        Holder(@NonNull View itemView) {
            super(itemView);
            icon = itemView.findViewById(R.id.result_icon);
            label = itemView.findViewById(R.id.result_label);
        }
    }
}
