package app.forapk.adclose;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class AdStore {
    static final String OVERLAY = "overlay";
    static final String AUTO = "auto";
    static final String SERVICE = "service";
    static final String LAST_MANUAL_ACTION = "last_manual_action";
    static final String RECORDS = "records";

    private static final int MAX_RECENT = 24;
    final SharedPreferences prefs;

    static final class Record {
        final String key;
        final String app;
        final int action;
        final long recent;
        final boolean favorite;
        final int confirmed;

        Record(String key, String app, int action, long recent, boolean favorite, int confirmed) {
            this.key = key;
            this.app = app;
            this.action = action;
            this.recent = recent;
            this.favorite = favorite;
            this.confirmed = confirmed;
        }

        String name() {
            return action == AdDetector.DISMISS ? "창 닫기" : "닫기 버튼";
        }
    }

    AdStore(Context context) {
        prefs = context.getSharedPreferences("ad_close", Context.MODE_PRIVATE);
    }

    boolean enabled(String option) {
        return prefs.getBoolean(option, false);
    }

    void set(String option, boolean value) {
        prefs.edit().putBoolean(option, value).apply();
    }

    List<Record> records() {
        List<Record> result = new ArrayList<>();
        try {
            JSONArray values = new JSONArray(prefs.getString(RECORDS, "[]"));
            for (int i = 0; i < values.length(); i++) {
                JSONObject item = values.getJSONObject(i);
                result.add(new Record(item.getString("key"), item.getString("app"),
                        item.getInt("action"), item.getLong("recent"), item.getBoolean("favorite"),
                        item.optInt("confirmed")));
            }
        } catch (JSONException ignored) {
        }
        result.sort(Comparator.comparing((Record item) -> item.favorite).reversed()
                .thenComparing(Comparator.comparingLong((Record item) -> item.recent).reversed()));
        return result;
    }

    void discover(String app, AdDetector.Candidate candidate) {
        List<Record> records = records();
        for (Record record : records) {
            if (record.key.equals(candidate.key)) return;
        }
        records.add(new Record(candidate.key, app, candidate.action, System.currentTimeMillis(), false, 0));
        save(records);
    }

    void toggleFavorite(String key) {
        List<Record> records = records();
        for (int i = 0; i < records.size(); i++) {
            Record record = records.get(i);
            if (!record.key.equals(key)) continue;
            records.set(i, new Record(record.key, record.app, record.action, record.recent,
                    !record.favorite, record.confirmed));
            save(records);
            return;
        }
    }

    void confirm(String key) {
        List<Record> records = records();
        for (int i = 0; i < records.size(); i++) {
            Record record = records.get(i);
            if (!record.key.equals(key)) continue;
            records.set(i, new Record(record.key, record.app, record.action, System.currentTimeMillis(),
                    record.favorite, record.confirmed + 1));
            save(records);
            return;
        }
    }

    private void save(List<Record> records) {
        records.sort(Comparator.comparingLong((Record item) -> item.recent).reversed());
        JSONArray items = new JSONArray();
        int recent = 0;
        try {
            for (Record record : records) {
                if (!record.favorite && recent++ >= MAX_RECENT) continue;
                JSONObject entry = new JSONObject();
                entry.put("key", record.key);
                entry.put("app", record.app);
                entry.put("action", record.action);
                entry.put("recent", record.recent);
                entry.put("favorite", record.favorite);
                entry.put("confirmed", record.confirmed);
                items.put(entry);
            }
        } catch (JSONException exception) {
            throw new IllegalStateException(exception);
        }
        prefs.edit().putString(RECORDS, items.toString()).apply();
    }
}
