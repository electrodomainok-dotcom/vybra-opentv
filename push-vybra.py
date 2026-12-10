#!/usr/bin/env python3
"""Sube el último commit local a vybra-opentv/main vía Git Data API y espera la compilación."""
import base64, subprocess, importlib.util, time, sys, os
os.chdir(os.path.dirname(os.path.abspath(__file__)))
spec = importlib.util.spec_from_file_location("gh", "/home/hatch/workspace/custom-connectors/custom.github/bin/github.py")
gh = importlib.util.module_from_spec(spec); spec.loader.exec_module(gh)
api = gh.api
REPO = "electrodomainok-dotcom/vybra-opentv"
files = subprocess.run(["git","show","--name-only","--format=","HEAD"], capture_output=True, text=True).stdout.split()
head = api(f"/repos/{REPO}/git/ref/heads/main")["object"]["sha"]
tree_sha = api(f"/repos/{REPO}/git/commits/{head}")["tree"]["sha"]
entries = []
for path in files:
    blob = api(f"/repos/{REPO}/git/blobs", method="POST",
               data={"content": base64.b64encode(open(path,"rb").read()).decode(), "encoding": "base64"})
    entries.append({"path": path, "mode": "100644", "type": "blob", "sha": blob["sha"]})
tree = api(f"/repos/{REPO}/git/trees", method="POST", data={"base_tree": tree_sha, "tree": entries})
msg = subprocess.run(["git","log","-1","--format=%s"], capture_output=True, text=True).stdout.strip()
commit = api(f"/repos/{REPO}/git/commits", method="POST", data={"message": msg, "tree": tree["sha"], "parents": [head]})
api(f"/repos/{REPO}/git/refs/heads/main", method="PATCH", data={"sha": commit["sha"]})
print("HEAD", commit["sha"], "archivos", len(files), flush=True)
time.sleep(20)
runs = api(f"/repos/{REPO}/actions/runs?per_page=1")["workflow_runs"]
run_id = runs[0]["id"]
print("RUN", run_id, runs[0]["status"], flush=True)
for _ in range(40):
    r = api(f"/repos/{REPO}/actions/runs/{run_id}")
    if r["status"] == "completed":
        print("RESULTADO", r["conclusion"], run_id, flush=True)
        sys.exit(0 if r["conclusion"] == "success" else 1)
    time.sleep(25)
print("TIMEOUT", run_id)
