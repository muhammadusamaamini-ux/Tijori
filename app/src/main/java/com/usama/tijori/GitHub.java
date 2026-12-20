package com.usama.tijori;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * Sync between phone and PC: reads and writes the locked vault file in the user's own private
 * GitHub repository. It can only reach that repository's information and its vault.tijori file.
 * What it sends is the already-locked (encrypted) file; it never sees an unlocked password.
 */
final class GitHub {
    private static final Pattern REPO = Pattern.compile("^[A-Za-z0-9-]+/[A-Za-z0-9._-]+$");

    static String request(String method, String repo, String token, String path, String body) {
        int status = 0;
        String text = "";
        HttpURLConnection c = null;
        try {
            boolean put = "PUT".equals(method);
            if (!(put || "GET".equals(method))) throw new IllegalArgumentException("method");
            if (repo == null || !REPO.matcher(repo).matches()) throw new IllegalArgumentException("repo");
            if (!("".equals(path) || "/contents/vault.tijori".equals(path))) throw new IllegalArgumentException("path");
            if (put && "".equals(path)) throw new IllegalArgumentException("path");

            c = (HttpURLConnection) new URL("https://api.github.com/repos/" + repo + path).openConnection();
            c.setRequestMethod(method);
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setUseCaches(false);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Authorization", "Bearer " + token);
            c.setRequestProperty("Accept", "application/vnd.github+json");
            c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            c.setRequestProperty("User-Agent", "Tijori");
            c.setRequestProperty("Cache-Control", "no-cache");
            if (put) {
                byte[] b = (body == null ? "" : body).getBytes(StandardCharsets.UTF_8);
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                c.setFixedLengthStreamingMode(b.length);
                try (OutputStream out = c.getOutputStream()) { out.write(b); }
            }
            status = c.getResponseCode();
            InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in != null) {
                try (InputStream i = in) {
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    byte[] buf = new byte[16384];
                    int n, total = 0;
                    while ((n = i.read(buf)) > 0) {
                        total += n;
                        if (total > 30 * 1024 * 1024) break;
                        bo.write(buf, 0, n);
                    }
                    text = bo.toString("UTF-8");
                }
            }
        } catch (Exception e) {
            if (status == 0) text = "";
        } finally {
            if (c != null) c.disconnect();
        }
        try {
            JSONObject o = new JSONObject();
            o.put("status", status);
            o.put("text", text);
            return o.toString();
        } catch (Exception e) {
            return "{\"status\":0,\"text\":\"\"}";
        }
    }
}
