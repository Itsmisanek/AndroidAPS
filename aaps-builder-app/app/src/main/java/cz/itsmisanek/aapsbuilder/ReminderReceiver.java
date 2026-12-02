package cz.itsmisanek.aapsbuilder;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** The "Připomenout večer" button of the ready notification. */
public class ReminderReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Notify.ACTION_REMIND.equals(intent.getAction())) return;
        AppKind k = AppKind.ofVariant(intent.getStringExtra(Notify.EXTRA_VARIANT));
        if (k == null) return;
        long at = Reminder.schedule(context, k);
        Notify.cancelReady(context, k);
        if (at > 0) {
            boolean tomorrow = !new SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(new Date(at))
                    .equals(new SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(new Date()));
            Toast.makeText(context, "Připomenu ti " + k.label + (tomorrow ? " zítra" : "") + " v 19:00.",
                    Toast.LENGTH_LONG).show();
        }
    }
}
