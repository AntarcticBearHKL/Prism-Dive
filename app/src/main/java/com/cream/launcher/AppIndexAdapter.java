package com.cream.launcher;

import android.text.Editable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The app index: pinned favourites, then one alphabetical column. */
public final class AppIndexAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

    public interface Listener {
        void onOpen(AppEntry entry);

        void onToggleFavorite(AppEntry entry);
    }

    public interface SearchListener {
        void onSearchActivate();

        void onSearchQuery(String query);

        void onSearchClose();

        void onSearchSubmit();

        void onSearchFocus(EditText input);

        void onSearchInput(EditText input);
    }

    private static final int TYPE_HEADER = 0;
    private static final int TYPE_APP = 1;
    private static final int TYPE_SEARCH = 2;

    private final Listener listener;
    private final SearchListener searchListener;
    private final List<Row> rows = new ArrayList<>();
    private final Set<String> favoriteKeys = new HashSet<>();
    private boolean searchMode;
    private String searchQuery = "";
    private boolean bindingQuery;
    private boolean focusSearchPending;
    @Nullable
    private EditText searchInput;

    public AppIndexAdapter(Listener listener) {
        this(listener, null);
    }

    public AppIndexAdapter(Listener listener, @Nullable SearchListener searchListener) {
        this.listener = listener;
        this.searchListener = searchListener;
    }

    public void setSearchMode(boolean active) {
        searchMode = active;
        if (!active) {
            focusSearchPending = false;
            if (searchInput != null) {
                bindingQuery = true;
                searchInput.setText("");
                bindingQuery = false;
            }
            searchQuery = "";
            searchInput = null;
        }
    }

    public void setSearchQuery(String query) {
        String value = query == null ? "" : query;
        searchQuery = value;
        if (searchInput != null && !value.equals(searchInput.getText().toString())) {
            bindingQuery = true;
            searchInput.setText(value);
            searchInput.setSelection(searchInput.length());
            bindingQuery = false;
        }
    }

    @Nullable
    public EditText getSearchInput() {
        return searchInput;
    }

    public void requestSearchFocus() {
        focusSearchPending = true;
        if (searchInput != null) {
            searchInput.post(() -> {
                if (!focusSearchPending) return;
                focusSearchPending = false;
                searchInput.requestFocus();
                searchInput.setSelection(searchInput.length());
                if (searchListener != null) searchListener.onSearchFocus(searchInput);
            });
        }
    }

    public void submitApps(List<AppEntry> next, boolean withSections) {
        submitApps(next, withSections, null);
    }

    /**
     * Pinned apps come first under a star header; they are then skipped in
     * the alphabetical run so a favourite never appears twice. In search mode
     * the single SEARCH menu is the first row, followed by flat results.
     */
    public void submitApps(List<AppEntry> next, boolean withSections,
                           List<AppEntry> pinned) {
        rows.clear();
        favoriteKeys.clear();
        // Search is always the very first row, whether or not it is active.
        rows.add(Row.search());
        Set<String> pinnedKeys = new HashSet<>();
        if (!searchMode && pinned != null && !pinned.isEmpty()) {
            rows.add(Row.header("★"));
            for (AppEntry app : pinned) {
                String key = favoriteKey(app);
                if (key == null || !pinnedKeys.add(key)) continue;
                favoriteKeys.add(key);
                rows.add(Row.app(app));
            }
        }
        if (withSections && !searchMode) {
            List<AppEntry> remaining = new ArrayList<>();
            for (AppEntry app : next) {
                String key = favoriteKey(app);
                if (key != null && pinnedKeys.contains(key)) continue;
                remaining.add(app);
            }
            int cursor = 0;
            String lastSection = null;
            while (cursor < remaining.size()) {
                AppEntry app = remaining.get(cursor);
                String section = app.sectionLetter();
                if (!section.equals(lastSection)) {
                    // Only sections that actually contain apps get a title row.
                    rows.add(Row.header(section));
                    lastSection = section;
                }
                rows.add(Row.app(app));
                cursor++;
            }
        } else {
            for (AppEntry app : next) {
                String key = favoriteKey(app);
                if (key != null && pinnedKeys.contains(key)) continue;
                rows.add(Row.app(app));
            }
        }
        notifyDataSetChanged();
    }

    private static String favoriteKey(AppEntry app) {
        return app == null ? null : app.component.flattenToString();
    }

    public void clear() {
        rows.clear();
        notifyDataSetChanged();
    }

    public List<String> sectionLetters() {
        List<String> letters = new ArrayList<>();
        for (Row row : rows) {
            if (row.header != null && !row.searchHeader) letters.add(row.header);
        }
        return letters;
    }

    public int positionForLetter(String letter) {
        for (int i = 0; i < rows.size(); i++) {
            Row row = rows.get(i);
            if (!row.searchHeader && letter != null && letter.equals(row.header)) return i;
        }
        return RecyclerView.NO_POSITION;
    }

    public int sectionIndex(String letter) {
        int index = 0;
        for (Row row : rows) {
            if (row.header != null && !row.searchHeader) {
                if (row.header.equals(letter)) return index;
                index++;
            }
        }
        return -1;
    }

    public String nextLetter(String letter) {
        boolean found = false;
        for (Row row : rows) {
            if (row.header == null || row.searchHeader) continue;
            if (found) return row.header;
            if (row.header.equals(letter)) found = true;
        }
        return null;
    }

    /** Pixel offset of a row using the fixed row heights. */
    public int offsetForPosition(int position, int appHeightPx, int headerHeightPx,
                                 int searchHeightPx) {
        int offset = 0;
        int limit = Math.max(0, Math.min(position, rows.size()));
        for (int i = 0; i < limit; i++) {
            Row row = rows.get(i);
            offset += row.searchRow ? searchHeightPx
                    : (row.header != null ? headerHeightPx : appHeightPx);
        }
        return offset;
    }

    /** Exact content height of the app list using the fixed row heights. */
    public int totalContentHeightPx(int appHeightPx, int headerHeightPx, int searchHeightPx) {
        return offsetForPosition(rows.size(), appHeightPx, headerHeightPx, searchHeightPx);
    }

    /** Pixel offset of a section header, using the fixed row heights. */
    public int offsetForLetter(String letter, int appHeightPx, int headerHeightPx,
                               int searchHeightPx) {
        int offset = 0;
        for (Row row : rows) {
            if (!row.searchHeader && letter != null && letter.equals(row.header)) return offset;
            offset += row.searchRow ? searchHeightPx
                    : (row.header != null ? headerHeightPx : appHeightPx);
        }
        return -1;
    }

    /** The section a visible row belongs to, walking back to its header. */
    public String letterForPosition(int position) {
        if (rows.isEmpty()) return null;
        int start = Math.min(position, rows.size() - 1);
        for (int i = start; i >= 0; i--) {
            Row row = rows.get(i);
            if (row.searchHeader || row.searchRow) return null;
            if (row.header != null) return row.header;
        }
        return null;
    }

    @Override
    public int getItemCount() {
        return rows.size();
    }

    @Override
    public int getItemViewType(int position) {
        Row row = rows.get(position);
        if (row.searchRow) return TYPE_SEARCH;
        return row.app == null ? TYPE_HEADER : TYPE_APP;
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        LayoutInflater inflater = LayoutInflater.from(parent.getContext());
        if (viewType == TYPE_HEADER) {
            return new HeaderHolder(inflater.inflate(
                    R.layout.item_app_index_header, parent, false));
        }
        if (viewType == TYPE_SEARCH) {
            SearchHolder holder = new SearchHolder(inflater.inflate(
                    R.layout.item_app_search, parent, false));
            holder.input.addTextChangedListener(new TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                }

                @Override
                public void onTextChanged(CharSequence s, int start, int before, int count) {
                }

                @Override
                public void afterTextChanged(Editable s) {
                    if (bindingQuery) return;
                    searchQuery = s.toString();
                    if (searchListener != null) searchListener.onSearchQuery(searchQuery);
                }
            });
            holder.input.setOnEditorActionListener((view, actionId, event) -> {
                if (actionId == EditorInfo.IME_ACTION_SEARCH
                        || actionId == EditorInfo.IME_ACTION_DONE) {
                    if (searchListener != null) searchListener.onSearchSubmit();
                    return true;
                }
                return false;
            });
            holder.input.setOnFocusChangeListener((view, hasFocus) -> {
                if (hasFocus && searchListener != null) {
                    searchListener.onSearchFocus(holder.input);
                }
            });
            holder.close.setOnClickListener(view -> {
                if (searchListener != null) searchListener.onSearchClose();
            });
            return holder;
        }
        AppHolder holder = new AppHolder(inflater.inflate(
                R.layout.item_app_index, parent, false));
        holder.name.setOnClickListener(clicked -> {
            int position = holder.getBindingAdapterPosition();
            if (position == RecyclerView.NO_POSITION || position >= rows.size()) return;
            AppEntry entry = rows.get(position).app;
            if (entry != null) listener.onOpen(entry);
        });
        holder.name.setOnLongClickListener(clicked -> {
            int position = holder.getBindingAdapterPosition();
            if (position == RecyclerView.NO_POSITION || position >= rows.size()) return false;
            AppEntry entry = rows.get(position).app;
            if (entry == null) return false;
            holder.name.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            listener.onToggleFavorite(entry);
            return true;
        });
        return holder;
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        Row row = rows.get(position);
        // A row may be reused while the opening stagger is still running.
        holder.itemView.setAlpha(1f);
        holder.itemView.setTranslationY(0f);
        if (holder instanceof HeaderHolder) {
            HeaderHolder headerHolder = (HeaderHolder) holder;
            headerHolder.section.setGravity(Gravity.BOTTOM | Gravity.START);
            headerHolder.section.setText(row.header);
        } else if (holder instanceof AppHolder) {
            AppHolder appHolder = (AppHolder) holder;
            appHolder.name.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            String key = favoriteKey(row.app);
            if (key != null && favoriteKeys.contains(key)) {
                SpannableStringBuilder label =
                        new SpannableStringBuilder(row.app.label).append("  ");
                int start = label.length();
                label.append("★");
                label.setSpan(new ForegroundColorSpan(
                                appHolder.name.getContext().getColor(R.color.accent)),
                        start, label.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                label.setSpan(new RelativeSizeSpan(0.62f),
                        start, label.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                appHolder.name.setText(label);
            } else {
                appHolder.name.setText(row.app.label);
            }
        } else if (holder instanceof SearchHolder) {
            SearchHolder searchHolder = (SearchHolder) holder;
            searchHolder.itemView.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
            searchHolder.input.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            searchHolder.input.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
            searchInput = searchHolder.input;
            if (searchListener != null) searchListener.onSearchInput(searchHolder.input);
            boolean editable = searchMode;
            searchHolder.input.setFocusable(editable);
            searchHolder.input.setFocusableInTouchMode(editable);
            searchHolder.input.setCursorVisible(editable);
            searchHolder.input.setClickable(true);
            searchHolder.input.setOnClickListener(editable ? null
                    : view -> {
                        if (searchListener != null) searchListener.onSearchActivate();
                    });
            searchHolder.close.setVisibility(editable ? View.VISIBLE : View.GONE);
            searchHolder.itemView.setClickable(!editable);
            searchHolder.itemView.setOnClickListener(editable ? null
                    : view -> {
                        if (searchListener != null) searchListener.onSearchActivate();
                    });
            if (editable) {
                if (!searchQuery.equals(searchHolder.input.getText().toString())) {
                    bindingQuery = true;
                    searchHolder.input.setText(searchQuery);
                    searchHolder.input.setSelection(searchHolder.input.length());
                    bindingQuery = false;
                }
                if (focusSearchPending) {
                    final EditText input = searchHolder.input;
                    input.post(() -> {
                        if (!focusSearchPending) return;
                        focusSearchPending = false;
                        input.requestFocus();
                        input.setSelection(input.length());
                        if (searchListener != null) searchListener.onSearchFocus(input);
                    });
                }
            } else {
                bindingQuery = true;
                if (!searchQuery.isEmpty()) searchHolder.input.setText("");
                searchQuery = "";
                bindingQuery = false;
                searchHolder.input.clearFocus();
            }
        }
    }

    private static final class Row {
        final String header;
        final AppEntry app;
        final boolean searchHeader;
        final boolean searchRow;

        private Row(String header, AppEntry app, boolean searchHeader, boolean searchRow) {
            this.header = header;
            this.app = app;
            this.searchHeader = searchHeader;
            this.searchRow = searchRow;
        }

        static Row header(String header) {
            return new Row(header, null, false, false);
        }

        static Row searchHeader() {
            return new Row("SEARCH", null, true, false);
        }

        static Row search() {
            return new Row(null, null, false, true);
        }

        static Row app(AppEntry app) {
            return new Row(null, app, false, false);
        }
    }

    private static final class HeaderHolder extends RecyclerView.ViewHolder {
        final TextView section;

        HeaderHolder(@NonNull View itemView) {
            super(itemView);
            section = itemView.findViewById(R.id.index_section);
        }
    }

    private static final class AppHolder extends RecyclerView.ViewHolder {
        final TextView name;

        AppHolder(@NonNull View itemView) {
            super(itemView);
            name = itemView.findViewById(R.id.index_name);
        }
    }

    private static final class SearchHolder extends RecyclerView.ViewHolder {
        final EditText input;
        final View close;

        SearchHolder(@NonNull View itemView) {
            super(itemView);
            input = itemView.findViewById(R.id.search_input);
            close = itemView.findViewById(R.id.search_close);
        }
    }
}
