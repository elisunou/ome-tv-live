package com.omestrem.livetv.providers;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.Html;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Public channel pages only; playback sessions are created by the site in the player. */
final class AntenaLiveCatalog {
    private static final String GUIDE = "https://antena1.live/live-tv/";
    private static final String PREFS = "ome_test_antena_live_guide";
    private static final long MAX_AGE = 6 * 60 * 60 * 1000L;
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();
    private static final Pattern SECTION = Pattern.compile(
            "<section\\b[^>]*data-ch-group[^>]*>\\s*<h2[^>]*>(.*?)</h2>(.*?)</section>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern CARD = Pattern.compile(
            "<article\\b[^>]*class=\"[^\"]*a1-chcard[^>]*>.*?<a\\s+href=\"(https://antena1\\.live/[^\"]+)\"[^>]*>(.*?)</a>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern IMAGE = Pattern.compile(
            "<img\\b[^>]*src=\"(https://antena1\\.live/[^\"]+)\"",
            Pattern.CASE_INSENSITIVE);
    private static volatile JSONArray snapshot = new JSONArray();
    private static volatile long loadedAt;
    private static volatile boolean enabled;
    private static boolean refreshing;

    private AntenaLiveCatalog() {}

    static void initialize(Context context) {
        enabled = true;
        Context app = context.getApplicationContext();
        SharedPreferences prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        try {
            snapshot = new JSONArray(prefs.getString("channels", "[]"));
            loadedAt = prefs.getLong("loadedAt", 0);
        } catch (Exception ignored) {}
        if (snapshot.length() > 0 && System.currentTimeMillis() - loadedAt >= MAX_AGE)
            WORK.execute(() -> fetch(app));
    }

    static void ensure(Context context) {
        if (enabled && snapshot.length() == 0) fetch(context.getApplicationContext());
    }

    static JSONArray merge(JSONArray original, boolean addMissing) {
        if (!enabled || snapshot.length() == 0) return original;
        JSONArray merged = new JSONArray();
        Map<String, Integer> positions = new HashMap<>();
        for (int i = 0; i < original.length(); i++) {
            JSONObject channel = original.optJSONObject(i);
            if (channel == null) continue;
            try {
                JSONObject copy = new JSONObject(channel.toString());
                positions.putIfAbsent(IptvOrgCatalog.key(copy.optString("name")), merged.length());
                merged.put(copy);
            } catch (Exception ignored) {}
        }
        for (int i = 0; i < snapshot.length(); i++) {
            JSONObject channel = snapshot.optJSONObject(i);
            if (channel == null) continue;
            try {
                String nameKey = IptvOrgCatalog.key(channel.optString("name"));
                Integer match = positions.get(nameKey);
                if (match == null && addMissing) {
                    positions.put(nameKey, merged.length());
                    merged.put(new JSONObject(channel.toString()));
                } else if (match != null) {
                    JSONObject existing = merged.getJSONObject(match);
                    existing.put("antenaPage", channel.optString("antenaPage"));
                    if (existing.optString("logo").isEmpty())
                        existing.put("logo", channel.optString("logo"));
                }
            } catch (Exception ignored) {}
        }
        return merged;
    }

    static JSONArray parse(String html) {
        JSONArray channels = new JSONArray();
        Set<String> seen = new HashSet<>();
        Matcher sections = SECTION.matcher(html);
        while (sections.find()) {
            String category = category(clean(sections.group(1)));
            Matcher cards = CARD.matcher(sections.group(2));
            while (cards.find()) {
                String page = cards.group(1), name = clean(cards.group(2));
                if (!validPage(page) || name.isEmpty() || !seen.add(page)) continue;
                String logo = "";
                int imageStart = Math.max(0, cards.start() - 300);
                Matcher image = IMAGE.matcher(sections.group(2).substring(imageStart, cards.start()));
                while (image.find()) logo = image.group(1);
                String slug = page.substring(page.lastIndexOf('/', page.length() - 2) + 1,
                        page.length() - 1);
                try {
                    channels.put(new JSONObject().put("id", "antena:" + slug)
                            .put("name", name).put("category", category)
                            .put("logo", logo).put("antenaPage", page)
                            .put("provider", "Antena Live"));
                } catch (Exception ignored) {}
            }
        }
        return channels;
    }

    static boolean validPage(String value) {
        try {
            URL url = new URL(value);
            return "https".equals(url.getProtocol())
                    && "antena1.live".equalsIgnoreCase(url.getHost())
                    && url.getPort() == -1 && url.getUserInfo() == null
                    && url.getQuery() == null && url.getRef() == null
                    && ("/antena-1-live/".equals(url.getPath())
                    || url.getPath().matches("/live-tv/[a-z0-9-]+/"));
        } catch (Exception ignored) { return false; }
    }

    private static String category(String value) {
        switch (value.toLowerCase(java.util.Locale.ROOT)) {
            case "generaliste": return "generaliste";
            case "știri": return "stiri";
            case "filme și seriale": return "filme";
            case "sport": return "sport";
            case "documentare": return "documentare";
            case "copii": return "copii";
            case "muzică": return "muzica";
            case "religioase": return "religioase";
            case "regionale": return "regionale";
            default: return "diverse";
        }
    }

    private static String clean(String value) {
        return Html.fromHtml(value.replaceAll("<[^>]+>", ""), Html.FROM_HTML_MODE_LEGACY)
                .toString().replace('\u00a0', ' ').trim();
    }

    private static synchronized void fetch(Context context) {
        if (refreshing) return;
        refreshing = true;
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(GUIDE).openConnection();
            connection.setConnectTimeout(10_000);
            connection.setReadTimeout(15_000);
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 OME-Test/1");
            if (connection.getResponseCode() != 200) return;
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            try (InputStream input = connection.getInputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (output.size() + count > 1024 * 1024) return;
                    output.write(buffer, 0, count);
                }
            }
            JSONArray parsed = parse(output.toString(StandardCharsets.UTF_8.name()));
            android.util.Log.i("OmeAntenaCatalog", "public channel pages=" + parsed.length());
            if (parsed.length() < 100) return; // Never cache a challenge/error page.
            snapshot = parsed;
            loadedAt = System.currentTimeMillis();
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString("channels", parsed.toString()).putLong("loadedAt", loadedAt).apply();
        } catch (Exception ignored) {
            // Preserve the last successful catalogue when the site is unavailable.
        } finally {
            if (connection != null) connection.disconnect();
            refreshing = false;
        }
    }
}
