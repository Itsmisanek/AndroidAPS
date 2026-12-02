package cz.itsmisanek.aapsbuilder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ReleaseTest {
    @Test
    public void readsReleaseFromVersionName() {
        assertEquals("4.0.1", Release.of("4.0.1"));
        assertEquals("4.0.1", Release.of("4.0.1-aapsclient"));
        assertEquals("3.3.2.1", Release.of("v3.3.2.1"));
        assertNull(Release.of("dev-abc"));
        assertNull(Release.of(""));
        assertNull(Release.of(null));
    }

    @Test
    public void comparesAsNumbersNotText() {
        assertTrue(Release.compare("4.10.0", "4.9.0") > 0); // text order would say the opposite
        assertTrue(Release.compare("4.0.1", "4.0.0") > 0);
        assertEquals(0, Release.compare("4.0", "4.0.0"));
        assertEquals(0, Release.compare("4.0.1-aapsclient", "4.0.1"));
        assertTrue(Release.compare("3.3.2.1", "3.3.2") > 0);
    }

    @Test
    public void newerNeedsTwoReleases() {
        assertTrue(Release.newer("4.0.1", "4.0.0"));
        assertFalse(Release.newer("4.0.1", "4.0.1"));
        assertFalse(Release.newer("", "4.0.0"));
    }
}
