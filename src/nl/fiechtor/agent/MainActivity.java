package nl.fiechtor.agent;

import android.app.*;
import android.content.SharedPreferences;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import org.json.*;
import java.util.*;

public class MainActivity extends Activity {
    private final int BG=0xff111415,PANEL=0xff191e20,LINE=0xff30393b,WHITE=0xffeef3f1,MUTED=0xffa0aeac,GREEN=0xffa7e9ca,INK=0xff142b21,RED=0xffffb3ae,AMBER=0xffffd58a,SELECTED=0xff21362c;
    private static final String KEY_WARNING="Stored key unavailable — configure again";
    private FrameLayout frame;
    private LinearLayout root,chatList;
    private ScrollView scroll;
    private TextView status,modelLabel,send,stop,currentAssistant;
    private EditText composer;
    private SharedPreferences prefs;
    private Store store;
    private Engine engine;
    private Engine.Config config;
    private boolean ready,busy,settings,starting,authTesting,gateReady,bootOk;
    private int generation;
    private int selectedMessage=-1;
    private String state="Not configured";
    private final ArrayList<Entry> entries=new ArrayList<>();
    private static class Entry{String role,text;Entry(String r,String t){role=r;text=t;}}
    private static class GateRequest{
        final String id,tool;
        final LinkedHashMap<String,String> canonicalArgs,displayArgs;
        GateRequest(String id,String tool,LinkedHashMap<String,String> canonicalArgs,LinkedHashMap<String,String> displayArgs){
            this.id=id;this.tool=tool;this.canonicalArgs=canonicalArgs;this.displayArgs=displayArgs;
        }
    }
    private final Handler uiHandler=new Handler(Looper.getMainLooper());
    private final ArrayDeque<GateRequest> gateQueue=new ArrayDeque<>();
    private final LinkedHashSet<String> sessionAllowed=new LinkedHashSet<>();
    private final LinkedHashSet<String> pickedArgs=new LinkedHashSet<>();
    private GateRequest pendingGate;
    private boolean pickingRule;
    private long confirmDeadline;
    private FrameLayout confirmOverlay;
    private TextView confirmCountdown;
    private final Runnable confirmTickRunnable=new Runnable(){public void run(){tickConfirm();}};
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        prefs=getSharedPreferences("provider",MODE_PRIVATE);
        SharedPreferences saved=getSharedPreferences("agentlab",MODE_PRIVATE);
        store=new Store(new AppStorage.Prefs(saved),new AppStorage.Keys());
        try{
            Store.Legacy legacy=null;
            if(prefs.getBoolean("configured",false)){
                String key="";boolean keyFailed=false;
                try{key=new SecretStore().load(prefs);}catch(Exception e){keyFailed=true;}
                legacy=new Store.Legacy(true,prefs.getString("provider","OpenRouter"),prefs.getString("base",""),prefs.getString("model",""),key,keyFailed);
            }
            store=Store.load(new AppStorage.Prefs(saved),new AppStorage.Keys(),legacy);
            Store.Profile active=store.activeProfile();
            Store.Provider provider=store.providerFor(active);
            if(provider!=null&&provider.keyError)state=KEY_WARNING;
            config=configFor(active);
        }catch(Exception e){state="Stored settings unavailable";}
        showChat();
        if(config!=null) startEngine();
    }
    private int dp(float d){return (int)(d*getResources().getDisplayMetrics().density+.5f);}
    private GradientDrawable shape(int color,int border,int radius){
        GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));if(border!=0)d.setStroke(dp(1),border); return d;
    }
    private LinearLayout column(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    private LinearLayout row(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.HORIZONTAL);l.setGravity(Gravity.CENTER_VERTICAL);return l;}
    private TextView text(String value,int size,int color,boolean bold){
        TextView t=new TextView(this);t.setText(value);t.setTextSize(size);t.setTextColor(color);if(bold)t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);return t;
    }
    private void pad(View v,int x,int y){v.setPadding(dp(x),dp(y),dp(x),dp(y));}
    private void space(LinearLayout l,int n){View v=new View(this);l.addView(v,new LinearLayout.LayoutParams(1,dp(n)));}
    private void expand(LinearLayout r,View v){r.addView(v,new LinearLayout.LayoutParams(0,-2,1));}
    private TextView button(String s,boolean primary,Runnable action){
        TextView t=text(s,14,primary?INK:WHITE,true);t.setBackground(shape(primary?GREEN:PANEL,primary?0:LINE,10));pad(t,14,12);t.setGravity(Gravity.CENTER);t.setClickable(true);t.setOnClickListener(v->action.run());return t;
    }
    private void marginLeft(LinearLayout row,View v,int x){LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-2,-2);p.leftMargin=dp(x);row.addView(v,p);}
    private LinearLayout card(){LinearLayout c=column();pad(c,15,13);c.setBackground(shape(PANEL,LINE,12));c.setClickable(true);return c;}
    private TextView heading(String s){TextView t=text(s.toUpperCase(Locale.ROOT),11,MUTED,true);t.setLetterSpacing(.08f);pad(t,2,10);return t;}
    private void alert(String title,String message){new AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton("OK",null).show();}
    private void base(){
        frame=new FrameLayout(this);frame.setBackgroundColor(BG);
        frame.setOnApplyWindowInsetsListener((v,insets)->{
            int ime=0, bottom=insets.getSystemWindowInsetBottom();
            if(android.os.Build.VERSION.SDK_INT>=30) {
                android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
                ime=insets.getInsets(WindowInsets.Type.ime()).bottom;
                frame.setPadding(bars.left,bars.top,bars.right,Math.max(bars.bottom,ime));
            } else frame.setPadding(0,insets.getSystemWindowInsetTop(),0,bottom);
            return insets;
        });
        root=column();root.setBackgroundColor(BG);
        frame.addView(root,new FrameLayout.LayoutParams(-1,-1));
        setContentView(frame); frame.requestApplyInsets();
        confirmOverlay=null; confirmCountdown=null;
        if(pendingGate!=null) showConfirmSheet();
    }
    private Engine.Config configFor(Store.Profile p){
        if(p==null)return null;
        Store.Provider provider=store.providerFor(p);
        if(provider==null||provider.keyError||p.model==null||p.model.isEmpty())return null;
        return new Engine.Config(p.id,p.name,provider.preset,provider.base,p.model,provider.key,p.systemPrompt,p.thinking,Grants.grantedTools(p));
    }
    private boolean activeKeyUnavailable(){
        if(store==null)return false;
        Store.Profile active=store.activeProfile();
        Store.Provider provider=store.providerFor(active);
        return provider!=null&&provider.keyError;
    }
    private void showChat(){
        settings=false;base();
        LinearLayout header=row();pad(header,20,16);
        LinearLayout name=column();
        name.addView(text("Agent Lab",23,WHITE,true));
        Store.Profile active=store.activeProfile();
        modelLabel=text(active==null?"Pi-Bolt · No profile":"Pi-Bolt · "+active.name+" · "+active.model,12,MUTED,false);modelLabel.setMaxLines(1);modelLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);name.addView(modelLabel);
        expand(header,name);
        marginLeft(header,button("New",false,()->{if(busy){toast("Stop the current response first");return;}entries.clear();selectedMessage=-1;restart();showChat();}),8);
        marginLeft(header,button("Settings",false,()->{if(busy){toast("Stop the current response first");return;}showSettings();}),8);
        root.addView(header);
        LinearLayout runtime=row();pad(runtime,20,10);runtime.setBackgroundColor(PANEL);
        status=text(state,13,ready?GREEN:(activeKeyUnavailable()?RED:MUTED),false);expand(runtime,status);
        TextView tool=text("GRANTS ACTIVE",11,GREEN,true);runtime.addView(tool);root.addView(runtime);
        scroll=new ScrollView(this);scroll.setFillViewport(true);
        chatList=column();pad(chatList,18,16);scroll.addView(chatList);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        renderChat();
        LinearLayout bottom=column();pad(bottom,16,12);
        LinearLayout input=row();
        composer=new EditText(this);composer.setTextColor(WHITE);composer.setHintTextColor(MUTED);composer.setTextSize(15);composer.setHint("Message agent…");composer.setBackground(shape(PANEL,LINE,14));pad(composer,14,12);
        composer.setMinLines(1);composer.setMaxLines(5);composer.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        expand(input,composer);
        send=button("Send ↑",true,this::sendPrompt);marginLeft(input,send,8);
        stop=button("Stop",false,()->{if(engine!=null)engine.abort();setState("Stopping…");});marginLeft(input,stop,8);
        bottom.addView(input);space(bottom,6);
        bottom.addView(text("Remote inference · Local execution · Temporary chat",11,MUTED,false));
        root.addView(bottom);updateControls();
    }
    private void renderChat(){
        if(settings||chatList==null)return;
        chatList.removeAllViews();currentAssistant=null;
        if(entries.isEmpty()){
            space(chatList,30);
            TextView logo=text(">_",32,GREEN,true);logo.setTypeface(Typeface.MONOSPACE,Typeface.BOLD);chatList.addView(logo);space(chatList,12);
            chatList.addView(text("Your local agent.",29,WHITE,true));space(chatList,8);
            TextView sub=text("Connect a provider, then grant the tools a profile may use. Calls under Ask appear here for confirmation.",15,MUTED,false);sub.setLineSpacing(dp(3),1f);chatList.addView(sub);
            space(chatList,22);
            LinearLayout card=column();pad(card,16,16);card.setBackground(shape(PANEL,LINE,14));card.addView(text("Tools are granted per profile",16,GREEN,true));space(card,6);card.addView(text("Open a profile to switch on its tool areas. Reading defaults to Allow; changes default to Ask.",14,MUTED,false));chatList.addView(card);
            if(config==null){space(chatList,16);chatList.addView(button("Configure inference →",true,this::showSettings));}
        }else for(int i=0;i<entries.size();i++) addRow(entries.get(i),i);
        scroll.post(()->scroll.fullScroll(View.FOCUS_DOWN));
    }
    private void addRow(Entry e,int idx){
        LinearLayout card=column();pad(card,14,12);
        boolean user=e.role.equals("You"),tool=e.role.startsWith("Tool");
        card.setBackground(shape(user?SELECTED:PANEL,user?0:LINE,12));
        card.addView(text(e.role,12,tool||user?GREEN:MUTED,true));space(card,7);
        TextView body=text(e.text.isEmpty()?"…":e.text,15,e.role.equals("Error")?RED:WHITE,false);
        body.setTextIsSelectable(true);body.setLineSpacing(dp(2),1f);card.addView(body);
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);params.bottomMargin=dp(10);if(user)params.leftMargin=dp(24);
        chatList.addView(card,params);
        if(idx==selectedMessage)currentAssistant=body;
    }
    private void append(String role,String body){
        entries.add(new Entry(role,body));
        if(!settings){renderChat();}
    }
    private void delta(String d){
        if(selectedMessage<0){selectedMessage=entries.size();entries.add(new Entry("Assistant",""));renderChat();}
        Entry e=entries.get(selectedMessage);e.text+=d;
        if(!settings&&currentAssistant!=null){currentAssistant.setText(e.text);scroll.post(()->scroll.fullScroll(View.FOCUS_DOWN));}
    }
    private void setState(String s){if(activeKeyUnavailable())s=KEY_WARNING;state=s;if(!settings&&status!=null){status.setText(s);status.setTextColor(ready?GREEN:(activeKeyUnavailable()?RED:MUTED));}updateControls();}
    private void updateControls(){
        if(settings||send==null)return;
        send.setVisibility(busy?View.GONE:View.VISIBLE);stop.setVisibility(busy?View.VISIBLE:View.GONE);
        send.setAlpha(ready?1f:.5f);
    }
    private void sendPrompt(){
        if(config==null){showSettings();return;}
        if(!ready){toast(starting?"Engine is starting":"Engine unavailable; open Settings to reconnect");return;}
        if(busy)return;
        String t=composer.getText().toString().trim();if(t.isEmpty())return;
        composer.setText("");((InputMethodManager)getSystemService(Context.INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(composer.getWindowToken(),0);
        selectedMessage=-1;busy=true;append("You",t);setState("Generating…");engine.prompt(t);
    }
    private EditText field(LinearLayout form,String label,String hint,String value,boolean secret){
        form.addView(text(label,14,WHITE,true));space(form,7);
        EditText e=new EditText(this);e.setSingleLine(true);e.setTextSize(15);e.setTextColor(WHITE);e.setHintTextColor(MUTED);e.setHint(hint);e.setText(value);
        e.setInputType(InputType.TYPE_CLASS_TEXT|(secret?InputType.TYPE_TEXT_VARIATION_PASSWORD:InputType.TYPE_TEXT_VARIATION_URI));e.setBackground(shape(PANEL,LINE,10));pad(e,13,12);form.addView(e);space(form,14);return e;
    }
    private EditText area(LinearLayout form,String label,String hint,String value){
        form.addView(text(label,14,WHITE,true));space(form,7);
        EditText e=new EditText(this);e.setTextSize(15);e.setTextColor(WHITE);e.setHintTextColor(MUTED);e.setHint(hint);e.setText(value);
        e.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        e.setMinLines(4);e.setMaxLines(10);e.setBackground(shape(PANEL,LINE,10));pad(e,13,12);form.addView(e);space(form,14);return e;
    }
    private void hideKeyboard(EditText e){((InputMethodManager)getSystemService(Context.INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(e.getWindowToken(),0);}

    private void showSettings(){
        settings=true;base();
        LinearLayout bar=row();pad(bar,20,16);expand(bar,text("Settings",22,WHITE,true));bar.addView(button("Done",false,this::showChat));root.addView(bar);
        ScrollView sv=new ScrollView(this);LinearLayout form=column();pad(form,20,12);sv.addView(form);root.addView(sv,new LinearLayout.LayoutParams(-1,0,1));
        form.addView(text("Inference",24,WHITE,true));space(form,5);
        form.addView(text("OpenAI-compatible APIs. Providers hold the endpoint and key; profiles choose a provider and model.",14,MUTED,false));space(form,18);
        form.addView(heading("Providers"));
        if(store.providers.isEmpty()){form.addView(text("No providers yet.",14,MUTED,false));space(form,10);}
        else for(Store.Provider p:store.providers){
            LinearLayout c=card();
            c.addView(text(p.preset,16,WHITE,true));space(c,4);
            TextView sub=text(p.base+(p.keyError?" · Key unavailable":""),12,p.keyError?RED:MUTED,false);sub.setMaxLines(1);sub.setEllipsize(android.text.TextUtils.TruncateAt.END);c.addView(sub);
            c.setOnClickListener(v->showProviderForm(p.id));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(8);form.addView(c,lp);
        }
        form.addView(button("Add provider",false,()->showProviderForm(null)));space(form,22);
        form.addView(heading("Profiles"));
        if(store.profiles.isEmpty()){form.addView(text("No profiles yet.",14,MUTED,false));space(form,10);}
        else for(Store.Profile p:store.profiles){
            Store.Provider provider=store.providerFor(p);
            LinearLayout r=row();pad(r,15,13);r.setBackground(shape(PANEL,LINE,12));
            LinearLayout col=column();
            col.addView(text(p.name,16,WHITE,true));space(col,4);
            col.addView(text((provider==null?"No provider":provider.preset)+" · "+p.model,12,MUTED,false));
            expand(r,col);
            r.setOnClickListener(v->showProfileEditor(p.id));
            if(p.id.equals(store.activeProfileId)){
                TextView active=text("ACTIVE",11,GREEN,true);pad(active,8,6);r.addView(active);
            }else{
                TextView use=button("Use",false,()->{
                    try{
                        store.setActiveProfile(p.id);config=configFor(store.activeProfile());
                        entries.clear();selectedMessage=-1;showChat();restart();
                    }catch(Exception ex){toast(ex.getMessage());}
                });
                marginLeft(r,use,8);
            }
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(8);form.addView(r,lp);
        }
        form.addView(button("Add profile",false,()->{if(store.providers.isEmpty()){toast("Add a provider first");return;}showProfileEditor(null);}));
        space(form,24);form.addView(text("Confirmations",19,WHITE,true));space(form,10);
        LinearLayout confirmCard=card();
        confirmCard.addView(text("Confirmation timeout",15,WHITE,true));space(confirmCard,4);
        confirmCard.addView(text("With no answer, an Ask call is refused after "+timeoutLabel(store.confirmTimeoutSeconds)+".",12,MUTED,false));space(confirmCard,6);
        confirmCard.addView(text("Change · "+timeoutLabel(store.confirmTimeoutSeconds),13,GREEN,true));
        confirmCard.setOnClickListener(v->chooseTimeout());
        form.addView(confirmCard);
        space(form,24);form.addView(text("Runtime",19,WHITE,true));space(form,10);
        LinearLayout info=card();info.setClickable(false);
        info.addView(text("Pi-Bolt · arm64",15,GREEN,true));space(info,6); info.addView(text("Bundled native engine, JSON-RPC, one receipt tool. No Termux or MCP server required.",13,MUTED,false));space(info,8);
        info.addView(text(state,13,WHITE,false));form.addView(info);
        space(form,14);form.addView(button("Third-party licenses",false,()->{
            try{String notice=Engine.read(getAssets().open("engine/licenses/THIRD_PARTY_NOTICES.md"));new AlertDialog.Builder(this).setTitle("Engine licenses").setMessage(notice).setPositiveButton("Close",null).show();}
            catch(Exception e){toast("License files are included in APK assets.");}
        }));
    }
    private String timeoutLabel(int seconds){
        if(seconds<60)return seconds+" seconds";
        int minutes=seconds/60;
        return minutes+" minute"+(minutes==1?"":"s");
    }
    private void chooseTimeout(){
        final int[] values={15,30,60,120,300};
        String[] labels=new String[values.length];
        int selected=0;
        for(int i=0;i<values.length;i++){labels[i]=timeoutLabel(values[i]);if(values[i]==store.confirmTimeoutSeconds)selected=i;}
        new AlertDialog.Builder(this).setTitle("Confirmation timeout")
            .setSingleChoiceItems(labels,selected,(d,which)->{
                d.dismiss();
                try{store.setConfirmTimeout(values[which]);}catch(Exception ex){toast(ex.getMessage());}
                showSettings();
            })
            .setNegativeButton("Cancel",null).show();
    }
    private String testModelForProvider(String providerId,String preset){
        if(providerId!=null){
            Store.Profile active=store.activeProfile();
            if(active!=null&&providerId.equals(active.providerId))return active.model;
            for(Store.Profile p:store.profiles)if(providerId.equals(p.providerId))return p.model;
        }
        return Store.presetModel(preset);
    }
    private void showProviderForm(String id){
        settings=true;base();
        Store.Provider existing=id==null?null:store.findProvider(id);
        LinearLayout bar=row();pad(bar,20,16);expand(bar,text(existing==null?"Add provider":"Provider",22,WHITE,true));bar.addView(button("Done",false,this::showSettings));root.addView(bar);
        ScrollView sv=new ScrollView(this);LinearLayout form=column();pad(form,20,12);sv.addView(form);root.addView(sv,new LinearLayout.LayoutParams(-1,0,1));
        form.addView(text("Provider",24,WHITE,true));space(form,5);
        form.addView(text("OpenAI-compatible APIs. The agent runs here; your prompts go to the configured endpoint.",14,MUTED,false));space(form,20);
        form.addView(text("Provider",14,WHITE,true));space(form,8);
        String[] providers=Store.PRESETS;final int[] choice={0};
        if(existing!=null&&Store.presetIndex(existing.preset)>=0)choice[0]=Store.presetIndex(existing.preset);
        LinearLayout presets=row();form.addView(presets);space(form,16);
        EditText url=field(form,"Base URL","https://api.example.com/v1",existing==null?Store.presetBase(providers[choice[0]]):existing.base,false);
        EditText key=field(form,"API key","Paste your provider key",existing==null?"":existing.key,true);
        if(existing!=null&&existing.keyError){form.addView(text("Stored key is unavailable. Enter it again or leave blank for a keyless endpoint.",12,RED,false));space(form,10);}
        TextView[] chips=new TextView[providers.length];
        for(int i=0;i<providers.length;i++){
            final int index=i;
            chips[i]=button(providers[i],i==choice[0],()->{
                if(choice[0]==index)return;
                choice[0]=index;
                for(int j=0;j<chips.length;j++){chips[j].setBackground(shape(j==index?GREEN:PANEL,j==index?0:LINE,10));chips[j].setTextColor(j==index?INK:WHITE);}
                url.setText(Store.presetBase(providers[index]));key.setText("");
            });
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,-2,1);p.leftMargin=i==0?0:dp(6);presets.addView(chips[i],p);chips[i].setTextSize(12);
        }
        form.addView(text("Keys are stored using Android Keystore encryption. Blank keys are for endpoints that don't require authentication.",12,MUTED,false));space(form,18);
        form.addView(button("Save provider",true,()->{
            try{
                String preset=providers[choice[0]];
                String base=Store.normalizeBase(url.getText().toString());
                String k=key.getText().toString().trim();
                Store.Provider saved;
                if(existing==null)saved=store.addProvider(preset,base,k);
                else{store.updateProvider(existing.id,preset,base,k);saved=existing;}
                hideKeyboard(key);
                Store.Profile active=store.activeProfile();
                boolean affects=active!=null&&saved.id.equals(active.providerId);
                if(affects)config=configFor(active);
                showSettings();
                if(affects){entries.clear();selectedMessage=-1;restart();}
            }catch(Exception ex){alert("Provider error",ex.getMessage());}
        }));
        space(form,12);
        TextView authStatus=text("Tests the current fields without saving them. Makes one small inference request after checking Pi's credential.",13,MUTED,false);
        TextView[] testButton=new TextView[1];
        testButton[0]=button("Test authentication",false,()->{
            if(authTesting){toast("Authentication test already running");return;}
            try{
                String preset=providers[choice[0]];
                String base=Store.normalizeBase(url.getText().toString());
                String model=testModelForProvider(existing==null?null:existing.id,preset);
                Engine.Config draft=new Engine.Config("","",preset,base,model,key.getText().toString().trim(),"",Store.DEFAULT_THINKING);
                authTesting=true;
                testButton[0].setEnabled(false);testButton[0].setText("Testing…");testButton[0].setAlpha(.6f);
                authStatus.setTextColor(MUTED);authStatus.setText("Checking "+draft.provider+" · "+draft.model+"…");
                Engine test=new Engine(this,new Engine.Listener(){
                    public void event(JSONObject e){}
                    public void status(String msg){}
                    public void failure(String msg){}
                });
                test.testAuth(draft,(message,finished,passed)->runOnUiThread(()->{
                    if(finished)authTesting=false;
                    if(isDestroyed())return;
                    authStatus.setTextColor(finished?(passed?GREEN:RED):MUTED);
                    authStatus.setText(draft.provider+" · "+draft.model+"\n"+message);
                    if(finished){testButton[0].setEnabled(true);testButton[0].setText("Test authentication");testButton[0].setAlpha(1f);}
                }));
            }catch(Exception e){authStatus.setTextColor(RED);authStatus.setText(e.getMessage());}
        });
        form.addView(testButton[0]);space(form,9);form.addView(authStatus);
    }
    private String levelLabel(String level){
        if(level.equals("xhigh"))return "X-High";
        return Character.toUpperCase(level.charAt(0))+level.substring(1);
    }
    private void showProfileEditor(String id){
        settings=true;base();
        Store.Profile existing=id==null?null:store.findProfile(id);
        Store.Profile active=store.activeProfile();
        final LinkedHashMap<String,String> grantsDraft=new LinkedHashMap<>(existing==null?Grants.defaultGrants():existing.grants);
        final LinkedHashSet<String> openAreas=new LinkedHashSet<>();
        LinearLayout bar=row();pad(bar,20,16);expand(bar,text(existing==null?"New profile":"Profile",22,WHITE,true));bar.addView(button("Done",false,this::showSettings));root.addView(bar);
        ScrollView sv=new ScrollView(this);LinearLayout form=column();pad(form,20,12);sv.addView(form);root.addView(sv,new LinearLayout.LayoutParams(-1,0,1));
        form.addView(text("Profile",24,WHITE,true));space(form,5);
        form.addView(text("Profile settings and the tools this profile may use.",14,MUTED,false));space(form,20);
        EditText name=field(form,"Name","e.g. Default",existing==null?"":existing.name,false);
        EditText prompt=area(form,"System prompt","Instructions for this profile",existing==null?Store.DEFAULT_PROMPT:existing.systemPrompt);
        form.addView(text("Provider",14,WHITE,true));space(form,8);
        final ArrayList<Store.Provider> providerList=new ArrayList<>(store.providers);
        final String[] providerChoice={store.providers.isEmpty()?null:(existing!=null?existing.providerId:(active!=null&&store.findProvider(active.providerId)!=null?active.providerId:store.providers.get(0).id))};
        final LinearLayout[] providerRows=new LinearLayout[providerList.size()];
        LinearLayout providersBox=column();form.addView(providersBox);space(form,14);
        for(int i=0;i<providerList.size();i++){
            final int idx=i;Store.Provider p=providerList.get(i);
            LinearLayout r=row();pad(r,13,10);
            LinearLayout col=column();col.addView(text(p.preset,15,WHITE,true));space(col,2);
            TextView sub=text(p.base,12,MUTED,false);sub.setMaxLines(1);sub.setEllipsize(android.text.TextUtils.TruncateAt.END);col.addView(sub);expand(r,col);
            r.setOnClickListener(v->{
                providerChoice[0]=providerList.get(idx).id;
                for(int j=0;j<providerRows.length;j++)providerRows[j].setBackground(shape(j==idx?SELECTED:PANEL,j==idx?GREEN:LINE,10));
            });
            providerRows[i]=r;r.setBackground(shape(p.id.equals(providerChoice[0])?SELECTED:PANEL,p.id.equals(providerChoice[0])?GREEN:LINE,10));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(6);providersBox.addView(r,lp);
        }
        String initialProvider=providerChoice[0];
        Store.Provider selected=initialProvider==null?null:store.findProvider(initialProvider);
        String initialModel=existing!=null?existing.model:Store.presetModel(selected==null?"Custom":selected.preset);
        EditText model=field(form,"Model ID","e.g. openai/gpt-4.1-mini",initialModel,false);
        form.addView(text("Thinking level",14,WHITE,true));space(form,8);
        final String[] thinking={existing==null?Store.DEFAULT_THINKING:Store.normalizeThinking(existing.thinking)};
        final String[] levels=Store.THINKING;
        final TextView[] thinkingChips=new TextView[levels.length];
        LinearLayout thinkingRow1=row(),thinkingRow2=row();
        form.addView(thinkingRow1);space(form,6);form.addView(thinkingRow2);
        Runnable updateThinking=()->{
            for(int j=0;j<thinkingChips.length;j++){
                boolean on=levels[j].equals(thinking[0]);
                thinkingChips[j].setBackground(shape(on?GREEN:PANEL,on?0:LINE,10));
                thinkingChips[j].setTextColor(on?INK:WHITE);
            }
        };
        for(int i=0;i<levels.length;i++){
            final int idx=i;
            TextView chip=text(levelLabel(levels[i]),12,WHITE,true);pad(chip,8,8);chip.setGravity(Gravity.CENTER);chip.setClickable(true);
            chip.setOnClickListener(v->{thinking[0]=levels[idx];updateThinking.run();});
            thinkingChips[i]=chip;
            LinearLayout target=i<4?thinkingRow1:thinkingRow2;
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);
            int pos=i<4?i:i-4;if(pos>0)lp.leftMargin=dp(6);
            target.addView(chip,lp);
        }
        updateThinking.run();space(form,22);
        form.addView(text("Tools",14,WHITE,true));space(form,4);
        form.addView(text("Turn on an area to grant its tools. Reading defaults to Allow; changing, shell, extension and MCP tools default to Ask.",13,MUTED,false));space(form,10);
        LinearLayout grantsBox=column();form.addView(grantsBox);space(form,18);
        renderGrantCards(grantsBox,grantsDraft,existing,openAreas);
        form.addView(button("Save profile",true,()->{
            try{
                String nm=Store.checkName(name.getText().toString());
                String pr=prompt.getText().toString().trim();
                String pid=providerChoice[0];
                if(pid==null||store.findProvider(pid)==null)throw new IllegalArgumentException("Choose a provider.");
                String md=Store.checkModel(model.getText().toString());
                String th=Store.normalizeThinking(thinking[0]);
                Store.Profile saved;
                if(existing==null)saved=store.addProfile(nm,pr,pid,md,th,grantsDraft);
                else{
                    boolean grantsChanged=!existing.grants.equals(grantsDraft);
                    store.updateProfile(existing.id,nm,pr,pid,md,th);
                    if(grantsChanged){
                        LinkedHashMap<String,String> changes=new LinkedHashMap<>(grantsDraft);
                        for(String oldKey:existing.grants.keySet())if(!changes.containsKey(oldKey))changes.put(oldKey,"off");
                        store.setGrants(existing.id,changes);
                    }
                    saved=existing;
                }
                hideKeyboard(name);
                if(store.activeProfileId==null||store.activeProfileId.isEmpty())store.setActiveProfile(saved.id);
                boolean isActive=saved.id.equals(store.activeProfileId);
                if(isActive)config=configFor(saved);
                showSettings();
                if(isActive){entries.clear();selectedMessage=-1;restart();}
            }catch(Exception ex){alert("Profile error",ex.getMessage());}
        }));
    }
    private void renderGrantCards(LinearLayout box,LinkedHashMap<String,String> draft,Store.Profile existing,Set<String> openAreas){
        box.removeAllViews();
        for(String area:Grants.areas()){
            List<Grants.Tool> readTools=Grants.areaTools(area,false);
            List<Grants.Tool> writeTools=Grants.areaTools(area,true);
            List<Grants.Tool> all=Grants.areaTools(area,null);
            int on=0;for(Grants.Tool t:all)if(draft.get(t.name)!=null)on++;
            boolean open=openAreas.contains(area);
            LinearLayout card=column();pad(card,15,12);card.setBackground(shape(PANEL,LINE,12));
            LinearLayout head=row();
            LinearLayout titleCol=column();
            String count=on==0?"Off":(on==all.size()?"All "+all.size()+" tools":on+" of "+all.size()+" tools");
            titleCol.addView(text((open?"▾ ":"▸ ")+area,16,WHITE,true));
            titleCol.addView(text(count,12,MUTED,false));
            titleCol.setClickable(true);
            titleCol.setOnClickListener(v->{if(!openAreas.remove(area))openAreas.add(area);renderGrantCards(box,draft,existing,openAreas);});
            expand(head,titleCol);
            for(int w=0;w<2;w++){
                final List<Grants.Tool> list=w==0?readTools:writeTools;
                if(list.isEmpty())continue;
                boolean any=false;for(Grants.Tool t:list)if(draft.get(t.name)!=null)any=true;
                LinearLayout col=column();col.setGravity(Gravity.CENTER_HORIZONTAL);
                col.addView(text(w==0?"Read":"Write",11,MUTED,false));
                Switch sw=new Switch(this);sw.setChecked(any);
                sw.setOnCheckedChangeListener((v,checked)->{
                    for(Grants.Tool t:list){
                        if(checked){if(draft.get(t.name)==null)draft.put(t.name,t.defaultLevel());}
                        else draft.remove(t.name);
                    }
                    renderGrantCards(box,draft,existing,openAreas);
                });
                col.addView(sw);
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,-2);lp.leftMargin=dp(10);head.addView(col,lp);
            }
            card.addView(head);
            if(open){
                space(card,4);
                for(Grants.Tool t:all){
                    String level=draft.get(t.name);
                    LinearLayout toolBox=column();pad(toolBox,0,8);
                    LinearLayout top=row();
                    LinearLayout desc=column();desc.addView(text(t.name,15,WHITE,true));desc.addView(text(t.description,12,MUTED,false));expand(top,desc);
                    LinearLayout seg=row();seg.setBackground(shape(BG,LINE,9));pad(seg,2,2);
                    String[] values={null,Store.GRANT_ASK,Store.GRANT_ALLOW};
                    String[] labels={"Off","Ask","Allow"};
                    for(int i=0;i<values.length;i++){
                        final String value=values[i];
                        boolean selected=value==null?level==null:value.equals(level);
                        TextView chip=text(labels[i],12,selected?INK:MUTED,true);pad(chip,9,6);chip.setGravity(Gravity.CENTER);chip.setClickable(true);
                        if(selected)chip.setBackground(shape(value==null?MUTED:value.equals(Store.GRANT_ASK)?AMBER:GREEN,0,7));
                        else chip.setBackground(shape(BG,0,7));
                        chip.setOnClickListener(v->{if(value==null)draft.remove(t.name);else draft.put(t.name,value);renderGrantCards(box,draft,existing,openAreas);});
                        seg.addView(chip);
                    }
                    top.addView(seg);
                    toolBox.addView(top);
                    if(Store.GRANT_ASK.equals(level)&&existing!=null){
                        for(Store.Rule rule:store.rulesFor(existing,t.name)){
                            LinearLayout rr=row();pad(rr,0,6);
                            TextView sentence=text("↷ "+Grants.ruleSentence(rule),12,GREEN,false);sentence.setLineSpacing(dp(1),1f);expand(rr,sentence);
                            marginLeft(rr,button("Delete",false,()->{
                                try{store.deleteRule(existing.id,rule);renderGrantCards(box,draft,existing,openAreas);}
                                catch(Exception ex){toast(ex.getMessage());}
                            }),8);
                            toolBox.addView(rr);
                        }
                    }
                    card.addView(toolBox);
                }
            }
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(8);box.addView(card,lp);
        }
    }
    private void restart(){clearGateState();generation++;if(engine!=null)engine.close();engine=null;ready=false;busy=false;starting=false;selectedMessage=-1;if(config!=null)startEngine();else setState("Not configured");}
    private void startEngine(){
        clearGateState();bootOk=false;gateReady=false;
        final int gen=++generation;starting=true;ready=false;setState("Starting engine…");
        engine=new Engine(this,new Engine.Listener(){
            public void status(String s){runOnUiThread(()->{if(gen==generation)setState(s);});}
            public void event(JSONObject e){runOnUiThread(()->{if(gen==generation)handle(e);});}
            public void failure(String s){runOnUiThread(()->{if(gen!=generation)return;ready=false;busy=false;starting=false;selectedMessage=-1;append("Error",redact(s));setState("Engine error");});}
        });
        engine.start(config);
        uiHandler.postDelayed(()->{
            if(gen==generation&&starting){
                if(engine!=null)engine.close();
                starting=false;ready=false;
                if(bootOk){setState("Gate not loaded");append("Error","The gate extension did not load, so the session did not start.");}
                else{setState("Startup timeout");append("Error","Pi-Bolt did not respond to the runtime check within 60 seconds.");}
            }
        },60000);
    }
    private void maybeReady(){
        if(!bootOk||!gateReady||ready)return;
        ready=true;starting=false;setState("Engine ready");
    }
    private static String gateAnswer(boolean allow,String reason){
        try{
            JSONObject d=new JSONObject();d.put("allow",allow);
            if(!allow&&reason!=null&&!reason.isEmpty())d.put("reason",reason);
            return d.toString();
        }catch(Exception e){return allow?"{\"allow\":true}":"{\"allow\":false}";}
    }
    private static Object plain(Object value){
        if(value==null||value==JSONObject.NULL)return null;
        if(value instanceof JSONObject){
            JSONObject o=(JSONObject)value;LinkedHashMap<String,Object> map=new LinkedHashMap<>();
            Iterator<String> keys=o.keys();
            while(keys.hasNext()){String k=keys.next();map.put(k,plain(o.opt(k)));}
            return map;
        }
        if(value instanceof JSONArray){
            JSONArray a=(JSONArray)value;ArrayList<Object> list=new ArrayList<>();
            for(int i=0;i<a.length();i++)list.add(plain(a.opt(i)));
            return list;
        }
        return value;
    }
    private void handleExtensionUi(JSONObject e){
        String method=e.optString("method");
        String id=e.optString("id");
        if(method.equals("notify")){
            if(Grants.GATE_READY.equals(e.optString("message"))){gateReady=true;maybeReady();}
            return;
        }
        if(method.equals("input")&&Grants.GATE_TAG.equals(e.optString("title"))){
            try{
                JSONObject payload=new JSONObject(e.optString("placeholder",""));
                String tool=payload.optString("tool","");
                Object raw=plain(payload.opt("args"));
                Map<?,?> rawArgs=raw instanceof Map?(Map<?,?>)raw:Collections.emptyMap();
                LinkedHashMap<String,String> canonical=Grants.canonicalArgs(rawArgs);
                LinkedHashMap<String,String> display=new LinkedHashMap<>();
                for(Map.Entry<String,String> entry:canonical.entrySet())display.put(entry.getKey(),Grants.display(entry.getValue()));
                enqueueGate(new GateRequest(id,tool,canonical,display));
            }catch(Exception ex){
                if(engine!=null)engine.respondExtension(id,gateAnswer(false,"The gate request was invalid."));
            }
            return;
        }
        if(method.equals("select")||method.equals("confirm")||method.equals("input")||method.equals("editor")){
            if(engine!=null)engine.cancelExtension(id);
        }
    }
    private void enqueueGate(GateRequest req){
        gateQueue.add(req);
        processGateQueue();
    }
    private void processGateQueue(){
        if(pendingGate!=null)return;
        while(!gateQueue.isEmpty()){
            GateRequest req=gateQueue.poll();
            Grants.Decision decision=Grants.check(store.activeProfile(),req.tool,req.canonicalArgs,sessionAllowed);
            if(Grants.ALLOW.equals(decision.action)){answerGate(req,true,null);continue;}
            if(Grants.BLOCK.equals(decision.action)){answerGate(req,false,decision.reason);continue;}
            pendingGate=req;pickingRule=false;pickedArgs.clear();
            confirmDeadline=SystemClock.uptimeMillis()+store.confirmTimeoutSeconds*1000L;
            showConfirmSheet();
            updateConfirmCountdown();
            uiHandler.removeCallbacks(confirmTickRunnable);
            uiHandler.postDelayed(confirmTickRunnable,200);
            return;
        }
    }
    private void answerGate(GateRequest req,boolean allow,String reason){
        if(engine!=null)engine.respondExtension(req.id,gateAnswer(allow,reason));
    }
    private void finishGate(boolean allow,String reason){
        GateRequest req=pendingGate;
        if(req==null)return;
        pendingGate=null;pickingRule=false;pickedArgs.clear();
        uiHandler.removeCallbacks(confirmTickRunnable);
        removeConfirmOverlay();
        answerGate(req,allow,reason);
        processGateQueue();
    }
    private void answerAlwaysRun(){
        if(pendingGate==null||pickedArgs.isEmpty())return;
        Store.Profile profile=store.activeProfile();
        if(profile==null){finishGate(false,"No agent profile is active.");return;}
        LinkedHashMap<String,String> chosen=new LinkedHashMap<>();
        for(Map.Entry<String,String> entry:pendingGate.canonicalArgs.entrySet())
            if(pickedArgs.contains(entry.getKey()))chosen.put(entry.getKey(),entry.getValue());
        try{store.addRule(profile.id,pendingGate.tool,chosen);}
        catch(Exception ex){finishGate(false,ex.getMessage()==null?"The confirmation could not be saved.":ex.getMessage());return;}
        finishGate(true,null);
    }
    private void startRulePicker(){
        if(pendingGate==null||pendingGate.canonicalArgs.isEmpty())return;
        pickingRule=true;pickedArgs.clear();rebuildConfirmSheet();
    }
    private void tickConfirm(){
        if(pendingGate==null)return;
        long remaining=confirmDeadline-SystemClock.uptimeMillis();
        if(remaining<=0){finishGate(false,"The owner did not answer, so the call was refused.");return;}
        updateConfirmCountdown();
        uiHandler.postDelayed(confirmTickRunnable,200);
    }
    private void updateConfirmCountdown(){
        if(confirmCountdown==null||pendingGate==null)return;
        long remaining=Math.max(0,confirmDeadline-SystemClock.uptimeMillis());
        long seconds=(remaining+999)/1000;
        confirmCountdown.setText("Refused in "+seconds+" s if you don't answer");
    }
    private void clearGateState(){
        uiHandler.removeCallbacks(confirmTickRunnable);
        gateQueue.clear();pendingGate=null;pickingRule=false;pickedArgs.clear();sessionAllowed.clear();
        removeConfirmOverlay();
    }
    private void removeConfirmOverlay(){
        if(confirmOverlay!=null){
            if(confirmOverlay.getParent() instanceof ViewGroup)((ViewGroup)confirmOverlay.getParent()).removeView(confirmOverlay);
            confirmOverlay=null;
        }
        confirmCountdown=null;
    }
    private void rebuildConfirmSheet(){
        if(frame!=null&&pendingGate!=null)showConfirmSheet();
    }
    private void showConfirmSheet(){
        if(frame==null||pendingGate==null)return;
        removeConfirmOverlay();
        FrameLayout dim=new FrameLayout(this);dim.setBackgroundColor(0xcc000000);dim.setClickable(true);
        ScrollView sv=new ScrollView(this);
        LinearLayout sheet=column();pad(sheet,18,18);sheet.setBackground(shape(PANEL,LINE,18));sheet.setClickable(true);
        sv.addView(sheet);
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM);
        lp.setMargins(dp(8),0,dp(8),dp(8));
        dim.addView(sv,lp);
        frame.addView(dim,new FrameLayout.LayoutParams(-1,-1));
        confirmOverlay=dim;
        if(pickingRule)buildRulePicker(sheet,pendingGate);else buildConfirmSheet(sheet,pendingGate);
    }
    private void buildConfirmSheet(LinearLayout sheet,GateRequest g){
        sheet.addView(text("Allow "+g.tool+"?",20,WHITE,true));space(sheet,4);
        sheet.addView(text("Tool · "+g.tool,12,MUTED,false));space(sheet,10);
        if(g.displayArgs.isEmpty())sheet.addView(text("No arguments.",14,MUTED,false));
        else for(Map.Entry<String,String> entry:g.displayArgs.entrySet()){
            sheet.addView(text(entry.getKey(),11,MUTED,true));space(sheet,4);
            TextView value=text(entry.getValue().isEmpty()?"(empty)":entry.getValue(),16,WHITE,false);
            value.setTypeface(Typeface.MONOSPACE);value.setTextIsSelectable(true);value.setLineSpacing(dp(2),1f);
            value.setBackground(shape(0xff21362c,0,8));pad(value,10,8);sheet.addView(value);space(sheet,8);
        }
        space(sheet,4);
        addFull(sheet,button("Once",true,()->finishGate(true,null)),6);
        LinearLayout middle=row();
        TextView forSession=button("For this session",false,()->{
            if(pendingGate!=null){sessionAllowed.add(pendingGate.tool);finishGate(true,null);}
        });
        TextView always=button("Always for…",false,()->{if(!pickingRule)startRulePicker();});
        always.setAlpha(g.canonicalArgs.isEmpty()?.45f:1f);always.setEnabled(!g.canonicalArgs.isEmpty());
        LinearLayout.LayoutParams p1=new LinearLayout.LayoutParams(0,-2,1);middle.addView(forSession,p1);
        LinearLayout.LayoutParams p2=new LinearLayout.LayoutParams(0,-2,1);p2.leftMargin=dp(6);middle.addView(always,p2);
        addFull(sheet,middle,6);
        TextView deny=button("Deny",false,()->finishGate(false,"The owner denied this call."));deny.setTextColor(RED);addFull(sheet,deny,4);
        confirmCountdown=text("",12,MUTED,false);confirmCountdown.setGravity(Gravity.CENTER);pad(confirmCountdown,0,8);sheet.addView(confirmCountdown);
    }
    private void buildRulePicker(LinearLayout sheet,GateRequest g){
        sheet.addView(text("Always for "+g.tool+"?",19,WHITE,true));space(sheet,4);
        sheet.addView(text("Tick the arguments that must match exactly. Other values will still ask.",13,MUTED,false));space(sheet,10);
        for(Map.Entry<String,String> entry:g.canonicalArgs.entrySet()){
            final String key=entry.getKey();
            CheckBox box=new CheckBox(this);
            box.setText(key+" = "+oneLine(Grants.display(entry.getValue()),100));
            box.setTextSize(14);box.setTextColor(WHITE);box.setChecked(pickedArgs.contains(key));
            box.setOnCheckedChangeListener((v,on)->{
                if(on)pickedArgs.add(key);else pickedArgs.remove(key);
                uiHandler.post(this::rebuildConfirmSheet);
            });
            sheet.addView(box);
        }
        space(sheet,6);
        String sentence=pickedArgs.isEmpty()?"Tick at least one argument.":Grants.alwaysSentence(g.tool,pickedArgs,g.canonicalArgs);
        TextView info=text(sentence,13,pickedArgs.isEmpty()?MUTED:AMBER,false);info.setLineSpacing(dp(2),1f);sheet.addView(info);space(sheet,10);
        TextView make=button("Make rule and run",true,this::answerAlwaysRun);
        if(pickedArgs.isEmpty()){make.setAlpha(.45f);make.setEnabled(false);}
        addFull(sheet,make,6);
        addFull(sheet,button("Back",false,()->{pickingRule=false;rebuildConfirmSheet();}),0);
        confirmCountdown=text("",12,MUTED,false);confirmCountdown.setGravity(Gravity.CENTER);pad(confirmCountdown,0,8);sheet.addView(confirmCountdown);
    }
    private String oneLine(String value,int max){
        if(value==null)return "";
        String line=value.replace("\n"," ").replace("\r"," ");
        return line.length()<=max?line:line.substring(0,max-1)+"…";
    }
    private void addFull(LinearLayout layout,View view,int bottom){
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.bottomMargin=dp(bottom);layout.addView(view,p);
    }
    private String redact(String s){if(s==null)return "Unknown error";return config!=null&&!config.key.isEmpty()?s.replace(config.key,"[redacted]"):s;}
    private String content(JSONObject msg){
        if(msg==null)return "";Object content=msg.opt("content");if(content instanceof String)return (String)content;
        JSONArray arr=msg.optJSONArray("content");if(arr==null)return "";StringBuilder out=new StringBuilder();for(int i=0;i<arr.length();i++){JSONObject x=arr.optJSONObject(i);if(x!=null&&"text".equals(x.optString("type"))){if(out.length()>0)out.append('\n');out.append(x.optString("text"));}}return out.toString();
    }
    private void handle(JSONObject e){
        String type=e.optString("type");
        if(type.equals("extension_ui_request")){handleExtensionUi(e);return;}
        if(type.equals("response")){
            if("boot".equals(e.optString("id"))){
                if(e.optBoolean("success")){bootOk=true;maybeReady();}
                else{starting=false;ready=false;setState("Engine check failed");append("Error",redact(e.optString("error")));}
                return;
            }
            if(!e.optBoolean("success")&&e.optString("command").equals("prompt")){busy=false;selectedMessage=-1;append("Error",redact(e.optString("error")));setState("Engine ready");}
            return;
        }
        if(type.equals("message_update")){
            JSONObject update=e.optJSONObject("assistantMessageEvent");
            if(update!=null&&update.optString("type").equals("text_delta"))delta(update.optString("delta"));
        }else if(type.equals("message_end")){
            JSONObject msg=e.optJSONObject("message");
            if(msg!=null&&msg.optString("role").equals("assistant")){
                String err=msg.optString("errorMessage","");
                String complete=content(msg);
                if(selectedMessage<0&&!complete.isEmpty())delta(complete);
                if(!err.isEmpty()){selectedMessage=-1;append("Error",redact(err));}
                selectedMessage=-1;
            }
        }else if(type.equals("tool_execution_start")){
            selectedMessage=-1;append("Tool · "+e.optString("toolName"),String.valueOf(e.opt("args")));setState("Running local tool…");
        }else if(type.equals("tool_execution_end")){
            JSONObject result=e.optJSONObject("result");String value=content(result);if(value.isEmpty())value=String.valueOf(e.opt("result"));
            append(e.optBoolean("isError")?"Error":"Tool result",redact(value));setState("Generating…");
        }else if(type.equals("agent_settled")){
            selectedMessage=-1;busy=false;setState("Engine ready");
        }
    }
    private void toast(String msg){Toast.makeText(this,msg,Toast.LENGTH_SHORT).show();}
    @Override public void onBackPressed(){
        if(pendingGate!=null){
            if(pickingRule){pickingRule=false;rebuildConfirmSheet();}
            else finishGate(false,"The owner denied this call.");
            return;
        }
        if(settings)showChat();else super.onBackPressed();
    }
    @Override protected void onDestroy(){clearGateState();generation++;if(engine!=null)engine.close();super.onDestroy();}
}
