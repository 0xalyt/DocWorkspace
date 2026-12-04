import re

p = r"apps\windows\src-tauri\src\commands.rs"
s = open(p, encoding="utf-8").read()

# Find each test!( invocation and fix the name (strip trailing ()).
def fix(m):
    full = m.group(0)
    name = m.group(1)
    # name currently includes the original parameter list, e.g. "dd_root_success()"
    # Strip everything from the first '(' onward.
    clean = name.split("(", 1)[0]
    return "test!(" + clean + ", {"

s2 = re.sub(r"test!\(([a-zA-Z_][a-zA-Z0-9_]*\([^)]*\))\s*, \{", fix, s)

# Verify no remaining mangled names: any test!( that still contains '(' right after the identifier is bad.
bad = re.findall(r"test!\(([a-zA-Z_][a-zA-Z0-9_]*)\(", s2)
assert not bad, ("still mangled", bad[:10])

# Verify uniqueness of names.
names = re.findall(r"test!\(([a-zA-Z_][a-zA-Z0-9_]*)\s*,", s2)
dups = [n for n in set(names) if names.count(n) > 1]
assert not dups, ("duplicate names", dups)

open(p, "w", encoding="utf-8").write(s2)
print("fixed", len(names), "tests; unique names:", len(set(names)))