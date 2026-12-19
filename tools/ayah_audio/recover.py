"""Fill only these existing drafts, using the verified per-verse index from the first pass."""
import argparse
import concurrent.futures
import hashlib
import http.client
import json
import os
from pathlib import Path
import subprocess
import time
from mirror import archive, counts, digest, fetch, reviewed, ENTRY, REPO

voice = os.environ["EDITION"]
release_id = int(os.environ["DRAFT_ID"])
pin = os.environ["INDEX_SHA"]
tag = "quran-ayah-128-" + voice.replace(".", "-") + "-v1"
if os.environ["GITHUB_REPOSITORY"] != REPO:
    raise SystemExit("Unexpected repository")
directory = Path(os.environ["RUNNER_TEMP"]) / "ayah"
directory.mkdir(exist_ok=True)
endpoint = f"/repos/{REPO}/releases/{release_id}"


def api(path):
    return json.loads(subprocess.check_output(["gh", "api", path]))


def existing():
    result = {}
    for page in [1,2]:
        items = api(f"{endpoint}/assets?per_page=100&page={page}")
        for a in items:
            if a["state"] == "uploaded":
                result[a["name"]] = a["digest"]
        if len(items)<100:
            break
    return result


def check_draft():
    meta = api(endpoint)
    print(meta["id"], meta["tag_name"], meta["draft"], meta["target_commitish"])
    if (meta["id"]!=release_id or not meta["draft"] or meta["tag_name"]!=tag
            or meta["target_commitish"]!="d9ed14cd0e6362396af3e500adc6b677d526d83d"):
        raise ValueError("Unexpected draft")
    return meta


def upload(path, expected, known):
    sha = "sha256:" + digest(path)
    if expected != sha:
        raise ValueError(f"{path.name} failed source validation")
    if known.get(path.name) == sha:
        return
    for attempt in range(6):
        conn = http.client.HTTPSConnection("uploads.github.com", timeout=180)
        try:
            with path.open("rb") as src:
                conn.request("POST", f"{endpoint}/assets?name={path.name}", body=src,
                    headers={"Authorization":"Bearer " + os.environ["GH_TOKEN"],
                             "User-Agent":"Aaris-Quran-release",
                             "Content-Length":str(path.stat().st_size),
                             "Content-Type":"application/zip" if path.suffix==".zip" else "application/octet-stream"})
                response=conn.getresponse()
                body=response.read()
                if response.status==201:
                    saved=json.loads(body)
                    if saved.get("digest")==sha and saved["size"]==path.stat().st_size:
                        print(f"Uploaded and verified {path.name}")
                        return
                print(f"{path.name}: GitHub upload status {response.status}", body[:200])
        except (OSError,http.client.HTTPException) as e:
            print(f"{path.name} upload interrupted: {e}")
        finally:
            conn.close()
        time.sleep(min(60, 2**(attempt+2)))
        if existing().get(path.name)==sha:
            return
    raise ValueError(f"Could not upload {path.name}")


def run():
    check_draft()
    index=directory/(voice+".idx")
    sums=directory/"SHA256SUMS"
    if digest(index)!=pin or index.stat().st_size!=6236*ENTRY.size:
        raise ValueError("Index mismatch")
    expected={n:"sha256:"+h for h,n in (x.split() for x in sums.read_text().splitlines())}
    if set(expected)!={f"{i:03d}.zip" for i in range(1,115)}|{index.name}:
        raise ValueError("Bad manifest")
    expected["SHA256SUMS"]="sha256:"+digest(sums)
    known=existing()
    upload(index,expected[index.name],known)
    upload(sums,expected[sums.name],known)
    if os.environ.get("MODE")=="check":
        return
    original=index.read_bytes()
    pins=reviewed()
    for i,(_,_,_,sha) in enumerate(ENTRY.iter_unpack(original),1):
        if pins.get((voice,i),sha.hex())!=sha.hex():
            raise ValueError("Reviewed source changed")
        pins[voice,i]=sha.hex()
    first=1
    uploads=[]
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as out, concurrent.futures.ThreadPoolExecutor(max_workers=9) as pool:
        for surah,count in enumerate(counts(),1):
            path=directory/f"{surah:03d}.zip"
            if known.get(path.name)!=expected[path.name]:
                clips=list(pool.map(lambda n: fetch(voice,n,pins),range(first,first+count)))
                idx=archive(path,first,clips)
                if idx!=original[(first-1)*ENTRY.size:(first-1+count)*ENTRY.size]:
                    raise ValueError(f"Index differs at Surah {surah}")
                uploads.append(out.submit(upload,path,expected[path.name],known))
            first+=count
            print(f"{voice} Surah {surah}: {first-1}/6236 MP3s checked")
        for future in uploads:
            future.result()
    for i in range(5):
        if existing()==expected:
            break
        time.sleep(5)
    else:
        raise ValueError("Draft asset inventory differs")
    check_draft()
    resp=subprocess.check_output(["gh","api","--method","PATCH",endpoint,"-F","draft=false","-f","make_latest=false"])
    meta=json.loads(resp)
    if meta["draft"] or meta["tag_name"]!=tag:
        raise ValueError("Release incomplete")
    print("Published",meta["html_url"],"with all 116 verified assets")


if __name__=="__main__":
    run()
