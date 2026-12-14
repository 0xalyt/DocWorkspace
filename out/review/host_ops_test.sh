#!/usr/bin/env bash
# Exercises the real host protocol against the real Windows folder share.
set -u
BASE="https://192.168.71.34:47821"
TOKEN="$1"
AUTH="Authorization: Bearer $TOKEN"
DIR="/c/Users/garvd/Documents/DocWorkspace Test"
JSON="Content-Type: application/json"

post() { curl -sk -X POST "$BASE/v1/ops" -H "$AUTH" -H "$JSON" -d "$1"; echo; }

ROOT=$(curl -sk "$BASE/v1/roots" -H "$AUTH" | python -c "import sys,json;d=json.load(sys.stdin);print(next(r['root_id'] for r in d['roots'] if r['name']=='DocWorkspace Test'))")
echo "root=$ROOT"

echo "--- create_file"
post "{\"op_id\":\"test-create-1\",\"kind\":\"create_file\",\"root_id\":\"$ROOT\",\"dir_path\":\"\",\"name\":\"phone-note.txt\",\"content_b64\":\"Y3JlYXRlZCBmcm9tIHRoZSBwcm90b2NvbCB0ZXN0Cg==\"}"
ls -l "$DIR/phone-note.txt" 2>/dev/null && cat "$DIR/phone-note.txt"

echo "--- create_folder"
post "{\"op_id\":\"test-folder-1\",\"kind\":\"create_folder\",\"root_id\":\"$ROOT\",\"dir_path\":\"\",\"name\":\"From Phone\",\"content_b64\":\"\"}"
ls -d "$DIR/From Phone" 2>/dev/null

echo "--- rename"
post "{\"op_id\":\"test-rename-1\",\"kind\":\"rename\",\"root_id\":\"$ROOT\",\"rel_path\":\"phone-note.txt\",\"name\":\"phone-note-renamed.txt\",\"content_b64\":\"\"}"
ls -l "$DIR/phone-note-renamed.txt" 2>/dev/null

echo "--- rename retry (same op id, must not rename twice)"
post "{\"op_id\":\"test-rename-1\",\"kind\":\"rename\",\"root_id\":\"$ROOT\",\"rel_path\":\"phone-note.txt\",\"name\":\"phone-note-renamed.txt\",\"content_b64\":\"\"}"

echo "--- move"
post "{\"op_id\":\"test-move-1\",\"kind\":\"move\",\"root_id\":\"$ROOT\",\"rel_path\":\"phone-note-renamed.txt\",\"dest_dir\":\"Notes\",\"content_b64\":\"\"}"
ls -l "$DIR/Notes/phone-note-renamed.txt" 2>/dev/null

echo "--- delete empty folder"
post "{\"op_id\":\"test-delete-dir-1\",\"kind\":\"delete\",\"root_id\":\"$ROOT\",\"rel_path\":\"From Phone\",\"content_b64\":\"\"}"
ls -d "$DIR/From Phone" 2>/dev/null || echo "folder gone"

echo "--- delete non-empty folder (must be refused)"
post "{\"op_id\":\"test-delete-dir-2\",\"kind\":\"delete\",\"root_id\":\"$ROOT\",\"rel_path\":\"Notes\",\"content_b64\":\"\"}"
ls -d "$DIR/Notes" 2>/dev/null

echo "--- delete file"
post "{\"op_id\":\"test-delete-1\",\"kind\":\"delete\",\"root_id\":\"$ROOT\",\"rel_path\":\"Notes/phone-note-renamed.txt\",\"content_b64\":\"\"}"
ls -l "$DIR/Notes/phone-note-renamed.txt" 2>/dev/null || echo "file gone"

echo "--- traversal refused"
post "{\"op_id\":\"test-traversal-1\",\"kind\":\"delete\",\"root_id\":\"$ROOT\",\"rel_path\":\"../devin-prompt-2.txt\",\"content_b64\":\"\"}"
ls -l "/c/Users/garvd/Documents/devin-prompt-2.txt" 2>/dev/null | cut -d' ' -f5-
