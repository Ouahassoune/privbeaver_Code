package org.jkiss.dbeaver.ext.privacy.tools;

import org.jkiss.dbeaver.ext.privacy.core.DatabaseConnectionProvider.ConnectionInfo;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

public interface PrivacyTool {
    
    String getName();
    
    CompletableFuture<ToolResult> execute(String query, Map<String, Object> parameters, 
                                         ConnectionInfo connection);
    
    boolean isAvailable();
    
    class ToolResult {
        private final boolean success;
        private final List<Map<String, Object>> rows;
        private final List<String> columns;
        private final String error;
        private final String errorType;
        
        public ToolResult(boolean success, List<Map<String, Object>> rows, 
                         List<String> columns, String error, String errorType) {
            this.success = success;
            this.rows = rows;
            this.columns = columns;
            this.error = error;
            this.errorType = errorType;
        }
        
        public static ToolResult success(List<Map<String, Object>> rows, List<String> columns) {
            return new ToolResult(true, rows, columns, null, null);
        }
        
        public static ToolResult error(String error) {
            return new ToolResult(false, null, null, error, null);
        }
        
        public static ToolResult error(String error, String errorType) {
            return new ToolResult(false, null, null, error, errorType);
        }
        
        public boolean isSuccess() {
            return success;
        }
        
        public List<Map<String, Object>> getRows() {
            return rows;
        }
        
        public List<String> getColumns() {
            return columns;
        }
        
        public String getError() {
            return error;
        }
        
        public String getErrorType() {
            return errorType;
        }
    }
}