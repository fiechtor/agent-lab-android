package nl.fiechtor.agent;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.system.Os;
import java.io.*;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.security.MessageDigest;
import org.json.*;

final class Engine {
    interface Listener {
        void event(JSONObject e);
        void status(String s);
        void failure(String s);
        // The session's own skill copies, and a chat notice for each that could not be made.
        void skills(SkillCopies copies);
        // The session's own extension copies and failure notices.
        void extensions(ExtensionCopies copies);
    }
    static final class Config {
        final String profileId, profileName, provider, base, model, key, systemPrompt, thinking;
        final List<String> tools;
        final String sessionDir, resumeSession;
        final boolean continueLast;
        boolean noSession;
        McpServers.Setup mcp=new McpServers.Setup();
        final ArrayList<String> skills=new ArrayList<>();
        final ArrayList<String> skillIds=new ArrayList<>();
        final HashMap<String,SkillCopies.Origin> skillOrigins=new HashMap<>();
        final ArrayList<String> skillNotices=new ArrayList<>();
        final ArrayList<ExtensionLibrary.Runtime> extensions=new ArrayList<>();
        final ArrayList<String> extensionNotices=new ArrayList<>();
        final HashMap<String,String> extraEnv=new HashMap<>();
        // Extra provider fields (Azure endpoint, Bedrock region, Cloudflare ids) kept with the key.
        final LinkedHashMap<String,String> providerFields=new LinkedHashMap<>();
        boolean refreshCatalog;
        // Built-in OAuth login provider (no API key in env; session asks the app for a token).
        boolean oauth, oauthCatalog;
        String oauthCatalogPayload;
        // Only for the short-lived tool-less auth test: the current access token answers
        // auth.js's agentlab-token:v1 request over the RPC pipe, never env or argv.
        String oauthTestToken;
        // Normal sessions never contact pi.dev; only the owner's Refresh turns this off.
        boolean offlineCatalog=true;
        Config(String id,String name,String p,String b,String m,String k,String s,String t) {
            this(id,name,p,b,m,k,s,t,null);
        }
        Config(String id,String name,String p,String b,String m,String k,String s,String t,List<String> tools) {
            this(id,name,p,b,m,k,s,t,tools,null,null,false);
        }
        Config(String id,String name,String p,String b,String m,String k,String s,String t,List<String> tools,String dir,String resume,boolean last) {
            profileId=id; profileName=name; provider=p; base=b; model=m; key=k; systemPrompt=s; thinking=t;
            this.tools=tools==null?Collections.<String>emptyList():new ArrayList<>(tools);
            sessionDir=dir; resumeSession=resume; continueLast=last;
        }
        Config(String p,String b,String m,String k) { this("", "", p, b, m, k, Store.DEFAULT_PROMPT, Store.DEFAULT_THINKING); }
    }
    private static final Object PACK_LOCK=new Object();
    private static boolean sweptSkillCopies;
    private final Context app;
    private final Listener listener;
    private volatile Process process;
    private volatile boolean closed;
    private BufferedWriter writer;
    private File prefix;
    private final StringBuilder stderr=new StringBuilder();
    Engine(Context c, Listener l) { app=c.getApplicationContext(); listener=l; }
    static JSONObject object(Object... fields) throws JSONException {
        JSONObject j=new JSONObject(); for(int i=0;i<fields.length;i+=2) j.put((String)fields[i],fields[i+1]); return j;
    }
    static void put(File f,String s) throws IOException {
        AtomicFiles.write(f,s);
    }
    static String read(InputStream is) throws IOException {
        try(InputStream in=is;ByteArrayOutputStream out=new ByteArrayOutputStream()) {
            byte[] buf=new byte[16384]; int n; while((n=in.read(buf))!=-1) out.write(buf,0,n);
            return new String(out.toByteArray(),StandardCharsets.UTF_8);
        }
    }
    void copy(String asset,File dest) throws IOException {
        try(InputStream in=app.getAssets().open(asset)) { AtomicFiles.copy(in,dest); }
    }
    // Copies a whole asset directory (the vendored todo extension), keeping its layout.
    private void copyTree(String assetDir,File dest) throws IOException {
        String[] names=app.getAssets().list(assetDir);
        if(names==null||names.length==0){copy(assetDir,dest);return;}
        dest.mkdirs();
        for(String name:names) copyTree(assetDir+"/"+name,new File(dest,name));
    }
    private void dns() throws Exception {
        ConnectivityManager cm=(ConnectivityManager)app.getSystemService(Context.CONNECTIVITY_SERVICE);
        Network net=cm.getActiveNetwork();
        LinkProperties lp=net==null?null:cm.getLinkProperties(net);
        StringBuilder s=new StringBuilder();
        if(lp!=null) {
            int n=0; for(InetAddress addr:lp.getDnsServers()) {
                if(n++==3) break; s.append("nameserver ").append(addr.getHostAddress()).append('\n');
            }
        }
        if(s.length()==0) throw new IOException("No active network / DNS servers. Connect to Wi-Fi or mobile data.");
        s.append("options timeout:2 attempts:2\n");
        put(new File(prefix,"etc/resolv.conf"),s.toString());
        put(new File(prefix,"etc/hosts"),"127.0.0.1 localhost\n::1 localhost\n");
    }
    void prepare() throws Exception {
        synchronized(PACK_LOCK){prepareLocked();}
    }
    private void prepareLocked() throws Exception {
        File data=new File("/data/data/"+app.getPackageName());
        if(!data.getCanonicalPath().equals(new File(app.getApplicationInfo().dataDir).getCanonicalPath()))
            throw new IOException("The native runtime currently only supports Android's primary user profile.");
        prefix=new File(data,"files/usr");
        File lib=new File(app.getApplicationInfo().nativeLibraryDir);
        JSONObject manifest=new JSONObject(read(app.getAssets().open("engine/manifest.json")));
        if(!prefix.getPath().equals(manifest.getString("prefix"))) throw new IOException("Native runtime prefix mismatch");
        String stamp=manifest.getString("packFingerprint")+"\n"+lib.getPath();
        File marker=new File(prefix,".pack");
        String previous=marker.isFile()? read(new FileInputStream(marker)):"";
        if(!stamp.equals(previous)) {
            listener.status("Preparing local engine…");
            marker.delete();
            for(String p:new String[]{"tmp","etc","bin","lib","share"}) new File(prefix,p).mkdirs();
            JSONArray links=manifest.getJSONArray("links");
            for(int i=0;i<links.length();i++) {
                JSONObject link=links.getJSONObject(i);
                File f=new File(prefix,link.getString("path"));
                f.getParentFile().mkdirs();
                java.nio.file.Files.deleteIfExists(f.toPath());
                File target=new File(lib,link.getString("target"));
                if(!target.isFile()) throw new IOException("Missing runtime component: "+target.getName());
                Os.symlink(target.getPath(),f.getPath());
            }
            JSONArray files=manifest.getJSONArray("files");
            for(int i=0;i<files.length();i++) {
                JSONObject entry=files.getJSONObject(i);
                copy(entry.getString("asset"),new File(prefix,entry.getString("path")));
            }
            JSONArray pkg=manifest.getJSONArray("package");
            for(int i=0;i<pkg.length();i++) {
                String name=pkg.getString(i);
                copy("engine/package/"+name,new File(prefix,"share/pi-bolt/"+name));
            }
            put(marker,stamp);
        }
        // Copies left by sessions of an earlier app process. Done once, before this process makes any.
        if(!sweptSkillCopies){
            File[] profiles=new File(data,"files/profiles").listFiles();
            if(profiles!=null)for(File profile:profiles){
                Quarantine.deleteTree(new File(profile,"skills"));
                Quarantine.deleteTree(new File(profile,"extensions"));
                Quarantine.deleteTree(new File(profile,"home/.pi/agent/extension-settings.json"));
            }
            sweptSkillCopies=true;
        }
        dns();
    }
    private static String keyValue(Config cfg){return cfg.key.isEmpty()?"no-key":cfg.key;}
    static String providerId(Config cfg){
        String legacy=ModelCatalog.legacyEngineId(cfg.provider);
        if(legacy!=null)return legacy;
        String p=cfg.provider==null?"":cfg.provider.trim();
        return "Custom".equals(p)?"":p;
    }
    private static boolean customProvider(Config cfg){return providerId(cfg).isEmpty();}
    private static String providerArg(Config cfg){String p=providerId(cfg);return p.isEmpty()?"lab":p;}
    private static boolean isOpenCodeBase(String base){
        try{
            java.net.URI u=new java.net.URI(base==null?"":base.trim());
            return "https".equalsIgnoreCase(u.getScheme())&&"opencode.ai".equalsIgnoreCase(u.getHost());
        }catch(Exception e){return false;}
    }
    static void configure(File agent,Config cfg) throws Exception {
        String provider=providerId(cfg);
        File models=new File(agent,"models.json");
        if(provider.isEmpty()){
            String session=isOpenCodeBase(cfg.base)?"ses_"+UUID.randomUUID().toString().replace("-",""):null;
            put(models,EngineFiles.modelsJson("Custom",cfg.base,cfg.model,session,cfg.thinking));
        }else{
            // Built-in providers use Pi's own catalog and auth; Pi adds OpenCode's session header itself.
            models.delete();
        }
        put(new File(agent,"settings.json"),EngineFiles.settingsJson(cfg.model,cfg.thinking));
    }
    static String safeId(String id){
        String s=id==null?"":id.replaceAll("[^A-Za-z0-9._-]","_");
        return s.isEmpty()?"default":s;
    }
    String workspaceFor(String profileId){
        File files=prefix!=null?prefix.getParentFile():app.getFilesDir();
        File dir=new File(new File(files,"profiles"),safeId(profileId)+"/workspace");
        try{return dir.getCanonicalPath();}catch(IOException e){return dir.getAbsolutePath();}
    }
    String homeFor(String profileId){
        File files=prefix!=null?prefix.getParentFile():app.getFilesDir();
        File dir=new File(new File(files,"profiles"),safeId(profileId)+"/home");
        try{return dir.getCanonicalPath();}catch(IOException e){return dir.getAbsolutePath();}
    }
    String executable(){return new File(app.getApplicationInfo().nativeLibraryDir,"libpibolt.so").getPath();}
    ProcessBuilder builder(List<String> cmd,File home,File agent,File cwd,Config cfg){
        ProcessBuilder pb=new ProcessBuilder(cmd).directory(cwd);
        Map<String,String> env=pb.environment();
        env.remove("LD_LIBRARY_PATH"); env.remove("LD_PRELOAD");
        env.put("HOME",home.getPath()); env.put("PI_CODING_AGENT_DIR",agent.getPath());
        env.put("TMPDIR",new File(prefix,"tmp").getPath());
        env.put("XDG_CACHE_HOME",new File(app.getCacheDir(),"xdg").getPath());
        env.put("TZ",TimeZone.getDefault().getID()); env.put("LANG","C.UTF-8");
        env.put("PATH",new File(prefix,"bin").getPath()+":/system/bin");
        env.put("SHELL",new File(prefix,"bin/bash").getPath()); env.put("TERM","dumb");
        env.put("PI_PACKAGE_DIR",new File(prefix,"share/pi-bolt").getPath());
        env.put("SSL_CERT_FILE",new File(prefix,"etc/ssl/certs/ca-certificates.crt").getPath());
        env.put("TERMINFO",new File(prefix,"share/terminfo").getPath());
        env.remove("AGENT_LAB_KEY"); env.remove("AGENT_LAB_PROVIDER"); env.remove("AGENT_LAB_REFRESH"); env.remove("AGENT_LAB_THINKING"); env.remove("AGENT_LAB_SESSION"); env.remove("AGENT_LAB_AUTH"); env.remove("AGENT_LAB_CATALOG_PAYLOAD"); env.remove("AGENT_LAB_AUTH_ACTION"); env.remove("AGENT_LAB_DEVICE_ID"); env.remove("AGENT_LAB_AUTH_NAME"); env.remove("PI_OFFLINE");
        for(String name:new String[]{"AZURE_OPENAI_BASE_URL","AZURE_OPENAI_RESOURCE_NAME","AWS_REGION","AWS_DEFAULT_REGION",
                "CLOUDFLARE_ACCOUNT_ID","CLOUDFLARE_GATEWAY_ID","GOOGLE_CLOUD_PROJECT","GOOGLE_CLOUD_LOCATION"})
            env.remove(name);
        String provider=providerId(cfg);
        if(provider.isEmpty())env.put("AGENT_LAB_KEY",keyValue(cfg));
        else if(cfg.oauth){
            env.put("AGENT_LAB_PROVIDER",provider);
            env.put("AGENT_LAB_AUTH",cfg.oauthCatalog?"oauth-catalog":"oauth");
            env.putAll(ModelCatalog.extraEnv(provider,cfg.providerFields));
        }else if(!cfg.key.isEmpty()){
            env.put("AGENT_LAB_KEY",cfg.key);
            env.put("AGENT_LAB_PROVIDER",provider);
            env.putAll(ModelCatalog.extraEnv(provider,cfg.providerFields));
        }
        env.put("AGENT_LAB_THINKING",Store.normalizeThinking(cfg.thinking));
        if(cfg.refreshCatalog)env.put("AGENT_LAB_REFRESH","1");
        if(cfg.offlineCatalog)env.put("PI_OFFLINE","1");
        File files=prefix.getParentFile();
        env.put("CC_SAFETY_NET_HOME",ShellGuard.policyDir(files,cfg.profileId).getPath());
        env.put("CC_SAFETY_NET_PROJECT_TIGHTEN_ONLY","1");
        return pb;
    }
    interface AuthListener {void update(String message,boolean finished,boolean passed);}
    private static final class CommandResult {
        final int exit;final String output;final boolean timeout;
        CommandResult(int e,String o,boolean t){exit=e;output=o;timeout=t;}
    }
    // Never log stdout: auth check --credentials returns a secret. It stays in private memory.
    private static CommandResult run(ProcessBuilder pb,int seconds) throws Exception {
        Process p=pb.redirectErrorStream(true).start();
        p.getOutputStream().close();
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        Thread drain=new Thread(()->{
            try(InputStream in=p.getInputStream()){
                byte[] buf=new byte[4096];int n;
                while((n=in.read(buf))!=-1){if(data.size()<1024*1024)data.write(buf,0,Math.min(n,1024*1024-data.size()));}
            }catch(IOException ignored){}
        },"auth-output");
        drain.start();
        try{
            boolean done=p.waitFor(seconds,TimeUnit.SECONDS);
            if(!done){p.destroyForcibly();p.waitFor(2,TimeUnit.SECONDS);}
            drain.join(2000);
            if(drain.isAlive())return new CommandResult(-1,"",true);
            return new CommandResult(done?p.exitValue():-1,new String(data.toByteArray(),StandardCharsets.UTF_8),!done);
        } finally {if(p.isAlive())p.destroyForcibly();}
    }
    private static JSONObject authResult(String output){
        for(String line:output.split("\n")){
            try{JSONObject j=new JSONObject(line);if(j.has("status"))return j;}catch(JSONException ignored){}
        }
        return null;
    }
    private static String providerFailure(String error, boolean oauth){
        String lower=error.toLowerCase(Locale.ROOT);
        if(lower.matches("(?s).*\\b401\\b.*")||lower.contains("unauthorized")||lower.contains("invalid api key")||lower.contains("invalid_api_key"))
            return oauth?"401 / unauthorized: provider rejected the saved sign-in.":"401 / unauthorized: provider rejected authentication.";
        if(lower.matches("(?s).*\\b403\\b.*")||lower.contains("forbidden"))
            return oauth?"403 / forbidden: check provider access.":"403 / forbidden: check key permissions or provider access.";
        if(lower.matches("(?s).*\\b402\\b.*"))return "402 / payment required: check provider credits or subscription.";
        if(lower.matches("(?s).*\\b429\\b.*")||lower.contains("rate limit"))return "429 / rate limited: check usage limits.";
        if(lower.matches("(?s).*\\b404\\b.*")||lower.contains("model_not_found"))return "404 / not found: check base URL and model ID.";
        if(lower.matches("(?s).*\\b400\\b.*")||lower.contains("bad request"))return "400 / bad request: check model and API compatibility.";
        if(lower.contains("certificate")||lower.contains("tls")||lower.contains("ssl"))return "TLS/certificate error.";
        if(lower.contains("dns")||lower.contains("enotfound")||lower.contains("network")||lower.contains("fetch failed"))return "Network/DNS error.";
        return oauth?"Provider completion failed. Check the URL, model, saved sign-in and provider quota."
            :"Provider completion failed. Check the URL, model, key and provider quota.";
    }
    static void removeTree(File f){
        File[] children=f.listFiles();if(children!=null)for(File c:children)removeTree(c);f.delete();
    }
    // One test run of a draft extension in a separate process without the provider key.
    // A test status line is draft-controlled output: only manifest tool names may reach a result.
    private static ArrayList<String> safeToolNames(Extensions.Manifest manifest, List<String> names) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (names != null) for (String name : names)
            if (name != null && manifest.tool(name) != null) out.add(name);
        return new ArrayList<>(out);
    }

    interface ExtensionTestDone { void done(boolean passed, String summary); }
    void testExtension(final File draftDir, final Extensions.Manifest manifest,
            final Map<String,String> values, final ExtensionTestDone callback) {
        new Thread(() -> {
            File test = null;
            boolean passed = false;
            String summary = "";
            try {
                prepare();
                test = java.nio.file.Files.createTempDirectory(app.getCacheDir().toPath(), "pi-ext-test-").toFile();
                File home = new File(test, "home"); home.mkdirs();
                File agent = new File(home, ".pi/agent"); agent.mkdirs();
                File cwd = new File(test, "workspace"); cwd.mkdirs();
                put(new File(agent, "models.json"), EngineFiles.modelsJson("Custom", "https://127.0.0.1:1", "test-model", null, "off"));
                put(new File(agent, "settings.json"), EngineFiles.settingsJson("test-model", Store.DEFAULT_THINKING));
                File wrapper = new File(agent, "extloader.js");
                copy("extloader.js", wrapper);
                File settings = new File(agent, "extension-settings.json");
                ArrayList<Extensions.SettingsSection> sections = new ArrayList<>();
                sections.add(new Extensions.SettingsSection(manifest.name, Extensions.settingsJson(manifest, values)));
                put(settings, Extensions.settingsFileJson(sections));
                String entry = Extensions.engineEntryJson(manifest.name,
                    new File(draftDir, Extensions.ENTRY).getAbsolutePath(), manifest.tools);
                Engine.Config cfg = new Engine.Config("ext-test", "", "Custom", "https://127.0.0.1:1",
                    "test-model", "", "", Store.DEFAULT_THINKING, Collections.<String>emptyList(), null, null, false);
                List<String> cmd = Arrays.asList(executable(), "--mode", "rpc", "--no-session",
                    "--no-context-files", "--provider", "lab", "--model", "test-model",
                    "--no-extensions", "--no-tools", "--no-mcp", "--no-skills", "--no-prompt-templates",
                    "-e", wrapper.getPath(), "--system-prompt", "Extension test.");
                ProcessBuilder pb = builder(cmd, home, agent, cwd, cfg);
                pb.environment().put(Extensions.ENV_LIST, "[" + entry + "]");
                pb.environment().put(Extensions.ENV_SETTINGS, settings.getPath());
                pb.environment().remove("AGENT_LAB_KEY");
                for (String name : new ArrayList<>(pb.environment().keySet()))
                    if (name.startsWith("AGENTLAB_MCP_")) pb.environment().remove(name);
                Process p = pb.start();
                try {
                    p.getOutputStream().write((object("id", "boot", "type", "get_state").toString() + "\n")
                        .getBytes(StandardCharsets.UTF_8));
                    p.getOutputStream().flush();
                } catch (IOException ignored) {}
                final StringBuilder stderr = new StringBuilder();
                Thread err = new Thread(() -> {
                    try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = r.readLine()) != null) synchronized (stderr) {
                            if (stderr.length() < 3500) stderr.append(line).append('\n');
                        }
                    } catch (IOException ignored) {}
                }, "pi-ext-test-stderr");
                err.setDaemon(true); err.start();
                final Object[] result = {null};
                final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
                Thread reader = new Thread(() -> {
                    try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = r.readLine()) != null) {
                            if (!line.startsWith("{")) continue;
                            try {
                                JSONObject event = new JSONObject(line);
                                if (!"extension_ui_request".equals(event.optString("type")) || !"notify".equals(event.optString("method"))) continue;
                                String payload = Extensions.statusPayload(event.optString("message"));
                                if (payload == null) continue;
                                for (Extensions.Status status : Extensions.parseStatus(payload)) {
                                    if (status.name.equals(manifest.name)) { result[0] = status; break; }
                                }
                                if (result[0] != null) break;
                            } catch (Exception ignored) {}
                        }
                    } catch (IOException ignored) {}
                    finally { latch.countDown(); }
                }, "pi-ext-test-reader");
                reader.setDaemon(true); reader.start();
                boolean answered = latch.await(20, TimeUnit.SECONDS);
                p.destroy();
                if (!p.waitFor(2, TimeUnit.SECONDS)) { p.destroyForcibly(); p.waitFor(1, TimeUnit.SECONDS); }
                reader.join(1000); err.join(1000);
                Extensions.Status status = (Extensions.Status) result[0];
                if (status != null) {
                    if (status.ok && status.missing.isEmpty()) {
                        passed = true;
                        ArrayList<String> safeRegistered = safeToolNames(manifest, status.registered);
                        summary = "Loaded and registered " + safeRegistered.size() + " tool"
                            + (safeRegistered.size() == 1 ? "" : "s")
                            + (safeRegistered.isEmpty() ? "." : ": " + String.join(", ", safeRegistered) + ".");
                    } else if (status.ok) {
                        passed = false;
                        ArrayList<String> safeMissing = safeToolNames(manifest, status.missing);
                        summary = "Manifest lists " + String.join(", ", safeMissing)
                            + " but the extension did not register " + (safeMissing.size() == 1 ? "it" : "them") + ".";
                    } else {
                        passed = false;
                        summary = "The extension failed to load.";
                    }
                } else {
                    passed = false;
                    summary = answered ? "The test process ended without reporting a result."
                        : "The test process did not report a result in 20 seconds.";
                }
            } catch (Throwable e) {
                passed = false;
                summary = "The test process could not run.";
            } finally {
                if (test != null) removeTree(test);
            }
            callback.done(passed, summary);
        }, "pi-ext-test").start();
    }
    private static final class ProbeRun {
        boolean completed, timeout;
        String error="";
    }

    // RPC probe for a signed-in provider: auth.js asks for the current access token over
    // agentlab-token:v1 and this answers with the in-memory token; nothing touches env/argv.
    private ProbeRun runOAuthProbe(File home, File agent, File cwd, Config cfg, File auth) {
        ProbeRun result=new ProbeRun();
        Process p=null; Thread errReader=null,outReader=null;
        try{
            ArrayList<String> cmd=new ArrayList<>(Arrays.asList(executable(),"--mode","rpc","--no-session",
                "--provider",providerArg(cfg),"--model",cfg.model,
                "--no-extensions","--no-tools","--no-mcp","--no-skills","--no-prompt-templates","--no-context-files",
                "-e",auth.getPath(),"--system-prompt","This is a connectivity check. Reply with OK only."));
            p=builder(cmd,home,agent,cwd,cfg).start();
            final Process proc=p;
            final BufferedWriter writer=new BufferedWriter(new OutputStreamWriter(p.getOutputStream(),StandardCharsets.UTF_8));
            final java.util.concurrent.LinkedBlockingQueue<String> lines=new java.util.concurrent.LinkedBlockingQueue<>();
            final StringBuilder stderr=new StringBuilder();
            errReader=new Thread(()->{try(BufferedReader r=new BufferedReader(new InputStreamReader(proc.getErrorStream(),StandardCharsets.UTF_8))){
                String line;while((line=r.readLine())!=null)synchronized(stderr){if(stderr.length()<3500)stderr.append(line).append('\n');}
            }catch(IOException ignored){}},"pi-auth-probe-stderr");
            errReader.setDaemon(true);errReader.start();
            outReader=new Thread(()->{try(BufferedReader r=new BufferedReader(new InputStreamReader(proc.getInputStream(),StandardCharsets.UTF_8))){
                String line;while((line=r.readLine())!=null)lines.offer(line);
            }catch(IOException ignored){}},"pi-auth-probe-out");
            outReader.setDaemon(true);outReader.start();
            synchronized(writer){writer.write(object("id","boot","type","get_state").toString()+"\n");writer.flush();}
            long deadline=System.currentTimeMillis()+45000;
            boolean booted=false,sent=false,settled=false,success=false;
            String error="";
            while(!settled&&System.currentTimeMillis()<deadline){
                String line=lines.poll(Math.max(1,deadline-System.currentTimeMillis()),TimeUnit.MILLISECONDS);
                if(line==null){if(!proc.isAlive())break;continue;}
                if(!line.startsWith("{"))continue;
                JSONObject event;
                try{event=new JSONObject(line);}catch(JSONException ignored){continue;}
                String type=event.optString("type","");
                if("extension_ui_request".equals(type)){
                    String method=event.optString("method","");
                    if("input".equals(method)&&AuthProtocol.TOKEN_TAG.equals(event.optString("title"))){
                        String requestId=event.optString("id","");
                        try{
                            JSONObject reply=new JSONObject();
                            reply.put("type","extension_ui_response");reply.put("id",requestId);
                            reply.put("value",cfg.oauthTestToken==null?"":cfg.oauthTestToken);
                            synchronized(writer){writer.write(reply.toString()+"\n");writer.flush();}
                        }catch(IOException ignored){}
                    }else if("notify".equals(method)){
                        String message=event.optString("message","");
                        if(message.startsWith(AuthProtocol.AUTH_ERROR_PREFIX)){
                            error=message.substring(AuthProtocol.AUTH_ERROR_PREFIX.length());
                            success=false;
                        }
                    }
                }else if("response".equals(type)){
                    String id=event.optString("id","");
                    if("boot".equals(id)){
                        booted=true;
                        if(!sent){
                            sent=true;
                            try{
                                synchronized(writer){writer.write(object("id","probe","type","prompt","message","Reply OK.").toString()+"\n");writer.flush();}
                            }catch(IOException ignored){}
                        }
                    }else if("probe".equals(id)&&!event.optBoolean("success",true)){
                        error=event.optString("error","The prompt could not be started.");
                    }
                }else if("message_end".equals(type)){
                    JSONObject msg=event.optJSONObject("message");
                    if(msg!=null&&"assistant".equals(msg.optString("role"))){
                        String reason=msg.optString("stopReason");
                        if("error".equals(reason)||"aborted".equals(reason)||!msg.optString("errorMessage","").isEmpty()){
                            success=false;error=msg.optString("errorMessage",reason);
                        }else if(!reason.isEmpty()){success=true;error="";}
                    }
                }else if("agent_settled".equals(type)){
                    settled=true;
                }
            }
            result.timeout=!settled;
            result.completed=settled&&success&&error.isEmpty();
            result.error=error;
            if(!result.completed&&result.error.isEmpty()){
                result.error=result.timeout?"Provider test timed out."
                    :(proc.isAlive()?"The test process ended before the request completed.":"The test process exited.");
            }
        }catch(Throwable e){
            result.error="Auth test could not run ("+e.getClass().getSimpleName()+"). Verify engine setup and network.";
        }finally{
            if(p!=null){p.destroy();try{if(!p.waitFor(2,TimeUnit.SECONDS)){p.destroyForcibly();p.waitFor(1,TimeUnit.SECONDS);}}catch(InterruptedException e){Thread.currentThread().interrupt();}}
            if(errReader!=null)try{errReader.join(1000);}catch(InterruptedException e){Thread.currentThread().interrupt();}
            if(outReader!=null)try{outReader.join(1000);}catch(InterruptedException e){Thread.currentThread().interrupt();}
        }
        return result;
    }

    void testAuth(Config cfg,AuthListener callback){
        new Thread(()->{
            File test=null;
            try{
                callback.update("Preparing local Pi-Bolt…",false,false);
                prepare();
                test=java.nio.file.Files.createTempDirectory(app.getCacheDir().toPath(),"pi-auth-").toFile();
                File agent=new File(test,".pi/agent"),cwd=new File(test,"workspace");cwd.mkdirs();agent.mkdirs();
                File auth=new File(agent,"auth.js");copy("auth.js",auth);
                configure(agent,cfg);
                boolean builtIn=!customProvider(cfg);
                boolean oauth=cfg.oauth;
                if(oauth&&(cfg.oauthTestToken==null||cfg.oauthTestToken.isEmpty())){
                    callback.update("Sign in first, then test the saved sign-in.",true,false);return;
                }
                String local;
                if(!builtIn){
                    CommandResult check=run(builder(Arrays.asList(executable(),"auth","check","--provider","lab","--model",cfg.model,"--json","--credentials","--no-refresh"),test,agent,cwd,cfg),15);
                    if(check.timeout){callback.update("Local credential check timed out.",true,false);return;}
                    JSONObject result=authResult(check.output);
                    if(check.exit!=0||result==null||!"ready".equals(result.optString("status"))){
                        callback.update("Pi credential check failed: "+(result!=null&&"not_ready".equals(result.optString("status"))?"not ready.":"invalid or unavailable."),true,false);return;
                    }
                    String resolved=result.optString("credentials","");
                    if(!MessageDigest.isEqual(resolved.getBytes(StandardCharsets.UTF_8),keyValue(cfg).getBytes(StandardCharsets.UTF_8))){
                        callback.update("Pi found a credential, but it does not match the entered key. Provider not contacted.",true,false);return;
                    }
                    local=cfg.key.isEmpty()?"Local check passed (no key configured; keyless mode).":"Local check passed: Pi resolved the entered key exactly.";
                }else if(oauth){
                    local="Signed-in provider: the saved access token is supplied in memory, so the inference request below is the check.";
                }else{
                    local="Built-in provider: the key is supplied in memory, so the inference request below is the check.";
                }
                callback.update(local+"\nTesting the configured model with a tiny inference request…",false,false);
                if(oauth){
                    ProbeRun probe=runOAuthProbe(test,agent,cwd,cfg,auth);
                    if(probe.timeout&&"Provider test timed out.".equals(probe.error))
                        callback.update(local+"\nProvider test timed out.",true,false);
                    else if(probe.completed)
                        callback.update(local+"\nProvider test passed: authenticated model request completed.",true,true);
                    else
                        callback.update(local+"\n"+providerFailure(redact(probe.error,cfg),true),true,false);
                    return;
                }
                ArrayList<String> cmd=new ArrayList<>(Arrays.asList(executable(),"--mode","json","--print","--no-session","--provider",providerArg(cfg),"--model",cfg.model,
                    "--no-extensions","--no-tools","--no-mcp","--no-skills","--no-prompt-templates","--no-context-files"));
                cmd.add("-e");cmd.add(auth.getPath());
                cmd.add("--system-prompt");cmd.add("This is a connectivity check. Reply with OK only.");cmd.add("Reply OK.");
                CommandResult probe=run(builder(cmd,test,agent,cwd,cfg),45);
                if(probe.timeout){callback.update(local+"\nProvider test timed out.",true,false);return;}
                boolean completed=false;String error="";
                for(String line:probe.output.split("\n")){
                    try{
                        JSONObject event=new JSONObject(line);
                        if(!"message_end".equals(event.optString("type")))continue;
                        JSONObject msg=event.optJSONObject("message");if(msg==null||!"assistant".equals(msg.optString("role")))continue;
                        String reason=msg.optString("stopReason");
                        if("error".equals(reason)||"aborted".equals(reason)||!msg.optString("errorMessage","").isEmpty()){
                            completed=false;error=msg.optString("errorMessage",reason);
                        }else if(!reason.isEmpty()){completed=true;error="";}
                    }catch(JSONException ignored){}
                }
                if(probe.exit==0&&completed)callback.update(local+"\nProvider test passed: authenticated model request completed.",true,true);
                else callback.update(local+"\n"+providerFailure(redact(error.isEmpty()?probe.output:error,cfg),false),true,false);
            }catch(Exception e){callback.update("Auth test could not run ("+e.getClass().getSimpleName()+"). Verify engine setup and network.",true,false);}
            finally{if(test!=null)removeTree(test);}
        },"pi-auth-test").start();
    }

    private static String redact(String text,Config cfg){
        String value=text==null?"":text;
        for(String secret:ModelCatalog.credentialValues(cfg.key,cfg.providerFields)){
            if(secret.length()>=3)value=value.replace(secret,"…");
        }
        if(cfg.oauthTestToken!=null&&cfg.oauthTestToken.length()>=3)value=value.replace(cfg.oauthTestToken,"…");
        String cleaned=McpServers.clean(value);
        return cleaned.length()>300?cleaned.substring(0,300)+"…":cleaned;
    }

    interface CatalogProviders {void done(List<ModelCatalog.Provider> providers,String error);}
    interface CatalogModels {void done(List<ModelCatalog.Model> models,String error);}

    private static final class CatalogRun {
        String providersLine,availableLine,error;
    }

    // A short-lived tool-less RPC engine that only lists providers or one provider's models.
    // Never writes credentials to disk: built-in keys reach it through auth.js and AGENT_LAB_KEY.
    private CatalogRun runCatalog(Config cfg,boolean withAuth,boolean waitRefresh,boolean wantAvailable){
        if(!waitRefresh)cfg.offlineCatalog=true;
        CatalogRun result=new CatalogRun();
        File test=null;
        Process p=null;
        Thread errReader=null,outReader=null;
        try{
            prepare();
            test=java.nio.file.Files.createTempDirectory(app.getCacheDir().toPath(),"pi-catalog-").toFile();
            File home=new File(test,"home"),agent=new File(home,".pi/agent"),cwd=new File(test,"workspace");
            home.mkdirs();agent.mkdirs();cwd.mkdirs();
            configure(agent,cfg);
            File auth=null;
            if(withAuth){auth=new File(agent,"auth.js");copy("auth.js",auth);}
            ArrayList<String> cmd=new ArrayList<>(Arrays.asList(executable(),"--mode","rpc","--no-session",
                "--no-extensions","--no-skills","--no-prompt-templates","--no-context-files","--no-tools","--no-mcp",
                "--provider",providerArg(cfg),"--model",cfg.model==null||cfg.model.isEmpty()?"test-model":cfg.model));
            if(auth!=null){cmd.add("-e");cmd.add(auth.getPath());}
            p=builder(cmd,home,agent,cwd,cfg).start();
            final BufferedWriter w=new BufferedWriter(new OutputStreamWriter(p.getOutputStream(),StandardCharsets.UTF_8));
            final java.util.concurrent.LinkedBlockingQueue<String> lines=new java.util.concurrent.LinkedBlockingQueue<>();
            final StringBuilder stderr=new StringBuilder();
            final Process proc=p;
            errReader=new Thread(()->{try(BufferedReader r=new BufferedReader(new InputStreamReader(proc.getErrorStream(),StandardCharsets.UTF_8))){
                String line;while((line=r.readLine())!=null)synchronized(stderr){if(stderr.length()<3500)stderr.append(line).append('\n');}
            }catch(IOException ignored){}},"pi-catalog-stderr");
            errReader.setDaemon(true);errReader.start();
            outReader=new Thread(()->{try(BufferedReader r=new BufferedReader(new InputStreamReader(proc.getInputStream(),StandardCharsets.UTF_8))){
                String line;while((line=r.readLine())!=null)lines.offer(line);
            }catch(IOException ignored){}},"pi-catalog-out");
            outReader.setDaemon(true);outReader.start();
            synchronized(w){w.write(object("id","boot","type","get_state").toString()+"\n");w.flush();}
            long deadline=System.currentTimeMillis()+(waitRefresh?18000:12000);
            boolean booted=false,refreshed=!waitRefresh,refreshFailed=false,sent=false,gotProviders=false,gotModels=!wantAvailable;
            boolean catalogReady=!cfg.oauthCatalog;
            while(System.currentTimeMillis()<deadline&&(!gotProviders||!gotModels)){
                String line=lines.poll(Math.max(1,deadline-System.currentTimeMillis()),TimeUnit.MILLISECONDS);
                if(line==null){if(!proc.isAlive())break;continue;}
                if(!line.startsWith("{"))continue;
                try{
                    JSONObject event=new JSONObject(line);
                    if("extension_ui_request".equals(event.optString("type"))){
                        String method=event.optString("method","");
                        if("notify".equals(method)){
                            String message=event.optString("message","");
                            if("agentlab-models:refreshed".equals(message))refreshed=true;
                            else if("agentlab-models:failed".equals(message)){refreshed=true;refreshFailed=true;}
                            else if(AuthProtocol.CATALOG_READY.equals(message))catalogReady=true;
                        }else if("input".equals(method)&&AuthProtocol.CATALOG_TAG.equals(event.optString("title"))){
                            String requestId=event.optString("id","");
                            String value=cfg.oauth&&cfg.oauthCatalog?cfg.oauthCatalogPayload:null;
                            try{
                                JSONObject reply=new JSONObject();
                                reply.put("type","extension_ui_response");reply.put("id",requestId);
                                if(value==null)reply.put("cancelled",true);else reply.put("value",value);
                                synchronized(w){w.write(reply.toString()+"\n");w.flush();}
                            }catch(IOException ignored){}
                        }
                    }
                    if("response".equals(event.optString("type"))){
                        String id=event.optString("id","");
                        if("boot".equals(id))booted=true;
                        else if("providers".equals(id)){result.providersLine=line;gotProviders=true;}
                        else if("models".equals(id)){result.availableLine=line;gotModels=true;}
                    }
                }catch(JSONException ignored){}
                if(booted&&refreshed&&catalogReady&&!sent){
                    sent=true;
                    synchronized(w){
                        w.write(object("id","providers","type","get_providers").toString()+"\n");
                        if(wantAvailable)w.write(object("id","models","type","get_available_models").toString()+"\n");
                        w.flush();
                    }
                }
            }
            if(refreshFailed)result.error="Could not refresh models. Check the connection and try again.";
            else if(!gotProviders)result.error=waitRefresh&&!refreshed
                ?"Refreshing models timed out. Check the connection and try again."
                :"The engine did not answer the provider list.";
        }catch(Throwable e){
            result.error="Could not load provider lists ("+e.getClass().getSimpleName()+").";
        }finally{
            if(p!=null){p.destroy();try{if(!p.waitFor(2,TimeUnit.SECONDS)){p.destroyForcibly();p.waitFor(1,TimeUnit.SECONDS);}}catch(InterruptedException e){Thread.currentThread().interrupt();}}
            if(errReader!=null)try{errReader.join(1000);}catch(InterruptedException e){Thread.currentThread().interrupt();}
            if(outReader!=null)try{outReader.join(1000);}catch(InterruptedException e){Thread.currentThread().interrupt();}
            if(test!=null)removeTree(test);
        }
        return result;
    }

    void listProviders(final CatalogProviders callback){
        new Thread(()->{
            CatalogRun run=runCatalog(catalogConfig("openrouter","","",null,"test-model"),false,false,false);
            if(run.error!=null){callback.done(null,run.error);return;}
            List<ModelCatalog.Provider> providers=ModelCatalog.parseProviders(run.providersLine);
            if(providers==null){callback.done(null,"The engine sent an unreadable provider list.");return;}
            callback.done(providers,null);
        },"pi-providers").start();
    }

    void listModels(final String providerId,final String base,final String key,final Map<String,String> fields,
            final String model,final boolean refresh,final CatalogModels callback){
        new Thread(()->{
            Config cfg=catalogConfig(providerId,base,key,fields,model);
            boolean custom=providerId==null||providerId.isEmpty()||"Custom".equals(providerId);
            if(custom){callback.done(new ArrayList<ModelCatalog.Model>(),null);return;}
            cfg.refreshCatalog=refresh;
            cfg.offlineCatalog=!refresh;
            CatalogRun run=runCatalog(cfg,true,refresh,true);
            if(run.error!=null){callback.done(null,run.error);return;}
            List<ModelCatalog.Provider> providers=ModelCatalog.parseProviders(run.providersLine);
            if(providers==null){callback.done(null,"The engine sent an unreadable provider list.");return;}
            ModelCatalog.Provider chosen=null;
            for(ModelCatalog.Provider p:providers)if(providerId.equals(p.id)){chosen=p;break;}
            if(chosen==null){callback.done(null,"The engine did not list that provider.");return;}
            List<ModelCatalog.Model> list=ModelCatalog.visibleModels(chosen);
            Map<String,Map<String,ModelCatalog.Model>> details=run.availableLine==null?null:ModelCatalog.parseAvailableModels(run.availableLine);
            Map<String,ModelCatalog.Model> detail=details==null?null:details.get(providerId);
            if(detail!=null){
                ArrayList<ModelCatalog.Model> merged=new ArrayList<>();
                for(ModelCatalog.Model m:list)merged.add(ModelCatalog.mergeDetail(m,detail.get(m.id)));
                list=merged;
            }
            callback.done(list,null);
        },"pi-models").start();
    }

    // A tool-less catalog engine for a logged-in provider. The current access token and
    // whitelisted account metadata go over the extension-UI pipe (stdin), never env or argv.
    void listModelsOAuth(final String providerId,final String payload,final String model,
            final boolean refresh,final CatalogModels callback){
        new Thread(()->{
            Config cfg=catalogConfig(providerId,"","",null,model);
            cfg.oauth=true;cfg.oauthCatalog=true;cfg.oauthCatalogPayload=payload;
            cfg.refreshCatalog=refresh;cfg.offlineCatalog=!refresh;
            CatalogRun run=runCatalog(cfg,true,refresh,true);
            if(run.error!=null){callback.done(null,run.error);return;}
            List<ModelCatalog.Provider> providers=ModelCatalog.parseProviders(run.providersLine);
            if(providers==null){callback.done(null,"The engine sent an unreadable provider list.");return;}
            ModelCatalog.Provider chosen=null;
            for(ModelCatalog.Provider p:providers)if(providerId.equals(p.id)){chosen=p;break;}
            if(chosen==null){callback.done(null,"The engine did not list that provider.");return;}
            List<ModelCatalog.Model> list=ModelCatalog.visibleModels(chosen);
            Map<String,Map<String,ModelCatalog.Model>> details=run.availableLine==null?null:ModelCatalog.parseAvailableModels(run.availableLine);
            Map<String,ModelCatalog.Model> detail=details==null?null:details.get(providerId);
            if(detail!=null){
                ArrayList<ModelCatalog.Model> merged=new ArrayList<>();
                for(ModelCatalog.Model m:list)merged.add(ModelCatalog.mergeDetail(m,detail.get(m.id)));
                list=merged;
            }
            callback.done(list,null);
        },"pi-models-login").start();
    }

    private Config catalogConfig(String providerId,String base,String key,Map<String,String> fields,String model){
        String provider=providerId==null?"":providerId.trim();
        String m=model==null||model.trim().isEmpty()?"test-model":model.trim();
        Config cfg=new Config("","",provider.isEmpty()?"Custom":provider,base==null?"":base,m,key==null?"":key,
            Store.DEFAULT_PROMPT,Store.DEFAULT_THINKING,Collections.<String>emptyList(),null,null,false);
        if(fields!=null)cfg.providerFields.putAll(fields);
        return cfg;
    }

    void start(Config cfg) {
        new Thread(()->{
            SkillCopies skills=null;
            ExtensionCopies extensions=null;
            try {
                prepare();
                if(closed)return;
                File root=new File(new File(prefix.getParentFile(),"profiles"),safeId(cfg.profileId));
                File home=new File(root,"home"), agent=new File(home,".pi/agent"), cwd=new File(root,"workspace");
                cwd.mkdirs(); agent.mkdirs();
                new File(agent,"extension-settings.json").delete();
                WorkspaceFiles.inbox(cwd); WorkspaceFiles.outbox(cwd);
                File files=prefix.getParentFile();
                ShellGuard.publish(new File(app.getApplicationInfo().dataDir),files,app.getPackageName(),Collections.singletonList(cfg.profileId));
                File gate=new File(agent,"gate.js");
                copy("gate.js",gate);
                copyTree("ccsn",new File(agent,"ccsn"));
                File ask=new File(agent,"ask.js");
                copy("ask.js",ask);
                File sessions=new File(agent,"sessions.js");
                copy("sessions.js",sessions);
                File route=new File(agent,"route.js");
                copy("route.js",route);
                File auth=new File(agent,"auth.js");
                copy("auth.js",auth);
                boolean builder=Builder.isBuiltinId(cfg.profileId);
                File builderExt=new File(agent,"builder.js");
                if(builder)copy("builder.js",builderExt);
                boolean profileAssets = EngineFiles.profileAssetsAllowed(cfg.noSession);
                // The todo extension keeps state and injects reminders, so it is not even loaded without its grant.
                boolean todoGranted = EngineFiles.todoAllowed(cfg.tools, cfg.noSession);
                File todo=new File(agent,"extensions/todo");
                if(todoGranted)copyTree("todo",todo);
                // The bridge is only loaded for a profile with a phone tool.
                ArrayList<String> phoneTools=new ArrayList<>();
                for(String tool:cfg.tools)if(PhoneTools.isPhone(tool))phoneTools.add(tool);
                File phone=new File(agent,"phone.js"), phoneList=new File(agent,"phone-tools.json");
                if(!phoneTools.isEmpty()){
                    copy("phone.js",phone);
                    put(phoneList,DroidTools.definitions(app,phoneTools));
                }
                if(profileAssets&&!cfg.extensions.isEmpty()){
                    extensions=ExtensionCopies.make(cfg.extensions,new File(root,"extensions/"+UUID.randomUUID()));
                    listener.extensions(extensions);
                }
                configure(agent,cfg);
                if(profileAssets){
                    LinkedHashMap<String,String> builtins=new LinkedHashMap<>();
                    for(String name:BuiltinSkills.on(cfg.tools))
                        builtins.put(name,BuiltinSkills.render(read(app.getAssets().open(BuiltinSkills.asset(name))),cfg.tools));
                    skills=SkillCopies.make(builtins,cfg.skills,cfg.skillOrigins,new File(root,"skills/"+UUID.randomUUID()));
                    listener.skills(skills);
                }
                List<String> skillPaths=skills==null?Collections.<String>emptyList():skills.paths;
                ArrayList<String> cmd=new ArrayList<>(Arrays.asList(
                    new File(app.getApplicationInfo().nativeLibraryDir,"libpibolt.so").getPath(),
                    "--mode","rpc","--provider",providerArg(cfg),"--model",cfg.model,
                    // A saved session otherwise resumes at the level it recorded, not the profile's.
                    "--thinking",Store.normalizeThinking(cfg.thinking),
                    "--no-extensions"));
                if(cfg.mcp.json!=null)put(new File(agent,"mcp.json"),cfg.mcp.json);
                cmd.addAll(EngineFiles.toolArgs(EngineFiles.sessionTools(cfg.tools, skillPaths), cfg.mcp.json!=null));
                // --no-extensions turns the built-in MCP client off too. Not trusting the workspace keeps a
                // .pi/mcp.json that an agent wrote there from being read.
                if(cfg.mcp.json!=null){cmd.add("-e");cmd.add("builtin:mcp");cmd.add("--no-approve");}
                cmd.add("--no-skills");
                cmd.addAll(EngineFiles.skillArgs(cfg.noSession, skillPaths));
                cmd.add("--no-prompt-templates");
                cmd.add("-e");cmd.add(auth.getPath());
                cmd.add("-e");cmd.add(gate.getPath());
                cmd.add("-e");cmd.add(ask.getPath());
                cmd.add("-e");cmd.add(sessions.getPath());
                cmd.add("-e");cmd.add(route.getPath());
                if(builder){cmd.add("-e");cmd.add(builderExt.getPath());}
                if(profileAssets&&extensions!=null&&!extensions.copied.isEmpty()){
                    File extLoader=new File(agent,"extloader.js");
                    copy("extloader.js",extLoader);
                    File settingsFile=extensions.settingsFile();
                    ArrayList<Extensions.SettingsSection> sections=new ArrayList<>();
                    for(ExtensionLibrary.Runtime ext:cfg.extensions)
                        sections.add(new Extensions.SettingsSection(ext.name,ext.settingsJson));
                    put(settingsFile,Extensions.settingsFileJson(sections));
                    cmd.add("-e");cmd.add(extLoader.getPath());
                    final File extSettingsFile=settingsFile;
                    cfg.extraEnv.put(Extensions.ENV_LIST,extensions.entriesJson());
                    cfg.extraEnv.put(Extensions.ENV_SETTINGS,extSettingsFile.getPath());
                }
                if(todoGranted){cmd.add("-e");cmd.add(new File(todo,"dist-bun/index.js").getPath());}
                if(!phoneTools.isEmpty()){cmd.add("-e");cmd.add(phone.getPath());}
                cmd.add("--system-prompt");cmd.add(cfg.systemPrompt==null?"":cfg.systemPrompt);
                cmd.add("--append-system-prompt");cmd.add(Voice.voiceRules()+(skills==null?"":skills.prompt)+EngineFiles.skillReadNote(cfg.tools, skillPaths));
                if(cfg.noSession)cmd.add("--no-session");
                else{
                    if(cfg.sessionDir!=null&&!cfg.sessionDir.isEmpty()){cmd.add("--session-dir");cmd.add(cfg.sessionDir);}
                    if(cfg.resumeSession!=null&&!cfg.resumeSession.isEmpty()){cmd.add("--session");cmd.add(cfg.resumeSession);}
                    else if(cfg.continueLast)cmd.add("--continue");
                }
                // Sessions keep Pi's startup offline mode (offlineMode is fixed before extensions load)
                // but auth.js clears PI_OFFLINE on session_start so grep/find can fetch missing rg/fd.
                cfg.extraEnv.put("AGENT_LAB_SESSION","1");
                ProcessBuilder pb=builder(cmd,home,agent,cwd,cfg);
                pb.environment().putAll(cfg.mcp.env);
                pb.environment().putAll(cfg.extraEnv);
                if(!phoneTools.isEmpty()){
                    pb.environment().put("AGENT_LAB_PHONE_TOOLS",phoneList.getPath());
                    pb.environment().put("AGENT_LAB_PHONE_EXT",phone.getPath());
                }
                listener.status("Starting Pi-Bolt…");
                Process p=pb.start();
                synchronized(this){if(closed){p.destroy();return;}process=p;writer=new BufferedWriter(new OutputStreamWriter(p.getOutputStream(),StandardCharsets.UTF_8));}
                new Thread(()->{
                    try(BufferedReader r=new BufferedReader(new InputStreamReader(p.getErrorStream(),StandardCharsets.UTF_8))) {
                        String line;while((line=r.readLine())!=null) synchronized(stderr) { if(stderr.length()<3500)stderr.append(line).append('\n'); }
                    }catch(IOException ignored){}
                },"pi-stderr").start();
                send(object("id","boot","type","get_state"));
                if(!cfg.noSession)send(object("id","history","type","get_entries"));
                // The engine drops a skill it cannot parse without saying so; ask it what it loaded.
                if(profileAssets&&!skills.paths.isEmpty())send(object("id","skills","type","get_commands"));
                try(BufferedReader r=new BufferedReader(new InputStreamReader(p.getInputStream(),StandardCharsets.UTF_8))) {
                    String line;
                    while(!closed&&(line=r.readLine())!=null) {
                        try { listener.event(new JSONObject(line)); }
                        catch(JSONException e) { /* non-RPC log, not chat */ }
                    }
                }
                if(!closed) {
                    int exit=p.waitFor();
                    String error; synchronized(stderr){error=stderr.toString();}
                    listener.failure("Pi-Bolt exited ("+exit+"). "+error);
                }
            }catch(Throwable e){if(!closed)listener.failure(e.getClass().getSimpleName()+": "+e.getMessage());}
            finally{if(skills!=null)skills.delete();if(extensions!=null)extensions.delete();}
        },"pi-rpc").start();
    }
    synchronized void send(JSONObject command) throws IOException {
        if(closed||writer==null)throw new IOException("Engine not started");
        writer.write(command.toString()); writer.newLine(); writer.flush();
    }
    void respondExtension(String id,String value){
        try{
            JSONObject r=new JSONObject();r.put("type","extension_ui_response");r.put("id",id);r.put("value",value);
            new Thread(()->{try{send(r);}catch(Exception e){if(!closed)listener.failure("Extension response failed: "+e.getMessage());}},"pi-ui").start();
        }catch(Exception e){if(!closed)listener.failure("Extension response failed: "+e.getMessage());}
    }
    void cancelExtension(String id){
        try{
            JSONObject r=new JSONObject();r.put("type","extension_ui_response");r.put("id",id);r.put("cancelled",true);
            new Thread(()->{try{send(r);}catch(Exception e){if(!closed)listener.failure("Extension response failed: "+e.getMessage());}},"pi-ui").start();
        }catch(Exception e){if(!closed)listener.failure("Extension response failed: "+e.getMessage());}
    }
    void prompt(String text) {
        new Thread(()->{try{dns();send(object("id",UUID.randomUUID().toString(),"type","prompt","message",text));}
        catch(Exception e){if(!closed)listener.failure(e.getMessage());}},"pi-send").start();
    }
    void abort(){new Thread(()->{try{send(object("type","abort"));}catch(Exception e){if(!closed)listener.failure(e.getMessage());}},"pi-abort").start();}
    void close(){
        Process p=detach();
        if(p!=null)p.destroy();
    }
    // Bounded wait for the child to exit, so its session file is no longer written when it is moved.
    // Call off the UI thread: it can block for a few seconds.
    private Thread closer;
    void closeAndWait(){
        Process p;
        synchronized(this){
            p=detach();
            if(p!=null)closer=Thread.currentThread();
        }
        if(p==null){
            Thread waiting;
            synchronized(this){waiting=closer;}
            if(waiting!=null&&waiting!=Thread.currentThread()){
                try{waiting.join(6000);}catch(InterruptedException e){Thread.currentThread().interrupt();}
            }
            return;
        }
        p.destroy();
        try{
            if(!p.waitFor(3,TimeUnit.SECONDS)){p.destroyForcibly();p.waitFor(2,TimeUnit.SECONDS);}
        }catch(InterruptedException e){Thread.currentThread().interrupt();}
        synchronized(this){if(closer==Thread.currentThread())closer=null;}
    }
    private synchronized Process detach(){
        closed=true;
        Process p=process; process=null; writer=null;
        return p;
    }
}
