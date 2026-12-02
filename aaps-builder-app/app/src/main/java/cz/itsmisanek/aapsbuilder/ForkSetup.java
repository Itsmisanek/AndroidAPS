package cz.itsmisanek.aapsbuilder;

import android.content.Context;
import android.util.Base64;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Makes the user's fork of AndroidAPS ready for this app, with no clicks:
 * 1. "Sync fork": brings master up to date with nightscout/AndroidAPS, so the fork knows the
 *    newest version and the right Java version for it.
 * 2. Puts the "AAPS Auto Update" workflow (bundled in this app) into the fork, or updates it
 *    when the app has a newer one.
 * 3. Switches that workflow on.
 * The fork itself and the signing key in its Secrets must already exist (official AAPS
 * "build via browser" guide). The token needs Actions, Contents and Workflows: Read and write.
 */
final class ForkSetup {
    static final String REPO = "AndroidAPS";
    static final String WORKFLOW = "aaps-auto-update.yml";
    private static final String WORKFLOW_PATH = ".github/workflows/" + WORKFLOW;

    private ForkSetup() {
    }

    /** Result for the page: ok, and a short Czech message for the user. */
    static final class Status {
        final boolean ok;
        final String message;

        Status(boolean ok, String message) {
            this.ok = ok;
            this.message = message;
        }

        String toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("ok", ok);
                o.put("message", message);
            } catch (JSONException ignored) {
            }
            return o.toString();
        }
    }

    /** Runs all steps. Safe to call often: steps that are already done change nothing. */
    static synchronized Status ensure(Context context, String user, String token) {
        if (user.isEmpty() || token.isEmpty()) return new Status(false, "Nejsi přihlášený.");
        String repoPath = "/repos/" + user + "/" + REPO;

        GitHub.Result repo = GitHub.call("GET", repoPath, token, null);
        if (repo.code == 401) return new Status(false, "Přístupový klíč nefunguje.");
        if (repo.code == 404) return new Status(false, "Nenašel jsem " + user + "/" + REPO
                + ". Nejdřív si na GitHubu udělej fork nightscout/AndroidAPS.");
        if (!repo.ok()) return new Status(false, "GitHub neodpovídá (" + repo.code + ").");
        String branch;
        try {
            branch = new JSONObject(repo.body).optString("default_branch", "master");
        } catch (JSONException e) {
            branch = "master";
        }

        // 1. Sync fork. 409 = the fork has its own changes in the same files: leave it as it is.
        GitHub.Result sync = GitHub.call("POST", repoPath + "/merge-upstream", token,
                "{\"branch\":\"" + branch + "\"}");
        String syncNote = "";
        if (sync.code == 403 || sync.code == 404) {
            return new Status(false, "Klíč nemá právo upravit fork. V nastavení klíče dej Contents a Workflows: Read and write.");
        } else if (!sync.ok()) {
            syncNote = " Fork se nepodařilo srovnat s originálem (" + sync.code + "), pokračuji bez toho.";
        }

        // 2. The workflow file.
        byte[] wanted = readAsset(context, WORKFLOW);
        if (wanted == null) return new Status(false, "V aplikaci chybí " + WORKFLOW + ".");
        GitHub.Result file = GitHub.call("GET", repoPath + "/contents/" + WORKFLOW_PATH + "?ref=" + branch, token, null);
        String oldSha = null;
        if (file.ok()) {
            try {
                oldSha = new JSONObject(file.body).optString("sha", null);
            } catch (JSONException ignored) {
            }
        } else if (file.code != 404) {
            return new Status(false, "Nepodařilo se přečíst fork (" + file.code + ").");
        }
        if (oldSha == null || !oldSha.equals(gitBlobSha(wanted))) {
            JSONObject put = new JSONObject();
            try {
                put.put("message", oldSha == null ? "Add AAPS Auto Update workflow (AAPS Builder app)"
                        : "Update AAPS Auto Update workflow (AAPS Builder app)");
                put.put("content", Base64.encodeToString(wanted, Base64.NO_WRAP));
                put.put("branch", branch);
                if (oldSha != null) put.put("sha", oldSha);
            } catch (JSONException e) {
                return new Status(false, "Chyba: " + e.getMessage());
            }
            GitHub.Result w = GitHub.call("PUT", repoPath + "/contents/" + WORKFLOW_PATH, token, put.toString());
            if (w.code == 403 || w.code == 404) {
                return new Status(false, "Klíč nemá právo nahrát workflow. V nastavení klíče dej Contents a Workflows: Read and write.");
            }
            if (!w.ok()) return new Status(false, "Workflow se nepodařilo nahrát (" + w.code + ").");
        }

        // 3. Make sure GitHub runs it (a fork can have it switched off).
        GitHub.call("PUT", repoPath + "/actions/workflows/" + WORKFLOW + "/enable", token, null);

        return new Status(true, "Fork je připravený." + syncNote);
    }

    /** The id git gives a file: sha1("blob <size>\0" + content). GitHub returns it as "sha". */
    static String gitBlobSha(byte[] content) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            md.update(("blob " + content.length + "\0").getBytes(StandardCharsets.US_ASCII));
            md.update(content);
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            return "";
        }
    }

    private static byte[] readAsset(Context context, String name) {
        try (InputStream in = context.getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        } catch (IOException e) {
            return null;
        }
    }
}
