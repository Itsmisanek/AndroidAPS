package cz.itsmisanek.aapsbuilder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Very small GitHub REST client. Returns null on any error. */
final class GitHub {
    private static final String API = "https://api.github.com";

    private GitHub() {
    }

    static String get(String path, String token) {
        return request("GET", path, token, null);
    }

    /** Returns the HTTP status code of a GET, or -1 when there is no answer. */
    static int status(String path, String token) {
        HttpURLConnection c = null;
        try {
            c = open(API + path, token);
            return c.getResponseCode();
        } catch (IOException e) {
            return -1;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    static boolean post(String path, String token, String json) {
        return request("POST", path, token, json) != null;
    }

    /** HTTP status code and body of one call. code is -1 when there is no answer. */
    static final class Result {
        final int code;
        final String body;

        Result(int code, String body) {
            this.code = code;
            this.body = body;
        }

        boolean ok() {
            return code >= 200 && code < 300;
        }
    }

    /** Like {@link #request}, but also returns the status code and the body of an error answer. */
    static Result call(String method, String path, String token, String body) {
        HttpURLConnection c = null;
        try {
            c = open(API + path, token);
            c.setRequestMethod(method);
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                try (OutputStream out = c.getOutputStream()) {
                    out.write(body.getBytes(StandardCharsets.UTF_8));
                }
            }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String text = "";
            if (in != null) {
                try (InputStream i = in) {
                    text = readAll(i);
                }
            }
            return new Result(code, text);
        } catch (IOException e) {
            return new Result(-1, "");
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String request(String method, String path, String token, String body) {
        HttpURLConnection c = null;
        try {
            c = open(API + path, token);
            c.setRequestMethod(method);
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                try (OutputStream out = c.getOutputStream()) {
                    out.write(body.getBytes(StandardCharsets.UTF_8));
                }
            }
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) return null;
            if (code == 204) return "";
            try (InputStream in = c.getInputStream()) {
                return readAll(in);
            }
        } catch (IOException e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** An HTTP answer that is not a success, with its status code. */
    static final class HttpError extends IOException {
        final int code;

        HttpError(int code) {
            super("HTTP " + code);
            this.code = code;
        }
    }

    /**
     * Opens a download. GitHub answers artifact downloads with a redirect to storage,
     * which must be fetched without the token, so redirects are followed by hand.
     */
    static HttpURLConnection openDownload(String url, String token) throws IOException {
        return openDownload(url, token, 0);
    }

    /**
     * Like {@link #openDownload(String, String)}, but asks the storage for the file from byte
     * {@code from} on, to go on after a break. The answer is 206 when the server can do that,
     * or 200 with the whole file when it cannot (the caller then starts again).
     */
    static HttpURLConnection openDownload(String url, String token, long from) throws IOException {
        HttpURLConnection c = open(url, token);
        c.setInstanceFollowRedirects(false);
        int code = c.getResponseCode();
        if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
            String location = c.getHeaderField("Location");
            c.disconnect();
            c = (HttpURLConnection) new URL(location).openConnection();
            c.setConnectTimeout(30000);
            c.setReadTimeout(60000);
            if (from > 0) c.setRequestProperty("Range", "bytes=" + from + "-");
            code = c.getResponseCode();
            if (code == 416 && from > 0) {
                // the saved part does not fit any more: start again from the beginning
                c.disconnect();
                return openDownload(url, token, 0);
            }
        }
        if (code != 200 && code != 206) {
            c.disconnect();
            throw new HttpError(code);
        }
        return c;
    }

    private static HttpURLConnection open(String url, String token) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(30000);
        c.setReadTimeout(60000);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
        c.setRequestProperty("User-Agent", "Auto-AAPS");
        if (token != null && !token.isEmpty()) c.setRequestProperty("Authorization", "Bearer " + token);
        return c;
    }

    static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toString(StandardCharsets.UTF_8.name());
    }
}
