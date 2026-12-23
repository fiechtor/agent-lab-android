    void probe(Config cfg) {
        new Thread(()->{
            try(java.net.Socket s=new java.net.Socket("127.0.0.1",8766)) {
                prepare();
                BufferedReader in=new BufferedReader(new InputStreamReader(s.getInputStream(),StandardCharsets.UTF_8));
                OutputStream out=s.getOutputStream();
                JSONObject run=new JSONObject(in.readLine());
                File files=new File(prefix.getParentFile().getPath());
                removeTree(new File(files,"profiles"));removeTree(new File(files,"guard"));
                JSONObject make=run.getJSONObject("files");
                for(Iterator<String> i=make.keys();i.hasNext();){String k=i.next();put(new File(files,k),make.getString(k));}
                File home=new File(files,"home"),agent=new File(files,"profiles/me/agent"),cwd=new File(files,"profiles/me/workspace");
                home.mkdirs();agent.mkdirs();cwd.mkdirs();
                copy("gate.js",new File(agent,"gate.js"));
                for(String sub:new String[]{"ccsn","ccsn/pi","ccsn/chunks"})for(String n:app.getAssets().list(sub))
                    if(n.endsWith(".js")||n.equals("package.json"))copy(sub+"/"+n,new File(agent,sub+"/"+n));
                configure(agent,cfg);
                List<String> cmd=new ArrayList<>(Arrays.asList(executable(),"--mode","rpc","--no-session","--provider","lab","--model",cfg.model,
                    "--no-extensions","--no-mcp","--no-skills","--no-prompt-templates","--no-context-files","--system-prompt","probe"));
                org.json.JSONArray extra=run.getJSONArray("args");
                for(int i=0;i<extra.length();i++)cmd.add(extra.getString(i).replace("$AGENT",agent.getPath()));
                ProcessBuilder pb=builder(cmd,home,agent,cwd,cfg);
                pb.environment().put("CC_SAFETY_NET_HOME",new File(files,"guard").getPath());
                Process p=pb.redirectErrorStream(true).start();
                Thread t=new Thread(()->{try{InputStream o=p.getInputStream();byte[] buf=new byte[8192];int n;while((n=o.read(buf))!=-1){out.write(buf,0,n);out.flush();}}catch(IOException ignored){}});
                t.start();
                Writer w=new OutputStreamWriter(p.getOutputStream(),StandardCharsets.UTF_8);
                String line;while((line=in.readLine())!=null){w.write(line+"\n");w.flush();}
                p.destroy();
            }catch(Exception e){android.util.Log.e("guardprobe","probe failed",e);}
        }).start();
    }
}
