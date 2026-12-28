import json,sys,urllib.request,re
# find.py REPO REGEX: prints pinned url, size, digest of the first match, and lists all files
repo,rx=sys.argv[1:3]
g=lambda u:json.load(urllib.request.urlopen(u,timeout=60))
i=g(f"https://huggingface.co/api/models/{repo}")
print("INFO",repo,i["sha"],i.get("cardData",{}).get("license"),i.get("lastModified"),"gated",i.get("gated"),file=sys.stderr)
pick=None
for f in g(f"https://huggingface.co/api/models/{repo}/tree/{i['sha']}?recursive=true"):
    if f["path"].endswith(".gguf"):
        print("INFO  ",f["path"],f["size"],f.get("lfs",{}).get("oid"),file=sys.stderr)
        if not pick and re.search(rx,f["path"]): pick=f["path"]
print(f"https://huggingface.co/{repo}/resolve/{i['sha']}/{pick}" if pick else "")
