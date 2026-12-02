package cz.itsmisanek.aapsbuilder;

import java.util.Calendar;
import java.util.TimeZone;

/** "Remind me in the evening": the next 19:00 in local time. */
final class Evening {
    static final int HOUR = 19;

    private Evening() {
    }

    /** Today 19:00 when it is still before that, else tomorrow 19:00. */
    static long next(long now, TimeZone tz) {
        Calendar c = Calendar.getInstance(tz);
        c.setTimeInMillis(now);
        c.set(Calendar.HOUR_OF_DAY, HOUR);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        if (c.getTimeInMillis() <= now) c.add(Calendar.DAY_OF_MONTH, 1);
        return c.getTimeInMillis();
    }

    static boolean isTomorrow(long now, TimeZone tz) {
        Calendar a = Calendar.getInstance(tz);
        a.setTimeInMillis(now);
        Calendar b = Calendar.getInstance(tz);
        b.setTimeInMillis(next(now, tz));
        return a.get(Calendar.DAY_OF_YEAR) != b.get(Calendar.DAY_OF_YEAR);
    }

    static String buttonText(long now, TimeZone tz) {
        return isTomorrow(now, tz) ? "Připomenout zítra večer" : "Připomenout večer";
    }
}
