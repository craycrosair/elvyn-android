import json,urllib.request,sys
def get(u):
    return urllib.request.urlopen(urllib.request.Request(u,headers={"User-Agent":"probe"}),timeout=60).read()
for r in sys.argv[1:]:
    try:
        i=json.loads(get(f"https://huggingface.co/api/models/{r}?blobs=true"))
    except Exception as e:
        print("##",r,e);continue
    print("##",r,"sha",i.get("sha"),"licence",(i.get("cardData") or {}).get("license"),[t for t in i.get("tags",[]) if "license" in t],"downloads",i.get("downloads"),"gated",i.get("gated"))
    for s in i["siblings"]:
        print("  ",s["rfilename"],s.get("size"),(s.get("lfs") or {}).get("sha256",""))
