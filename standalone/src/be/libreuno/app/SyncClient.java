package be.libreuno.app;

import android.content.SharedPreferences;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.UUID;

/**
 * Optional upload of readings to a self-hosted LibreTemp server (server/libretemp_server.py),
 * using the original app's API: core/Authentication/Login + refresh, core/Devices,
 * core/Temperatures/sync. Off unless a server is configured; the password is never stored,
 * only the access/refresh tokens.
 *
 * Each reading's Id is derived from its timestamp and implant UID, so re-uploading is harmless
 * (the server upserts by Id) and the local history format needs no extra field.
 */
final class SyncClient {

    /** Hard-coded in the original app (BeUno.Config.ApiKey); the self-hosted server checks it by default. */
    private static final String API_KEY = "86c995e5e0f54e72a0b35562d231e327";
    private static final double ESTIMATE_PENDING = -2147483648.0;  // the app's "let the server estimate" sentinel
    private static final int TIMEOUT_MS = 10000, BATCH = 200;

    private final SharedPreferences prefs;

    SyncClient(SharedPreferences prefs) { this.prefs = prefs; }

    boolean enabled() { return !url().isEmpty(); }
    String url() { return prefs.getString("sync_url", ""); }
    String email() { return prefs.getString("sync_email", ""); }
    String host() { String h = Uri.parse(url()).getHost(); return h == null ? url() : h; }

    static String readingId(String historyLine) {
        String[] p = historyLine.split(";");
        return UUID.nameUUIDFromBytes(("libreuno;" + p[0] + ";" + p[1]).getBytes(StandardCharsets.UTF_8)).toString();
    }

    /** Implant UID of a history line (older simulated readings carry a " (simulated)" suffix). */
    private static String uid(String historyLine) {
        return historyLine.split(";")[1].replaceAll("\\s.*$", "").toUpperCase(Locale.ROOT);
    }

    int pendingCount(List<String> history) {
        Set<String> done = prefs.getStringSet("sync_done", new HashSet<>());
        int n = 0;
        for (String l : history) if (!done.contains(readingId(l))) n++;
        return n;
    }

    /** Checks the credentials and stores the tokens. Blocking: call off the UI thread. */
    synchronized void signIn(String url, String email, String password) throws IOException {
        url = url.trim();
        if (!url.matches("(?i)https?://[^/\\s]+.*")) throw new IOException("URL must start with https:// (or http://)");
        if (!url.endsWith("/")) url += "/";
        JSONObject body = new JSONObject();
        try { body.put("Email", email.trim()).put("Password", password); } catch (JSONException e) { throw new IOException(e); }
        Response r = http(url, "POST", "core/Authentication/Login", body.toString(), null, null);
        if (r.code == 401 || r.code == 400) throw new IOException("Wrong e-mail or password");
        if (r.code != 200) throw new IOException("Server answered HTTP " + r.code);
        try {
            JSONObject j = new JSONObject(r.body);
            prefs.edit()
                    .putString("sync_url", url)
                    .putString("sync_email", email.trim())
                    .putString("sync_user", j.getJSONObject("UserInfo").getString("UserId"))
                    .putString("sync_access", j.getString("Token"))
                    .putString("sync_refresh", j.getString("RefreshToken"))
                    .remove("sync_done").remove("sync_delete").remove("sync_devices").remove("sync_error")
                    .apply();
        } catch (JSONException e) {
            throw new IOException("Not a LibreTemp server (unexpected login response)");
        }
    }

    void disable() {
        prefs.edit().remove("sync_url").remove("sync_email").remove("sync_user").remove("sync_access")
                .remove("sync_refresh").remove("sync_done").remove("sync_delete").remove("sync_devices").remove("sync_error")
                .remove("sync_last").apply();
    }

    /** Uploads every reading not yet acknowledged by the server. Blocking. Returns the number uploaded. */
    /** A reading deleted on the phone: if it was uploaded, delete it on the server at the next sync. */
    synchronized void forget(String historyLine) {
        String id = readingId(historyLine);
        if (!prefs.getStringSet("sync_done", new HashSet<>()).contains(id)) return;
        Set<String> deleted = new HashSet<>(prefs.getStringSet("sync_delete", new HashSet<>()));
        deleted.add(id);
        prefs.edit().putStringSet("sync_delete", deleted).apply();
    }

    private void deleteForgotten() throws IOException {
        Set<String> deleted = new HashSet<>(prefs.getStringSet("sync_delete", new HashSet<>()));
        try {
            for (String id : new ArrayList<>(deleted)) {
                Response r = call("DELETE", "core/Temperatures/" + id, null);
                if (r.code != 200 && r.code != 204 && r.code != 404) throw new IOException("Delete failed: HTTP " + r.code);
                deleted.remove(id);
            }
        } finally {
            prefs.edit().putStringSet("sync_delete", deleted).apply();
        }
    }

    synchronized int syncPending(List<String> history) throws IOException {
        if (!enabled()) return 0;
        Set<String> done = new HashSet<>(prefs.getStringSet("sync_done", new HashSet<>()));
        List<String> pending = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (String l : history) {
            String id = readingId(l);
            ids.add(id);
            if (!done.contains(id)) pending.add(l);
        }
        done.retainAll(ids);  // forget readings cleared from the phone
        int uploaded = 0;
        try {
            deleteForgotten();
            registerDevices(pending);
            for (int from = 0; from < pending.size(); from += BATCH) {
                JSONArray batch = new JSONArray();
                for (String l : pending.subList(from, Math.min(pending.size(), from + BATCH))) batch.put(temperature(l));
                Response r = call("POST", "core/Temperatures/sync", batch.toString());
                if (r.code != 200) throw new IOException("Upload failed: HTTP " + r.code);
                JSONArray ok = new JSONObject(r.body).getJSONArray("TemperaturesSynced");
                for (int i = 0; i < ok.length(); i++) done.add(ok.getJSONObject(i).getString("Id").toLowerCase(Locale.ROOT));
                uploaded += ok.length();
            }
            prefs.edit().putLong("sync_last", System.currentTimeMillis()).remove("sync_error").apply();
        } catch (JSONException e) {
            throw fail(new IOException("Unexpected server response"));
        } catch (IOException e) {
            throw fail(e);
        } finally {
            prefs.edit().putStringSet("sync_done", done).apply();
        }
        return uploaded;
    }

    String lastError() { return prefs.getString("sync_error", null); }
    long lastSync() { return prefs.getLong("sync_last", 0); }

    private IOException fail(IOException e) {
        prefs.edit().putString("sync_error", e.getMessage()).apply();
        return e;
    }

    /** The server only accepts readings of registered devices in the original app; register unknown UIDs. */
    private void registerDevices(List<String> pending) throws IOException, JSONException {
        Set<String> known = new HashSet<>(prefs.getStringSet("sync_devices", new HashSet<>()));
        Set<String> wanted = new HashSet<>();
        for (String l : pending) wanted.add(uid(l));
        wanted.removeAll(known);
        if (wanted.isEmpty()) return;
        Response list = call("GET", "core/Devices", null);
        if (list.code == 200) {
            JSONArray a = new JSONArray(list.body);
            for (int i = 0; i < a.length(); i++) known.add(a.getJSONObject(i).getString("Id").toUpperCase(Locale.ROOT));
        }
        for (String uid : wanted) {
            if (known.contains(uid)) continue;
            JSONObject d = new JSONObject()
                    .put("Id", uid).put("TagType", 0).put("Location", 0).put("Name", SimulatedImplant.isSimulatedUid(uid) ? "Simulated implant" : "LibreTemp")
                    .put("ConfigVersion", "1.0.1").put("MaxCapacity", 0).put("StartDate", iso(System.currentTimeMillis()));
            Response r = call("POST", "core/Devices/", d.toString());
            if (r.code != 200 && r.code != 409) throw new IOException("Device registration failed: HTTP " + r.code);
            known.add(uid);
        }
        prefs.edit().putStringSet("sync_devices", known).apply();
    }

    private static JSONObject temperature(String line) throws JSONException {
        String[] p = line.split(";");
        return new JSONObject()
                .put("Id", readingId(line))
                .put("RawValue", Double.parseDouble(p[2]))
                .put("EstimatedValue", ESTIMATE_PENDING)
                .put("Date", iso(Long.parseLong(p[0])))
                .put("TimeZoneId", TimeZone.getDefault().getID())
                .put("MoodTags", 0).put("ActivityTags", 0).put("LocationTags", 0)
                .put("Notes", "LibreTemp")
                .put("Simulated", SimulatedImplant.isSimulated(line))
                .put("DeviceId", uid(line));
    }

    private static String iso(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date(ms));
    }

    // ---- HTTP

    private static final class Response {
        final int code; final String body;
        Response(int code, String body) { this.code = code; this.body = body; }
    }

    /** Authenticated call; on 401 refreshes the access token once and retries. */
    private Response call(String method, String path, String body) throws IOException {
        Response r = http(url(), method, path, body, prefs.getString("sync_access", null), null);
        if (r.code != 401) return r;
        Response t = http(url(), "GET", "core/Authentication/refresh/" + prefs.getString("sync_user", ""), null,
                null, prefs.getString("sync_refresh", ""));
        if (t.code != 200) throw new IOException("Session expired: reconnect in Server settings");
        try {
            JSONObject j = new JSONObject(t.body);
            prefs.edit().putString("sync_access", j.getString("AccessToken"))
                    .putString("sync_refresh", j.getString("RefreshToken")).apply();
        } catch (JSONException e) {
            throw new IOException("Unexpected refresh response");
        }
        return http(url(), method, path, body, prefs.getString("sync_access", null), null);
    }

    private static Response http(String base, String method, String path, String body, String access,
                                 String refreshToken) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(base + path).openConnection();
        try {
            c.setConnectTimeout(TIMEOUT_MS);
            c.setReadTimeout(TIMEOUT_MS);
            c.setRequestMethod(method);
            c.setRequestProperty("BeUno-Api-Key", API_KEY);
            c.setRequestProperty("Client", "LibreTemp");
            c.setRequestProperty("Accept", "application/json");
            if (access != null) c.setRequestProperty("Authorization", "Bearer " + access);
            if (refreshToken != null) c.setRequestProperty("RefreshToken", refreshToken);
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                try (OutputStream o = c.getOutputStream()) { o.write(body.getBytes(StandardCharsets.UTF_8)); }
            }
            int code = c.getResponseCode();
            InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (in != null) try (InputStream i = in) {
                byte[] buf = new byte[8192];
                for (int n; (n = i.read(buf)) > 0; ) out.write(buf, 0, n);
            }
            return new Response(code, out.toString("UTF-8"));
        } finally {
            c.disconnect();
        }
    }
}
