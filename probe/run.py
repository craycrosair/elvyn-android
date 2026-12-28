import json,sys,time,urllib.request,subprocess,signal
# usage: run.py LABEL N_PREDICT -- server args
label,n=sys.argv[1],int(sys.argv[2]); args=sys.argv[4:]
SYS="You are ELVYN, a private assistant that runs on this phone. Be accurate, say when you are unsure, and never claim that you did something you did not do."
p=subprocess.Popen(["/tmp/bin/llama-server","--port","9931","-c","4096","-np","1","-b","256","-ub","128","-ctk","q8_0","-ctv","q8_0","-fa","on","--jinja","--no-webui","--cache-ram","0"]+args,stdout=open("/tmp/server.log","a"),stderr=subprocess.STDOUT)
try:
    for _ in range(600):
        try:
            if urllib.request.urlopen("http://127.0.0.1:9931/health",timeout=2).status==200: break
        except Exception: time.sleep(0.5)
        if p.poll() is not None: print("RESULT",label,"server died"); print(open("/tmp/server.log").read()[-3000:]); sys.exit(0)
    tot={}
    for kind,q in json.load(open("probe/prompts.json")):
        t={"chat":0.6,"code":0.2,"pentest":0.4}[kind]
        body={"messages":[{"role":"system","content":SYS},{"role":"user","content":q}],"max_tokens":n,"temperature":t,"top_p":0.9,"top_k":40,"repeat_penalty":1.1,"min_p":0.05,"seed":1,"chat_template_kwargs":{"enable_thinking":False},"cache_prompt":False}
        r=json.load(urllib.request.urlopen(urllib.request.Request("http://127.0.0.1:9931/v1/chat/completions",json.dumps(body).encode(),{"Content-Type":"application/json"}),timeout=900))
        x=r["timings"]; k=tot.setdefault(kind,[0,0,0,0,0,0]); 
        for i,v in enumerate([x["predicted_n"],x["predicted_ms"],x.get("draft_n",0),x.get("draft_n_accepted",0),x["prompt_n"],x["prompt_ms"]]): k[i]+=v
        if len(sys.argv)>3 and sys.argv[3]=="-v": print("TEXT",label,kind,q[:40],"->",(r["choices"][0]["message"].get("content") or "")[:700].replace("\n"," / "))
    a=[sum(v[i] for v in tot.values()) for i in range(6)]
    f=lambda k:f"{1000*k[0]/k[1]:.2f} tok/s acc {k[3]}/{k[2]} steps {k[0]-k[3]} tok/step {k[0]/max(1,k[0]-k[3]):.2f}"
    rss=" ".join(l.split()[0]+str(int(l.split()[1])//1024) for l in open(f"/proc/{p.pid}/status") if l.startswith(("VmHWM","RssAnon","RssFile")))
    print("RESULT",label,"ALL",f(a),f"| read {1000*a[4]/a[5]:.1f} tok/s | {rss} MB")
    for k,v in tot.items(): print("RESULT",label,k,f(v))
finally:
    p.send_signal(signal.SIGINT); p.wait(30)
