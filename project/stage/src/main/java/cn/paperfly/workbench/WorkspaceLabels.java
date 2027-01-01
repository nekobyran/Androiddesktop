package cn.paperfly.workbench;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import cn.paperfly.workbench.model.*;
import java.util.*;

final class WorkspaceLabels {
    static List<String> apps(Context context,WorkspaceDefinition definition){
        PackageManager packages=context.getPackageManager();
        List<String> result=new ArrayList<>();for(WorkspaceCard card:definition.cards)for(AppTarget app:card.apps){
            ActivityInfo entry=AppLaunchEntries.find(packages,ComponentName.unflattenFromString(app.component));
            result.add(entry==null?app.packageName+"（暂不可用）":AppLaunchEntries.label(packages,entry));
        }return result;
    }
    static String summary(Context context,WorkspaceDefinition definition){return android.text.TextUtils.join(" · ",apps(context,definition));}
}
