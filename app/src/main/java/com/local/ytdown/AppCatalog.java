package com.local.ytdown;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.Collator;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

final class AppCatalog {
    record Entry(String name, String label, String index) {
        Entry(String name, String label) {
            this(name, label, AppSearch.index(label, name));
        }
    }

    final List<Entry> entries;
    final String locale;
    final long created;

    AppCatalog(List<Entry> entries, String locale, long created) {
        this.entries = new ArrayList<>(entries);
        Collator order = Collator.getInstance();
        this.entries.sort((a, b) -> order.compare(a.label(), b.label()));
        this.locale = locale;
        this.created = created;
    }

    boolean valid(String language, long now) {
        return locale.equals(language) && now >= created && now - created < 12 * 60 * 60 * 1000L;
    }

    // Only take the selection snapshot on entry or a deliberate refresh.
    List<Entry> ordered(Set<String> selected) {
        List<Entry> result = new ArrayList<>(entries.size());
        for (Entry e : entries) if (selected.contains(e.name())) result.add(e);
        for (Entry e : entries) if (!selected.contains(e.name())) result.add(e);
        return result;
    }

    String encode() throws JSONException {
        JSONArray rows = new JSONArray();
        for (Entry e : entries) rows.put(new JSONArray().put(e.name()).put(e.label()));
        return new JSONObject().put("locale", locale).put("created", created).put("rows", rows).toString();
    }

    static AppCatalog decode(String data) throws JSONException {
        JSONObject root = new JSONObject(data);
        JSONArray rows = root.getJSONArray("rows");
        List<Entry> entries = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONArray row = rows.getJSONArray(i);
            entries.add(new Entry(row.getString(0), row.getString(1)));
        }
        return new AppCatalog(entries, root.getString("locale"), root.getLong("created"));
    }
}
