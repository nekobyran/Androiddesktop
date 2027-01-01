package cn.paperfly.workbench;

import android.app.Activity;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import cn.paperfly.workbench.feedback.FeedbackRepository;
import cn.paperfly.workbench.feedback.FeedbackDraft;
import java.text.DateFormat;
import java.util.Date;
import org.json.JSONArray;
import org.json.JSONObject;

/** Text feedback and replies. Device details are opt-in and shown verbatim before sending. */
public final class FeedbackActivity extends Activity {
    private static final String[] KINDS={"bug","idea","other"};
    private static final String[] LABELS={"问题反馈","功能建议","其他"};
    private static final int ACCENT=0xff314e69, PALE=0xffeaf0f6;
    private FeedbackRepository repository;
    private final Button[] options=new Button[3];
    private LinearLayout box,form,history,items;
    private ScrollView scroll;
    private Button send,mine,write,more;
    private TextView status,historyStatus;
    private CheckBox details;
    private EditText message;
    private boolean loaded,sending;
    private int selected;
    private long cursor;
    private JSONObject previous=new JSONObject();
    private String device;
    private TextView devicePreview;

    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);
        if(BuildConfig.FEEDBACK_ORIGIN.isEmpty()){finish();return;}
        repository=new FeedbackRepository(this);
        device=Build.MANUFACTURER+" "+Build.MODEL+" · Android "+Build.VERSION.RELEASE+" · 纸飞 "+BuildConfig.VERSION_NAME;
        if(device.length()>240)device=device.substring(0,240);
        scroll=new ScrollView(this);
        scroll.setBackgroundColor(HomeScreen.PAPER);
        scroll.setFillViewport(true);
        LinearLayout outer=WorkbenchUi.column(this);
        outer.setGravity(Gravity.CENTER_HORIZONTAL);
        scroll.addView(outer);
        box=WorkbenchUi.column(this);
        outer.addView(box,new LinearLayout.LayoutParams(-1,-2));
        gap(box,18);
        LinearLayout nav=new LinearLayout(this);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        box.addView(nav);
        nav.addView(button("返回",false,this::finish));
        nav.addView(new View(this),new LinearLayout.LayoutParams(0,1,1));
        mine=button("我的反馈",false,()->switchPage(true));
        write=button("写反馈",false,()->switchPage(false));
        nav.addView(mine);nav.addView(write);
        write.setVisibility(View.GONE);
        gap(box,16);
        form=WorkbenchUi.column(this);box.addView(form);
        history=WorkbenchUi.column(this);box.addView(history);
        history.setVisibility(View.GONE);
        buildForm();
        heading(history,"我的反馈");
        text(history,"仅显示本次安装提交的反馈。清除数据或卸载后将无法找回。",13,HomeScreen.MUTED);
        gap(history,12);
        items=WorkbenchUi.column(this);history.addView(items);
        historyStatus=status(history);
        more=button("刷新",false,()->loadHistory(cursor));
        history.addView(more);
        gap(box,32);
        setContentView(scroll);fit();
        setBusy(true);
        repository.read(draft->{
            if(closed())return;
            previous=draft;
            message.setText(draft.optString("message"));
            devicePreview.setText(FeedbackDraft.deviceText(draft,device));
            details.setChecked(!draft.optString("device").isEmpty());
            details.setOnCheckedChangeListener((v,checked)->devicePreview.setText(device));
            choose(kindIndex(draft.optString("kind")));
            loaded=true;setBusy(false);
            if(saved!=null && saved.getBoolean("history"))switchPage(true);
        });
    }

    private void buildForm(){
        heading(form,"意见反馈");
        LinearLayout card=card(form);
        LinearLayout row=new LinearLayout(this);card.addView(row);
        for(int i=0;i<KINDS.length;i++){
            int index=i;
            Button option=button(LABELS[i],false,()->choose(index));
            options[i]=option;
            option.setPadding(dp(2),0,dp(2),0);
            option.setTextSize(14);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);
            if(i!=0)lp.leftMargin=dp(6);
            row.addView(option,lp);
        }
        gap(card,14);
        message=new EditText(this);
        message.setHintTextColor(HomeScreen.MUTED);
        message.setTextColor(HomeScreen.INK);
        message.setTextSize(16);
        message.setGravity(Gravity.TOP|Gravity.START);
        message.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        message.setBackground(WorkbenchUi.shape(this,HomeScreen.PAPER,14));
        message.setMinLines(5);message.setMaxLines(10);
        message.setFilters(new InputFilter[]{new InputFilter.LengthFilter(2000)});
        message.setPadding(dp(14),dp(14),dp(14),dp(14));
        card.addView(message);
        gap(card,8);
        text(card,"最多 2,000 字，请勿填写密码、账号等敏感信息。",12,HomeScreen.MUTED);
        gap(card,8);
        details=new CheckBox(this);
        details.setText("附上机型和版本信息");
        details.setTextColor(HomeScreen.INK);
        card.addView(details);
        devicePreview=text(card,device,13,HomeScreen.MUTED);
        gap(form,4);
        text(form,"提交后，反馈内容和所选信息将通过 Cloudflare 发送给开发者，可能在境外处理。仅本次安装可查看回复。",13,HomeScreen.MUTED);
        status=status(form);
        status.setMinLines(2);
        send=button("提交反馈",true,this::submit);form.addView(send);
    }

    private void choose(int index){
        selected=index;
        for(int i=0;i<options.length;i++){
            options[i].setSelected(i==index);
            style(options[i],i==index);
        }
        message.setHint(index==0?"做了什么操作？遇到了什么问题？":index==1?"你希望在什么场景下使用这个功能？":"写下你想告诉我们的事");
    }

    private void setBusy(boolean busy){
        for(Button option:options)option.setEnabled(!busy);
        message.setEnabled(!busy);details.setEnabled(!busy);
        send.setEnabled(!busy);mine.setEnabled(!busy);
        send.setText(!loaded?"正在读取草稿…":busy?"正在提交…":"提交反馈");
    }

    private JSONObject snapshot(){
        return FeedbackDraft.snapshot(previous,KINDS[selected],message.getText().toString(),
                details.isChecked()?devicePreview.getText().toString():"");
    }

    private void submit(){
        if(sending||!loaded)return;
        if(message.getText().toString().trim().isEmpty()){status.setText("请先填写反馈内容");return;}
        previous=snapshot();
        sending=true;setBusy(true);status.setText("");
        repository.submit(previous,id->{
            if(closed())return;
            sending=false;setBusy(false);
            previous=new JSONObject();
            message.setText("");details.setChecked(false);choose(0);
            Toast.makeText(this,"已提交反馈 #"+id,Toast.LENGTH_SHORT).show();
            switchPage(true);
        },error->{
            if(closed())return;
            sending=false;setBusy(false);status.setText(error);
        });
    }

    private void switchPage(boolean showHistory){
        mine.setVisibility(showHistory?View.GONE:View.VISIBLE);
        write.setVisibility(showHistory?View.VISIBLE:View.GONE);
        form.setVisibility(showHistory?View.GONE:View.VISIBLE);
        history.setVisibility(showHistory?View.VISIBLE:View.GONE);
        scroll.scrollTo(0,0);
        if(showHistory){
            saveChanges();
            getSystemService(android.view.inputmethod.InputMethodManager.class)
                    .hideSoftInputFromWindow(message.getWindowToken(),0);
            loadHistory(0);
        }else historyGeneration++;
    }

    private int historyGeneration;
    private void loadHistory(long before){
        int request=++historyGeneration;
        more.setEnabled(false);historyStatus.setText("正在读取…");
        repository.list(before,result->{
            if(closed()||request!=historyGeneration)return;
            if(before==0)items.removeAllViews();
            JSONArray list=result.optJSONArray("tickets");
            for(int i=0;i<list.length();i++){
                JSONObject item=list.optJSONObject(i);
                if(item==null)continue;
                render(item);
            }
            cursor=result.optBoolean("more") && list.length()>0?list.optJSONObject(list.length()-1).optLong("id"):0;
            more.setText(cursor==0?"刷新":"更早的反馈");more.setEnabled(true);
            historyStatus.setText(items.getChildCount()==0?"还没有反馈":"");
        },error->{
            if(closed()||request!=historyGeneration)return;
            cursor=before;more.setText("重试");more.setEnabled(true);historyStatus.setText(error);
        });
    }

    private void render(JSONObject item){
        LinearLayout card=card(items);
        String state=item.optString("state");
        String label="done".equals(state)?"已完成":"active".equals(state)?"处理中":"待处理";
        text(card,LABELS[kindIndex(item.optString("kind"))]+"  #"+item.optLong("id")+"   ·   "+label,16,ACCENT)
                .setTypeface(Typeface.DEFAULT_BOLD);
        gap(card,6);
        text(card,DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT)
                .format(new Date(item.optLong("created")*1000L)),12,HomeScreen.MUTED);
        gap(card,10);text(card,item.optString("message"),15,HomeScreen.INK);
        String reply=item.optString("reply");
        if(!reply.isEmpty()){
            gap(card,12);
            TextView value=text(card,"开发者回复\n"+reply,14,ACCENT);
            value.setBackground(WorkbenchUi.shape(this,PALE,12));
            value.setPadding(dp(14),dp(12),dp(14),dp(12));
        }
    }

    private static int kindIndex(String kind){return "idea".equals(kind)?1:"other".equals(kind)?2:0;}
    private boolean closed(){return isFinishing()||isDestroyed();}
    private int dp(int n){return WorkbenchUi.dp(this,n);}
    private void gap(LinearLayout parent,int n){WorkbenchUi.space(parent,n);}
    private LinearLayout card(LinearLayout parent){
        LinearLayout card=WorkbenchUi.column(this);
        card.setBackground(WorkbenchUi.shape(this,0xffffffff,22));
        card.setPadding(dp(18),dp(18),dp(18),dp(18));
        parent.addView(card);gap(parent,14);return card;
    }
    private void heading(LinearLayout parent,String title){
        text(parent,title,26,HomeScreen.INK).setTypeface(Typeface.DEFAULT_BOLD);gap(parent,16);
    }
    private TextView text(LinearLayout parent,String label,int size,int color){
        TextView t=WorkbenchUi.text(this,label,size,color);
        t.setLineSpacing(dp(3),1);parent.addView(t);return t;
    }
    private TextView status(LinearLayout parent){
        TextView t=text(parent,"",14,0xff9f442d);
        t.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        t.setPadding(0,dp(10),0,dp(10));return t;
    }
    private Button button(String label,boolean primary,Runnable action){
        Button b=WorkbenchUi.button(this,label,primary);style(b,primary);
        b.setOnClickListener(v->action.run());return b;
    }
    private void style(Button b,boolean primary){
        b.setTextColor(primary?0xffffffff:ACCENT);
        b.setBackground(WorkbenchUi.touch(this,primary?ACCENT:PALE,14));
    }
    private void fit(){
        box.getLayoutParams().width=Math.min(dp(620),Math.max(dp(200),WindowCompat.currentWindowBounds(this).width()-dp(32)));
        box.requestLayout();
    }
    @Override public void onConfigurationChanged(Configuration c){super.onConfigurationChanged(c);fit();}
    @Override protected void onSaveInstanceState(Bundle out){
        super.onSaveInstanceState(out);
        if(history!=null)out.putBoolean("history",history.getVisibility()==View.VISIBLE);
    }
    private void saveChanges(){
        if(loaded&&!sending){
            JSONObject draft=snapshot();
            // An earlier Activity may already have submitted the unchanged draft.
            if(draft!=previous){
                previous=draft;
                repository.save(draft);
            }
        }
    }

    @Override protected void onPause(){
        saveChanges();
        super.onPause();
    }
}
