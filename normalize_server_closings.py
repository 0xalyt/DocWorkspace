import re

p = r"apps\windows\src-tauri/src/server.rs"
s = open(p, encoding="utf-8").read()

# Find every stest! invocation and normalize its closing to "})" followed by ";".
# The macro expands to an item, so a trailing semicolon is required.
pat = re.compile(r"stest!\([a-zA-Z_][a-zA-Z0-9_]*, (?:async )?\{")
count = 0
pos = 0
while True:
    mo = pat.search(s, pos)
    if not mo:
        break
    brace_pos = mo.end() - 1  # position of the opening {
    d = 1
    j = brace_pos + 1
    while j < len(s) and d > 0:
        c = s[j]
        if c == '{':
            d += 1
        elif c == '}':
            d -= 1
        j += 1
    # j is one past the matching }
    # Strip any stray ';' that immediately follows (after whitespace).
    k = j
    while k < len(s) and s[k] in " \t\r\n":
        k += 1
    if k < len(s) and s[k] == ';':
        s = s[:k] + s[k + 1:]
        j = k
        while j < len(s) and s[j] in " \t\r\n":
            j += 1
        k = j
    # Now ensure a single ';' follows.
    if k >= len(s) or s[k] != ';':
        s = s[:k] + ";" + s[k:]
        count += 1
    pos = k + 1

open(p, "w", encoding="utf-8").write(s)
print("normalized", count, "stest! closings")