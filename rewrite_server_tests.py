import re

p = r"apps\windows/src-tauri/src/server.rs"
s = open(p, encoding="utf-8").read()

# Locate the mod tests block.
m = re.search(r"\nmod tests \{\n", s)
assert m, "server tests module not found"
mod_open = m.end()  # position after "mod tests {\n"

# Find the matching closing brace.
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

body = s[mod_open:end - 1]

# Extract the original test bodies: find every `#[tokio::test]` / `#[test]` block.
# They were already converted to plain functions by the earlier script. Find them.
fn_pat = re.compile(
    r"(\s*)#\[(tokio::test|test)\]\s*\n\s*(async fn|fn) ([a-zA-Z_][a-zA-Z0-9_]*)\(\)\s*\{"
)
tests = []
for mo in fn_pat.finditer(body):
    indent = mo.group(1)
    is_async = mo.group(2) == "tokio::test"
    fn_kind = mo.group(3)
    name = mo.group(4)
    brace_pos = body.find("{", mo.end() - 1)
    d = 1
    j = brace_pos + 1
    while j < len(body) and d > 0:
        c = body[j]
        if c == '{':
            d += 1
        elif c == '}':
            d -= 1
        j += 1
    fn_body = body[brace_pos:j]  # includes outer braces
    tests.append((name, is_async, fn_body))

# Build the new module.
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
# Keep helper functions that appear before the first test.
first_test_pos = fn_pat.search(body).start() if tests else len(body)
helpers = body[:first_test_pos]
# Strip the old macro/imports from helpers.
helpers = re.sub(r"    /// Wrapper:.*?\n", "", helpers, flags=re.DOTALL)
helpers = re.sub(r"    macro_rules! stest \{.*?\n    \}\n", "", helpers, flags=re.DOTALL)
helpers = re.sub(r"    use std::sync::Mutex;\n", "", helpers)
helpers = re.sub(r"    lazy_static::lazy_static! \{.*?\n    \}\n", "", helpers, flags=re.DOTALL)
lines.append(helpers.rstrip("\n"))
lines.append("")

for name, is_async, fn_body in tests:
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
    # Indent the body by 8 spaces.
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