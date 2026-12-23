// PROTOTYPE (issue #12): throwaway. Three voice mode layouts over one turn loop and a fake agent.
package nl.fiechtor.voiceproto;

import android.app.*;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.media.*;
import android.os.*;
import android.speech.*;
import android.speech.tts.*;
import android.util.Log;
import android.view.*;
import android.widget.*;
import java.util.*;

public class Proto extends Activity {
    static final int BG=0xff111415,PANEL=0xff191e20,LINE=0xff30393b,WHITE=0xffeef3f1,MUTED=0xffa0aeac,GREEN=0xffa7e9ca,INK=0xff142b21,AMBER=0xffffd48a;
    enum S{IDLE,LISTENING,THINKING,SPEAKING,CONFIRM}
    static final String[] VARIANTS={"A · Sheet","B · Full screen","C · In chat"},LANGS={"en-US","en-GB","nl-NL","en-NL"};
    int variant,lang;
    boolean onDevice=true,speakReplies=true,spokenYes=true,longPause,voiceBar=true;
    Boolean reopen;               // null = the variant's own default
    S state=S.IDLE;
    String heard="",reply="",note="",timing="",pendingAction="";
    final ArrayList<String[]> chat=new ArrayList<>();
    final Handler main=new Handler(Looper.getMainLooper());
    SpeechRecognizer rec; TextToSpeech tts; AudioFocusRequest focus;
    int turn,queued,done; boolean streamed; long t0,tEnd,tSpeak;
    TextView orb;

    boolean reopens(){return reopen!=null?reopen:variant==1;}

    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        variant=Math.max(0,"ABC".indexOf(String.valueOf(getIntent().getStringExtra("variant"))));
        focus=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).build();
        tts=new TextToSpeech(this,status->{log("tts ready: "+(status==TextToSpeech.SUCCESS));probe();
            String want=getIntent().getStringExtra("download");if(want!=null)download(want);});
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener(){
            public void onStart(String id){main.post(()->{if(id.startsWith(turn+":0"))log("TTS first sound after "+since(tSpeak)+" ms");});}
            public void onDone(String id){main.post(()->{if(id.startsWith(turn+":")){done++;maybeFinish();}});}
            public void onError(String id){onDone(id);}
        });
        render();
        if(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO},1);
        else if(!getIntent().getBooleanExtra("quiet",false)) main.postDelayed(this::listen,400);
    }
    @Override public void onRequestPermissionsResult(int c,String[] p,int[] r){if(r.length>0&&r[0]==0)listen();else{note="Microphone permission denied";render();}}

    void download(String language){
        SpeechRecognizer r=SpeechRecognizer.createOnDeviceSpeechRecognizer(this);
        r.triggerModelDownload(intent().putExtra(RecognizerIntent.EXTRA_LANGUAGE,language),getMainExecutor(),new ModelDownloadListener(){
            public void onProgress(int percent){log("download "+language+" "+percent+"%");}
            public void onSuccess(){log("download "+language+" done");probe();}
            public void onScheduled(){log("download "+language+" scheduled");}
            public void onError(int e){log("download "+language+" error "+e);}
        });
        log("download "+language+" requested");
    }

    // ---- what the phone supports, for the record
    void probe(){
        if(!SpeechRecognizer.isRecognitionAvailable(this)){log("no recognizer");return;}
        log("on-device recognizer available: "+SpeechRecognizer.isOnDeviceRecognitionAvailable(this));
        for(boolean local:new boolean[]{true,false}){
            SpeechRecognizer r=local?SpeechRecognizer.createOnDeviceSpeechRecognizer(this):SpeechRecognizer.createSpeechRecognizer(this);
            r.checkRecognitionSupport(intent(),getMainExecutor(),new RecognitionSupportCallback(){
                public void onSupportResult(RecognitionSupport s){
                    log((local?"on-device":"default")+" installed="+s.getInstalledOnDeviceLanguages()+" pending="+s.getPendingOnDeviceLanguages()
                        +" nl/en supported="+pick(s.getSupportedOnDeviceLanguages())+" online="+pick(s.getOnlineLanguages()));r.destroy();
                }
                public void onError(int e){log((local?"on-device":"default")+" support check error "+e);r.destroy();}
            });
        }
        try{
            for(Voice v:tts.getVoices())if(v.getLocale().getLanguage().matches("nl|en")&&v.getLocale().getCountry().matches("NL|US"))
                log("voice "+v.getName()+" network="+v.isNetworkConnectionRequired()+" notInstalled="+v.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED));
        }catch(Exception e){log("voices: "+e);}
    }
    static List<String> pick(List<String> l){ArrayList<String> o=new ArrayList<>();for(String s:l)if(s.startsWith("nl")||s.matches("en-(US|NL)"))o.add(s);return o;}

    // ---- turn loop
    Intent intent(){
        Intent i=new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE,LANGS[lang]).putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS,true);
        if(longPause)i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,3000)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,3000);
        return i;
    }
    void stopAll(){
        turn++;main.removeCallbacksAndMessages(null);
        if(rec!=null){rec.destroy();rec=null;}
        if(tts!=null)tts.stop();
        getSystemService(AudioManager.class).abandonAudioFocusRequest(focus);
    }
    void idle(){stopAll();state=S.IDLE;render();}
    void listen(){
        boolean confirming=state==S.CONFIRM||!pendingAction.isEmpty();
        stopAll();final int my=turn;
        heard="";note="";if(!confirming)reply="";
        state=confirming?S.CONFIRM:S.LISTENING;
        getSystemService(AudioManager.class).requestAudioFocus(focus);
        rec=onDevice?SpeechRecognizer.createOnDeviceSpeechRecognizer(this):SpeechRecognizer.createSpeechRecognizer(this);
        rec.setRecognitionListener(new RecognitionListener(){
            public void onReadyForSpeech(Bundle b){if(my!=turn)return;log("listening after "+since(t0)+" ms");note="listening, speak now";new ToneGenerator(AudioManager.STREAM_MUSIC,60).startTone(ToneGenerator.TONE_PROP_BEEP,120);render();}
            public void onEndOfSpeech(){tEnd=SystemClock.elapsedRealtime();}
            public void onPartialResults(Bundle b){if(my!=turn)return;heard=first(b);render();}
            public void onResults(Bundle b){if(my!=turn)return;log("final text "+since(tEnd)+" ms after end of speech");heard(first(b));}
            public void onError(int e){if(my!=turn)return;log("recognizer error "+e);note=e==7||e==6?"Didn't catch that":e==12||e==13?LANGS[lang]+" is not available on this recognizer":"Recognizer error "+e;if(state!=S.CONFIRM)state=S.IDLE;render();}
            public void onBeginningOfSpeech(){} public void onBufferReceived(byte[] x){} public void onEvent(int t,Bundle b){}
            public void onRmsChanged(float db){if(my==turn&&orb!=null){float s=1+Math.max(0,db)/25f;orb.setScaleX(s);orb.setScaleY(s);}}
        });
        t0=SystemClock.elapsedRealtime();rec.startListening(intent());render();
    }
    static String first(Bundle b){ArrayList<String> l=b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);return l==null||l.isEmpty()?"":l.get(0);}

    void heard(String text){
        if(text.isEmpty()){idle();return;}
        if(state==S.CONFIRM){
            String a=text.toLowerCase();
            if(spokenYes&&a.matches("(yes|yeah|ja|allow|send it)\\b.*"))confirm(true);
            else if(spokenYes&&a.matches("(no|nee|deny|cancel)\\b.*"))confirm(false);
            else{note="Heard \""+text+"\". Tap Allow or Deny"+(spokenYes?", or say yes / no":"");render();}
            return;
        }
        heard=text;chat.add(new String[]{"You",text});state=S.THINKING;render();
        String low=text.toLowerCase();
        if(low.matches(".*\\b(send|message|delete|stuur|verwijder)\\b.*")){
            pendingAction=low.contains("delete")||low.contains("verwijder")?"Delete a file":"Send a message";
            main.postDelayed(()->{state=S.CONFIRM;say("I need your confirmation. "+pendingAction+"?",true);},900);
        }else{
            String answer=LANGS[lang].startsWith("nl")
                ?"Ik heb je gehoord: "+text+". Dit is een nep-antwoord dat lang genoeg is om te onderbreken. Morgen om tien uur heb je een afspraak. Daarna is je middag vrij. Wil je dat ik er iets aan toevoeg?"
                :"You said: "+text+". This is a fake reply, long enough to interrupt. You have one appointment tomorrow at ten. After that your afternoon is free. Do you want me to add anything?";
            main.postDelayed(()->say(answer,false),1200);
        }
    }
    void confirm(boolean yes){
        String a=pendingAction;pendingAction="";stopAll();
        chat.add(new String[]{"Tool",a+(yes?": allowed":": denied")});state=S.THINKING;render();
        main.postDelayed(()->say(yes?"Done. That was only pretend.":"Okay, I did not do it.",false),700);
    }
    // Streams the fake reply word by word and speaks each sentence as it completes.
    void say(String full,boolean asksConfirmation){
        final int my=turn;reply="";queued=0;done=0;streamed=false;
        if(!asksConfirmation)state=speakReplies?S.SPEAKING:S.THINKING;
        chat.add(new String[]{"Assistant",""});
        String[] words=full.split(" ");StringBuilder sentence=new StringBuilder();
        tts.setLanguage(Locale.forLanguageTag(LANGS[lang]));
        getSystemService(AudioManager.class).requestAudioFocus(focus);
        for(int i=0;i<words.length;i++){
            final int n=i;
            main.postDelayed(()->{
                if(my!=turn)return;
                reply+=(n==0?"":" ")+words[n];chat.get(chat.size()-1)[1]=reply;sentence.append(words[n]).append(' ');
                if(speakReplies&&(words[n].matches(".*[.?!:]")||n==words.length-1)){
                    if(queued==0)tSpeak=SystemClock.elapsedRealtime();
                    tts.speak(sentence.toString(),TextToSpeech.QUEUE_ADD,null,turn+":"+queued++);sentence.setLength(0);
                }
                if(n==words.length-1){streamed=true;maybeFinish();}
                render();
            },i*90L);
        }
        render();
    }
    void maybeFinish(){
        if(!streamed||done<queued)return;
        getSystemService(AudioManager.class).abandonAudioFocusRequest(focus);
        streamed=false;
        if(state==S.CONFIRM){if(spokenYes)listen();return;}
        state=S.IDLE;render();
        if(reopens())listen();
    }
    void tapMic(){
        if(state==S.LISTENING)idle();
        else if(state==S.THINKING){idle();note="Cancelled";render();}
        else listen();   // from speaking this is the interruption
    }

    // ---- views
    int dp(float d){return (int)(d*getResources().getDisplayMetrics().density+.5f);}
    static GradientDrawable shape(int color,float r){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(r);return d;}
    LinearLayout box(boolean vertical){LinearLayout l=new LinearLayout(this);l.setOrientation(vertical?1:0);if(!vertical)l.setGravity(Gravity.CENTER_VERTICAL);return l;}
    TextView text(String s,int size,int color){TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);return t;}
    TextView button(String s,boolean primary,Runnable r){
        TextView t=text(s,15,primary?INK:WHITE);t.setBackground(shape(primary?GREEN:LINE,dp(12)));t.setPadding(dp(14),dp(10),dp(14),dp(10));t.setGravity(Gravity.CENTER);t.setOnClickListener(v->r.run());return t;
    }
    void gap(LinearLayout l,int n){l.addView(new View(this),new LinearLayout.LayoutParams(dp(n),dp(n)));}
    TextView orb(int size){
        orb=text(state==S.LISTENING?"●":state==S.SPEAKING?"◼":state==S.THINKING?"…":"🎤",size/3,INK);orb.setGravity(Gravity.CENTER);
        orb.setBackground(shape(state==S.CONFIRM?AMBER:state==S.IDLE?MUTED:GREEN,dp(size)));orb.setOnClickListener(v->tapMic());
        orb.setLayoutParams(new LinearLayout.LayoutParams(dp(size),dp(size)));return orb;
    }
    String label(){
        switch(state){
            case LISTENING:return "Listening…";case THINKING:return "Thinking…  (tap to cancel)";case SPEAKING:return "Speaking…  (tap to interrupt)";
            case CONFIRM:return "Waiting for your confirmation";default:return "Tap to talk";
        }
    }
    View confirmCard(){
        LinearLayout c=box(true);c.setPadding(dp(16),dp(14),dp(16),dp(14));c.setBackground(shape(0xff3a2f17,dp(14)));
        c.addView(text(pendingAction+"?",18,AMBER));gap(c,10);LinearLayout r=box(false);
        r.addView(button("Allow",true,()->confirm(true)));gap(r,10);r.addView(button("Deny",false,()->confirm(false)));c.addView(r);return c;
    }
    View switcher(){
        LinearLayout r=box(false);r.setPadding(dp(8),dp(4),dp(8),dp(4));r.setBackground(shape(0xffffe14d,dp(24)));
        String[] labels={" ◀ ",VARIANTS[variant]," ▶ ","  ⚙  "};
        Runnable[] acts={()->swap(2),null,()->swap(1),this::options};
        for(int i=0;i<4;i++){TextView t=text(labels[i],16,0xff000000);t.setPadding(dp(6),dp(8),dp(6),dp(8));Runnable a=acts[i];if(a!=null)t.setOnClickListener(v->a.run());r.addView(t);}
        return r;
    }
    void swap(int by){variant=(variant+by)%3;voiceBar=true;pendingAction="";chat.clear();heard=reply=note="";idle();}
    void options(){
        String[] items={"Language: "+LANGS[lang],"Recognizer: "+(onDevice?"on device":"default (may use network)"),
            "After a reply: "+(reopens()?"listen again":"wait for a tap")+(reopen==null?" (variant default)":""),
            "Read replies aloud: "+yn(speakReplies),"Confirm by saying yes/no: "+yn(spokenYes),"Ask for longer pauses: "+yn(longPause)};
        new AlertDialog.Builder(this).setTitle("Prototype options").setItems(items,(d,w)->{
            if(w==0)lang=(lang+1)%LANGS.length;if(w==1)onDevice=!onDevice;if(w==2)reopen=!reopens();
            if(w==3)speakReplies=!speakReplies;if(w==4)spokenYes=!spokenYes;if(w==5)longPause=!longPause;
            idle();options();
        }).setNegativeButton("Close",null).show();
    }
    static String yn(boolean b){return b?"yes":"no";}
    LinearLayout transcript(){
        LinearLayout l=box(true);
        for(String[] m:chat){
            TextView t=text(m[1].isEmpty()?"…":m[1],15,WHITE);t.setPadding(dp(14),dp(10),dp(14),dp(10));t.setBackground(shape(m[0].equals("You")?0xff21362c:PANEL,dp(12)));
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.bottomMargin=dp(8);if(m[0].equals("You"))p.leftMargin=dp(40);l.addView(t,p);
        }
        return l;
    }
    void render(){
        FrameLayout f=new FrameLayout(this);orb=null;
        if(variant==0)sheet(f);else if(variant==1)full(f);else inChat(f);
        LinearLayout top=box(true);top.setGravity(Gravity.CENTER_HORIZONTAL);top.addView(switcher());
        TextView dbg=text(state+" · "+LANGS[lang]+(onDevice?" · on device":"")+(timing.isEmpty()?"":" · "+timing),11,0xffffe14d);dbg.setBackgroundColor(0xaa000000);top.addView(dbg);
        FrameLayout.LayoutParams p=new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.CENTER_HORIZONTAL);p.topMargin=dp(44);f.addView(top,p);
        setContentView(f);
    }
    // A: a bottom sheet over whatever was there; tap outside to dismiss.
    void sheet(FrameLayout f){
        View scrim=new View(this);scrim.setBackgroundColor(0x66000000);scrim.setOnClickListener(v->{stopAll();finish();});f.addView(scrim);
        LinearLayout s=box(true);s.setPadding(dp(22),dp(14),dp(22),dp(36));s.setClickable(true);
        GradientDrawable g=shape(BG,0);g.setCornerRadii(new float[]{dp(28),dp(28),dp(28),dp(28),0,0,0,0});s.setBackground(g);
        s.addView(text("Assistant profile · "+label(),13,MUTED));gap(s,10);
        if(!heard.isEmpty())s.addView(text(heard,state==S.LISTENING?24:15,state==S.LISTENING?WHITE:MUTED));
        if(!reply.isEmpty()){gap(s,8);ScrollView sv=new ScrollView(this);sv.addView(text(reply,19,WHITE));s.addView(sv,new LinearLayout.LayoutParams(-1,-2));}
        if(!note.isEmpty())s.addView(text(note,13,AMBER));
        if(!pendingAction.isEmpty()){gap(s,10);s.addView(confirmCard());}
        gap(s,16);LinearLayout r=box(false);r.addView(orb(64));r.addView(new View(this),new LinearLayout.LayoutParams(0,1,1));
        r.addView(button("Open chat ↗",false,()->{variant=2;voiceBar=false;idle();}));s.addView(r);
        f.addView(s,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
    }
    // B: hands-free; the whole screen is the interrupt button, captions only.
    void full(FrameLayout f){
        LinearLayout s=box(true);s.setBackgroundColor(0xff000000);s.setGravity(Gravity.CENTER_HORIZONTAL);s.setPadding(dp(28),dp(130),dp(28),dp(40));s.setOnClickListener(v->tapMic());
        s.addView(text(label(),18,MUTED));
        s.addView(new View(this),new LinearLayout.LayoutParams(1,0,1));s.addView(orb(170));s.addView(new View(this),new LinearLayout.LayoutParams(1,0,1));
        TextView cap=text(state==S.LISTENING||reply.isEmpty()?heard:reply,26,WHITE);cap.setGravity(Gravity.CENTER);cap.setMaxLines(5);
        if(!reply.isEmpty()&&reply.length()>160)cap.setText("…"+reply.substring(reply.length()-160));
        s.addView(cap);if(!note.isEmpty())s.addView(text(note,14,AMBER));
        if(!pendingAction.isEmpty()){gap(s,14);s.addView(confirmCard());}
        gap(s,26);s.addView(button("End conversation",false,()->{variant=2;voiceBar=false;idle();}));
        f.addView(s);
    }
    // C: the chat window; voice only replaces the composer.
    void inChat(FrameLayout f){
        LinearLayout s=box(true);s.setBackgroundColor(BG);s.setPadding(dp(16),dp(120),dp(16),dp(30));
        s.addView(text("Assistant profile",22,WHITE));gap(s,10);
        ScrollView sv=new ScrollView(this);sv.addView(transcript());s.addView(sv,new LinearLayout.LayoutParams(-1,0,1));sv.post(()->sv.fullScroll(View.FOCUS_DOWN));
        if(!pendingAction.isEmpty()){s.addView(confirmCard());gap(s,10);}
        if(voiceBar){
            LinearLayout bar=box(false);bar.setPadding(dp(12),dp(12),dp(12),dp(12));bar.setBackground(shape(PANEL,dp(20)));bar.addView(orb(52));gap(bar,12);
            LinearLayout mid=box(true);mid.addView(text(label(),13,MUTED));if(state==S.LISTENING)mid.addView(text(heard,17,WHITE));if(!note.isEmpty())mid.addView(text(note,12,AMBER));
            bar.addView(mid,new LinearLayout.LayoutParams(0,-2,1));bar.addView(button("⌨",false,()->{voiceBar=false;idle();}));s.addView(bar);
        }else{
            LinearLayout bar=box(false);TextView box=text("Message agent…",15,MUTED);box.setPadding(dp(14),dp(14),dp(14),dp(14));box.setBackground(shape(PANEL,dp(14)));
            bar.addView(box,new LinearLayout.LayoutParams(0,-2,1));gap(bar,8);bar.addView(button("🎤",true,()->{voiceBar=true;listen();}));s.addView(bar);
        }
        f.addView(s);
    }
    long since(long t){return SystemClock.elapsedRealtime()-t;}
    void log(String s){Log.i("voiceproto",s);if(s.contains(" ms"))timing=s;}
    @Override protected void onStop(){super.onStop();if(state!=S.IDLE)idle();}   // no screen-off mode in this prototype
    @Override protected void onDestroy(){stopAll();tts.shutdown();super.onDestroy();}
}
