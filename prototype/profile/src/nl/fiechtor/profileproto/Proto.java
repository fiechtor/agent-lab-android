package nl.fiechtor.profileproto;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.view.*;
import android.widget.*;
import java.util.*;

// PROTOTYPE (issue #16). Throwaway: nothing is stored, nothing is executed.
// Three variants of the profile editor, confirmation prompt and proposal approval,
// switched with the bar at the bottom. All three share one in-memory profile.
public class Proto extends Activity {
    static final int BG=0xff111415,PANEL=0xff191e20,LINE=0xff30393b,WHITE=0xffeef3f1,MUTED=0xffa0aeac,
        GREEN=0xffa7e9ca,INK=0xff142b21,RED=0xffffb3ae,AMBER=0xffffd58a;
    static final int OFF=0,ASK=1,ALLOW=2;
    static final String[] LEVEL={"Off","Ask","Allow"};
    static final String[] NAMES={"A · One long page","B · Drill down","C · By trust level"};

    static class Tool{String area,name,what;boolean write;int grant;
        Tool(String a,String n,String w,boolean wr,int g){area=a;name=n;what=w;write=wr;grant=g;}}
    static class Rule{String tool;LinkedHashMap<String,String> args;Rule(String t,LinkedHashMap<String,String> a){tool=t;args=a;}}
    static class Call{String tool;LinkedHashMap<String,String> args=new LinkedHashMap<>();boolean guard;
        Call(String t,boolean g,String... kv){tool=t;guard=g;for(int i=0;i<kv.length;i+=2)args.put(kv[i],kv[i+1]);}}
    static class Change{String group,title,before,after;boolean on=true;Runnable apply;
        Change(String g,String t,String b,String a,Runnable r){group=g;title=t;before=b;after=a;apply=r;}}

    final ArrayList<Tool> tools=new ArrayList<>();
    final ArrayList<Rule> rules=new ArrayList<>();
    final ArrayList<String> log=new ArrayList<>();
    final Set<String> open=new HashSet<>();
    final Set<String> session=new HashSet<>();
    final Handler handler=new Handler();
    int variant=0,left;
    String page="";           // variant B sub-screen
    Call pending;             // confirmation on screen
    boolean picking,proposing;
    final Set<String> picked=new LinkedHashSet<>();
    ArrayList<Change> changes;
    String prompt="You manage my messages and calendar. Be brief.";
    FrameLayout stage;
    int scrollY;

    void reset(){
        tools.clear();rules.clear();log.clear();open.clear();session.clear();
        page="";pending=null;proposing=false;picking=false;handler.removeCallbacksAndMessages(null);
        prompt="You manage my messages and calendar. Be brief.";
        t("Your files","browse_files","List folders",false,ALLOW);
        t("Your files","read_file","Read a file",false,ALLOW);
        t("Your files","search_files","Search files",false,ALLOW);
        t("Your files","write_file","Create or overwrite a file",true,OFF);
        t("Your files","create_directory","Make a folder",true,OFF);
        t("Your files","move_file","Move or rename",true,OFF);
        t("Your files","delete_file","Delete a file",true,OFF);
        t("Notifications","list_notifications","Read all apps' notifications",false,ALLOW);
        t("Notifications","list_repliable_notifications","List those you can reply to",false,ALLOW);
        t("Notifications","reply_to_notification","Reply from a notification",true,ASK);
        t("Notifications","dismiss_notification","Dismiss",true,OFF);
        t("Notifications","invoke_notification_action","Press a notification button",true,OFF);
        t("SMS","read_messages","Read text messages",false,ALLOW);
        t("SMS","send_sms","Send a text message",true,ASK);
        t("Calendar","list_events","Read events",false,OFF);
        t("Calendar","create_event","Add an event",true,OFF);
        t("Calendar","delete_event","Delete an event",true,OFF);
        t("Home Assistant","GetLiveContext","MCP · state of devices",true,ASK);
        t("Home Assistant","HassTurnOn","MCP · turn a device on",true,OFF);
        t("Home Assistant","HassTurnOff","MCP · turn a device off",true,OFF);
        t("Extensions","lab_receipt","lab extension",true,OFF);
        t("Shell","bash","Run any command",true,OFF);
        rules.add(new Rule("reply_to_notification",map("app","Signal","conversation","Family")));
        rules.add(new Rule("send_sms",map("to","+31 6 1234 5678")));
    }
    void t(String a,String n,String w,boolean wr,int g){tools.add(new Tool(a,n,w,wr,g));}
    static LinkedHashMap<String,String> map(String... kv){LinkedHashMap<String,String> m=new LinkedHashMap<>();for(int i=0;i<kv.length;i+=2)m.put(kv[i],kv[i+1]);return m;}
    Tool tool(String n){for(Tool t:tools)if(t.name.equals(n))return t;return null;}
    List<String> areas(){LinkedHashSet<String> s=new LinkedHashSet<>();for(Tool t:tools)s.add(t.area);return new ArrayList<>(s);}
    List<Tool> in(String area,Boolean write){ArrayList<Tool> l=new ArrayList<>();for(Tool t:tools)if(t.area.equals(area)&&(write==null||t.write==write))l.add(t);return l;}
    int on(List<Tool> l){int n=0;for(Tool t:l)if(t.grant!=OFF)n++;return n;}
    boolean split(String area){return !area.equals("Home Assistant")&&!area.equals("Extensions")&&!area.equals("Shell");}

    @Override public void onCreate(Bundle b){super.onCreate(b);reset();render();}
    @Override public void onBackPressed(){
        if(pending!=null)answer("Deny");else if(proposing){proposing=false;render();}
        else if(!page.isEmpty()){page=page.startsWith("area:")?"tools":"";render();}else super.onBackPressed();
    }

    // ---------- view helpers ----------
    int dp(float d){return (int)(d*getResources().getDisplayMetrics().density+.5f);}
    GradientDrawable shape(int color,int border,int radius){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));if(border!=0)d.setStroke(dp(1),border);return d;}
    LinearLayout column(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    LinearLayout row(){LinearLayout l=new LinearLayout(this);l.setGravity(Gravity.CENTER_VERTICAL);return l;}
    TextView text(String v,int size,int color,boolean bold){TextView t=new TextView(this);t.setText(v);t.setTextSize(size);t.setTextColor(color);if(bold)t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);return t;}
    void pad(View v,int x,int y){v.setPadding(dp(x),dp(y),dp(x),dp(y));}
    void gap(LinearLayout l,int n){l.addView(new View(this),new LinearLayout.LayoutParams(1,dp(n)));}
    void add(LinearLayout l,View v,int bottom){LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.bottomMargin=dp(bottom);l.addView(v,p);}
    void expand(LinearLayout r,View v){r.addView(v,new LinearLayout.LayoutParams(0,-2,1));}
    void side(LinearLayout r,View v){LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-2,-2);p.leftMargin=dp(8);r.addView(v,p);}
    TextView button(String s,int fill,int color,Runnable action){
        TextView t=text(s,14,color,true);t.setBackground(shape(fill,fill==PANEL?LINE:0,10));pad(t,14,11);t.setGravity(Gravity.CENTER);t.setOnClickListener(v->action.run());return t;}
    TextView button(String s,boolean primary,Runnable action){return button(s,primary?GREEN:PANEL,primary?INK:WHITE,action);}
    TextView heading(String s){TextView t=text(s.toUpperCase(Locale.ROOT),11,MUTED,true);t.setLetterSpacing(.08f);pad(t,2,10);return t;}
    LinearLayout card(){LinearLayout c=column();pad(c,14,12);c.setBackground(shape(PANEL,LINE,14));return c;}
    LinearLayout pair(String title,String sub,View end){
        LinearLayout r=row();pad(r,0,8);LinearLayout c=column();c.addView(text(title,15,WHITE,false));
        if(sub!=null)c.addView(text(sub,12,MUTED,false));expand(r,c);if(end!=null)side(r,end);return r;}
    Switch toggle(boolean checked,java.util.function.Consumer<Boolean> change){
        Switch s=new Switch(this);s.setChecked(checked);s.setOnCheckedChangeListener((v,c)->change.accept(c));return s;}
    LinearLayout segmented(Tool t){
        LinearLayout r=row();r.setBackground(shape(BG,LINE,9));pad(r,2,2);
        for(int i=0;i<3;i++){final int level=i;TextView s=text(LEVEL[i],12,t.grant==i?INK:MUTED,true);pad(s,9,6);
            if(t.grant==i)s.setBackground(shape(i==OFF?MUTED:i==ASK?AMBER:GREEN,0,7));
            s.setOnClickListener(v->grant(t,level));r.addView(s);}
        return r;}
    static String sentence(Rule r){StringBuilder b=new StringBuilder();for(Map.Entry<String,String> e:r.args.entrySet())b.append(b.length()==0?"":" and ").append(e.getKey()).append(" is “").append(e.getValue()).append("”");return b.toString();}
    LinearLayout ruleRow(Rule r,boolean withTool){
        LinearLayout l=row();pad(l,0,6);expand(l,text("↷ "+(withTool?r.tool+"\n":"")+"Runs without asking when "+sentence(r),12,GREEN,false));
        side(l,button("Delete",false,()->{rules.remove(r);note("Rule deleted: "+r.tool);}));return l;}

    void note(String s){log.add(0,s);render();}
    void grant(Tool t,int level){
        if(t.name.equals("bash")&&t.grant==OFF&&level!=OFF){
            dialog("This profile becomes fully trusted",
                "With a shell it can reach your provider key, every other profile's data and all your files, whatever its other grants say. The command guard catches mistakes; it does not stop a determined agent.",
                "Grant bash",()->{t.grant=level;note("bash → "+LEVEL[level]+" (warned)");});return;}
        t.grant=level;note(t.name+" → "+LEVEL[level]);
    }
    void area(String a,Boolean write,boolean on){
        for(Tool t:in(a,write))if(!on)t.grant=OFF;else if(t.grant==OFF)t.grant=t.write?ASK:ALLOW;
        note(a+(write==null?"":write?" write":" read")+(on?" on":" off"));
    }
    void dialog(String title,String body,String yes,Runnable go){
        new android.app.AlertDialog.Builder(this).setTitle(title).setMessage(body).setNegativeButton("Cancel",(d,w)->render()).setPositiveButton(yes,(d,w)->go.run()).setOnCancelListener(d->render()).show();}

    // ---------- frame and switcher ----------
    void render(){
        if(stage!=null){View s=stage.findViewWithTag("scroll");if(s!=null)scrollY=s.getScrollY();}
        LinearLayout root=column();root.setBackgroundColor(BG);
        root.setOnApplyWindowInsetsListener((v,in)->{android.graphics.Insets b=in.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());v.setPadding(b.left,b.top,b.right,b.bottom);return in;});
        stage=new FrameLayout(this);root.addView(stage,new LinearLayout.LayoutParams(-1,0,1));
        if(proposing)proposal();else if(variant==0)pageA();else if(variant==1)pageB();else pageC();
        if(pending!=null&&variant!=2)confirmOverlay();
        root.addView(switcher());setContentView(root);root.requestApplyInsets();
    }
    LinearLayout switcher(){
        LinearLayout bar=column();pad(bar,10,8);bar.setBackground(shape(0xff3b2d5c,0,0));
        LinearLayout top=row();top.addView(button("◀",false,()->pick(variant+2)));
        TextView n=text(NAMES[variant],15,WHITE,true);n.setGravity(Gravity.CENTER);expand(top,n);top.addView(button("▶",false,()->pick(variant+1)));bar.addView(top);gap(bar,6);
        LinearLayout r=row();
        String[] l={"SMS call","Guard hit","Proposal","Log","Reset"};
        Runnable[] a={this::smsCall,this::guardHit,this::propose,()->new android.app.AlertDialog.Builder(this).setTitle("What happened").setMessage(state()).show(),()->{reset();render();}};
        for(int i=0;i<l.length;i++){TextView b=button(l[i],false,a[i]);b.setTextSize(11);pad(b,4,8);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,-2,1);p.leftMargin=i==0?0:dp(4);r.addView(b,p);}
        bar.addView(r);return bar;
    }
    void pick(int v){variant=v%3;page="";scrollY=0;stage=null;render();}
    String state(){
        StringBuilder b=new StringBuilder();for(String s:log)b.append(s).append('\n');
        b.append("\nGrants\n");for(Tool t:tools)if(t.grant!=OFF)b.append(t.name).append(": ").append(LEVEL[t.grant]).append('\n');
        b.append("\nRules\n");for(Rule r:rules)b.append(r.tool).append(": ").append(sentence(r)).append('\n');return b.toString();}
    LinearLayout scroller(){
        ScrollView s=new ScrollView(this);s.setTag("scroll");LinearLayout c=column();pad(c,16,14);s.addView(c);stage.addView(s);
        final int y=scrollY;s.post(()->s.scrollTo(0,y));return c;}
    void title(LinearLayout c,String t,String sub){c.addView(text(t,23,WHITE,true));c.addView(text(sub,12,MUTED,false));gap(c,10);}
    static final String[][] SETTINGS={{"Name","Messenger"},{"System prompt",null},{"Model","OpenRouter · claude-sonnet"},{"Thinking","Medium"},{"Opens in","Voice"},{"Skills","2 selected"},{"Extensions","None"},{"MCP servers","Home Assistant"}};
    void settings(LinearLayout into){for(String[] s:SETTINGS)into.addView(pair(s[0],s[1]==null?prompt:s[1],text("›",20,MUTED,false)));}

    // ---------- A: one long page, switches inline ----------
    void pageA(){
        LinearLayout c=scroller();title(c,"Messenger","Agent profile");
        c.addView(heading("Profile"));LinearLayout s=card();settings(s);add(c,s,8);
        c.addView(heading("Tools"));
        for(String a:areas()){
            LinearLayout k=card();boolean o=open.contains(a);
            LinearLayout head=row();LinearLayout n=column();n.addView(text((o?"▾ ":"▸ ")+a,16,WHITE,true));n.addView(text(on(in(a,null))+" of "+in(a,null).size()+" tools",12,MUTED,false));
            n.setOnClickListener(v->{if(!open.remove(a))open.add(a);render();});expand(head,n);
            if(split(a))for(int w=0;w<2;w++){final boolean wr=w==1;List<Tool> l=in(a,wr);LinearLayout col=column();col.setGravity(Gravity.CENTER_HORIZONTAL);
                col.addView(text((wr?"Write":"Read")+(on(l)>0&&on(l)<l.size()?" "+on(l)+"/"+l.size():""),11,MUTED,false));
                col.addView(toggle(on(l)>0,v->area(a,wr,v)));side(head,col);}
            k.addView(head);
            if(o)for(Tool t:in(a,null)){
                k.addView(pair(t.name,t.what,segmented(t)));
                for(Rule r:new ArrayList<>(rules))if(r.tool.equals(t.name)&&t.grant==ASK)k.addView(ruleRow(r,false));
            }
            add(c,k,8);
        }
    }

    // ---------- B: overview, then one screen per thing ----------
    void pageB(){
        LinearLayout c=scroller();
        if(!page.isEmpty())add(c,button("‹ Back",false,this::onBackPressed),10);
        if(page.isEmpty()){
            title(c,"Messenger","Agent profile");LinearLayout s=card();settings(s);add(c,s,10);
            LinearLayout k=card();
            int ask=0,allow=0;for(Tool t:tools){if(t.grant==ASK)ask++;if(t.grant==ALLOW)allow++;}
            LinearLayout a=pair("Tools",allow+" run freely · "+ask+" ask first",text("›",20,MUTED,false));a.setOnClickListener(v->{page="tools";scrollY=0;render();});k.addView(a);
            LinearLayout b=pair("Rules",rules.size()+" exceptions to asking",text("›",20,MUTED,false));b.setOnClickListener(v->{page="rules";scrollY=0;render();});k.addView(b);
            k.addView(pair("Shell",tool("bash").grant==OFF?"Off":"Fully trusted profile",segmented(tool("bash"))));
            add(c,k,8);
        }else if(page.equals("tools")){
            title(c,"Tools","Tap an area for single tools");
            LinearLayout head=row();pad(head,14,4);expand(head,text("",12,MUTED,false));for(String h:new String[]{"Read","Write"}){TextView t=text(h,12,MUTED,true);t.setGravity(Gravity.CENTER);head.addView(t,new LinearLayout.LayoutParams(dp(68),-2));}c.addView(head);
            for(String a:areas()){if(a.equals("Shell"))continue;
                LinearLayout k=row();pad(k,14,14);k.setBackground(shape(PANEL,LINE,12));
                TextView n=text(a+"  ›",15,WHITE,true);n.setOnClickListener(v->{page="area:"+a;scrollY=0;render();});expand(k,n);
                if(split(a))for(int w=0;w<2;w++){final boolean wr=w==1;List<Tool> l=in(a,wr);int x=on(l);
                    TextView box=text(x==0?"—":x==l.size()?"✓":x+"/"+l.size(),15,x==0?MUTED:INK,true);box.setGravity(Gravity.CENTER);box.setBackground(shape(x==0?BG:GREEN,LINE,8));pad(box,0,6);
                    box.setOnClickListener(v->area(a,wr,x==0));LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(dp(60),-2);p.leftMargin=dp(8);k.addView(box,p);}
                else k.addView(text(on(in(a,null))+" of "+in(a,null).size(),13,MUTED,false));
                add(c,k,6);
            }
        }else if(page.startsWith("area:")){
            String a=page.substring(5);title(c,a,"Off, ask every time, or allow");
            for(Tool t:in(a,null)){LinearLayout k=card();k.addView(text(t.name,15,WHITE,true));k.addView(text(t.what,12,MUTED,false));gap(k,8);
                LinearLayout r=row();r.addView(segmented(t));k.addView(r);
                int n=0;for(Rule x:rules)if(x.tool.equals(t.name))n++;
                if(n>0){TextView l=text(n+" rule"+(n>1?"s":"")+" ›",12,GREEN,false);pad(l,0,8);l.setOnClickListener(v->{page="rules";render();});k.addView(l);}
                add(c,k,8);}
        }else{
            title(c,"Rules","Calls that skip the confirmation");
            if(rules.isEmpty())c.addView(text("No rules. Make one with “Always for…” on a confirmation.",14,MUTED,false));
            for(Rule r:new ArrayList<>(rules)){LinearLayout k=card();k.addView(text(r.tool,15,WHITE,true));
                for(Map.Entry<String,String> e:r.args.entrySet())k.addView(pair(e.getValue(),e.getKey()+" must be exactly",null));
                add(k,button("Delete rule",false,()->{rules.remove(r);note("Rule deleted: "+r.tool);}),0);add(c,k,8);}
        }
    }

    // ---------- C: tools sorted by how much you trust them; confirmation lives in the chat ----------
    void pageC(){
        if(pending!=null){chatC();return;}
        LinearLayout c=scroller();title(c,"Messenger","OpenRouter · claude-sonnet · Voice");
        LinearLayout s=card();boolean so=open.contains("settings");
        TextView sh=text((so?"▾":"▸")+" Prompt, model, skills, servers",15,WHITE,true);sh.setOnClickListener(v->{if(!open.remove("settings"))open.add("settings");render();});s.addView(sh);
        if(so)settings(s);add(c,s,8);
        String[] h={"Never asks","Asks you first"};int[] lv={ALLOW,ASK};
        for(int i=0;i<2;i++){c.addView(heading(h[i]));LinearLayout k=card();k.setBackground(shape(PANEL,i==0?GREEN:AMBER,14));int n=0;
            for(String a:areas())for(Tool t:in(a,null))if(t.grant==lv[i]){n++;
                LinearLayout r=pair(t.name,a+" · "+(t.write?"changes things":"reads"),text("⋯",22,MUTED,false));r.setOnClickListener(v->choose(t));k.addView(r);
                if(t.grant==ASK)for(Rule x:new ArrayList<>(rules))if(x.tool.equals(t.name))k.addView(ruleRow(x,false));}
            if(n==0)k.addView(text("Nothing",13,MUTED,false));add(c,k,6);}
        add(c,button("+ Give this profile a tool",true,()->{if(!open.remove("add"))open.add("add");render();}),8);
        if(open.contains("add"))for(String a:areas()){List<Tool> off=new ArrayList<>();for(Tool t:in(a,null))if(t.grant==OFF)off.add(t);if(off.isEmpty())continue;
            LinearLayout k=card();LinearLayout head=row();expand(head,text(a,15,WHITE,true));
            if(split(a))for(int w=0;w<2;w++){final boolean wr=w==1;if(on(in(a,wr))<in(a,wr).size())side(head,button(wr?"+ all write":"+ all read",false,()->area(a,wr,true)));}
            k.addView(head);for(Tool t:off)k.addView(pair(t.name,t.what,button("Add",false,()->grant(t,t.write?ASK:ALLOW))));add(c,k,6);}
    }
    void choose(Tool t){
        new android.app.AlertDialog.Builder(this).setTitle(t.name).setSingleChoiceItems(new String[]{"Remove from profile","Ask me first","Never ask"},t.grant,(d,w)->{d.dismiss();grant(t,w);}).show();}
    void chatC(){
        LinearLayout c=scroller();title(c,"Messenger","Session · today");
        LinearLayout u=card();u.addView(text("You",12,GREEN,true));u.addView(text(pending.guard?"Clean up the old files in the workspace":"Tell Sam I'm running late",15,WHITE,false));add(c,u,10);
        LinearLayout k=card();k.setBackground(shape(PANEL,pending.guard?RED:AMBER,14));
        k.addView(text(pending.guard?"Command guard stopped this":"Wants to use "+pending.tool,16,pending.guard?RED:AMBER,true));gap(k,6);
        if(pending.guard)k.addView(text("rm -rf deletes files for good.",13,MUTED,false));
        else k.addView(text("Tap values to lock them, then “Always for”.",12,MUTED,false));
        for(Map.Entry<String,String> e:pending.args.entrySet()){
            boolean p=picked.contains(e.getKey());
            LinearLayout a=column();pad(a,10,8);a.setBackground(shape(p?0xff21362c:BG,p?GREEN:LINE,10));
            a.addView(text(e.getKey()+(p?"  🔒 must match":""),11,p?GREEN:MUTED,true));a.addView(text(e.getValue(),15,WHITE,false));
            if(!pending.guard)a.setOnClickListener(v->{if(!picked.remove(e.getKey()))picked.add(e.getKey());render();});
            gap(k,6);k.addView(a);}
        gap(k,10);
        LinearLayout r=row();expand(r,button("Deny",false,()->answer("Deny")));side(r,button(pending.guard?"Run anyway":"Allow once",pending.guard?RED:GREEN,INK,()->answer("Once")));k.addView(r);
        if(!pending.guard){gap(k,6);add(k,button("Allow for this session",false,()->answer("For this session")),6);
            TextView al=button(picked.isEmpty()?"Always for… (lock a value first)":"Always for these "+picked.size()+" value"+(picked.size()>1?"s":""),false,()->{if(!picked.isEmpty())answer("Always");});
            al.setAlpha(picked.isEmpty()?.45f:1f);add(k,al,0);}
        gap(k,8);k.addView(countdown());add(c,k,0);
        final ScrollView sv=(ScrollView)c.getParent();sv.post(()->sv.fullScroll(View.FOCUS_DOWN));
    }

    // ---------- confirmation: A centred dialog, B bottom sheet ----------
    void smsCall(){
        Tool t=tool("send_sms");
        if(t.grant==OFF){note("send_sms refused: not granted");toast("send_sms is off for this profile");return;}
        Call call=new Call("send_sms",false,"to","+31 6 8765 4321","body","Hi Sam, I'm running about 20 minutes late because the train was cancelled. Start without me and I'll catch up when I arrive.","sim","1");
        if(t.grant==ALLOW){note("send_sms ran without asking (Allow)");toast("Ran without asking: grant is Allow");return;}
        for(Rule r:rules)if(r.tool.equals(t.name)&&call.args.entrySet().containsAll(r.args.entrySet())){note("send_sms ran by rule");toast("Ran without asking: matched a rule");return;}
        if(session.contains(t.name)){note("send_sms ran (allowed for this session)");toast("Allowed for this session");return;}
        ask(call);
    }
    void guardHit(){
        if(tool("bash").grant==OFF){toast("Grant bash first (Shell)");return;}
        ask(new Call("bash",true,"command","rm -rf old-drafts/ notes-2024/"));
    }
    void ask(Call c){pending=c;picking=false;picked.clear();proposing=false;left=60;scrollY=0;handler.removeCallbacksAndMessages(null);tick();render();}
    void tick(){handler.postDelayed(()->{if(pending==null)return;left--;
        TextView t=stage.findViewWithTag("timer");if(t!=null)t.setText(timer());
        if(left<=0){note(pending.tool+" refused: the owner did not answer");pending=null;render();toast("Refused: no answer");}else tick();},1000);}
    String timer(){return "Refused in "+left+" s if you don't answer";}
    TextView countdown(){TextView t=text(timer(),12,MUTED,false);t.setTag("timer");t.setGravity(Gravity.CENTER);return t;}
    void answer(String how){
        Call c=pending;pending=null;handler.removeCallbacksAndMessages(null);
        if(how.equals("Always")){LinkedHashMap<String,String> m=new LinkedHashMap<>();for(String k:c.args.keySet())if(picked.contains(k))m.put(k,c.args.get(k));rules.add(new Rule(c.tool,m));}
        if(how.equals("For this session"))session.add(c.tool);
        note(c.tool+": "+how+(how.equals("Always")?" when "+sentence(rules.get(rules.size()-1)):""));
        toast(how.equals("Deny")?"Denied":how.equals("Always")?"Ran, and a rule was made":"Ran");
    }
    void toast(String s){Toast.makeText(this,s,Toast.LENGTH_SHORT).show();}
    void confirmOverlay(){
        FrameLayout dim=new FrameLayout(this);dim.setBackgroundColor(0xcc000000);dim.setClickable(true);
        ScrollView s=new ScrollView(this);LinearLayout k=card();
        k.setBackground(shape(PANEL,pending.guard?RED:LINE,18));pad(k,18,18);s.addView(k);
        boolean sheet=variant==1;
        FrameLayout.LayoutParams p=new FrameLayout.LayoutParams(-1,-2,sheet?Gravity.BOTTOM:Gravity.CENTER);if(!sheet)p.setMargins(dp(20),dp(20),dp(20),dp(20));
        dim.addView(s,p);stage.addView(dim);
        if(picking){picker(k,sheet);return;}
        String head=pending.guard?"Command guard stopped this":sheet?"Send this text?":"Messenger wants to run "+pending.tool;
        k.addView(text(head,19,pending.guard?RED:WHITE,true));gap(k,4);
        if(pending.guard)k.addView(text("rm -rf deletes files for good.",13,MUTED,false));
        else if(sheet)k.addView(text("Messenger · send_sms · SIM "+pending.args.get("sim"),12,MUTED,false));
        gap(k,10);
        if(sheet&&!pending.guard){k.addView(text(pending.args.get("to"),22,WHITE,true));gap(k,6);TextView b=text(pending.args.get("body"),15,WHITE,false);pad(b,12,10);b.setBackground(shape(0xff21362c,0,12));k.addView(b);}
        else for(Map.Entry<String,String> e:pending.args.entrySet()){k.addView(text(e.getKey(),11,MUTED,true));TextView v=text(e.getValue(),14,WHITE,false);v.setTypeface(Typeface.MONOSPACE);k.addView(v);gap(k,8);}
        gap(k,12);
        if(pending.guard){add(k,button("Deny",true,()->answer("Deny")),6);add(k,button("Run anyway",PANEL,RED,()->answer("Once")),6);}
        else if(sheet){add(k,button("Send once",true,()->answer("Once")),6);
            LinearLayout r=row();expand(r,button("This session",false,()->answer("For this session")));side(r,button("Always for…",false,this::startPicking));add(k,r,6);
            add(k,button("Don't send",PANEL,RED,()->answer("Deny")),6);}
        else{add(k,button("Once",true,()->answer("Once")),6);add(k,button("For this session",false,()->answer("For this session")),6);
            add(k,button("Always for…",false,this::startPicking),6);add(k,button("Deny",PANEL,RED,()->answer("Deny")),6);}
        k.addView(countdown());
    }
    void startPicking(){picking=true;picked.clear();if(variant==1)picked.add("to");render();}
    void picker(LinearLayout k,boolean sheet){
        k.addView(text(sheet?"Stop asking when…":"Always allow send_sms for…",19,WHITE,true));gap(k,4);
        k.addView(text("Ticked values must match exactly. Unticked ones can be anything.",12,MUTED,false));gap(k,8);
        for(Map.Entry<String,String> e:pending.args.entrySet()){
            CheckBox b=new CheckBox(this);b.setText(e.getKey()+" = "+e.getValue());b.setTextColor(WHITE);b.setMaxLines(3);b.setChecked(picked.contains(e.getKey()));
            b.setOnCheckedChangeListener((v,on)->{if(on)picked.add(e.getKey());else picked.remove(e.getKey());render();});add(k,b,4);}
        gap(k,6);
        String s=picked.isEmpty()?"Tick at least one value.":"Every send_sms with "+String.join(" and ",picked)+" as above will run without asking.";
        k.addView(text(s,13,picked.isEmpty()?MUTED:AMBER,false));gap(k,10);
        TextView go=button("Make rule and run",true,()->{if(!picked.isEmpty())answer("Always");});go.setAlpha(picked.isEmpty()?.45f:1f);add(k,go,6);
        add(k,button("Back",false,()->{picking=false;render();}),6);k.addView(countdown());
    }

    // ---------- Builder agent proposal (it can never propose Allow) ----------
    void propose(){
        pending=null;picking=false;handler.removeCallbacksAndMessages(null);
        changes=new ArrayList<>();
        changes.add(new Change("Tools","list_events","Off","Ask",()->tool("list_events").grant=ASK));
        changes.add(new Change("Tools","create_event","Off","Ask",()->tool("create_event").grant=ASK));
        changes.add(new Change("Tools","delete_file","Off","Ask",()->tool("delete_file").grant=ASK));
        changes.add(new Change("Rules","create_event","asks every time","no asking when calendar is “Family”",()->rules.add(new Rule("create_event",map("calendar","Family")))));
        String next="You manage my messages and calendar. Be brief. When I mention a date, offer to add it to the Family calendar.";
        changes.add(new Change("System prompt","System prompt",prompt,next,()->prompt=next));
        proposing=true;scrollY=0;render();
    }
    void proposal(){
        LinearLayout c=scroller();
        String why="“So it can add dates from your messages to the calendar and tidy old attachments.”";
        if(variant==0){
            title(c,"Change to Messenger","Proposed by the Builder agent · tap needed, never by voice");add(c,text(why,14,MUTED,false),10);
            String group="";for(Change x:changes){if(!x.group.equals(group)){group=x.group;c.addView(heading(group));}
                LinearLayout k=card();k.addView(text(x.title,15,WHITE,true));k.addView(text("− "+x.before,13,RED,false));k.addView(text("+ "+x.after,13,GREEN,false));add(c,k,6);}
            gap(c,8);LinearLayout r=row();expand(r,button("Reject",false,()->decide(false)));side(r,button("Approve all",true,()->decide(true)));c.addView(r);
        }else if(variant==1){
            title(c,"Builder agent asks","Untick what you don't want");add(c,text(why,14,MUTED,false),10);
            int n=0;for(Change x:changes){if(x.on)n++;
                LinearLayout k=card();CheckBox b=new CheckBox(this);b.setText(x.group.equals("Rules")?"Rule for "+x.title:x.title.equals("delete_file")?"delete_file  ⚠ deletes your files":x.title);
                b.setTextColor(x.title.equals("delete_file")?AMBER:WHITE);b.setChecked(x.on);b.setOnCheckedChangeListener((v,on)->{x.on=on;render();});k.addView(b);
                k.addView(text(x.group.equals("System prompt")?x.after:x.before+" → "+x.after,13,MUTED,false));add(c,k,6);}
            final int count=n;gap(c,8);add(c,button("Apply "+count+" of "+changes.size(),true,()->decide(count>0)),6);add(c,button("Reject all",false,()->decide(false)),0);
        }else{
            title(c,"Session with Builder","today");
            LinearLayout k=card();k.setBackground(shape(PANEL,AMBER,14));k.addView(text("Change Messenger?",17,AMBER,true));gap(k,6);
            k.addView(text(why,13,MUTED,false));gap(k,10);
            for(String s:new String[]{"It will be able to read your calendar, after asking.","It will be able to add events, after asking — but not ask for the Family calendar.","It will be able to delete your files, after asking.","Its instructions gain: “When I mention a date, offer to add it to the Family calendar.”"}){
                TextView t=text("• "+s,15,s.contains("delete")?AMBER:WHITE,false);pad(t,0,5);k.addView(t);}
            gap(k,10);LinearLayout r=row();expand(r,button("Reject",false,()->decide(false)));side(r,button("Approve",true,()->decide(true)));k.addView(r);add(c,k,0);
        }
    }
    void decide(boolean yes){
        if(yes)for(Change x:changes)if(x.on)x.apply.run();
        proposing=false;scrollY=0;note(yes?"Proposal applied":"Proposal rejected");toast(yes?"Applied":"Rejected");
    }
}
