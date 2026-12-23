package nl.fiechtor.agent;

import android.app.*;
import android.content.SharedPreferences;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import org.json.*;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class MainActivity extends Activity {
    private final int BG=0xff111415,PANEL=0xff191e20,LINE=0xff30393b,WHITE=0xffeef3f1,MUTED=0xffa0aeac,GREEN=0xffa7e9ca,INK=0xff142b21,RED=0xffffb3ae,SELECTED=0xff21362c;
    private static final String KEY_WARNING="Stored key unavailable — configure again";
    private LinearLayout root,chatList;
    private ScrollView scroll;
    private TextView status,modelLabel,send,stop,currentAssistant;
    private EditText composer;
    private SharedPreferences prefs, records;
    private Store store;
    private Engine engine;
    private Engine.Config config;
    private Quarantine quarantine;
    private String currentSessionFile="";
    private String openSessionPath=null;
    private boolean startNewSession=false;
    private boolean deleting=false;
    private int retentionDays;
    private boolean ready,busy,settings,starting,authTesting;
    private int generation;
    private int selectedMessage=-1;
    private String state="Not configured";
    private final ArrayList<Entry> entries=new ArrayList<>();
    private static class Entry{String role,text;Entry(String r,String t){role=r;text=t;}}
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        prefs=getSharedPreferences("provider",MODE_PRIVATE);
        SharedPreferences saved=getSharedPreferences("agentlab",MODE_PRIVATE);
        records=saved;
        quarantine=new Quarantine(new File(getFilesDir(),"quarantine"));
        retentionDays=saved.getInt("quarantine_retention_days",0);
        if(retentionDays>0){try{quarantine.purgeBefore(System.currentTimeMillis()-retentionDays*86400000L);}catch(IOException ignored){}}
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
        root=column();root.setBackgroundColor(BG);
        root.setOnApplyWindowInsetsListener((v,insets)->{
            int ime=0, bottom=insets.getSystemWindowInsetBottom();
            if(android.os.Build.VERSION.SDK_INT>=30) {
                android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
                ime=insets.getInsets(WindowInsets.Type.ime()).bottom;
                root.setPadding(bars.left,bars.top,bars.right,Math.max(bars.bottom,ime));
            } else root.setPadding(0,insets.getSystemWindowInsetTop(),0,bottom);
            return insets;
        });
        setContentView(root); root.requestApplyInsets();
    }
    private File profileDir(Store.Profile p){return new File(new File(getFilesDir(),"profiles"),Engine.safeId(p.id));}
    private File sessionDir(Store.Profile p){return new File(profileDir(p),"sessions");}
    private File indexFile(Store.Profile p){return new File(sessionDir(p),".index");}
    private SessionIndex indexFor(Store.Profile p){return SessionIndex.load(indexFile(p));}
    private void saveIndex(Store.Profile p,SessionIndex index){try{index.save(indexFile(p));}catch(IOException ignored){}}
    private String date(long time){return DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT).format(new Date(time));}
    private Engine.Config configFor(Store.Profile p){
        if(p==null)return null;
        Store.Provider provider=store.providerFor(p);
        if(provider==null||provider.keyError||p.model==null||p.model.isEmpty())return null;
        String resume=openSessionPath;
        if(resume==null&&!startNewSession&&currentSessionFile!=null&&!currentSessionFile.isEmpty()
            &&new File(currentSessionFile).isFile())resume=currentSessionFile;
        boolean last=false;
        if(resume==null&&!startNewSession)last=!indexFor(p).scan(sessionDir(p)).isEmpty();
        return new Engine.Config(p.id,p.name,provider.preset,provider.base,p.model,provider.key,p.systemPrompt,p.thinking,
            sessionDir(p).getPath(),resume,last);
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
        marginLeft(header,button("New",false,()->{if(deleting){toast("Wait for the deletion to finish");return;}if(busy){toast("Stop the current response first");return;}startNewSession=true;openSessionPath=null;currentSessionFile="";entries.clear();selectedMessage=-1;config=configFor(store.activeProfile());restart();showChat();}),8);
        marginLeft(header,button("Sessions",false,()->{if(deleting){toast("Wait for the deletion to finish");return;}if(busy){toast("Stop the current response first");return;}showSessions();}),8);
        marginLeft(header,button("Settings",false,()->{if(busy){toast("Stop the current response first");return;}showSettings();}),8);
        root.addView(header);
        LinearLayout runtime=row();pad(runtime,20,10);runtime.setBackgroundColor(PANEL);
        status=text(state,13,ready?GREEN:(activeKeyUnavailable()?RED:MUTED),false);expand(runtime,status);
        TextView tool=text("1 LOCAL TOOL",11,GREEN,true);runtime.addView(tool);root.addView(runtime);
        scroll=new ScrollView(this);scroll.setFillViewport(true);
        chatList=column();pad(chatList,18,16);scroll.addView(chatList);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        renderChat();
        LinearLayout bottom=column();pad(bottom,16,12);
        if(entries.isEmpty()){
            TextView quick=button("Test local tool ↗",false,()->{
                composer.setText("Call lab_receipt with label Android test and tell me the receipt.");
                if(ready&&!busy)sendPrompt(); else if(config==null)showSettings();
            }); bottom.addView(quick);space(bottom,8);
        }
        LinearLayout input=row();
        composer=new EditText(this);composer.setTextColor(WHITE);composer.setHintTextColor(MUTED);composer.setTextSize(15);composer.setHint("Message agent…");composer.setBackground(shape(PANEL,LINE,14));pad(composer,14,12);
        composer.setMinLines(1);composer.setMaxLines(5);composer.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        expand(input,composer);
        send=button("Send ↑",true,this::sendPrompt);marginLeft(input,send,8);
        stop=button("Stop",false,()->{if(engine!=null)engine.abort();setState("Stopping…");});marginLeft(input,stop,8);
        bottom.addView(input);space(bottom,6);
        bottom.addView(text("Remote inference · Local execution · Saved sessions",11,MUTED,false));
        root.addView(bottom);updateControls();
    }
    private void renderChat(){
        if(settings||chatList==null)return;
        chatList.removeAllViews();currentAssistant=null;
        if(entries.isEmpty()){
            space(chatList,30);
            TextView logo=text(">_",32,GREEN,true);logo.setTypeface(Typeface.MONOSPACE,Typeface.BOLD);chatList.addView(logo);space(chatList,12);
            chatList.addView(text("Your local agent.",29,WHITE,true));space(chatList,8);
            TextView sub=text("Connect a provider to chat with Pi-Bolt and test a tool running directly on your phone.",15,MUTED,false);sub.setLineSpacing(dp(3),1f);chatList.addView(sub);
            space(chatList,22);
            LinearLayout card=column();pad(card,16,16);card.setBackground(shape(PANEL,LINE,14));card.addView(text("lab_receipt",16,GREEN,true));space(card,6);card.addView(text("Generates a random receipt on-device. Observe the real call and result in chat.",14,MUTED,false));chatList.addView(card);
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
        if(!ready||engine==null){toast(starting?"Engine is starting":"Engine unavailable; open Settings to reconnect");return;}
        if(busy)return;
        String t=composer.getText().toString().trim();if(t.isEmpty())return;
        composer.setText("");((InputMethodManager)getSystemService(Context.INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(composer.getWindowToken(),0);
        selectedMessage=-1;busy=true;append("You",t);recordTitle(t);setState("Generating…");engine.prompt(t);
    }
    // The session file exists once the engine has booted; its title is the first prompt in it.
    private void recordTitle(String prompt){
        Store.Profile active=store.activeProfile();
        if(active==null||currentSessionFile==null||currentSessionFile.isEmpty())return;
        SessionIndex index=indexFor(active);
        index.touch(new File(currentSessionFile).getName(),prompt,System.currentTimeMillis());
        saveIndex(active,index);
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
                    if(deleting){toast("Wait for the deletion to finish");return;}
                    try{
                        store.setActiveProfile(p.id);currentSessionFile="";config=configFor(store.activeProfile());
                        entries.clear();selectedMessage=-1;showChat();restart();
                    }catch(Exception ex){toast(ex.getMessage());}
                });
                marginLeft(r,use,8);
            }
            TextView del=button("Delete",false,()->deleteProfile(p));del.setTextSize(12);marginLeft(r,del,6);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(8);form.addView(r,lp);
        }
        form.addView(button("Add profile",false,()->{if(store.providers.isEmpty()){toast("Add a provider first");return;}showProfileEditor(null);}));
        space(form,24);
        quarantineSection(form);
        space(form,24);form.addView(text("Runtime",19,WHITE,true));space(form,10);
        LinearLayout info=card();info.setClickable(false);
        info.addView(text("Pi-Bolt · arm64",15,GREEN,true));space(info,6); info.addView(text("Bundled native engine, JSON-RPC, one receipt tool. No Termux or MCP server required.",13,MUTED,false));space(info,8);
        info.addView(text(state,13,WHITE,false));form.addView(info);
        space(form,14);form.addView(button("Third-party licenses",false,()->{
            try{String notice=Engine.read(getAssets().open("engine/licenses/THIRD_PARTY_NOTICES.md"));new AlertDialog.Builder(this).setTitle("Engine licenses").setMessage(notice).setPositiveButton("Close",null).show();}
            catch(Exception e){toast("License files are included in APK assets.");}
        }));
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
        LinearLayout bar=row();pad(bar,20,16);expand(bar,text(existing==null?"New profile":"Profile",22,WHITE,true));bar.addView(button("Done",false,this::showSettings));root.addView(bar);
        ScrollView sv=new ScrollView(this);LinearLayout form=column();pad(form,20,12);sv.addView(form);root.addView(sv,new LinearLayout.LayoutParams(-1,0,1));
        form.addView(text("Profile",24,WHITE,true));space(form,5);
        form.addView(text("Profile settings. Grants and tools come in a later step.",14,MUTED,false));space(form,20);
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
        updateThinking.run();space(form,20);
        form.addView(button("Save profile",true,()->{
            try{
                String nm=Store.checkName(name.getText().toString());
                String pr=prompt.getText().toString().trim();
                String pid=providerChoice[0];
                if(pid==null||store.findProvider(pid)==null)throw new IllegalArgumentException("Choose a provider.");
                String md=Store.checkModel(model.getText().toString());
                String th=Store.normalizeThinking(thinking[0]);
                Store.Profile saved;
                if(existing==null)saved=store.addProfile(nm,pr,pid,md,th);
                else{store.updateProfile(existing.id,nm,pr,pid,md,th);saved=existing;}
                hideKeyboard(name);
                if(store.activeProfileId==null||store.activeProfileId.isEmpty())store.setActiveProfile(saved.id);
                boolean isActive=saved.id.equals(store.activeProfileId);
                if(isActive)config=configFor(saved);
                showSettings();
                if(isActive){entries.clear();selectedMessage=-1;restart();}
            }catch(Exception ex){alert("Profile error",ex.getMessage());}
        }));
    }
    private void loadHistory(JSONArray messages){
        if(messages==null||busy)return;
        ArrayList<Entry> loaded=new ArrayList<>();
        for(int i=0;i<messages.length();i++){
            JSONObject m=messages.optJSONObject(i);if(m==null)continue;
            String role=m.optString("role");
            if("user".equals(role))loaded.add(new Entry("You",content(m)));
            else if("assistant".equals(role)){
                String text=content(m);
                if(!text.isEmpty())loaded.add(new Entry("Assistant",text));
                JSONArray blocks=m.optJSONArray("content");
                if(blocks!=null)for(int j=0;j<blocks.length();j++){
                    JSONObject block=blocks.optJSONObject(j);
                    if(block!=null&&"toolCall".equals(block.optString("type")))loaded.add(new Entry("Tool · "+block.optString("name"),String.valueOf(block.opt("arguments"))));
                }
            }else if("toolResult".equals(role))loaded.add(new Entry(m.optBoolean("isError")?"Error":"Tool result",content(m)));
        }
        if(loaded.isEmpty())return;
        entries.addAll(0,loaded);
        selectedMessage=-1;
        if(!settings)renderChat();
    }
    private void confirm(String title,String message,Runnable action){
        new AlertDialog.Builder(this).setTitle(title).setMessage(message).setNegativeButton("Cancel",null)
            .setPositiveButton("Delete",(dialog,which)->action.run()).show();
    }
    private void showSessions(){
        settings=true;base();
        LinearLayout bar=row();pad(bar,20,16);expand(bar,text("Sessions",22,WHITE,true));bar.addView(button("Done",false,this::showChat));root.addView(bar);
        ScrollView sv=new ScrollView(this);LinearLayout form=column();pad(form,20,12);sv.addView(form);root.addView(sv,new LinearLayout.LayoutParams(-1,0,1));
        Store.Profile active=store.activeProfile();
        if(active==null){form.addView(text("Add a profile first.",14,MUTED,false));return;}
        form.addView(text(active.name,24,WHITE,true));space(form,5);
        form.addView(text("All sessions are saved. A resumed session uses the profile's current settings.",14,MUTED,false));space(form,16);
        form.addView(button("New session",true,()->{
            if(deleting){toast("Wait for the deletion to finish");return;}
            startNewSession=true;openSessionPath=null;currentSessionFile="";entries.clear();selectedMessage=-1;config=configFor(active);restart();showChat();
        }));space(form,16);
        List<SessionIndex.Session> sessions=indexFor(active).scan(sessionDir(active));
        if(sessions.isEmpty()){form.addView(text("No saved sessions yet.",14,MUTED,false));space(form,10);return;}
        for(SessionIndex.Session session:sessions){
            boolean current=session.file.getPath().equals(currentSessionFile);
            LinearLayout r=column();pad(r,14,11);r.setBackground(shape(PANEL,LINE,10));
            r.addView(text(session.displayTitle(),15,WHITE,true));space(r,3);
            r.addView(text(date(session.lastUsed)+(current?" · Open now":""),12,current?GREEN:MUTED,false));space(r,8);
            LinearLayout actions=row();
            actions.addView(button("Open",false,()->{
                if(deleting){toast("Wait for the deletion to finish");return;}
                openSessionPath=session.file.getPath();startNewSession=false;currentSessionFile=session.file.getPath();entries.clear();selectedMessage=-1;config=configFor(active);restart();showChat();
            }));
            marginLeft(actions,button("Delete",false,()->deleteSession(active,session,current)),6);
            r.addView(actions);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(8);form.addView(r,lp);
        }
    }
    private void deleteSession(Store.Profile profile,SessionIndex.Session session,boolean current){
        if(starting){toast("Wait for the engine to start");return;}
        confirm("Delete session?","\""+session.displayTitle()+"\" moves to quarantine. No agent can read it.",()->{
            Runnable work=()->{
                try{
                    Map<String,String> extra=new LinkedHashMap<>();
                    extra.put("profileId",profile.id);extra.put("title",session.title);
                    extra.put("lastUsed",Long.toString(session.lastUsed));
                    quarantine.put(session.file,Quarantine.KIND_SESSION,session.displayTitle(),extra);
                    SessionIndex index=indexFor(profile);index.forget(session.file.getName());saveIndex(profile,index);
                }catch(IOException ex){
                    alert("Delete error",ex.getMessage());
                    // The engine was closed for the move; bring it back rather than leaving it dead.
                    if(current){currentSessionFile="";config=configFor(profile);restart();}
                    showSessions();
                    return;
                }
                if(current){entries.clear();selectedMessage=-1;currentSessionFile="";startNewSession=true;config=configFor(profile);restart();}
                showSessions();
            };
            if(current)closeEngineThen(work);else work.run();
        });
    }
    private void deleteProfile(Store.Profile profile){
        confirm("Delete profile?","\""+profile.name+"\" and its sessions move to quarantine. No agent can read it.",()->{
            boolean active=profile.id.equals(store.activeProfileId);
            Runnable work=()->{
                Quarantine.Item item=null;
                try{
                    Map<String,String> extra=new LinkedHashMap<>();
                    extra.put("profileId",profile.id);extra.put("name",profile.name);extra.put("prompt",profile.systemPrompt);
                    extra.put("provider",profile.providerId);extra.put("model",profile.model);extra.put("thinking",profile.thinking);
                    // A profile that was never opened has no directory yet; the entry must still be restorable.
                    item=quarantine.put(profileDir(profile),Quarantine.KIND_PROFILE,profile.name,extra);
                    store.removeProfile(profile.id);
                }catch(Exception ex){
                    if(item!=null){try{quarantine.restore(item);}catch(IOException ignored){}}
                    alert("Delete error",ex.getMessage());
                    if(active){config=configFor(profile);restart();}
                    return;
                }
                if(active){entries.clear();selectedMessage=-1;currentSessionFile="";config=store.activeProfile()==null?null:configFor(store.activeProfile());restart();}
                showSettings();
            };
            if(active)closeEngineThen(work);else work.run();
        });
    }
    // Closing waits for the engine process, so the files are moved only after it has exited, off the UI thread.
    // User actions that would start an engine are ignored until the deferred work has run.
    private void closeEngineThen(Runnable next){
        final Engine old=engine;engine=null;ready=false;busy=false;starting=false;generation++;deleting=true;
        Runnable finish=()->{try{next.run();}finally{deleting=false;}};
        if(old==null){finish.run();return;}
        new Thread(()->{old.closeAndWait();runOnUiThread(finish);},"close-engine").start();
    }
    private void quarantineSection(LinearLayout form){
        form.addView(heading("Quarantine"));
        LinearLayout info=card();info.setClickable(false);
        info.addView(text(Quarantine.formatSize(quarantine.size())+" held",15,WHITE,true));space(info,4);
        info.addView(text("Deleted profiles and sessions. No agent can read them. Kept "+(retentionDays==0?"forever":"for "+retentionDays+" days")+".",12,MUTED,false));
        form.addView(info);space(form,8);
        LinearLayout retention=row();
        int[] options={0,30,90,365};
        for(int i=0;i<options.length;i++){
            final int days=options[i];
            TextView chip=button(days==0?"Forever":days+" days",days==retentionDays,()->{
                retentionDays=days;records.edit().putInt("quarantine_retention_days",days).apply();
                if(days>0){try{quarantine.purgeBefore(System.currentTimeMillis()-days*86400000L);}catch(IOException ignored){}}
                showSettings();
            });
            chip.setTextSize(12);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);if(i>0)lp.leftMargin=dp(6);
            retention.addView(chip,lp);
        }
        form.addView(retention);space(form,10);
        List<Quarantine.Item> items=quarantine.list();
        if(items.isEmpty()){form.addView(text("Nothing deleted yet.",14,MUTED,false));space(form,10);return;}
        for(Quarantine.Item item:items){
            LinearLayout r=column();pad(r,14,11);r.setBackground(shape(PANEL,LINE,10));
            r.addView(text(item.label.isEmpty()?"Untitled":item.label,15,WHITE,true));space(r,3);
            r.addView(text((Quarantine.KIND_PROFILE.equals(item.kind)?"Profile":"Session")+" · "+date(item.time),12,MUTED,false));space(r,8);
            LinearLayout actions=row();
            actions.addView(button("Restore",false,()->restore(item)));
            marginLeft(actions,button("Delete forever",false,()->{
                try{quarantine.purge(item);showSettings();}catch(IOException ex){alert("Delete error",ex.getMessage());}
            }),6);
            r.addView(actions);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(8);form.addView(r,lp);
        }
        space(form,14);
    }
    private void restore(Quarantine.Item item){
        if(Quarantine.KIND_PROFILE.equals(item.kind))restoreProfile(item);
        else restoreSession(item);
    }
    private void restoreProfile(Quarantine.Item item){
        String id=item.extra("profileId"), provider=item.extra("provider");
        if(store.findProfile(id)!=null){alert("Restore error","That profile record still exists.");return;}
        if(store.findProvider(provider)==null){alert("Restore error","Its provider no longer exists. Add the provider first.");return;}
        try{
            quarantine.restore(item);
            try{
                store.restoreProfile(id,item.extra("name"),item.extra("prompt"),provider,item.extra("model"),item.extra("thinking"));
            }catch(Exception ex){
                // Put the files back so a failed record write does not orphan them.
                try{quarantine.put(new File(item.originalPath),Quarantine.KIND_PROFILE,item.label,item.extras());}catch(IOException ignored){}
                alert("Restore error",ex.getMessage());showSettings();return;
            }
            Store.Profile active=store.activeProfile();
            if(active!=null&&active.id.equals(id)&&(config==null||engine==null)){
                currentSessionFile="";config=configFor(active);restart();
            }
            showSettings();
        }catch(IOException ex){alert("Restore error",ex.getMessage());}
    }
    private void restoreSession(Quarantine.Item item){
        Store.Profile profile=store.findProfile(item.extra("profileId"));
        if(profile==null){alert("Restore error","The profile of this session no longer exists. Restore the profile first.");return;}
        try{
            quarantine.restore(item);
            SessionIndex index=indexFor(profile);
            long lastUsed=item.time;
            try{lastUsed=Long.parseLong(item.extra("lastUsed"));}catch(NumberFormatException ignored){}
            index.restoreAt(new File(item.originalPath).getName(),item.extra("title"),lastUsed);
            saveIndex(profile,index);
            showSettings();
        }catch(IOException ex){alert("Restore error",ex.getMessage());}
    }
    private void restart(){
        if(deleting)return;
        openSessionPath=null;startNewSession=false;generation++;if(engine!=null)engine.close();engine=null;ready=false;busy=false;starting=false;selectedMessage=-1;if(config!=null)startEngine();else setState("Not configured");}
    private void startEngine(){
        final int gen=++generation;starting=true;ready=false;setState("Starting engine…");
        engine=new Engine(this,new Engine.Listener(){
            public void status(String s){runOnUiThread(()->{if(gen==generation)setState(s);});}
            public void event(JSONObject e){runOnUiThread(()->{if(gen==generation)handle(e);});}
            public void failure(String s){runOnUiThread(()->{if(gen!=generation)return;ready=false;busy=false;starting=false;selectedMessage=-1;append("Error",redact(s));setState("Engine error");});}
        });
        engine.start(config);
        new android.os.Handler(getMainLooper()).postDelayed(()->{if(gen==generation&&starting){engine.close();starting=false;ready=false;setState("Startup timeout");append("Error","Pi-Bolt did not respond to the runtime check within 60 seconds.");}},60000);
    }
    private String redact(String s){if(s==null)return "Unknown error";return config!=null&&!config.key.isEmpty()?s.replace(config.key,"[redacted]"):s;}
    private String content(JSONObject msg){
        if(msg==null)return "";Object content=msg.opt("content");if(content instanceof String)return (String)content;
        JSONArray arr=msg.optJSONArray("content");if(arr==null)return "";StringBuilder out=new StringBuilder();for(int i=0;i<arr.length();i++){JSONObject x=arr.optJSONObject(i);if(x!=null&&"text".equals(x.optString("type"))){if(out.length()>0)out.append('\n');out.append(x.optString("text"));}}return out.toString();
    }
    private void handle(JSONObject e){
        String type=e.optString("type");
        if(type.equals("response")){
            String id=e.optString("id");
            if("history".equals(id)){
                JSONObject data=e.optJSONObject("data");
                if(e.optBoolean("success")&&data!=null)loadHistory(data.optJSONArray("messages"));
                return;
            }
            if("boot".equals(id)){
                starting=false;ready=e.optBoolean("success");
                JSONObject data=e.optJSONObject("data");
                if(data!=null)currentSessionFile=data.optString("sessionFile","");
                setState(ready?"Engine ready":"Engine check failed");if(!ready)append("Error",redact(e.optString("error")));return;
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
    @Override public void onBackPressed(){if(settings)showChat();else super.onBackPressed();}
    @Override protected void onDestroy(){generation++;if(engine!=null)engine.close();super.onDestroy();}
}
