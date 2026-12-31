package nl.fiechtor.agent;

import android.app.*;
import android.content.ClipData;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import org.json.*;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.text.DateFormat;
import java.util.*;

public class MainActivity extends Activity {
    int BG,PANEL,SUB,LINE,FG,MUTED,PRIMARY,INK,GREEN,AMBER,RED,AMBER_BG;
    private boolean night;
    // Draws the screen on show again, after the phone switched between light and dark.
    private Runnable redraw;
    private static final String KEY_WARNING="Stored key unavailable — configure again";
    static final String EXTRA_PROFILE_ID=Launch.EXTRA_PROFILE_ID,EXTRA_SESSION_PATH=Launch.EXTRA_SESSION_PATH,EXTRA_PROFILE_NAME=Launch.EXTRA_PROFILE_NAME;
    static final String EXTRA_APPROVAL_SKILL="nl.fiechtor.agent.APPROVAL_SKILL",EXTRA_APPROVAL_PROPOSAL="nl.fiechtor.agent.APPROVAL_PROPOSAL",EXTRA_APPROVAL_EXTENSION="nl.fiechtor.agent.APPROVAL_EXTENSION";
    FrameLayout frame;
    final SettingsUi settingsUi=new SettingsUi(this);
    final Screens screens=new Screens(this);
    final ProfilesUi profilesUi=new ProfilesUi(this);
    final ProviderUi providerUi=new ProviderUi(this);
    final McpUi mcpUi=new McpUi(this);
    final SkillsUi skillsUi=new SkillsUi(this);
    final RoutingUi routingUi=new RoutingUi(this);
    final WakeUi wakeUi=new WakeUi(this);
    final SpeechModelsUi speechModelsUi=new SpeechModelsUi(this);
    final ExtensionsUi extensionsUi=new ExtensionsUi(this);
    final ApprovalsUi approvalsUi=new ApprovalsUi(this);
    final AuthUi authUi=new AuthUi(this);
    private LinearLayout root,chatList,bannerRow;
    private ScrollView scroll;
    private TextView status,modelLabel,bannerLabel;
    private View send,stop;
    private ChatViews chatViews;
    private final ChatModel noChat=new ChatModel(t->t);
    private EditText composer;
    private SharedPreferences prefs, records;
    Store store;
    SessionManager sessions;
    SessionRuntime runtime;
    interface ModelPick { void picked(String modelId, List<String> thinkingLevels); }
    interface ModelsLoaded { void done(List<ModelCatalog.Model> models, String error); }
    private List<ModelCatalog.Provider> engineProviderList;
    private boolean loadingEngineProviders;
    private String providerLoadError;
    private final ArrayList<Runnable> providerWaiters=new ArrayList<>();
    final HashMap<String,List<ModelCatalog.Model>> modelCache = new HashMap<>();
    private Engine catalogEngine;
    private SessionRuntime bannerRuntime;
    Quarantine quarantine;
    private String currentSessionPath="";
    private boolean newSessionSelected=false;
    boolean deleting=false;
    private boolean awaitingExactAlarm=false;
    int retentionDays;
    private boolean settings;
    // The saved sessions, in a menu that slides over the chat from the left.
    private boolean sessionsOpen;
    private View drawer;
    private String state="Not configured";
    private final Handler uiHandler=new Handler(Looper.getMainLooper());
    private Confirmations.Request shownGate;
    private long gateShownMs;
    private final LinkedHashSet<String> pickedArgs=new LinkedHashSet<>();
    private boolean pickingRule;
    private static final int REQ_ATTACH=42, REQ_ALL_FILES=43, REQ_WRITE_STORAGE=44, REQ_MIC=46;
    TextView filesAccessStatus,filesAccessButton;
    private long outboxPermissionToastAt;
    private VoiceController voice;
    private String pendingComposerText;
    private boolean pendingWakeSpoken;
    private WakeGuard.Session pendingWakeGuard;
    private FrameLayout confirmOverlay;
    private TextView confirmCountdown;
    private final Runnable confirmTickRunnable=new Runnable(){public void run(){tickConfirm();}};
    private Ask.Request shownAsk;
    private FrameLayout askOverlay;
    private TextView askCountdown;
    private final Runnable askTickRunnable=new Runnable(){public void run(){tickAsk();}};
    private LinearLayout todoBox;
    private final Launch.Pending<PendingIntentItem> pendingLaunches=new Launch.Pending<>();
    private boolean launchProcessed;
    private boolean drainingPendingLaunches;
    private static final String STATE_LAUNCH_PROCESSED="nl.fiechtor.agent.LAUNCH_PROCESSED",STATE_PENDING_LAUNCHES="nl.fiechtor.agent.PENDING_LAUNCHES",STATE_PENDING_INITIALS="nl.fiechtor.agent.PENDING_INITIALS";
    private static final class PendingIntentItem {
        final Intent intent;
        final boolean initial;
        PendingIntentItem(Intent intent,boolean initial){this.intent=intent;this.initial=initial;}
    }
    private boolean userPresentRegistered;
    private final java.util.concurrent.ExecutorService shortcutExecutor=java.util.concurrent.Executors.newSingleThreadExecutor();
    private SessionRuntime pendingWakeRuntime;
    private String pendingWakePrompt;
    private final BroadcastReceiver userPresentReceiver=new BroadcastReceiver(){
        public void onReceive(Context context,Intent intent){
            if(isLocked())return;
            onUnlocked();
            // The activity may have resumed behind the lock screen, where onResume does nothing.
            if(voice!=null)voice.onResume();
        }
    };
    private final SessionManager.Observer sessionObserver=new SessionManager.Observer(){
        public void runtimeChanged(SessionRuntime r){
            if(runtime==r){
                if(r.sessionPath!=null&&!r.sessionPath.isEmpty()){currentSessionPath=r.sessionPath;newSessionSelected=false;}
                if(!settings){updateStatus();updateControls();renderChat();renderTodo();syncConfirmationUi();syncAskUi();if(voice!=null&&(r==null||!r.hasRestrictedWork()&&!r.routeWasRestricted))voice.onRuntimeChanged();}
                updateBanner();
            }else updateBanner();
            if(r==pendingWakeRuntime)deliverPendingWakePrompt();
        }
        public void runtimeDelta(SessionRuntime r){
            if(runtime!=r||settings)return;
            updateStatus();renderChat();
        }
        public void sessionsChanged(){
            if(deleting){if(runtime!=null&&runtime.closed)runtime=null;return;}
            if(pendingWakeRuntime!=null&&pendingWakeRuntime.closed)deliverPendingWakePrompt();
            if(runtime!=null&&runtime.closed){if(voice!=null)voice.close();runtime=null;openCurrentSelection();if(!settings){showChat();return;}}
            updateBanner();
            if(!settings){updateStatus();updateControls();syncConfirmationUi();syncAskUi();renderTodo();if(voice!=null&&(runtime==null||!runtime.hasRestrictedWork()&&!runtime.routeWasRestricted))voice.onRuntimeChanged();}
        }
        public void runSettled(SessionRuntime r){
            if(deleting||r==null)return;
            if(voice!=null&&!r.hasRestrictedWork()&&!r.routeWasRestricted)voice.onRunFinished(r);
            copyOutboxFor(r.profileId,true);
        }
        public void routedFinished(SessionRuntime r,String spoken,boolean handled){
            if(deleting||r==null)return;
            if(r==runtime&&voice!=null&&!r.hasRestrictedWork()&&!r.routeWasRestricted)voice.onRoutedFinished(r,spoken,handled);
            if(r==runtime&&!settings){updateStatus();updateControls();renderChat();}
        }
        public void routedFinishedRestricted(SessionRuntime r,String spoken,boolean handled){
            if(deleting||r==null)return;
            if(r==runtime&&!settings){updateStatus();updateControls();renderChat();}
        }
    };
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        applyColors();
        sessions=SessionManager.INSTANCE;
        prefs=getSharedPreferences("provider",MODE_PRIVATE);
        SharedPreferences saved=getSharedPreferences("agentlab",MODE_PRIVATE);
        records=saved;
        quarantine=new Quarantine(new File(getFilesDir(),"quarantine"));
        retentionDays=saved.getInt("quarantine_retention_days",0);
        if(retentionDays>0){try{quarantine.purgeBefore(System.currentTimeMillis()-retentionDays*86400000L);}catch(IOException ignored){}}
        boolean storeLoaded=true;
        if(sessions.store!=null&&sessions.storeLoaded)store=sessions.store;
        else{
            Store loaded=null;
            try{
                Store.Legacy legacy=null;
                if(prefs.getBoolean("configured",false)){
                    String key="";boolean keyFailed=false;
                    try{key=new SecretStore().load(prefs);}catch(Exception e){keyFailed=true;}
                    legacy=new Store.Legacy(true,prefs.getString("provider","OpenRouter"),prefs.getString("base",""),prefs.getString("model",""),key,keyFailed);
                }
                loaded=Store.load(new AppStorage.Prefs(saved),new AppStorage.Keys(),legacy);
            }catch(Exception e){state="Stored settings unavailable";}
            storeLoaded=loaded!=null;
            store=loaded!=null?loaded:new Store(new AppStorage.Prefs(saved),new AppStorage.Keys());
        }
        try{
            Store.Profile active=store.activeProfile();
            Store.Provider provider=store.providerFor(active);
            if(provider!=null&&provider.keyError)state=KEY_WARNING;
        }catch(Exception ignored){}
        sessions.init(this,store,storeLoaded);
        sessions.attachObserver(sessionObserver);
        sessions.activity=this;
        sessions.phoneScreen.screen=this;
        sessions.reconcileTimed(this);
        voice=new VoiceController(this,new VoiceController.Host(){
            public SessionRuntime currentRuntime(){return runtime;}
            public Store.Profile currentProfile(){return store==null?null:store.activeProfile();}
            public boolean submitVoicePrompt(String text){return submitVoicePromptInternal(text);}
            public void interruptVoiceReply(){stopReplyForVoice();}
            public void voiceAllow(Confirmations.Request request){voiceAllowRequest(request);}
            public void voiceDeny(Confirmations.Request request){voiceDenyRequest(request);}
            public void voiceAnswerAsk(Ask.Request request,String text){voiceAnswerRequest(request,text);}
            public void requestVoiceMic(){requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO},REQ_MIC);}
            public boolean hasVoiceMic(){return checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED;}
            public String toolTitle(Confirmations.Request request){return confirmationTitle(request);}
            public boolean otherAudioPlaying(){
                android.media.AudioManager am=(android.media.AudioManager)getSystemService(Context.AUDIO_SERVICE);
                if(am==null)return false;
                int mode=am.getMode();
                return am.isMusicActive()||mode==android.media.AudioManager.MODE_IN_CALL
                    ||mode==android.media.AudioManager.MODE_IN_COMMUNICATION;
            }
            public boolean phoneLocked(){return isLocked();}
            public void voiceShowChat(){showChat();}
            public void voiceShowFull(){showVoiceFull();}
            public void voiceToast(String message){toast(message);}
        });
        voice.setEngine(store.speechEngine);
        voice.setRecognitionEngine(store.recognitionEngine);
        launchProcessed=false;
        boolean restoredPending=false;
        if(b!=null){
            launchProcessed=b.getBoolean(STATE_LAUNCH_PROCESSED,false);
            ArrayList<Intent> savedPending=b.getParcelableArrayList(STATE_PENDING_LAUNCHES);
            boolean[] savedInitials=b.getBooleanArray(STATE_PENDING_INITIALS);
            if(savedPending!=null&&!savedPending.isEmpty()){
                for(int i=0;i<savedPending.size();i++){
                    boolean initial=savedInitials!=null&&i<savedInitials.length&&savedInitials[i];
                    Intent savedIntent=savedPending.get(i);
                    if(isWakeIntent(savedIntent)){ processWakeIntent(savedIntent,true); continue; }
                    pendingLaunches.add(new PendingIntentItem(savedIntent,initial));
                }
                restoredPending=!pendingLaunches.isEmpty();
            }
        }
        Intent launch=getIntent();
        boolean replay=Launch.replayBlocked(launchedFromHistory(launch),launchProcessed);
        if(!replay&&launch!=null){
            if(isWakeIntent(launch)) processOneIntent(new Intent(launch),true);
            else if(!restoredPending) pendingLaunches.add(new PendingIntentItem(new Intent(launch),true));
        }
        if(isLocked()){
            setIntent(cleanIntent());
            sessionsOpen=false;showChat();
        }else{
            boolean handled=!pendingLaunches.isEmpty()&&drainPendingLaunches();
            if(!handled){openCurrentSelection();showChat();}
            setIntent(cleanIntent());
            launchProcessed=true;
        }
        scheduleShortcuts();
        authUi.attach();
    }
    private static boolean launchedFromHistory(Intent intent){
        return intent!=null&&(intent.getFlags()&Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)!=0;
    }
    @Override protected void onSaveInstanceState(Bundle outState){
        super.onSaveInstanceState(outState);
        outState.putBoolean(STATE_LAUNCH_PROCESSED,launchProcessed);
        List<PendingIntentItem> items=pendingLaunches.snapshot();
        ArrayList<Intent> intents=new ArrayList<>();
        ArrayList<Boolean> initials=new ArrayList<>();
        for(PendingIntentItem item:items){
            if(isWakeIntent(item.intent))continue;
            intents.add(item.intent);initials.add(item.initial);
        }
        if(!intents.isEmpty()){
            boolean[] initialFlags=new boolean[initials.size()];
            for(int i=0;i<initials.size();i++)initialFlags[i]=initials.get(i);
            outState.putParcelableArrayList(STATE_PENDING_LAUNCHES,intents);
            outState.putBooleanArray(STATE_PENDING_INITIALS,initialFlags);
        }
    }
    private boolean isLocked(){
        android.app.KeyguardManager km=(android.app.KeyguardManager)getSystemService(KEYGUARD_SERVICE);
        return km!=null&&(km.isKeyguardLocked()||km.isDeviceLocked());
    }
    private void askNotificationOnce(){
        if(android.os.Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED
            &&!records.getBoolean("asked_notifications",false)){
            records.edit().putBoolean("asked_notifications",true).apply();
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},41);
        }
    }
    private void onUnlocked(){
        if(store==null)return;
        refreshFilesAccessUi();
        sessions.setAppVisible(true);
        boolean handledPending=drainPendingLaunches();
        if(!handledPending){
            if(!settings&&(runtime==null||runtime.closed)){
                openCurrentSelection();
                if(runtime!=null||chatList==null)showChat();
            }else if(!settings&&runtime!=null)sessions.setLooking(runtime);
        }
        launchProcessed=true;
        if(!settings){syncConfirmationUi();syncAskUi();renderTodo();}
        Store.Profile active=store.activeProfile();
        if(active!=null)copyOutboxFor(active.id,false);
        askNotificationOnce();
    }
    private boolean drainPendingLaunches(){
        if(isLocked()||store==null||drainingPendingLaunches)return false;
        drainingPendingLaunches=true;
        boolean handled=false;
        try{
            while(!isLocked()&&!pendingLaunches.isEmpty()){
                if(pendingWakePrompt!=null)break;
                PendingIntentItem item=pendingLaunches.poll();
                if(item==null)break;
                launchProcessed=true;
                if(isWakeIntent(item.intent)){processWakeIntent(item.intent,true);handled=true;continue;}
                if(processOneIntent(item.intent,item.initial))handled=true;
            }
        }finally{drainingPendingLaunches=false;}
        return handled;
    }
    private boolean processOneIntent(Intent launch,boolean initial){
        if(launch==null)return false;
        if(isShareAction(launch.getAction())){
            if(initial){openCurrentSelection();showChat();}
            handleShareIntent(launch);
            setIntent(withoutShare(launch));
            return true;
        }
        boolean handled=handleIncomingLaunch(launch,initial);
        if(handled)return true;
        if(initial){openCurrentSelection();showChat();return true;}
        return false;
    }
    private Intent cleanIntent(){
        Intent clean=new Intent(this,MainActivity.class);
        clean.setAction(Intent.ACTION_MAIN);
        clean.addCategory(Intent.CATEGORY_LAUNCHER);
        return clean;
    }
    private void clearPendingWakePrompt(){pendingWakePrompt=null;pendingWakeRuntime=null;pendingWakeSpoken=false;pendingWakeGuard=null;}
    private void deliverPendingWakePrompt(){
        if(pendingWakePrompt==null||pendingWakeRuntime==null)return;
        SessionRuntime r=pendingWakeRuntime;
        WakeGuard.Session pendingGuard=pendingWakeGuard;
        boolean restricted=Launch.pendingWakeRestricted(pendingGuard,sessions.phoneLockedNow());
        Launch.WakeDelivery delivery=Launch.wakeDelivery(r.closed,r.starting,r.ready,r.historyLoaded,restricted);
        if(delivery==Launch.WakeDelivery.WAIT)return;
        String prompt=pendingWakePrompt;
        boolean spoken=pendingWakeSpoken;
        WakeGuard.Speaker speaker=pendingGuard==null?WakeGuard.Speaker.MISMATCH:pendingGuard.speaker();
        String profileId=r.profileId;
        clearPendingWakePrompt();
        WakeGuard.Facts facts=new WakeGuard.Facts(restricted,speaker,()->sessions.phoneLockedNow());
        WakeGuard.Facts lockedFacts=new WakeGuard.Facts(true,speaker,()->sessions.phoneLockedNow());
        if(delivery==Launch.WakeDelivery.RESTRICTED){
            sessions.wakeCommand(this,profileId,prompt,facts);
            if(!drainingPendingLaunches)drainPendingLaunches();
            return;
        }
        if(delivery==Launch.WakeDelivery.FILL){
            if(runtime==r&&composer!=null&&composer.getText().length()==0){composer.setText(prompt);composer.setSelection(composer.getText().length());}
            else if(runtime==r&&composer==null)pendingComposerText=prompt;
            if(!drainingPendingLaunches)drainPendingLaunches();
            return;
        }
        if(spoken&&voice!=null&&voice.isActive())voice.onTypedPrompt();
        WakeGuard.Session guard=pendingGuard!=null?pendingGuard:WakeGuard.begin(facts).session();
        if(guard.restricted()){
            sessions.wakeCommand(this,profileId,prompt,lockedFacts);
            if(!drainingPendingLaunches)drainPendingLaunches();
            return;
        }
        boolean routed=sessions.routeSpokenIfEnabled(r,prompt,spoken,guard);
        if(!routed&&guard.restricted()){
            sessions.wakeCommand(this,profileId,prompt,lockedFacts);
            if(!drainingPendingLaunches)drainPendingLaunches();
            return;
        }
        boolean waited=false;
        if(!routed) waited=sessions.submitWakePrompt(r,prompt,spoken,guard);
        if(waited)toast("3 sessions are running — this prompt waits for a free slot");
        updateStatus();updateControls();updateBanner();
        if(!drainingPendingLaunches)drainPendingLaunches();
    }
    private boolean isWakeIntent(Intent intent){
        if(intent==null)return false;
        String token=intent.getStringExtra(Launch.EXTRA_TOKEN);
        boolean tokenOk=Launch.tokenMatches(LaunchAuth.token(this),token);
        return tokenOk&&intent.getBooleanExtra(Launch.EXTRA_INTERNAL_WAKE,false);
    }
    private WakeGuard.Facts wakeFacts(Intent intent,boolean lockedDetection){
        boolean locked=lockedDetection||sessions.phoneLockedNow();
        boolean extraLocked=intent!=null&&intent.getBooleanExtra(Launch.EXTRA_WAKE_LOCKED_AT_DETECTION,false);
        WakeGuard.Speaker speaker=Launch.wakeSpeaker(intent==null?null:intent.getStringExtra(Launch.EXTRA_WAKE_SPEAKER));
        return new WakeGuard.Facts(Launch.wakeLockedAtDetection(extraLocked,locked),speaker,()->sessions.phoneLockedNow());
    }
    private boolean processWakeIntent(Intent intent,boolean lockedDetection){
        if(intent==null||store==null)return false;
        boolean tokenOk=Launch.tokenMatches(LaunchAuth.token(this),intent.getStringExtra(Launch.EXTRA_TOKEN));
        if(!tokenOk||!intent.getBooleanExtra(Launch.EXTRA_INTERNAL_WAKE,false))return false;
        Launch.Request request=Launch.request(Launch.Source.WAKE,
            intent.getStringExtra(Launch.EXTRA_PROFILE_NAME),intent.getStringExtra(Launch.EXTRA_PROMPT),
            intent.getStringExtra(Launch.EXTRA_PROFILE_ID),null,intent.getStringExtra(Launch.EXTRA_MODE));
        Store.Profile profile=Launch.resolve(store,request);
        sessions.wakeCommand(this,profile==null?request.profileId:profile.id,request.prompt,
            wakeFacts(intent,lockedDetection));
        return true;
    }
    private boolean handleIncomingLaunch(Intent intent,boolean initial){
        if(intent==null||store==null)return false;
        String action=intent.getAction();
        String token=intent.getStringExtra(Launch.EXTRA_TOKEN);
        boolean tokenOk=Launch.tokenMatches(LaunchAuth.token(this),token);
        if(tokenOk){
            String approvalSkill=intent.getStringExtra(EXTRA_APPROVAL_SKILL);
            if(approvalSkill!=null&&!approvalSkill.isEmpty()){
                approvalsUi.showSkillApproval(approvalSkill);
                setIntent(cleanIntent());
                return true;
            }
            String approvalProposal=intent.getStringExtra(EXTRA_APPROVAL_PROPOSAL);
            if(approvalProposal!=null&&!approvalProposal.isEmpty()){
                approvalsUi.showProposal(approvalProposal);
                setIntent(cleanIntent());
                return true;
            }
            String approvalExtension=intent.getStringExtra(EXTRA_APPROVAL_EXTENSION);
            if(approvalExtension!=null&&!approvalExtension.isEmpty()){
                extensionsUi.showApproval(approvalExtension);
                setIntent(cleanIntent());
                return true;
            }
        }
        boolean launchAction=Launch.ACTION_LAUNCH.equals(action)
            ||(Intent.ACTION_VIEW.equals(action)&&intent.hasExtra(Launch.EXTRA_PROFILE_NAME));
        boolean internalWake=tokenOk&&intent.getBooleanExtra(Launch.EXTRA_INTERNAL_WAKE,false);
        boolean internalShortcut=tokenOk&&intent.getBooleanExtra(Launch.EXTRA_INTERNAL_SHORTCUT,false);
        Launch.Source source=Launch.classify(token!=null,tokenOk,internalWake,internalShortcut,launchAction);
        if(source==Launch.Source.NONE)return false;
        Launch.Request request=Launch.request(source,
            intent.getStringExtra(Launch.EXTRA_PROFILE_NAME),
            intent.getStringExtra(Launch.EXTRA_PROMPT),
            source==Launch.Source.PUBLIC?null:intent.getStringExtra(Launch.EXTRA_PROFILE_ID),
            source==Launch.Source.NOTIFICATION?intent.getStringExtra(Launch.EXTRA_SESSION_PATH):null,
            intent.getStringExtra(Launch.EXTRA_MODE));
        WakeGuard.Session wakeGuard=null;
        if(source==Launch.Source.WAKE){
            Store.Profile wakeProfile=Launch.resolve(store,request);
            WakeGuard.Start wake=sessions.wakeCommand(this,wakeProfile==null?request.profileId:wakeProfile.id,
                request.prompt,wakeFacts(intent,false));
            if(wake.restricted()){setIntent(cleanIntent());return true;}
            wakeGuard=wake.session();
        }
        if(Launch.isBringForward(request)){
            if(initial)return false;
            setIntent(cleanIntent());
            return true;
        }
        clearPendingWakePrompt();
        Store.Profile profile=Launch.resolve(store,request);
        if(profile==null){
            String shown=request.profileName!=null?request.profileName:request.profileId;
            showSettings();
            alert("Profile not found",shown==null?"No profile matches this launch.":"No profile named \""+shown+"\".");
            setIntent(cleanIntent());
            return true;
        }
        try{store.setActiveProfile(profile.id);}catch(Exception ex){toast(ex.getMessage()==null?"Could not select profile":ex.getMessage());}
        SessionRuntime next;
        if(Launch.usesExplicitSession(request)&&sessions.isSessionPath(profile.id,request.sessionPath)){
            next=sessions.openExisting(profile.id,request.sessionPath);
        }else{
            SessionRuntime unsaved=sessions.unsavedActive(profile.id);
            SessionRuntime last=unsaved!=null?unsaved:sessions.lastRuntime(profile.id);
            if(Launch.opensNewWhenBusy(source,last!=null&&last.isActive()))next=sessions.openNew(profile.id);
            else next=unsaved!=null?unsaved:sessions.openForProfile(profile.id);
        }
        if(next==null)state=activeKeyUnavailable()?KEY_WARNING:"Not configured";
        setRuntime(next);
        boolean voiceLaunch=next!=null&&Voice.MODE_VOICE.equals(Voice.launchMode(request.mode,profile.voiceMode));
        boolean willSendPrompt=request.prompt!=null&&Launch.sendsPrompt(request);
        if(voiceLaunch)voice.openFull(VoiceTurns.startsListeningOnLaunch(source)&&!willSendPrompt);
        else{voice.close();showChat();}
        if(request.prompt!=null){
            if(Launch.sendsPrompt(request)&&next!=null){
                pendingWakeRuntime=next;pendingWakePrompt=request.prompt;pendingWakeSpoken=voiceLaunch;
                pendingWakeGuard=wakeGuard!=null?wakeGuard:WakeGuard.begin(wakeFacts(intent,false)).session();
                deliverPendingWakePrompt();
            }else if(composer!=null){
                composer.setText(request.prompt);
                composer.setSelection(composer.getText().length());
            }else pendingComposerText=request.prompt;
        }
        setIntent(cleanIntent());
        return true;
    }
    private void registerUserPresent(){
        if(userPresentRegistered)return;
        IntentFilter filter=new IntentFilter(Intent.ACTION_USER_PRESENT);
        if(android.os.Build.VERSION.SDK_INT>=33)registerReceiver(userPresentReceiver,filter,Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(userPresentReceiver,filter);
        userPresentRegistered=true;
    }
    private void unregisterUserPresent(){
        if(!userPresentRegistered)return;
        try{unregisterReceiver(userPresentReceiver);}catch(Exception ignored){}
        userPresentRegistered=false;
    }
    void scheduleShortcuts(){
        if(android.os.Build.VERSION.SDK_INT<25||store==null)return;
        if(shortcutExecutor.isShutdown())return;
        final ArrayList<String[]> entries=new ArrayList<>();
        for(Store.Profile p:store.profiles)entries.add(new String[]{p.id,p.name});
        final String token=LaunchAuth.token(this);
        try{
            shortcutExecutor.execute(()->applyShortcuts(entries,token));
        }catch(Exception ignored){}
    }
    private void applyShortcuts(ArrayList<String[]> entries,String token){
        try{
            Context app=getApplicationContext();
            android.content.pm.ShortcutManager sm=(android.content.pm.ShortcutManager)app.getSystemService(Context.SHORTCUT_SERVICE);
            if(sm==null)return;
            int count=Launch.limit(entries.size(),sm.getMaxShortcutCountPerActivity());
            ArrayList<android.content.pm.ShortcutInfo> list=new ArrayList<>();
            for(int i=0;i<count;i++){
                String[] entry=entries.get(i);
                Intent launch=new Intent(app,MainActivity.class);
                launch.setAction(Launch.ACTION_LAUNCH);
                launch.putExtra(Launch.EXTRA_PROFILE_NAME,entry[1]);
                launch.putExtra(Launch.EXTRA_PROFILE_ID,entry[0]);
                launch.putExtra(Launch.EXTRA_TOKEN,token);
                launch.putExtra(Launch.EXTRA_INTERNAL_SHORTCUT,true);
                android.content.pm.ShortcutInfo info=new android.content.pm.ShortcutInfo.Builder(app,Launch.shortcutId(entry[0]))
                    .setShortLabel(entry[1]).setLongLabel(entry[1]).setIntent(launch)
                    .setIcon(android.graphics.drawable.Icon.createWithResource(app,app.getApplicationInfo().icon)).build();
                list.add(info);
            }
            sm.setDynamicShortcuts(list);
        }catch(Exception ignored){}
    }
    private void applyColors(){
        Palette p=Palette.of(getResources().getConfiguration());
        night=p.night;
        BG=p.bg;PANEL=p.panel;SUB=p.sub;LINE=p.line;FG=p.fg;MUTED=p.muted;PRIMARY=p.primary;INK=p.ink;GREEN=p.green;AMBER=p.amber;RED=p.red;AMBER_BG=p.amberBg;
        getTheme().applyStyle(getApplicationInfo().theme,true);
        Window w=getWindow();
        w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(BG));
        w.setStatusBarColor(BG);w.setNavigationBarColor(BG);
        int light=View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        int flags=w.getDecorView().getSystemUiVisibility();
        w.getDecorView().setSystemUiVisibility(night?flags&~light:flags|light);
    }
    @Override public void onConfigurationChanged(android.content.res.Configuration c){
        super.onConfigurationChanged(c);
        if(Palette.night(c)==night)return;
        applyColors();
        if(composer!=null&&composer.getText().length()>0)pendingComposerText=composer.getText().toString();
        if(redraw!=null)redraw.run();
    }
    int dp(float d){return (int)(d*getResources().getDisplayMetrics().density+.5f);}
    GradientDrawable shape(int color,int border,int radius){
        GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));if(border!=0)d.setStroke(dp(1),border); return d;
    }
    LinearLayout column(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    LinearLayout row(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.HORIZONTAL);l.setGravity(Gravity.CENTER_VERTICAL);return l;}
    TextView text(String value,int size,int color,boolean bold){
        TextView t=new TextView(this);t.setText(value);t.setTextSize(size);t.setTextColor(color);if(bold)t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);return t;
    }
    void pad(View v,int x,int y){v.setPadding(dp(x),dp(y),dp(x),dp(y));}
    void space(LinearLayout l,int n){View v=new View(this);l.addView(v,new LinearLayout.LayoutParams(1,dp(n)));}
    void expand(LinearLayout r,View v){r.addView(v,new LinearLayout.LayoutParams(0,-2,1));}
    TextView button(String s,boolean primary,Runnable action){
        TextView t=text(s,14,primary?INK:FG,true);t.setBackground(shape(primary?PRIMARY:PANEL,primary?0:LINE,8));pad(t,13,11);t.setGravity(Gravity.CENTER);t.setClickable(true);t.setOnClickListener(v->action.run());return t;
    }
    // A square button showing only an icon; the description is what it is called.
    ImageView iconButton(int icon,String description,boolean primary,Runnable action){
        ImageView v=new ImageView(this);v.setImageDrawable(new Icons(icon,primary?INK:FG,dp(20)));v.setContentDescription(description);
        v.setBackground(shape(primary?PRIMARY:PANEL,primary?0:LINE,8));pad(v,11,11);v.setClickable(true);v.setFocusable(true);v.setOnClickListener(x->action.run());return v;
    }
    // A rounded badge; a status gets a dot of its colour.
    TextView pill(String s,int color){
        TextView t=text(s,12,color,false);t.setBackground(shape(0,LINE,20));pad(t,9,3);return t;
    }
    void dot(TextView t,int color){
        GradientDrawable d=shape(color,0,4);d.setShape(GradientDrawable.OVAL);d.setBounds(0,0,dp(7),dp(7));
        t.setCompoundDrawables(d,null,null,null);t.setCompoundDrawablePadding(dp(6));
    }
    // The track of a segmented button, and one of its choices.
    LinearLayout segmented(){LinearLayout r=row();r.setBackground(shape(SUB,0,8));pad(r,4,4);return r;}
    void segment(TextView chip,boolean selected){
        chip.setGravity(Gravity.CENTER);chip.setClickable(true);chip.setSelected(selected);
        chip.setBackground(shape(selected?PANEL:0,0,6));chip.setElevation(selected?dp(1):0);
    }
    // The shape of a sheet that rises from the bottom edge.
    GradientDrawable sheetShape(){
        GradientDrawable d=shape(PANEL,LINE,0);float r=dp(16);d.setCornerRadii(new float[]{r,r,r,r,0,0,0,0});return d;
    }
    // Shows a dialog as a bottom sheet.
    AlertDialog sheet(AlertDialog.Builder b){AlertDialog d=b.show();asSheet(d);return d;}
    void asSheet(android.app.Dialog d){
        Window w=d.getWindow();if(w==null)return;
        w.setGravity(Gravity.BOTTOM);w.setBackgroundDrawable(sheetShape());w.setLayout(-1,-2);
    }
    void marginLeft(LinearLayout row,View v,int x){LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-2,-2);p.leftMargin=dp(x);row.addView(v,p);}
    LinearLayout card(){LinearLayout c=column();pad(c,15,13);c.setBackground(shape(PANEL,LINE,11));c.setClickable(true);return c;}
    TextView heading(String s){TextView t=text(s.toUpperCase(Locale.ROOT),11,MUTED,true);t.setLetterSpacing(.08f);pad(t,2,10);return t;}
    void alert(String title,String message){sheet(new AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton("OK",null));}
    private void base(){
        if(extensionsUi!=null)extensionsUi.onScreenReplaced();
        if(voice!=null)voice.clearViews();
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
        uiHandler.removeCallbacks(confirmTickRunnable);
        uiHandler.removeCallbacks(askTickRunnable);
        shownGate=null;pickingRule=false;pickedArgs.clear();
        shownAsk=null;
        confirmOverlay=null; confirmCountdown=null; askOverlay=null; askCountdown=null; todoBox=null;
        bannerRow=null; bannerLabel=null; bannerRuntime=null;
        filesAccessStatus=null; filesAccessButton=null;
        drawer=null;
        composer=null; send=null; stop=null; status=null; chatList=null; scroll=null; modelLabel=null; if(chatViews!=null)chatViews.closeViewer(); chatViews=null;
    }
    private String exportFolder(Store.Profile p){
        if(p==null)return "profile";
        return p.documentsFolder==null||p.documentsFolder.isEmpty()?WorkspaceFiles.profileFolderName(p.name):p.documentsFolder;
    }
    private File profileDir(Store.Profile p){return new File(new File(getFilesDir(),"profiles"),Engine.safeId(p.id));}
    private static Map<String,String> profileExtras(Store.Profile profile){
        Map<String,String> extra=new LinkedHashMap<>();
        extra.put("profileId",profile.id);extra.put("name",profile.name);extra.put("prompt",profile.systemPrompt);
        extra.put("provider",profile.providerId);extra.put("model",profile.model);extra.put("thinking",profile.thinking);extra.put("schema",Store.SCHEMA);
        extra.put("voiceMode",profile.voiceMode);extra.put("voiceName",profile.voiceName);extra.put("voiceLanguage",profile.voiceLanguage);
        extra.put("routeSimpleCommands",profile.routeSimpleCommands?"1":"0");
        extra.put("routeVoice",profile.routeVoice);
        return extra;
    }
    private File workspaceDir(Store.Profile p){return new File(profileDir(p),"workspace");}
    private File sessionDir(Store.Profile p){return new File(profileDir(p),"sessions");}
    private File indexFile(Store.Profile p){return new File(sessionDir(p),".index");}
    private SessionIndex indexFor(Store.Profile p){return SessionIndex.load(indexFile(p));}
    private void saveIndex(Store.Profile p,SessionIndex index){try{index.save(indexFile(p));}catch(IOException ignored){}}
    String date(long time){return DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT).format(new Date(time));}
    private SessionRuntime currentConfirmationsRuntime(){return runtime!=null&&!runtime.closed?runtime:null;}
    private Confirmations currentConfirmations(){SessionRuntime r=currentConfirmationsRuntime();return r==null?null:r.confirmations;}
    private Ask currentAsks(){SessionRuntime r=currentConfirmationsRuntime();return r==null?null:r.asks;}
    private void resetConfirmUiState(){
        uiHandler.removeCallbacks(confirmTickRunnable);
        shownGate=null;pickingRule=false;pickedArgs.clear();
        removeConfirmOverlay();
        uiHandler.removeCallbacks(askTickRunnable);
        shownAsk=null;
        removeAskOverlay();
    }
    void openCurrentSelection(){
        resetConfirmUiState();
        Store.Profile active=store==null?null:store.activeProfile();
        if(active==null){runtime=null;state=activeKeyUnavailable()?KEY_WARNING:"Not configured";sessions.focus(null);sessions.setLooking(null);return;}
        SessionRuntime next;
        if(newSessionSelected)next=sessions.openNew(active.id);
        else if(currentSessionPath!=null&&!currentSessionPath.isEmpty())next=sessions.openExisting(active.id,currentSessionPath);
        else next=sessions.openForProfile(active.id);
        if(voice!=null&&runtime!=next&&voice.isActive())voice.close();
        runtime=next;
        if(next==null){state=activeKeyUnavailable()?KEY_WARNING:"Not configured";sessions.focus(null);sessions.setLooking(null);return;}
        currentSessionPath=next.sessionPath==null?"":next.sessionPath;
        newSessionSelected=next.sessionPath==null;
        sessions.focus(next);
        if(!settings)sessions.setLooking(next);
    }
    private void setRuntime(SessionRuntime next){
        resetConfirmUiState();
        if(voice!=null&&runtime!=next&&voice.isActive())voice.close();
        runtime=next;
        if(next!=null){
            currentSessionPath=next.sessionPath==null?"":next.sessionPath;
            newSessionSelected=next.sessionPath==null;
            sessions.focus(next);
            if(!settings)sessions.setLooking(next);
        }else{
            sessions.focus(null);
            sessions.setLooking(null);
        }
    }
    String runtimeState(){
        if(runtime!=null){
            if(runtime.status!=null&&!runtime.status.isEmpty())return runtime.status;
            return runtime.ready?"Engine ready":(runtime.starting?"Starting engine…":"Engine");
        }
        if(activeKeyUnavailable())return activeNeedsSignIn()?"Needs sign-in — configure again":KEY_WARNING;
        return state;
    }
    private void updateStatus(){
        if(status==null)return;
        String s=runtimeState();
        ChatModel.Item turn=runtime==null?null:runtime.chat.openTurn();
        // With thinking hidden, the status bar is where it shows.
        boolean thinking=turn!=null&&turn.thinkingNow()&&!store.showThinking;
        status.setText(thinking?"Thinking…":s);
        boolean bad=activeKeyUnavailable()||s.contains("error")||s.contains("Error")||s.contains("timeout")||s.contains("failed")||s.contains("not loaded");
        boolean good=runtime!=null&&(runtime.ready||runtime.running||runtime.queued)&&!activeKeyUnavailable();
        status.setTextColor(bad?RED:(good?GREEN:MUTED));
    }
    void applyProfileChange(String profileId,boolean restartRunning,Runnable after){
        deleting=true;resetConfirmUiState();
        sessions.applyProfileChange(profileId,restartRunning,()->afterSessionChange(after));
    }
    void applyProviderChange(String providerId,Runnable after){
        deleting=true;resetConfirmUiState();
        sessions.applyProviderChange(providerId,()->afterSessionChange(after));
    }
    void applyServerChange(String serverId,Runnable after){
        deleting=true;resetConfirmUiState();
        sessions.restartUsing(serverId,()->afterSessionChange(after));
    }
    void removeSkillAndQuarantine(String skillId,Runnable after){
        if(deleting){toast("Wait for the change to finish");return;}
        deleting=true;resetConfirmUiState();
        sessions.restartUsingSkill(skillId,()->{
            String error=null;
            try{sessions.skills.remove(skillId,quarantine);}
            catch(Exception ex){error=ex.getMessage()==null?"The skill could not be removed.":ex.getMessage();}
            sessions.syncApprovals();
            deleting=false;
            if(runtime==null||runtime.closed)openCurrentSelection();
            else sessions.focus(runtime);
            if(error!=null)alert("Skill error",error);
            if(after!=null)after.run();
        });
    }
    void removeExtensionAndQuarantine(String extensionId,Runnable after){
        if(deleting){toast("Wait for the change to finish");return;}
        deleting=true;resetConfirmUiState();
        sessions.restartUsingExtension(extensionId,()->{
            String error=null;
            try{sessions.extensions.remove(extensionId,quarantine);}
            catch(Exception ex){error=ex.getMessage()==null?"The extension could not be removed.":ex.getMessage();}
            sessions.syncApprovals();
            deleting=false;
            if(runtime==null||runtime.closed)openCurrentSelection();
            else sessions.focus(runtime);
            if(error!=null)alert("Extension error",error);
            if(after!=null)after.run();
        });
    }
    interface ProposalDone { void done(String error); }

    void applyProposal(final Proposals.Proposal proposal, final Set<Integer> selected, final ProposalDone done) {
        if (deleting) { done.done("Wait for the change to finish."); return; }
        final LinkedHashSet<Integer> effective = Proposals.effectiveSelection(proposal, selected);
        try { Proposals.validateApply(store, proposal, effective); }
        catch (Exception ex) {
            done.done(ex.getMessage() == null ? "The proposal could not be applied." : ex.getMessage());
            return;
        }
        deleting = true; resetConfirmUiState();
        final List<String> deleted = Proposals.deletedProfileIds(store, proposal, effective);
        final List<String> removed = Proposals.removedSkillIds(proposal, effective);
        final List<String> removedExtensions = Proposals.removedExtensionIds(proposal, effective);
        closeForProposal(deleted, removed, removedExtensions, 0, 0, 0, () -> finishProposalApply(proposal, effective, done));
    }

    private void closeForProposal(final List<String> deleted, final List<String> removed,
            final List<String> removedExtensions, final int di, final int ri, final int ei, final Runnable after) {
        if (di < deleted.size()) {
            sessions.cancelTimedForProfile(deleted.get(di));
            sessions.closeProfile(deleted.get(di), true,
                () -> closeForProposal(deleted, removed, removedExtensions, di + 1, ri, ei, after));
        } else if (ri < removed.size()) {
            sessions.restartUsingSkill(removed.get(ri),
                () -> closeForProposal(deleted, removed, removedExtensions, di, ri + 1, ei, after));
        } else if (ei < removedExtensions.size()) {
            sessions.restartUsingExtension(removedExtensions.get(ei),
                () -> closeForProposal(deleted, removed, removedExtensions, di, ri, ei + 1, after));
        } else after.run();
    }

    private void finishProposalApply(final Proposals.Proposal proposal, final Set<Integer> effective,
            final ProposalDone done) {
        String error = null;
        Proposals.Result result = null;
        try {
            result = Proposals.apply(store, sessions.skills, sessions.extensions, quarantine, proposal, effective, (s, profile) -> {
                Map<String,String> extra = profileExtras(profile);
                Quarantine.Item item = quarantine.put(profileDir(profile), Quarantine.KIND_PROFILE, profile.name, extra);
                try { s.removeProfile(profile.id); }
                catch (Exception ex) {
                    try { quarantine.restore(item); } catch (IOException ignored) {}
                    throw ex;
                }
            });
        } catch (Proposals.ApplyError ex) {
            result = ex.partial;
            error = ex.getMessage() == null ? "The proposal could not be applied." : ex.getMessage();
        } catch (Exception ex) {
            error = ex.getMessage() == null ? "The proposal could not be applied." : ex.getMessage();
        }
        if (error == null) {
            try {
                store.removeProposal(proposal.id);
                publishGuard();
            } catch (Exception ex) {
                error = ex.getMessage() == null ? "The proposal could not be finished." : ex.getMessage();
            }
        }
        if (result != null) {
            scheduleShortcuts();
            sessions.syncApprovals();
        }
        final Proposals.Result applied = result;
        final String failure = error;
        final ArrayList<String> changed = new ArrayList<>();
        if (applied != null) for (String id : applied.changedProfiles)
            if (!applied.createdProfiles.contains(id) && !applied.deletedProfiles.contains(id)
                && store.findProfile(id) != null) changed.add(id);
        Runnable finish = () -> {
            deleting = false;
            if (runtime == null || runtime.closed) {
                currentSessionPath = ""; newSessionSelected = false; openCurrentSelection();
            } else sessions.focus(runtime);
            done.done(failure);
        };
        if (applied != null) refreshProposalProfiles(changed, 0, applied, finish);
        else finish.run();
    }

    private void refreshProposalProfiles(final List<String> changed, final int index,
            final Proposals.Result result, final Runnable after) {
        if (index >= changed.size()) { after.run(); return; }
        String id = changed.get(index);
        sessions.applyProfileChange(id, result.restartProfiles.contains(id),
            () -> refreshProposalProfiles(changed, index + 1, result, after));
    }

    private void afterSessionChange(Runnable after){
        deleting=false;
        if(runtime==null||runtime.closed)openCurrentSelection();
        else sessions.focus(runtime);
        if(after!=null)after.run();
    }
    private boolean activeNeedsSignIn(){
        if(store==null)return false;
        Store.Provider provider=store.providerFor(store.activeProfile());
        return provider!=null&&provider.needsSignIn();
    }
    private boolean activeKeyUnavailable(){
        if(store==null)return false;
        Store.Profile active=store.activeProfile();
        Store.Provider provider=store.providerFor(active);
        return provider!=null&&(provider.keyError||provider.needsSignIn());
    }
    void showChat(){
        settingsUi.left();settings=false;base();redraw=this::showChat;
        LinearLayout header=row();pad(header,20,16);
        LinearLayout name=column();
        name.addView(text("Agent Lab",20,FG,true));
        Store.Profile active=store.activeProfile();
        modelLabel=text(active==null?"Pi-Bolt · No profile":"Pi-Bolt · "+active.name+" · "+active.model,12,MUTED,false);modelLabel.setMaxLines(1);modelLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);name.addView(modelLabel);
        name.setClickable(true);
        name.setOnClickListener(v->{if(deleting){toast("Wait for the deletion to finish");return;}settingsUi.profilesFromChat();});
        expand(header,name);
        marginLeft(header,iconButton(Icons.PLUS,"New",false,this::newSessionClicked),8);
        marginLeft(header,iconButton(Icons.HISTORY,"Sessions",false,()->{if(deleting){toast("Wait for the deletion to finish");return;}showSessions();}),8);
        marginLeft(header,iconButton(Icons.SETTINGS,"Settings",false,()->{if(deleting){toast("Wait for the deletion to finish");return;}showSettings();}),8);
        root.addView(header);
        bannerRow=row();pad(bannerRow,20,10);bannerRow.setBackground(shape(AMBER_BG,LINE,11));bannerLabel=text("",13,AMBER,true);expand(bannerRow,bannerLabel);
        TextView openBanner=button("Open",false,this::openBannerRuntime);openBanner.setTextSize(12);marginLeft(bannerRow,openBanner,8);
        bannerRow.setVisibility(View.GONE);root.addView(bannerRow);
        LinearLayout statusBar=row();pad(statusBar,20,8);
        status=text(runtimeState(),13,MUTED,false);expand(statusBar,status);
        TextView tool=pill("Grants active",GREEN);dot(tool,GREEN);statusBar.addView(tool);root.addView(statusBar);
        scroll=new ScrollView(this);scroll.setFillViewport(true);
        chatList=column();pad(chatList,18,16);scroll.addView(chatList);
        chatViews=new ChatViews(this,scroll,chatList);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        renderChat();
        LinearLayout bottom=column();pad(bottom,16,12);
        todoBox=column();bottom.addView(todoBox);renderTodo();
        LinearLayout voiceSlot=column();bottom.addView(voiceSlot);
        if(voice!=null)voice.attachBarSlot(voiceSlot);
        LinearLayout input=row();
        input.addView(iconButton(Icons.MIC,"Mic",false,this::micClicked));
        marginLeft(input,iconButton(Icons.ATTACH,"Attach",false,this::pickAttachments),6);
        composer=new EditText(this);composer.setTextColor(FG);composer.setHintTextColor(MUTED);composer.setTextSize(15);composer.setHint("Message agent…");composer.setBackground(shape(PANEL,LINE,11));pad(composer,13,10);
        composer.setMinLines(1);composer.setMaxLines(5);composer.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        if(pendingComposerText!=null){composer.setText(pendingComposerText);composer.setSelection(composer.getText().length());pendingComposerText=null;}
        LinearLayout.LayoutParams composerParams=new LinearLayout.LayoutParams(0,-2,1);composerParams.leftMargin=dp(6);input.addView(composer,composerParams);
        send=iconButton(Icons.SEND,"Send",true,this::sendPrompt);marginLeft(input,send,8);
        stop=iconButton(Icons.STOP,"Stop",false,this::stopCurrent);marginLeft(input,stop,8);
        bottom.addView(input);space(bottom,6);
        slashRefresh=SlashUi.attach(this,bottom,bottom.indexOfChild(input),composer,()->runtime==null?null:runtime.slashCommands());
        bottom.addView(text("Remote inference · Local execution · Saved sessions",11,MUTED,false));
        root.addView(bottom);if(sessionsOpen)addSessionsDrawer(false);sessions.setLooking(runtime);updateStatus();updateControls();updateBanner();syncConfirmationUi();syncAskUi();
        if(voice!=null)voice.onRuntimeChanged();
    }
    private void newSessionClicked(){
        if(deleting){toast("Wait for the deletion to finish");return;}
        Store.Profile active=store.activeProfile();
        if(active==null){showSettings();return;}
        newSessionSelected=true;currentSessionPath="";
        SessionRuntime next=sessions.openNew(active.id);
        setRuntime(next);
        if(next==null)state=activeKeyUnavailable()?KEY_WARNING:"Not configured";
        showChat();
    }
    private void stopCurrent(){if(runtime!=null)sessions.stop(runtime);}
    private void updateBanner(){
        if(bannerRow==null||settings)return;
        SessionRuntime first=null;boolean firstAsk=false;int count=0;
        for(SessionRuntime r:sessions.pendingConfirmations()){
            if(runtime!=null&&r==runtime&&sessions.isLookingAt(r))continue;
            if(first==null)first=r;count++;
        }
        for(SessionRuntime r:sessions.pendingAsks()){
            if(runtime!=null&&r==runtime&&sessions.isLookingAt(r))continue;
            if(first==null){first=r;firstAsk=true;}count++;
        }
        if(first==null||count==0){bannerRow.setVisibility(View.GONE);bannerRuntime=null;return;}
        bannerRuntime=first;
        bannerLabel.setText(count==1?(firstAsk?SessionNotices.askBannerText(first.profileName):SessionNotices.bannerText(first.profileName)):SessionNotices.bannerTextMultiple(count));
        bannerRow.setVisibility(View.VISIBLE);
    }
    private void openBannerRuntime(){
        SessionRuntime r=bannerRuntime;
        if(r==null||r.closed){updateBanner();return;}
        Store.Profile profile=store.findProfile(r.profileId);
        if(profile==null){updateBanner();return;}
        try{store.setActiveProfile(profile.id);}catch(Exception ignored){}
        currentSessionPath=r.sessionPath==null?"":r.sessionPath;newSessionSelected=r.sessionPath==null;
        setRuntime(r);sessionsOpen=false;showChat();
    }
    private void renderChat(){
        if(settings||chatList==null)return;
        ChatModel chat=runtime==null?noChat:runtime.chat;
        if(!chat.isEmpty()){chatViews.show(chat,store.showThinking);return;}
        chatViews.show(noChat,store.showThinking);
        chatList.removeAllViews();
        space(chatList,30);
        TextView logo=text(">_",32,MUTED,true);logo.setTypeface(Typeface.MONOSPACE,Typeface.BOLD);chatList.addView(logo);space(chatList,12);
        chatList.addView(text("Your local agent.",29,FG,true));space(chatList,8);
        TextView sub=text("Connect a provider, then grant the tools a profile may use. Calls under Ask appear here for confirmation.",15,MUTED,false);sub.setLineSpacing(dp(3),1f);chatList.addView(sub);
        space(chatList,22);
        LinearLayout card=column();pad(card,16,16);card.setBackground(shape(PANEL,LINE,11));card.addView(text("Tools are granted per profile",16,FG,true));space(card,6);card.addView(text("Open a profile to switch on its tool areas. Reading defaults to Allow; changes default to Ask.",14,MUTED,false));chatList.addView(card);
        if(runtime==null){space(chatList,16);chatList.addView(button("Configure inference →",true,this::showSettings));}
    }
    private Runnable slashRefresh;
    private void updateControls(){
        if(settings||send==null)return;
        if(slashRefresh!=null)slashRefresh.run();
        boolean active=runtime!=null&&(runtime.running||runtime.queued);
        send.setVisibility(active?View.GONE:View.VISIBLE);stop.setVisibility(active?View.VISIBLE:View.GONE);
        send.setAlpha(runtime!=null&&runtime.ready?1f:.5f);
    }
    private String profileNotReadyReason(Store.Profile p){
        if(p==null)return "Add a profile first.";
        Store.Provider provider=store.providerFor(p);
        if(provider==null)return "Choose a provider for "+p.name+".";
        if(provider.needsSignIn())return "Sign in to "+provider.label()+" in Settings.";
        if(provider.keyError)return "The key for "+provider.label()+" is unavailable. Update the provider in Settings.";
        if(p.model==null||p.model.isEmpty())return "Choose a model for "+p.name+".";
        return "This profile is not ready. Check its provider and model in Settings.";
    }
    private void sendPrompt(){
        Store.Profile active=store.activeProfile();
        if(runtime==null||runtime.closed){
            if(!sessions.canConfigure(active==null?"":active.id)){
                toast(profileNotReadyReason(active));showSettings();return;
            }
            openCurrentSelection();
            if(runtime==null){showSettings();return;}
            showChat();
        }
        if(!runtime.ready){toast(runtime.starting?"Engine is starting":"Engine unavailable; open Settings to reconnect");return;}
        if(runtime.running||runtime.queued||runtime.routePlanning())return;
        String t=composer.getText().toString().trim();if(t.isEmpty())return;
        composer.setText("");((InputMethodManager)getSystemService(Context.INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(composer.getWindowToken(),0);
        if(voice!=null)voice.onTypedPrompt();
        if(chatViews!=null)chatViews.follow();
        boolean waited=!sessions.routeSpokenIfEnabled(runtime,t,false)&&sessions.submitPrompt(runtime,t);
        if(waited)toast("3 sessions are running — this prompt waits for a free slot");
        updateStatus();updateControls();updateBanner();
    }
    void hideKeyboard(EditText e){((InputMethodManager)getSystemService(Context.INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(e.getWindowToken(),0);}
    void hideKeyboardIfAny(){View focus=getCurrentFocus();if(focus!=null)((InputMethodManager)getSystemService(Context.INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(focus.getWindowToken(),0);}

    private void pickAttachments(){
        if(deleting){toast("Wait for the deletion to finish");return;}
        if(store.activeProfile()==null){toast("Add a profile first");showSettings();return;}
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);
        try{startActivityForResult(intent,REQ_ATTACH);}
        catch(Exception e){toast("No file picker is available");}
    }
    private String displayName(Uri uri){
        String name=null;
        try(Cursor cursor=getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){
            if(cursor!=null&&cursor.moveToFirst()){
                int index=cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if(index>=0)name=cursor.getString(index);
            }
        }catch(Exception ignored){}
        if(name==null||name.trim().isEmpty())name=uri.getLastPathSegment();
        return name;
    }
    private static boolean isShareAction(String action){
        return Intent.ACTION_SEND.equals(action)||Intent.ACTION_SEND_MULTIPLE.equals(action);
    }
    private static Intent withoutShare(Intent intent){
        Intent clean=new Intent(intent);
        clean.setAction(Intent.ACTION_MAIN);
        clean.removeExtra(Intent.EXTRA_STREAM);
        clean.setClipData(null);
        return clean;
    }
    private boolean handleShareIntent(Intent intent){
        if(intent==null)return false;
        String action=intent.getAction();
        if(!isShareAction(action))return false;
        ArrayList<Uri> uris=new ArrayList<>();
        Bundle extras=intent.getExtras();
        Object raw=extras==null?null:extras.get(Intent.EXTRA_STREAM);
        if(raw instanceof Uri)uris.add((Uri)raw);
        else if(raw instanceof Iterable){for(Object item:(Iterable<?>)raw)if(item instanceof Uri)uris.add((Uri)item);}
        else if(raw instanceof Object[]){for(Object item:(Object[])raw)if(item instanceof Uri)uris.add((Uri)item);}
        if(uris.isEmpty()){toast("Share a content file to Agent Lab to add it to inbox/");return true;}
        copyUrisToInbox(uris,"Shared");
        return true;
    }
    private boolean isAllowedShareUri(Uri uri){
        return uri!=null&&WorkspaceFiles.allowedShareUri(uri.getScheme(),uri.getAuthority(),getPackageName());
    }
    private void copyUrisToInbox(List<Uri> uris,String action){
        if(deleting){toast("Wait for the deletion to finish");return;}
        Store.Profile active=store.activeProfile();
        if(active==null){toast("Add a profile first");return;}
        ArrayList<Uri> accepted=new ArrayList<>();
        for(Uri uri:uris)if(isAllowedShareUri(uri))accepted.add(uri);
        if(accepted.isEmpty()){toast("Only content files can be added to inbox/");return;}
        final File workspace=workspaceDir(active);
        final String verb=action.toLowerCase(Locale.ROOT);
        for(Uri uri:accepted){
            final Uri source=uri;
            new Thread(()->{
                String label="the file";
                try{
                    String name=displayName(source);
                    label=WorkspaceFiles.safeName(name,"file");
                    InputStream in=getContentResolver().openInputStream(source);
                    if(in==null)throw new IOException("Could not open the file");
                    File dest;
                    try(InputStream stream=in){dest=WorkspaceFiles.copyIntoInbox(workspace,name,stream);}
                    final String saved=dest.getName();
                    runOnUiThread(()->{if(!isDestroyed())toast(action+" "+saved+" to inbox/");});
                }catch(Exception e){
                    final String shown=label;
                    runOnUiThread(()->{if(!isDestroyed())toast("Could not "+verb+" "+shown+" to inbox/");});
                }
            },"copy-inbox").start();
        }
    }
    private void copyOutboxFor(final String profileId,final boolean report){
        Store.Profile profile=store==null?null:store.findProfile(profileId);
        if(profile==null)return;
        final String folder=exportFolder(profile);
        Outbox.copyAsync(this,profileId,folder,(result,count,failed,error)->{
            if(isDestroyed())return;
            if(result==Outbox.COPIED){
                String message="Copied "+count+" file"+(count==1?"":"s")+" to Documents/AgentLab/"+folder+"/";
                if(failed>0)message+=" ("+failed+" failed: "+(error==null?"unknown error":error)+")";
                toast(message);
            }else if(result==Outbox.NEED_PERMISSION&&report){
                long now=System.currentTimeMillis();
                if(now-outboxPermissionToastAt>60000){
                    outboxPermissionToastAt=now;
                    toast("Allow all files access in Settings to copy outbox files");
                }
            }else if(result==Outbox.FAILED){
                String message="Could not copy outbox: "+(error==null?"unknown error":error);
                if(failed>1)message+=" ("+failed+" files failed)";
                toast(message);
            }
        });
    }
    void requestAllFilesAccess(){
        if(Outbox.hasAllFilesAccess(this)){toast("All files access is already allowed");return;}
        if(Build.VERSION.SDK_INT>=30){
            try{
                Intent intent=new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,Uri.parse("package:"+getPackageName()));
                startActivityForResult(intent,REQ_ALL_FILES);
                return;
            }catch(Exception ignored){}
            try{startActivityForResult(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),REQ_ALL_FILES);return;}
            catch(Exception e){toast("Open system settings to allow all files access");return;}
        }
        requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE},REQ_WRITE_STORAGE);
    }
    private void refreshFilesAccessUi(){
        updateFilesAccessText();
    }
    void updateFilesAccessText(){
        if(filesAccessStatus==null&&filesAccessButton==null)return;
        boolean allowed=Outbox.hasAllFilesAccess(this);
        Store.Profile active=store.activeProfile();
        String folder=exportFolder(active);
        String folderPath="Documents/AgentLab/"+folder+"/";
        if(filesAccessStatus!=null){
            filesAccessStatus.setTextColor(allowed?GREEN:AMBER);
            filesAccessStatus.setText(allowed?"On. Outbox files are copied to "+folderPath
                :"Off. Outbox files are not copied out yet; without it they stay in the workspace. Allow all files access to copy them to "+folderPath);
        }
        if(filesAccessButton!=null)filesAccessButton.setText(allowed?"All files access settings":"Allow all files access");
    }
    // ---- Settings: the shell and its screens are in SettingsUi and Screens ----

    void showSettings(){settingsUi.home();}
    boolean inSettings(){return settings;}
    // A bare page for one Settings screen; the shell draws the header and the form.
    LinearLayout settingsBase(){
        if(!settings&&voice!=null)voice.close();
        sessionsOpen=false;settings=true;base();redraw=settingsUi::refresh;sessions.setLooking(null);
        return root;
    }
    SettingsSearch.Facts facts(){
        SettingsSearch.Facts f=new SettingsSearch.Facts();
        f.wakeWords=WakeControl.loadStore(this).wakeWords();
        f.listening=WakeControl.isRunning();
        f.filesAccess=Outbox.hasAllFilesAccess(this);
        f.retentionDays=retentionDays;
        f.deletedItems=quarantine.list().size();
        sessions.ensureTimed(this);
        f.timedCommands=sessions.timed==null?0:sessions.timed.entries().size();
        f.version=version();
        return f;
    }
    String version(){
        try{return getPackageManager().getPackageInfo(getPackageName(),0).versionName;}
        catch(Exception e){return "";}
    }
    void setRetention(int days){
        retentionDays=days;records.edit().putInt("quarantine_retention_days",days).apply();
        if(days>0){try{quarantine.purgeBefore(System.currentTimeMillis()-days*86400000L);}catch(IOException ignored){}}
    }
    String assistantProfileId(){return getSharedPreferences(AssistantSession.PREFS,MODE_PRIVATE).getString(AssistantSession.KEY_PROFILE,"");}
    void setAssistantProfile(String id){getSharedPreferences(AssistantSession.PREFS,MODE_PRIVATE).edit().putString(AssistantSession.KEY_PROFILE,id).apply();}
    void openAssistantSetting(){
        try{startActivity(new Intent(android.provider.Settings.ACTION_VOICE_INPUT_SETTINGS));}
        catch(RuntimeException e){toast("Open Android Settings, Apps, Default apps");}
    }
    List<String[]> speechEngines(){return voice==null?new ArrayList<String[]>():voice.engines();}
    void setSpeechEngine(String engine){store.setSpeechEngine(engine);if(voice!=null)voice.setEngine(engine);}
    void setRecognitionEngine(String engine){
        store.setRecognitionEngine(engine);
        if(voice!=null)voice.setRecognitionEngine(store.recognitionEngine);
    }
    String sherpaModelSummary(){return SherpaModelManager.summary(this);}
    void checkRecognition(String language,TextView result){
        if(voice==null)return;
        result.setTextColor(MUTED);result.setText("Checking "+language+"…");
        voice.checkModelForSettings(language,(state,message)->runOnUiThread(()->{
            if(isDestroyed())return;
            result.setText(message);
            result.setTextColor(state==VoiceIO.Input.MODEL_READY?GREEN
                :(state==VoiceIO.Input.MODEL_UNSUPPORTED||state==VoiceIO.Input.MODEL_ERROR?RED:MUTED));
        }));
    }
    void downloadRecognition(String language,TextView result){
        if(voice==null)return;
        result.setTextColor(MUTED);result.setText("Downloading speech model…");
        voice.downloadModelForSettings(language,(state,message)->runOnUiThread(()->{
            if(isDestroyed())return;
            result.setText(message);
            result.setTextColor(state==VoiceIO.Input.MODEL_READY?GREEN
                :(state==VoiceIO.Input.MODEL_UNSUPPORTED||state==VoiceIO.Input.MODEL_ERROR?RED:MUTED));
            if(state==VoiceIO.Input.MODEL_READY)settingsUi.refresh();
        }));
    }
    void deleteSherpaModel(TextView result){
        result.setTextColor(MUTED);result.setText("Deleting speech model…");
        SherpaModelManager.delete(this,()->runOnUiThread(()->{
            if(isDestroyed())return;
            if(voice!=null)voice.modelDeleted();
            result.setText("Speech model deleted.");
            result.setTextColor(MUTED);
            settingsUi.refresh();
        }));
    }
    void switchProfile(String id){
        try{
            store.setActiveProfile(id);currentSessionPath="";newSessionSelected=false;
            openCurrentSelection();sessionsOpen=false;showChat();
        }catch(Exception ex){toast(ex.getMessage());}
    }
    private Engine catalogEngine(){
        if(catalogEngine==null)catalogEngine=new Engine(this,new Engine.Listener(){
            public void event(JSONObject e){}
            public void status(String msg){}
            public void failure(String msg){}
            public void skills(SkillCopies copies){}
            public void extensions(ExtensionCopies copies){}
        });
        return catalogEngine;
    }

    List<ModelCatalog.Provider> engineProviders(){return engineProviderList;}
    ModelCatalog.Provider engineProviderInfo(String id){
        if(engineProviderList==null||id==null)return null;
        for(ModelCatalog.Provider p:engineProviderList)if(id.equals(p.id))return p;
        return null;
    }

    String providerLoadError(){return providerLoadError;}

    void loadEngineProviders(final Runnable done){
        if(engineProviderList!=null){if(done!=null)done.run();return;}
        if(loadingEngineProviders){if(done!=null)providerWaiters.add(done);return;}
        loadingEngineProviders=true;providerLoadError=null;
        if(done!=null)providerWaiters.add(done);
        catalogEngine().listProviders((providers,error)->runOnUiThread(()->{
            loadingEngineProviders=false;
            if(!isDestroyed()){
                if(error==null&&providers!=null)engineProviderList=providers;
                else providerLoadError=error==null?"Could not load providers.":error;
            }
            ArrayList<Runnable> waiters=new ArrayList<>(providerWaiters);providerWaiters.clear();
            for(Runnable r:waiters)r.run();
        }));
    }

    void onAuthFinished(String providerId,boolean signedIn,boolean credentialChanged,String message){
        if(message!=null&&!message.isEmpty())toast(message);
        if(credentialChanged){
            modelCache.remove(providerId);
            applyProviderChange(providerId,()->{
                if(isDestroyed())return;
                if(settings)settingsUi.refresh();
                else{updateStatus();updateControls();}
            });
        }else if(settings){
            settingsUi.refresh();
        }else{
            updateStatus();updateControls();
        }
        if(runtime!=null)sessions.notifyRuntime(runtime);
    }

    void loadModels(final Store.Provider provider,final boolean refresh,final String modelHint,final ModelsLoaded callback){
        if(provider==null){callback.done(null,"Choose a provider.");return;}
        if(provider.custom()){callback.done(new ArrayList<ModelCatalog.Model>(),null);return;}
        if(provider.isOAuth()){
            if(provider.needsSignIn()){callback.done(null,"Sign in again.");return;}
            final Store.Provider snapshot=provider;
            new Thread(()->{
                try{
                    final String payload=sessions.auth==null?null:sessions.auth.catalogPayload(snapshot.id);
                    catalogEngine().listModelsOAuth(snapshot.engineId(),payload,modelHint,refresh,(models,error)->runOnUiThread(()->{
                        if(isDestroyed())return;
                        if(error==null)modelCache.put(snapshot.id,models);
                        callback.done(models,error);
                    }));
                }catch(AuthManager.AuthError ex){
                    runOnUiThread(()->{if(!isDestroyed())callback.done(null,ex.getMessage());});
                }
            },"pi-models-login").start();
            return;
        }
        catalogEngine().listModels(provider.engineId(),provider.base,provider.key,provider.fields,modelHint,refresh,(models,error)->runOnUiThread(()->{
            if(isDestroyed())return;
            if(error==null)modelCache.put(provider.id,models);
            callback.done(models,error);
        }));
    }

    String testModelForProvider(String providerId,String engineId,boolean custom){
        if(providerId!=null){
            Store.Profile active=store.activeProfile();
            if(active!=null&&providerId.equals(active.providerId)&&active.model!=null&&!active.model.isEmpty())return active.model;
            for(Store.Profile p:store.profiles)
                if(providerId.equals(p.providerId)&&p.model!=null&&!p.model.isEmpty())return p.model;
            List<ModelCatalog.Model> cached=modelCache.get(providerId);
            if(cached!=null&&!cached.isEmpty())return cached.get(0).id;
        }
        if(custom)return "test-model";
        if(engineId!=null&&engineProviderList!=null)for(ModelCatalog.Provider info:engineProviderList)
            if(engineId.equals(info.id)){
                List<ModelCatalog.Model> visible=ModelCatalog.visibleModels(info);
                if(!visible.isEmpty())return visible.get(0).id;
            }
        return null;
    }

    void showModelSelector(String title,final Store.Provider provider,String currentModel,boolean typedOnly,final ModelPick callback){
        if(provider==null){toast("Choose a provider first");return;}
        if(typedOnly||provider.custom()){
            String note=provider.custom()?"Type the model ID for this Custom endpoint."
                :"The engine's provider list gives chat models only, so type the decision/extraction model ID.";
            LinearLayout box=column();pad(box,20,10);
            box.addView(text(note,13,MUTED,false));space(box,8);
            final EditText input=new EditText(this);input.setSingleLine(true);input.setTextSize(15);input.setTextColor(FG);
            input.setHintTextColor(MUTED);input.setHint("Model ID");input.setText(currentModel==null?"":currentModel);
            input.setBackground(shape(PANEL,LINE,10));pad(input,13,12);box.addView(input);
            final AlertDialog[] holder=new AlertDialog[1];
            holder[0]=sheet(new AlertDialog.Builder(this).setTitle(title).setView(box)
                .setNegativeButton("Cancel",null).setPositiveButton("Use",null));
            holder[0].setOnShowListener(d->{});
            holder[0].getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                try{
                    String model=Store.checkModel(input.getText().toString());
                    holder[0].dismiss();
                    callback.picked(model,provider.custom()&&!typedOnly?new ArrayList<>(Arrays.asList(Store.THINKING)):null);
                }catch(Exception ex){input.setError(ex.getMessage()==null?"Enter a valid model ID.":ex.getMessage());}
            });
            return;
        }
        final LinearLayout box=column();pad(box,18,8);
        final EditText search=new EditText(this);search.setSingleLine(true);search.setTextSize(15);search.setTextColor(FG);
        search.setHintTextColor(MUTED);search.setHint("Search models or type an ID");
        search.setBackground(shape(PANEL,LINE,10));pad(search,12,10);box.addView(search);space(box,8);
        final TextView status=text("",12,MUTED,false);box.addView(status);space(box,6);
        final TextView refresh=button("Refresh models",false,()->{});
        box.addView(refresh);space(box,6);
        final LinearLayout list=column();
        ScrollView scroll=new ScrollView(this);scroll.addView(list);
        int maxHeight=Math.max(dp(110),Math.min(dp(280),(int)(getResources().getDisplayMetrics().heightPixels*0.35f)));
        box.addView(scroll,new LinearLayout.LayoutParams(-1,maxHeight));
        final List<ModelCatalog.Model>[] models=new List[]{modelCache.get(provider.id)};
        final String[] listError={null};
        final AlertDialog[] holder=new AlertDialog[1];
        final boolean[] active={true};
        final Runnable[] render={null};
        render[0]=()->{
            if(isDestroyed()||!active[0])return;
            list.removeAllViews();
            final List<ModelCatalog.Model> all=models[0];
            final String q=search.getText().toString().trim();
            if(!q.isEmpty()){
                TextView use=button("Use model ID · "+q,false,()->{
                    try{
                        String model=Store.checkModel(q);
                        holder[0].dismiss();callback.picked(model,null);
                    }catch(Exception ex){search.setError(ex.getMessage()==null?"Enter a valid model ID.":ex.getMessage());}
                });
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(6);list.addView(use,lp);
            }
            if(all==null){
                if(listError[0]!=null){status.setTextColor(RED);status.setText(listError[0]);}
                else if(status.getText().length()==0){status.setTextColor(MUTED);status.setText("Loading models…");}
                return;
            }
            List<ModelCatalog.Model> filtered=ModelCatalog.searchModels(all,q);
            if(filtered.isEmpty()){
                status.setTextColor(MUTED);
                status.setText(all.isEmpty()?"No chat models listed for this provider. Type an ID above.":"No matching models. Type an ID above to use it.");
                return;
            }
            status.setTextColor(MUTED);
            int max=60;
            status.setText("Tap a model; type to search."+(filtered.size()>max?" Showing "+max+" of "+filtered.size()+".":""));
            for(int i=0;i<filtered.size()&&i<max;i++){
                final ModelCatalog.Model m=filtered.get(i);
                LinearLayout row=column();pad(row,12,10);row.setBackground(shape(PANEL,LINE,10));row.setClickable(true);
                row.addView(text(m.name,14,FG,true));space(row,2);
                String sub=m.id+(m.reasoning?" · reasoning":"");
                row.addView(text(sub,11,MUTED,false));
                row.setOnClickListener(v->{
                    holder[0].dismiss();
                    callback.picked(m.id,m.thinkingLevels);
                });
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(5);list.addView(row,lp);
            }
        };
        search.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(android.text.Editable s){render[0].run();}
        });
        refresh.setOnClickListener(v->{
            if(provider.keyError){status.setTextColor(RED);status.setText("Stored key unavailable. Update the provider first.");return;}
            refresh.setEnabled(false);refresh.setText("Refreshing…");status.setTextColor(MUTED);status.setText("Refreshing models…");
            loadModels(provider,true,currentModel,(loaded,error)->{
                refresh.setEnabled(true);refresh.setText("Refresh models");
                if(isDestroyed()||!active[0])return;
                if(error!=null){
                    listError[0]=error;
                    status.setTextColor(RED);status.setText("Refresh failed: "+error);
                    return;
                }
                models[0]=loaded;listError[0]=null;render[0].run();
            });
        });
        holder[0]=new AlertDialog.Builder(this).setTitle(title).setView(box)
            .setNegativeButton("Cancel",null).create();
        holder[0].setOnDismissListener(d->active[0]=false);
        holder[0].show();asSheet(holder[0]);
        if(models[0]==null){
            if(provider.keyError){
                listError[0]="Stored key unavailable. Type an ID above or update the provider.";
                status.setTextColor(RED);status.setText(listError[0]);
                render[0].run();
            }else{
                status.setTextColor(MUTED);status.setText("Loading models…");
                loadModels(provider,false,currentModel,(loaded,error)->{
                    if(isDestroyed()||!active[0])return;
                    if(error!=null){
                        listError[0]=error;
                        status.setTextColor(RED);status.setText(error);
                        render[0].run();
                        return;
                    }
                    models[0]=loaded;listError[0]=null;render[0].run();
                });
            }
        }else render[0].run();
    }

    void confirm(String title,String message,Runnable action){
        sheet(new AlertDialog.Builder(this).setTitle(title).setMessage(message).setNegativeButton("Cancel",null)
            .setPositiveButton("Delete",(dialog,which)->action.run()));
    }
    private void showSessions(){
        if(voice!=null&&voice.isActive())voice.close();
        if(composer!=null){hideKeyboard(composer);composer.clearFocus();}
        sessionsOpen=true;addSessionsDrawer(true);
    }
    private void closeSessions(){
        sessionsOpen=false;
        View closing=drawer;drawer=null;
        if(closing==null)return;
        root.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        ViewGroup layers=(ViewGroup)closing;
        View scrim=layers.getChildAt(0),panel=layers.getChildAt(1);
        scrim.setClickable(false);
        scrim.animate().alpha(0f).setDuration(160);
        panel.animate().translationX(-panel.getWidth()).setDuration(160).withEndAction(()->frame.removeView(closing));
    }
    // Redraws the chat behind the menu without losing what was typed.
    private void refreshSessions(){
        if(composer!=null&&composer.getText().length()>0)pendingComposerText=composer.getText().toString();
        showChat();
    }
    private void addSessionsDrawer(boolean slide){
        if(drawer!=null)frame.removeView(drawer);
        FrameLayout layers=new FrameLayout(this);
        View scrim=new View(this);scrim.setBackgroundColor(0x99000000);scrim.setContentDescription("Close sessions");
        scrim.setOnClickListener(v->closeSessions());
        layers.addView(scrim,new FrameLayout.LayoutParams(-1,-1));
        int width=Math.min(dp(340),(int)(getResources().getDisplayMetrics().widthPixels*.86f));
        LinearLayout panel=column();panel.setBackgroundColor(BG);panel.setClickable(true);
        layers.addView(panel,new FrameLayout.LayoutParams(width,-1,Gravity.LEFT));
        fillSessions(panel);
        drawer=layers;frame.addView(layers,new FrameLayout.LayoutParams(-1,-1));
        root.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        if(slide){
            scrim.setAlpha(0f);scrim.animate().alpha(1f).setDuration(200);
            panel.setTranslationX(-width);panel.animate().translationX(0).setDuration(200).setInterpolator(new android.view.animation.DecelerateInterpolator());
        }
    }
    private void fillSessions(LinearLayout panel){
        LinearLayout bar=row();pad(bar,16,14);expand(bar,text("Sessions",22,FG,true));bar.addView(iconButton(Icons.CLOSE,"Close",false,this::closeSessions));panel.addView(bar);
        ScrollView sv=new ScrollView(this);LinearLayout form=column();pad(form,16,4);sv.addView(form);panel.addView(sv,new LinearLayout.LayoutParams(-1,0,1));
        Store.Profile active=store.activeProfile();
        if(active==null){form.addView(text("Add a profile first.",14,MUTED,false));return;}
        form.addView(text(active.name,16,FG,true));space(form,3);
        form.addView(text("A resumed session uses the profile's current settings.",12,MUTED,false));space(form,12);
        form.addView(button("New session",true,()->{
            if(deleting){toast("Wait for the deletion to finish");return;}
            newSessionSelected=true;currentSessionPath="";
            SessionRuntime next=sessions.openNew(active.id);setRuntime(next);
            if(next==null)state=activeKeyUnavailable()?KEY_WARNING:"Not configured";
            sessionsOpen=false;showChat();
        }));space(form,14);
        List<SessionIndex.Session> savedSessions=indexFor(active).scan(sessionDir(active));
        if(savedSessions.isEmpty()){form.addView(text("No saved sessions yet.",14,MUTED,false));space(form,10);return;}
        for(SessionIndex.Session session:savedSessions){
            boolean current=runtime!=null&&runtime.sessionPath!=null&&session.file.getPath().equals(runtime.sessionPath);
            // The whole card opens the session; deleting is the small cross beside it.
            LinearLayout r=row();pad(r,12,10);r.setBackground(shape(current?SUB:PANEL,LINE,10));
            LinearLayout names=column();
            TextView title=text(session.displayTitle(),14,FG,true);title.setMaxLines(2);title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            names.addView(title);space(names,3);
            names.addView(text(date(session.lastUsed)+(current?" · Open now":""),12,current?GREEN:MUTED,false));
            expand(r,names);
            marginLeft(r,iconButton(Icons.TRASH,"Delete session",false,()->deleteSession(active,session,current)),8);
            r.setClickable(true);r.setOnClickListener(v->{
                if(deleting){toast("Wait for the deletion to finish");return;}
                if(current){closeSessions();return;}
                newSessionSelected=false;currentSessionPath=session.file.getPath();
                SessionRuntime next=sessions.openExisting(active.id,currentSessionPath);setRuntime(next);
                if(next==null)state=activeKeyUnavailable()?KEY_WARNING:"Not configured";
                sessionsOpen=false;showChat();
            });
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(8);form.addView(r,lp);
        }
    }
    private void deleteSession(Store.Profile profile,SessionIndex.Session session,boolean current){
        if(deleting){toast("Wait for the deletion to finish");return;}
        confirm("Delete session?","\""+session.displayTitle()+"\" moves to quarantine. No agent can read it.",()->{
            deleting=true;resetConfirmUiState();
            sessions.closeSession(profile.id,session.file.getPath(),true,()->{
                try{
                    Map<String,String> extra=new LinkedHashMap<>();
                    extra.put("profileId",profile.id);extra.put("title",session.title);
                    extra.put("lastUsed",Long.toString(session.lastUsed));
                    quarantine.put(session.file,Quarantine.KIND_SESSION,session.displayTitle(),extra);
                    SessionIndex index=indexFor(profile);index.forget(session.file.getName());saveIndex(profile,index);
                    File profileDir=sessions.profileDir(profile.id);
                    if(profileDir!=null)RouteTrace.delete(profileDir,RouteSessions.sessionIdFromName(session.file.getName()));
                }catch(IOException ex){
                    deleting=false;
                    alert("Delete error",ex.getMessage());
                    if(current){currentSessionPath="";newSessionSelected=true;openCurrentSelection();}
                    refreshSessions();
                    return;
                }
                if(current){currentSessionPath="";newSessionSelected=true;openCurrentSelection();}
                deleting=false;
                refreshSessions();
            });
        });
    }
    void deleteProfile(Store.Profile profile){
        if(deleting){toast("Wait for the deletion to finish");return;}
        if(Builder.isBuiltin(profile)){toast("The built-in Builder cannot be deleted");return;}
        confirm("Delete profile?","\""+profile.name+"\" and its sessions move to quarantine. No agent can read it.",()->{
            boolean active=profile.id.equals(store.activeProfileId);
            deleting=true;resetConfirmUiState();
            sessions.cancelTimedForProfile(profile.id);
            sessions.closeProfile(profile.id,true,()->{
                Quarantine.Item item=null;
                try{
                    Map<String,String> extra=profileExtras(profile);
                    // A profile that was never opened has no directory yet; the entry must still be restorable.
                    item=quarantine.put(profileDir(profile),Quarantine.KIND_PROFILE,profile.name,extra);
                    store.removeProfile(profile.id);
                    scheduleShortcuts();
                }catch(Exception ex){
                    if(item!=null){try{quarantine.restore(item);}catch(IOException ignored){}}
                    deleting=false;
                    alert("Delete error",ex.getMessage());
                    if(active){openCurrentSelection();}
                    settingsUi.refresh();
                    return;
                }
                if(active){currentSessionPath="";newSessionSelected=false;runtime=null;openCurrentSelection();}
                deleting=false;
                settingsUi.draft("profile:"+profile.id).remove("profile",profile.id);
                if(settingsUi.at("profile:"+profile.id)||settingsUi.at("profile:"+profile.id+"/:"))settingsUi.open("category:"+SettingsSearch.PROFILES);
                else settingsUi.refresh();
            });
        });
    }
    void restore(Quarantine.Item item){
        if(Quarantine.KIND_PROFILE.equals(item.kind))restoreProfile(item);
        else if(Quarantine.KIND_SKILL.equals(item.kind))restoreSkill(item);
        else if(Quarantine.KIND_EXTENSION.equals(item.kind))restoreExtension(item);
        else restoreSession(item);
    }
    private void restoreSkill(Quarantine.Item item){
        try{
            Store.Skill skill=sessions.skills.restore(item,quarantine);
            toast("Restored skill "+skill.name+" to the shared list");
            settingsUi.refresh();
        }catch(Exception ex){
            alert("Restore error",ex.getMessage()==null?"The skill could not be restored.":ex.getMessage());
            settingsUi.refresh();
        }
    }
    private void restoreExtension(Quarantine.Item item){
        try{
            Store.Extension ext=sessions.extensions.restore(item,quarantine);
            sessions.syncApprovals();
            toast("Restored extension "+ext.displayName()+" to the shared list");
            settingsUi.refresh();
        }catch(Exception ex){
            alert("Restore error",ex.getMessage()==null?"The extension could not be restored.":ex.getMessage());
            settingsUi.refresh();
        }
    }
    void publishGuard(){
        String error=sessions.publishGuard();
        if(error!=null)alert("Command guard","Running sessions do not protect this profile yet. Stop them. "+error);
    }
    private void restoreProfile(Quarantine.Item item){
        String id=item.extra("profileId"), provider=store.resolveProviderId(item.extra("provider"));
        if(store.findProfile(id)!=null){alert("Restore error","That profile record still exists.");return;}
        if(store.findProvider(provider)==null){alert("Restore error","Its provider no longer exists. Add the provider first.");return;}
        try{
            quarantine.restore(item);
            try{
                store.restoreProfile(id,item.extra("name"),item.extra("prompt"),provider,item.extra("model"),
                    Store.savedThinking(item.extra("thinking"),item.extra("schema")),
                    item.extra("voiceMode"),item.extra("voiceName"),item.extra("voiceLanguage"),
                    "1".equals(item.extra("routeSimpleCommands")),item.extra("routeVoice"));
            }catch(Exception ex){
                // Put the files back so a failed record write does not orphan them.
                try{quarantine.put(new File(item.originalPath),Quarantine.KIND_PROFILE,item.label,item.extras());}catch(IOException ignored){}
                alert("Restore error",ex.getMessage());settingsUi.refresh();return;
            }
            scheduleShortcuts();
            publishGuard();
            Store.Profile active=store.activeProfile();
            if(active!=null&&active.id.equals(id)&&(runtime==null||runtime.closed)){
                newSessionSelected=false;currentSessionPath="";
                openCurrentSelection();
            }
            settingsUi.refresh();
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
            settingsUi.refresh();
        }catch(IOException ex){alert("Restore error",ex.getMessage());}
    }
    void confirmShellGrant(Runnable apply,Runnable redraw){
        sheet(new AlertDialog.Builder(this).setTitle("Grant the shell?")
            .setMessage("A profile with bash is fully trusted. It can reach the provider key, all app data, shared storage, its own grants and the network. There is no sandbox. The command guard catches plain mistakes only; it is not a security boundary.")
            .setNegativeButton("Cancel",null)
            .setPositiveButton("Grant bash",(d,w)->{apply.run();redraw.run();})
            .setOnDismissListener(d->redraw.run()));
    }
    // Android access is asked for when a phone tool is switched on; a call asks again if it is missing.
    void requestPhoneAccess(List<String> tools){
        LinkedHashSet<String> access=new LinkedHashSet<>();
        for(String name:tools){PhoneTools.Tool t=PhoneTools.tool(name);if(t!=null)access.addAll(t.access);}
        if(!access.isEmpty())sessions.needAccess(this,new ArrayList<>(access),store.confirmTimeoutSeconds,error->{});
    }
    private void syncConfirmationUi(){
        Confirmations c=currentConfirmations();
        Confirmations.Request request=c!=null?c.pending():null;
        if(request==null||settings){
            shownGate=null;pickingRule=false;pickedArgs.clear();
            uiHandler.removeCallbacks(confirmTickRunnable);
            removeConfirmOverlay();
            if(voice!=null)voice.onConfirmation(null);
            return;
        }
        if(frame==null)return;
        if(request!=shownGate||confirmOverlay==null){
            shownGate=request;pickingRule=false;pickedArgs.clear();
            gateShownMs=SystemClock.elapsedRealtime();
            showConfirmSheet();
            updateConfirmCountdown();
            uiHandler.removeCallbacks(confirmTickRunnable);
            uiHandler.postDelayed(confirmTickRunnable,200);
        }else updateConfirmCountdown();
        if(voice!=null)voice.onConfirmation(request);
    }
    private void afterDecision(){
        if(runtime!=null)sessions.confirmationChanged(runtime);
        syncConfirmationUi();
    }
    private void allowOnce(){
        Confirmations c=currentConfirmations();if(c==null||!sheetTakesTaps())return;
        c.allowOnce();afterDecision();
    }
    private void allowForSession(){
        Confirmations c=currentConfirmations();if(c==null||!sheetTakesTaps())return;
        c.allowForSession();afterDecision();
    }
    private void denyCurrent(){
        Confirmations c=currentConfirmations();if(c==null||!sheetTakesTaps())return;
        c.deny(Confirmations.DENY_REASON);afterDecision();
    }
    // A sheet that has only just appeared may be catching a tap meant for the one before it.
    private boolean sheetTakesTaps(){return Confirmations.takesTaps(gateShownMs,SystemClock.elapsedRealtime());}
    private void answerAlwaysRun(){
        if(!sheetTakesTaps())return;
        Confirmations c=currentConfirmations();
        Confirmations.Request pending=c==null?null:c.pending();
        if(pending==null||pickedArgs.isEmpty())return;
        Store.Profile profile=runtime==null?null:store.findProfile(runtime.profileId);
        if(profile==null){c.deny("No agent profile is active.");afterDecision();return;}
        LinkedHashMap<String,String> chosen=new LinkedHashMap<>();
        for(Map.Entry<String,String> entry:pending.canonicalArgs.entrySet())
            if(pickedArgs.contains(entry.getKey()))chosen.put(entry.getKey(),entry.getValue());
        try{store.addRule(profile.id,pending.tool,chosen);}
        catch(Exception ex){c.deny(ex.getMessage()==null?"The confirmation could not be saved.":ex.getMessage());afterDecision();return;}
        c.allowOnce();
        afterDecision();
    }
    private void startRulePicker(){
        Confirmations c=currentConfirmations();
        Confirmations.Request pending=c==null?null:c.pending();
        if(pending==null||pending.guarded()||pending.canonicalArgs.isEmpty())return;
        pickingRule=true;pickedArgs.clear();rebuildConfirmSheet();
    }
    private void tickConfirm(){
        Confirmations c=currentConfirmations();
        if(c==null||!c.hasPending()){syncConfirmationUi();return;}
        updateConfirmCountdown();
        uiHandler.postDelayed(confirmTickRunnable,200);
    }
    private void updateConfirmCountdown(){
        Confirmations c=currentConfirmations();
        if(confirmCountdown==null||c==null||!c.hasPending())return;
        confirmCountdown.setText("Refused in "+c.remainingSeconds()+" s if you don't answer");
    }
    private void removeConfirmOverlay(){
        if(confirmOverlay!=null){
            if(confirmOverlay.getParent() instanceof ViewGroup)((ViewGroup)confirmOverlay.getParent()).removeView(confirmOverlay);
            confirmOverlay=null;
        }
        confirmCountdown=null;
    }
    private void rebuildConfirmSheet(){
        Confirmations c=currentConfirmations();
        if(frame!=null&&c!=null&&c.pending()!=null)showConfirmSheet();
    }
    private void showConfirmSheet(){
        Confirmations c=currentConfirmations();
        Confirmations.Request pending=c==null?null:c.pending();
        if(frame==null||pending==null||settings)return;
        removeConfirmOverlay();
        // The sheet must not wait behind the output viewer while its countdown runs.
        if(chatViews!=null)chatViews.closeViewer();
        FrameLayout dim=new FrameLayout(this);dim.setBackgroundColor(0x99000000);dim.setClickable(true);
        ScrollView sv=new ScrollView(this);
        LinearLayout sheet=column();pad(sheet,18,18);sheet.setBackground(sheetShape());sheet.setClickable(true);
        sv.addView(sheet);
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM);
        dim.addView(sv,lp);
        frame.addView(dim,new FrameLayout.LayoutParams(-1,-1));
        confirmOverlay=dim;
        if(pickingRule)buildRulePicker(sheet,pending);else buildConfirmSheet(sheet,pending);
    }
    private void buildConfirmSheet(LinearLayout sheet,Confirmations.Request g){
        if(g.guarded()){buildGuardSheet(sheet,g);return;}
        PhoneTools.Tool phone=PhoneTools.tool(g.tool);
        String title=phone!=null?PhoneTools.question(g.tool,g.phoneArgs!=null?g.phoneArgs:g.displayArgs,g.phoneTarget)
            :"Allow "+mcpUi.describe(runtime==null?null:store.findProfile(runtime.profileId),g.tool)+"?";
        sheet.addView(text(title,20,FG,true));space(sheet,4);
        sheet.addView(text("Tool · "+g.tool,12,MUTED,false));space(sheet,10);
        if(g.displayArgs.isEmpty())sheet.addView(text("No arguments.",14,MUTED,false));
        // A phone tool's important arguments come first and large, the rest small.
        ArrayList<String> keys=new ArrayList<>(g.displayArgs.keySet());
        if(phone!=null)keys.sort(Comparator.comparingInt(k->{int i=phone.mainArgs.indexOf(k);return i<0?phone.mainArgs.size():i;}));
        for(String key:keys){
            boolean main=phone==null||phone.mainArgs.contains(key);
            String shown=Grants.clipForSheet(g.displayArgs.get(key));
            sheet.addView(text(key,11,MUTED,true));space(sheet,4);
            TextView value=text(shown.isEmpty()?"(empty)":shown,phone==null?16:main?19:13,main?FG:MUTED,false);
            value.setTypeface(Typeface.MONOSPACE);value.setTextIsSelectable(true);value.setLineSpacing(dp(2),1f);
            value.setBackground(shape(SUB,0,8));pad(value,10,8);sheet.addView(value);space(sheet,8);
        }
        space(sheet,4);
        if(g.note!=null&&!g.note.isEmpty()){
            TextView note=text(g.note,13,AMBER,false);note.setLineSpacing(dp(2),1f);sheet.addView(note);space(sheet,8);
        }
        addFull(sheet,button("Once",true,this::allowOnce),6);
        LinearLayout middle=row();
        TextView forSession=button("For this session",false,this::allowForSession);
        TextView always=button("Always for…",false,()->{if(!pickingRule)startRulePicker();});
        always.setAlpha(g.canonicalArgs.isEmpty()?.45f:1f);always.setEnabled(!g.canonicalArgs.isEmpty());
        LinearLayout.LayoutParams p1=new LinearLayout.LayoutParams(0,-2,1);middle.addView(forSession,p1);
        LinearLayout.LayoutParams p2=new LinearLayout.LayoutParams(0,-2,1);p2.leftMargin=dp(6);middle.addView(always,p2);
        addFull(sheet,middle,6);
        TextView deny=button("Deny",false,this::denyCurrent);deny.setTextColor(RED);addFull(sheet,deny,4);
        confirmCountdown=text("",12,MUTED,false);confirmCountdown.setGravity(Gravity.CENTER);pad(confirmCountdown,0,8);sheet.addView(confirmCountdown);
    }
    private void buildGuardSheet(LinearLayout sheet,Confirmations.Request g){
        sheet.addView(text("Command guard stopped this",20,FG,true));space(sheet,4);
        sheet.addView(text("Tool · "+g.tool,12,MUTED,false));space(sheet,10);
        if(g.guardReason!=null&&!g.guardReason.isEmpty()){
            TextView reason=text(g.guardReason,14,AMBER,false);reason.setLineSpacing(dp(2),1f);sheet.addView(reason);space(sheet,8);
        }
        if(g.guardRuleId!=null&&!g.guardRuleId.isEmpty()){
            sheet.addView(text("Guard rule · "+g.guardRuleId,11,MUTED,false));space(sheet,8);
        }
        if(g.displayArgs.isEmpty())sheet.addView(text("No arguments.",14,MUTED,false));
        else for(Map.Entry<String,String> entry:g.displayArgs.entrySet()){
            sheet.addView(text(entry.getKey(),11,MUTED,true));space(sheet,4);
            TextView value=text(entry.getValue().isEmpty()?"(empty)":entry.getValue(),16,FG,false);
            value.setTypeface(Typeface.MONOSPACE);value.setTextIsSelectable(true);value.setLineSpacing(dp(2),1f);
            value.setBackground(shape(SUB,0,8));pad(value,10,8);sheet.addView(value);space(sheet,8);
        }
        space(sheet,4);
        // Deny takes the bottom slot, where it is on the ordinary sheet.
        TextView run=button("Run anyway",false,this::allowOnce);run.setTextColor(RED);addFull(sheet,run,6);
        addFull(sheet,button("Deny",true,this::denyCurrent),4);
        confirmCountdown=text("",12,MUTED,false);confirmCountdown.setGravity(Gravity.CENTER);pad(confirmCountdown,0,8);sheet.addView(confirmCountdown);
    }
    private void buildRulePicker(LinearLayout sheet,Confirmations.Request g){
        sheet.addView(text("Always for "+g.tool+"?",19,FG,true));space(sheet,4);
        sheet.addView(text("Tick the arguments that must match. Unticked arguments can be anything; a different value for a ticked argument still asks.",13,MUTED,false));space(sheet,10);
        for(Map.Entry<String,String> entry:g.canonicalArgs.entrySet()){
            final String key=entry.getKey();
            CheckBox box=new CheckBox(this);
            box.setText(key+" = "+oneLine(Grants.clipForSheet(Grants.display(entry.getValue())),100));
            box.setTextSize(14);box.setTextColor(FG);box.setChecked(pickedArgs.contains(key));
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
    private void syncAskUi(){
        Ask a=currentAsks();
        Ask.Request request=a==null?null:a.pending();
        if(request==null||settings){
            shownAsk=null;
            uiHandler.removeCallbacks(askTickRunnable);
            removeAskOverlay();
            if(voice!=null)voice.onAsk(null);
            return;
        }
        if(frame==null)return;
        if(request!=shownAsk||askOverlay==null){
            shownAsk=request;
            showAskSheet();
            updateAskCountdown();
            uiHandler.removeCallbacks(askTickRunnable);
            uiHandler.postDelayed(askTickRunnable,200);
        }else updateAskCountdown();
        if(voice!=null)voice.onAsk(request);
    }
    private void afterAskDecision(){
        if(runtime!=null)sessions.askChanged(runtime);
        syncAskUi();
    }
    private void answerAsk(String text){
        Ask a=currentAsks();
        if(a==null)return;
        if(text==null)a.cancel();else a.answer(text);
        afterAskDecision();
    }
    private void tickAsk(){
        Ask a=currentAsks();
        if(a==null||!a.hasPending()){syncAskUi();return;}
        updateAskCountdown();
        uiHandler.postDelayed(askTickRunnable,200);
    }
    private void updateAskCountdown(){
        Ask a=currentAsks();
        if(askCountdown==null||a==null||!a.hasPending())return;
        askCountdown.setText("No answer in "+a.remainingSeconds()+" s is taken as no answer");
    }
    private void removeAskOverlay(){
        if(askOverlay!=null){
            if(askOverlay.getParent() instanceof ViewGroup)((ViewGroup)askOverlay.getParent()).removeView(askOverlay);
            askOverlay=null;
        }
        askCountdown=null;
    }
    private void showAskSheet(){
        Ask a=currentAsks();
        Ask.Request pending=a==null?null:a.pending();
        if(frame==null||pending==null||settings)return;
        removeAskOverlay();
        if(chatViews!=null)chatViews.closeViewer();
        FrameLayout dim=new FrameLayout(this);dim.setBackgroundColor(0x99000000);dim.setClickable(true);
        ScrollView sv=new ScrollView(this);
        LinearLayout sheet=column();pad(sheet,18,18);sheet.setBackground(sheetShape());sheet.setClickable(true);
        sv.addView(sheet);
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM);
        dim.addView(sv,lp);
        frame.addView(dim,new FrameLayout.LayoutParams(-1,-1));
        askOverlay=dim;
        sheet.addView(text("The agent asks",11,MUTED,true));space(sheet,4);
        sheet.addView(text(pending.question.isEmpty()?"(no question)":pending.question,18,FG,false));space(sheet,12);
        for(String choice:pending.choices)
            addFull(sheet,button(choice,false,()->answerAsk(choice)),6);
        EditText answer=new EditText(this);answer.setHint("Type an answer");answer.setTextColor(FG);answer.setHintTextColor(MUTED);
        answer.setBackground(shape(BG,LINE,10));pad(answer,12,10);answer.setMaxLines(4);
        answer.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        addFull(sheet,answer,6);
        addFull(sheet,button("Send answer",true,()->{
            String typed=answer.getText().toString().trim();
            if(typed.isEmpty()){toast("Type an answer or pick a choice");return;}
            answerAsk(typed);
        }),6);
        addFull(sheet,button("Dismiss",false,()->answerAsk(null)),0);
        askCountdown=text("",12,MUTED,false);askCountdown.setGravity(Gravity.CENTER);pad(askCountdown,0,8);sheet.addView(askCountdown);
    }
    private void renderTodo(){
        if(todoBox==null)return;
        todoBox.removeAllViews();
        if(runtime==null||settings||(voice!=null&&voice.isActive()))return;
        String line=Todos.line(runtime.todoTasks);
        if(line.isEmpty())return;
        TextView head=text((runtime.todoExpanded?"\u25BE ":"\u25B8 ")+line,12,FG,true);pad(head,2,6);head.setClickable(true);
        head.setOnClickListener(v->{if(runtime!=null){runtime.todoExpanded=!runtime.todoExpanded;renderTodo();}});
        todoBox.addView(head);
        if(!runtime.todoExpanded)return;
        for(Todos.Task task:Todos.visible(runtime.todoTasks)){
            LinearLayout r=row();pad(r,4,3);
            r.addView(text(Todos.mark(task),12,task.done()?GREEN:(task.active()?AMBER:MUTED),true));
            TextView subject=text(task.subject.isEmpty()?"(untitled)":task.subject,13,task.done()?MUTED:FG,false);
            subject.setMaxLines(1);subject.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);lp.leftMargin=dp(6);r.addView(subject,lp);
            todoBox.addView(r);
        }
    }
    private void micClicked(){
        if(deleting){toast("Wait for the deletion to finish");return;}
        if(voice==null)return;
        if(!voice.isActive())voice.openBar();
        else if(voice.view()==VoiceTurns.View.BAR)voice.tapMic();
        else voice.openBar();
    }
    private void showVoiceFull(){
        sessionsOpen=false;settingsUi.left();settings=false;base();redraw=this::showVoiceFull;
        if(voice!=null)voice.attachFull(root);
        sessions.setLooking(runtime);
        syncConfirmationUi();syncAskUi();
        if(voice!=null)voice.onRuntimeChanged();
    }
    private boolean submitVoicePromptInternal(String text){
        if(store.activeProfile()==null)return false;
        if(runtime==null||runtime.closed){
            openCurrentSelection();
            if(runtime==null)return false;
        }
        if(!runtime.ready)return false;
        if(chatViews!=null)chatViews.follow();
        boolean routed=sessions.routeSpokenIfEnabled(runtime,text,true);
        if(!routed&&(runtime.running||runtime.queued))return false;
        boolean waited=false;
        if(!routed) waited=sessions.submitPrompt(runtime,text,true);
        if(waited)toast("3 sessions are running — this prompt waits for a free slot");
        updateStatus();updateControls();updateBanner();
        return true;
    }
    private void stopReplyForVoice(){
        if(runtime!=null&&!runtime.closed)sessions.interruptReply(runtime);
        updateStatus();updateControls();updateBanner();
    }
    private String confirmationTitle(Confirmations.Request g){
        PhoneTools.Tool phone=PhoneTools.tool(g.tool);
        return phone!=null?PhoneTools.question(g.tool,g.phoneArgs!=null?g.phoneArgs:g.displayArgs)
            :"Allow "+mcpUi.describe(runtime==null?null:store.findProfile(runtime.profileId),g.tool)+"?";
    }
    private void voiceAllowRequest(Confirmations.Request expected){
        Confirmations c=currentConfirmations();
        if(c==null||expected==null||c.pending()!=expected)return;
        c.allowOnce();afterDecision();
    }
    private void voiceDenyRequest(Confirmations.Request expected){
        Confirmations c=currentConfirmations();
        if(c==null||expected==null||c.pending()!=expected)return;
        c.deny(Confirmations.DENY_REASON);afterDecision();
    }
    private void voiceAnswerRequest(Ask.Request expected,String text){
        Ask a=currentAsks();
        if(a==null||expected==null||a.pending()!=expected)return;
        a.answer(text);afterAskDecision();
    }
    interface VoicePick { void pick(String name); }
    void chooseProfileVoice(final String language,final String current,final VoicePick callback){
        List<String> list=voice==null?new ArrayList<>():voice.voices(language);
        final String[] labels=new String[list.size()+1],values=new String[list.size()+1];
        labels[0]=SpeechModels.isModelEngine(store.speechEngine)?"Default voice":"System default";values[0]="";
        for(int i=0;i<list.size();i++){labels[i+1]=list.get(i);values[i+1]=list.get(i);}
        int selected=0;
        for(int i=0;i<values.length;i++)if(values[i].equals(current==null?"":current))selected=i;
        sheet(new AlertDialog.Builder(this).setTitle("Voice · "+language)
            .setSingleChoiceItems(labels,selected,(d,w)->{d.dismiss();callback.pick(values[w]);})
            .setNegativeButton("Cancel",null));
    }
    void toast(String msg){Toast.makeText(this,msg,Toast.LENGTH_SHORT).show();}
    void requestExactAlarmAccess(){
        if(TimedAlarm.canScheduleExact(this)){toast("Alarms & reminders are already allowed");return;}
        try{
            awaitingExactAlarm=true;
            Intent intent=new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM);
            intent.setData(Uri.parse("package:"+getPackageName()));
            startActivity(intent);
        }catch(Exception e){
            awaitingExactAlarm=false;
            try{startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName())));}
            catch(Exception ex){toast("Open Android settings to allow Alarms & reminders");}
        }
    }
    void promptExactAlarm(String message){
        if(isDestroyed()||isFinishing())return;
        sheet(new AlertDialog.Builder(this).setTitle("Alarms & reminders").setMessage(message)
            .setNegativeButton("Cancel",null)
            .setPositiveButton("Open settings",(d,w)->requestExactAlarmAccess()));
    }
    @Override protected void onActivityResult(int requestCode,int resultCode,Intent data){
        super.onActivityResult(requestCode,resultCode,data);
        if(wakeUi.onActivityResult(requestCode,resultCode,data))return;
        if(skillsUi.onActivityResult(requestCode,resultCode,data))return;
        if(requestCode==REQ_ATTACH&&resultCode==RESULT_OK&&data!=null){
            ArrayList<Uri> uris=new ArrayList<>();
            ClipData clip=data.getClipData();
            if(clip!=null){
                for(int i=0;i<clip.getItemCount();i++){
                    Uri uri=clip.getItemAt(i).getUri();
                    if(uri!=null)uris.add(uri);
                }
            }else if(data.getData()!=null)uris.add(data.getData());
            if(!uris.isEmpty())copyUrisToInbox(uris,"Attached");
            return;
        }
        if(requestCode==PhoneAccess.REQUEST){
            refreshFilesAccessUi();
            sessions.phoneAccess.answered();
            return;
        }
        if(requestCode==REQ_ALL_FILES||requestCode==REQ_WRITE_STORAGE){
            refreshFilesAccessUi();
            if(Outbox.hasAllFilesAccess(this)){
                Store.Profile active=store.activeProfile();
                if(active!=null)copyOutboxFor(active.id,true);
            }
        }
    }
    @Override public void onRequestPermissionsResult(int requestCode,String[] permissions,int[] grantResults){
        super.onRequestPermissionsResult(requestCode,permissions,grantResults);
        if(wakeUi.onRequestPermissionsResult(requestCode,permissions,grantResults))return;
        if(requestCode==REQ_MIC){
            boolean granted=grantResults!=null&&grantResults.length>0&&grantResults[0]==PackageManager.PERMISSION_GRANTED;
            if(voice!=null)voice.onMicPermission(granted);
            return;
        }
        if(requestCode==PhoneAccess.REQUEST){
            refreshFilesAccessUi();
            sessions.phoneAccess.answered();
            return;
        }
        if(requestCode!=REQ_WRITE_STORAGE)return;
        refreshFilesAccessUi();
        boolean granted=grantResults!=null&&grantResults.length>0&&grantResults[0]==PackageManager.PERMISSION_GRANTED;
        if(granted){
            Store.Profile active=store.activeProfile();
            if(active!=null)copyOutboxFor(active.id,true);
        }
    }
    @Override protected void onStart(){
        super.onStart();
        registerUserPresent();
    }
    @Override public void onNewIntent(Intent intent){
        super.onNewIntent(intent);
        if(store==null){setIntent(intent);return;}
        boolean history=launchedFromHistory(intent);
        boolean tokenOk=intent!=null&&Launch.tokenMatches(LaunchAuth.token(this),intent.getStringExtra(Launch.EXTRA_TOKEN));
        boolean internalWake=tokenOk&&intent.getBooleanExtra(Launch.EXTRA_INTERNAL_WAKE,false);
        boolean internalShortcut=tokenOk&&intent.getBooleanExtra(Launch.EXTRA_INTERNAL_SHORTCUT,false);
        String action=intent==null?null:intent.getAction();
        boolean launchAction=Launch.ACTION_LAUNCH.equals(action)||(Intent.ACTION_VIEW.equals(action)&&intent.hasExtra(Launch.EXTRA_PROFILE_NAME));
        Launch.Source source=Launch.classify(intent!=null&&intent.hasExtra(Launch.EXTRA_TOKEN),tokenOk,internalWake,internalShortcut,launchAction);
        Launch.Intake intake=Launch.intake(source,sessions.phoneLockedNow(),history);
        if(intake==Launch.Intake.REFUSE){setIntent(cleanIntent());return;}
        if(intake==Launch.Intake.QUEUE){
            if(intent!=null)pendingLaunches.add(new PendingIntentItem(new Intent(intent),false));
            setIntent(cleanIntent());
            return;
        }
        if(intent==null)return;
        if(source!=Launch.Source.WAKE&&(!pendingLaunches.isEmpty()||pendingWakePrompt!=null||drainingPendingLaunches)){
            pendingLaunches.add(new PendingIntentItem(new Intent(intent),false));
            setIntent(cleanIntent());
            if(!drainingPendingLaunches)drainPendingLaunches();
            return;
        }
        if(isShareAction(intent.getAction())){
            handleShareIntent(intent);
            setIntent(withoutShare(intent));
            launchProcessed=true;
            return;
        }
        setIntent(intent);
        launchProcessed=true;
        boolean handled=handleIncomingLaunch(intent,false);
        if(!handled)setIntent(cleanIntent());
    }
    @Override public void onWindowFocusChanged(boolean hasFocus){
        super.onWindowFocusChanged(hasFocus);
        if(hasFocus&&!isLocked()&&(!pendingLaunches.isEmpty()||pendingWakePrompt!=null))onUnlocked();
    }
    @Override protected void onPause(){
        super.onPause();
        wakeUi.onPause();
        speechModelsUi.onPause();
    }
    @Override protected void onResume(){
        super.onResume();
        if(isLocked())return;
        onUnlocked();
        WakeControl.resumeIfEnabled(this);
        wakeUi.onResume();
        speechModelsUi.onResume();
        if(awaitingExactAlarm||!TimedAlarm.canScheduleExact(this)){
            boolean wasAwaiting=awaitingExactAlarm;
            awaitingExactAlarm=false;
            sessions.reconcileTimed(this);
            if(wasAwaiting&&settings)settingsUi.refresh();
        }
        if(voice!=null)voice.onResume();
        authUi.render();
    }
    @Override protected void onStop(){
        super.onStop();
        wakeUi.onPause();
        speechModelsUi.onPause();
        if(voice!=null)voice.onLeave();
        unregisterUserPresent();
        sessions.setLooking(null);
        sessions.setAppVisible(false);
    }
    @Override public void onBackPressed(){
        if(!settings&&voice!=null){
            if(voice.view()==VoiceTurns.View.FULL&&voice.isActive()){voice.showChatView();return;}
            if(voice.view()==VoiceTurns.View.BAR&&voice.isActive()){voice.close();showChat();return;}
        }
        if(!settings){
            Ask a=currentAsks();
            if(a!=null&&a.hasPending()){answerAsk(null);return;}
        }
        Confirmations c=!settings?currentConfirmations():null;
        if(c!=null&&c.hasPending()){
            if(pickingRule){pickingRule=false;rebuildConfirmSheet();}
            else denyCurrent();
            return;
        }
        if(!settings&&sessionsOpen){closeSessions();return;}
        if(settings)settingsUi.back();else super.onBackPressed();
    }
    @Override protected void onDestroy(){
        if(voice!=null){voice.destroy();voice=null;}
        unregisterUserPresent();
        shortcutExecutor.shutdownNow();
        clearPendingWakePrompt();
        wakeUi.destroy();
        speechModelsUi.destroy();
        extensionsUi.destroy();
        authUi.detach();
        sessions.detachObserver(sessionObserver);
        if(sessions.phoneScreen.screen==this){sessions.phoneScreen.screen=null;sessions.phoneAccess.reset();}
        uiHandler.removeCallbacks(confirmTickRunnable);
        uiHandler.removeCallbacks(askTickRunnable);
        resetConfirmUiState();
        sessions.setLooking(null);
        sessions.setAppVisible(false);
        sessions.focus(null);
        if(sessions.activity==this)sessions.activity=null;
        super.onDestroy();
    }
}
