package cn.paperfly.workbench.activation;

import android.app.Activity;
import cn.paperfly.workbench.WindowPrompt;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.os.IBinder;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import cn.paperfly.workbench.ActivationHost;
import cn.paperfly.workbench.MainActivity;
import cn.paperfly.workbench.PlatformCapabilities;
import cn.paperfly.workbench.R;
import cn.paperfly.workbench.activation.ActivationPresentation.Method;
import java.util.EnumMap;

/** A task-oriented connection wizard; all pairing and service behavior stays in the activation model. */
public final class WirelessActivationActivity extends Activity implements WirelessActivation.Listener {
    private WirelessActivation activation;
    private RootActivation rootActivation;
    private ShizukuActivation shizukuActivation;
    private final RootActivation.Listener rootChanged=state->changed(activation.snapshot());
    private final Runnable shizukuChanged=()->changed(activation.snapshot());
    private TextView statusHeadline,status,advancedToggle;
    public static final String EXTRA_USB_GUIDE="usb_guide";
    private static final String SELECTED_METHOD="selected_method";
    private static final String SHIZUKU_DOWNLOAD="https://shizuku.rikka.app/zh-hans/download/";
    private final EnumMap<Method,LinearLayout> panels=new EnumMap<>(Method.class);
    private Method selected;
    private ActivationMethodPicker picker;
    private LinearLayout stateCard,manual;
    private Button enter,disconnect;
    private EditText pairingPort,code,connectPort;
    private Button prepare,pair,connect,automaticConnect,cancel,rootConnect;
    private LinearLayout advanced;
    private boolean launchSettingsAfterPermission,resumed,returnAfterActivation,navigatingHome,advancedVisible,rootRequested;
    private Button recheckShizuku;
    private ShizukuActivation.State shownShizuku;
    private WirelessActivation.Snapshot latestWireless;
    private boolean pageStarted,discovering;
    private TextView shizukuStatus;
    private Button shizukuAction;
    private boolean shizukuRequested;
    static final String RETURN_AFTER_ACTIVATION="return_after_activation";
    private static final String SHOW_ADVANCED="show_advanced";
    private static final String ROOT_REQUESTED="root_requested";
    private static final String SHIZUKU_REQUESTED="shizuku_requested";
    private static final int PAPER=0xfff4f5f7,INK=0xff14161a,MUTED=0xff606670,STEEL=0xff22252b,ICE=0xffeaecf0;
    private LinearLayout connectCard,guide;
    private TextView connectDetail;
    private Boolean appliedFirstPairing;
    private final boolean primaryUser=WirelessActivation.primaryUser();
    private final boolean wirelessPairingSupported=AdbPrerequisites.wirelessSupported(
            PlatformCapabilities.supportsWirelessPairing(android.os.Build.VERSION.SDK_INT),primaryUser);
    private static final int FIELD=0xffeef1f5,GUIDE_NORMAL=0xffeceef2,GUIDE_FIRST=0xffe4e9f2;

    @Override public void onCreate(Bundle state){
        super.onCreate(state);returnAfterActivation=(state!=null&&state.getBoolean(RETURN_AFTER_ACTIVATION))||getIntent().getBooleanExtra(RETURN_AFTER_ACTIVATION,false);
        rootRequested=state!=null&&state.getBoolean(ROOT_REQUESTED);rootActivation=RootActivation.get(this);
        shizukuRequested=state!=null&&state.getBoolean(SHIZUKU_REQUESTED);
        shizukuActivation=ShizukuActivation.get(this);
        advancedVisible=state!=null&&state.getBoolean(SHOW_ADVANCED);activation=WirelessActivation.get(this);getWindow().setStatusBarColor(PAPER);getWindow().setNavigationBarColor(PAPER);
        // USB and wireless share a shell service. Do not guess which transport launched it.
        Method connected=ActivationHost.shizukuReady()?Method.SHIZUKU:ActivationHost.rootReady()?Method.ROOT:null;
        selected=ActivationPresentation.initialMethod(state==null?null:state.getString(SELECTED_METHOD),
                getIntent().getBooleanExtra(EXTRA_USB_GUIDE,false),wirelessPairingSupported,connected);
        ScrollView scroll=new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(PAPER);
        LinearLayout outer=column();
        outer.setGravity(Gravity.CENTER_HORIZONTAL);
        scroll.addView(outer);
        int widthDp=getResources().getConfiguration().screenWidthDp;
        boolean wide=widthDp>=680;
        LinearLayout box=column();
        box.setPadding(dp(20),dp(10),dp(20),dp(28));
        int maxWidth=wide?980:560;
        outer.addView(box,new LinearLayout.LayoutParams(widthDp>maxWidth?dp(maxWidth):-1,-2));
        setContentView(scroll);

        LinearLayout navigation=row();
        Button back=button("‹  首页",false,Color.WHITE);
        back.setOnClickListener(v->home());
        navigation.addView(back,new LinearLayout.LayoutParams(-2,dp(48)));
        TextView local=text("安全连接 · 仅限本机",13,MUTED,false);
        local.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        navigation.addView(local,new LinearLayout.LayoutParams(0,dp(48),1));
        box.addView(navigation);

        LinearLayout content=new LinearLayout(this);
        content.setOrientation(wide?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        content.setGravity(Gravity.TOP);
        add(box,content,16);
        LinearLayout intro=column();
        LinearLayout actions=column();
        if(wide){
            content.addView(intro,new LinearLayout.LayoutParams(0,-2,.94f));
            LinearLayout.LayoutParams ap=new LinearLayout.LayoutParams(0,-2,1.06f);
            ap.leftMargin=dp(24);
            content.addView(actions,ap);
        }else{
            content.addView(intro,new LinearLayout.LayoutParams(-1,-2));
            add(content,actions,16);
        }
        intro.addView(text("选择激活方式",27,INK,true));
        picker=new ActivationMethodPicker(this);
        picker.setOnSelectListener(this::selectMethod);
        add(intro,picker,16);

        stateCard=card(ICE);
        stateCard.setPadding(dp(18),dp(16),dp(18),dp(16));
        LinearLayout stateRow=row();
        statusHeadline=text("",17,INK,true);
        stateRow.addView(statusHeadline,new LinearLayout.LayoutParams(0,-2,1));
        cancel=button("取消",false);
        cancel.setOnClickListener(v->{
            if(rootActivation.snapshot().busy)rootActivation.cancel();else service(WirelessActivationService.CANCEL,null,0);
        });
        stateRow.addView(cancel,new LinearLayout.LayoutParams(-2,-2));
        stateCard.addView(stateRow);
        status=text("",14,MUTED,false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(stateCard,status,6);
        enter=button("进入工作台",true);
        enter.setOnClickListener(v->{if(ActivationHost.ready())enterWorkbench();});
        add(stateCard,enter,12);
        disconnect=button(getString(R.string.activation_disconnect),false,Color.WHITE);
        disconnect.setOnClickListener(v->confirmDisconnect());
        add(stateCard,disconnect,8);
        add(actions,stateCard,0);
        ((LinearLayout.LayoutParams)stateCard.getLayoutParams()).bottomMargin=dp(14);

        panels.put(Method.WIRELESS,wirelessPanel());
        panels.put(Method.USB,usbPanel());
        panels.put(Method.SHIZUKU,makeShizukuCard());
        panels.put(Method.ROOT,rootCard());
        for(LinearLayout panel:panels.values())add(actions,panel,0);
        add(actions,text("配对信息仅保存在本机，不会上传。",13,MUTED,false),16);
        advancedToggle=text("高级选项  ›",14,STEEL,true);
        advancedToggle.setGravity(Gravity.CENTER_VERTICAL);
        advancedToggle.setMinHeight(dp(48));
        advancedToggle.setFocusable(true);
        advancedToggle.setBackground(touch(0,12));
        advancedToggle.setOnClickListener(v->showAdvanced(!advancedVisible));
        actions.addView(advancedToggle);
        advanced=column();advanced.setPadding(dp(16),dp(4),dp(16),dp(16));advanced.setBackground(round(Color.WHITE));
        if(wirelessPairingSupported){
            manual=column();
            advanced.addView(manual);
            add(manual,text("配对端口在配对码弹窗内，连接端口在无线调试主页。不能分屏时请保持弹窗打开，从通知栏输入「配对端口 空格 配对码」。",13,MUTED,false),8);
            pairingPort=field(manual,"配对端口（通常自动发现）",false);
            code=field(manual,"6 位配对码",true);code.setSaveEnabled(false);
            code.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
            pair=button("配对并连接",true);pair.setOnClickListener(v->{
                try{int port=PairingInput.port(pairingPort.getText().toString());String input=code.getText().toString();PairingInput.parse(input,port);code.setText("");service(WirelessActivationService.PAIR,input,port);}
                catch(IllegalArgumentException error){Toast.makeText(this,error.getMessage(),Toast.LENGTH_LONG).show();}
            });add(manual,pair,10);
            connectPort=field(manual,"连接端口（通常自动发现）",false);
            connect=button("使用连接端口连接",false);connect.setOnClickListener(v->{try{service(WirelessActivationService.CONNECT,null,PairingInput.port(connectPort.getText().toString()));}
                catch(IllegalArgumentException error){Toast.makeText(this,error.getMessage(),Toast.LENGTH_LONG).show();}});add(manual,connect,10);
        }
        Button copyDiagnostics=button("复制激活诊断信息",false);copyDiagnostics.setOnClickListener(v->copyDiagnostics());add(advanced,copyDiagnostics,8);
        Button licenses=button("开源组件许可",false);licenses.setOnClickListener(v->showLicenses());add(advanced,licenses,8);
        actions.addView(advanced);
        showAdvanced(advancedVisible);
        showMethod();
    }

    private void selectMethod(Method method){
        if(selected==method)return;
        selected=method;
        showMethod();
        if(latestWireless!=null){
            if(!latestWireless.ready)renderStatus(latestWireless,rootActivation.snapshot(),shownShizuku);
            updateDiscovery(latestWireless);
            if(discovering)activation.recheckWirelessOff();
        }
    }

    private void showMethod(){
        picker.select(selected);
        panels.forEach((method,panel)->panel.setVisibility(selected==method?View.VISIBLE:View.GONE));
        if(manual!=null)manual.setVisibility(selected==Method.WIRELESS?View.VISIBLE:View.GONE);
    }

    private LinearLayout methodCard(String title){
        LinearLayout panel=card(Color.WHITE);
        panel.setPadding(dp(20),dp(18),dp(20),dp(18));
        panel.addView(text(title,20,INK,true));
        return panel;
    }

    private void addSecurityHint(LinearLayout panel){
        if(AdbPrerequisites.needsXiaomiSecurityGuide(android.os.Build.MANUFACTURER))
            add(panel,text("小米 / Redmi 使用无线、USB 或非 Root 的 Shizuku 时，请同时开启「USB 调试」和「USB 调试（安全设置）」，否则无法触摸或返回。",14,INK,false),12);
    }

    private LinearLayout wirelessPanel(){
        LinearLayout panel=methodCard("无线调试");
        if(!primaryUser){
            add(panel,text(AdbPrerequisites.PRIMARY_USER_HINT,15,MUTED,false),10);
            return panel;
        }
        if(!wirelessPairingSupported){
            add(panel,text("无线配对需要 Android 11 或更高版本。当前系统可通过电脑 USB 或以 ADB 启动的 Shizuku 激活。",15,MUTED,false),10);
            return panel;
        }
        connectDetail=text("",14,MUTED,false);
        add(panel,connectDetail,8);
        connectCard=column();
        add(panel,connectCard,0);
        automaticConnect=button("连接并继续",true);
        automaticConnect.setOnClickListener(v->service(WirelessActivationService.CONNECT,null,0));
        prepare=button("重新配对",false);
        prepare.setOnClickListener(v->requestPreparation());
        guide=card(GUIDE_NORMAL);
        guide.setPadding(dp(16),dp(14),dp(16),dp(14));
        guide.addView(text("首次配对步骤",16,INK,true));
        add(guide,text("1. 先启用开发者选项，再开启「无线调试」\n2. 点「使用配对码配对设备」，保持弹窗打开\n3. 下拉通知栏，在激活通知中输入 6 位配对码",14,INK,false),8);
        add(guide,text("找不到开发者选项时，可在系统「关于手机」或「关于平板」中连续点按版本号，按系统提示开启。重启、更新或服务停止后需重新连接。",13,MUTED,false),8);
        add(guide,text("不用分屏或切回本页。若未发现端口，在通知里先填弹窗内的端口，再空一格填配对码。看不到通知时请允许「无线激活」通知，或分屏使用「高级选项」。",13,MUTED,false),8);
        add(guide,text("若 IP 地址和端口显示「不可用（未获允许）」，请先连上可信的 Wi-Fi，再到系统无线调试页面确认允许当前网络。配对选项可用后再继续。",13,MUTED,false),8);
        if(AdbPrerequisites.needsChargingGuide(android.os.Build.MANUFACTURER))
            add(guide,text("荣耀 / 华为还需开启「仅充电模式下允许 ADB 调试」，避免拔线后调试服务停止。",14,INK,false),12);
        addSecurityHint(guide);
        Button wirelessSettings=button("打开无线调试设置",false,Color.WHITE);
        wirelessSettings.setOnClickListener(v->openSettings());
        add(guide,wirelessSettings,12);
        add(panel,guide,16);
        return panel;
    }

    private LinearLayout usbPanel(){
        LinearLayout panel=methodCard("USB 激活");
        if(!primaryUser){
            add(panel,text(AdbPrerequisites.PRIMARY_USER_HINT,15,MUTED,false),10);
            return panel;
        }
        add(panel,text("1. 先启用开发者选项，开启「USB 调试」，再用数据线连接电脑并允许调试。\n2. 在电脑上运行配套 USB 激活脚本，或将下方命令复制到装有 ADB 的电脑上执行。\n3. 工作台连接成功后，即可拔线使用。",15,MUTED,false),12);
        addSecurityHint(panel);
        Button settings=button("打开开发者选项",true);
        settings.setOnClickListener(v->openDeveloperSettings());
        add(panel,settings,16);
        Button copy=button("复制通用 ADB 命令",false);
        copy.setOnClickListener(v->copyUsbCommand(ActivationHost.usbCommand()));
        add(panel,copy,10);
        Button windows=button("复制 Windows PowerShell 命令",false);
        windows.setOnClickListener(v->copyUsbCommand(ActivationHost.windowsUsbCommand()));
        add(panel,windows,10);
        add(panel,text("Windows 提示找不到 adb 时，在解压后的 platform-tools 文件夹内打开 PowerShell，粘贴 Windows 命令。请只连接要激活的设备。",13,MUTED,false),8);
        add(panel,text("设备重启、更新应用或服务停止后，需要重新激活。",13,MUTED,false),12);
        return panel;
    }
    private void copyUsbCommand(String command){
        getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("USB 激活",command));
        Toast.makeText(this,"已复制 USB 激活命令",Toast.LENGTH_SHORT).show();
    }

    private LinearLayout makeShizukuCard() {
        LinearLayout shizukuCard=methodCard(getString(ShizukuActivation.usingSui()?R.string.activation_sui_title:R.string.activation_shizuku_title));
        shizukuStatus=text("",14,MUTED,false);
        shizukuStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(shizukuCard,shizukuStatus,8);
        shizukuAction=button("",true);
        shizukuAction.setOnClickListener(view->{
            ShizukuActivation.State current=shizukuActivation.state();
            if(current!=shownShizuku)changed(activation.snapshot());
            else onShizukuAction(current);
        });
        add(shizukuCard,shizukuAction,10);
        recheckShizuku=button("重新检测",false);
        recheckShizuku.setOnClickListener(v->{
            changed(activation.snapshot());
            if(shownShizuku==ShizukuActivation.State.NOT_RUNNING)
                Toast.makeText(this,"已检测到管理器，请启动服务",Toast.LENGTH_SHORT).show();
            else if(shownShizuku==ShizukuActivation.State.NOT_DETECTED)
                Toast.makeText(this,"暂未检测到服务，请先在管理器中启动服务",Toast.LENGTH_SHORT).show();
        });
        add(shizukuCard,recheckShizuku,8);
        addSecurityHint(shizukuCard);
        return shizukuCard;
    }

    private void confirmDisconnect(){
        IBinder current=ActivationHost.connectedHelper();
        if(current==null)return;
        WindowPrompt.create(this)
                .setTitle(R.string.activation_disconnect_title)
                .setMessage(R.string.activation_disconnect_detail)
                .setNegativeButton(android.R.string.cancel,null)
                .setPositiveButton(R.string.activation_disconnect,(dialog,which)->{
                    if(ActivationHost.connectedHelper()!=current)return;
                    shizukuRequested=false;
                    rootRequested=false;
                    returnAfterActivation=false;
                    getIntent().removeExtra(RETURN_AFTER_ACTIVATION);
                    shizukuActivation.disconnect();
                }).show();
    }

    private void onShizukuAction(ShizukuActivation.State state) {
        switch(state) {
            case NOT_DETECTED -> {
                try { startActivity(new Intent(Intent.ACTION_VIEW,android.net.Uri.parse(SHIZUKU_DOWNLOAD))); }
                catch(ActivityNotFoundException | SecurityException unavailable){
                    Toast.makeText(this,"请在浏览器中打开 "+SHIZUKU_DOWNLOAD,Toast.LENGTH_LONG).show();
                }
            }
            case NOT_RUNNING -> openShizuku(false);
            case PERMISSION_DENIED, UNSUPPORTED -> openShizuku(true);
            case NEEDS_PERMISSION, READY, FAILED -> {
                shizukuRequested=true;
                rootRequested=false;
                returnAfterActivation=false;
                getIntent().removeExtra(RETURN_AFTER_ACTIVATION);
                shizukuActivation.activate();
                changed(activation.snapshot());
            }
            default -> { }
        }
    }
    private void openShizuku(boolean liveBinder) {
        PackageManager pm=getPackageManager();
        java.util.List<String> packages=ShizukuActivation.installedManagers(this);
        java.util.List<Intent> intents=new java.util.ArrayList<>();
        java.util.List<CharSequence> labels=new java.util.ArrayList<>();
        for(String pkg:packages) {
            Intent launch=pm.getLaunchIntentForPackage(pkg);
            if(launch==null)continue;
            intents.add(launch);
            try { labels.add(pm.getApplicationLabel(pm.getApplicationInfo(pkg,0))); }
            catch(PackageManager.NameNotFoundException absent) { labels.add(pkg); }
        }
        if(ShizukuAccess.shouldChooseManager(intents.size(),liveBinder)) {
            showShizukuManagerChooser(intents,labels,liveBinder);
            return;
        }
        for(int i=0;i<intents.size();i++) {
            try { startActivity(intents.get(i));return; }
            catch(ActivityNotFoundException | SecurityException unavailable) { }
        }
        Toast.makeText(this,R.string.activation_shizuku_open_unavailable,Toast.LENGTH_LONG).show();
    }
    private void showShizukuManagerChooser(java.util.List<Intent> intents,java.util.List<CharSequence> labels,boolean liveBinder) {
        java.util.List<CharSequence> items=new java.util.ArrayList<>(labels);
        if(liveBinder)items.add(getString(R.string.activation_shizuku_other_manager));
        WindowPrompt.create(this)
                .setTitle(R.string.activation_shizuku_choose_manager)
                .setItems(items.toArray(new CharSequence[0]),(dialog,which)->{
                    if(which>=intents.size()) {
                        Toast.makeText(this,R.string.activation_shizuku_open_other_hint,Toast.LENGTH_LONG).show();
                        return;
                    }
                    try { startActivity(intents.get(which)); }
                    catch(ActivityNotFoundException | SecurityException unavailable) {
                        intents.remove(which);
                        labels.remove(which);
                        if(!intents.isEmpty())showShizukuManagerChooser(intents,labels,liveBinder);
                        else Toast.makeText(this,R.string.activation_shizuku_open_unavailable,Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton(android.R.string.cancel,null)
                .show();
    }
    private void renderShizuku(ShizukuActivation.State state,boolean ready,boolean busy) {
        shownShizuku=state;
        boolean sui=ShizukuActivation.usingSui();
        boolean primary=ShizukuActivation.primaryUser();
        picker.shizukuHint(switch(state){
            case CONNECTED -> "已连接";
            case CONNECTING -> "正在处理连接";
            case READY, NEEDS_PERMISSION, PERMISSION_DENIED, FAILED -> sui?"Sui 服务已启动":"服务已启动";
            case NOT_RUNNING -> "待启动服务";
            default -> sui?"兼容 Sui":"兼容 Stellar";
        });
        int detail=switch(state) {
            case NOT_RUNNING -> R.string.activation_shizuku_not_running;
            case NEEDS_PERMISSION -> R.string.activation_shizuku_needs_permission;
            case PERMISSION_DENIED -> sui?R.string.activation_sui_permission_denied:R.string.activation_shizuku_permission_denied;
            case UNSUPPORTED -> shizukuActivation.rootRequiresAndroid14()
                    ? (wirelessPairingSupported
                            ? R.string.activation_shizuku_unsupported_root_sdk
                            : R.string.activation_shizuku_unsupported_root_sdk_legacy)
                    : (wirelessPairingSupported
                            ? R.string.activation_shizuku_unsupported
                            : R.string.activation_shizuku_unsupported_legacy);
            case READY -> sui?R.string.activation_sui_ready:R.string.activation_shizuku_ready;
            case CONNECTING -> R.string.activation_shizuku_connecting;
            case CONNECTED -> R.string.activation_shizuku_connected;
            case FAILED -> R.string.activation_shizuku_failed;
            case IN_USE -> ready?R.string.activation_shizuku_in_use:R.string.activation_shizuku_busy;
            case NOT_DETECTED -> R.string.activation_shizuku_not_detected;
        };
        if(!primary)detail=R.string.activation_shizuku_primary_only;
        String message=getString(detail);
        if(!TextUtils.equals(shizukuStatus.getText(),message))shizukuStatus.setText(message);
        int action=switch(state) {
            case NOT_RUNNING, PERMISSION_DENIED, UNSUPPORTED -> sui?0:R.string.activation_shizuku_open;
            case NEEDS_PERMISSION -> R.string.activation_shizuku_authorize;
            case READY -> sui?R.string.activation_sui_connect:R.string.activation_shizuku_connect;
            case FAILED -> R.string.activation_shizuku_retry;
            case NOT_DETECTED -> R.string.activation_shizuku_download;
            default -> 0;
        };
        if(!primary)action=0;
        boolean recheck=primary&&!ready&&(state==ShizukuActivation.State.NOT_DETECTED||state==ShizukuActivation.State.NOT_RUNNING);
        recheckShizuku.setVisibility(recheck?View.VISIBLE:View.GONE);
        enable(recheckShizuku,!busy);
        shizukuAction.setVisibility(action==0?View.GONE:View.VISIBLE);
        if(action!=0)shizukuAction.setText(action);
        enable(shizukuAction,!busy);
    }
    private LinearLayout rootCard(){
        LinearLayout card=methodCard("Root 激活");
        if(!RootActivation.supported()){
            add(card,text(primaryUser?"直接激活需要 Android 14 或更高版本。请改用 USB 或兼容的 Shizuku 服务。"
                    :AdbPrerequisites.PRIMARY_USER_HINT,15,MUTED,false),10);
            return card;
        }
        add(card,text("适用于已 Root 的设备。请在 Root 管理器中允许工作台获取权限。",15,MUTED,false),8);
        rootConnect=button("使用 Root 直接激活",true);
        rootConnect.setOnClickListener(v->{
            shizukuRequested=false;
            rootRequested=true;returnAfterActivation=false;getIntent().removeExtra(RETURN_AFTER_ACTIVATION);
            if(!rootActivation.activate()){
                rootRequested=false;
                Toast.makeText(this,ActivationHost.ready()?"已有连接，可以进入工作台":"已有激活操作正在处理，请稍候",Toast.LENGTH_SHORT).show();
            }
        });
        add(card,rootConnect,10);
        Switch autoRoot=new Switch(this);autoRoot.setText(R.string.activation_auto_root);autoRoot.setTextColor(INK);
        autoRoot.setTextSize(14);autoRoot.setMinHeight(dp(48));autoRoot.setChecked(rootActivation.autoEnabled());
        autoRoot.setOnCheckedChangeListener((view,enabled)->rootActivation.setAutoEnabled(enabled));
        add(card,autoRoot,4);add(card,text("Root 激活成功后生效。服务断开时，打开 App 即可尝试恢复。",13,MUTED,false),3);
        return card;
    }
    private void requestPreparation(){
        if(android.os.Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED){
            launchSettingsAfterPermission=true;requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},92);
            return;
        }
        if(!pairingNotificationAvailable()){
            showNotificationGuide();
            return;
        }
        prepare();
    }
    private boolean pairingNotificationAvailable(){
        NotificationManager nm=getSystemService(NotificationManager.class);
        if(nm==null||!nm.areNotificationsEnabled())return false;
        NotificationChannel channel=nm.getNotificationChannel(WirelessActivationService.CHANNEL);
        return channel==null||channel.getImportance()!=NotificationManager.IMPORTANCE_NONE;
    }
    private void showNotificationGuide(){
        WindowPrompt.create(this)
                .setTitle("未开启配对通知")
                .setMessage("系统当前限制了本应用的通知，可能无法弹出配对码输入框。建议开启“无线激活”通知并允许横幅/弹出，或使用分屏在“高级选项”中手动输入配对码。")
                .setPositiveButton("去开启通知",(dialog,which)->openNotificationSettings())
                .setNeutralButton("分屏手动配对",(dialog,which)->{showAdvanced(true);service(WirelessActivationService.PREPARE,null,0);})
                .setNegativeButton(android.R.string.cancel,null)
                .show();
    }
    private void openNotificationSettings(){
        Intent intent=new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,getPackageName());
        try{startActivity(intent);}catch(Exception unavailable){Toast.makeText(this,"请在系统设置中开启"+getString(R.string.stage_workbench_label)+"的通知权限",Toast.LENGTH_LONG).show();}
    }
    private void copyDiagnostics(){
        String report=ActivationDiagnostics.get(this).exportReport(this);
        getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText(getString(R.string.stage_workbench_label)+"激活诊断",report));
        Toast.makeText(this,"已复制激活诊断信息（不含配对码与密钥）",Toast.LENGTH_LONG).show();
    }
    private void showAdvanced(boolean show){advancedVisible=show;if(advanced!=null)advanced.setVisibility(show?View.VISIBLE:View.GONE);if(advancedToggle!=null)advancedToggle.setText(show?"收起高级选项  ⌃":"高级选项  ›");}
    private void home(){startActivity(new Intent(this,MainActivity.class).putExtra(MainActivity.EXTRA_SHOW_HOME,true).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP));finish();}
    private void prepare(){service(WirelessActivationService.PREPARE,null,0);openSettings();}
    private void openDeveloperSettings(){
        try{startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));}
        catch(Exception e){startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));}
    }
    private void openSettings(){
        Intent direct=new Intent("android.settings.WIRELESS_DEBUGGING_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try{startActivity(direct);}catch(Exception error){try{startActivity(new Intent().setClassName("com.android.settings","com.android.settings.Settings$WirelessDebuggingActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));}
        catch(Exception unavailable){try{startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).putExtra(":settings:fragment_args_key","toggle_adb_wireless").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));}
            catch(Exception e){startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));}}}
    }
    private void service(String action,String code,int port){
        shizukuRequested=false;
        rootRequested=false;
        returnAfterActivation=!WirelessActivationService.CANCEL.equals(action);getIntent().putExtra(RETURN_AFTER_ACTIVATION,returnAfterActivation);
        Intent intent=new Intent(this,WirelessActivationService.class).setAction(action).putExtra("port",port);if(code!=null)intent.putExtra("code",code);
        try{startForegroundService(intent);}catch(RuntimeException error){Toast.makeText(this,"无法启动连接，请保持 App 在前台后重试",Toast.LENGTH_LONG).show();}
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] grants){
        super.onRequestPermissionsResult(request,permissions,grants);if(request==92&&launchSettingsAfterPermission){launchSettingsAfterPermission=false;
            if(grants.length>0&&grants[0]==PackageManager.PERMISSION_GRANTED){if(pairingNotificationAvailable())prepare();else showNotificationGuide();}
            else{showNotificationGuide();}}
    }
    @Override protected void onSaveInstanceState(Bundle out){super.onSaveInstanceState(out);out.putString(SELECTED_METHOD,selected.name());out.putBoolean(RETURN_AFTER_ACTIVATION,returnAfterActivation);out.putBoolean(SHOW_ADVANCED,advancedVisible);out.putBoolean(ROOT_REQUESTED,rootRequested);out.putBoolean(SHIZUKU_REQUESTED,shizukuRequested);}
    @Override protected void onNewIntent(Intent intent){super.onNewIntent(intent);setIntent(intent);returnAfterActivation|=intent.getBooleanExtra(RETURN_AFTER_ACTIVATION,false);
        if(returnAfterActivation){selected=Method.WIRELESS;showMethod();}
        changed(activation.snapshot());}
    @Override protected void onResume(){
        super.onResume();resumed=true;
        changed(activation.snapshot());
        if(discovering)activation.recheckWirelessOff();
    }
    @Override protected void onPause(){resumed=false;super.onPause();}
    private void enterWorkbench(){
        if(navigatingHome)return;
        navigatingHome=true;startActivity(new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP));finish();
    }
    @Override protected void onStart(){
        super.onStart();
        pageStarted=true;
        rootActivation.observe(rootChanged);
        shizukuActivation.addListener(shizukuChanged);
        activation.observe(this); // Immediately delivers the current connection state.
    }
    @Override protected void onStop(){
        pageStarted=false;
        rootActivation.unobserve(rootChanged);
        shizukuActivation.removeListener(shizukuChanged);
        activation.unobserve(this);
        updateDiscovery(latestWireless);
        super.onStop();
    }

    private void updateDiscovery(WirelessActivation.Snapshot state){
        boolean requested=pageStarted&&state!=null
                &&ActivationPresentation.needsDiscovery(selected,wirelessPairingSupported,state.ready);
        if(requested==discovering)return;
        // Removing the last owner synchronously publishes cleared ports to observers.
        discovering=requested;
        activation.discover(this,requested);
    }

    @Override public void changed(WirelessActivation.Snapshot state){
        RootActivation.Snapshot root=rootActivation.snapshot();
        ShizukuActivation.State shizuku=shizukuActivation.state();
        boolean shizukuBusy=shizuku==ShizukuActivation.State.CONNECTING;
        boolean shizukuConnected=shizuku==ShizukuActivation.State.CONNECTED;
        if(!shizukuBusy&&!shizukuConnected)shizukuRequested=false;
        boolean nativeBusy=state.busy||root.busy;
        boolean busy=nativeBusy||shizukuBusy;
        boolean ready=state.ready&&!busy;
        boolean completed=shizukuRequested?shizukuConnected:
                rootRequested?root.successful&&ActivationHost.rootReady():returnAfterActivation;
        // Leave the progress UI intact during automatic handoff, including a late onResume.
        if(navigatingHome)return;
        if(ready&&completed){
            updateDiscovery(state);
            if(resumed)enterWorkbench();
            return;
        }
        latestWireless=state;
        renderShizuku(shizuku,state.ready,busy);
        renderStatus(state,root,shizuku);
        boolean firstPairing=wirelessPairingSupported&&ActivationPresentation.firstPairing(state.paired,state.ready);
        if(wirelessPairingSupported){
            boolean needsWireless=state.wirelessOff&&!root.busy&&!shizukuBusy;
            applyPairingLayout(firstPairing);
            automaticConnect.setText(firstPairing?"已配对过？直接连接":state.message.contains("未接受")||state.message.contains("失败")?"重试连接":"连接并继续");
            prepare.setText(firstPairing?"开始首次配对":"重新配对");
            connectDetail.setText(ready?"如需重新配对，请先断开当前连接。"
                    :needsWireless?"若设置页打不开，请先开启开发者选项。"
                    :firstPairing?"先启用开发者选项。首次配对后可直接连接。":"已在本机配对，可直接连接。");
            connectCard.setVisibility(ready?View.GONE:View.VISIBLE);
            guide.setVisibility(ready?View.GONE:View.VISIBLE);
            enable(pair,!busy&&!ready);
            enable(connect,!busy&&!ready);
            enable(automaticConnect,!busy);
            enable(prepare,!busy);
        }
        if(rootConnect!=null){
            rootConnect.setVisibility(state.ready?View.GONE:View.VISIBLE);
            enable(rootConnect,!busy);
        }
        updateDiscovery(state);
    }
    private void renderStatus(WirelessActivation.Snapshot state,RootActivation.Snapshot root,ShizukuActivation.State shizuku){
        boolean shizukuBusy=shizuku==ShizukuActivation.State.CONNECTING;
        boolean shizukuConnected=shizuku==ShizukuActivation.State.CONNECTED;
        boolean nativeBusy=state.busy||root.busy;
        boolean busy=nativeBusy||shizukuBusy;
        boolean ready=state.ready&&!busy;
        boolean wirelessSelected=selected==Method.WIRELESS&&wirelessPairingSupported;
        boolean needsWireless=wirelessSelected&&state.wirelessOff&&!root.busy&&!shizukuBusy;
        boolean showRoot=root.busy||(selected==Method.ROOT&&rootRequested&&!root.message.isEmpty());
        boolean showWireless=wirelessSelected&&(needsWireless||returnAfterActivation);
        boolean showStatus=ready||busy||showRoot||showWireless;
        stateCard.setVisibility(showStatus?View.VISIBLE:View.GONE);
        if(!showStatus)return;
        statusHeadline.setText(ready?"连接已就绪":needsWireless&&!showRoot?"请开启无线调试"
                :shizukuBusy?"正在处理连接":busy?"正在连接":showRoot?"Root 激活结果":"无线调试");
        if(ready){
            status.setText(shizukuConnected?getString(ShizukuActivation.usingSui()?R.string.activation_sui_method:R.string.activation_shizuku_method)
                    :ActivationHost.rootReady()?"已通过 Root 激活":"已通过本机调试服务激活");
        }else if(shizukuBusy)status.setText(R.string.activation_shizuku_connecting);
        else if(showRoot)status.setText(root.message);
        else status.setText(state.message);
        status.setTextColor(ready?0xff16734d:MUTED);
        cancel.setVisibility(nativeBusy?View.VISIBLE:View.GONE);
        enter.setVisibility(ready?View.VISIBLE:View.GONE);
        disconnect.setVisibility(ready?View.VISIBLE:View.GONE);
    }
    private void showLicenses(){
        try {
            String licenses=readNotice("third_party_notices.txt")+"\n\n"+readNotice("licenses/Shizuku-MIT.txt");
            TextView notice=text(licenses,12,INK,false);notice.setPadding(dp(16),dp(12),dp(16),dp(12));ScrollView view=new ScrollView(this);view.addView(notice);
            WindowPrompt.create(this).setTitle("开源组件许可").setView(view).setPositiveButton("完成",null).show();
        }catch(Exception error){Toast.makeText(this,"无法读取组件许可",Toast.LENGTH_SHORT).show();}
    }
    private String readNotice(String path) throws java.io.IOException {
        try(java.io.InputStream in=getAssets().open(path)) {
            java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();
            byte[] buffer=new byte[2048];
            int count;
            while((count=in.read(buffer))!=-1)bytes.write(buffer,0,count);
            return bytes.toString("UTF-8");
        }
    }
    private LinearLayout column(){LinearLayout v=new LinearLayout(this);v.setOrientation(LinearLayout.VERTICAL);return v;}
    private LinearLayout row(){LinearLayout v=new LinearLayout(this);v.setGravity(Gravity.CENTER_VERTICAL);return v;}
    private LinearLayout card(int color){LinearLayout v=column();v.setBackground(round(color));return v;}
    private TextView text(String value,int sp,int color,boolean medium){TextView v=new TextView(this);v.setText(value);v.setTextSize(sp);v.setTextColor(color);v.setIncludeFontPadding(false);v.setLineSpacing(dp(4),1);if(medium)v.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));return v;}
    /** Secondary buttons sit on white cards, so they get a visible filled shape instead of reading as plain text. */
    private Button button(String value,boolean primary){return button(value,primary,FIELD);}
    private Button button(String value,boolean primary,int secondaryFill){Button b=new Button(this);b.setText(value);b.setTextSize(15);b.setAllCaps(false);b.setIncludeFontPadding(false);b.setGravity(Gravity.CENTER);b.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));b.setPadding(dp(16),dp(10),dp(16),dp(10));b.setMinHeight(dp(50));b.setMinimumHeight(dp(50));b.setMinWidth(0);b.setMinimumWidth(0);b.setStateListAnimator(null);style(b,primary,secondaryFill);return b;}
    /** Keep both pairing actions available while changing their emphasis in place. */
    private void applyPairingLayout(boolean firstPairing){
        if(Boolean.valueOf(firstPairing).equals(appliedFirstPairing))return;
        appliedFirstPairing=firstPairing;
        View focused=getCurrentFocus();
        connectCard.removeView(prepare);connectCard.removeView(automaticConnect);
        if(firstPairing){connectCard.addView(prepare,connectParams(18));connectCard.addView(automaticConnect,connectParams(10));}
        else{connectCard.addView(automaticConnect,connectParams(18));connectCard.addView(prepare,connectParams(10));}
        style(prepare,firstPairing,FIELD);
        style(automaticConnect,!firstPairing,FIELD);
        guide.setBackground(round(firstPairing?GUIDE_FIRST:GUIDE_NORMAL));
        if(focused!=null&&focused.isAttachedToWindow()&&!focused.hasFocus())focused.requestFocus();
    }
    private static void enable(Button button,boolean enabled){
        button.setEnabled(enabled);
        button.setAlpha(enabled?1f:.45f);
    }
    private void style(Button b,boolean primary,int secondaryFill){
        String key=primary?"primary":"secondary:"+secondaryFill;if(key.equals(b.getTag()))return;b.setTag(key);
        b.setTextColor(primary?Color.WHITE:STEEL);b.setBackground(touch(primary?STEEL:secondaryFill,15));
    }
    private LinearLayout.LayoutParams connectParams(int top){LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(top);return lp;}
    private GradientDrawable round(int color){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(2));return d;}
    private RippleDrawable touch(int color,int radius){GradientDrawable shape=round(color);shape.setCornerRadius(radius > 0 ? Float.MAX_VALUE : 0);GradientDrawable mask=round(Color.WHITE);mask.setCornerRadius(radius > 0 ? Float.MAX_VALUE : 0);return new RippleDrawable(ColorStateList.valueOf(0x18425c7c),shape,mask);}
    private EditText field(LinearLayout parent,String hint,boolean password){EditText v=new EditText(this);v.setHint(hint);v.setHintTextColor(MUTED);v.setSingleLine();v.setTextColor(INK);v.setTextSize(15);v.setPadding(dp(16),dp(12),dp(16),dp(12));v.setBackground(round(0xffeef1f5));v.setInputType(InputType.TYPE_CLASS_NUMBER|(password?InputType.TYPE_NUMBER_VARIATION_PASSWORD:0));add(parent,v,10);return v;}
    private void add(LinearLayout parent,View child,int top){LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(top);parent.addView(child,lp);}
    private int dp(float value){return Math.round(value*getResources().getDisplayMetrics().density);}
}
