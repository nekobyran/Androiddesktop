package io.github.androiddesktop.widgets;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.util.Log;
import android.widget.RemoteViews;

import java.util.Arrays;

import io.github.androiddesktop.test.R;

/**
 * Test-only AppWidget provider that renders a real RemoteViews layout with a real PendingIntent.
 *
 * <p>It is packaged in the instrumentation APK, so it runs under the test UID and behaves like an
 * external provider from the desktop host's point of view. A click broadcasts back to this
 * receiver, which rewrites the visible text, giving the host test an observable platform-owned
 * update instead of a private static handshake.
 */
public class FixtureAppWidgetProvider extends AppWidgetProvider {
    private static final String TAG = "FixtureAppWidgetProvider";

    public static final String ACTION_CLICK =
            "io.github.androiddesktop.widgets.action.CLICK";
    public static final String ACTION_SET_TEXT =
            "io.github.androiddesktop.widgets.action.SET_TEXT";
    public static final String EXTRA_TEXT = "fixture.text";

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] appWidgetIds) {
        Log.i(
                TAG,
                "onUpdate action="
                        + AppWidgetManager.ACTION_APPWIDGET_UPDATE
                        + " widgetIds="
                        + Arrays.toString(appWidgetIds));
        for (int appWidgetId : appWidgetIds) {
            publishWidget(
                    context,
                    manager,
                    appWidgetId,
                    "fixture-idle",
                    AppWidgetManager.ACTION_APPWIDGET_UPDATE);
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (action == null) {
            return;
        }
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        int[] ids = intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS);
        if (ids == null) {
            ids =
                    manager.getAppWidgetIds(
                            new ComponentName(context, FixtureAppWidgetProvider.class));
        }
        Log.i(TAG, "onReceive action=" + action + " widgetIds=" + Arrays.toString(ids));
        super.onReceive(context, intent);
        if (ACTION_CLICK.equals(action)) {
            for (int id : ids) {
                publishWidget(context, manager, id, "clicked", action);
            }
        } else if (ACTION_SET_TEXT.equals(action)) {
            String text = intent.getStringExtra(EXTRA_TEXT);
            if (text == null) {
                text = "clicked";
            }
            for (int id : ids) {
                publishWidget(context, manager, id, text, action);
            }
        }
    }

    public static void publishWidget(
            Context context,
            AppWidgetManager manager,
            int appWidgetId,
            String text,
            String action) {
        RemoteViews remoteViews =
                new RemoteViews(context.getPackageName(), R.layout.fixture_appwidget);
        remoteViews.setTextViewText(R.id.fixture_appwidget_text, text);
        remoteViews.setOnClickPendingIntent(
                R.id.fixture_appwidget_button, clickIntent(context, appWidgetId, text));
        manager.updateAppWidget(appWidgetId, remoteViews);
        Log.i(TAG, "update action=" + action + " widgetId=" + appWidgetId + " text=" + text);
    }

    private static PendingIntent clickIntent(Context context, int appWidgetId, String text) {
        Intent intent = new Intent(context, FixtureAppWidgetProvider.class);
        intent.setAction(ACTION_CLICK);
        intent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, new int[] {appWidgetId});
        intent.putExtra(EXTRA_TEXT, text);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(context, appWidgetId, intent, flags);
    }
}
