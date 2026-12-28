import json,subprocess,sys,time,urllib.request,os
g=lambda u:json.load(urllib.request.urlopen(u,timeout=60))
for q in ("multilingual-e5-small gguf","granite-embedding multilingual gguf","embeddinggemma gguf","bge-m3 gguf","arctic-embed multilingual gguf","qwen3-embedding 0.6b gguf"):
    for m in g("https://huggingface.co/api/models?limit=6&sort=downloads&direction=-1&search="+q.replace(" ","%20")):
        print("RESULT repo",m["id"],m.get("downloads"),[t for t in m.get("tags",[]) if t.startswith("license")])
def files(repo):
    try: i=g(f"https://huggingface.co/api/models/{repo}")
    except Exception as e: print("RESULT none",repo,e); return []
    out=[(f["path"],f["size"],f.get("lfs",{}).get("oid")) for f in g(f"https://huggingface.co/api/models/{repo}/tree/{i['sha']}?recursive=true") if f["path"].endswith(".gguf")]
    for f in out: print("RESULT file",repo,i["sha"],i.get("gated"),*f)
    return [(f"https://huggingface.co/{repo}/resolve/{i['sha']}/{f[0]}",)+f for f in out]
docs=["The rent is due on the fifth of every month.","My sister Anita lives in Pune and works as a nurse.","വാടക എല്ലാ മാസവും അഞ്ചാം തീയതി കൊടുക്കണം.","मेरी बहन पुणे में नर्स है।","The router password is written on the blue card.","Boil the rice for twelve minutes and add salt.","nmap -sV scans a host for service versions.","The dog has an appointment with the vet on Friday."]
qs=[("when do I have to pay my landlord",{0,2}),("who in my family works in a hospital",{1,3}),("മകാൻ വാടക എപ്പോൾ",{0,2}),("वाई-फाई का पासवर्ड कहाँ है",{4}),("how long do I cook it",{5}),("find open ports",{6}),("pet doctor",{7}),("എന്റെ സഹോദരി എവിടെ താമസിക്കുന്നു",{1,3})]
def run(name,url,qp,dp,pool):
    p="/tmp/e.gguf"; subprocess.run(["curl","-sfL","-o",p,url],check=True)
    def emb(texts):
        open("/tmp/p.txt","w").write("\n".join(texts)); t=time.time()
        r=subprocess.run(["/usr/bin/time","-v","/tmp/b/bin/llama-embedding","-m",p,"-f","/tmp/p.txt","--pooling",pool,"--embd-normalize","2","--embd-output-format","json","-t","4","-c","2048","-b","2048","-ub","2048"],capture_output=True,text=True)
        if r.returncode: print("RESULT",name,"failed",r.stderr[-600:].replace("\n"," | ")); return None,0,""
        mem=[l.strip() for l in r.stderr.split("\n") if "Maximum resident" in l]
        return [d["embedding"] for d in json.loads(r.stdout)["data"]],time.time()-t,mem
    d,td,mem=emb([dp+x for x in docs]); 
    if not d: return
    q,tq,_=emb([qp+x for x,_ in qs]); ok=0
    for (text,want),v in zip(qs,q):
        s=sorted(((sum(a*b for a,b in zip(v,w)),i) for i,w in enumerate(d)),reverse=True)
        good=s[0][1] in want; ok+=good
        print("RESULT",name,"OK" if good else "MISS",text,"->",docs[s[0][1]][:40],[round(x[0],2) for x in s[:3]])
    _,t1,_=emb(["The quick brown fox jumps over the lazy dog near the river bank. "*24]*8)
    print("RESULT",name,"score",ok,"of",len(qs),"dims",len(d[0]),mem,"8 long texts",round(t1,1),"s size",os.path.getsize(p))
cands=[("ggml-org/embeddinggemma-300M-GGUF","task: search result | query: ","title: none | text: ","mean"),("unsloth/embeddinggemma-300m-GGUF","task: search result | query: ","title: none | text: ","mean"),("Qwen/Qwen3-Embedding-0.6B-GGUF","Instruct: Given a question, find the note that answers it\\nQuery: ","","last")]
seen=[m["id"] for m in g("https://huggingface.co/api/models?limit=5&sort=downloads&direction=-1&search=multilingual-e5-small%20gguf")]
cands=[(r,"query: ","passage: ","mean") for r in seen[:3]]+cands
gr=[m["id"] for m in g("https://huggingface.co/api/models?limit=4&sort=downloads&direction=-1&search=granite-embedding-107m-multilingual%20gguf")]
cands+=[(r,"","","cls") for r in gr[:2]]
import re
for repo,qp,dp,pool in cands:
    f=files(repo); best=[x for x in f if re.search(r"q8_0",x[1],re.I)] or [x for x in f if re.search(r"f16",x[1],re.I)]
    if best:
        try: run(best[0][1],best[0][0],qp,dp,pool)
        except Exception as e: print("RESULT",repo,"error",e)
