package org.jkiss.dbeaver.ext.privacy;

import org.eclipse.ui.plugin.AbstractUIPlugin;
import org.jkiss.dbeaver.ext.privacy.python.EmbeddedPythonManager;
import org.osgi.framework.BundleContext;

public class PrivacyPlugin extends AbstractUIPlugin {
    
    public static final String PLUGIN_ID = "org.jkiss.dbeaver.ext.privacy";
    private static PrivacyPlugin plugin;
    private EmbeddedPythonManager pythonManager;
    
    @Override
    public void start(BundleContext context) throws Exception {
        super.start(context);
        plugin = this;
        pythonManager = new EmbeddedPythonManager();
        pythonManager.initializeAsync();
    }
    
    @Override
    public void stop(BundleContext context) throws Exception {
        if (pythonManager != null) {
            pythonManager.cleanup();
        }
        plugin = null;
        super.stop(context);
    }
    
    public static PrivacyPlugin getDefault() {
        return plugin;
    }
    
    public EmbeddedPythonManager getPythonManager() {
        return pythonManager;
    }
}