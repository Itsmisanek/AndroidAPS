package cz.itsmisanek.aapsbuilder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.TimeZone;

public class StatusModelTest {
    private static final long NOW = 1_764_700_000_000L;

    private static StatusModel.In base(String label) {
        StatusModel.In in = new StatusModel.In();
        in.label = label;
        in.now = NOW;
        in.tz = TimeZone.getTimeZone("Europe/Prague");
        in.latestTag = "4.0.1";
        in.checkedAt = NOW - 60_000;
        return in;
    }

    private static Pending ready(String name, long code) {
        Pending p = new Pending();
        p.phase = Phase.READY;
        p.tag = "4.0.1";
        p.apkName = name;
        p.apkCode = code;
        p.apkSize = 80L << 20;
        return p;
    }

    @Test
    public void upToDateShowsInstalledVersion() {
        StatusModel.In in = base("AAPS");
        in.installedName = "4.0.1";
        in.installedCode = 1500;
        StatusModel.Out o = StatusModel.evaluate(in);
        assertEquals("4.0.1", o.ringValue);
        assertEquals("V telefonu", o.ringLabel);
        assertEquals("V telefonu máš aktuální verzi.", o.title);
        assertEquals(StatusModel.Action.CHECK, o.action);
    }

    @Test
    public void newVersionOffersPrepare() {
        StatusModel.In in = base("AAPS");
        in.installedName = "4.0.0";
        in.installedCode = 1500;
        StatusModel.Out o = StatusModel.evaluate(in);
        assertEquals("Je dostupná nová verze.", o.title);
        assertEquals(StatusModel.Action.PREPARE, o.action);
        assertEquals("Připravit aktualizaci", o.action.label);
    }

    @Test
    public void notInstalled() {
        StatusModel.In in = base("AAPS");
        StatusModel.Out o = StatusModel.evaluate(in);
        assertEquals("AAPS zatím v tomto telefonu není nainstalované.", o.title);
        assertEquals("Není v telefonu", o.ringLabel);
    }

    @Test
    public void failedCheckNeverSaysUpToDate() {
        StatusModel.In in = base("AAPS");
        in.installedName = "4.0.1";
        in.installedCode = 1500;
        in.lastCheckFailed = true;
        StatusModel.Out o = StatusModel.evaluate(in);
        assertEquals("Dostupnou verzi se nepodařilo ověřit.", o.title);
        assertEquals(StatusModel.Action.CHECK, o.action);
        assertTrue(o.lines.get(0).startsWith("Poslední známé vydání: 4.0.1"));
    }

    @Test
    public void oldCheckNeverSaysUpToDate() {
        StatusModel.In in = base("AAPS");
        in.installedName = "4.0.1";
        in.installedCode = 1500;
        in.checkedAt = NOW - 3L * 24 * 60 * 60 * 1000;
        assertEquals("Dostupnou verzi se nepodařilo ověřit.", StatusModel.evaluate(in).title);
    }

    @Test
    public void noReleaseKnown() {
        StatusModel.In in = base("AAPS");
        in.latestTag = "";
        in.installedName = "4.0.0";
        in.installedCode = 1500;
        assertEquals("Dostupnou verzi se nepodařilo ověřit.",
                StatusModel.evaluate(in).title);
    }

    /** Scenario 1 and 2: notification gone or install cancelled, the APK is still ready. */
    @Test
    public void readyApkOffersInstallAfterCancel() {
        StatusModel.In in = base("AAPSClient");
        in.installedName = "4.0.0-aapsclient";
        in.installedCode = 1500;
        in.p = ready("4.0.1-aapsclient", 1500); // same versionCode, newer release
        StatusModel.Out o = StatusModel.evaluate(in);
        assertEquals("Aktualizace je stažená a čeká na instalaci.", o.title);
        assertEquals(StatusModel.Action.INSTALL, o.action);
        assertEquals("Nainstalovat", o.action.label);
        assertEquals("4.0.0", o.ringValue); // the ring shows what really is in the phone
    }

    /** Scenario 3: installed now, the ready state must not show any more. */
    @Test
    public void readyApkAlreadyInstalledShowsUpToDate() {
        StatusModel.In in = base("AAPS");
        in.installedName = "4.0.1";
        in.installedCode = 1500;
        in.p = ready("4.0.1", 1500);
        StatusModel.Out o = StatusModel.evaluate(in);
        assertEquals("V telefonu máš aktuální verzi.", o.title);
        assertEquals(StatusModel.Action.CHECK, o.action);
    }

    /** Scenario 8: lower versionCode than the phone: no normal update to an older version. */
    @Test
    public void lowerVersionCodeIsNotOffered() {
        StatusModel.In in = base("AAPS");
        in.installedName = "4.0.0";
        in.installedCode = 1600;
        in.p = ready("4.0.1", 1500);
        StatusModel.Out o = StatusModel.evaluate(in);
        assertEquals("V telefonu už máš novější verzi.", o.title);
        assertEquals(StatusModel.Action.CHECK, o.action);
    }

    /** Scenario 6: both apps chosen, each card is decided only from its own facts. */
    @Test
    public void twoAppsAreIndependent() {
        StatusModel.In aaps = base("AAPS");
        aaps.installedName = "4.0.1";
        aaps.installedCode = 1500;
        StatusModel.In client = base("AAPSClient");
        client.installedName = "4.0.0-aapsclient";
        client.installedCode = 1500;
        client.p = ready("4.0.1-aapsclient", 1500);
        StatusModel.Out a = StatusModel.evaluate(aaps);
        StatusModel.Out c = StatusModel.evaluate(client);
        assertEquals(StatusModel.Action.CHECK, a.action);
        assertEquals("V telefonu máš aktuální verzi.", a.title);
        assertEquals(StatusModel.Action.INSTALL, c.action);
    }

    @Test
    public void buildingShowsProgressWithoutPercent() {
        StatusModel.In in = base("AAPS");
        in.installedName = "4.0.0";
        Pending p = new Pending();
        p.phase = Phase.BUILDING;
        p.tag = "4.0.1";
        p.runStatus = "queued";
        in.p = p;
        StatusModel.Out o = StatusModel.evaluate(in);
        assertEquals(StatusModel.Action.PROGRESS, o.action);
        assertEquals("Zobrazit průběh", o.action.label);
        assertEquals("Čeká ve frontě.", o.progress);
        assertEquals(-1, o.percent);
        p.runStatus = "in_progress";
        p.runStartedAt = NOW - 5 * 60_000;
        assertTrue(StatusModel.evaluate(in).progress.startsWith("Sestavuje se od "));
    }

    @Test
    public void downloadShowsMegabytes() {
        StatusModel.In in = base("AAPS");
        Pending p = new Pending();
        p.phase = Phase.DOWNLOADING;
        p.tag = "4.0.1";
        p.bytes = 36L << 20;
        p.artifactSize = 82L << 20;
        in.p = p;
        StatusModel.Out o = StatusModel.evaluate(in);
        assertEquals("Stahuje se · 36 z 82 MB", o.progress);
        assertEquals(43, o.percent);
        p.artifactSize = 0;
        assertEquals("Stahuje se · 36 MB", StatusModel.evaluate(in).progress);
    }

    /** Scenario 7: waiting for Wi-Fi offers one download over mobile data. */
    @Test
    public void waitingForWifiOffersMobileOnce() {
        StatusModel.In in = base("AAPS");
        Pending p = new Pending();
        p.phase = Phase.WAIT_WIFI;
        p.tag = "4.0.1";
        in.p = p;
        StatusModel.Out o = StatusModel.evaluate(in);
        assertEquals("Sestavení je hotové. Čeká na Wi-Fi.", o.progress);
        assertEquals("once_mobile", o.extraId);
        assertEquals("Jednou stáhnout přes mobilní data", o.extraLabel);
    }

    /** Scenario 4 and 5: broken or deleted file with the build result still on GitHub. */
    @Test
    public void badFileOffersRetryDownloadWhileResultExists() {
        StatusModel.In in = base("AAPS");
        in.installedName = "4.0.0";
        Pending p = new Pending();
        p.phase = Phase.BAD_FILE;
        p.tag = "4.0.1";
        p.error = "Stažený soubor v telefonu chybí. Stáhni ho znovu.";
        p.artifactId = 42;
        p.artifactExpiresAt = NOW + 60_000;
        in.p = p;
        StatusModel.Out o = StatusModel.evaluate(in);
        assertEquals(StatusModel.Action.RETRY_DOWNLOAD, o.action);
        assertEquals("Opakovat stažení", o.action.label);
        assertEquals(p.error, o.error);
        p.artifactExpiresAt = NOW - 1;
        assertEquals(StatusModel.Action.PREPARE, StatusModel.evaluate(in).action);
    }

    @Test
    public void downloadFailedOffersRetry() {
        StatusModel.In in = base("AAPS");
        Pending p = new Pending();
        p.phase = Phase.DOWNLOAD_FAILED;
        p.tag = "4.0.1";
        p.artifactId = 7;
        in.p = p;
        assertEquals(StatusModel.Action.RETRY_DOWNLOAD, StatusModel.evaluate(in).action);
    }

    @Test
    public void buildFailedOffersPrepareAgain() {
        StatusModel.In in = base("AAPS");
        Pending p = new Pending();
        p.phase = Phase.BUILD_FAILED;
        p.tag = "4.0.1";
        in.p = p;
        StatusModel.Out o = StatusModel.evaluate(in);
        assertEquals(StatusModel.Action.PREPARE, o.action);
        assertEquals("bad", o.tone);
    }
}
