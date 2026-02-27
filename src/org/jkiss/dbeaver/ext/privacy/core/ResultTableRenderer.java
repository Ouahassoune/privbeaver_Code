package org.jkiss.dbeaver.ext.privacy.core;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.swt.widgets.Shell;
import org.jkiss.dbeaver.ext.privacy.Messages;
import org.jkiss.dbeaver.model.DBPCloseableObject;
import org.jkiss.dbeaver.model.DBPDataKind;
import org.jkiss.dbeaver.model.DBPDataSource;
import org.jkiss.dbeaver.model.data.DBDDataFormatterProfile;
import org.jkiss.dbeaver.model.data.DBDValueHandler;
import org.jkiss.dbeaver.model.data.DBDValueMeta;
import org.jkiss.dbeaver.model.exec.*;
import org.jkiss.dbeaver.model.runtime.DBRBlockingObject;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;
import org.jkiss.dbeaver.model.struct.DBSDataContainer;
import org.jkiss.dbeaver.ui.editors.sql.SQLEditor;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class ResultTableRenderer {
    
	/**
	 * Display privacy query results in DBeaver's native result table
	 * Shows results below the query WITHOUT opening a new tab
	 */
	public static void displayResults(Shell shell, SQLEditor editor, 
	                                 List<Map<String, Object>> rows, 
	                                 List<String> columns) {
	    
	    if (editor == null || rows == null || columns == null || rows.isEmpty()) {
	        return;
	    }
	    
	    shell.getDisplay().asyncExec(() -> {
	        try {
	            // Save original query
	            String originalQuery = editor.getDocument().get();
	            
	            // Build SELECT with VALUES clause
	            StringBuilder sql = new StringBuilder();
	            sql.append("SELECT * FROM (VALUES\n");
	            
	            // Add rows
	            for (int i = 0; i < rows.size(); i++) {
	                Map<String, Object> row = rows.get(i);
	                sql.append("  (");
	                
	                for (int j = 0; j < columns.size(); j++) {
	                    String column = columns.get(j);
	                    Object value = row.get(column);
	                    
	                    if (value == null) {
	                        sql.append("NULL");
	                    } else if (value instanceof Number) {
	                        sql.append(value);
	                    } else {
	                        sql.append("'").append(escapeSQL(value.toString())).append("'");
	                    }
	                    
	                    if (j < columns.size() - 1) {
	                        sql.append(", ");
	                    }
	                }
	                
	                sql.append(")");
	                
	                if (i < rows.size() - 1) {
	                    sql.append(",\n");
	                }
	            }
	            
	            sql.append("\n) AS results (");
	            
	            // Add column names
	            for (int i = 0; i < columns.size(); i++) {
	                sql.append(escapeIdentifier(columns.get(i)));
	                if (i < columns.size() - 1) {
	                    sql.append(", ");
	                }
	            }
	            
	            sql.append(");");
	            
	            String query = sql.toString();
	            
	            // Temporarily set generated query
	            editor.getDocument().set(query);
	            
	            // Execute in SAME tab (newTab = false)
	            editor.processSQL(false, false, false, null, null);
	            
	            // Restore original query immediately
	            editor.getDocument().set(originalQuery);
	            
	        } catch (Exception e) {
	            e.printStackTrace();
	        }
	    });
	}
    
    private static String escapeSQL(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("'", "''")
                   .replace("\\", "\\\\");
    }
    
    private static String escapeIdentifier(String identifier) {
        if (identifier == null) {
            return "col";
        }
        // Remove special characters and ensure valid identifier
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }
    
    /**
     * Alternative approach: Create temporary table with results
     */
    public static void displayResultsViaTemp(Shell shell, SQLEditor editor, 
                                            List<Map<String, Object>> rows, 
                                            List<String> columns) {
        
        if (editor == null || rows == null || columns == null || rows.isEmpty()) {
            return;
        }
        
        shell.getDisplay().asyncExec(() -> {
            try {
                DBCExecutionContext context = editor.getExecutionContext();
                if (context == null) {
                    return;
                }
                
                // Create temp table
                String tempTableName = "privacy_results_" + System.currentTimeMillis();
                String createTable = buildCreateTempTable(tempTableName, rows, columns);
                
                // Insert data
                String insertData = buildInsertStatements(tempTableName, rows, columns);
                
                // Select from temp
                String selectQuery = "SELECT * FROM " + tempTableName;
                
                // Combine all statements
                String fullScript = createTable + ";\n\n" + insertData + "\n" + selectQuery + ";";
                
                // Set in editor and execute
                editor.getDocument().set(fullScript);
                editor.processSQL(false, false, false, null, null);
                
            } catch (Exception e) {
                e.printStackTrace();
            }
        });
    }
    
    private static String buildCreateTempTable(String tableName, List<Map<String, Object>> rows, 
                                              List<String> columns) {
        StringBuilder sql = new StringBuilder();
        sql.append("CREATE TEMPORARY TABLE ").append(tableName).append(" (\n");
        
        for (int i = 0; i < columns.size(); i++) {
            String column = columns.get(i);
            String type = inferColumnType(rows, column);
            
            sql.append("  ").append(escapeIdentifier(column)).append(" ").append(type);
            
            if (i < columns.size() - 1) {
                sql.append(",\n");
            }
        }
        
        sql.append("\n)");
        return sql.toString();
    }
    
    private static String inferColumnType(List<Map<String, Object>> rows, String column) {
        // Try to infer type from first non-null value
        for (Map<String, Object> row : rows) {
            Object value = row.get(column);
            if (value != null) {
                if (value instanceof Integer || value instanceof Long) {
                    return "BIGINT";
                } else if (value instanceof Double || value instanceof Float) {
                    return "DOUBLE PRECISION";
                } else if (value instanceof Boolean) {
                    return "BOOLEAN";
                } else {
                    return "TEXT";
                }
            }
        }
        return "TEXT"; // Default
    }
    
    private static String buildInsertStatements(String tableName, List<Map<String, Object>> rows, 
                                               List<String> columns) {
        StringBuilder sql = new StringBuilder();
        
        for (Map<String, Object> row : rows) {
            sql.append("INSERT INTO ").append(tableName).append(" VALUES (");
            
            for (int i = 0; i < columns.size(); i++) {
                String column = columns.get(i);
                Object value = row.get(column);
                
                if (value == null) {
                    sql.append("NULL");
                } else if (value instanceof Number) {
                    sql.append(value);
                } else if (value instanceof Boolean) {
                    sql.append(value);
                } else {
                    sql.append("'").append(escapeSQL(value.toString())).append("'");
                }
                
                if (i < columns.size() - 1) {
                    sql.append(", ");
                }
            }
            
            sql.append(");\n");
        }
        
        return sql.toString();
    }
    
    /**
     * Execute SQL directly through the database connection
     */
    public static void displayResultsDirect(Shell shell, SQLEditor editor,
                                           List<Map<String, Object>> rows,
                                           List<String> columns) {
        
        if (editor == null || rows == null || columns == null || rows.isEmpty()) {
            return;
        }
        
        shell.getDisplay().asyncExec(() -> {
            try {
                DBCExecutionContext context = editor.getExecutionContext();
                if (context == null) {
                    return;
                }
                
                // Trigger execution (newTab=false, export=false, compile=false)
                editor.processSQL(false, false, false, null, null);
                
            } catch (Exception e) {
                e.printStackTrace();
                // Fallback: Just show the data as formatted text
                String formattedResults = formatResultsAsText(rows, columns);
                editor.getDocument().set("-- " + Messages.results_title + "\n/*\n" + formattedResults + "\n*/");
            }
        });
    }
    
    /**
     * Format results as readable text for fallback display
     */
    private static String formatResultsAsText(List<Map<String, Object>> rows, List<String> columns) {
        StringBuilder sb = new StringBuilder();
        
        // Header
        for (String col : columns) {
            sb.append(String.format("%-20s", col));
        }
        sb.append("\n");
        
        // Separator
        for (int i = 0; i < columns.size(); i++) {
            sb.append("--------------------");
        }
        sb.append("\n");
        
        // Rows
        for (Map<String, Object> row : rows) {
            for (String col : columns) {
                Object value = row.get(col);
                String displayValue = value == null ? "NULL" : value.toString();
                sb.append(String.format("%-20s", displayValue));
            }
            sb.append("\n");
        }
        
        return sb.toString();
    }
    
    /**
     * Mock implementations for potential future use with custom result set rendering
     */
    
    private static class MockSession implements DBCSession {
        private final DBCExecutionContext context;
        
        public MockSession(DBCExecutionContext context) {
            this.context = context;
        }
        
        @Override
        public String getTaskTitle() {
            return Messages.results_title;  // Using i18n
        }
        
        @Override
        public DBRProgressMonitor getProgressMonitor() {
            return new DBRProgressMonitor() {
                @Override public void beginTask(String name, int totalWork) {}
                @Override public void done() {}
                @Override public void subTask(String name) {}
                @Override public void worked(int work) {}
                @Override public boolean isCanceled() { return false; }
                @Override public void endBlock() {}
                @Override public List<DBRBlockingObject> getActiveBlocks() { return null; }
                @Override public IProgressMonitor getNestedMonitor() { return null; }
                @Override public void startBlock(DBRBlockingObject arg0, String arg1) {}
            };
        }
        
        @Override
        public DBCExecutionPurpose getPurpose() {
            return DBCExecutionPurpose.USER;
        }
        
        @Override
        public DBCExecutionContext getExecutionContext() {
            return context;
        }
        
        @Override
        public DBPDataSource getDataSource() {
            return context.getDataSource();
        }
        
        @Override
        public boolean isConnected() {
            return context.getDataSource().getContainer().isConnected();
        }
        
        @Override
        public DBCStatement prepareStatement(DBCStatementType type, String sql, 
                                            boolean scrollable, boolean updatable, 
                                            boolean returnGeneratedKeys) throws DBCException {
            return new MockStatement(this);
        }
        
        @Override
        public boolean isLoggingEnabled() {
            return false;
        }
        
        @Override
        public void enableLogging(boolean enable) {}
        
        @Override
        public DBDDataFormatterProfile getDataFormatterProfile() {
            return context.getDataSource().getContainer().getDataFormatterProfile();
        }
        
        @Override
        public DBDValueHandler getDefaultValueHandler() {
            return null;
        }
        
        @Override
        public boolean isUseNativeDateTimeFormat() {
            return false;
        }
        
        @Override
        public boolean isUseNativeNumericFormat() {
            return false;
        }
        
        @Override
        public boolean isUseScientificNumericFormat() {
            return false;
        }
        
        @Override
        public void close() {}
    }
    
    private static class MockStatement implements DBCStatement {
        private final DBCSession session;
        
        public MockStatement(DBCSession session) {
            this.session = session;
        }
        
        @Override
        public DBCSession getSession() {
            return session;
        }
        
        @Override
        public String getQueryString() {
            return Messages.results_title;  // Using i18n
        }
        
        @Override
        public DBCExecutionSource getStatementSource() {
            return null;
        }
        
        @Override
        public void setStatementSource(DBCExecutionSource source) {}
        
        @Override
        public boolean executeStatement() throws DBCException {
            return true;
        }
        
        @Override
        public void addToBatch() throws DBCException {}
        
        @Override
        public long[] executeStatementBatch() throws DBCException {
            return new long[0];
        }
        
        @Override
        public DBCResultSet openResultSet() throws DBCException {
            return null;
        }
        
        @Override
        public DBCResultSet openGeneratedKeysResultSet() throws DBCException {
            return null;
        }
        
        @Override
        public long getUpdateRowCount() throws DBCException {
            return 0;
        }
        
        @Override
        public boolean nextResults() throws DBCException {
            return false;
        }
        
        @Override
        public void setLimit(long offset, long limit) throws DBCException {}
        
        @Override
        public void setResultsFetchSize(int fetchSize) throws DBCException {}
        
        @Override
        public void setStatementTimeout(int timeout) throws DBCException {}
        
        @Override
        public Throwable[] getStatementWarnings() throws DBCException {
            return new Throwable[0];
        }
        
        @Override
        public void cancelBlock(DBRProgressMonitor monitor, Thread blockThread) 
                throws DBCException {}
        
        @Override
        public void close() {}

		
		public void autoCloseDependant(DBPCloseableObject arg0) {
			// TODO Auto-generated method stub
			
		}
    }
    
    private static class MockResultSet implements DBCResultSet {
        private final DBCStatement statement;
        private final List<Map<String, Object>> rows;
        private final List<String> columns;
        private int currentRow = -1;
        
        public MockResultSet(DBCStatement statement, List<Map<String, Object>> rows, 
                           List<String> columns) {
            this.statement = statement;
            this.rows = rows;
            this.columns = columns;
        }
        
        @Override
        public DBCSession getSession() {
            return statement.getSession();
        }
        
        @Override
        public DBCStatement getSourceStatement() {
            return statement;
        }
        
        @Override
        public Object getAttributeValue(int index) throws DBCException {
            if (currentRow < 0 || currentRow >= rows.size()) {
                return null;
            }
            if (index < 0 || index >= columns.size()) {
                return null;
            }
            String columnName = columns.get(index);
            return rows.get(currentRow).get(columnName);
        }
        
        @Override
        public Object getAttributeValue(String name) throws DBCException {
            if (currentRow < 0 || currentRow >= rows.size()) {
                return null;
            }
            return rows.get(currentRow).get(name);
        }
        
        @Override
        public DBDValueMeta getAttributeValueMeta(int index) throws DBCException {
            return null;
        }
        
        @Override
        public DBDValueMeta getRowMeta() throws DBCException {
            return null;
        }
        
        @Override
        public DBCResultSetMetaData getMeta() throws DBCException {
            return new MockMetaData(columns);
        }
        
        @Override
        public boolean nextRow() throws DBCException {
            currentRow++;
            return currentRow < rows.size();
        }
        
        @Override
        public boolean moveTo(int position) throws DBCException {
            currentRow = position;
            return currentRow >= 0 && currentRow < rows.size();
        }
        
        @Override
        public String getResultSetName() throws DBCException {
            return Messages.results_title;  // Using i18n
        }
        
        @Override
        public Object getFeature(String name) {
            return null;
        }
        
        @Override
        public void close() {}
        
        private static class MockMetaData implements DBCResultSetMetaData {
            private final List<String> columns;
            private final List<MockAttributeMetaData> attributes;
            
            public MockMetaData(List<String> columns) {
                this.columns = columns;
                this.attributes = new ArrayList<>();
                for (int i = 0; i < columns.size(); i++) {
                    attributes.add(new MockAttributeMetaData(columns.get(i), i));
                }
            }
            
            @Override
            public List<DBCAttributeMetaData> getAttributes() {
                return new ArrayList<>(attributes);
            }
        }
        
        private static class MockAttributeMetaData implements DBCAttributeMetaData {
            private final String name;
            private final int index;
            
            public MockAttributeMetaData(String name, int index) {
                this.name = name;
                this.index = index;
            }
            
            @Override
            public String getName() {
                return name;
            }
            
            @Override
            public String getLabel() {
                return name;
            }
            
            @Override
            public int getOrdinalPosition() {
                return index;
            }
            
            @Override
            public boolean isRequired() {
                return false;
            }
            
            @Override
            public boolean isAutoGenerated() {
                return false;
            }
            
            @Override
            public boolean isReadOnly() {
                return true;
            }
            
            @Override
            public String getTypeName() {
                return "VARCHAR";
            }
            
            @Override
            public int getTypeID() {
                return java.sql.Types.VARCHAR;
            }
            
            @Override
            public DBSDataContainer getSource() {
                return null;
            }
            
            @Override
            public long getMaxLength() {
                return 0;
            }
            
            @Override
            public Integer getPrecision() {
                return 0;
            }
            
            @Override
            public Integer getScale() {
                return 0;
            }

            @Override
            public DBPDataKind getDataKind() {
                return null;
            }

            @Override
            public String getFullTypeName() {
                return null;
            }

            @Override
            public long getTypeModifiers() {
                return 0;
            }

            @Override
            public DBCEntityMetaData getEntityMetaData() {
                return null;
            }

            @Override
            public String getEntityName() {
                return null;
            }
        }
    }
}