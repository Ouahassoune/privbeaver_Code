package org.jkiss.dbeaver.ext.privacy.ui;

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.handlers.HandlerUtil;

public class PrivacyQueryHandler extends AbstractHandler {
    
    @Override
    public Object execute(ExecutionEvent event) {
        try {
            IWorkbenchWindow window = HandlerUtil.getActiveWorkbenchWindow(event);
            IWorkbenchPage page = window.getActivePage();
            
            // Show the Privacy Query view
            page.showView(PrivacyQueryView.VIEW_ID);
            
        } catch (Exception e) {
            e.printStackTrace();
        }
        
        return null;
    }
}