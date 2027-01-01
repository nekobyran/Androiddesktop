package cn.paperfly.workbench;

import android.app.Activity;
import android.content.DialogInterface;
import android.view.View;

/** The app chooses the presentation mode. Stage owns only the standalone window surface. */
public interface WindowPrompt {
    interface Host {
        WindowPrompt prompt(Activity activity);
        boolean desktopMode();
    }

    static WindowPrompt create(Activity activity) {
        return ((Host) activity.getApplication()).prompt(activity);
    }

    WindowPrompt setTitle(CharSequence title);
    WindowPrompt setTitle(int title);
    WindowPrompt setMessage(CharSequence message);
    WindowPrompt setMessage(int message);
    WindowPrompt setView(View view);
    WindowPrompt setItems(CharSequence[] labels, DialogInterface.OnClickListener click);
    WindowPrompt setPositiveButton(CharSequence label, DialogInterface.OnClickListener click);
    WindowPrompt setPositiveButton(int label, DialogInterface.OnClickListener click);
    WindowPrompt setNegativeButton(int label, DialogInterface.OnClickListener click);
    WindowPrompt setNeutralButton(CharSequence label, DialogInterface.OnClickListener click);
    WindowPrompt show();

    static WorkbenchDialog window(Activity activity, String title) {
        return new WorkbenchDialog(activity, title, null, 440);
    }
}
