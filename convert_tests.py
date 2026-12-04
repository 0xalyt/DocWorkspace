import re

p = r"apps\windows\src-tauri\src\commands.rs"
s = open(p, encoding="utf-8").read()

m = re.search(r"#\[cfg\(test\)\]\n\nmod tests \{\n", s)
assert m, "test module not found"
anchor = m.end()

macro = (
    "    /// Test wrapper: resets the global recovery gate before each test so\n"
    "    /// parallel test threads do not observe recovery state leaked by a prior test.\n"
    "    macro_rules! test {\n"
    "        ($name:ident, $body:block) => {\n"
    "            #[test]\n"
    "            fn $name() {\n"
    "                crate::recovery::gate().reset_ready_for_tests();\n"
    "                $body\n"
    "            }\n"
    "        };\n"
    "    }\n\n"
)
s = s[:anchor] + macro + s[anchor:]

region_start = anchor + len(macro)

depth = 1
i = region_start
mod_end = None
while i < len(s) and depth > 0:
    c = s[i]
    if c == '{':
        depth += 1
    elif c == '}':
        depth -= 1
        if depth == 0:
            mod_end = i + 1
            break
    i += 1
assert mod_end, "module end not found"

region = s[region_start:mod_end]

out = []
idx = 0
count = 0
while idx < len(region):
    nxt = region.find("#[test]", idx)
    if nxt == -1:
        out.append(region[idx:])
        break
    out.append(region[idx:nxt])
    fn_pos = region.find("fn ", nxt + len("#[test]"))
    assert fn_pos != -1, "test without fn at pos %d" % nxt
    brace_pos = region.find("{", fn_pos)
    assert brace_pos != -1, "fn without body at pos %d" % fn_pos
    name = region[fn_pos + 4:brace_pos].strip()
    d = 1
    j = brace_pos + 1
    while j < len(region) and d > 0:
        c = region[j]
        if c == '{':
            d += 1
        elif c == '}':
            d -= 1
        j += 1
    body = region[brace_pos:j]
    out.append("test!(%s, %s)" % (name, body))
    idx = j
    count += 1

new_region = "".join(out)
s = s[:region_start] + new_region + s[mod_end:]
open(p, "w", encoding="utf-8").write(s)
print("converted %d tests" % count)