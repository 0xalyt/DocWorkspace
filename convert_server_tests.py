import re

p = r"apps\windows\src-tauri\src\server.rs"
s = open(p, encoding="utf-8").read()

m = re.search(r"mod tests \{\n", s)
assert m, "server tests module not found"
anchor = m.end()

macro = (
    "    use std::sync::Mutex;\n"
    "    lazy_static::lazy_static! {\n"
    "        static ref SERIAL: Mutex<()> = Mutex::new(());\n"
    "    }\n\n"
    "    /// Wrapper: serializes server tests behind a global mutex and resets process-global\n"
    "    /// mutable state (recovery gate + db path/dir overrides) before each test.\n"
    "    macro_rules! stest {\n"
    "        ($name:ident, async $body:block) => {\n"
    "            #[tokio::test]\n"
    "            async fn $name() {\n"
    "                let _guard = SERIAL.lock();\n"
    "                crate::recovery::gate().reset_ready_for_tests();\n"
    "                crate::db::set_db_path(None);\n"
    "                crate::db::set_backup_dir(None);\n"
    "                crate::db::set_versions_dir(None);\n"
    "                crate::db::set_legacy_backups_dir(None);\n"
    "                crate::db::set_legacy_versions_dir(None);\n"
    "                crate::db::set_appdata_dir(None);\n"
    "                $body\n"
    "            }\n"
    "        };\n"
    "        ($name:ident, $body:block) => {\n"
    "            #[test]\n"
    "            fn $name() {\n"
    "                let _guard = SERIAL.lock();\n"
    "                crate::recovery::gate().reset_ready_for_tests();\n"
    "                crate::db::set_db_path(None);\n"
    "                crate::db::set_backup_dir(None);\n"
    "                crate::db::set_versions_dir(None);\n"
    "                crate::db::set_legacy_backups_dir(None);\n"
    "                crate::db::set_legacy_versions_dir(None);\n"
    "                crate::db::set_appdata_dir(None);\n"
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
assert mod_end, "server tests module end not found"
region = s[region_start:mod_end]

# Match attributes only when they are the first non-whitespace thing on their line.
tokio_attr = re.compile(r"(?m)^\s*#\[(tokio::test|test)\]")
out = []
idx = 0
count_async = 0
count_sync = 0
for mo in tokio_attr.finditer(region):
    out.append(region[idx:mo.start()])
    attr = mo.group(1)
    is_async = attr == "tokio::test"
    # find fn after the attribute
    fn_pos = region.find("fn ", mo.end())
    assert fn_pos != -1, "no fn after attr at %d" % mo.start()
    brace_pos = region.find("{", fn_pos)
    assert brace_pos != -1, "no body at %d" % mo.start()
    name = region[fn_pos + 3:brace_pos].strip()
    if name.startswith("async "):
        name = name[6:].strip()
        is_async = True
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
    if is_async:
        out.append("stest!(%s, async %s)" % (name, body))
        count_async += 1
    else:
        out.append("stest!(%s, %s)" % (name, body))
        count_sync += 1
    idx = j
out.append(region[idx:])

new_region = "".join(out)
s = s[:region_start] + new_region + s[mod_end:]
open(p, "w", encoding="utf-8").write(s)
print("converted async=%d sync=%d" % (count_async, count_sync))