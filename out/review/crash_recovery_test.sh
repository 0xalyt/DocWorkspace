#!/usr/bin/env bash
# Proves that a rename, move or delete whose intent row survived a crash in a
# non-terminal state is settled from the disk, not answered "no longer on disk".
set -u
BASE="https://192.168.71.34:47821"
TOKEN="${1:?bearer token}"
AUTH="Authorization: Bearer $TOKEN"
JSON="Content-Type: application/json"
ROOT="f23547f3-0f78-41f8-8f6d-df370bab7f4a"
DIR="/c/Users/garvd/Documents/DocWorkspace Test"
DB="python out/review/dbexec.py"

post() { curl -sk -X POST "$BASE/v1/ops" -H "$AUTH" -H "$JSON" -d "$1"; echo; }
query() { curl -sk -X POST "$BASE/v1/ops/query" -H "$AUTH" -H "$JSON" -d "{\"op_id\":\"$1\"}"; echo; }
field() { python -c "import sys,json;d=json.load(sys.stdin);print(d.get('$1'))"; }

echo "== A. rename crashed after the disk rename, index still on the old path"
rm -f "$DIR/crash-r1.txt" "$DIR/crash-r1-new.txt"
post "{\"op_id\":\"crash-rn-a1\",\"kind\":\"create_file\",\"root_id\":\"$ROOT\",\"dir_path\":\"\",\"name\":\"crash-r1.txt\",\"content_b64\":\"cmVjb3ZlcnkK\"}" | field status
post "{\"op_id\":\"crash-rn-a2\",\"kind\":\"rename\",\"root_id\":\"$ROOT\",\"rel_path\":\"crash-r1.txt\",\"name\":\"crash-r1-new.txt\",\"content_b64\":\"\"}" | field status
# Rewind the world to the crash window: index on the old path, disk on the old
# path, ledger in INTENT_RECEIVED.
$DB "UPDATE ops SET state='INTENT_RECEIVED', detail='' WHERE op_id='crash-rn-a2'"
$DB "UPDATE files SET rel_path='crash-r1.txt', name='crash-r1.txt' WHERE root_id='$ROOT' AND rel_path='crash-r1-new.txt'"
mv "$DIR/crash-r1-new.txt" "$DIR/crash-r1.txt"
echo "ledger before retry: $($DB "SELECT state, base_hash FROM ops WHERE op_id='crash-rn-a2'")"
# The crash point: the disk rename landed, nothing else did.
mv "$DIR/crash-r1.txt" "$DIR/crash-r1-new.txt"
echo "retry reply:"
post "{\"op_id\":\"crash-rn-a2\",\"kind\":\"rename\",\"root_id\":\"$ROOT\",\"rel_path\":\"crash-r1.txt\",\"name\":\"crash-r1-new.txt\",\"content_b64\":\"\"}"
echo "disk: $(ls "$DIR" | grep -c '^crash-r1-new.txt$') new, $(ls "$DIR" | grep -c '^crash-r1.txt$') old"
echo "index: $($DB "SELECT rel_path, name FROM files WHERE root_id='$ROOT' AND rel_path LIKE 'crash-r1%'")"
echo "ledger: $($DB "SELECT state, detail FROM ops WHERE op_id='crash-rn-a2'")"

echo "== B. move crashed after the index remap"
post "{\"op_id\":\"crash-mv-b1\",\"kind\":\"create_file\",\"root_id\":\"$ROOT\",\"dir_path\":\"\",\"name\":\"crash-m1.txt\",\"content_b64\":\"bW92ZQo=\"}" | field status
post "{\"op_id\":\"crash-mv-b2\",\"kind\":\"move\",\"root_id\":\"$ROOT\",\"rel_path\":\"crash-m1.txt\",\"dest_dir\":\"Notes\",\"content_b64\":\"\"}" | field status
$DB "UPDATE ops SET state='INTENT_RECEIVED', detail='' WHERE op_id='crash-mv-b2'"
mv "$DIR/Notes/crash-m1.txt" "$DIR/crash-m1.txt" 2>/dev/null
mv "$DIR/crash-m1.txt" "$DIR/Notes/crash-m1.txt"
echo "retry reply:"
post "{\"op_id\":\"crash-mv-b2\",\"kind\":\"move\",\"root_id\":\"$ROOT\",\"rel_path\":\"crash-m1.txt\",\"dest_dir\":\"Notes\",\"content_b64\":\"\"}"
echo "index: $($DB "SELECT rel_path FROM files WHERE root_id='$ROOT' AND rel_path LIKE '%crash-m1%'")"

echo "== C. delete crashed before the ledger write"
post "{\"op_id\":\"crash-del-c1\",\"kind\":\"create_file\",\"root_id\":\"$ROOT\",\"dir_path\":\"\",\"name\":\"crash-d1.txt\",\"content_b64\":\"ZGVsZXRlCg==\"}" | field status
post "{\"op_id\":\"crash-del-c2\",\"kind\":\"delete\",\"root_id\":\"$ROOT\",\"rel_path\":\"crash-d1.txt\",\"content_b64\":\"\"}" | field status
$DB "UPDATE ops SET state='INTENT_RECEIVED', detail='' WHERE op_id='crash-del-c2'"
echo "retry reply:"
post "{\"op_id\":\"crash-del-c2\",\"kind\":\"delete\",\"root_id\":\"$ROOT\",\"rel_path\":\"crash-d1.txt\",\"content_b64\":\"\"}"
echo "index: $($DB "SELECT rel_path, deleted FROM files WHERE root_id='$ROOT' AND rel_path='crash-d1.txt'")"

echo "== D. control: intent row pending but the item is still where it was"
post "{\"op_id\":\"crash-ctl-d1\",\"kind\":\"create_file\",\"root_id\":\"$ROOT\",\"dir_path\":\"\",\"name\":\"crash-c1.txt\",\"content_b64\":\"Y29udHJvbAo=\"}" | field status
post "{\"op_id\":\"crash-ctl-d2\",\"kind\":\"rename\",\"root_id\":\"$ROOT\",\"rel_path\":\"crash-c1.txt\",\"name\":\"crash-c1-new.txt\",\"content_b64\":\"\"}" | field status
$DB "UPDATE ops SET state='INTENT_RECEIVED', detail='' WHERE op_id='crash-ctl-d2'"
$DB "UPDATE files SET rel_path='crash-c1.txt', name='crash-c1.txt' WHERE root_id='$ROOT' AND rel_path='crash-c1-new.txt'"
mv "$DIR/crash-c1-new.txt" "$DIR/crash-c1.txt"
echo "retry reply:"
post "{\"op_id\":\"crash-ctl-d2\",\"kind\":\"rename\",\"root_id\":\"$ROOT\",\"rel_path\":\"crash-c1.txt\",\"name\":\"crash-c1-new.txt\",\"content_b64\":\"\"}"
echo "disk: $(ls "$DIR" | grep -c '^crash-c1-new.txt$') new, $(ls "$DIR" | grep -c '^crash-c1.txt$') old"

echo "== E. /v1/ops/query settles a pending entry op from the disk"
post "{\"op_id\":\"crash-q-e1\",\"kind\":\"create_file\",\"root_id\":\"$ROOT\",\"dir_path\":\"\",\"name\":\"crash-q1.txt\",\"content_b64\":\"cXVlcnkK\"}" | field status
post "{\"op_id\":\"crash-q-e2\",\"kind\":\"rename\",\"root_id\":\"$ROOT\",\"rel_path\":\"crash-q1.txt\",\"name\":\"crash-q1-new.txt\",\"content_b64\":\"\"}" | field status
$DB "UPDATE ops SET state='INTENT_RECEIVED', detail='' WHERE op_id='crash-q-e2'"
echo "query reply:"
query "crash-q-e2"

echo "== cleanup"
$DB "DELETE FROM ops WHERE op_id LIKE 'crash-%'"
rm -f "$DIR"/crash-*.txt "$DIR/Notes"/crash-*.txt
