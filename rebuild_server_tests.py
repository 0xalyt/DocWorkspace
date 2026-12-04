import re

p = r"apps\windows/src-tauri/src/server.rs"
s = open(p, encoding="utf-8").read()

# Find all test function declarations (clean ones, without the injected guard lines).
fn_pat = re.compile(
    r"#\[(tokio::test|test)\]\s*\n\s*(async fn|fn) ([a-zA-Z_][a-zA-Z0-9_]*)\(\)\s*\{"
)
tests = []
for mo in fn_pat.finditer(s):
    is_async = mo.group(1) == "tokio::test"
    name = mo.group(3)
    brace_pos = s.find("{", mo.end() - 1)
    d = 1
    j = brace_pos + 1
    while j < len(s) and d > 0:
        c = s[j]
        if c == '{':
            d += 1
        elif c == '}':
            d -= 1
        j += 1
    fn_body = s[brace_pos:j]
    # Skip corrupted bodies that contain the injected guard lines.
    if "let _guard = SERIAL.lock();" in fn_body:
        continue
    tests.append((name, is_async, fn_body, mo.start()))

print("found", len(tests), "clean test bodies")

# Locate the mod tests block.
m = re.search(r"\nmod tests \{\n", s)
assert m, "server tests module not found"
mod_open = m.end()
# Find the matching closing brace by scanning from mod_open.
depth = 1
i = mod_open
end = None
while i < len(s) and depth > 0:
    c = s[i]
    if c == '{':
        depth += 1
    elif c == '}':
        depth -= 1
        if depth == 0:
            end = i + 1
            break
    i += 1
assert end, "server tests module end not found"

# Extract helper functions that appear before the first test.
first_test_pos = tests[0][3] if tests else len(s)
helpers = s[mod_open:first_test_pos]
# Strip the old macro/imports from helpers.
helpers = re.sub(r"    /// Wrapper:.*?\n", "", helpers, flags=re.DOTALL)
helpers = re.sub(r"    macro_rules! stest \{.*?\n    \}\n", "", helpers, flags=re.DOTALL)
helpers = re.sub(r"    use std::sync::Mutex;\n", "", helpers)
helpers = re.sub(r"    lazy_static::lazy_static! \{.*?\n    \}\n", "", helpers, flags=re.DOTALL)
helpers = re.sub(r"    use super::\*;\n", "", helpers)
helpers = re.sub(r"    use axum::body::to_bytes;\n", "", helpers)
helpers = re.sub(r"    use axum::http::\{Request, StatusCode\};\n", "", helpers)
helpers = re.sub(r"    use tower::ServiceExt;\n", "", helpers)
helpers = helpers.strip("\n")

lines = []
lines.append("mod tests {")
lines.append("    use std::sync::Mutex;")
lines.append("    lazy_static::lazy_static! {")
lines.append("        static ref SERIAL: Mutex<()> = Mutex::new(());")
lines.append("    }")
lines.append("")
lines.append("    use super::*;")
lines.append("    use axum::body::to_bytes;")
lines.append("    use axum::http::{Request, StatusCode};")
lines.append("    use tower::ServiceExt;")
lines.append("")
if helpers:
    lines.append(helpers)
    lines.append("")

for name, is_async, fn_body, _ in tests:
    if is_async:
        lines.append("    #[tokio::test]")
        lines.append("    async fn %s() {" % name)
    else:
        lines.append("    #[test]")
        lines.append("    fn %s() {" % name)
    lines.append("        let _guard = SERIAL.lock();")
    lines.append("        crate::recovery::gate().reset_ready_for_tests();")
    lines.append("        crate::db::set_db_path(None);")
    lines.append("        crate::db::set_backup_dir(None);")
    lines.append("        crate::db::set_versions_dir(None);")
    lines.append("        crate::db::set_legacy_backups_dir(None);")
    lines.append("        crate::db::set_legacy_versions_dir(None);")
    lines.append("        crate::db::set_appdata_dir(None);")
    for ln in fn_body.split("\n"):
        if ln.strip() == "":
            lines.append("")
        else:
            lines.append("        " + ln)
    lines.append("    }")
    lines.append("")

new_module = "\n".join(lines).rstrip("\n") + "\n"
s = s[:m.start() + 1] + new_module + s[end:]
open(p, "w", encoding="utf-8").write(s)
print("rewrote server tests module with", len(tests), "tests")