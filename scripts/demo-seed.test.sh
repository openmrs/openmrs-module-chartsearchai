#!/bin/sh
# Drives scripts/demo-seed.sh's maybe_seed_demo_data against a REAL MariaDB server. Each case builds a
# database in the state a boot can meet, runs the seed, and reads back what it left.
#
# Needs: a running MariaDB the client reaches with DB_HOST/DB_USER/DB_PASS (a user that may create and
# drop databases), and mariadb, mariadb-dump, curl and gzip on PATH. Creates and drops databases named
# demo_seed_t_*; touches nothing else. Exits non-zero if any case fails.
set -u
HERE=$(cd "$(dirname "$0")" && pwd)
. "$HERE/demo-seed.sh"

: "${DB_HOST:?}" "${DB_USER:?}" "${DB_PASS:=}"
T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT
REAL_MARIADB=$(command -v mariadb)
REAL_DUMP=$(command -v mariadb-dump)
REAL_GUNZIP=$(command -v gunzip)
REAL_SED=$(command -v sed)
FAILED=0

check() {
  if [ "$2" = "$3" ]; then echo "ok   $1"; else echo "FAIL $1: expected [$3], got [$2]"; FAILED=1; fi
}
q() { seed_sql -N "$DB_NAME" -e "$1" 2>/dev/null; }
gp() { q "SELECT property_value FROM global_property WHERE property='$1'"; }
has_table() { q "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='$DB_NAME' AND table_name='$1'"; }

# The dataset a seed loads: three patients, and the dataset's own chartsearchai properties, which are
# NOT this server's — the values a seed must never leave in place of the operator's. It names a database
# of its own, as a dump made with --databases does; the seed must load it into DB_NAME regardless.
dump_sql() {
  cat <<SQL
CREATE DATABASE IF NOT EXISTS demo_seed_t_elsewhere;
USE demo_seed_t_elsewhere;
CREATE TABLE global_property (property VARCHAR(255) PRIMARY KEY, property_value TEXT, uuid CHAR(38));
INSERT INTO global_property VALUES ('chartsearchai.llm.engine','remote',UUID()),('chartsearchai.drugReference.enabled','false',UUID());
CREATE TABLE liquibasechangelog (id VARCHAR(255), md5sum VARCHAR(35));
$1
CREATE TABLE patient (patient_id INT PRIMARY KEY);
INSERT INTO patient VALUES (1),(2),(3);
SQL
}
dump_sql '' | gzip > "$T/dump.sql.gz"
# The same dataset, pausing mid-import once its properties are in: what a boot killed during the
# import leaves behind.
dump_sql 'SELECT SLEEP(60);' | gzip > "$T/slow-dump.sql.gz"
# The same dataset not compressed, as a file served at the dump's url by mistake would be, and one whose last
# statement the server refuses, once the patients are in.
dump_sql '' > "$T/not-gzip.sql"
{ dump_sql ''; printf '%s\n' 'THIS IS NOT SQL;'; } | gzip > "$T/bad-sql.sql.gz"
# A file that is valid gzip and holds no dataset: only the header a dump starts with.
printf '%s\n' '-- MariaDB dump' | gzip > "$T/no-data.sql.gz"
# The dataset with bytes after its gzip data, which gunzip reads whole and warns about.
{ dump_sql '' | gzip; printf '%s\n' 'bytes after the gzip data'; } > "$T/trailing.sql.gz"

# A fresh run's environment: the dataset, the tag, and a state directory of its own.
fresh_run() {
  DB_NAME=$1
  DEMO_DUMP_URL="file://$T/dump.sql.gz"
  # shellcheck disable=SC2034 # read by maybe_seed_demo_data
  DEMO_SEED_TAG=t-2026
  DEMO_SEED_STATE_DIR="$T/state-$1"
  rm -rf "$DEMO_SEED_STATE_DIR"; mkdir -p "$DEMO_SEED_STATE_DIR"
  seed_sql -e "DROP DATABASE IF EXISTS $1; CREATE DATABASE $1"
}
# A server already running: its own properties, its own data, and a table no dump carries.
operator_db() {
  fresh_run "$1"
  q "CREATE TABLE global_property (property VARCHAR(255) PRIMARY KEY, property_value TEXT, uuid CHAR(38));
     INSERT INTO global_property VALUES ('chartsearchai.llm.engine','local',UUID()),('chartsearchai.drugReference.enabled','true',UUID());
     CREATE TABLE patient (patient_id INT PRIMARY KEY); INSERT INTO patient VALUES (100);
     CREATE TABLE operator_marker (x INT);"
}
# PATH shims that fail ONE kind of call and pass every other through to the real client. A seed run
# with a shim on PATH runs in a subshell: macOS's /bin/sh (bash 3.2) keeps an assignment made before a
# function call after the call returns, which left each shim on PATH for every case after it.
shim() {
  mkdir -p "$T/shim-$1"
  printf '%s\n' "$2" > "$T/shim-$1/$3"; chmod +x "$T/shim-$1/$3"
}

echo "== an already seeded database is left alone, and the status says so"
operator_db demo_seed_t_seeded
# The status an earlier boot left: every boot wrote it before reading the tag, and a boot that found the
# dataset loaded left it standing (the demo, 2026-12-02).
q "INSERT INTO global_property VALUES ('chartsearchai.demo.seededDataset','t-2026',UUID()),('chartsearchai.demo.seedStatus','connected; starting seed of t-2026',UUID())"
# Each status write is recorded on its way to the real client, so one written and then replaced before the seed
# returns is seen too: a boot that loses the database between the two keeps the first.
shim statuses "#!/bin/sh
case \"\$*\" in *\"VALUES ('chartsearchai.demo.seedStatus'\"*) printf '%s\n' \"\$*\" >> '$T/statuses';; esac
exec '$REAL_MARIADB' \"\$@\"" mariadb
: > "$T/statuses"
( PATH="$T/shim-statuses:$PATH" maybe_seed_demo_data >/dev/null 2>&1 )
check "its data stays" "$(has_table operator_marker)" 1
check "its engine stays" "$(gp chartsearchai.llm.engine)" local
check "the status says the dataset is already loaded" "$(gp chartsearchai.demo.seedStatus)" "dataset t-2026 already loaded; seed skipped"
check "no status is written before that one" "$(grep -c . "$T/statuses")" 1

echo "== an existing database is seeded and keeps the operator's properties"
operator_db demo_seed_t_existing
maybe_seed_demo_data >/dev/null 2>&1
check "the dataset is loaded" "$(q 'SELECT COUNT(*) FROM patient')" 3
check "the tag is written" "$(gp chartsearchai.demo.seededDataset)" t-2026
check "the operator's engine is restored" "$(gp chartsearchai.llm.engine)" local
check "the operator's drug reference is restored" "$(gp chartsearchai.drugReference.enabled)" true
check "the backup holds the data replaced" "$(gunzip -c "$DEMO_SEED_STATE_DIR/pre-demo-seed-backup.sql.gz" | grep -c 'CREATE TABLE `operator_marker`')" 1

echo "== an existing database's views go with its tables"
# JobRunr keeps a view (jobrunr_jobs_stats). DROP TABLE IF EXISTS passes over a view with only a note,
# so a view outlived the clear, and JobRunr's v004 migration, which creates it, then failed on every
# boot of the 5,945-patient seed (ADR Decision 781).
operator_db demo_seed_t_view
q "CREATE TABLE jobrunr_jobs (i INT); CREATE VIEW jobrunr_jobs_stats AS SELECT i FROM jobrunr_jobs;"
maybe_seed_demo_data >/dev/null 2>&1
check "the dataset is loaded" "$(q 'SELECT COUNT(*) FROM patient')" 3
check "the view is gone" "$(has_table jobrunr_jobs_stats)" 0
check "its table is gone" "$(has_table jobrunr_jobs)" 0

echo "== an empty database is seeded"
fresh_run demo_seed_t_empty
maybe_seed_demo_data >/dev/null 2>&1
check "the dataset is loaded" "$(q 'SELECT COUNT(*) FROM patient')" 3
check "the tag is written" "$(gp chartsearchai.demo.seededDataset)" t-2026

echo "== a lookup of the tag that fails is not read as 'not seeded'"
operator_db demo_seed_t_lookup
q "INSERT INTO global_property VALUES ('chartsearchai.demo.seededDataset','t-2026',UUID())"
shim lookup "#!/bin/sh
case \"\$*\" in *seededDataset*) exit 1;; esac
exec '$REAL_MARIADB' \"\$@\"" mariadb
( PATH="$T/shim-lookup:$PATH" maybe_seed_demo_data >/dev/null 2>&1 )
check "its data stays" "$(has_table operator_marker)" 1
check "its patients stay" "$(q 'SELECT COUNT(*) FROM patient')" 1

echo "== a read of the schema that fails stops the seed, and the status says why"
operator_db demo_seed_t_schema
shim schema "#!/bin/sh
case \"\$*\" in *\"table_name='global_property'\"*) exit 1;; esac
exec '$REAL_MARIADB' \"\$@\"" mariadb
( PATH="$T/shim-schema:$PATH" maybe_seed_demo_data >/dev/null 2>&1 )
check "its data stays" "$(has_table operator_marker)" 1
check "its patients stay" "$(q 'SELECT COUNT(*) FROM patient')" 1
check "the status says why" "$(gp chartsearchai.demo.seedStatus)" "SKIPPED: could not read the schema"

echo "== a snapshot of the operator's properties that fails stops the seed"
operator_db demo_seed_t_snapshot
shim snapshot "#!/bin/sh
case \"\$*\" in *--where*) exit 1;; esac
exec '$REAL_DUMP' \"\$@\"" mariadb-dump
( PATH="$T/shim-snapshot:$PATH" maybe_seed_demo_data >/dev/null 2>&1 )
check "its data stays" "$(has_table operator_marker)" 1
check "its engine stays" "$(gp chartsearchai.llm.engine)" local

echo "== a backup that fails stops the seed"
operator_db demo_seed_t_backup
shim backup "#!/bin/sh
case \"\$*\" in *--routines*) exit 1;; esac
exec '$REAL_DUMP' \"\$@\"" mariadb-dump
( PATH="$T/shim-backup:$PATH" maybe_seed_demo_data >/dev/null 2>&1 )
check "its data stays" "$(has_table operator_marker)" 1
check "its patients stay" "$(q 'SELECT COUNT(*) FROM patient')" 1

echo "== a seed killed during its import is finished by the next boot with the FIRST boot's snapshot and backup"
operator_db demo_seed_t_killed
DEMO_DUMP_URL="file://$T/slow-dump.sql.gz"
( maybe_seed_demo_data >/dev/null 2>&1 ) &
seeding=$!
i=0
while [ "$i" -lt 120 ] && [ "$(q "SELECT COUNT(*) FROM information_schema.processlist WHERE info LIKE 'SELECT SLEEP(60)%'")" != 1 ]; do
  sleep 0.5; i=$((i + 1))
done
check "precondition: the import is paused with the dataset's properties in" "$(gp chartsearchai.llm.engine)" remote
kill -9 "$seeding" 2>/dev/null
for id in $(q "SELECT id FROM information_schema.processlist WHERE info LIKE 'SELECT SLEEP(60)%'"); do q "KILL $id"; done
wait "$seeding" 2>/dev/null
# shellcheck disable=SC2034 # read by maybe_seed_demo_data
DEMO_DUMP_URL="file://$T/dump.sql.gz"
maybe_seed_demo_data >/dev/null 2>&1
check "the dataset is loaded" "$(q 'SELECT COUNT(*) FROM patient')" 3
check "the tag is written" "$(gp chartsearchai.demo.seededDataset)" t-2026
check "the operator's engine is restored, not the half-loaded dataset's" "$(gp chartsearchai.llm.engine)" local
check "the backup is still the operator's data" "$(gunzip -c "$DEMO_SEED_STATE_DIR/pre-demo-seed-backup.sql.gz" | grep -c 'CREATE TABLE `operator_marker`')" 1

echo "== a seed killed as it writes its last settings is finished by the next boot, not taken for loaded"
operator_db demo_seed_t_lastset
# Killed as it writes the bootstrap's autostart, one of the settings the seed asserts once the dataset is in.
shim lastset "#!/bin/sh
case \"\$*\" in *\"'querystore.bootstrap.autostart'\"*) kill -9 \$PPID; exit 1;; esac
exec '$REAL_MARIADB' \"\$@\"" mariadb
( PATH="$T/shim-lastset:$PATH" maybe_seed_demo_data >/dev/null 2>&1 ) &
wait "$!" 2>/dev/null
check "precondition: the seed stopped before retrieval was switched on" "$(gp chartsearchai.querystore.enabled)" ""
check "the status says where it stopped" "$(gp chartsearchai.demo.seedStatus)" "repairing + restoring config"
maybe_seed_demo_data >/dev/null 2>&1
check "retrieval is switched on" "$(gp chartsearchai.querystore.enabled)" true
check "the bootstrap autostarts" "$(gp querystore.bootstrap.autostart)" true
check "the tag is written" "$(gp chartsearchai.demo.seededDataset)" t-2026
check "the status says the seed finished" "$(gp chartsearchai.demo.seedStatus)" "done: 3 patients"

echo "== a dump that is not gzip stops the seed before anything is backed up or dropped"
operator_db demo_seed_t_notgzip
# shellcheck disable=SC2034 # read by maybe_seed_demo_data
DEMO_DUMP_URL="file://$T/not-gzip.sql"
maybe_seed_demo_data >/dev/null 2>&1
check "its data stays" "$(has_table operator_marker)" 1
check "its patients stay" "$(q 'SELECT COUNT(*) FROM patient')" 1
check "no backup is taken" "$([ -e "$DEMO_SEED_STATE_DIR/pre-demo-seed-backup.sql.gz" ] && echo taken || echo none)" none
check "the status says why" "$(gp chartsearchai.demo.seedStatus)" "FAILED: dump is not a readable gzip file"

# A gunzip or filter that reports a failure only after writing its output (gunzip finds a CRC error at the
# end of a file, for one) leaves the client a load it finishes without an error, so only their own
# statuses can fail the import. The gunzip shim fails the IMPORT's read and leaves the backup's alone.
echo "== a dump gunzip reports corrupt at the import is a failed import, even with its data in, and the backup is loaded back"
operator_db demo_seed_t_gunzip
shim gunzip "#!/bin/sh
case \"\$*\" in *-c*/demo-seed.sql.gz*) '$REAL_GUNZIP' \"\$@\"; exit 1;; esac
exec '$REAL_GUNZIP' \"\$@\"" gunzip
( PATH="$T/shim-gunzip:$PATH" maybe_seed_demo_data >/dev/null 2>&1 )
check "its data is back" "$(has_table operator_marker)" 1
check "its patients are back" "$(q 'SELECT COUNT(*) FROM patient')" 1
check "the operator's engine is back" "$(gp chartsearchai.llm.engine)" local
check "the status says the import failed" "$(gp chartsearchai.demo.seedStatus)" "FAILED: import (backup restored)"

echo "== a dump with bytes after its gzip data is seeded, since gunzip reads it whole"
operator_db demo_seed_t_trailing
# shellcheck disable=SC2034 # read by maybe_seed_demo_data
DEMO_DUMP_URL="file://$T/trailing.sql.gz"
maybe_seed_demo_data >/dev/null 2>&1
check "the dataset is loaded" "$(q 'SELECT COUNT(*) FROM patient')" 3
check "the tag is written" "$(gp chartsearchai.demo.seededDataset)" t-2026

echo "== a dump that is valid gzip but holds no dataset is a failed import, and the backup is loaded back"
operator_db demo_seed_t_nodata
# shellcheck disable=SC2034 # read by maybe_seed_demo_data
DEMO_DUMP_URL="file://$T/no-data.sql.gz"
maybe_seed_demo_data >/dev/null 2>&1
check "its data is back" "$(has_table operator_marker)" 1
check "its patients are back" "$(q 'SELECT COUNT(*) FROM patient')" 1
check "the status says the import failed" "$(gp chartsearchai.demo.seedStatus)" "FAILED: import (backup restored)"

# The filter reports a failure on every call here, as BSD sed under a UTF-8 locale does on bytes that locale
# cannot decode. The backup must not go through the filter, or its load fails with it.
echo "== a filter that fails at the import is a failed import too, and the backup still loads back"
operator_db demo_seed_t_sed
shim sed "#!/bin/sh
case \"\$*\" in *'CREATE DATABASE'*) '$REAL_SED' \"\$@\"; exit 1;; esac
exec '$REAL_SED' \"\$@\"" sed
( PATH="$T/shim-sed:$PATH" maybe_seed_demo_data >/dev/null 2>&1 )
check "its data is back" "$(has_table operator_marker)" 1
check "the status says the import failed" "$(gp chartsearchai.demo.seedStatus)" "FAILED: import (backup restored)"

# The backup is taken while the status reads "backing up current DB", so loading it back brings that
# status back with it: the failure must be recorded after the load, not before.
echo "== an import that fails loads the backup back, and the status still says the import failed"
operator_db demo_seed_t_import
# shellcheck disable=SC2034 # read by maybe_seed_demo_data
DEMO_DUMP_URL="file://$T/bad-sql.sql.gz"
maybe_seed_demo_data >/dev/null 2>&1
check "its data is back" "$(has_table operator_marker)" 1
check "the operator's engine is back" "$(gp chartsearchai.llm.engine)" local
check "the status says the import failed" "$(gp chartsearchai.demo.seedStatus)" "FAILED: import (backup restored)"

echo "== a clear that fails loads the backup back, and the status still says the clear failed"
operator_db demo_seed_t_clear
# The drop goes through and the client then reports an error, as a clear that stops part-way leaves it.
shim clear "#!/bin/sh
for a in \"\$@\"; do [ \"\$a\" = -e ] && exec '$REAL_MARIADB' \"\$@\"; done
sql=\$(cat)
printf '%s\n' \"\$sql\" | '$REAL_MARIADB' \"\$@\" || exit
case \"\$sql\" in *'DROP TABLE'*) case \"\$sql\" in *'CREATE TABLE'*) ;; *) exit 1;; esac;; esac" mariadb
( PATH="$T/shim-clear:$PATH" maybe_seed_demo_data >/dev/null 2>&1 )
check "its data is back" "$(has_table operator_marker)" 1
check "the status says the clear failed" "$(gp chartsearchai.demo.seedStatus)" "FAILED: clear tables (backup restored)"

echo "== a seed resumed with its state directory read-only still loads"
operator_db demo_seed_t_rostate
# shellcheck disable=SC2034 # read by maybe_seed_demo_data
DEMO_DUMP_URL="file://$T/bad-sql.sql.gz"
maybe_seed_demo_data >/dev/null 2>&1
check "precondition: the failed import left its backup and snapshot to resume with" "$([ -e "$DEMO_SEED_STATE_DIR/pre-demo-seed-backup.sql.gz" ] && [ -e "$DEMO_SEED_STATE_DIR/demo-seed-gp-snapshot.sql" ] && echo both || echo missing)" both
chmod a-w "$DEMO_SEED_STATE_DIR"
check "precondition: the state directory is read-only" "$(touch "$DEMO_SEED_STATE_DIR/probe" 2>/dev/null && echo writable || echo read-only)" read-only
# shellcheck disable=SC2034 # read by maybe_seed_demo_data
DEMO_DUMP_URL="file://$T/dump.sql.gz"
maybe_seed_demo_data >/dev/null 2>&1
chmod u+w "$DEMO_SEED_STATE_DIR"
check "the dataset is loaded" "$(q 'SELECT COUNT(*) FROM patient')" 3
check "the tag is written" "$(gp chartsearchai.demo.seededDataset)" t-2026

echo "== a backup that does not load back is not reported as restored"
operator_db demo_seed_t_restore
# The client loads the backup and then reports an error, as a load that stops part-way leaves it: the
# properties table is back, so the status written after it lands.
shim restore "#!/bin/sh
for a in \"\$@\"; do [ \"\$a\" = -e ] && exec '$REAL_MARIADB' \"\$@\"; done
sql=\$(cat)
printf '%s\n' \"\$sql\" | '$REAL_MARIADB' \"\$@\" || exit
case \"\$sql\" in *'CREATE TABLE'*operator_marker*) exit 1;; esac" mariadb
# shellcheck disable=SC2034 # read by maybe_seed_demo_data
DEMO_DUMP_URL="file://$T/bad-sql.sql.gz"
( PATH="$T/shim-restore:$PATH" maybe_seed_demo_data >/dev/null 2>&1 )
check "the status says the backup did not load" "$(gp chartsearchai.demo.seedStatus)" "FAILED: import (backup restore failed)"

# The demo dataset's program tables: a valid program, workflow and state, and the shapes the dump
# carries from its legacy data, whose concepts it never exported (concepts 99xxxx, 2026-11-05): a
# program, workflows and states naming a concept that does not exist. One broken state is someone's
# CURRENT state and one broken program has an enrollment, so the repair must leave those two alone.
programs_db() {
  fresh_run "$1"
  q "CREATE TABLE global_property (property VARCHAR(255) PRIMARY KEY, property_value TEXT, uuid CHAR(38));
     CREATE TABLE concept (concept_id INT PRIMARY KEY);
     INSERT INTO concept VALUES (10),(11),(12);
     CREATE TABLE program (program_id INT PRIMARY KEY, concept_id INT);
     INSERT INTO program VALUES (1,10),(5,99005),(6,99006);
     CREATE TABLE program_workflow (program_workflow_id INT PRIMARY KEY, program_id INT, concept_id INT);
     INSERT INTO program_workflow VALUES (1,1,11),(9,1,99009),(10,5,99010);
     CREATE TABLE program_workflow_state (program_workflow_state_id INT PRIMARY KEY, program_workflow_id INT, concept_id INT);
     INSERT INTO program_workflow_state VALUES (1,1,12),(2,1,99002),(3,9,99003),(4,10,99004),(7,1,99007);
     CREATE TABLE concept_state_conversion (concept_state_conversion_id INT PRIMARY KEY, program_workflow_id INT, program_workflow_state_id INT);
     CREATE TABLE patient_program (patient_program_id INT PRIMARY KEY, program_id INT, date_enrolled DATETIME, date_completed DATETIME, date_created DATETIME);
     INSERT INTO patient_program VALUES (1,1,'2006-01-01',NULL,'2006-09-28'),(2,6,NULL,NULL,'2006-09-28'),(3,1,NULL,'2006-05-01','2006-09-28');
     CREATE TABLE patient_state (patient_state_id INT PRIMARY KEY, state INT);
     INSERT INTO patient_state VALUES (1,1),(2,7);"
}

echo "== programs naming a missing concept are removed from the demo dataset, unless a patient's data uses them, and enrollments get a date"
programs_db demo_seed_t_programs
q "INSERT INTO global_property VALUES ('chartsearchai.demo.seededDataset','t-2026',UUID())"
repair_demo_programs >/dev/null 2>&1
check "the valid program, workflow and state stay" "$(q 'SELECT COUNT(*) FROM program WHERE program_id=1')$(q 'SELECT COUNT(*) FROM program_workflow WHERE program_workflow_id=1')$(q 'SELECT COUNT(*) FROM program_workflow_state WHERE program_workflow_state_id=1')" 111
check "broken states no patient is in are removed" "$(q 'SELECT GROUP_CONCAT(program_workflow_state_id ORDER BY 1) FROM program_workflow_state')" 1,7
check "broken workflows left without states are removed" "$(q 'SELECT GROUP_CONCAT(program_workflow_id ORDER BY 1) FROM program_workflow')" 1
check "a broken program with no enrollment and no workflow is removed; an enrolled one stays" "$(q 'SELECT GROUP_CONCAT(program_id ORDER BY 1) FROM program')" 1,6
check "every patient enrollment and state stays" "$(q 'SELECT COUNT(*) FROM patient_program')$(q 'SELECT COUNT(*) FROM patient_state')" 32
check "a recorded enrollment date stays" "$(q 'SELECT DATE(date_enrolled) FROM patient_program WHERE patient_program_id=1')" 2006-01-01
check "an enrollment with no date takes the date it was recorded" "$(q 'SELECT DATE(date_enrolled) FROM patient_program WHERE patient_program_id=2')" 2006-09-28
check "or its completion date, when that is earlier" "$(q 'SELECT DATE(date_enrolled) FROM patient_program WHERE patient_program_id=3')" 2006-05-01
repair_demo_programs >/dev/null 2>&1
check "a second run changes nothing" "$(q 'SELECT COUNT(*) FROM program')$(q 'SELECT COUNT(*) FROM program_workflow')$(q 'SELECT COUNT(*) FROM program_workflow_state')" 212

echo "== a database not seeded with the demo dataset keeps its programs"
programs_db demo_seed_t_programs_other
q "INSERT INTO global_property VALUES ('chartsearchai.demo.seededDataset','some-other-tag',UUID())"
repair_demo_programs >/dev/null 2>&1
check "its programs, workflows and states all stay" "$(q 'SELECT COUNT(*) FROM program')$(q 'SELECT COUNT(*) FROM program_workflow')$(q 'SELECT COUNT(*) FROM program_workflow_state')" 335
check "its enrollments with no date keep none" "$(q 'SELECT COUNT(*) FROM patient_program WHERE date_enrolled IS NULL')" 2

for db in seeded existing empty lookup schema snapshot backup killed lastset notgzip gunzip trailing nodata sed import clear rostate restore elsewhere programs programs_other; do seed_sql -e "DROP DATABASE IF EXISTS demo_seed_t_$db"; done
echo "== a JobRunr schema whose v004 migration half ran is cleared for JobRunr to rebuild"
# The demo's state after the 5,945-patient seed (ADR Decision 781): v000-v003 recorded, v004's table
# created, and the old server's view, now pointing at a table that is gone, in v004's way.
fresh_run demo_seed_t_jobrunr
q "CREATE TABLE patient (patient_id INT PRIMARY KEY); INSERT INTO patient VALUES (1);
   CREATE TABLE jobrunr_migrations (id CHAR(36), script VARCHAR(64), installedOn VARCHAR(29));
   INSERT INTO jobrunr_migrations VALUES (UUID(),'v000__create_migrations_table.sql','x'),(UUID(),'v001__create_job_table.sql','x'),
     (UUID(),'v002__create_recurring_job_table.sql','x'),(UUID(),'v003__create_background_job_server_table.sql','x');
   CREATE TABLE jobrunr_jobs (id CHAR(36)); CREATE TABLE jobrunr_job_counters (name VARCHAR(64), amount INT);
   CREATE TABLE jobrunr_metadata (id INT); CREATE VIEW jobrunr_jobs_stats AS SELECT id FROM jobrunr_metadata; DROP TABLE jobrunr_metadata;"
repair_jobrunr_schema >/dev/null 2>&1
check "every JobRunr table and view is gone" "$(q "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='$DB_NAME' AND table_name LIKE 'jobrunr%'")" 0
check "the rest of the data stays" "$(q 'SELECT COUNT(*) FROM patient')" 1

echo "== a JobRunr schema whose migrations all ran is left alone"
fresh_run demo_seed_t_jobrunr_ok
q "CREATE TABLE jobrunr_migrations (id CHAR(36), script VARCHAR(64), installedOn VARCHAR(29));
   INSERT INTO jobrunr_migrations VALUES (UUID(),'v004__create_job_stats_view.sql','x');
   CREATE TABLE jobrunr_jobs (id CHAR(36)); CREATE VIEW jobrunr_jobs_stats AS SELECT id FROM jobrunr_jobs;"
repair_jobrunr_schema >/dev/null 2>&1
check "its tables and view stay" "$(q "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='$DB_NAME' AND table_name LIKE 'jobrunr%'")" 3

[ "$FAILED" = 0 ] && echo "all cases pass" || echo "SOME CASES FAILED"
exit "$FAILED"
