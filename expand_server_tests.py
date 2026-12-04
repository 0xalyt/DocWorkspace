import re

p = r"apps\windows/src-tauri/src/server.rs"
s = open(p, encoding="utf-8").read()

# 1) Locate the macro_rules! stest definition and remove it (and its trailing blank line).
m_start = s.find("    macro_rules! stest {")
assert m_start != -1, "macro not found"
# Find the matching closing brace for the macro_rules! block.
brace_pos = s.find("{", m_start)
d = 1
j = brace_pos + 1
while j < len(s) and d > 0:
    c = s[j]
    if c == '{':
        d += 1
    elif c == '}':
        d -= 1
    j += 1
# j is one past the macro's closing brace.
# Also consume the following blank line.
k = j
while k < len(s) and s[k] in " \t\r\n":
    k += 1
s = s[:m_start] + s[k:]

# 2) Expand each remaining stest! invocation into a plain test function.
pat = re.compile(r"stest!\([a-zA-Z_][a-zA-Z0-9_]*, (async )?\{")
count = 0
pos = 0
while True:
    mo = pat.search(s, pos)
    if not mo:
        break
    is_async = mo.group(1) is not None
    name_start = mo.start() + len("stest!(")
    name_end = s.find(",", name_start)
    name = s[name_start:name_end].strip()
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
    body = s[brace_pos:j]
    if is_async:
        repl = (
            "    #[tokio::test]\n"
            "    async fn %s() {\n"
            "        let _guard = SERIAL.lock();\n"
            "        crate::recovery::gate().reset_ready_for_tests();\n"
            "        crate::db::set_db_path(None);\n"
            "        crate::db::set_backup_dir(None);\n"
            "        crate::db::set_versions_dir(None);\n"
            "        crate::db::set_legacy_backups_dir(None);\n"
            "        crate::db::set_legacy_versions_dir(None);\n"
            "        crate::db::set_appdata_dir(None);\n"
            "%s\n"
            "    };\n"
        ) % (name, body)
    else:
        repl = (
            "    #[test]\n"
            "    fn %s() {\n"
            "        let _guard = SERIAL.lock();\n"
            "        crate::recovery::gate().reset_ready_for_tests();\n"
            "        crate::db::set_db_path(None);\n"
            "        crate::db::set_backup_dir(None);\n"
            "        crate::db::set_versions_dir(None);\n"
            "        crate::db::set_legacy_backups_dir(None);\n"
            "        crate::db::set_legacy_versions_dir(None);\n"
            "        crate::db::set_appdata_dir(None);\n"
            "%s\n"
            "    };\n"
        ) % (name, body)
    s = s[:mo.start()] + repl + s[j:]
    count += 1
    pos = mo.start() + len(repl)

open(p, "w", encoding="utf-8").write(s)
print("expanded", count, "stest! invocations")