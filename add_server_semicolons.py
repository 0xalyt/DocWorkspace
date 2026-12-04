import re

p = r"apps\windows\src-tauri\src\server.rs"
s = open(p, encoding="utf-8").read()

# Each stest! invocation expands to an item (fn), so it needs a trailing semicolon.
# Find each invocation start, walk to its matching close, then ensure a semicolon
# follows the close (skipping blank lines).
pat = re.compile(r"(?m)^(\s*stest!\([a-zA-Z_][a-zA-Z0-9_]*, (?:async )?\{)")
count = 0
pos = 0
while True:
    mo = pat.search(s, pos)
    if not mo:
        break
    brace_pos = mo.end() - 1
    d = 1
    j = brace_pos + 1
    while j < len(s) and d > 0:
        c = s[j]
        if c == '{':
            d += 1
        elif c == '}':
            d -= 1
        j += 1
    k = j
    while k < len(s) and s[k] in " \t\r\n":
        k += 1
    if k < len(s) and s[k] != ';':
        s = s[:k] + ";" + s[k:]
        count += 1
    pos = k + 1

open(p, "w", encoding="utf-8").write(s)
print("added", count, "semicolons")