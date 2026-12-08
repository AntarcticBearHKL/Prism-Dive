package com.cream.launcher;

import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;

/** An endlessly repeating action ticker, or one plain static label. */
public final class ActionRowAdapter extends RecyclerView.Adapter<ActionRowAdapter.Holder> {

    public static final int LOOP_ITEM_COUNT = 20_000_000;

    public interface Listener {
        void onAction(View source);
    }

    private final String label;
    private final Listener listener;
    @Nullable
    private final Runnable longAction;
    private final boolean invertAccent;
    private final boolean plain;
    private final int itemCount;


    public ActionRowAdapter(String label, Listener listener) {
        this(label, listener, null, false, false);
    }

    public ActionRowAdapter(String label, Listener listener, @Nullable Runnable longAction) {
        this(label, listener, longAction, false, false);
    }

    public ActionRowAdapter(String label, Listener listener, @Nullable Runnable longAction,
                            boolean invertAccent) {
        this(label, listener, longAction, invertAccent, false);
    }

    public ActionRowAdapter(String label, Listener listener, @Nullable Runnable longAction,
                            boolean invertAccent, boolean plain) {
        this.label = label;
        this.listener = listener;
        this.longAction = longAction;
        this.invertAccent = invertAccent;
        this.plain = plain;
        this.itemCount = plain ? 1 : LOOP_ITEM_COUNT;
    }

    public boolean isPlain() {
        return plain;
    }

    @Override
    public int getItemCount() {
        return itemCount;
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_action, parent, false);
        // The action rows are swipe-only: taps do nothing.
        return new Holder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        int ink = holder.label.getContext().getColor(R.color.ink);
        if (plain) {
            float density = holder.label.getResources().getDisplayMetrics().density;
            int pad = Math.round(6f * density);
            holder.label.setText(label);
            holder.label.setTextColor(ink);
            holder.label.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            holder.label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f);
            holder.label.setLetterSpacing(0f);
            holder.label.setMinHeight(0);
            holder.label.setPadding(0, pad, 0, pad);
            return;
        }

        SpannableStringBuilder text = new SpannableStringBuilder(label);
        int accent = holder.label.getContext().getColor(R.color.accent);
        int dot = label.lastIndexOf('.');
        if (invertAccent) {
            // I PERCEIVE.: the word becomes accent, the I and final dot ink.
            if (text.length() > 0) {
                text.setSpan(new ForegroundColorSpan(accent), 0, text.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                text.setSpan(new ForegroundColorSpan(ink), 0, 1,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (dot >= 0) {
                text.setSpan(new ForegroundColorSpan(ink), dot, dot + 1,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        } else if (text.length() > 0) {
            text.setSpan(new ForegroundColorSpan(accent), 0, 1,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (dot >= 0) {
                text.setSpan(new ForegroundColorSpan(accent), dot, dot + 1,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        holder.label.setText(text);
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final TextView label;

        Holder(@NonNull View itemView) {
            super(itemView);
            label = (TextView) itemView;
        }
    }
}
