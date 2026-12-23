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
import java.net.URI;
import java.util.ArrayList;

public class MainActivity extends Activity {
    private final int BG=0xff111415,PANEL=0xff191e20,LINE=0xff30393b,WHITE=0xffeef3f1,MUTED=0xffa0aeac,GREEN=0xffa7e9ca,INK=0xff142b21,RED=0xffffb3ae;
    private LinearLayout root,chatList;
    private ScrollView scroll;
    private TextView status,modelLabel,send,stop,currentAssistant;
    private EditText composer;
    private SharedPreferences prefs;
    private Engine engine;
    private Engine.Config config;
    private boolean ready,busy,settings,starting,authTesting;
    private int generation;
    private int selectedMessage=-1;
    private String state="Not configured";
    private final ArrayList<Entry> entries=new ArrayList<>();
    private static class Entry{String role,text;Entry(String r,String t){role=r;text=t;}}
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        prefs=getSharedPreferences("provider",MODE_PRIVATE);
        try{
            if(prefs.getBoolean("configured",false)){
                config=new Engine.Config(prefs.getString("provider","OpenRouter"),prefs.getString("base",""),prefs.getString("model",""),new SecretStore().load(prefs));
            }
        }catch(Exception e){state="Stored key unavailable — configure again";}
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
    private void showChat(){
        settings=false;base();
        LinearLayout header=row();pad(header,20,16);
        LinearLayout name=column();
        name.addView(text("Agent Lab",23,WHITE,true));
        modelLabel=text(config==null?"Pi-Bolt · No provider": "Pi-Bolt · "+config.model,12,MUTED,false);modelLabel.setMaxLines(1);modelLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);name.addView(modelLabel);
        expand(header,name);
        marginLeft(header,button("New",false,()->{if(busy){toast("Stop the current response first");return;}entries.clear();selectedMessage=-1;restart();showChat();}),8);
        marginLeft(header,button("Settings",false,()->{if(busy){toast("Stop the current response first");return;}showSettings();}),8);
        root.addView(header);
        LinearLayout runtime=row();pad(runtime,20,10);runtime.setBackgroundColor(PANEL);
        status=text(state,13,ready?GREEN:MUTED,false);expand(runtime,status);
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
        card.setBackground(shape(user?0xff21362c:PANEL,user?0:LINE,12));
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
    private void setState(String s){state=s;if(!settings&&status!=null){status.setText(s);status.setTextColor(ready?GREEN:MUTED);}updateControls();}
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
    private void showSettings(){
        settings=true;base();LinearLayout bar=row();pad(bar,20,16);expand(bar,text("Provider settings",22,WHITE,true));bar.addView(button("Done",false,this::showChat));root.addView(bar);
        ScrollView sv=new ScrollView(this);LinearLayout form=column();pad(form,20,12);sv.addView(form);root.addView(sv,new LinearLayout.LayoutParams(-1,0,1));
        form.addView(text("Inference",24,WHITE,true));space(form,5);form.addView(text("OpenAI-compatible APIs. The agent runs here; your prompts go to the configured endpoint.",14,MUTED,false));space(form,20);
        form.addView(text("Provider",14,WHITE,true));space(form,8);
        String[] providers={"OpenRouter","OpenCode Go","Custom"};final int[] choice={0};
        if(config!=null)for(int i=0;i<providers.length;i++)if(providers[i].equals(config.provider))choice[0]=i;
        LinearLayout presets=row();form.addView(presets);space(form,16);
        EditText url=field(form,"Base URL","https://api.example.com/v1",config==null?"https://openrouter.ai/api/v1":config.base,false);
        EditText model=field(form,"Model ID","e.g. openai/gpt-4.1-mini",config==null?"openai/gpt-4.1-mini":config.model,false);
        EditText key=field(form,"API key","Paste your provider key",config==null?"":config.key,true);
        TextView[] chips=new TextView[3];
        for(int i=0;i<providers.length;i++){
            final int index=i;
            chips[i]=button(providers[i],i==choice[0],()->{
                if(choice[0]==index)return;
                choice[0]=index;
                for(int j=0;j<chips.length;j++){chips[j].setBackground(shape(j==index?GREEN:PANEL,j==index?0:LINE,10));chips[j].setTextColor(j==index?INK:WHITE);}
                if(index==0){url.setText("https://openrouter.ai/api/v1");model.setText("openai/gpt-4.1-mini");}
                if(index==1){url.setText("https://opencode.ai/inference/go/openai/v1");model.setText("kimi-k3");}
                if(index==2){url.setText("");model.setText("");}
                key.setText("");
            });
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,-2,1);p.leftMargin=i==0?0:dp(6);presets.addView(chips[i],p);chips[i].setTextSize(12);
        }
        form.addView(text("Keys are stored using Android Keystore encryption. Blank keys are for endpoints that don't require authentication.",12,MUTED,false));space(form,18);
        form.addView(button("Save & start engine",true,()->{
            try{
                Engine.Config draft=readConfig(providers[choice[0]],url,model,key);
                String b=draft.base,m=draft.model,k=draft.key;
                SharedPreferences.Editor ed=prefs.edit().putString("provider",providers[choice[0]]).putString("base",b).putString("model",m).putBoolean("configured",true);
                new SecretStore().save(ed,k);if(!ed.commit())throw new IllegalStateException("Could not save settings");
                config=new Engine.Config(providers[choice[0]],b,m,k);entries.clear();selectedMessage=-1;
                ((InputMethodManager)getSystemService(Context.INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(key.getWindowToken(),0);
                showChat();restart();
            }catch(Exception ex){new AlertDialog.Builder(this).setTitle("Configuration error").setMessage(ex.getMessage()).setPositiveButton("OK",null).show();}
        }));
        space(form,12);
        TextView authStatus=text("Tests the current fields without saving them. Makes one small inference request after checking Pi's credential.",13,MUTED,false);
        TextView[] testButton=new TextView[1];
        testButton[0]=button("Test authentication",false,()->{
            if(authTesting){toast("Authentication test already running");return;}
            try{
                Engine.Config draft=readConfig(providers[choice[0]],url,model,key);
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
        space(form,24);form.addView(text("Runtime",19,WHITE,true));space(form,10);
        LinearLayout info=column();pad(info,15,14);info.setBackground(shape(PANEL,LINE,12));
        info.addView(text("Pi-Bolt · arm64",15,GREEN,true));space(info,6); info.addView(text("Bundled native engine, JSON-RPC, one receipt tool. No Termux or MCP server required.",13,MUTED,false));space(info,8);
        info.addView(text(state,13,WHITE,false));form.addView(info);
        space(form,14);form.addView(button("Third-party licenses",false,()->{
            try{String notice=Engine.read(getAssets().open("engine/licenses/THIRD_PARTY_NOTICES.md"));new AlertDialog.Builder(this).setTitle("Engine licenses").setMessage(notice).setPositiveButton("Close",null).show();}
            catch(Exception e){toast("License files are included in APK assets.");}
        }));
    }
    private Engine.Config readConfig(String provider,EditText url,EditText model,EditText key) throws Exception {
        String b=url.getText().toString().trim().replaceAll("/+$",""),m=model.getText().toString().trim(),k=key.getText().toString().trim();
        URI u=new URI(b);
        if(!"https".equalsIgnoreCase(u.getScheme())||u.getHost()==null||u.getUserInfo()!=null||u.getQuery()!=null||u.getFragment()!=null)
            throw new IllegalArgumentException("Enter an HTTPS base URL without query parameters.");
        if(m.isEmpty()||m.length()>180||m.indexOf('\n')>=0)throw new IllegalArgumentException("Enter a valid model ID.");
        return new Engine.Config(provider,b,m,k);
    }
    private void restart(){generation++;if(engine!=null)engine.close();engine=null;ready=false;busy=false;starting=false;selectedMessage=-1;if(config!=null)startEngine();else setState("Not configured");}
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
            if("boot".equals(e.optString("id"))){starting=false;ready=e.optBoolean("success");setState(ready?"Engine ready":"Engine check failed");if(!ready)append("Error",redact(e.optString("error")));return;}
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
