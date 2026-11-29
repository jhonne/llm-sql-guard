package io.github.jhonne.llmsqlguard;

import java.util.Set;

/**
 * Default blocked functions for PostgreSQL. An entry ending in {@code *} is a prefix match.
 * Names are compared without schema, so {@code pg_catalog.pg_sleep} is caught by {@code pg_sleep*}.
 * The README explains each group.
 */
public final class PostgresDefaults {

    public static final Set<String> BLOCKED_FUNCTIONS = Set.of(
            // server file system
            "pg_read_file", "pg_read_binary_file", "pg_stat_file", "pg_ls_*", "pg_file_*",
            // large objects: lo_import/lo_export read and write server files
            "lo_*",
            // connections to other servers
            "dblink*",
            // denial of service
            "pg_sleep*", "pg_advisory_*", "pg_try_advisory_*",
            // other sessions and server control
            "pg_terminate_backend", "pg_cancel_backend", "pg_signal_backend", "pg_reload_conf",
            "pg_rotate_logfile", "pg_promote", "pg_switch_wal", "pg_create_restore_point",
            "pg_backup_start", "pg_backup_stop", "pg_stat_get_activity", "pg_stat_reset*",
            // settings: change them, or read server paths and secrets
            "set_config", "current_setting",
            // replication slots expose every change in the database
            "pg_logical_*", "pg_create_physical_replication_slot", "pg_create_logical_replication_slot",
            "pg_drop_replication_slot", "pg_replication_*", "pg_copy_*_replication_slot",
            // run a SQL string the guard never saw
            "query_to_xml*", "table_to_xml*", "cursor_to_xml*", "schema_to_xml*", "database_to_xml*",
            // side effects
            "nextval", "setval", "pg_notify", "txid_current", "pg_current_xact_id");

    /** Schema assumed for unqualified table names. */
    public static final String DEFAULT_SCHEMA = "public";

    private PostgresDefaults() {
    }
}
