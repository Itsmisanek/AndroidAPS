package cz.itsmisanek.aapsbuilder;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.Calendar;
import java.util.TimeZone;

public class EveningTest {
    private static final TimeZone PRAGUE = TimeZone.getTimeZone("Europe/Prague");

    private static long at(int day, int hour, int min) {
        Calendar c = Calendar.getInstance(PRAGUE);
        c.clear();
        c.set(2026, Calendar.DECEMBER, day, hour, min, 0);
        return c.getTimeInMillis();
    }

    @Test
    public void beforeSevenIsToday() {
        assertEquals(at(2, 19, 0), Evening.next(at(2, 18, 42), PRAGUE));
        assertEquals("Připomenout večer", Evening.buttonText(at(2, 18, 42), PRAGUE));
    }

    @Test
    public void afterSevenIsTomorrow() {
        assertEquals(at(3, 19, 0), Evening.next(at(2, 19, 0), PRAGUE));
        assertEquals(at(3, 19, 0), Evening.next(at(2, 22, 15), PRAGUE));
        assertEquals("Připomenout zítra večer", Evening.buttonText(at(2, 20, 0), PRAGUE));
    }
}
