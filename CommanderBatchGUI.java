import javax.swing.BorderFactory;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JScrollBar;
import javax.swing.JSeparator;
import javax.swing.JSplitPane;
import javax.swing.SwingConstants;
import javax.swing.JSpinner;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.UIManager;
import javax.swing.WindowConstants;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import javax.swing.border.TitledBorder;
import javax.swing.plaf.FontUIResource;
import javax.swing.plaf.basic.BasicButtonUI;
import javax.swing.plaf.basic.BasicProgressBarUI;
import javax.swing.plaf.basic.BasicScrollBarUI;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.DefaultTableCellRenderer;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.TreeSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Swing-Oberfläche für CommanderBatch.
 *
 * Einrichtung:
 *   1. Im gewählten Ordner muss NeoForge.exe liegen.
 *   2. Die GUI kopiert CommanderBatch.java aus ihrem eigenen Ordner
 *      in das NeoForge-Hauptverzeichnis.
 *   3. Dort wird CommanderBatch.java gegen app/* und res/languages
 *      kompiliert.
 *   4. Erst nach erfolgreicher Prüfung werden die Simulationsfelder
 *      und der Start-Button freigeschaltet.
 *
 * Danach startet die GUI CommanderBatch als separaten Java-Prozess
 * und liest dessen JSONL-Ereignisse aus stdout.
 */
public class CommanderBatchGUI extends JFrame {

    private static final long serialVersionUID = 1L;

    private static final String APP_TITLE = "Commander Batch – Deck Testing";
    private static final String SETTINGS_DIR_NAME = "CommanderBatchGUI";
    private static final String SETTINGS_FILE_NAME = "settings.properties";

    // Einheitliche Dark-Palette für die gesamte Oberfläche.
    private static final Color COLOR_BACKGROUND = new Color(12, 17, 27);
    private static final Color COLOR_PANEL = new Color(20, 28, 42);
    private static final Color COLOR_PANEL_ALT = new Color(27, 38, 56);
    private static final Color COLOR_INPUT = new Color(13, 21, 34);
    private static final Color COLOR_BORDER = new Color(43, 57, 78);
    private static final Color COLOR_TEXT = new Color(232, 238, 248);
    private static final Color COLOR_MUTED = new Color(145, 159, 180);
    private static final Color COLOR_ACCENT = new Color(105, 145, 255);
    private static final Color COLOR_ACCENT_HOVER = new Color(127, 163, 255);
    private static final Color COLOR_SUCCESS = new Color(71, 202, 151);
    private static final Color COLOR_WARNING = new Color(242, 188, 91);
    private static final Color COLOR_DANGER = new Color(242, 116, 126);
    private static final Color COLOR_SELECTION = new Color(43, 67, 105);

    private static final Pattern JSON_FIELD_PATTERN = Pattern.compile(
        "\\\"((?:\\\\.|[^\\\"\\\\])*)\\\"\\s*:\\s*("
            + "\\\"(?:\\\\.|[^\\\"\\\\])*\\\""
            + "|true|false|null|-?\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?)"
    );

    private final JTextField forgePathField = new JTextField();
    private final JLabel forgeStatusLabel = new JLabel("Bitte NeoForge-Hauptverzeichnis auswählen und prüfen");

    private final JComboBox<String> ownDeckCombo = new JComboBox<>();
    private final JComboBox<String> opponentDeckCombo = new JComboBox<>();
    private final JButton reloadDecksButton = new JButton("↻  Commander-Decks neu laden");

    private final List<String> commanderDeckNames = new ArrayList<>();
    private String preferredOwnDeck = "Indest";
    private String preferredOpponentDeck = "Pyhrexia (Stocking) (10)";
    private final JSpinner matchCountSpinner = new JSpinner(new SpinnerNumberModel(12, 1, 10000, 1));
    private final JSpinner timeoutSpinner = new JSpinner(new SpinnerNumberModel(900, 1, 86400, 30));
    private final JTextField ownAiField = new JTextField("Decktesting AI Player");
    private final JSpinner workerSpinner = new JSpinner(new SpinnerNumberModel(12, 1, 256, 1));
    private final JTextField opponentAiField = new JTextField("Phyrexia Opponent AI");

    private final JButton browseButton = new JButton("Durchsuchen…");
    private final JButton validateButton = new JButton("Installation prüfen");
    private final JButton startButton = new JButton("▶  Simulation starten");
    private final JButton cancelButton = new JButton("■  Abbrechen");
    private final JButton openResultButton = new JButton("Letzten Lauf öffnen");
    private final JButton openResultsRootButton = new JButton("Alle Ergebnisse");

    private final JLabel statusLabel = new JLabel("Bereit");
    private final JLabel progressCountLabel = new JLabel("0 / 0 Matches abgeschlossen");
    private final JLabel activityLabel = new JLabel("Wartend: 0  ·  Laufend: 0");
    private final JLabel resultFolderLabel = new JLabel("Noch kein Ergebnisordner");
    private final JProgressBar progressBar = new JProgressBar(0, 1000);

    private final DefaultTableModel matchTableModel = new DefaultTableModel(
        new Object[]{"Match", "Status", "PID", "Sieger", "Züge", "Dauer"}, 0
    ) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };
    private final JTable matchTable = new JTable(matchTableModel);
    private final JTextArea eventLogArea = new JTextArea();

    private final Map<Integer, Integer> matchRows = new LinkedHashMap<>();
    private final AtomicBoolean cancelRequested = new AtomicBoolean(false);

    private volatile Process activeProcess;
    private volatile SwingWorker<Integer, Void> runWorker;
    private volatile SwingWorker<ValidationResult, Void> validationWorker;
    private volatile boolean batchRunning = false;
    private volatile boolean validationInProgress = false;
    private volatile boolean closeWhenStopped = false;
    private final AtomicBoolean cleanupInProgress = new AtomicBoolean(false);

    private Path forgeDirectory;
    private Path resultDirectory;
    private Path summaryFile;
    private Path settingsFile;
    private String lastCompileMessage = "";
    private boolean forgeReady = false;
    private volatile boolean batchCompletedEventReceived = false;
    private volatile boolean batchFailedEventReceived = false;

    public CommanderBatchGUI() {
        super(APP_TITLE);
        buildUi();
        ownDeckCombo.setEditable(false);
        opponentDeckCombo.setEditable(false);
        ownDeckCombo.setMaximumRowCount(24);
        opponentDeckCombo.setMaximumRowCount(24);
        loadSettings();
        applyWindowDefaults();
        attachActions();
        updateButtons();

        setVisible(true);

        if (forgeDirectory == null) {
            SwingUtilities.invokeLater(this::chooseForgeDirectory);
        } else {
            validateDirectoryAsync(false);
        }
    }

    private static void configureLookAndFeel() {
        try {
            for (UIManager.LookAndFeelInfo info : UIManager.getInstalledLookAndFeels()) {
                if ("Nimbus".equals(info.getName())) {
                    UIManager.setLookAndFeel(info.getClassName());
                    break;
                }
            }
        } catch (Exception ignored) {
            // Fallback auf das installierte Look-and-Feel; die Komponenten
            // erhalten ihre Farben zusätzlich explizit.
        }

        FontUIResource font = new FontUIResource("Segoe UI", Font.PLAIN, 13);
        UIManager.put("defaultFont", font);
        UIManager.put("control", COLOR_BACKGROUND);
        UIManager.put("info", COLOR_PANEL_ALT);
        UIManager.put("nimbusBase", new Color(32, 45, 65));
        UIManager.put("nimbusBlueGrey", COLOR_PANEL_ALT);
        UIManager.put("nimbusLightBackground", COLOR_INPUT);
        UIManager.put("text", COLOR_TEXT);
        UIManager.put("Panel.background", COLOR_BACKGROUND);
        UIManager.put("Label.foreground", COLOR_TEXT);
        UIManager.put("Button.background", COLOR_PANEL_ALT);
        UIManager.put("Button.foreground", COLOR_TEXT);
        UIManager.put("TextField.background", COLOR_INPUT);
        UIManager.put("TextField.foreground", COLOR_TEXT);
        UIManager.put("ComboBox.background", COLOR_INPUT);
        UIManager.put("ComboBox.foreground", COLOR_TEXT);
        UIManager.put("Spinner.background", COLOR_INPUT);
        UIManager.put("Table.background", COLOR_PANEL);
        UIManager.put("Table.foreground", COLOR_TEXT);
        UIManager.put("Table.selectionBackground", COLOR_SELECTION);
        UIManager.put("Table.selectionForeground", COLOR_TEXT);
        UIManager.put("TableHeader.background", COLOR_PANEL_ALT);
        UIManager.put("TableHeader.foreground", COLOR_TEXT);
        UIManager.put("ScrollPane.background", COLOR_PANEL);
        UIManager.put("OptionPane.background", COLOR_PANEL);
        UIManager.put("OptionPane.messageForeground", COLOR_TEXT);
        UIManager.put("ToolTip.background", COLOR_PANEL_ALT);
        UIManager.put("ToolTip.foreground", COLOR_TEXT);
        UIManager.put("FileChooser.background", COLOR_PANEL);
        UIManager.put("FileChooser.foreground", COLOR_TEXT);
        UIManager.put("FileChooser.listViewBackground", COLOR_INPUT);
        UIManager.put("FileChooser.listViewForeground", COLOR_TEXT);
        UIManager.put("FileChooser.readOnly", Boolean.TRUE);
        UIManager.put("SplitPane.background", COLOR_BACKGROUND);
        UIManager.put("SplitPaneDivider.gripColor", COLOR_BORDER);
    }

    private void buildUi() {
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);

        JPanel root = new JPanel(new BorderLayout(0, 16));
        root.setBackground(COLOR_BACKGROUND);
        root.setBorder(new EmptyBorder(20, 22, 18, 22));
        setContentPane(root);

        root.add(buildHeader(), BorderLayout.NORTH);
        root.add(buildMainContent(), BorderLayout.CENTER);
        root.add(buildFooter(), BorderLayout.SOUTH);

        progressBar.setMinimum(0);
        progressBar.setMaximum(1000);
        progressBar.setValue(0);
        progressBar.setStringPainted(true);
        progressBar.setString("0 %");
        progressBar.setPreferredSize(new Dimension(200, 18));

        matchTable.setRowHeight(31);
        matchTable.setFillsViewportHeight(true);
        matchTable.setShowVerticalLines(false);
        matchTable.setShowHorizontalLines(true);
        matchTable.setIntercellSpacing(new Dimension(0, 1));
        matchTable.getTableHeader().setReorderingAllowed(false);
        matchTable.getTableHeader().setPreferredSize(new Dimension(0, 36));
        matchTable.getColumnModel().getColumn(0).setPreferredWidth(58);
        matchTable.getColumnModel().getColumn(1).setPreferredWidth(130);
        matchTable.getColumnModel().getColumn(2).setPreferredWidth(85);
        matchTable.getColumnModel().getColumn(3).setPreferredWidth(185);
        matchTable.getColumnModel().getColumn(4).setPreferredWidth(60);
        matchTable.getColumnModel().getColumn(5).setPreferredWidth(80);

        eventLogArea.setEditable(false);
        eventLogArea.setFont(new Font("Consolas", Font.PLAIN, 12));
        eventLogArea.setLineWrap(true);
        eventLogArea.setWrapStyleWord(true);
        eventLogArea.setRows(5);

        applyComponentTheme();
    }

    private JPanel buildHeader() {
        JPanel panel = new JPanel(new BorderLayout(16, 0));
        panel.setOpaque(false);
        panel.setBorder(new EmptyBorder(2, 2, 2, 2));

        JLabel title = new JLabel("Commander Batch");
        title.setFont(new Font("Segoe UI", Font.BOLD, 28));
        title.setForeground(COLOR_TEXT);

        JLabel subtitle = new JLabel(
            "Automatisierte Commander-Simulationen · Decktests gegen KI"
        );
        subtitle.setFont(new Font("Segoe UI", Font.PLAIN, 13));
        subtitle.setForeground(COLOR_MUTED);

        JPanel text = new JPanel(new BorderLayout(0, 4));
        text.setOpaque(false);
        text.add(title, BorderLayout.NORTH);
        text.add(subtitle, BorderLayout.SOUTH);
        panel.add(text, BorderLayout.WEST);

        JLabel badge = new JLabel("LOCAL SIMULATION WORKSPACE");
        badge.setFont(new Font("Segoe UI", Font.BOLD, 10));
        badge.setForeground(COLOR_ACCENT);
        badge.setBorder(BorderFactory.createCompoundBorder(
            new LineBorder(COLOR_BORDER, 1, true),
            new EmptyBorder(8, 12, 8, 12)
        ));
        panel.add(badge, BorderLayout.EAST);

        return panel;
    }

    private JPanel buildMainContent() {
        JPanel content = new JPanel(new BorderLayout(0, 12));
        content.setOpaque(false);
        content.add(buildPathPanel(), BorderLayout.NORTH);

        JPanel resultsColumn = new JPanel(new BorderLayout(0, 12));
        resultsColumn.setOpaque(false);
        resultsColumn.add(buildProgressPanel(), BorderLayout.NORTH);
        resultsColumn.add(buildMatchesPanel(), BorderLayout.CENTER);
        resultsColumn.add(buildEventLogPanel(), BorderLayout.SOUTH);

        JScrollPane configurationScroll = new JScrollPane(buildConfigurationPanel());
        configurationScroll.setBorder(null);
        configurationScroll.setOpaque(false);
        configurationScroll.getViewport().setBackground(COLOR_BACKGROUND);
        configurationScroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        configurationScroll.getVerticalScrollBar().setUnitIncrement(18);
        styleScrollPane(configurationScroll);
        configurationScroll.setPreferredSize(new Dimension(430, 600));

        JSplitPane split = new JSplitPane(
            JSplitPane.HORIZONTAL_SPLIT,
            configurationScroll,
            resultsColumn
        );
        split.setBorder(null);
        split.setOpaque(false);
        split.setBackground(COLOR_BACKGROUND);
        split.setDividerSize(10);
        split.setDividerLocation(430);
        split.setResizeWeight(0.34);
        split.setContinuousLayout(true);

        content.add(split, BorderLayout.CENTER);
        return content;
    }

    private JPanel buildPathPanel() {
        JPanel panel = createCardPanel("NEOFORGE-INSTALLATION");
        GridBagConstraints c = baseConstraints();

        forgePathField.setEditable(false);
        forgePathField.setToolTipText("NeoForge-Hauptverzeichnis mit NeoForge.exe, app und res\\languages");

        c.gridx = 0;
        c.gridy = 0;
        c.weightx = 1;
        c.insets = new Insets(3, 5, 5, 8);
        panel.add(forgePathField, c);

        c.gridx = 1;
        c.weightx = 0;
        c.insets = new Insets(3, 0, 5, 5);
        panel.add(browseButton, c);

        c.gridx = 0;
        c.gridy = 1;
        c.weightx = 1;
        c.insets = new Insets(3, 5, 3, 8);
        forgeStatusLabel.setForeground(COLOR_MUTED);
        panel.add(forgeStatusLabel, c);

        c.gridx = 1;
        c.weightx = 0;
        c.insets = new Insets(3, 0, 3, 5);
        panel.add(validateButton, c);

        return panel;
    }

    private JPanel buildConfigurationPanel() {
        JPanel panel = createCardPanel("SIMULATION KONFIGURIEREN");
        panel.setPreferredSize(new Dimension(410, 640));

        GridBagConstraints c = baseConstraints();
        c.weightx = 1;
        c.gridwidth = 2;
        c.insets = new Insets(6, 6, 8, 6);

        int row = 0;
        addSectionLabel(panel, c, row++, "COMMANDER-DECKS");
        row = addStackedField(panel, c, row, "Eigenes Testdeck", ownDeckCombo,
            "Commander-Deck, das optimiert und getestet werden soll.");
        row = addStackedField(panel, c, row, "Gegnerdeck", opponentDeckCombo,
            "Commander-Deck, gegen das die Simulation spielt.");

        JSeparator separator = new JSeparator(SwingConstants.HORIZONTAL);
        separator.setForeground(COLOR_BORDER);
        separator.setBackground(COLOR_BORDER);
        c.gridx = 0;
        c.gridy = row++;
        c.gridwidth = 2;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.insets = new Insets(8, 6, 8, 6);
        panel.add(separator, c);

        addSectionLabel(panel, c, row++, "SIMULATIONSEINSTELLUNGEN");
        addPairedFields(panel, c, row,
            "Anzahl Matches", matchCountSpinner,
            "Timeout pro Match (Sek.)", timeoutSpinner,
            "Gesamtzahl der Simulationen.",
            "Maximale Spielzeit, die NeoForge pro Match erhält.");
        row += 2;

        row = addStackedField(panel, c, row, "Name der Test-AI", ownAiField,
            "Anzeigename der AI, die das eigene Deck spielt.");
        row = addStackedField(panel, c, row, "Name der Gegner-AI", opponentAiField,
            "Anzeigename der AI, die das Gegnerdeck spielt.");

        addSectionLabel(panel, c, row++, "AUSLASTUNG");
        addStackedField(panel, c, row, "Parallele Worker", workerSpinner,
            "Anzahl gleichzeitig laufender Java-Simulationen. Die Zahl sollte zur CPU- und RAM-Leistung passen.");
        row += 2;

        c.gridx = 0;
        c.gridy = row++;
        c.gridwidth = 2;
        c.weightx = 1;
        c.insets = new Insets(8, 6, 4, 6);
        reloadDecksButton.setText("Commander-Decks neu laden");
        panel.add(reloadDecksButton, c);

        JLabel hint = new JLabel(
            "<html>Jeder Worker startet eine eigene Java-Instanz.<br>"
                + "Die Workerzahl wird auf die Matchanzahl begrenzt.</html>"
        );
        hint.setForeground(COLOR_MUTED);
        hint.setFont(new Font("Segoe UI", Font.PLAIN, 11));
        hint.setVerticalAlignment(SwingConstants.TOP);
        hint.setToolTipText(hint.getText());
        c.gridy = row;
        c.insets = new Insets(8, 7, 5, 7);
        panel.add(hint, c);

        return panel;
    }

    private void addSectionLabel(
        JPanel panel,
        GridBagConstraints c,
        int row,
        String text
    ) {
        JLabel label = new JLabel(text);
        label.setFont(new Font("Segoe UI", Font.BOLD, 10));
        label.setForeground(COLOR_ACCENT);
        c.gridx = 0;
        c.gridy = row;
        c.gridwidth = 2;
        c.weightx = 1;
        c.insets = new Insets(9, 7, 3, 7);
        panel.add(label, c);
    }

    private int addStackedField(
        JPanel panel,
        GridBagConstraints c,
        int row,
        String label,
        Component field,
        String tooltip
    ) {
        JLabel text = new JLabel(label);
        text.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        text.setForeground(COLOR_MUTED);
        text.setToolTipText(tooltip);

        c.gridx = 0;
        c.gridy = row++;
        c.gridwidth = 2;
        c.weightx = 1;
        c.insets = new Insets(4, 7, 2, 7);
        panel.add(text, c);

        if (field instanceof JComponent) {
            ((JComponent) field).setToolTipText(tooltip);
        }
        field.setPreferredSize(new Dimension(300, 36));
        c.gridx = 0;
        c.gridy = row++;
        c.gridwidth = 2;
        c.weightx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.insets = new Insets(0, 7, 5, 7);
        panel.add(field, c);
        return row;
    }

    private void addPairedFields(
        JPanel panel,
        GridBagConstraints c,
        int row,
        String leftLabel,
        Component leftField,
        String rightLabel,
        Component rightField,
        String leftTooltip,
        String rightTooltip
    ) {
        JLabel left = new JLabel(leftLabel);
        JLabel right = new JLabel(rightLabel);
        left.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        right.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        left.setForeground(COLOR_MUTED);
        right.setForeground(COLOR_MUTED);
        left.setToolTipText(leftTooltip);
        right.setToolTipText(rightTooltip);

        c.gridwidth = 1;
        c.weightx = 0.5;
        c.gridy = row;
        c.gridx = 0;
        c.insets = new Insets(4, 7, 2, 5);
        panel.add(left, c);
        c.gridx = 1;
        c.insets = new Insets(4, 5, 2, 7);
        panel.add(right, c);

        if (leftField instanceof JComponent) {
            ((JComponent) leftField).setToolTipText(leftTooltip);
        }
        if (rightField instanceof JComponent) {
            ((JComponent) rightField).setToolTipText(rightTooltip);
        }
        leftField.setPreferredSize(new Dimension(120, 36));
        rightField.setPreferredSize(new Dimension(120, 36));

        c.gridy = row + 1;
        c.gridx = 0;
        c.insets = new Insets(0, 7, 5, 5);
        panel.add(leftField, c);
        c.gridx = 1;
        c.insets = new Insets(0, 5, 5, 7);
        panel.add(rightField, c);
    }

    private JPanel buildProgressPanel() {
        JPanel panel = createCardPanel("BATCH-FORTSCHRITT");
        panel.setLayout(new BorderLayout(0, 10));

        JPanel line = new JPanel(new BorderLayout(10, 0));
        line.setOpaque(false);
        progressCountLabel.setFont(new Font("Segoe UI", Font.BOLD, 14));
        progressCountLabel.setForeground(COLOR_TEXT);
        line.add(progressCountLabel, BorderLayout.WEST);

        activityLabel.setForeground(COLOR_MUTED);
        activityLabel.setFont(new Font("Segoe UI", Font.PLAIN, 11));
        activityLabel.setHorizontalAlignment(SwingConstants.RIGHT);
        line.add(activityLabel, BorderLayout.EAST);

        panel.add(line, BorderLayout.NORTH);
        panel.add(progressBar, BorderLayout.CENTER);

        JPanel bottom = new JPanel(new BorderLayout(12, 0));
        bottom.setOpaque(false);
        statusLabel.setForeground(COLOR_MUTED);
        statusLabel.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        bottom.add(statusLabel, BorderLayout.WEST);

        resultFolderLabel.setForeground(COLOR_MUTED);
        resultFolderLabel.setFont(new Font("Segoe UI", Font.PLAIN, 11));
        resultFolderLabel.setHorizontalAlignment(SwingConstants.RIGHT);
        resultFolderLabel.setToolTipText("Pfad des aktuellen Ergebnisordners");
        bottom.add(resultFolderLabel, BorderLayout.CENTER);

        panel.add(bottom, BorderLayout.SOUTH);
        panel.setPreferredSize(new Dimension(600, 135));
        return panel;
    }

    private JPanel buildMatchesPanel() {
        JPanel panel = createCardPanel("MATCH-ÜBERSICHT");
        panel.setLayout(new BorderLayout());

        JScrollPane scroll = new JScrollPane(matchTable);
        scroll.setBorder(new LineBorder(COLOR_BORDER, 1, true));
        scroll.getViewport().setBackground(COLOR_PANEL);
        scroll.setBackground(COLOR_PANEL);
        scroll.setPreferredSize(new Dimension(640, 300));
        styleScrollPane(scroll);

        panel.add(scroll, BorderLayout.CENTER);
        return panel;
    }

    private JPanel buildEventLogPanel() {
        JPanel panel = createCardPanel("EREIGNISSE");
        panel.setLayout(new BorderLayout());

        JScrollPane scroll = new JScrollPane(eventLogArea);
        scroll.setBorder(new LineBorder(COLOR_BORDER, 1, true));
        scroll.getViewport().setBackground(COLOR_INPUT);
        scroll.setBackground(COLOR_INPUT);
        scroll.setPreferredSize(new Dimension(640, 125));
        styleScrollPane(scroll);

        panel.add(scroll, BorderLayout.CENTER);
        return panel;
    }

    private JPanel buildFooter() {
        JPanel panel = new JPanel(new BorderLayout(12, 0));
        panel.setOpaque(false);
        panel.setBorder(new EmptyBorder(3, 0, 0, 0));

        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        left.setOpaque(false);
        left.add(openResultButton);
        left.add(openResultsRootButton);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        right.setOpaque(false);
        right.add(cancelButton);
        right.add(startButton);

        panel.add(left, BorderLayout.WEST);
        panel.add(right, BorderLayout.EAST);
        return panel;
    }

    private JPanel createCardPanel(String title) {
        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBackground(COLOR_PANEL);
        TitledBorder titled = BorderFactory.createTitledBorder(
            new LineBorder(COLOR_BORDER, 1, true),
            title,
            TitledBorder.LEADING,
            TitledBorder.TOP,
            new Font("Segoe UI", Font.BOLD, 10),
            COLOR_MUTED
        );
        panel.setBorder(BorderFactory.createCompoundBorder(
            titled,
            new EmptyBorder(9, 9, 10, 9)
        ));
        return panel;
    }

    private GridBagConstraints baseConstraints() {
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(5, 5, 5, 5);
        c.anchor = GridBagConstraints.WEST;
        c.fill = GridBagConstraints.HORIZONTAL;
        return c;
    }

    private void applyComponentTheme() {
        styleTextField(forgePathField);
        styleTextField(ownAiField);
        styleTextField(opponentAiField);
        styleComboBox(ownDeckCombo);
        styleComboBox(opponentDeckCombo);
        styleSpinner(matchCountSpinner);
        styleSpinner(timeoutSpinner);
        styleSpinner(workerSpinner);

        styleButton(browseButton, COLOR_PANEL_ALT, COLOR_TEXT);
        styleButton(validateButton, COLOR_PANEL_ALT, COLOR_TEXT);
        styleButton(reloadDecksButton, COLOR_PANEL_ALT, COLOR_TEXT);
        styleButton(openResultButton, COLOR_PANEL_ALT, COLOR_TEXT);
        styleButton(openResultsRootButton, COLOR_PANEL_ALT, COLOR_TEXT);
        styleButton(cancelButton, new Color(66, 34, 43), new Color(255, 190, 195));
        styleButton(startButton, COLOR_ACCENT, Color.WHITE);
        startButton.setFont(new Font("Segoe UI", Font.BOLD, 13));

        progressBar.setUI(new BasicProgressBarUI());
        progressBar.setBackground(COLOR_INPUT);
        progressBar.setForeground(COLOR_ACCENT);
        progressBar.setBorder(new LineBorder(COLOR_BORDER, 1, true));
        progressBar.setStringPainted(true);
        progressBar.setFont(new Font("Segoe UI", Font.BOLD, 11));
        progressBar.setForeground(COLOR_ACCENT);

        matchTable.setBackground(COLOR_PANEL);
        matchTable.setForeground(COLOR_TEXT);
        matchTable.setGridColor(COLOR_BORDER);
        matchTable.setSelectionBackground(COLOR_SELECTION);
        matchTable.setSelectionForeground(Color.WHITE);
        matchTable.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        matchTable.setRowHeight(31);
        matchTable.setFillsViewportHeight(true);
        matchTable.getTableHeader().setBackground(COLOR_PANEL_ALT);
        matchTable.getTableHeader().setForeground(COLOR_TEXT);
        matchTable.getTableHeader().setFont(new Font("Segoe UI", Font.BOLD, 11));
        matchTable.getTableHeader().setBorder(new LineBorder(COLOR_BORDER, 1));
        matchTable.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
            private static final long serialVersionUID = 1L;

            @Override
            public Component getTableCellRendererComponent(
                JTable table, Object value, boolean selected,
                boolean focused, int row, int column
            ) {
                Component component = super.getTableCellRendererComponent(
                    table, value, selected, focused, row, column
                );
                setBorder(new EmptyBorder(0, 9, 0, 9));
                if (!selected) {
                    setBackground(row % 2 == 0 ? COLOR_PANEL : COLOR_PANEL_ALT);
                    setForeground(COLOR_TEXT);
                    if (column == 1 && value != null) {
                        String status = value.toString();
                        if (status.equals("Abgeschlossen") || status.equals("Läuft")) {
                            setForeground(COLOR_SUCCESS);
                        } else if (status.equals("Unvollständig") || status.equals("Startet")) {
                            setForeground(COLOR_WARNING);
                        } else if (status.contains("Fehl") || status.contains("Timeout")) {
                            setForeground(COLOR_DANGER);
                        }
                    }
                }
                if (column == 0 || column == 2 || column == 4 || column == 5) {
                    setHorizontalAlignment(SwingConstants.CENTER);
                } else {
                    setHorizontalAlignment(SwingConstants.LEFT);
                }
                return component;
            }
        });

        eventLogArea.setBackground(COLOR_INPUT);
        eventLogArea.setForeground(new Color(190, 204, 224));
        eventLogArea.setCaretColor(COLOR_ACCENT);
        eventLogArea.setSelectionColor(COLOR_SELECTION);
        eventLogArea.setSelectedTextColor(Color.WHITE);
        eventLogArea.setBorder(new EmptyBorder(9, 10, 9, 10));
        eventLogArea.setFont(new Font("Consolas", Font.PLAIN, 12));

        forgePathField.setForeground(COLOR_MUTED);
        forgeStatusLabel.setFont(new Font("Segoe UI", Font.PLAIN, 11));
        statusLabel.setForeground(COLOR_MUTED);
        progressCountLabel.setForeground(COLOR_TEXT);
        activityLabel.setForeground(COLOR_MUTED);
        resultFolderLabel.setForeground(COLOR_MUTED);

    }

    private void styleScrollPane(JScrollPane scroll) {
        scroll.setBackground(COLOR_PANEL);
        scroll.setOpaque(true);
        scroll.getViewport().setBackground(COLOR_PANEL);
        styleScrollBar(scroll.getVerticalScrollBar());
        styleScrollBar(scroll.getHorizontalScrollBar());
    }

    private void styleScrollBar(JScrollBar scrollBar) {
        scrollBar.setUI(new BasicScrollBarUI() {
            @Override
            protected void configureScrollBarColors() {
                thumbColor = COLOR_BORDER;
                thumbDarkShadowColor = COLOR_BORDER;
                thumbHighlightColor = COLOR_PANEL_ALT;
                thumbLightShadowColor = COLOR_PANEL_ALT;
                trackColor = COLOR_INPUT;
            }

            @Override
            protected JButton createDecreaseButton(int orientation) {
                return createScrollBarButton();
            }

            @Override
            protected JButton createIncreaseButton(int orientation) {
                return createScrollBarButton();
            }
        });
        scrollBar.setBackground(COLOR_INPUT);
        scrollBar.setForeground(COLOR_MUTED);
    }

    private JButton createScrollBarButton() {
        JButton button = new JButton();
        button.setPreferredSize(new Dimension(0, 0));
        button.setMinimumSize(new Dimension(0, 0));
        button.setMaximumSize(new Dimension(0, 0));
        button.setFocusable(false);
        button.setBorderPainted(false);
        button.setContentAreaFilled(false);
        return button;
    }

    private void styleTextField(JTextField field) {
        field.setBackground(COLOR_INPUT);
        field.setForeground(COLOR_TEXT);
        field.setCaretColor(COLOR_ACCENT);
        field.setSelectionColor(COLOR_SELECTION);
        field.setSelectedTextColor(Color.WHITE);
        field.setOpaque(true);
        field.setFont(new Font("Segoe UI", Font.PLAIN, 13));
        field.setBorder(BorderFactory.createCompoundBorder(
            new LineBorder(COLOR_BORDER, 1, true),
            new EmptyBorder(7, 10, 7, 10)
        ));
    }

    private void styleComboBox(JComboBox<String> combo) {
        combo.setBackground(COLOR_INPUT);
        combo.setForeground(COLOR_TEXT);
        combo.setOpaque(true);
        combo.setFont(new Font("Segoe UI", Font.PLAIN, 13));
        combo.setBorder(new LineBorder(COLOR_BORDER, 1, true));
        combo.setRenderer(new DefaultListCellRenderer() {
            private static final long serialVersionUID = 1L;

            @Override
            public Component getListCellRendererComponent(
                javax.swing.JList<?> list, Object value, int index,
                boolean selected, boolean cellHasFocus
            ) {
                JLabel label = (JLabel) super.getListCellRendererComponent(
                    list, value, index, selected, cellHasFocus
                );
                label.setOpaque(true);
                label.setFont(new Font("Segoe UI", Font.PLAIN, 13));
                label.setBorder(new EmptyBorder(6, 9, 6, 9));
                label.setBackground(selected ? COLOR_SELECTION : COLOR_INPUT);
                label.setForeground(COLOR_TEXT);
                return label;
            }
        });
    }

    private void styleSpinner(JSpinner spinner) {
        spinner.setBackground(COLOR_INPUT);
        spinner.setForeground(COLOR_TEXT);
        spinner.setFont(new Font("Segoe UI", Font.PLAIN, 13));
        spinner.setBorder(new LineBorder(COLOR_BORDER, 1, true));
        JComponent editor = spinner.getEditor();
        if (editor instanceof JSpinner.DefaultEditor) {
            JTextField text = ((JSpinner.DefaultEditor) editor).getTextField();
            styleTextField(text);
            text.setHorizontalAlignment(SwingConstants.LEFT);
        }
        for (Component component : spinner.getComponents()) {
            if (component instanceof JButton) {
                styleButton((JButton) component, COLOR_PANEL_ALT, COLOR_TEXT);
            }
        }
    }

    private void styleButton(JButton button, Color background, Color foreground) {
        button.setUI(new BasicButtonUI());
        button.setBackground(background);
        button.setForeground(foreground);
        button.setOpaque(true);
        button.setContentAreaFilled(true);
        button.setFocusPainted(false);
        button.setBorderPainted(true);
        button.setBorder(BorderFactory.createCompoundBorder(
            new LineBorder(COLOR_BORDER, 1, true),
            new EmptyBorder(8, 13, 8, 13)
        ));
        button.setFont(new Font("Segoe UI", Font.BOLD, 12));
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        button.setMargin(new Insets(7, 12, 7, 12));
        button.setRolloverEnabled(true);
        button.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent event) {
                if (button.isEnabled()) {
                    button.setBackground(background.equals(COLOR_ACCENT)
                        ? COLOR_ACCENT_HOVER : background.brighter());
                }
            }

            @Override
            public void mouseExited(MouseEvent event) {
                button.setBackground(background);
            }
        });
    }

    private void applyWindowDefaults() {
        setMinimumSize(new Dimension(1080, 720));
        setSize(1320, 860);
        setLocationRelativeTo(null);
    }

    private void attachActions() {
        browseButton.addActionListener(e -> chooseForgeDirectory());
        validateButton.addActionListener(e -> validateDirectoryAsync(true));
        reloadDecksButton.addActionListener(e -> validateDirectoryAsync(true));
        startButton.addActionListener(e -> startBatch());
        cancelButton.addActionListener(e -> requestCancel());
        openResultButton.addActionListener(e -> openLastResultDirectory());
        openResultsRootButton.addActionListener(e -> openTestResultsRoot());

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                if (batchRunning || validationInProgress) {
                    int answer = JOptionPane.showConfirmDialog(
                        CommanderBatchGUI.this,
                        "Der Prozess läuft noch. Möchtest du ihn abbrechen, alle Worker beenden und das Fenster schließen?",
                        "Commander Batch schließen",
                        JOptionPane.YES_NO_OPTION,
                        JOptionPane.WARNING_MESSAGE
                    );
                    if (answer == JOptionPane.YES_OPTION) {
                        closeWhenStopped = true;
                        requestCancelConfirmed();
                    }
                } else {
                    saveSettings();
                    dispose();
                }
            }
        });
    }

    // ============================================================
    // SETTINGS / NEOFORGE-VERZEICHNIS
    // ============================================================

    private Path getSettingsFile() {
        String appData = System.getenv("APPDATA");
        Path base = appData != null && !appData.isBlank()
            ? Path.of(appData)
            : Path.of(System.getProperty("user.home"));
        return base.resolve(SETTINGS_DIR_NAME).resolve(SETTINGS_FILE_NAME);
    }

    private void loadSettings() {
        settingsFile = getSettingsFile();
        Properties p = new Properties();
        if (Files.isRegularFile(settingsFile)) {
            try (var in = Files.newInputStream(settingsFile)) {
                p.load(in);
            } catch (IOException e) {
                appendUiLog("Einstellungen konnten nicht gelesen werden: " + e.getMessage());
            }
        }

        String savedForge = p.getProperty("forgeDirectory", "").trim();
        if (!savedForge.isBlank()) {
            Path path = Path.of(savedForge);
            if (Files.isDirectory(path)) {
                forgeDirectory = path.toAbsolutePath().normalize();
                forgePathField.setText(forgeDirectory.toString());
            }
        }

        String savedResult = p.getProperty("lastResultDirectory", "").trim();
        if (!savedResult.isBlank()) {
            Path savedResultPath = Path.of(savedResult);
            if (Files.isDirectory(savedResultPath)) {
                resultDirectory = savedResultPath.toAbsolutePath().normalize();
                resultFolderLabel.setText("Letzter Lauf: " + resultDirectory.getFileName());
                resultFolderLabel.setToolTipText(resultDirectory.toString());
            }
        }

        preferredOwnDeck = p.getProperty("ownDeck", preferredOwnDeck);
        preferredOpponentDeck = p.getProperty("opponentDeck", preferredOpponentDeck);
        ownAiField.setText(p.getProperty("ownAi", ownAiField.getText()));
        opponentAiField.setText(p.getProperty("opponentAi", opponentAiField.getText()));

        setSpinnerValue(matchCountSpinner, p.getProperty("matches"), 12, 1, 10000);
        setSpinnerValue(timeoutSpinner, p.getProperty("timeout"), 900, 1, 86400);
        setSpinnerValue(workerSpinner, p.getProperty("workers"), 12, 1, 256);
    }

    private void setSpinnerValue(
        JSpinner spinner,
        String value,
        int fallback,
        int min,
        int max
    ) {
        try {
            int parsed = Integer.parseInt(value);
            spinner.setValue(Math.max(min, Math.min(max, parsed)));
        } catch (Exception ignored) {
            spinner.setValue(fallback);
        }
    }

    private void saveSettings() {
        if (settingsFile == null) {
            settingsFile = getSettingsFile();
        }

        Properties p = new Properties();
        if (forgeDirectory != null) {
            p.setProperty("forgeDirectory", forgeDirectory.toString());
        }
        if (resultDirectory != null) {
            p.setProperty("lastResultDirectory", resultDirectory.toString());
        }
        p.setProperty("ownDeck", selectedDeck(ownDeckCombo, preferredOwnDeck));
        p.setProperty("opponentDeck", selectedDeck(opponentDeckCombo, preferredOpponentDeck));
        p.setProperty("ownAi", ownAiField.getText().trim());
        p.setProperty("opponentAi", opponentAiField.getText().trim());
        p.setProperty("matches", String.valueOf(matchCountSpinner.getValue()));
        p.setProperty("timeout", String.valueOf(timeoutSpinner.getValue()));
        p.setProperty("workers", String.valueOf(workerSpinner.getValue()));

        try {
            Files.createDirectories(settingsFile.getParent());
            try (var out = Files.newOutputStream(settingsFile)) {
                p.store(out, "CommanderBatch GUI settings");
            }
        } catch (IOException e) {
            appendUiLog("Einstellungen konnten nicht gespeichert werden: " + e.getMessage());
        }
    }

    private void chooseForgeDirectory() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("NeoForge-Installationsordner auswählen");
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        chooser.setAcceptAllFileFilterUsed(false);

        if (forgeDirectory != null && Files.isDirectory(forgeDirectory)) {
            chooser.setCurrentDirectory(forgeDirectory.toFile());
        } else {
            chooser.setCurrentDirectory(Path.of(System.getProperty("user.home")).toFile());
        }

        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            forgeDirectory = chooser.getSelectedFile().toPath().toAbsolutePath().normalize();
            forgePathField.setText(forgeDirectory.toString());
            forgeReady = false;
            resultDirectory = null;
            clearDeckDropdowns();
            saveSettings();
            validateDirectoryAsync(false);
        }
    }

    private void validateDirectoryAsync(boolean userInitiated) {
        if (batchRunning || validationInProgress) {
            return;
        }

        if (forgeDirectory == null) {
            chooseForgeDirectory();
            return;
        }

        cancelRequested.set(false);
        forgeReady = false;
        validationInProgress = true;
        forgeStatusLabel.setText("Prüfe NeoForge.exe, kompiliere CommanderBatch und lade Commander-Decks …");
        statusLabel.setText("NeoForge wird eingerichtet und Deckliste geladen …");
        forgeStatusLabel.setForeground(COLOR_WARNING);
        updateButtons();

        Path selectedDirectory = forgeDirectory;

        SwingWorker<ValidationResult, Void> worker = new SwingWorker<>() {
            @Override
            protected ValidationResult doInBackground() throws Exception {
                return validateAndCompile(selectedDirectory, false);
            }

            @Override
            protected void done() {
                validationInProgress = false;
                try {
                    ValidationResult result = get();
                    if (cancelRequested.get()) {
                        forgeReady = false;
                        forgeStatusLabel.setText("Prüfung abgebrochen");
                        forgeStatusLabel.setForeground(COLOR_WARNING);
                        appendUiLog("Prüfung wurde abgebrochen.");
                    } else if (result.success) {
                        populateDeckDropdowns(result.deckNames);
                        forgeReady = !commanderDeckNames.isEmpty();
                        forgeStatusLabel.setText(result.message);
                        forgeStatusLabel.setForeground(COLOR_SUCCESS);
                        appendUiLog(result.message);
                    } else {
                        forgeReady = false;
                        forgeStatusLabel.setText(result.message);
                        forgeStatusLabel.setForeground(COLOR_DANGER);
                        appendUiLog("Prüfung fehlgeschlagen: " + result.message);
                        if (userInitiated) {
                            JOptionPane.showMessageDialog(
                                CommanderBatchGUI.this,
                                result.message,
                                "NeoForge-Prüfung fehlgeschlagen",
                                JOptionPane.ERROR_MESSAGE
                            );
                        }
                    }
                } catch (Exception e) {
                    forgeReady = false;
                    forgeStatusLabel.setText("Prüfung fehlgeschlagen");
                    forgeStatusLabel.setForeground(COLOR_DANGER);
                    appendUiLog("Prüffehler: " + rootMessage(e));
                }
                updateButtons();
                if (closeWhenStopped) {
                    runAfterCleanup(() -> {
                        saveSettings();
                        dispose();
                    });
                }
            }
        };
        validationWorker = worker;
        worker.execute();
    }

    private ValidationResult validateAndCompile(Path directory, boolean forceCompile) throws Exception {
        if (directory == null || !Files.isDirectory(directory)) {
            return new ValidationResult(false,
                "Das angegebene NeoForge-Verzeichnis existiert nicht.");
        }

        if (cancelRequested.get()) {
            return new ValidationResult(false, "Prüfung wurde abgebrochen.");
        }

        Path neoForgeExecutable = directory.resolve("NeoForge.exe");
        if (!Files.isRegularFile(neoForgeExecutable)) {
            return new ValidationResult(false,
                "In diesem Ordner wurde keine NeoForge.exe gefunden. "
                    + "Bitte wähle das Hauptverzeichnis deiner NeoForge-Installation aus.");
        }

        SwingUtilities.invokeLater(() ->
            appendUiLog("NeoForge.exe gefunden: " + neoForgeExecutable));

        Path appDirectory = directory.resolve("app");
        Path languagesDirectory = directory.resolve("res").resolve("languages");

        if (!Files.isDirectory(appDirectory)) {
            return new ValidationResult(false,
                "Der Ordner 'app' fehlt. Bitte das NeoForge-Hauptverzeichnis auswählen.");
        }
        if (!Files.isDirectory(languagesDirectory)) {
            return new ValidationResult(false,
                "Der Ordner 'res\\languages' fehlt. Bitte das NeoForge-Hauptverzeichnis auswählen.");
        }

        // CommanderBatch.java liegt neben Start_GUI.bat / CommanderBatchGUI.class.
        Path guiDirectory = getGuiDirectory();
        Path guiSource = guiDirectory.resolve("CommanderBatch.java");
        if (!Files.isRegularFile(guiSource)) {
            return new ValidationResult(false,
                "Die Datei CommanderBatch.java fehlt im GUI-Ordner:\n"
                    + guiDirectory + "\n\n"
                    + "Bitte verwende das vollständige CommanderBatchGUI-Paket mit CommanderBatch.java.");
        }

        Path forgeSource = directory.resolve("CommanderBatch.java");

        SwingUtilities.invokeLater(() -> {
            statusLabel.setText("Übertrage CommanderBatch.java nach NeoForge …");
            appendUiLog("Kopiere CommanderBatch.java in das NeoForge-Hauptverzeichnis …");
        });

        try {
            boolean sameFile = Files.exists(forgeSource)
                && Files.isSameFile(guiSource, forgeSource);
            if (!sameFile) {
                Files.copy(
                    guiSource,
                    forgeSource,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
                );
            }
        } catch (IOException e) {
            return new ValidationResult(false,
                "CommanderBatch.java konnte nicht in das NeoForge-Verzeichnis kopiert werden. "
                    + "Prüfe Schreibrechte des Ordners.\n\nDetails: " + e.getMessage());
        }

        if (cancelRequested.get()) {
            return new ValidationResult(false, "Einrichtung wurde abgebrochen.");
        }

        SwingUtilities.invokeLater(() -> {
            statusLabel.setText("CommanderBatch.java wurde kopiert – kompiliere …");
            appendUiLog("Quelle kopiert: " + guiSource + " -> " + forgeSource);
            appendUiLog("Kompiliere CommanderBatch.java im NeoForge-Verzeichnis …");
        });

        Path javac = locateExecutable("javac.exe", "javac");
        if (javac == null) {
            return new ValidationResult(false,
                "javac wurde nicht gefunden. Installiere ein JDK und stelle sicher, dass javac im PATH liegt.");
        }

        Path classFile = directory.resolve("CommanderBatch.class");
        Path compileLog = directory.resolve("CommanderBatch-compile.log");

        String classPath = "." + java.io.File.pathSeparator
            + "app" + java.io.File.separator + "*"
            + java.io.File.pathSeparator
            + "res" + java.io.File.separator + "languages";

        ProcessBuilder builder = new ProcessBuilder(
            javac.toString(),
            "-encoding", "UTF-8",
            "-cp", classPath,
            "CommanderBatch.java"
        );
        builder.directory(directory.toFile());
        builder.redirectErrorStream(true);
        builder.redirectOutput(compileLog.toFile());

        if (cancelRequested.get()) {
            return new ValidationResult(false, "Kompilierung wurde abgebrochen.");
        }

        Process compileProcess = builder.start();
        activeProcess = compileProcess;

        if (cancelRequested.get()) {
            killProcessTree(compileProcess);
            activeProcess = null;
            return new ValidationResult(false, "Kompilierung wurde abgebrochen.");
        }

        boolean finished;
        try {
            finished = compileProcess.waitFor(120, TimeUnit.SECONDS);
        } finally {
            activeProcess = null;
        }

        if (!finished) {
            killProcessTree(compileProcess);
            return new ValidationResult(false,
                "Die Kompilierung hat das Zeitlimit von 120 Sekunden überschritten. Details: " + compileLog);
        }

        String compileOutput = Files.exists(compileLog)
            ? Files.readString(compileLog, StandardCharsets.UTF_8)
            : "";

        if (compileProcess.exitValue() != 0 || !Files.isRegularFile(classFile)) {
            return new ValidationResult(false,
                "CommanderBatch.java konnte nicht kompiliert werden. Details stehen in "
                    + compileLog + System.lineSeparator() + compileOutput);
        }

        lastCompileMessage = "CommanderBatch.java wurde in NeoForge kopiert und erfolgreich kompiliert.";

        Path java = locateExecutable("java.exe", "java");
        if (java == null) {
            return new ValidationResult(false,
                "java.exe wurde nicht gefunden. Installiere ein Java Runtime Environment / JDK.");
        }

        if (cancelRequested.get()) {
            return new ValidationResult(false, "Decksuche wurde abgebrochen.");
        }

        SwingUtilities.invokeLater(() -> {
            statusLabel.setText("Lese Commander-Decks aus NeoForge …");
            appendUiLog("Kompilierung erfolgreich. Lade Commander-Deckliste …");
        });

        List<String> deckNames = loadCommanderDeckNames(directory, java, classPath);
        if (deckNames.isEmpty()) {
            return new ValidationResult(false,
                "NeoForge wurde korrekt eingerichtet, aber es wurden keine Commander-Decks gefunden. "
                    + "Prüfe, ob deine Decks in NeoForge als Commander-Decks erkannt werden.\n\n"
                    + "Details: " + directory.resolve("CommanderBatch-deck-list.log"));
        }

        return new ValidationResult(true,
            "NeoForge bereit. CommanderBatch kompiliert; "
                + deckNames.size() + " Commander-Deck(s) geladen.",
            deckNames);
    }

    private List<String> loadCommanderDeckNames(
        Path directory,
        Path javaExecutable,
        String classPath
    ) throws Exception {
        if (cancelRequested.get()) {
            throw new IOException("Decksuche wurde abgebrochen.");
        }

        Path jsonLinesFile = directory.resolve("CommanderBatch-deck-list.jsonl");
        Path diagnosticsFile = directory.resolve("CommanderBatch-deck-list.log");
        Path stderrFile = directory.resolve("CommanderBatch-deck-list-stderr.log");
        Files.deleteIfExists(jsonLinesFile);
        Files.deleteIfExists(diagnosticsFile);
        Files.deleteIfExists(stderrFile);

        List<String> command = new ArrayList<>();
        command.add(javaExecutable.toString());
        command.add("-Xms256m");
        command.add("-Xmx1G");
        command.add("-Dforge.assetsDir=./");
        command.add("-Dneo.dataDir=datos");
        command.add("-Dfile.encoding=UTF-8");
        command.add("-cp");
        command.add(classPath);
        command.add("CommanderBatch");
        command.add("--list-decks");
        command.add(diagnosticsFile.toString());

        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(directory.toFile());
        builder.redirectOutput(jsonLinesFile.toFile());
        builder.redirectError(stderrFile.toFile());

        Process process = builder.start();
        activeProcess = process;
        boolean finished;
        try {
            finished = process.waitFor(240, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            killProcessTree(process);
            Thread.currentThread().interrupt();
            throw e;
        } finally {
            if (!process.isAlive()) {
                activeProcess = null;
            }
        }

        if (cancelRequested.get()) {
            killProcessTree(process);
            activeProcess = null;
            throw new IOException("Decksuche wurde abgebrochen.");
        }

        if (!finished) {
            killProcessTree(process);
            activeProcess = null;
            throw new IOException(
                "Das Laden der Commander-Decks hat das Zeitlimit von 240 Sekunden überschritten. "
                    + "Details: " + diagnosticsFile);
        }

        activeProcess = null;
        if (process.exitValue() != 0) {
            String details = readDeckListDiagnostics(diagnosticsFile, stderrFile);
            throw new IOException(
                "NeoForge konnte die Commander-Deckliste nicht bereitstellen.\n\n"
                    + details + "\nProtokoll: " + diagnosticsFile);
        }

        TreeSet<String> sortedNames = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        boolean completedEvent = false;
        String listError = null;

        if (Files.isRegularFile(jsonLinesFile)) {
            try (BufferedReader reader = Files.newBufferedReader(jsonLinesFile, StandardCharsets.UTF_8)) {
                String line;
                while ((line = reader.readLine()) != null) {
                    Map<String, String> event = parseJsonObject(line);
                    if (event == null) {
                        continue;
                    }
                    String eventName = event.get("event");
                    if ("deck_list_item".equals(eventName)) {
                        String deckName = event.get("name");
                        if (deckName != null && !deckName.isBlank()) {
                            sortedNames.add(deckName);
                        }
                    } else if ("deck_list_completed".equals(eventName)) {
                        completedEvent = true;
                    } else if ("deck_list_failed".equals(eventName)) {
                        listError = event.getOrDefault("message", "Unbekannter Fehler beim Laden der Decks.");
                    }
                }
            }
        }

        if (listError != null) {
            throw new IOException(
                "Fehler beim Einlesen der Commander-Decks: " + listError
                    + "\nDetails: " + diagnosticsFile);
        }

        if (!completedEvent) {
            String details = readDeckListDiagnostics(diagnosticsFile, stderrFile);
            throw new IOException(
                "Die Deckliste wurde nicht vollständig übertragen.\n\n"
                    + details + "\nJSONL: " + jsonLinesFile);
        }

        List<String> names = new ArrayList<>(sortedNames);
        SwingUtilities.invokeLater(() -> appendUiLog(
            names.size() + " Commander-Deck(s) aus NeoForge geladen."));
        return names;
    }

    private String readDeckListDiagnostics(Path stdoutLog, Path stderrLog) {
        StringBuilder output = new StringBuilder();
        try {
            if (Files.isRegularFile(stdoutLog)) {
                output.append(Files.readString(stdoutLog, StandardCharsets.UTF_8));
            }
            if (Files.isRegularFile(stderrLog)) {
                if (output.length() > 0) output.append(System.lineSeparator());
                output.append(Files.readString(stderrLog, StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            output.append("Diagnoselog konnte nicht gelesen werden: ").append(e.getMessage());
        }
        return output.length() == 0 ? "Keine Diagnosedetails verfügbar." : output.toString();
    }

    private void populateDeckDropdowns(List<String> names) {
        String previousOwn = selectedDeck(ownDeckCombo, preferredOwnDeck);
        String previousOpponent = selectedDeck(opponentDeckCombo, preferredOpponentDeck);

        commanderDeckNames.clear();
        commanderDeckNames.addAll(names);

        DefaultComboBoxModel<String> ownModel = new DefaultComboBoxModel<>();
        DefaultComboBoxModel<String> opponentModel = new DefaultComboBoxModel<>();
        for (String name : names) {
            ownModel.addElement(name);
            opponentModel.addElement(name);
        }
        ownDeckCombo.setModel(ownModel);
        opponentDeckCombo.setModel(opponentModel);

        selectDeck(ownDeckCombo, previousOwn, preferredOwnDeck, 0);
        selectDeck(opponentDeckCombo, previousOpponent, preferredOpponentDeck,
            names.size() > 1 ? 1 : 0);

        preferredOwnDeck = selectedDeck(ownDeckCombo, preferredOwnDeck);
        preferredOpponentDeck = selectedDeck(opponentDeckCombo, preferredOpponentDeck);
        saveSettings();
    }

    private void clearDeckDropdowns() {
        commanderDeckNames.clear();
        ownDeckCombo.setModel(new DefaultComboBoxModel<>());
        opponentDeckCombo.setModel(new DefaultComboBoxModel<>());
    }

    private static String selectedDeck(JComboBox<String> combo, String fallback) {
        Object selected = combo.getSelectedItem();
        return selected == null ? fallback : selected.toString();
    }

    private static void selectDeck(
        JComboBox<String> combo,
        String preferred,
        String fallback,
        int defaultIndex
    ) {
        if (preferred != null) {
            for (int i = 0; i < combo.getItemCount(); i++) {
                if (preferred.equalsIgnoreCase(combo.getItemAt(i))) {
                    combo.setSelectedIndex(i);
                    return;
                }
            }
        }
        if (fallback != null) {
            for (int i = 0; i < combo.getItemCount(); i++) {
                if (fallback.equalsIgnoreCase(combo.getItemAt(i))) {
                    combo.setSelectedIndex(i);
                    return;
                }
            }
        }
        if (combo.getItemCount() > 0) {
            combo.setSelectedIndex(Math.max(0, Math.min(defaultIndex, combo.getItemCount() - 1)));
        }
    }

    private Path getGuiDirectory() throws Exception {
        java.net.URI location = CommanderBatchGUI.class
            .getProtectionDomain()
            .getCodeSource()
            .getLocation()
            .toURI();

        Path codeLocation = Path.of(location).toAbsolutePath().normalize();
        if (Files.isDirectory(codeLocation)) {
            return codeLocation;
        }

        Path parent = codeLocation.getParent();
        if (parent == null || !Files.isDirectory(parent)) {
            throw new IOException(
                "GUI-Verzeichnis konnte nicht ermittelt werden: " + codeLocation);
        }
        return parent;
    }

    private Path locateExecutable(String windowsName, String fallbackName) {
        List<Path> candidates = new ArrayList<>();

        String javaHome = System.getProperty("java.home");
        if (javaHome != null) {
            Path home = Path.of(javaHome);
            candidates.add(home.resolve("bin").resolve(windowsName));
            candidates.add(home.resolve("bin").resolve(fallbackName));
            if (home.getParent() != null) {
                candidates.add(home.getParent().resolve("bin").resolve(windowsName));
                candidates.add(home.getParent().resolve("bin").resolve(fallbackName));
            }
        }

        String configuredJavaHome = System.getenv("JAVA_HOME");
        if (configuredJavaHome != null && !configuredJavaHome.isBlank()) {
            Path home = Path.of(configuredJavaHome);
            candidates.add(home.resolve("bin").resolve(windowsName));
            candidates.add(home.resolve("bin").resolve(fallbackName));
        }

        String path = System.getenv("PATH");
        if (path != null) {
            for (String part : path.split(Pattern.quote(java.io.File.pathSeparator))) {
                if (!part.isBlank()) {
                    candidates.add(Path.of(part).resolve(windowsName));
                    candidates.add(Path.of(part).resolve(fallbackName));
                }
            }
        }

        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate)) {
                return candidate.toAbsolutePath().normalize();
            }
        }
        return null;
    }

    // ============================================================
    // BATCH START / JSONL AUSWERTEN
    // ============================================================

    private void startBatch() {
        if (batchRunning || validationInProgress) {
            return;
        }

        final BatchConfig config;
        try {
            config = readConfigFromUi();
        } catch (IllegalArgumentException e) {
            JOptionPane.showMessageDialog(this, e.getMessage(), "Eingaben prüfen", JOptionPane.WARNING_MESSAGE);
            return;
        }

        saveSettings();
        cancelRequested.set(false);
        batchCompletedEventReceived = false;
        batchFailedEventReceived = false;
        resultDirectory = null;
        summaryFile = null;
        matchRows.clear();
        matchTableModel.setRowCount(0);
        progressBar.setValue(0);
        progressBar.setString("0 %");
        progressCountLabel.setText("0 / " + config.matches + " Matches abgeschlossen");
        activityLabel.setText("Wartend: " + config.matches + "  ·  Laufend: 0");
        resultFolderLabel.setText("Ergebnisordner wird erstellt …");
        appendUiLog("Starte Batch: " + config.matches + " Matches mit " + config.workers + " Workern.");

        batchRunning = true;
        statusLabel.setText("Prüfe Installation und starte Batch …");
        statusLabel.setForeground(COLOR_ACCENT);
        updateButtons();

        runWorker = new SwingWorker<>() {
            @Override
            protected Integer doInBackground() throws Exception {
                ValidationResult validation = validateAndCompile(config.forgeDirectory, false);
                if (!validation.success) {
                    throw new IOException(validation.message);
                }
                if (!validation.deckNames.contains(config.ownDeck)
                        || !validation.deckNames.contains(config.opponentDeck)) {
                    throw new IOException(
                        "Die ausgewählten Decks sind in der aktuellen NeoForge-Deckliste nicht mehr vorhanden. "
                            + "Bitte die Decks erneut auswählen.");
                }
                SwingUtilities.invokeLater(() -> populateDeckDropdowns(validation.deckNames));
                if (cancelRequested.get()) {
                    return 130;
                }

                SwingUtilities.invokeLater(() -> {
                    forgeReady = true;
                    forgeStatusLabel.setText(validation.message);
                    forgeStatusLabel.setForeground(COLOR_SUCCESS);
                    statusLabel.setText("CommanderBatch wird gestartet …");
                });

                Path javaExecutable = locateExecutable("java.exe", "java");
                if (javaExecutable == null) {
                    throw new IOException("java.exe wurde nicht gefunden.");
                }

                String classPath = "." + java.io.File.pathSeparator
                    + "app" + java.io.File.separator + "*"
                    + java.io.File.pathSeparator
                    + "res" + java.io.File.separator + "languages";

                List<String> command = new ArrayList<>();
                command.add(javaExecutable.toString());
                command.add("-Xms512m");
                command.add("-Xmx1G");
                command.add("-Dforge.assetsDir=./");
                command.add("-Dneo.dataDir=datos");
                command.add("-Dfile.encoding=UTF-8");
                command.add("-cp");
                command.add(classPath);
                command.add("CommanderBatch");
                command.add(config.ownDeck);
                command.add(config.opponentDeck);
                command.add(String.valueOf(config.matches));
                command.add(String.valueOf(config.timeout));
                command.add(config.ownAi);
                command.add(String.valueOf(config.workers));
                command.add(config.opponentAi);

                Path stderrFile = config.forgeDirectory.resolve("CommanderBatch-GUI-stderr.log");
                ProcessBuilder builder = new ProcessBuilder(command);
                builder.directory(config.forgeDirectory.toFile());
                builder.redirectError(stderrFile.toFile());

                Process process = builder.start();
                activeProcess = process;

                if (cancelRequested.get()) {
                    killProcessTree(process);
                    activeProcess = null;
                    return 130;
                }

                SwingUtilities.invokeLater(() -> {
                    statusLabel.setText("Batch läuft …");
                    appendUiLog("CommanderBatch-Prozess gestartet (PID " + process.pid() + ").");
                });

                try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (cancelRequested.get()) {
                            break;
                        }
                        Map<String, String> event = parseJsonObject(line);
                        if (event == null || !event.containsKey("event")) {
                            String raw = line;
                            SwingUtilities.invokeLater(() -> appendUiLog("Nicht interpretierte Prozessausgabe: " + raw));
                        } else {
                            SwingUtilities.invokeLater(() -> handleEvent(event));
                        }
                    }
                }

                int exitCode = process.waitFor();
                activeProcess = null;
                return exitCode;
            }

            @Override
            protected void done() {
                int exitCode = -1;
                try {
                    exitCode = get();
                } catch (Exception e) {
                    appendUiLog("Batch-Prozessfehler: " + rootMessage(e));
                }

                final int finalExitCode = exitCode;
                activeProcess = null;
                runAfterCleanup(() -> finishBatchUi(finalExitCode));
            }
        };

        runWorker.execute();
    }

    private void runAfterCleanup(Runnable action) {
        if (!cleanupInProgress.get()) {
            action.run();
            return;
        }

        Thread waiter = new Thread(() -> {
            while (cleanupInProgress.get()) {
                try {
                    Thread.sleep(75);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            SwingUtilities.invokeLater(action);
        }, "CommanderBatchGUI-WaitForCleanup");
        waiter.setDaemon(true);
        waiter.start();
    }

    private void finishBatchUi(int exitCode) {
        batchRunning = false;
        activeProcess = null;

        if (cancelRequested.get()) {
            statusLabel.setText("Abgebrochen – Prozessbaum bereinigt");
            statusLabel.setForeground(COLOR_WARNING);
            appendUiLog("Simulation wurde abgebrochen. Prozessbereinigung abgeschlossen.");
        } else if (exitCode == 0 && batchCompletedEventReceived) {
            statusLabel.setText("Alle Matches abgeschlossen");
            statusLabel.setForeground(COLOR_SUCCESS);
            appendUiLog("Java-Prozess beendet (Exit-Code 0).");
        } else if (exitCode == 0 && !batchFailedEventReceived) {
            statusLabel.setText("Prozess beendet – Abschlussereignis fehlt");
            statusLabel.setForeground(COLOR_WARNING);
            appendUiLog("Java-Prozess endete mit Exit-Code 0, aber ohne batch_completed-Ereignis. Bitte batch.log prüfen.");
        } else {
            statusLabel.setText("Batch fehlgeschlagen (Exit-Code " + exitCode + ")");
            statusLabel.setForeground(COLOR_DANGER);
            appendUiLog("Java-Prozess beendet (Exit-Code " + exitCode + "). Siehe batch.log und CommanderBatch-GUI-stderr.log.");
        }

        updateButtons();
        saveSettings();

        if (closeWhenStopped) {
            dispose();
        }
    }

    private BatchConfig readConfigFromUi() {
        if (!forgeReady) {
            throw new IllegalArgumentException(
                "Die NeoForge-Installation ist noch nicht erfolgreich geprüft und kompiliert.");
        }
        if (forgeDirectory == null || !Files.isDirectory(forgeDirectory)) {
            throw new IllegalArgumentException("Bitte zuerst ein gültiges NeoForge-Verzeichnis auswählen.");
        }

        String ownDeck = selectedDeck(ownDeckCombo, "").trim();
        String opponentDeck = selectedDeck(opponentDeckCombo, "").trim();
        String ownAi = ownAiField.getText().trim();
        String opponentAi = opponentAiField.getText().trim();

        if (ownDeck.isBlank() || opponentDeck.isBlank()) {
            throw new IllegalArgumentException("Beide Decknamen müssen angegeben werden.");
        }
        if (ownAi.isBlank() || opponentAi.isBlank()) {
            throw new IllegalArgumentException("Beide AI-Namen müssen angegeben werden.");
        }

        return new BatchConfig(
            forgeDirectory,
            ownDeck,
            opponentDeck,
            (Integer) matchCountSpinner.getValue(),
            (Integer) timeoutSpinner.getValue(),
            ownAi,
            (Integer) workerSpinner.getValue(),
            opponentAi
        );
    }

    private void handleEvent(Map<String, String> event) {
        String name = event.getOrDefault("event", "unknown");
        String message;

        switch (name) {
            case "batch_started":
                String resultPath = event.get("resultDirectory");
                if (resultPath != null) {
                    resultDirectory = Path.of(resultPath);
                    resultFolderLabel.setText("Ergebnisse: " + resultDirectory.getFileName());
                    resultFolderLabel.setToolTipText(resultDirectory.toString());
                    saveSettings();
                }
                createWaitingRows(asInt(event, "total", asInt(event, "totalMatches", 0)));
                updateProgressFromEvent(event);
                statusLabel.setText("Batch gestartet – Deckexport wird vorbereitet");
                appendUiLog("Batch gestartet. Ergebnisordner: " + (resultPath == null ? "unbekannt" : resultPath));
                break;

            case "deck_export_started":
                statusLabel.setText("Decks werden exportiert …");
                appendUiLog("Exportiere Testdeck und Gegnerdeck.");
                break;

            case "export_process_started":
                appendUiLog("Deckexport-Prozess gestartet (PID " + event.getOrDefault("pid", "?") + ").");
                break;

            case "deck_export_completed":
                statusLabel.setText("Deckexport abgeschlossen – Matches werden gestartet");
                appendUiLog("Deckexport abgeschlossen: "
                    + event.getOrDefault("ownDeckFile", "Testdeck") + " | "
                    + event.getOrDefault("opponentDeckFile", "Gegnerdeck"));
                break;

            case "match_started":
                int startedMatch = asInt(event, "matchNumber", -1);
                ensureMatchRow(startedMatch);
                setMatchCell(startedMatch, 1, "Startet");
                updateProgressFromEvent(event);
                break;

            case "worker_process_started":
                int processMatch = asInt(event, "matchNumber", -1);
                ensureMatchRow(processMatch);
                setMatchCell(processMatch, 1, "Läuft");
                setMatchCell(processMatch, 2, event.getOrDefault("pid", ""));
                appendUiLog("Match " + processMatch + ": Worker-Prozess gestartet.");
                break;

            case "worker_process_timeout":
                int timeoutMatch = asInt(event, "matchNumber", -1);
                ensureMatchRow(timeoutMatch);
                setMatchCell(timeoutMatch, 1, "Prozess-Timeout");
                appendUiLog("Match " + timeoutMatch + ": äußerer Prozess-Timeout.");
                break;

            case "match_completed":
                int completedMatch = asInt(event, "matchNumber", -1);
                ensureMatchRow(completedMatch);
                String matchStatus = event.getOrDefault("status", "FAILED");
                setMatchCell(completedMatch, 1, localizedStatus(matchStatus));
                setMatchCell(completedMatch, 3, firstNonBlank(
                    event.get("matchWinner"), event.get("winner"), ""));
                setMatchCell(completedMatch, 4, event.getOrDefault("turns", ""));
                setMatchCell(completedMatch, 5, formatDuration(event.get("durationSeconds")));
                updateProgressFromEvent(event);
                appendUiLog("Match " + completedMatch + " beendet: " + localizedStatus(matchStatus));
                break;

            case "progress":
                updateProgressFromEvent(event);
                break;

            case "batch_completed":
                batchCompletedEventReceived = true;
                String summary = event.get("summaryFile");
                if (summary != null) {
                    summaryFile = Path.of(summary);
                }
                updateProgressFromEvent(event);
                statusLabel.setText("Alle Matches abgeschlossen");
                statusLabel.setForeground(COLOR_SUCCESS);
                appendUiLog("Batch abgeschlossen. Zusammenfassung: " + (summary == null ? "nicht angegeben" : summary));
                break;

            case "batch_failed":
                batchFailedEventReceived = true;
                statusLabel.setText("Batch fehlgeschlagen");
                statusLabel.setForeground(COLOR_DANGER);
                appendUiLog("Batchfehler: " + event.getOrDefault("message", "Unbekannter Fehler"));
                break;

            case "configuration_error":
            case "error":
                statusLabel.setText("Fehler: " + event.getOrDefault("message", "Konfigurationsfehler"));
                statusLabel.setForeground(COLOR_DANGER);
                appendUiLog("Fehler: " + event.getOrDefault("message", "Unbekannter Fehler"));
                break;

            default:
                message = "Ereignis: " + name;
                appendUiLog(message);
                break;
        }

        updateButtons();
    }

    private void createWaitingRows(int total) {
        matchTableModel.setRowCount(0);
        matchRows.clear();
        for (int i = 1; i <= total; i++) {
            int row = matchTableModel.getRowCount();
            matchTableModel.addRow(new Object[]{i, "Wartend", "", "", "", ""});
            matchRows.put(i, row);
        }
    }

    private void ensureMatchRow(int matchNumber) {
        if (matchNumber < 1 || matchRows.containsKey(matchNumber)) {
            return;
        }
        int row = matchTableModel.getRowCount();
        matchTableModel.addRow(new Object[]{matchNumber, "Wartend", "", "", "", ""});
        matchRows.put(matchNumber, row);
    }

    private void setMatchCell(int matchNumber, int column, Object value) {
        Integer row = matchRows.get(matchNumber);
        if (row != null && row >= 0 && row < matchTableModel.getRowCount()) {
            matchTableModel.setValueAt(value, row, column);
        }
    }

    private void updateProgressFromEvent(Map<String, String> event) {
        int completed = asInt(event, "completed", -1);
        int total = asInt(event, "total", -1);
        int running = asInt(event, "running", -1);
        int queued = asInt(event, "queued", -1);
        double percent = asDouble(event, "percent", -1);

        if (total > 0) {
            progressCountLabel.setText(
                Math.max(0, completed) + " / " + total + " Matches abgeschlossen"
            );
        }

        if (running >= 0 && queued >= 0) {
            int successful = asInt(event, "successful", -1);
            int incomplete = asInt(event, "incomplete", -1);
            int failed = asInt(event, "failed", -1);
            StringBuilder activity = new StringBuilder()
                .append("Wartend: ").append(queued)
                .append("  ·  Laufend: ").append(running);
            if (successful >= 0) activity.append("  ·  Erfolgreich: ").append(successful);
            if (incomplete >= 0) activity.append("  ·  Unvollständig: ").append(incomplete);
            if (failed >= 0) activity.append("  ·  Fehler: ").append(failed);
            activityLabel.setText(activity.toString());
        }

        if (percent >= 0) {
            int value = (int) Math.round(Math.max(0, Math.min(100, percent)) * 10);
            progressBar.setValue(value);
            progressBar.setString(String.format(java.util.Locale.ROOT, "%.1f %%", percent));
        }
    }

    // ============================================================
    // ABBRECHEN / PROZESSBAUM AUFRÄUMEN
    // ============================================================

    private void requestCancel() {
        if (!batchRunning && !validationInProgress) {
            return;
        }

        int answer = JOptionPane.showConfirmDialog(
            this,
            "Möchtest du die Simulation wirklich abbrechen? Alle laufenden Worker-Java-Prozesse werden beendet.",
            "Simulation abbrechen",
            JOptionPane.YES_NO_OPTION,
            JOptionPane.WARNING_MESSAGE
        );

        if (answer == JOptionPane.YES_OPTION) {
            requestCancelConfirmed();
        }
    }

    private void requestCancelConfirmed() {
        cancelRequested.set(true);
        cleanupInProgress.set(true);
        cancelButton.setEnabled(false);
        statusLabel.setText("Abbruch läuft – Worker-Prozesse werden beendet …");
        statusLabel.setForeground(COLOR_WARNING);
        appendUiLog("Abbruch angefordert. Bereinige den Java-Prozessbaum …");

        Thread cleanupThread = new Thread(() -> {
            try {
                Process process = activeProcess;
                if (process != null) {
                    killProcessTree(process);
                }
            } finally {
                cleanupInProgress.set(false);
                SwingUtilities.invokeLater(() -> {
                    appendUiLog("Prozessbaum-Bereinigung ausgeführt.");
                    updateButtons();
                });
            }
        }, "CommanderBatchGUI-Cleanup");
        cleanupThread.setDaemon(true);
        cleanupThread.start();
    }

    private void killProcessTree(Process process) {
        if (process == null) {
            return;
        }

        List<ProcessHandle> descendants = new ArrayList<>();
        ProcessHandle root = process.toHandle();
        try {
            descendants = root.descendants().toList();
        } catch (Exception ignored) {
        }

        // Windows: taskkill /T /F beendet den vollständigen Prozessbaum,
        // also auch die Worker-JVMs des CommanderBatch-Hauptprozesses.
        if (isWindows() && root.isAlive()) {
            try {
                Process killer = new ProcessBuilder(
                    "taskkill.exe",
                    "/PID", String.valueOf(root.pid()),
                    "/T",
                    "/F"
                ).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start();
                killer.waitFor(12, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                // ProcessHandle-Fallback folgt.
            }
        }

        // Fallback und Nachkontrolle für alle erfassten Nachkommen.
        for (int i = descendants.size() - 1; i >= 0; i--) {
            ProcessHandle child = descendants.get(i);
            try {
                if (child.isAlive()) {
                    child.destroyForcibly();
                }
            } catch (Exception ignored) {
            }
        }

        try {
            if (root.isAlive()) {
                root.destroyForcibly();
            }
            process.waitFor(5, TimeUnit.SECONDS);
        } catch (Exception ignored) {
        }

        // Noch einmal kontrollieren, ob ein erfasster Worker überlebt hat.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        boolean anyAlive;
        do {
            anyAlive = false;
            for (ProcessHandle child : descendants) {
                try {
                    if (child.isAlive()) {
                        anyAlive = true;
                        child.destroyForcibly();
                    }
                } catch (Exception ignored) {
                }
            }
            if (anyAlive && System.nanoTime() < deadline) {
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            } else {
                break;
            }
        } while (System.nanoTime() < deadline);

        List<Long> survivors = new ArrayList<>();
        for (ProcessHandle child : descendants) {
            try {
                if (child.isAlive()) {
                    survivors.add(child.pid());
                }
            } catch (Exception ignored) {
            }
        }
        if (!survivors.isEmpty()) {
            SwingUtilities.invokeLater(() -> appendUiLog(
                "Warnung: Diese Kindprozesse melden sich weiterhin als aktiv: " + survivors));
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    // ============================================================
    // ERGEBNISORDNER ÖFFNEN
    // ============================================================

    private void openLastResultDirectory() {
        if (resultDirectory == null || !Files.isDirectory(resultDirectory)) {
            JOptionPane.showMessageDialog(
                this,
                "Es ist noch kein Ergebnisordner verfügbar.",
                "Ergebnisordner",
                JOptionPane.INFORMATION_MESSAGE
            );
            return;
        }
        openDirectory(resultDirectory);
    }

    private void openTestResultsRoot() {
        if (forgeDirectory == null) {
            return;
        }
        Path root = forgeDirectory.resolve("test-results");
        try {
            Files.createDirectories(root);
            openDirectory(root);
        } catch (IOException e) {
            showError("Der test-results-Ordner konnte nicht geöffnet werden: " + e.getMessage());
        }
    }

    private void openDirectory(Path directory) {
        try {
            if (!Desktop.isDesktopSupported()) {
                throw new IOException("Desktop-Integration wird auf diesem System nicht unterstützt.");
            }
            Desktop.getDesktop().open(directory.toFile());
        } catch (Exception e) {
            showError("Ordner konnte nicht geöffnet werden: " + e.getMessage());
        }
    }

    // ============================================================
    // UI-STATUS / HILFSFUNKTIONEN
    // ============================================================

    private void updateButtons() {
        boolean busy = batchRunning || validationInProgress || cleanupInProgress.get();
        browseButton.setEnabled(!busy);
        validateButton.setEnabled(!busy && forgeDirectory != null);
        reloadDecksButton.setEnabled(!busy && forgeReady);
        startButton.setEnabled(!busy && forgeReady && !commanderDeckNames.isEmpty());
        cancelButton.setEnabled((batchRunning || validationInProgress) && !cleanupInProgress.get());
        openResultsRootButton.setEnabled(forgeDirectory != null);
        openResultButton.setEnabled(resultDirectory != null && Files.isDirectory(resultDirectory));

        // Die Simulationskonfiguration wird erst nach erfolgreicher
        // NeoForge-Prüfung, Quelldateikopie und Kompilierung freigeschaltet.
        setConfigurationEnabled(!busy && forgeReady);
    }

    private void setConfigurationEnabled(boolean enabled) {
        ownDeckCombo.setEnabled(enabled && !commanderDeckNames.isEmpty());
        opponentDeckCombo.setEnabled(enabled && !commanderDeckNames.isEmpty());
        matchCountSpinner.setEnabled(enabled);
        timeoutSpinner.setEnabled(enabled);
        ownAiField.setEnabled(enabled);
        workerSpinner.setEnabled(enabled);
        opponentAiField.setEnabled(enabled);
    }

    private void appendUiLog(String message) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> appendUiLog(message));
            return;
        }

        String timestamp = java.time.LocalTime.now().withNano(0).toString();
        eventLogArea.append("[" + timestamp + "] " + message + System.lineSeparator());

        // Begrenzung des UI-Protokolls, damit lange Batchläufe
        // nicht unbegrenzt Arbeitsspeicher für den Textbereich belegen.
        int maxCharacters = 45000;
        if (eventLogArea.getDocument().getLength() > maxCharacters) {
            String current = eventLogArea.getText();
            eventLogArea.setText(current.substring(current.length() / 3));
        }
        eventLogArea.setCaretPosition(eventLogArea.getDocument().getLength());
    }

    private void showError(String message) {
        JOptionPane.showMessageDialog(this, message, "Fehler", JOptionPane.ERROR_MESSAGE);
    }

    private static String rootMessage(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null) {
            current = current.getCause();
        }
        return current.getMessage() == null ? current.toString() : current.getMessage();
    }

    private static int asInt(Map<String, String> values, String key, int fallback) {
        try {
            return Integer.parseInt(values.get(key));
        } catch (Exception e) {
            return fallback;
        }
    }

    private static double asDouble(Map<String, String> values, String key, double fallback) {
        try {
            return Double.parseDouble(values.get(key));
        } catch (Exception e) {
            return fallback;
        }
    }

    private static String firstNonBlank(String a, String b, String fallback) {
        if (a != null && !a.isBlank() && !"null".equals(a)) return a;
        if (b != null && !b.isBlank() && !"null".equals(b)) return b;
        return fallback;
    }

    private static String localizedStatus(String status) {
        switch (status) {
            case "COMPLETED": return "Abgeschlossen";
            case "INCOMPLETE": return "Unvollständig";
            case "FAILED": return "Fehlgeschlagen";
            default: return status;
        }
    }

    private static String formatDuration(String value) {
        if (value == null || value.isBlank()) return "";
        try {
            double seconds = Double.parseDouble(value);
            return String.format(java.util.Locale.ROOT, "%.1f s", seconds);
        } catch (NumberFormatException e) {
            return value;
        }
    }

    // ============================================================
    // MINIMALER JSONL-PARSER FÜR FLACHE EVENT-OBJEKTE
    // ============================================================

    private static Map<String, String> parseJsonObject(String line) {
        if (line == null) return null;
        String trimmed = line.trim();
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null;

        Map<String, String> values = new LinkedHashMap<>();
        Matcher matcher = JSON_FIELD_PATTERN.matcher(trimmed);
        while (matcher.find()) {
            String key = unescapeJson(matcher.group(1));
            String rawValue = matcher.group(2);
            String value;
            if (rawValue.startsWith("\"")) {
                value = unescapeJson(rawValue.substring(1, rawValue.length() - 1));
            } else if ("null".equals(rawValue)) {
                value = null;
            } else {
                value = rawValue;
            }
            values.put(key, value);
        }
        return values;
    }

    private static String unescapeJson(String value) {
        StringBuilder output = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c != '\\' || i + 1 >= value.length()) {
                output.append(c);
                continue;
            }
            char escaped = value.charAt(++i);
            switch (escaped) {
                case '"': output.append('"'); break;
                case '\\': output.append('\\'); break;
                case '/': output.append('/'); break;
                case 'b': output.append('\b'); break;
                case 'f': output.append('\f'); break;
                case 'n': output.append('\n'); break;
                case 'r': output.append('\r'); break;
                case 't': output.append('\t'); break;
                case 'u':
                    if (i + 4 < value.length()) {
                        String hex = value.substring(i + 1, i + 5);
                        try {
                            output.append((char) Integer.parseInt(hex, 16));
                            i += 4;
                        } catch (NumberFormatException ex) {
                            output.append('u');
                        }
                    } else {
                        output.append('u');
                    }
                    break;
                default:
                    output.append(escaped);
            }
        }
        return output.toString();
    }

    // ============================================================
    // KONFIGURATIONSMODELL
    // ============================================================

    private static class BatchConfig {
        final Path forgeDirectory;
        final String ownDeck;
        final String opponentDeck;
        final int matches;
        final int timeout;
        final String ownAi;
        final int workers;
        final String opponentAi;

        BatchConfig(
            Path forgeDirectory,
            String ownDeck,
            String opponentDeck,
            int matches,
            int timeout,
            String ownAi,
            int workers,
            String opponentAi
        ) {
            this.forgeDirectory = forgeDirectory;
            this.ownDeck = ownDeck;
            this.opponentDeck = opponentDeck;
            this.matches = matches;
            this.timeout = timeout;
            this.ownAi = ownAi;
            this.workers = workers;
            this.opponentAi = opponentAi;
        }
    }

    private static class ValidationResult {
        final boolean success;
        final String message;
        final List<String> deckNames;

        ValidationResult(boolean success, String message) {
            this(success, message, List.of());
        }

        ValidationResult(boolean success, String message, List<String> deckNames) {
            this.success = success;
            this.message = message;
            this.deckNames = deckNames == null ? List.of() : List.copyOf(deckNames);
        }
    }

    public static void main(String[] args) {
        configureLookAndFeel();

        // Startup-Fehler dürfen beim GUI-Start nicht unsichtbar bleiben.
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            error.printStackTrace(System.err);
            SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(
                null,
                "Die Commander Batch GUI konnte nicht vollständig gestartet werden.\n\n"
                    + rootMessage(error)
                    + "\n\nDetails stehen im Terminal.",
                "GUI-Startfehler",
                JOptionPane.ERROR_MESSAGE
            ));
        });

        SwingUtilities.invokeLater(() -> {
            try {
                new CommanderBatchGUI();
            } catch (Throwable error) {
                error.printStackTrace(System.err);
                JOptionPane.showMessageDialog(
                    null,
                    "Die Commander Batch GUI konnte nicht gestartet werden.\n\n"
                        + rootMessage(error)
                        + "\n\nDetails stehen im Terminal.",
                    "GUI-Startfehler",
                    JOptionPane.ERROR_MESSAGE
                );
            }
        });
    }
}
