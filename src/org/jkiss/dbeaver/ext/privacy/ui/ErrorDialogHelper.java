package org.jkiss.dbeaver.ext.privacy.ui;

import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.PlatformUI;

/**
 * Utility class for showing error dialogs in Privacy Plugin
 */
public class ErrorDialogHelper {
    
    /**
     * Show error dialog on UI thread
     */
    public static void showError(final String title, final String message) {
        Display.getDefault().asyncExec(() -> {
            try {
                Shell shell = getActiveShell();
                MessageDialog.openError(shell, title, message);
            } catch (Exception e) {
                System.err.println("Failed to show error dialog: " + e.getMessage());
                System.err.println("Error was: " + title + " - " + message);
            }
        });
    }
    
    /**
     * Show warning dialog on UI thread
     */
    public static void showWarning(final String title, final String message) {
        Display.getDefault().asyncExec(() -> {
            try {
                Shell shell = getActiveShell();
                MessageDialog.openWarning(shell, title, message);
            } catch (Exception e) {
                System.err.println("Failed to show warning dialog: " + e.getMessage());
            }
        });
    }
    
    /**
     * Show info dialog on UI thread
     */
    public static void showInfo(final String title, final String message) {
        Display.getDefault().asyncExec(() -> {
            try {
                Shell shell = getActiveShell();
                MessageDialog.openInformation(shell, title, message);
            } catch (Exception e) {
                System.err.println("Failed to show info dialog: " + e.getMessage());
            }
        });
    }
    
    /**
     * Get active shell, with fallback
     */
    private static Shell getActiveShell() {
        try {
            return PlatformUI.getWorkbench().getActiveWorkbenchWindow().getShell();
        } catch (Exception e) {
            return Display.getDefault().getActiveShell();
        }
    }
    
    /**
     * Format error message for user-friendly display
     */
    public static String formatErrorMessage(String error, String errorType) {
        if (errorType == null) {
            return error;
        }
        
        switch (errorType) {
            case "UNSUPPORTED_FUNCTION":
                // Error already formatted: "MIN, MAX is currently unsupported by Qrlew."
                return "Unsupported SQL Function\n\n" + error;
                   
            
            case "UNSUPPORTED_OPERATION":
                // Error already formatted: "MEDIAN is currently unsupported by DOP-SQL."
                return "Unsupported SQL Operation\n\n" + error;
            
            case "UNSUPPORTED_QUERY":
                // Error already formatted with suggestions
                return "Unsupported Query Structure\n\n" + error;
            
            case "CONNECTION_ERROR":
                return "Database Connection Error\n\n" + error +
                       "\n\nPlease check your database connection and credentials.";
            
            case "DEPENDENCY_ERROR":
                return "Missing Dependency\n\n" + error +
                       "\n\nPlease ensure all required Python packages are installed.";
            
            case "SYNTAX_ERROR":
                return "SQL Syntax Error\n\n" + error +
                       "\n\nPlease check your SQL query syntax.";
            
            case "QRLEW_ERROR":
                return "Qrlew Processing Error\n\n" + error +
                       "\n\nThe query could not be processed for differential privacy.";
            
            case "VALIDATION_ERROR":
            case "CONFIG_ERROR":
            case "PROCESSING_ERROR":
                return error;
            
            default:
                return error;
        }
    }
}