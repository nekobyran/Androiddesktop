package cn.paperfly.workbench;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;
import cn.paperfly.workbench.data.WorkspacePersistence;

/** Forward shortcuts, gestures and validated URI tokens without an activation page. */
public final class MainActivity extends Activity {
    public static final String EXTRA_SHOW_HOME = "show_workbench_home";
    static final String EXTRA_DESKTOP_GESTURE = "workbench_desktop_gesture";
    static final String EXTRA_GESTURE_TICKET = "workbench_gesture_ticket";
    static final String EXTRA_URI_TOKEN = "workbench_uri_token";

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        route(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        route(intent);
    }

    private boolean current(Intent intent) {
        return getIntent() == intent && !isFinishing() && !isDestroyed();
    }

    private void route(Intent intent) {
        if (intent.getBooleanExtra(EXTRA_SHOW_HOME, false)) {
            desktop();
            return;
        }
        ((StageBridge.Host) getApplication()).connectStage(ready -> {
            if (!current(intent)) return;
            if (!ready) {
                Toast.makeText(this, "请在薮猫桌面连接窗口服务", Toast.LENGTH_SHORT).show();
                desktop();
                return;
            }
            String id = intent.getStringExtra(WorkspaceShortcuts.EXTRA_ID);
            String ticket = intent.getBooleanExtra(EXTRA_DESKTOP_GESTURE, false)
                    ? intent.getStringExtra(EXTRA_GESTURE_TICKET) : null;
            if (id != null) {
                StageActivity.closeForLaunch();
                WorkspacePersistence.get(this).activate(id, ignored -> enter(intent, null), error -> {
                    if (!current(intent)) return;
                    Toast.makeText(this, error, Toast.LENGTH_SHORT).show();
                    finish();
                });
            } else if (ticket != null) {
                DesktopGestureSettings.takeEntry(ticket, component -> enter(intent, component));
            } else {
                enter(intent, null);
            }
        });
    }

    private void enter(Intent source, String component) {
        if (!current(source)) return;
        Intent stage = StageBridge.stageIntent(this);
        if (component != null) stage.putExtra(StageActivity.EXTRA_GESTURE_APP, component);
        String token = source.getStringExtra(EXTRA_URI_TOKEN);
        if (token != null && WorkbenchUriDispatch.shared().peek(token, android.os.SystemClock.uptimeMillis()) != null) {
            if (StageActivity.hasRetained()) StageActivity.queueUriToken(token);
            else stage.putExtra(EXTRA_URI_TOKEN, token);
        }
        startActivity(stage);
        finish();
    }

    private void desktop() {
        Intent home = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (home != null) startActivity(home.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
        finish();
    }
}
