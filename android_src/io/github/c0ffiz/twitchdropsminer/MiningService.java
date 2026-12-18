package io.github.c0ffiz.twitchdropsminer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * Foreground service that keeps the app process alive while mining.
 *
 * It runs in the app's main process (no android:process in the manifest), the
 * same process as the Python mining engine (core/twitch_client.py), so the
 * foreground-service priority protects the engine itself from being frozen or
 * killed in the background. It holds no logic: core/foreground_service.py starts
 * and stops it and keeps updating the same notification (NOTIFICATION_ID) with
 * the mining status.
 *
 * Declared in the manifest through buildozer.spec (p4a.extra_args --native-service)
 * with android:foregroundServiceType="dataSync".
 */
public class MiningService extends Service {
    // Keep in sync with core/foreground_service.py
    public static final String CHANNEL_ID = "tdm_fg_service";
    public static final String CHANNEL_NAME = "TwitchDropsMiner";
    public static final int NOTIFICATION_ID = 7001;
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_TEXT = "text";

    /** Start (or update) the service from the app; safe on every supported API level. */
    public static void start(Context context, String title, String text) {
        Intent intent = new Intent(context, MiningService.class);
        intent.putExtra(EXTRA_TITLE, title);
        intent.putExtra(EXTRA_TEXT, text);
        if (Build.VERSION.SDK_INT >= 26) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    public static void stop(Context context) {
        context.stopService(new Intent(context, MiningService.class));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String title = CHANNEL_NAME;
        String text = "Mining drops\u2026";
        if (intent != null) {
            if (intent.getStringExtra(EXTRA_TITLE) != null) {
                title = intent.getStringExtra(EXTRA_TITLE);
            }
            if (intent.getStringExtra(EXTRA_TEXT) != null) {
                text = intent.getStringExtra(EXTRA_TEXT);
            }
        }
        Notification notification = buildNotification(title, text);
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
        // The engine lives in the app process: if Android kills the process, restarting
        // this service alone would only show a notification with nothing behind it.
        return START_NOT_STICKY;
    }

    /** Android 15+ (targetSdk 35+): dataSync services get a daily time limit. */
    public void onTimeout(int startId, int fgsType) {
        stopSelf();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private Notification buildNotification(String title, String text) {
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager manager =
                    (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager != null && manager.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel channel = new NotificationChannel(
                        CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_LOW);
                channel.setDescription("Mining status and drop progress");
                channel.setShowBadge(false);
                manager.createNotificationChannel(channel);
            }
            builder = new Notification.Builder(this, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(this);
        }
        Intent open = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (open != null) {
            open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) {
                piFlags |= PendingIntent.FLAG_IMMUTABLE;
            }
            builder.setContentIntent(PendingIntent.getActivity(this, 0, open, piFlags));
        }
        builder.setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true);
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return builder.build();
    }
}
