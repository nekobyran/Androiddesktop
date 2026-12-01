package io.github.androiddesktop;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.graphics.Color;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Test APK receiver: reports the actual display and granted file contents to the test process. */
public final class DropReceiveFixtureActivity extends Activity {
    public static final String ACTION_RESULT = "io.github.androiddesktop.test.FILE_DROP_RESULT";

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        int displayId = getWindowManager().getDefaultDisplay().getDisplayId();
        TextView content = new TextView(this);
        content.setBackgroundColor(colorForDisplay(displayId));
        content.setText("Fixture display " + displayId);
        content.setTextColor(Color.WHITE);
        setContentView(content);
        receive(getIntent());
    }

    public static int colorForDisplay(int id) {
        return Color.rgb(30 + (id * 37) % 190, 30 + (id * 67) % 190, 30 + (id * 97) % 190);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        receive(intent);
    }

    private void receive(Intent intent) {
        if (!Intent.ACTION_SEND.equals(intent.getAction()) && !Intent.ACTION_VIEW.equals(intent.getAction())) return;
        Intent result = new Intent(ACTION_RESULT).setPackage(getPackageName().replaceFirst("\\.test$", ""));
        result.putExtra("displayId", getWindowManager().getDefaultDisplay().getDisplayId());
        result.putExtra("action", intent.getAction());
        try {
            Uri uri = Intent.ACTION_VIEW.equals(intent.getAction()) ? intent.getData() : intent.getParcelableExtra(Intent.EXTRA_STREAM);
            try (InputStream input = getContentResolver().openInputStream(uri);
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[4096];
                int read;
                while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
                result.putExtra("content", output.toString(StandardCharsets.UTF_8.name()));
                result.putExtra("scheme", uri.getScheme());
            }
        } catch (Exception error) {
            result.putExtra("error", error.toString());
        }
        sendBroadcast(result);
    }
}
