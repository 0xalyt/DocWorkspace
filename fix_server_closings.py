import os, sys

p = r"apps\windows\src-tauri/src/server.rs"
abs = os.path.abspath(p)
print("abs:", abs)
print("exists:", os.path.exists(abs))

with open(abs, "rb") as f:
    data = f.read()

print("};) count:", data.count(b"};)"))
print("}); count:", data.count(b"});"))
print("}) count:", data.count(b"}"))

data2 = data.replace(b"};)", b"}")
print("after replace };) count:", data2.count(b"};)"))
print("after replace }); count:", data2.count(b"});"))
print("after replace }) count:", data2.count(b"}"))

with open(abs, "wb") as f:
    f.write(data2)

with open(abs, "rb") as f:
    data3 = f.read()
print("verify };) count:", data3.count(b"};)"))
print("verify }); count:", data3.count(b"});"))
print("verify }) count:", data3.count(b"}"))