package org.jkiss.dbeaver.ext.privacy.ui;

import org.eclipse.osgi.util.NLS;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.CTabItem;
import org.eclipse.swt.events.SelectionAdapter;
import org.eclipse.swt.events.SelectionEvent;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.*;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.part.ViewPart;
import org.jkiss.dbeaver.ext.privacy.Messages;
import org.jkiss.dbeaver.ext.privacy.core.DatabaseConnectionProvider;
import org.jkiss.dbeaver.ext.privacy.core.ResultTableRenderer;
import org.jkiss.dbeaver.ext.privacy.tools.*;
import org.jkiss.dbeaver.ui.editors.sql.SQLEditor;

import java.util.HashMap;
import java.util.Map;

public class PrivacyQueryView extends ViewPart {
    
    public static final String VIEW_ID = "org.jkiss.dbeaver.ext.privacy.view";
    
    // DBeaver blue color (RGB: 47, 101, 202)
    private static final int DBEAVER_BLUE_R = 47;
    private static final int DBEAVER_BLUE_G = 101;
    private static final int DBEAVER_BLUE_B = 202;
    
    private CTabFolder tabFolder;
    private Button executeButton;
    private Label statusLabel;
    private ProgressBar progressBar;
    
    // Qrlew controls
    private Scale qrlewEpsilonScale;
    private Label qrlewEpsilonValue;
    private Scale qrlewDeltaScale;
    private Label qrlewDeltaValue;
    
    // DOP-SQL controls
    private Scale dopsqlEpsilonScale;
    private Label dopsqlEpsilonValue;
    private Scale dopsqlBetaScale;
    private Label dopsqlBetaValue;
    
    // PG Anonymizer controls
    private Scale pgAnonNoiseScale;
    private Label pgAnonNoiseValue;
    
    // PG Anonymizer controls
    private Scale pgAnonVarcharScale;
    private Label pgAnonVarcharValue;
    
    private Color dbeaverBlue;
    private Font boldFont;  
    
    @Override
    public void createPartControl(Composite parent) {
        // Create DBeaver blue color
        Display display = parent.getDisplay();
        dbeaverBlue = new Color(display, DBEAVER_BLUE_R, DBEAVER_BLUE_G, DBEAVER_BLUE_B);
        
        Composite container = new Composite(parent, SWT.NONE);
        container.setLayout(new GridLayout(1, false));
        
        createInfoLabel(container);
        createToolTabs(container);
        createProgressBar(container);
        createExecuteButton(container);
        createStatusLabel(container);
    }
    
    @Override
    public void dispose() {
        // Dispose custom font
        if (boldFont != null && !boldFont.isDisposed()) {
            boldFont.dispose();
        }
        
        // Dispose custom color
        if (dbeaverBlue != null && !dbeaverBlue.isDisposed()) {
            dbeaverBlue.dispose();
        }
        
        super.dispose();
    }
    
    private void createInfoLabel(Composite parent) {
        Label infoLabel = new Label(parent, SWT.WRAP);
        infoLabel.setText(Messages.view_info);
        infoLabel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
    }
    
    private void createToolTabs(Composite parent) {
        tabFolder = new CTabFolder(parent, SWT.BORDER);
        tabFolder.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        tabFolder.setSimple(false);
        
        // Set selected tab foreground color to blue
        tabFolder.setSelectionForeground(dbeaverBlue);
        
        // Optional: Set a light blue background for selected tab
        // Color lightBlue = new Color(parent.getDisplay(), 240, 245, 255);
        // tabFolder.setSelectionBackground(lightBlue);
        
        createQrlewTab();
        createDOPSQLTab();
        createPGAnonymizerTab();
        
        tabFolder.setSelection(0);
        
        // Apply initial styling
        updateTabStyling();
        
        // Update styling when tab selection changes
        tabFolder.addSelectionListener(new SelectionAdapter() {
            @Override
            public void widgetSelected(SelectionEvent e) {
                updateTabStyling();
            }
        });
    }
    
    /**
     * Update tab styling - make selected tab bold and blue, others normal
     */
    private void updateTabStyling() {
        // Create bold font if not already created
        if (boldFont == null) {
            FontData[] fontData = tabFolder.getFont().getFontData();
            for (FontData fd : fontData) {
                fd.setStyle(SWT.BOLD);
            }
            boldFont = new Font(tabFolder.getDisplay(), fontData);
        }
        
        // Get currently selected tab
        CTabItem selectedItem = tabFolder.getSelection();
        
        // Update all tabs
        for (CTabItem item : tabFolder.getItems()) {
            if (item == selectedItem) {
                // Selected tab: bold font and blue color
                item.setFont(boldFont);
                item.setForeground(dbeaverBlue);
            } else {
                // Unselected tabs: normal font and default color
                item.setFont(tabFolder.getFont());
                item.setForeground(null);  // Reset to default color
            }
        }
    }
    
    private void createQrlewTab() {
        CTabItem item = new CTabItem(tabFolder, SWT.NONE);
        item.setText(Messages.tool_qrlew);
        
        Composite composite = new Composite(tabFolder, SWT.NONE);
        composite.setLayout(new GridLayout(2, false));
        
        // Epsilon
        Label epsilonLabel = new Label(composite, SWT.NONE);
        epsilonLabel.setText(Messages.param_epsilon);
        epsilonLabel.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false));
        
        qrlewEpsilonValue = new Label(composite, SWT.NONE);
        qrlewEpsilonValue.setText("1.0");
        qrlewEpsilonValue.setLayoutData(new GridData(SWT.RIGHT, SWT.CENTER, false, false));
        
        qrlewEpsilonScale = new Scale(composite, SWT.HORIZONTAL);
        qrlewEpsilonScale.setMinimum(1);
        qrlewEpsilonScale.setMaximum(100);
        qrlewEpsilonScale.setSelection(10);
        qrlewEpsilonScale.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
        qrlewEpsilonScale.addListener(SWT.Selection, e -> {
            double value = qrlewEpsilonScale.getSelection() / 10.0;
            qrlewEpsilonValue.setText(String.format("%.1f", value));
        });
        
        // Spacing
        Label spacer1 = new Label(composite, SWT.NONE);
        spacer1.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
        
        // Delta
        Label deltaLabel = new Label(composite, SWT.NONE);
        deltaLabel.setText(Messages.param_delta);
        deltaLabel.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false));
        
        qrlewDeltaValue = new Label(composite, SWT.NONE);
        qrlewDeltaValue.setText("1e-10");
        qrlewDeltaValue.setLayoutData(new GridData(SWT.RIGHT, SWT.CENTER, false, false));
        
        qrlewDeltaScale = new Scale(composite, SWT.HORIZONTAL);
        qrlewDeltaScale.setMinimum(5);
        qrlewDeltaScale.setMaximum(15);
        qrlewDeltaScale.setSelection(10);
        qrlewDeltaScale.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
        qrlewDeltaScale.addListener(SWT.Selection, e -> {
            int exp = qrlewDeltaScale.getSelection();
            qrlewDeltaValue.setText("1e-" + exp);
        });
        
        item.setControl(composite);
    }
    
    private void createDOPSQLTab() {
        CTabItem item = new CTabItem(tabFolder, SWT.NONE);
        item.setText(Messages.tool_dopsql);
        
        Composite composite = new Composite(tabFolder, SWT.NONE);
        composite.setLayout(new GridLayout(2, false));
        
        // Epsilon
        Label epsilonLabel = new Label(composite, SWT.NONE);
        epsilonLabel.setText(Messages.param_epsilon);
        epsilonLabel.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false));
        
        dopsqlEpsilonValue = new Label(composite, SWT.NONE);
        dopsqlEpsilonValue.setText("1.0");
        dopsqlEpsilonValue.setLayoutData(new GridData(SWT.RIGHT, SWT.CENTER, false, false));
        
        dopsqlEpsilonScale = new Scale(composite, SWT.HORIZONTAL);
        dopsqlEpsilonScale.setMinimum(1);
        dopsqlEpsilonScale.setMaximum(100);
        dopsqlEpsilonScale.setSelection(10);
        dopsqlEpsilonScale.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
        dopsqlEpsilonScale.addListener(SWT.Selection, e -> {
            double value = dopsqlEpsilonScale.getSelection() / 10.0;
            dopsqlEpsilonValue.setText(String.format("%.1f", value));
        });
        
        // Spacing
        Label spacer1 = new Label(composite, SWT.NONE);
        spacer1.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
        
        // Beta
        Label betaLabel = new Label(composite, SWT.NONE);
        betaLabel.setText(Messages.param_beta);
        betaLabel.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false));
        
        dopsqlBetaValue = new Label(composite, SWT.NONE);
        dopsqlBetaValue.setText("0.5");
        dopsqlBetaValue.setLayoutData(new GridData(SWT.RIGHT, SWT.CENTER, false, false));
        
        dopsqlBetaScale = new Scale(composite, SWT.HORIZONTAL);
        dopsqlBetaScale.setMinimum(1);
        dopsqlBetaScale.setMaximum(20);
        dopsqlBetaScale.setSelection(5);
        dopsqlBetaScale.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
        dopsqlBetaScale.addListener(SWT.Selection, e -> {
            double value = dopsqlBetaScale.getSelection() / 10.0;
            dopsqlBetaValue.setText(String.format("%.1f", value));
        });
        
        item.setControl(composite);
    }
    
   private void createPGAnonymizerTab() {
    CTabItem item = new CTabItem(tabFolder, SWT.NONE);
    item.setText(Messages.tool_pganonymizer);
    
    Composite composite = new Composite(tabFolder, SWT.NONE);
    composite.setLayout(new GridLayout(2, false));
    
    // ========== NUMERIC NOISE NUMBER PERCENTAGE ==========
    Label noiseLabel = new Label(composite, SWT.NONE);
    noiseLabel.setText(Messages.param_noise_number_percentage);
    noiseLabel.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false));
    
    pgAnonNoiseValue = new Label(composite, SWT.NONE);
    pgAnonNoiseValue.setText("25%");
    pgAnonNoiseValue.setLayoutData(new GridData(SWT.RIGHT, SWT.CENTER, false, false));
    
    pgAnonNoiseScale = new Scale(composite, SWT.HORIZONTAL);
    pgAnonNoiseScale.setMinimum(0);
    pgAnonNoiseScale.setMaximum(100);
    pgAnonNoiseScale.setSelection(25);
    pgAnonNoiseScale.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
    pgAnonNoiseScale.addListener(SWT.Selection, e -> {
        int value = pgAnonNoiseScale.getSelection();
        pgAnonNoiseValue.setText(value + "%");
    });
    
    // Spacer
    Label spacer1 = new Label(composite, SWT.NONE);
    GridData spacerData1 = new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1);
    spacerData1.heightHint = 15;
    spacer1.setLayoutData(spacerData1);
    
    // ========== VARCHAR MASK PERCENTAGE ==========
    Label varcharLabel = new Label(composite, SWT.NONE);
    varcharLabel.setText(Messages.param_noise_varchar_percentage);
    varcharLabel.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false));
    
    pgAnonVarcharValue = new Label(composite, SWT.NONE);
    pgAnonVarcharValue.setText("50%");
    pgAnonVarcharValue.setLayoutData(new GridData(SWT.RIGHT, SWT.CENTER, false, false));
    
    pgAnonVarcharScale = new Scale(composite, SWT.HORIZONTAL);
    pgAnonVarcharScale.setMinimum(0);
    pgAnonVarcharScale.setMaximum(100);
    pgAnonVarcharScale.setSelection(50);
    pgAnonVarcharScale.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
    pgAnonVarcharScale.addListener(SWT.Selection, e -> {
        int value = pgAnonVarcharScale.getSelection();
        pgAnonVarcharValue.setText(value + "%");
    });
    
    // Spacer
    Label spacer2 = new Label(composite, SWT.NONE);
    GridData spacerData2 = new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1);
    spacerData2.heightHint = 15;
    spacer2.setLayoutData(spacerData2);
    
    item.setControl(composite);
}

    private void createProgressBar(Composite parent) {
        progressBar = new ProgressBar(parent, SWT.HORIZONTAL | SWT.INDETERMINATE);
        progressBar.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        progressBar.setVisible(false);
    }
    
    private void createExecuteButton(Composite parent) {
        executeButton = new Button(parent, SWT.PUSH);
        executeButton.setText(Messages.view_button_execute);
        executeButton.setBackground(dbeaverBlue);
        GridData buttonData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        buttonData.heightHint = 30;
        executeButton.setLayoutData(buttonData);
        
        executeButton.addListener(SWT.Selection, e -> executeQuery());
    }
    
    private void createStatusLabel(Composite parent) {
        statusLabel = new Label(parent, SWT.NONE);
        statusLabel.setText(Messages.view_status_ready);
        statusLabel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
    }
    
    private void executeQuery() {
        try {
            IEditorPart editor = PlatformUI.getWorkbench()
                .getActiveWorkbenchWindow()
                .getActivePage()
                .getActiveEditor();
            
            if (!(editor instanceof SQLEditor)) {
                setStatus(Messages.view_status_no_editor);
                return;
            }
            
            SQLEditor sqlEditor = (SQLEditor) editor;
            String query = sqlEditor.getDocument().get();
            
            if (query == null || query.trim().isEmpty()) {
                setStatus(Messages.view_status_empty_query);
                return;
            }
            
            // Get selected tool and parameters
            int selectedTab = tabFolder.getSelectionIndex();
            String toolName;
            Map<String, Object> parameters = new HashMap<>();
            
            switch (selectedTab) {
                case 0: // Qrlew
                    toolName = "qrlew";
                    double epsilon = qrlewEpsilonScale.getSelection() / 10.0;
                    int deltaExp = qrlewDeltaScale.getSelection();
                    double delta = Math.pow(10, -deltaExp);
                    parameters.put("epsilon", epsilon);
                    parameters.put("delta", delta);
                    break;
                    
                case 1: // DOP-SQL
                    toolName = "dopsql";
                    epsilon = dopsqlEpsilonScale.getSelection() / 10.0;
                    double beta = dopsqlBetaScale.getSelection() / 10.0;
                    parameters.put("epsilon", epsilon);
                    parameters.put("beta", beta);
                    break;
                    
                case 2: // PG Anonymizer
                    toolName = "pganon";
                    double noisyPercentage = pgAnonNoiseScale.getSelection();
                    double varcharMaskPercentage = pgAnonVarcharScale.getSelection();
                    parameters.put("noisyPercentage", noisyPercentage);
                    parameters.put("varcharMaskPercentage", varcharMaskPercentage);
                    break;
                    
                default:
                    setStatus(Messages.view_status_tool_unavailable);
                    return;
            }
            
            DatabaseConnectionProvider.ConnectionInfo connection = 
                DatabaseConnectionProvider.getActiveConnection();
            
            if (connection == null) {
                setStatus(Messages.view_status_no_connection);
                return;
            }
            
            // Start execution with progress
            setExecuting(true);
            String statusMsg = NLS.bind(Messages.view_status_executing, toolName.toUpperCase());
            setStatus(statusMsg);
            
            PrivacyTool tool = createTool(toolName);
            
            if (tool == null || !tool.isAvailable()) {
                setExecuting(false);
                setStatus(Messages.view_status_tool_unavailable);
                return;
            }
            
            tool.execute(query, parameters, connection).thenAccept(result -> {
                getSite().getShell().getDisplay().asyncExec(() -> {
                    setExecuting(false);
                    
                    if (result.isSuccess()) {
                        ResultTableRenderer.displayResults(
                            getSite().getShell(),
                            sqlEditor,
                            result.getRows(),
                            result.getColumns()
                        );
                        String successMsg = NLS.bind(Messages.view_status_success, result.getRows().size());
                        setStatus(successMsg);
                    } else {
                        setStatus(Messages.view_status_failed);
                    }
                });
            }).exceptionally(ex -> {
                getSite().getShell().getDisplay().asyncExec(() -> {
                    setExecuting(false);
                    setStatus(Messages.view_status_failed);
                });
                return null;
            });
            
        } catch (Exception e) {
            setExecuting(false);
            setStatus("Error: " + e.getMessage());
        }
    }
    
    private void setExecuting(boolean executing) {
        if (!executeButton.isDisposed()) {
            executeButton.setEnabled(!executing);
        }
        if (!progressBar.isDisposed()) {
            progressBar.setVisible(executing);
        }
    }
    
    private PrivacyTool createTool(String name) {
        switch (name.toLowerCase()) {
            case "qrlew":
                return new QrlewTool();
            case "dopsql":
                return new DOPSQLTool();
            case "pganon":
                return new PGAnonymizerTool();
            default:
                return null;
        }
    }
    
    private void setStatus(String message) {
        if (!statusLabel.isDisposed()) {
            statusLabel.setText(message);
            statusLabel.getParent().layout();
        }
    }
    
    @Override
    public void setFocus() {
        tabFolder.setFocus();
    }
}
