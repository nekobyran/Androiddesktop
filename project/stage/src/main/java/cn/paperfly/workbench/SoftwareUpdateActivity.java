package cn.paperfly.workbench;

import android.app.Activity;
import android.content.Intent;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import cn.paperfly.workbench.update.UpdateClient;
import cn.paperfly.workbench.update.UpdateReminder;
import cn.paperfly.workbench.update.UpdateRelease;
import cn.paperfly.workbench.update.UpdateSource;
import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Foreground update flow, separate from activation, workspace storage and shell permissions. */
public final class SoftwareUpdateActivity extends Activity {
    private static final int INK=0xff24282f,MUTED=0xff6f747c;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private UpdateClient client;
    private final boolean publicBuild=UpdateClient.usesPublicSources();
    private UpdateSource choice=publicBuild?UpdateSource.AUTO:UpdateSource.NAS;
    private LinearLayout sourceBar;
    private String transferSource;
    private UpdateRelease release;
    private File downloaded;
    private LinearLayout box;
    private TextView title,detail,notes;
    private ProgressBar progress;
    private Button action;
    private boolean busy,closed,resumed,awaitingPermission;

    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);client=new UpdateClient(this);
        getWindow().setStatusBarColor(HomeScreen.PAPER);getWindow().setNavigationBarColor(HomeScreen.PAPER);
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setBackgroundColor(HomeScreen.PAPER);
        LinearLayout outer=WorkbenchUi.column(this);outer.setGravity(publicBuild?Gravity.TOP|Gravity.CENTER_HORIZONTAL:Gravity.CENTER);outer.setPadding(dp(20),dp(24),dp(20),dp(24));scroll.addView(outer);
        box=WorkbenchUi.column(this);box.setPadding(dp(28),dp(24),dp(28),dp(28));box.setBackground(WorkbenchUi.shape(this,0xffffffff,24));outer.addView(box,new LinearLayout.LayoutParams(-1,-2));
        Button back=button("返回主页",false);back.setOnClickListener(v->finish());box.addView(back,new LinearLayout.LayoutParams(-2,dp(48)));space(24);
        ImageView icon=new ImageView(this);icon.setImageResource(R.drawable.ic_workbench);box.addView(icon,new LinearLayout.LayoutParams(dp(72),dp(72)));space(20);
        box.addView(WorkbenchUi.text(this,"软件更新",28,INK));space(10);
        box.addView(WorkbenchUi.text(this,"纸飞工作台 · 当前版本 "+BuildConfig.VERSION_NAME,14,MUTED));space(20);
        if(publicBuild){
            CheckBox automatic=new CheckBox(this);
            automatic.setText("每天自动检查更新");
            automatic.setTextColor(INK);
            automatic.setEnabled(false);
            box.addView(automatic);space(12);
            if (!BuildConfig.REMINDER_ORIGIN.isEmpty()) {
                TextView privacy = WorkbenchUi.text(this,
                        "自动查新通过 Cloudflare 获取公开版本信息。我们只看请求总量，不发送设备标识。关闭后仍可手动检查。", 13, MUTED);
                privacy.setLineSpacing(dp(2), 1f);
                box.addView(privacy);space(12);
            }
            UpdateReminder.readEnabled(this,enabled->{
                if(closed)return;
                automatic.setChecked(enabled);
                automatic.setEnabled(true);
                automatic.setOnCheckedChangeListener((v,on)->UpdateReminder.enable(this,on));
            });
            addSources();
        }
        title=WorkbenchUi.text(this,"正在检查更新…",20,INK);box.addView(title);space(10);
        detail=WorkbenchUi.text(this,checkingSource(),14,MUTED);detail.setLineSpacing(dp(3),1);box.addView(detail);space(16);
        progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);progress.setMax(100);progress.setVisibility(View.INVISIBLE);box.addView(progress,new LinearLayout.LayoutParams(-1,dp(6)));space(20);
        action=button("检查更新",true);box.addView(action,new LinearLayout.LayoutParams(-1,dp(52)));space(16);
        String hint=publicBuild?"更新后按提示重新激活，应用组合和工作台设置会保留。"
                :"连接到 NAS 所在网络即可更新。更新后按提示重新激活，应用组合和工作台设置会保留。";
        box.addView(WorkbenchUi.text(this,hint,12,MUTED));
        if(publicBuild){
            space(10);
            TextView files=WorkbenchUi.text(this,
                    "手动安装请选发布页附件中以 .apk 结尾的文件。Source code 是源码压缩包。页面打不开或下载不完整时，可换另一个发布页重新下载。",12,MUTED);
            files.setLineSpacing(dp(2),1f);
            box.addView(files);
            space(16);
            LinearLayout links=new LinearLayout(this);
            box.addView(links,new LinearLayout.LayoutParams(-1,-2));
            for(UpdateSource source:new UpdateSource[]{UpdateSource.GITEE,UpdateSource.GITHUB}){
                Button link=button(source.label+" 发布页",false);
                link.setPadding(dp(4),dp(6),dp(4),dp(6));
                link.setOnClickListener(v->openPage(source));
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);
                if(links.getChildCount()>0)lp.leftMargin=dp(8);
                links.addView(link,lp);
            }
        }
        notes=WorkbenchUi.text(this,"",15,INK);
        notes.setLineSpacing(dp(4),1);notes.setPadding(0,dp(20),0,0);notes.setVisibility(View.GONE);
        box.addView(notes);
        setContentView(scroll);fit();check();
    }
    private void fit(){android.view.ViewGroup.LayoutParams lp=box.getLayoutParams();lp.width=Math.max(dp(240),Math.min(dp(660),WindowCompat.currentWindowBounds(this).width()-dp(40)));box.setLayoutParams(lp);}
    @Override public void onConfigurationChanged(Configuration config){super.onConfigurationChanged(config);fit();}
    private Button button(String text,boolean primary){Button b=WorkbenchUi.button(this,text,primary);b.setTextColor(primary?0xffffffff:INK);b.setBackground(WorkbenchUi.touch(this,primary?0xff4c607a:0xffe9edf3,14));return b;}
    private int dp(float value){return WorkbenchUi.dp(this,value);}
    private void space(int size){WorkbenchUi.space(box,size);}
    private void idle(String label,Runnable next){busy=false;updateSources();action.setEnabled(true);action.setText(label);action.setOnClickListener(v->next.run());progress.setVisibility(View.INVISIBLE);}
    private void working(String message){busy=true;updateSources();title.setText(message);action.setText(message);action.setEnabled(false);progress.setVisibility(View.VISIBLE);progress.setIndeterminate(true);}
    private void addSources(){
        box.addView(WorkbenchUi.text(this,"更新源",13,MUTED));space(8);
        sourceBar=new LinearLayout(this);
        sourceBar.setBackground(WorkbenchUi.shape(this,0xffedf1f6,16));
        sourceBar.setPadding(dp(3),dp(3),dp(3),dp(3));
        for(UpdateSource source:new UpdateSource[]{UpdateSource.AUTO,UpdateSource.GITEE,UpdateSource.GITHUB}){
            Button b=button(source.label,false);
            b.setPadding(dp(2),dp(6),dp(2),dp(6));
            b.setBackground(WorkbenchUi.touch(this,0,13));
            b.setTag(source);
            b.setOnClickListener(v->{
                if(!busy&&!closed&&choice!=source){choice=source;check();}
            });
            sourceBar.addView(b,new LinearLayout.LayoutParams(0,-2,1));
        }
        box.addView(sourceBar,new LinearLayout.LayoutParams(-1,-2));space(20);
    }
    private void updateSources(){
        if(sourceBar==null)return;
        for(int i=0;i<sourceBar.getChildCount();i++){
            Button b=(Button)sourceBar.getChildAt(i);
            boolean selected=b.getTag()==choice;
            b.setEnabled(!busy);
            if(b.isSelected()!=selected){
                b.setSelected(selected);
                b.setTextColor(selected?0xffffffff:INK);
                b.setBackground(WorkbenchUi.touch(this,selected?0xff4c607a:0,13));
            }
        }
    }
    private String checkingSource(){
        return choice==UpdateSource.AUTO?"正在检查码云和 GitHub…":getString(R.string.update_connecting,choice.label);
    }
    private void openPage(UpdateSource source){
        try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(source.page())));}
        catch(android.content.ActivityNotFoundException error){
            Toast.makeText(this,"请使用浏览器打开项目发布页",Toast.LENGTH_LONG).show();
        }
    }
    private void check(){
        if(busy||closed)return;
        release=null;downloaded=null;notes.setText("");notes.setVisibility(View.GONE);
        working("正在检查更新…");detail.setText(checkingSource());
        UpdateSource selected=choice;
        worker.execute(()->{
            try{
                UpdateSource.Result result=client.check(selected,source->main.post(()->{
                    if(!closed)detail.setText(getString(R.string.update_connecting,source.label));
                }));
                main.post(()->{
                    if(closed)return;
                    if(selected==UpdateSource.AUTO)UpdateReminder.checkedManually(this,result);
                    release=result.release;
                    if(release==null){
                        title.setText("已是最新版本");
                        String sources=result.checked==UpdateSource.AUTO?"码云和 GitHub":result.checked.label;
                        detail.setText(getString(R.string.update_checked,sources,BuildConfig.VERSION_NAME));
                        idle("重新检查",this::check);
                    }else{
                        title.setText(getString(R.string.update_available,release.version));
                        detail.setText(String.format(java.util.Locale.CHINA,"%s · 安装包 %.1f MB",
                                release.source.label,release.size/1048576d));
                        notes.setText(release.displayNotes());notes.setVisibility(release.notes.isEmpty()?View.GONE:View.VISIBLE);
                        idle("下载并安装",this::download);
                    }
                });
            }catch(Exception error){error("暂时无法检查更新",error,this::check);}
        });
    }
    private void download(){
        if(busy||release==null||closed)return;
        UpdateRelease selected=release;
        UpdateSource mode=choice;
        working("正在下载 "+selected.version);progress.setIndeterminate(false);progress.setProgress(0);
        worker.execute(()->{
            try{
                File file=client.download(mode,selected,source->main.post(()->{
                    if(closed)return;
                    transferSource=source.label;
                    progress.setProgress(0);
                    detail.setText(getString(source==selected.source?R.string.update_connecting:R.string.update_switching,source.label));
                }),bytes->main.post(()->{
                    if(closed)return;
                    int percent=(int)(bytes*100/selected.size);
                    progress.setProgress(percent);detail.setText(getString(R.string.update_progress,transferSource,percent));
                }));
                main.post(()->{if(closed)return;downloaded=file;title.setText("更新包已就绪");detail.setText("已完成完整性与应用签名核对");idle("安装更新",this::install);if(resumed)install();});
            }catch(Exception error){error("下载未完成",error,this::download);}
        });
    }
    private void install(){
        if(busy||downloaded==null||release==null||closed)return;
        if(!getPackageManager().canRequestPackageInstalls()){
            title.setText("允许安装工作台更新");detail.setText("请在下一页允许“"+getString(R.string.app_name)+"”安装应用，返回后继续安装。");
            idle("前往允许安装",()->{
                awaitingPermission=true;
                try{startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+getPackageName())),41);}
                catch(RuntimeException error){awaitingPermission=false;title.setText("无法打开安装设置");detail.setText("可在系统设置中允许"+getString(R.string.app_name)+"安装应用后重试。");idle("重试安装",this::install);}
            });return;
        }
        working("正在准备安装…");
        worker.execute(()->{
            try{client.verify(downloaded,release);main.post(()->{
                if(closed)return;idle("再次安装",this::install);
                if(!resumed){title.setText("更新包已就绪");return;}
                try{
                    Uri uri=Uri.parse("content://"+getPackageName()+".updates/verified.apk");
                    Intent intent=new Intent(Intent.ACTION_INSTALL_PACKAGE).setDataAndType(uri,"application/vnd.android.package-archive")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).putExtra(Intent.EXTRA_RETURN_RESULT,true);
                    startActivityForResult(intent,42);title.setText("请在系统页面完成安装");detail.setText("安装完成后重新打开"+getString(R.string.app_name)+"。");
                }catch(RuntimeException error){title.setText("无法打开系统安装程序");detail.setText("请稍后重试安装。");}
            });}catch(Exception error){downloaded=null;error("更新包不可安装",error,this::download);}
        });
    }
    private void error(String heading,Exception error,Runnable retry){
        main.post(()->{if(closed)return;title.setText(heading);
            boolean network=error instanceof java.net.ConnectException||error instanceof java.net.SocketTimeoutException
                    ||error instanceof java.net.UnknownHostException||error instanceof javax.net.ssl.SSLException;
            String message=error.getMessage();
            if(error instanceof org.json.JSONException)message="更新信息格式无效，请重新检查。";
            if(network)message=publicBuild?"无法连接更新源，请检查网络或切换更新源。":"无法连接 NAS，请确认设备与 NAS 在同一网络后重试。";
            detail.setText(message==null?"请稍后重试。":message);idle("重试",retry);
        });
    }
    @Override protected void onResume(){super.onResume();resumed=true;
        if(awaitingPermission){awaitingPermission=false;if(getPackageManager().canRequestPackageInstalls())install();}
    }
    @Override protected void onPause(){resumed=false;super.onPause();}
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==42&&result!=RESULT_OK){title.setText("安装尚未完成");detail.setText("更新包已保留，可以再次安装。");}
    }
    @Override protected void onDestroy(){closed=true;client.close();worker.shutdownNow();main.removeCallbacksAndMessages(null);super.onDestroy();}
}
