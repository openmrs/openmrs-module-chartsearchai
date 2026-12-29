#!/bin/sh
# The demo seed: the functions backend-init.sh sources to load the demo dataset into an EMPTY or
# existing OpenMRS database once, and the database helpers the rest of that entrypoint shares
# (seed_sql, seed_dump). Kept in its own file so scripts/demo-seed.test.sh can drive them against a
# real MariaDB. The caller sets DB_HOST, DB_USER, DB_PASS, DB_NAME, DEMO_DUMP_URL and DEMO_SEED_TAG
# before calling maybe_seed_demo_data; why the seed exists and what it repairs is the comment above
# its call in backend-init.sh.

# --skip-ssl: the bundled MariaDB 11.x client requires TLS by default, but the
# db container doesn't serve it (OpenMRS's own JDBC driver connects without TLS).
seed_sql()  { MYSQL_PWD="$DB_PASS" mariadb      --skip-ssl -h "$DB_HOST" -u "$DB_USER" "$@"; }
seed_dump() { MYSQL_PWD="$DB_PASS" mariadb-dump --skip-ssl -h "$DB_HOST" -u "$DB_USER" "$@"; }
# Records a one-line progress/diagnostic breadcrumb readable over REST at
# GET /ws/rest/v1/systemsetting?q=chartsearchai.demo.seedStatus
seed_status() {
  seed_sql "$DB_NAME" -e "INSERT INTO global_property (property,property_value,uuid) VALUES ('chartsearchai.demo.seedStatus','$1',UUID()) ON DUPLICATE KEY UPDATE property_value='$1';" >/dev/null 2>&1 || true
}

# Views as well as tables: DROP TABLE IF EXISTS passes over a view with only a note, and JobRunr's
# jobrunr_jobs_stats view then outlived the clear and failed its v004 migration on every boot (ADR
# Decision 781).
drop_all_tables() {
  _drops=$(seed_sql -N "$DB_NAME" -e \
    "SELECT CONCAT(IF(table_type='VIEW','DROP VIEW','DROP TABLE'), ' IF EXISTS \`', table_name, '\`;') FROM information_schema.tables WHERE table_schema='$DB_NAME'" 2>/dev/null)
  printf 'SET FOREIGN_KEY_CHECKS=0;\n%s\nSET FOREIGN_KEY_CHECKS=1;\n' "$_drops" | seed_sql "$DB_NAME"
}

# Whether gunzip's exit status $1 means the data came out whole: 0, or 2 for a warning about bytes after
# the gzip data, which gunzip reads past (GNU gzip warns about bytes that are not zeros, Apple's about any).
gunzip_read_whole() { [ "$1" = 0 ] || [ "$1" = 2 ]; }

# The dump's CREATE DATABASE and USE lines, dropped so the import needs no CREATE-database privilege and
# lands in $DB_NAME whatever the dump names.
strip_db_lines() { sed -E '/^CREATE DATABASE/d; /^USE /d'; }

# Loads the gzipped SQL file $1 into $DB_NAME, through the filter function $2 if one is named. A pipeline
# answers with its last command's status, and a client handed nothing loads it without an error, so
# gunzip's and the filter's own statuses fail the load too: a file that is missing or not gzip would
# otherwise load nothing and pass. The backup is loaded with no filter, as it always was: BSD sed under a
# UTF-8 locale stops at bytes that locale cannot decode, and the demo dataset's tables carry them.
# For maybe_seed_demo_data only: the statuses go beside the dump, where its download has just written. A
# resumed seed writes nothing to its state directory before the import, so that directory may refuse them.
seed_load() {
  { gunzip -c "$1"; echo $? > "$_dump.gunzip-status"; } \
    | { "${2:-cat}"; echo $? > "$_dump.filter-status"; } \
    | seed_sql "$DB_NAME"
  _load_sql=$?
  _load_gunzip=$(cat "$_dump.gunzip-status" 2>/dev/null)
  _load_filter=$(cat "$_dump.filter-status" 2>/dev/null)
  rm -f "$_dump.gunzip-status" "$_dump.filter-status"
  [ "$_load_sql" = 0 ] && gunzip_read_whole "$_load_gunzip" && [ "$_load_filter" = 0 ]
}

# Whether $DB_NAME holds the table $1.
seed_has_table() {
  [ "$(seed_sql -N -e "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='$DB_NAME' AND table_name='$1'" 2>/dev/null)" = 1 ]
}

# Loads the backup back after the seed's $1 step failed, and only then records that failure: the backup
# was taken while the status read "backing up current DB", so a failure recorded before the load is
# replaced by that.
restore_backup() {
  if seed_load "$_bk"; then
    seed_status "FAILED: $1 (backup restored)"
  else
    seed_status "FAILED: $1 (backup restore failed)"
    echo "[demo-seed] WARNING: restore failed; DB may be inconsistent."
  fi
}

maybe_seed_demo_data() {
  command -v mariadb >/dev/null 2>&1 || { echo "[demo-seed] mariadb client absent; skipping."; return 0; }
  echo "[demo-seed] db host=$DB_HOST name=$DB_NAME user=$DB_USER (creds from ${RTP:-env/defaults})"

  _i=0
  while [ "$_i" -lt 30 ]; do
    seed_sql -N -e "SELECT 1" >/dev/null 2>&1 && break
    _i=$((_i + 1)); sleep 2
  done
  if ! seed_sql -N -e "SELECT 1" >/dev/null 2>&1; then
    echo "[demo-seed] DB $DB_HOST unreachable / auth failed; starting normally without seeding."; return 0
  fi
  # No status is written until this boot knows whether it seeds; each way out below writes its own. One written
  # here stood on every boot that found the dataset loaded, telling a REST reader a seed was starting.

  # What a seed keeps until it finishes, on the data volume so a boot killed part-way leaves them to the
  # next: the backup of the data it replaces and the snapshot of this server's own properties.
  _state="${DEMO_SEED_STATE_DIR:-/openmrs/data}"
  _bk="$_state/pre-demo-seed-backup.sql.gz"
  _gp="$_state/demo-seed-gp-snapshot.sql"

  # The tag is read only where global_property exists, and a lookup that FAILS stops the seed: an unreadable
  # tag is not an absent one, and a seed replaces every table.
  if ! _has_gp=$(seed_sql -N -e "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='$DB_NAME' AND table_name='global_property'" 2>/dev/null); then
    seed_status "SKIPPED: could not read the schema"
    echo "[demo-seed] could not read the schema; starting without seeding."; return 0
  fi
  if [ "$_has_gp" != 0 ]; then
    if ! _seeded=$(seed_sql -N "$DB_NAME" -e \
        "SELECT property_value FROM global_property WHERE property='chartsearchai.demo.seededDataset'" 2>/dev/null); then
      seed_status "SKIPPED: could not read seededDataset"
      echo "[demo-seed] could not read chartsearchai.demo.seededDataset; starting without seeding."; return 0
    fi
    if [ "$_seeded" = "$DEMO_SEED_TAG" ]; then
      # A snapshot left by a seed killed after writing the tag would otherwise be taken for an unfinished one's.
      rm -f "$_gp"
      seed_status "dataset $DEMO_SEED_TAG already loaded; seed skipped"
      echo "[demo-seed] dataset $DEMO_SEED_TAG already loaded; skipping."; return 0
    fi
  fi

  echo "[demo-seed] seeding demo dataset $DEMO_SEED_TAG ..."
  _dump=/tmp/demo-seed.sql.gz
  seed_status "downloading dump"
  if ! curl -fsSL --retry 3 -o "$_dump" "$DEMO_DUMP_URL"; then
    seed_status "FAILED: dump download"; echo "[demo-seed] dump download failed; starting with existing data."; return 0
  fi
  # A dump gunzip cannot read would load nothing, so it stops the seed here, before the backup and the drop,
  # as a failed download does. seed_load is what catches a dump that goes bad after this check.
  gunzip -t "$_dump"
  if ! gunzip_read_whole $?; then
    seed_status "FAILED: dump is not a readable gzip file"; echo "[demo-seed] dump is not a readable gzip file; starting with existing data."; return 0
  fi

  if [ -f "$_gp" ]; then
    # A previous boot started this seed and did not finish it, so the database now holds part of the dump: its
    # backup and its snapshot are of the server as it was, and taking them again would replace both with the
    # dump's (2026-10-07: the demo came back with the dump's remote engine and the backup of a half import).
    echo "[demo-seed] resuming an unfinished seed with its own backup and snapshot."
  else
    echo "[demo-seed] backing up current '$DB_NAME' to $_bk ..."
    seed_status "backing up current DB"
    # The dump's own status, not gzip's: a pipeline answers with its last command's.
    if ! { seed_dump --single-transaction --routines --triggers "$DB_NAME" 2>/dev/null; echo $? > "$_state/.backup-status"; } \
        | gzip > "$_bk" || [ "$(cat "$_state/.backup-status" 2>/dev/null)" != 0 ]; then
      seed_status "FAILED: backup"; echo "[demo-seed] backup failed; aborting seed, starting with existing data."
      rm -f "$_bk" "$_state/.backup-status"; return 0
    fi
    rm -f "$_state/.backup-status"

    # This server's own properties, put back over the dump's below. A snapshot that fails stops the seed, since
    # going on would leave the dump's in their place. Written aside and moved, so only a whole one is resumed. The seed's
    # own status stays out: taken while it read "backing up current DB", it put that back over the seed's last steps.
    if [ "$_has_gp" = 0 ]; then
      : > "$_gp.tmp"
    elif ! seed_dump --replace --no-create-info --skip-extended-insert "$DB_NAME" global_property \
        --where="(property LIKE 'chartsearchai%' OR property LIKE 'querystore%' OR property LIKE 'drugsafety%') AND property <> 'chartsearchai.demo.seedStatus'" \
        > "$_gp.tmp" 2>/dev/null; then
      seed_status "FAILED: property snapshot"
      echo "[demo-seed] could not snapshot this server's properties; aborting seed, starting with existing data."
      rm -f "$_gp.tmp"; return 0
    fi
    mv "$_gp.tmp" "$_gp"
  fi

  echo "[demo-seed] clearing existing tables ..."
  seed_status "clearing tables"
  if ! drop_all_tables; then
    echo "[demo-seed] failed to clear tables; restoring backup."; restore_backup "clear tables"; return 0
  fi

  echo "[demo-seed] importing dump ..."
  seed_status "importing dump"
  # A dump can be valid gzip and still hold no dataset, and then its load succeeds. A database the import
  # left without a patient table is the one the next boot would back up over the only backup.
  if ! seed_load "$_dump" strip_db_lines || ! seed_has_table patient; then
    echo "[demo-seed] import failed; restoring backup."
    drop_all_tables || true
    restore_backup import
    return 0
  fi

  echo "[demo-seed] repairing orphans + liquibase, restoring config ..."
  seed_status "repairing + restoring config"
  seed_sql -f "$DB_NAME" <<SQL
SET FOREIGN_KEY_CHECKS=0;
DELETE pa FROM person_attribute    pa LEFT JOIN person  p  ON p.person_id  = pa.person_id  WHERE p.person_id   IS NULL;
DELETE v  FROM visit               v  LEFT JOIN patient pt ON pt.patient_id = v.patient_id  WHERE pt.patient_id IS NULL;
DELETE d  FROM encounter_diagnosis d  LEFT JOIN patient pt ON pt.patient_id = d.patient_id  WHERE pt.patient_id IS NULL;
DELETE c  FROM conditions          c  LEFT JOIN patient pt ON pt.patient_id = c.patient_id  WHERE pt.patient_id IS NULL;
DELETE o  FROM orders              o  LEFT JOIN patient pt ON pt.patient_id = o.patient_id  WHERE pt.patient_id IS NULL;
DELETE e  FROM encounter           e  LEFT JOIN patient pt ON pt.patient_id = e.patient_id  WHERE pt.patient_id IS NULL;
DELETE ob FROM obs                 ob LEFT JOIN person  p  ON p.person_id  = ob.person_id   WHERE p.person_id   IS NULL;
DELETE a  FROM allergy             a  LEFT JOIN patient pt ON pt.patient_id = a.patient_id  WHERE pt.patient_id IS NULL;
DELETE FROM liquibasechangelog WHERE id LIKE 'chartsearchai%' OR id LIKE 'querystore%';
UPDATE liquibasechangelog SET md5sum = NULL;
SET FOREIGN_KEY_CHECKS=1;
SQL

  { echo 'SET FOREIGN_KEY_CHECKS=0;'; cat "$_gp"; } | seed_sql -f "$DB_NAME" || true

  # A fresh dump bypasses querystore's write-path sync, so its read index starts empty and the FIRST
  # chart query on each patient would pay a ~40s lazy projection (getPatientChart -> ensureIndexedSafely
  # embeds all of that patient's records on the request thread). querystore already has the cure: a
  # progressive, checkpoint-resumable bootstrap (BootstrapProgress cursor, persisted per page) that runs
  # on module startup when querystore.bootstrap.autostart=true. Enable it so the next startup pre-indexes
  # every patient in the background (resuming if interrupted) instead of paying the cost lazily per first
  # query. No app/auth/post-start hook needed — the module's own autostart does it.
  seed_sql "$DB_NAME" -e \
    "INSERT INTO global_property (property, property_value, uuid) VALUES ('querystore.bootstrap.autostart','true', UUID()) ON DUPLICATE KEY UPDATE property_value='true';" || true

  # The dump carries chartsearchai.querystore.enabled=false baked in, so the
  # blank-only wiring below cannot reach it and a re-seeded demo would come back
  # with retrieval switched off. Asserted here rather than there because this is
  # where the demo's intended configuration is being established from scratch —
  # it runs after the operator-GP snapshot is restored, alongside the autostart
  # line above, and only on the seed path, so an ordinary boot never overrides a
  # deliberate false.
  seed_sql "$DB_NAME" -e \
    "INSERT INTO global_property (property, property_value, uuid) VALUES ('chartsearchai.querystore.enabled','true', UUID()) ON DUPLICATE KEY UPDATE property_value='true';" || true

  # The tag last, so a seed killed before it is finished by the next boot rather than taken for loaded. Written before
  # the two settings, it let a seed killed between them pass for loaded on every later boot.
  seed_sql "$DB_NAME" -e \
    "INSERT INTO global_property (property, property_value, uuid) VALUES ('chartsearchai.demo.seededDataset','$DEMO_SEED_TAG', UUID()) ON DUPLICATE KEY UPDATE property_value='$DEMO_SEED_TAG';" || true

  rm -f "$_dump" "$_gp"
  _count=$(seed_sql -N "$DB_NAME" -e 'SELECT COUNT(*) FROM patient' 2>/dev/null)
  seed_status "done: $_count patients"
  echo "[demo-seed] done. patients now: $_count"
}

# The demo dataset's program tables name concepts the dump never carried: they came with its legacy
# patient data (MDR-TB, the 2010-era ...-11df-a781-001e378eb67e and ...-15f5-102d-96e4-000c29c2a5d7
# uuids), and its concept table stops at 59270 while they name 991377-992842. Measured on the dump
# 2026-11-05: program 5, workflows 4, 9 and 10, and 82 of the 85 states. Hibernate cannot load such a
# row, so every REST read of a program answers 400 ("No row with the given identifier exists:
# [org.openmrs.Concept#...]") — the Programs widget and the omnibar's /enroll among them.
#
# Removes each such row that nothing a patient owns refers to: states no patient_state is in, then
# workflows with no state left, then programs with no enrollment and no workflow left. The predicate is
# "its concept does not exist", never an id. It runs on every boot because a re-seed brings the rows
# back, finds nothing the second time, and only on the demo dataset (the seed tag), so a database this
# image meets that is not the demo's is left alone. A row a patient's data does refer to stays, and the
# count of them is logged.
#
# It also dates the 763 enrollments (702 of the 827 in the diabetes program) the dump carries with no
# date_enrolled. Core allows that, but the omnibar's /enroll formats the date and fails on the whole
# list for such a patient (Mogan Zavai Kamwara, 2026-11-05). The date given is the one the enrollment
# was recorded on, or its completion date when that is earlier, so no enrollment starts after it ended.
repair_demo_programs() {
  command -v mariadb >/dev/null 2>&1 || return 0
  [ "$(seed_sql -N "$DB_NAME" -e "SELECT property_value FROM global_property WHERE property='chartsearchai.demo.seededDataset'" 2>/dev/null)" = "$DEMO_SEED_TAG" ] || return 0
  _s='NOT EXISTS (SELECT 1 FROM concept c WHERE c.concept_id = s.concept_id)'
  _w='NOT EXISTS (SELECT 1 FROM concept c WHERE c.concept_id = w.concept_id)'
  _p='NOT EXISTS (SELECT 1 FROM concept c WHERE c.concept_id = p.concept_id)'
  if ! seed_sql "$DB_NAME" <<SQL
DELETE s FROM program_workflow_state s
 WHERE $_s
   AND NOT EXISTS (SELECT 1 FROM patient_state ps WHERE ps.state = s.program_workflow_state_id)
   AND NOT EXISTS (SELECT 1 FROM concept_state_conversion x WHERE x.program_workflow_state_id = s.program_workflow_state_id);
DELETE w FROM program_workflow w
 WHERE $_w
   AND NOT EXISTS (SELECT 1 FROM program_workflow_state s WHERE s.program_workflow_id = w.program_workflow_id)
   AND NOT EXISTS (SELECT 1 FROM concept_state_conversion x WHERE x.program_workflow_id = w.program_workflow_id);
DELETE p FROM program p
 WHERE $_p
   AND NOT EXISTS (SELECT 1 FROM patient_program pp WHERE pp.program_id = p.program_id)
   AND NOT EXISTS (SELECT 1 FROM program_workflow w WHERE w.program_id = p.program_id);
UPDATE patient_program
   SET date_enrolled = CASE WHEN date_completed < date_created THEN date_completed ELSE date_created END
 WHERE date_enrolled IS NULL;
SQL
  then
    echo "[demo-seed] program repair failed; programs may still name missing concepts."; return 0
  fi
  _left=$(seed_sql -N "$DB_NAME" -e "SELECT (SELECT COUNT(*) FROM program_workflow_state s WHERE $_s) + (SELECT COUNT(*) FROM program_workflow w WHERE $_w) + (SELECT COUNT(*) FROM program p WHERE $_p)" 2>/dev/null)
  echo "[demo-seed] program repair done; rows still naming a missing concept (kept, a patient's data uses them): ${_left:-unknown}"
}

# Every boot, before OpenMRS starts: a JobRunr schema whose v004 migration cannot run is cleared for JobRunr
# to rebuild. v004 creates jobrunr_job_counters and the jobrunr_jobs_stats view; where either is present
# with no v004 row in jobrunr_migrations, v004 fails on it at every start, and core's scheduler with it
# ("Table 'jobrunr_job_counters' already exists": the demo after its 5,945-patient seed, whose clear had
# left the old server's view standing; ADR Decision 781). The tables hold the scheduler's own state, which
# core registers again at startup. A schema with its v004 row, or with no JobRunr at all, is left alone.
repair_jobrunr_schema() {
  command -v mariadb >/dev/null 2>&1 || return 0
  _objects=$(seed_sql -N "$DB_NAME" -e "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='$DB_NAME'
    AND table_name IN ('jobrunr_job_counters','jobrunr_jobs_stats')" 2>/dev/null) || return 0
  [ "$_objects" != 0 ] || return 0
  _migrations=$(seed_sql -N "$DB_NAME" -e "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='$DB_NAME'
    AND table_name='jobrunr_migrations'" 2>/dev/null) || return 0
  if [ "$_migrations" != 0 ]; then
    _v004=$(seed_sql -N "$DB_NAME" -e "SELECT COUNT(*) FROM jobrunr_migrations WHERE script='v004__create_job_stats_view.sql'" \
      2>/dev/null) || return 0
    [ "$_v004" = 0 ] || return 0
  fi
  _drops=$(seed_sql -N "$DB_NAME" -e "SELECT CONCAT(IF(table_type='VIEW','DROP VIEW','DROP TABLE'), ' IF EXISTS \`', table_name, '\`;')
    FROM information_schema.tables WHERE table_schema='$DB_NAME' AND table_name LIKE 'jobrunr\\_%'" 2>/dev/null) || return 0
  if printf 'SET FOREIGN_KEY_CHECKS=0;\n%s\nSET FOREIGN_KEY_CHECKS=1;\n' "$_drops" | seed_sql "$DB_NAME"; then
    echo "[demo-seed] cleared a JobRunr schema whose v004 migration could not run; JobRunr rebuilds it at startup."
  else
    echo "[demo-seed] JobRunr schema repair failed; core's scheduler may not start."
  fi
}
