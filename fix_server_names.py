import re

p = r"apps\windows\src-tauri\src\server.rs"
s = open(p, encoding="utf-8").read()

# Fix mangled names: stest!(name(), ... -> stest!(name, ...
def fix(mo):
    name = mo.group(1)
    clean = name.split("(", 1)[0]
    return "stest!(" + clean + ", "

s2 = re.sub(r"stest!\(([a-zA-Z_][a-zA-Z0-9_]*)\(\), ", fix, s)

left = re.findall(r"stest!\(([a-zA-Z_][a-zA-Z0-9_]*)\(\), ", s2)
assert not left, left[:10]
names = re.findall(r"stest!\(([a-zA-Z_][a-zA-Z0-9_]*)\s*,", s2)
dups = [n for n in set(names) if names.count(n) > 1]
assert not dups, dups

open(p, "w", encoding="utf-8").write(s2)
print("fixed", len(names), "server tests; unique:", len(set(names)))