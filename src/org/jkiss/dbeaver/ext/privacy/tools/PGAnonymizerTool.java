package org.jkiss.dbeaver.ext.privacy.tools;

import org.jkiss.dbeaver.ext.privacy.Messages;
import org.jkiss.dbeaver.ext.privacy.core.DatabaseConnectionProvider.ConnectionInfo;
import org.jkiss.dbeaver.ext.privacy.ui.ErrorDialogHelper;
import org.jkiss.dbeaver.model.exec.*;
import org.jkiss.dbeaver.model.runtime.VoidProgressMonitor;

import java.util.*;
import java.util.concurrent.CompletableFuture;

/**
 * PostgreSQL Anonymizer tool using dynamic masking.
 *
 * Supports:
 * - Numeric data: dynamic noise ratio (v3: ratio read from session setting)
 * - VARCHAR/TEXT: partial masking with dynamic percentage (v3: ratio read from session setting)
 * - DATE/TIMESTAMP: generalization to year (wrapper function)
 * - Other types: no masking (for now)
 *
 * VERSION FINALE v3 - Résolution problème ratios dynamiques bloqués
 */
public class PGAnonymizerTool implements PrivacyTool {

    private static final Set<String> initializedDatabases = new HashSet<>();

    @Override
    public String getName() {
        return Messages.tool_pganonymizer;
    }

    @Override
    public CompletableFuture<ToolResult> execute(
            String query,
            Map<String, Object> parameters,
            ConnectionInfo connection
    ) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                System.out.println("\n=== PG Anonymizer Tool Execution ===");

                // Get NUMERIC noise ratio
                double noisyPercent = ((Number) parameters.get("noisyPercentage")).doubleValue();
                double noiseRatio = noisyPercent / 100.0;

                // Get VARCHAR mask percentage (default 50%)
                double varcharPercent =
                        ((Number) parameters.getOrDefault("varcharMaskPercentage", 50.0)).doubleValue();
                double varcharRatio = varcharPercent / 100.0;

                System.out.println("Numeric noise ratio: " + noisyPercent + "%");
                System.out.println("VARCHAR mask percentage: " + varcharPercent + "%");

                // Get execution context from connection
                DBCExecutionContext context = connection.getContext();
                if (context == null) {
                    ErrorDialogHelper.showError(
                            Messages.error_connection,
                            Messages.view_status_no_connection
                    );
                    return ToolResult.error("No active database connection", "CONNECTION_ERROR");
                }

                // Check if extension is available
                if (!isExtensionAvailable(context)) {
                    ErrorDialogHelper.showWarning(
                            "Extension Not Installed",
                            Messages.warning_extension_not_installed
                    );
                    return ToolResult.error(Messages.warning_extension_not_installed, "DEPENDENCY_ERROR");
                }

                // Initialize if needed (per DB)
                String dbKey = context.getDataSource().getContainer().getId();
                if (!isInitialized(dbKey)) {
                    System.out.println("Initializing PG Anonymizer...");
                    initializeAnonymization(context);
                    markAsInitialized(dbKey);
                }

                // Execute masked query with both ratios
                return executeAnonymizedQuery(context, query, noiseRatio, varcharRatio);

            } catch (Exception e) {
                e.printStackTrace();

                String errorMsg = e.getMessage();
                if (errorMsg != null && errorMsg.contains("extension \"anon\"")) {
                    ErrorDialogHelper.showError(
                            "Extension Not Available",
                            Messages.warning_extension_not_available
                    );
                    return ToolResult.error(Messages.warning_extension_not_available, "DEPENDENCY_ERROR");
                }

                ErrorDialogHelper.showError(
                        "PG Anonymizer Failed",
                        "Execution failed:\n\n" + errorMsg
                );
                return ToolResult.error("Execution failed: " + errorMsg);
            }
        });
    }

    @Override
    public boolean isAvailable() {
        return true;
    }

    /**
     * Check if PostgreSQL Anonymizer extension is available.
     */
    private boolean isExtensionAvailable(DBCExecutionContext context) {
        try (DBCSession session = context.openSession(
                new VoidProgressMonitor(),
                DBCExecutionPurpose.UTIL,
                "Check PG Anonymizer"
        )) {

            String checkQuery = "SELECT COUNT(*) FROM pg_available_extensions WHERE name = 'anon'";

            try (DBCStatement stmt = session.prepareStatement(
                    DBCStatementType.QUERY,
                    checkQuery,
                    false, false, false
            )) {
                if (stmt.executeStatement()) {
                    DBCResultSet rs = stmt.openResultSet();
                    if (rs != null && rs.nextRow()) {
                        Object count = rs.getAttributeValue(0);
                        boolean available = count != null && Integer.parseInt(count.toString()) > 0;

                        if (!available) {
                            System.out.println("PG Anonymizer extension not available");
                        }
                        return available;
                    }
                }
            }

        } catch (Exception e) {
            System.err.println("Could not check extension: " + e.getMessage());
        }
        return false;
    }

    /**
     * Initialize PG Anonymizer environment.
     */
    private void initializeAnonymization(DBCExecutionContext context) throws Exception {
        System.out.println("========================================");
        System.out.println("Initializing PG Anonymizer...");
        System.out.println("========================================");

        try (DBCSession session = context.openSession(
                new VoidProgressMonitor(),
                DBCExecutionPurpose.UTIL,
                "Initialize PG Anonymizer"
        )) {

            System.out.println("→ Creating anon extension...");
            executeSQL(session, "CREATE EXTENSION IF NOT EXISTS anon CASCADE");
            executeSQL(session, "SELECT anon.init()");

            System.out.println("→ Enabling dynamic masking...");
            String dbName = context.getDataSource().getContainer().getName();
            executeSQL(session, "ALTER DATABASE " + dbName + " SET anon.transparent_dynamic_masking TO true");

            System.out.println("→ Creating masking schema...");
            executeSQL(session, "DROP SCHEMA IF EXISTS mask CASCADE");
            executeSQL(session, "DROP SCHEMA IF EXISTS masking CASCADE");
            executeSQL(session, "CREATE SCHEMA masking");

            System.out.println("→ Creating masked_user...");
            executeSQL(session,
                    "DO $$ " +
                            "BEGIN " +
                            "  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname='masked_user') THEN " +
                            "    CREATE ROLE masked_user LOGIN PASSWORD 'masked_user'; " +
                            "  END IF; " +
                            "END $$"
            );

            executeSQL(session, "GRANT pg_read_all_data TO masked_user");
            executeSQL(session, "SECURITY LABEL FOR anon ON ROLE masked_user IS 'MASKED'");

            System.out.println("→ Creating masking functions...");
            createMaskingFunctions(session);

            System.out.println("→ Applying numeric masking labels...");
            applyNumericMaskingLabels(session);

            System.out.println("→ Applying non-numeric masking labels...");
            applyNonNumericMaskingLabels(session);

            System.out.println("✓ PG Anonymizer initialized successfully");
        }
    }

    /**
     * Create masking functions (v3: ratios are read from session settings).
     */
    private void createMaskingFunctions(DBCSession session) throws Exception {

        // ===================== NUMERIC FUNCTIONS (v3) =====================

        // Dynamic noise ratio function for NUMERIC (no default parameter; fallback inside)
        executeSQL(session,
                "CREATE OR REPLACE FUNCTION masking.get_noise_ratio() " +
                        "RETURNS numeric STABLE LANGUAGE plpgsql AS $func$ " +
                        "DECLARE ratio_str text; ratio_val numeric; " +
                        "BEGIN " +
                        "  BEGIN " +
                        "    ratio_str := current_setting('app.noise_ratio'); " +
                        "    ratio_val := ratio_str::numeric; " +
                        "    RETURN ratio_val; " +
                        "  EXCEPTION WHEN OTHERS THEN " +
                        "    RETURN 0.20; " +
                        "  END; " +
                        "END; " +
                        "$func$"
        );

        executeSQL(session,
                "CREATE OR REPLACE FUNCTION masking.noise_int4(x integer) " +
                        "RETURNS integer VOLATILE LANGUAGE SQL AS $$ " +
                        "SELECT anon.noise(x, (masking.get_noise_ratio())::double precision); " +
                        "$$"
        );

        executeSQL(session,
                "CREATE OR REPLACE FUNCTION masking.noise_int8(x bigint) " +
                        "RETURNS bigint VOLATILE LANGUAGE SQL AS $$ " +
                        "SELECT anon.noise(x, (masking.get_noise_ratio())::double precision); " +
                        "$$"
        );

        executeSQL(session,
                "CREATE OR REPLACE FUNCTION masking.noise_float8(x double precision) " +
                        "RETURNS double precision VOLATILE LANGUAGE SQL AS $$ " +
                        "SELECT anon.noise(x, (masking.get_noise_ratio())::double precision); " +
                        "$$"
        );

        executeSQL(session,
                "CREATE OR REPLACE FUNCTION masking.noise_float4(x real) " +
                        "RETURNS real VOLATILE LANGUAGE SQL AS $$ " +
                        "SELECT (anon.noise(x::double precision, (masking.get_noise_ratio())::double precision))::real; " +
                        "$$"
        );

        executeSQL(session,
                "CREATE OR REPLACE FUNCTION masking.noise_numeric(x numeric) " +
                        "RETURNS numeric VOLATILE LANGUAGE SQL AS $$ " +
                        "SELECT CASE " +
                        "  WHEN x IS NULL THEN NULL " +
                        "  ELSE x * (1 + ((random()*2 - 1) * masking.get_noise_ratio())) " +
                        "END; " +
                        "$$"
        );

        executeSQL(session, "SECURITY LABEL FOR anon ON FUNCTION masking.get_noise_ratio() IS 'TRUSTED'");
        executeSQL(session, "SECURITY LABEL FOR anon ON FUNCTION masking.noise_int4(integer) IS 'TRUSTED'");
        executeSQL(session, "SECURITY LABEL FOR anon ON FUNCTION masking.noise_int8(bigint) IS 'TRUSTED'");
        executeSQL(session, "SECURITY LABEL FOR anon ON FUNCTION masking.noise_float8(double precision) IS 'TRUSTED'");
        executeSQL(session, "SECURITY LABEL FOR anon ON FUNCTION masking.noise_float4(real) IS 'TRUSTED'");
        executeSQL(session, "SECURITY LABEL FOR anon ON FUNCTION masking.noise_numeric(numeric) IS 'TRUSTED'");

        // ===================== VARCHAR/TEXT FUNCTIONS (v3) =====================

        // Dynamic VARCHAR mask ratio function (no default parameter; fallback inside)
        executeSQL(session,
                "CREATE OR REPLACE FUNCTION masking.get_varchar_mask_ratio() " +
                        "RETURNS numeric STABLE LANGUAGE plpgsql AS $func$ " +
                        "DECLARE ratio_str text; ratio_val numeric; " +
                        "BEGIN " +
                        "  BEGIN " +
                        "    ratio_str := current_setting('app.varchar_mask_ratio'); " +
                        "    ratio_val := ratio_str::numeric; " +
                        "    RETURN ratio_val; " +
                        "  EXCEPTION WHEN OTHERS THEN " +
                        "    RETURN 0.50; " +
                        "  END; " +
                        "END; " +
                        "$func$"
        );

        executeSQL(session,
                "CREATE OR REPLACE FUNCTION masking.partial_mask(val text) " +
                        "RETURNS text VOLATILE LANGUAGE plpgsql AS $func$ " +
                        "DECLARE " +
                        "  ratio numeric; " +
                        "  len integer; " +
                        "  masked_len integer; " +
                        "  prefix_len integer; " +
                        "  suffix_len integer; " +
                        "BEGIN " +
                        "  IF val IS NULL OR length(val) = 0 THEN " +
                        "    RETURN val; " +
                        "  END IF; " +
                        "  ratio := masking.get_varchar_mask_ratio(); " +
                        "  len := length(val); " +
                        "  masked_len := floor(len * ratio)::int; " +
                        "  prefix_len := floor((len - masked_len) / 2.0)::int; " +
                        "  suffix_len := len - prefix_len - masked_len; " +
                        "  RETURN anon.partial(val, prefix_len, repeat('*', masked_len), suffix_len); " +
                        "END; " +
                        "$func$"
        );

        executeSQL(session, "SECURITY LABEL FOR anon ON FUNCTION masking.get_varchar_mask_ratio() IS 'TRUSTED'");
        executeSQL(session, "SECURITY LABEL FOR anon ON FUNCTION masking.partial_mask(text) IS 'TRUSTED'");

        // ===================== DATE/TIMESTAMP FUNCTIONS (wrapper) =====================

        executeSQL(session,
                "CREATE OR REPLACE FUNCTION masking.generalize_date_to_year(val date) " +
                        "RETURNS date VOLATILE LANGUAGE SQL AS $$ " +
                        "SELECT lower(anon.generalize_tsrange(val::timestamp, 'year'))::date; " +
                        "$$"
        );

        executeSQL(session,
                "CREATE OR REPLACE FUNCTION masking.generalize_timestamp_to_year(val timestamp) " +
                        "RETURNS timestamp VOLATILE LANGUAGE SQL AS $$ " +
                        "SELECT lower(anon.generalize_tsrange(val, 'year')); " +
                        "$$"
        );

        executeSQL(session, "SECURITY LABEL FOR anon ON FUNCTION masking.generalize_date_to_year(date) IS 'TRUSTED'");
        executeSQL(session, "SECURITY LABEL FOR anon ON FUNCTION masking.generalize_timestamp_to_year(timestamp) IS 'TRUSTED'");
    }

    /**
     * Apply masking labels to numeric columns.
     */
    private void applyNumericMaskingLabels(DBCSession session) throws Exception {
        String sql =
                "DO $$ " +
                        "DECLARE r record; rule text; " +
                        "BEGIN " +
                        "  FOR r IN " +
                        "    SELECT table_schema, table_name, column_name, data_type " +
                        "    FROM information_schema.columns " +
                        "    WHERE table_schema NOT IN ('pg_catalog','information_schema','anon','masking') " +
                        "      AND data_type IN ('smallint','integer','bigint','real','double precision','numeric','decimal') " +
                        "  LOOP " +
                        "    IF r.data_type = 'smallint' THEN " +
                        "      rule := format('MASKED WITH FUNCTION masking.noise_int4((%I)::integer)::smallint', r.column_name); " +
                        "    ELSIF r.data_type = 'integer' THEN " +
                        "      rule := format('MASKED WITH FUNCTION masking.noise_int4((%I)::integer)', r.column_name); " +
                        "    ELSIF r.data_type = 'bigint' THEN " +
                        "      rule := format('MASKED WITH FUNCTION masking.noise_int8((%I)::bigint)', r.column_name); " +
                        "    ELSIF r.data_type = 'real' THEN " +
                        "      rule := format('MASKED WITH FUNCTION masking.noise_float4(%I)', r.column_name); " +
                        "    ELSIF r.data_type = 'double precision' THEN " +
                        "      rule := format('MASKED WITH FUNCTION masking.noise_float8(%I)', r.column_name); " +
                        "    ELSE " +
                        "      rule := format('MASKED WITH FUNCTION masking.noise_numeric(%I)', r.column_name); " +
                        "    END IF; " +
                        "    EXECUTE format(" +
                        "      'SECURITY LABEL FOR anon ON COLUMN %I.%I.%I IS %L;', " +
                        "      r.table_schema, r.table_name, r.column_name, rule" +
                        "    ); " +
                        "  END LOOP; " +
                        "END $$";

        executeSQL(session, sql);
    }

    /**
     * Apply masking labels to non-numeric columns.
     */
    private void applyNonNumericMaskingLabels(DBCSession session) throws Exception {

        // DATE/TIMESTAMP masking
        String dateSql =
                "DO $$ " +
                        "DECLARE r record; rule text; " +
                        "BEGIN " +
                        "  FOR r IN " +
                        "    SELECT table_schema, table_name, column_name, data_type " +
                        "    FROM information_schema.columns " +
                        "    WHERE table_schema NOT IN ('pg_catalog','information_schema','anon','masking') " +
                        "      AND (data_type LIKE '%timestamp%' OR data_type = 'date') " +
                        "  LOOP " +
                        "    IF r.data_type = 'date' THEN " +
                        "      rule := format('MASKED WITH FUNCTION masking.generalize_date_to_year(%I)', r.column_name); " +
                        "    ELSIF r.data_type LIKE '%timestamp%' THEN " +
                        "      rule := format('MASKED WITH FUNCTION masking.generalize_timestamp_to_year(%I)', r.column_name); " +
                        "    END IF; " +
                        "    EXECUTE format(" +
                        "      'SECURITY LABEL FOR anon ON COLUMN %I.%I.%I IS %L;', " +
                        "      r.table_schema, r.table_name, r.column_name, rule" +
                        "    ); " +
                        "  END LOOP; " +
                        "END $$";

        executeSQL(session, dateSql);

        // VARCHAR/TEXT masking
        String textSql =
                "DO $$ " +
                        "DECLARE r record; rule text; " +
                        "BEGIN " +
                        "  FOR r IN " +
                        "    SELECT table_schema, table_name, column_name, data_type " +
                        "    FROM information_schema.columns " +
                        "    WHERE table_schema NOT IN ('pg_catalog','information_schema','anon','masking') " +
                        "      AND (data_type LIKE 'character%' OR data_type = 'text') " +
                        "  LOOP " +
                        "    rule := format('MASKED WITH FUNCTION masking.partial_mask(%I)', r.column_name); " +
                        "    EXECUTE format(" +
                        "      'SECURITY LABEL FOR anon ON COLUMN %I.%I.%I IS %L;', " +
                        "      r.table_schema, r.table_name, r.column_name, rule" +
                        "    ); " +
                        "  END LOOP; " +
                        "END $$";

        executeSQL(session, textSql);
    }

    /**
     * Execute query with masking (v3: set_config uses is_local=false).
     */
    private ToolResult executeAnonymizedQuery(
            DBCExecutionContext context,
            String query,
            double noiseRatio,
            double varcharRatio
    ) throws Exception {

        System.out.println("========================================");
        System.out.println("Executing masked query...");
        System.out.println("Numeric noise ratio: " + (noiseRatio * 100) + "%");
        System.out.println("VARCHAR mask ratio: " + (varcharRatio * 100) + "%");
        System.out.println("========================================");

        String cleanQuery = query.trim();
        if (cleanQuery.endsWith(";")) {
            cleanQuery = cleanQuery.substring(0, cleanQuery.length() - 1);
        }

        if (!cleanQuery.toLowerCase().contains("limit")) {
            cleanQuery = String.format("SELECT * FROM (%s) AS q LIMIT 200", cleanQuery);
        }

        System.out.println("Query: " + cleanQuery);

        try (DBCSession session = context.openSession(
                new VoidProgressMonitor(),
                DBCExecutionPurpose.USER,
                "Execute masked query"
        )) {

            // Switch to masked_user
            executeSQL(session, "SET ROLE masked_user");

            // IMPORTANT: set_config with is_local=false so values are actually used
            executeSQL(session, String.format(
                    Locale.US,
                    "SELECT set_config('app.noise_ratio', '%f', false)",
                    noiseRatio
            ));
            executeSQL(session, String.format(
                    Locale.US,
                    "SELECT set_config('app.varchar_mask_ratio', '%f', false)",
                    varcharRatio
            ));

            List<Map<String, Object>> rows = new ArrayList<>();
            List<String> columns = new ArrayList<>();

            try (DBCStatement stmt = session.prepareStatement(
                    DBCStatementType.QUERY,
                    cleanQuery,
                    false, false, false
            )) {
                if (stmt.executeStatement()) {
                    DBCResultSet rs = stmt.openResultSet();
                    if (rs != null) {
                        DBCResultSetMetaData meta = rs.getMeta();
                        List<? extends DBCAttributeMetaData> attributes = meta.getAttributes();

                        for (DBCAttributeMetaData attr : attributes) {
                            columns.add(attr.getName());
                        }

                        while (rs.nextRow()) {
                            Map<String, Object> row = new HashMap<>();
                            for (int i = 0; i < attributes.size(); i++) {
                                Object value = rs.getAttributeValue(i);
                                row.put(columns.get(i), value);
                            }
                            rows.add(row);
                        }

                        rs.close();
                    }
                }
            }

            // Reset role
            executeSQL(session, "RESET ROLE");

            System.out.println("✓ Query executed successfully: " + rows.size() + " rows");
            System.out.println("========================================");

            return ToolResult.success(rows, columns);
        }
    }

    private void executeSQL(DBCSession session, String sql) throws Exception {
        try (DBCStatement stmt = session.prepareStatement(
                DBCStatementType.SCRIPT,
                sql,
                false, false, false
        )) {
            stmt.executeStatement();
        }
    }

    private synchronized boolean isInitialized(String dbKey) {
        return initializedDatabases.contains(dbKey);
    }

    private synchronized void markAsInitialized(String dbKey) {
        initializedDatabases.add(dbKey);
    }
}
