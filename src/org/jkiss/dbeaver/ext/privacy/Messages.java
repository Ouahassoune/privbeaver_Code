package org.jkiss.dbeaver.ext.privacy;

import java.util.ResourceBundle;
import java.util.MissingResourceException;

public class Messages {
    
    private static final String BUNDLE_NAME = "org.jkiss.dbeaver.ext.privacy.messages";
    private static ResourceBundle RESOURCE_BUNDLE;
    
    static {
        try {
            RESOURCE_BUNDLE = ResourceBundle.getBundle(BUNDLE_NAME);
            System.out.println("Messages loaded successfully!");
        } catch (MissingResourceException e) {
            System.err.println("Could not load messages: " + e.getMessage());
            RESOURCE_BUNDLE = null;
        }
    }
    
    public static String getString(String key) {
        if (RESOURCE_BUNDLE == null) {
            return "***" + key + "***";
        }
        try {
            return RESOURCE_BUNDLE.getString(key);
        } catch (MissingResourceException e) {
            return "***" + key + "***";
        }
    }
    
    // Static fields that get values from bundle
    public static final String view_button_execute = getString("view.button.execute");
    public static final String tool_qrlew = getString("tool.qrlew");
    public static final String tool_dopsql = getString("tool.dopsql");
    public static final String tool_pganonymizer = getString("tool.pganonymizer");
    public static final String param_epsilon = getString("param.epsilon");
    public static final String param_delta = getString("param.delta");
    public static final String param_beta = getString("param.beta");
    public static final String param_noise_number_percentage = getString("param.noise_number_percentage");
    public static final String param_noise_varchar_percentage = getString("param.noise_varchar_percentage");
    public static final String desc_qrlew = getString("desc.qrlew");
    public static final String desc_dopsql = getString("desc.dopsql");
    public static final String desc_pganon = getString("desc.pganon");
    public static final String desc_pganon_requirement = getString("desc.pganon.requirement");
    public static final String view_info = getString("view.info");
    public static final String view_status_ready = getString("view.status.ready");
    public static final String view_status_executing = getString("view.status.executing");
    public static final String view_status_success = getString("view.status.success");
    public static final String view_status_failed = getString("view.status.failed");
    public static final String view_status_no_editor = getString("view.status.no_editor");
    public static final String view_status_empty_query = getString("view.status.empty_query");
    public static final String view_status_no_connection = getString("view.status.no_connection");
    public static final String view_status_tool_unavailable = getString("view.status.tool_unavailable");
    public static final String results_title = getString("results.title");
    public static final String results_info = getString("results.info");
    public static final String results_total = getString("results.total");
    public static final String results_button_copy = getString("results.button.copy");
    public static final String results_button_close = getString("results.button.close");
    public static final String results_copy_success = getString("results.copy.success");
    public static final String results_copy_title = getString("results.copy.title");
    public static final String error_title = getString("error.title");
    public static final String error_connection = getString("error.connection");
    public static final String error_unsupported_function = getString("error.unsupported_function");
    public static final String error_unsupported_operation = getString("error.unsupported_operation");
    public static final String error_unsupported_query = getString("error.unsupported_query");
    public static final String error_dependency = getString("error.dependency");
    public static final String error_syntax = getString("error.syntax");
    public static final String error_qrlew = getString("error.qrlew");
    public static final String error_processing = getString("error.processing");
    public static final String error_config = getString("error.config");
    public static final String warning_extension_not_installed = getString("warning.extension_not_installed");
    public static final String warning_extension_not_available = getString("warning.extension_not_available");
    public static final String python_initializing = getString("python.initializing");
    public static final String python_extracting = getString("python.extracting");
    public static final String python_installing = getString("python.installing");
    public static final String python_ready = getString("python.ready");
    public static final String python_failed = getString("python.failed");
    
    private Messages() {}
}