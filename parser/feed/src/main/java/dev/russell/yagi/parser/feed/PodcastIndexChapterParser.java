package dev.russell.yagi.parser.feed;

import android.util.Log;

import dev.russell.yagi.model.feed.Chapter;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

public class PodcastIndexChapterParser {
    private static final String TAG = "PodcastIndexChapters";

    public static List<Chapter> parse(String jsonStr) {
        try {
            List<Chapter> chapters = new ArrayList<>();
            JSONObject obj = new JSONObject(jsonStr);
            JSONArray objChapters = obj.getJSONArray("chapters");
            for (int i = 0; i < objChapters.length(); i++) {
                JSONObject jsonObject = objChapters.getJSONObject(i);
                // seconds, and the specification allows fractions ("startTime": 94.5)
                double startTime = jsonObject.optDouble("startTime", 0);
                String title = jsonObject.optString("title");
                String link = jsonObject.optString("url");
                String img = jsonObject.optString("img");
                chapters.add(new Chapter(Math.round(startTime * 1000), title, link, img));
            }
            return chapters;
        } catch (JSONException e) {
            Log.e(TAG, "Failed to parse Podcast Index chapters JSON", e);
        }
        return null;
    }
}
