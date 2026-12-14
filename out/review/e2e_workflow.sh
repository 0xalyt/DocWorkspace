#!/usr/bin/env bash
# Full Android-protocol workflow against the live Windows host.
# Fields per server.rs OpPushBody: name (not file_name/new_name), dir_path, file_id, content_b64.
set -u
TOKEN="${1:?token required}"
BASE="https://127.0.0.1:47821"
ROOT_ID="f23547f3-0f78-41f8-8f6d-df370bab7f4a"
TESTDIR="/c/Users/garvd/Documents/DocWorkspace Test"
PASS=0; FAIL=0
STAMP=$(date +%H%M%S)
F1="e2e-phone-note-$STAMP.txt"
F2="e2e-phone-note-$STAMP copy.txt"
F3="e2e-renamed-$STAMP.txt"
ok() { if [ "$2" = "$3" ]; then echo "PASS: $1"; PASS=$((PASS+1)); else echo "FAIL: $1 (got: $2 want: $3)"; FAIL=$((FAIL+1)); fi }
uid() { powershell.exe -NoProfile -Command '[guid]::NewGuid().ToString()' | tr -d '\r'; }
op() { curl -sk -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -X POST "$BASE/v1/ops" -d "$1"; }

# browse
tree=$(curl -sk -H "Authorization: Bearer $TOKEN" "$BASE/v1/tree?root_id=$ROOT_ID&path=")
case "$tree" in *'"entries"'*) ok "browse tree" "entries" "entries";; *) ok "browse tree" "no entries" "entries";; esac

# create file
OP1=$(uid)
r=$(op "{\"op_id\":\"$OP1\",\"kind\":\"create_file\",\"root_id\":\"$ROOT_ID\",\"dir_path\":\"\",\"name\":\"$F1\",\"content_b64\":\"aGVsbG8gZnJvbSBwaG9uZQo=\",\"base_rev\":0}")
echo "create: $r"
[ -f "$TESTDIR/$F1" ] && ok "create on disk" "$(head -1 "$TESTDIR/$F1")" "hello from phone" || ok "create on disk" "missing" "hello from phone"

# find file_id from tree for edits
FID=$(curl -sk -H "Authorization: Bearer $TOKEN" "$BASE/v1/tree?root_id=$ROOT_ID&path=" | python -c "import sys,json; d=json.load(sys.stdin); print(next((e.get('file_id') or '' for e in d['entries'] if e['name']=='$F1'),''))")
echo "file_id: $FID"

# edit (replace_content)
OP1b=$(uid)
r=$(op "{\"op_id\":\"$OP1b\",\"kind\":\"replace_content\",\"root_id\":\"$ROOT_ID\",\"file_id\":\"$FID\",\"content_b64\":\"ZWRpdGVkIG9uIHBob25lCg==\",\"base_rev\":1}")
echo "edit: $r"
[ "$(head -1 "$TESTDIR/$F1" 2>/dev/null)" = "edited on phone" ] && ok "edit on disk" "edited on phone" "edited on phone" || ok "edit on disk" "$(head -1 "$TESTDIR/$F1" 2>/dev/null)" "edited on phone"

# copy (name = new name)
OP2=$(uid)
r=$(op "{\"op_id\":\"$OP2\",\"kind\":\"copy\",\"root_id\":\"$ROOT_ID\",\"rel_path\":\"$F1\",\"name\":\"$F2\",\"content_b64\":\"\"}")
echo "copy: $r"
[ -f "$TESTDIR/$F2" ] && ok "copy on disk" "present" "present" || ok "copy on disk" "missing" "present"
if [ -f "$TESTDIR/$F2" ]; then cmp -s "$TESTDIR/$F1" "$TESTDIR/$F2" && ok "copy bytes match" "match" "match" || ok "copy bytes match" "differ" "match"; fi

# rename the copy (name = new name)
OP3=$(uid)
r=$(op "{\"op_id\":\"$OP3\",\"kind\":\"rename\",\"root_id\":\"$ROOT_ID\",\"rel_path\":\"$F2\",\"name\":\"$F3\",\"content_b64\":\"\"}")
echo "rename: $r"
[ -f "$TESTDIR/$F3" ] && ok "rename on disk" "present" "present" || ok "rename on disk" "missing" "present"

# move into Notes
OP4=$(uid)
r=$(op "{\"op_id\":\"$OP4\",\"kind\":\"move\",\"root_id\":\"$ROOT_ID\",\"rel_path\":\"$F3\",\"dest_dir\":\"Notes\",\"content_b64\":\"\"}")
echo "move: $r"
[ -f "$TESTDIR/Notes/$F3" ] && ok "move on disk" "present" "present" || ok "move on disk" "missing" "present"

# delete both
OP5=$(uid); r=$(op "{\"op_id\":\"$OP5\",\"kind\":\"delete\",\"root_id\":\"$ROOT_ID\",\"rel_path\":\"Notes/$F3\",\"content_b64\":\"\"}"); echo "delete-1: $r"
[ ! -f "$TESTDIR/Notes/$F3" ] && ok "delete moved" "gone" "gone" || ok "delete moved" "present" "gone"
OP6=$(uid); r=$(op "{\"op_id\":\"$OP6\",\"kind\":\"delete\",\"root_id\":\"$ROOT_ID\",\"rel_path\":\"$F1\",\"content_b64\":\"\"}"); echo "delete-2: $r"
[ ! -f "$TESTDIR/$F1" ] && ok "delete original" "gone" "gone" || ok "delete original" "present" "gone"

echo "RESULT: $PASS passed, $FAIL failed"
