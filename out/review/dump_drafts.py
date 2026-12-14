import os, sqlite3, hashlib

T = os.path.join(os.environ["LOCALAPPDATA"], "Temp")
p = os.path.join(T, "a-docworkspace.db")
c = sqlite3.connect(p)
for file_id, base_rev, content, updated in c.execute("select fileId, baseRev, content, updatedAt from drafts"):
    b = content.encode("utf-8")
    print(file_id, "baseRev", base_rev, "bytes", len(b), "blake-ish", hashlib.sha256(b).hexdigest()[:16])
    with open(os.path.join(T, f"draft-{file_id}.txt"), "wb") as fh:
        fh.write(b)
