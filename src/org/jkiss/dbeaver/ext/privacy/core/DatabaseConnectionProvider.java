package org.jkiss.dbeaver.ext.privacy.core;

import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.PlatformUI;
import org.jkiss.dbeaver.model.DBPDataSource;
import org.jkiss.dbeaver.model.exec.DBCExecutionContext;
import org.jkiss.dbeaver.ui.editors.sql.SQLEditor;

public class DatabaseConnectionProvider {
    
    public static ConnectionInfo getActiveConnection() {
        try {
            IEditorPart editor = PlatformUI.getWorkbench()
                .getActiveWorkbenchWindow()
                .getActivePage()
                .getActiveEditor();
            
            if (!(editor instanceof SQLEditor)) {
                return null;
            }
            
            SQLEditor sqlEditor = (SQLEditor) editor;
            DBCExecutionContext context = sqlEditor.getExecutionContext();
            
            if (context == null) {
                return null;
            }
            
            DBPDataSource dataSource = context.getDataSource();
            
            return new ConnectionInfo(
                dataSource.getContainer().getDriver().getId(),
                dataSource.getContainer().getConnectionConfiguration().getUrl(),
                dataSource.getContainer().getConnectionConfiguration().getUserName(),
                dataSource.getContainer().getConnectionConfiguration().getUserPassword(),
                dataSource.getContainer().getName(),
                context
            );
            
        } catch (Exception e) {
            e.printStackTrace();
            return null;
        }
    }
    
    public static class ConnectionInfo {
        private final String driverId;
        private final String url;
        private final String username;
        private final String password;
        private final String databaseName;
        private final DBCExecutionContext context;
        
        public ConnectionInfo(String driverId, String url, String username, 
                            String password, String databaseName, DBCExecutionContext context) {
            this.driverId = driverId;
            this.url = url;
            this.username = username;
            this.password = password;
            this.databaseName = databaseName;
            this.context = context;
        }
        
        public String getDriverId() { return driverId; }
        public String getUrl() { return url; }
        public String getUsername() { return username; }
        public String getPassword() { return password; }
        public String getDatabaseName() { return databaseName; }
        public DBCExecutionContext getContext() { return context; }
        
        public boolean isPostgreSQL() {
            return driverId != null && driverId.toLowerCase().contains("postgres");
        }
    }
}
