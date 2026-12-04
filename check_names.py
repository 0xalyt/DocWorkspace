import re
s = open(r"apps\windows\src-tauri\src\commands.rs", encoding="utf-8").read()
names = re.findall(r"test!\(([a-zA-Z_][a-zA-Z0-9_]*)\(\), \{", s)
print("total", len(names))
dups = [n for n in set(names) if names.count(n) > 1]
print("dups", dups)
print("first 20:", names[:20])