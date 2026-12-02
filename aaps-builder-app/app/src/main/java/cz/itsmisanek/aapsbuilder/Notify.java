package cz.itsmisanek.aapsbuilder;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.Icon;
import android.os.Build;

import java.util.TimeZone;

/** Shows the app's notifications. */
final class Notify {
    private static final String CHANNEL_ID = "aaps_release";
    private static final String CHANNEL_READY = "aaps_ready";
    static final int ID_RELEASE = 1;
    static final int ID_READY = 2;
    static final int ID_TOKEN = 50;

    static final String ACTION_INSTALL = "cz.itsmisanek.aapsbuilder.INSTALL";
    static final String ACTION_REMIND = "cz.itsmisanek.aapsbuilder.REMIND";
    static final String EXTRA_VARIANT = "variant";

    private Notify() {
    }

    static boolean allowed(Context context) {
        if (Build.VERSION.SDK_INT >= 33
                && context.checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        return nm != null && nm.areNotificationsEnabled();
    }

    static void show(Context context, int id, String title, String text, Intent tapIntent) {
        if (!allowed(context)) return;
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(
                CHANNEL_ID, "Nová verze AAPS", NotificationManager.IMPORTANCE_DEFAULT));
        Notification n = new Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(openApp(context, id, tapIntent))
                .setAutoCancel(true)
                .build();
        nm.notify(id, n);
    }

    private static PendingIntent openApp(Context context, int id, Intent tapIntent) {
        if (tapIntent == null) {
            tapIntent = new Intent(context, MainActivity.class)
                    .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        }
        return PendingIntent.getActivity(context, id, tapIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Notification id for the ready update of one app, so AAPS and AAPSClient never mix. */
    static int readyId(AppKind k) {
        return ID_READY + 1 + k.ordinal();
    }

    /**
     * "AAPSClient · aktualizace připravena" with the actions "Nainstalovat" and
     * "Připomenout večer". Deleting it does not touch the downloaded APK: the app shows
     * the same "Nainstalovat" button when it is opened.
     */
    static void ready(Context context, AppKind k, Pending p) {
        if (!allowed(context)) return;
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(
                CHANNEL_READY, "Připravené aktualizace", NotificationManager.IMPORTANCE_DEFAULT));
        int id = readyId(k);
        Intent install = new Intent(context, MainActivity.class)
                .setAction(ACTION_INSTALL)
                .putExtra(EXTRA_VARIANT, k.variant)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent installPi = PendingIntent.getActivity(context, 100 + id, install,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent remind = new Intent(context, ReminderReceiver.class)
                .setAction(ACTION_REMIND)
                .putExtra(EXTRA_VARIANT, k.variant);
        PendingIntent remindPi = PendingIntent.getBroadcast(context, 200 + id, remind,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String version = StatusModel.shown(p.apkName);
        String text = "Verze " + version + " je stažená v telefonu. Ťukni na Nainstalovat.";
        Notification n = new Notification.Builder(context, CHANNEL_READY)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(k.label + " · aktualizace připravena")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(openApp(context, id, null))
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(context, R.drawable.ic_notify), "Nainstalovat", installPi).build())
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(context, R.drawable.ic_notify),
                        Evening.buttonText(System.currentTimeMillis(), TimeZone.getDefault()), remindPi).build())
                .setAutoCancel(true)
                .build();
        nm.notify(id, n);
    }

    static void cancelReady(Context context, AppKind k) {
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm != null) nm.cancel(readyId(k));
    }
}
