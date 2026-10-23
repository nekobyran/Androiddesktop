package io.github.androiddesktop.widgets;

import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Test-only configure activity for the fixture provider.
 *
 * <p>The platform launches it with the pending appWidgetId and expects RESULT_OK plus the same id
 * to keep the binding, or RESULT_CANCELED to abandon it. Buttons expose both outcomes so the host
 * test can drive a real first-time cancel (binding must not persist) and a reconfigure cancel
 * (binding kept).
 */
public class FixtureAppWidgetConfigureActivity extends Activity {
    private int appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setResult(RESULT_CANCELED);

        Intent intent = getIntent();
        Bundle extras = intent == null ? null : intent.getExtras();
        appWidgetId =
                extras == null
                        ? AppWidgetManager.INVALID_APPWIDGET_ID
                        : extras.getInt(
                                AppWidgetManager.EXTRA_APPWIDGET_ID,
                                AppWidgetManager.INVALID_APPWIDGET_ID);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(48, 48, 48, 48);

        TextView title = new TextView(this);
        title.setText("Fixture configure id=" + appWidgetId);
        title.setContentDescription("fixture-configure-title");
        root.addView(title);

        Button complete = new Button(this);
        complete.setText("complete");
        complete.setContentDescription("fixture-configure-complete");
        complete.setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View view) {
                        FixtureAppWidgetProvider.publishWidget(
                                FixtureAppWidgetConfigureActivity.this,
                                AppWidgetManager.getInstance(
                                        FixtureAppWidgetConfigureActivity.this),
                                appWidgetId,
                                "fixture-idle",
                                "configure-complete");
                        Log.i(
                                "FixtureAppWidgetConfigure",
                                "complete widgetId=" + appWidgetId);
                        setResult(
                                RESULT_OK,
                                new Intent()
                                        .putExtra(
                                                AppWidgetManager.EXTRA_APPWIDGET_ID,
                                                appWidgetId));
                        finish();
                    }
                });
        root.addView(complete);

        Button cancel = new Button(this);
        cancel.setText("cancel");
        cancel.setContentDescription("fixture-configure-cancel");
        cancel.setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View view) {
                        setResult(RESULT_CANCELED);
                        finish();
                    }
                });
        root.addView(cancel);

        setContentView(root);
    }
}
