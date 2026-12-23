    private void copyAssets(String from,File to) throws IOException {
        String[] names=app.getAssets().list(from);
        if(names.length==0){copy(from,to);return;}
        for(String n:names)copyAssets(from+"/"+n,new File(to,n));
    }
    void probe() {
        new Thread(()->{
            try(java.net.Socket s=new java.net.Socket("127.0.0.1",8766)) {
                BufferedReader in=new BufferedReader(new InputStreamReader(s.getInputStream(),StandardCharsets.UTF_8));
                OutputStream out=s.getOutputStream();
                JSONObject run=new JSONObject(in.readLine());
                if(run.has("auth")){
                    JSONObject a=run.getJSONObject("auth");
                    testAuth(new Config("x",a.getString("base"),"test-model",a.getString("key")),(message,finished,passed)->{
                        try{out.write((object("type","auth","message",message,"finished",finished,"passed",passed).toString()+"\n").getBytes(StandardCharsets.UTF_8));out.flush();}
                        catch(Exception e){android.util.Log.e("engineprobe","auth",e);}
                    });
                    in.readLine();return;
                }
                prepare();
                File files=new File(prefix.getParentFile().getPath());
                if(!run.optBoolean("keep"))removeTree(new File(files,"profiles"));
                File home=new File(files,"home"),agent=new File(files,"profiles/me/agent"),cwd=new File(files,"profiles/me/workspace");
                home.mkdirs();agent.mkdirs();cwd.mkdirs();
                copyAssets("probe",new File(agent,"probe"));
                Config cfg=new Config("x","http://127.0.0.1:8765/v1","test-model","sk-PROBE-SECRET");
                configure(agent,cfg);
                JSONObject make=run.getJSONObject("files");
                for(Iterator<String> i=make.keys();i.hasNext();){String k=i.next();put(new File(files,k),make.getString(k));}
                List<String> cmd=new ArrayList<>(Arrays.asList(executable(),"--mode","rpc","--provider","lab","--model",cfg.model));
                org.json.JSONArray extra=run.getJSONArray("args");
                for(int i=0;i<extra.length();i++)cmd.add(extra.getString(i).replace("$AGENT",agent.getPath()));
                ProcessBuilder pb=builder(cmd,home,agent,cwd,cfg);
                pb.environment().put("CC_SAFETY_NET_HOME",new File(files,"guard").getPath());
                JSONObject env=run.getJSONObject("env");
                for(Iterator<String> i=env.keys();i.hasNext();){String k=i.next();pb.environment().put(k,env.getString(k).replace("$AGENT",agent.getPath()));}
                Process p=pb.redirectErrorStream(true).start();
                new Thread(()->{try{InputStream o=p.getInputStream();byte[] buf=new byte[8192];int n;while((n=o.read(buf))!=-1){out.write(buf,0,n);out.flush();}}catch(IOException ignored){}}).start();
                Writer w=new OutputStreamWriter(p.getOutputStream(),StandardCharsets.UTF_8);
                String line;while((line=in.readLine())!=null){w.write(line+"\n");w.flush();}
                p.destroy();
            }catch(Exception e){android.util.Log.e("engineprobe","probe failed",e);}
        }).start();
    }
}
