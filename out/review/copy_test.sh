#!/usr/bin/env bash
# Live copy test against the real Windows folder through the running host.
# Usage: copy_test.sh <bearer-token>
set -u
BASE=https://127.0.0.1:47821
TOKEN="${1:?bearer token required}"
ROOT=f23547f3-0f78-41f8-8f6d-df370bab7f4a
DIR="C:/Users/garvd/Documents/DocWorkspace Test"
pass=0
fail=0

push() { # op_id kind rel_path name dest_dir
  curl -sk -X POST "$BASE/v1/ops" \
    -H "authorization: Bearer $TOKEN" -H 'content-type: application/json' \
    -d "{\"op_id\":\"$1\",\"file_id\":\"\",\"base_rev\":0,\"kind\":\"$2\",\"content_b64\":\"\",\"root_id\":\"$ROOT\",\"rel_path\":\"$3\",\"name\":\"$4\",\"dest_dir\":\"$5\"}"
}

check() { # label expected actual
  if [ "$2" = "$3" ]; then echo "PASS $1"; pass=$((pass+1)); else echo "FAIL $1 (want $2, got $3)"; fail=$((fail+1)); fi
}

status_of() { printf '%s' "$1" | grep -o '"status":"[A-Z_]*"' | head -1 | cut -d'"' -f4; }

# --- fixtures --------------------------------------------------------------
printf 'copy me\n' > "$DIR/readme.txt"
rm -rf "$DIR/CopySource" "$DIR/CopySource2" "$DIR/readme copy.txt"
mkdir -p "$DIR/CopySource"
printf 'inner bytes\n' > "$DIR/CopySource/inner.txt"

# --- A: copy a file --------------------------------------------------------
A="cp-file-$(date +%s)"
R=$(push "$A" copy "readme.txt" "readme copy.txt" "")
check "A copy file APPLIED" APPLIED "$(status_of "$R")"
if cmp -s "$DIR/readme.txt" "$DIR/readme copy.txt"; then echo "PASS A bytes match"; pass=$((pass+1)); else echo "FAIL A bytes differ"; fail=$((fail+1)); fi

# --- B: same op id retried ------------------------------------------------
R=$(push "$A" copy "readme.txt" "readme copy.txt" "")
check "B retry APPLIED" APPLIED "$(status_of "$R")"
N=$(ls -1 "$DIR" | grep -c '^readme copy.txt$')
check "B still one copy" 1 "$N"

# --- C: same name, new op id ---------------------------------------------
R=$(push "cp-dup-$(date +%s)" copy "readme.txt" "readme copy.txt" "")
check "C duplicate name REFUSED" REJECTED "$(status_of "$R")"

# --- D: copy a folder ----------------------------------------------------
D="cp-dir-$(date +%s)"
R=$(push "$D" copy "CopySource" "CopySource2" "")
check "D copy folder APPLIED" APPLIED "$(status_of "$R")"
if cmp -s "$DIR/CopySource/inner.txt" "$DIR/CopySource2/inner.txt"; then echo "PASS D nested file copied"; pass=$((pass+1)); else echo "FAIL D nested file missing"; fail=$((fail+1)); fi

# --- E: destination that does not exist ----------------------------------
R=$(push "cp-nodest-$(date +%s)" copy "readme.txt" "x.txt" "NoSuchFolder")
check "E missing destination REFUSED" REJECTED "$(status_of "$R")"

# --- F: same op id, different destination --------------------------------
R=$(push "$A" copy "readme.txt" "readme copy.txt" "CopySource")
check "F op id reuse REFUSED" REJECTED "$(status_of "$R")"

# --- G: the copy is in the index the phone reads -------------------------
T=$(curl -sk -H "authorization: Bearer $TOKEN" "$BASE/v1/tree?root_id=$ROOT&dir=")
printf '%s' "$T" | grep -q '"readme copy.txt"' && { echo "PASS G copy listed"; pass=$((pass+1)); } || { echo "FAIL G copy not listed"; fail=$((fail+1)); }

T2=$(curl -sk -H "authorization: Bearer $TOKEN" "$BASE/v1/tree?root_id=$ROOT&dir=CopySource2")
printf '%s' "$T2" | grep -q '"inner.txt"' && { echo "PASS G nested copy listed"; pass=$((pass+1)); } || { echo "FAIL G nested copy not listed"; fail=$((fail+1)); }

# --- cleanup -------------------------------------------------------------
rm -rf "$DIR/CopySource" "$DIR/CopySource2" "$DIR/readme copy.txt"
printf 'hello from the PC\n' > "$DIR/readme.txt"
echo "RESULT $pass passed, $fail failed"
