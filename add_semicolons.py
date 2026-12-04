import re

p = r"apps\windows\src-tauri\src\commands.rs"
s = open(p, encoding="utf-8").read()

# Each test! invocation is a statement that expands to an item (fn). Add a trailing semicolon
# after the closing }) when not already present. The body always ends with "    })" on its own line.
pat = re.compile(r"(\n    test!\([a-zA-Z_][a-zA-Z0-9_]*, \{.*?\n    \}\))\n", re.DOTALL)
def repl(mo):
    return mo.group(1) + ";\n"

s2, n = pat.subn(repl, s)
assert n == 79, n
open(p, "w", encoding="utf-8").write(s2)
print("added semicolons to", n, "test! invocations")