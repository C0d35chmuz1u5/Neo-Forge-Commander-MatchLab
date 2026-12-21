import forge.deck.Deck;
import forge.deck.DeckProxy;
import forge.deck.CardPool;
import forge.deck.DeckSection;
import forge.item.PaperCard;

import forge.game.GameLog;
import forge.game.GameLogEntry;
import forge.game.GameLogVerbosity;
import forge.game.GameType;
import forge.game.player.RegisteredPlayer;
import forge.LobbyPlayer;
import forge.gui.GuiBase;
import forge.neo.NeoBoot;
import forge.neo.look.NeoPlayers;
import forge.neo.match.NeoFormat;
import forge.neo.match.NeoGame;
import forge.neo.match.NeoMatchUI;
import forge.neo.platform.ConsoleUiDispatcher;
import forge.neo.platform.NeoGuiBase;

import java.io.File;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public class CommanderBatch {

    private static final int DEFAULT_GAMES = 100;
    private static final int DEFAULT_WORKERS = 8;
    private static final int DEFAULT_TIMEOUT = 900;

    // Zusätzliche Zeit nach dem eigentlichen Match-Timeout.
    private static final int WORKER_PROCESS_GRACE_SECONDS = 180;

    // Maximale Laufzeit des einmaligen Deckexport-Prozesses.
    private static final int EXPORT_PROCESS_TIMEOUT_SECONDS = 300;

    private static final String DEFAULT_TEST_AI_NAME =
        "Decktesting AI Player";

    private static final String DEFAULT_OPPONENT_AI_NAME =
        "Opponent AI Player";

    // ============================================================
    // JSONL-EVENT-SCHNITTSTELLE
    // ============================================================

    private static final String EVENT_PROTOCOL = "commander-batch";
    private static final int EVENT_VERSION = 1;
    private static final Object EVENT_LOCK = new Object();
    private static long eventSequence = 0;

    // Das Hauptprogramm schreibt Diagnosen ausschließlich hierhin.
    private static volatile Path batchLogFile;
    private static final Object DIAGNOSTIC_LOCK = new Object();

    /** Schreibt genau ein JSON-Objekt pro Zeile nach stdout. */
    private static void emitEvent(String event, String fields) {
        synchronized (EVENT_LOCK) {
            StringBuilder output = new StringBuilder();
            output.append('{');
            output.append("\"protocol\":").append(json(EVENT_PROTOCOL)).append(',');
            output.append("\"version\":").append(EVENT_VERSION).append(',');
            output.append("\"sequence\":").append(++eventSequence).append(',');
            output.append("\"timestamp\":").append(json(Instant.now().toString())).append(',');
            output.append("\"event\":").append(json(event));

            if (fields != null && !fields.isBlank()) {
                output.append(',').append(fields);
            }

            output.append('}');
            System.out.println(output);
            System.out.flush();
        }
    }

    /** Schreibt eine Diagnose in batch.log, niemals in stdout/stderr. */
    private static void logDiagnostic(String message) {
        Path target = batchLogFile;
        if (target == null || message == null) {
            return;
        }

        synchronized (DIAGNOSTIC_LOCK) {
            try {
                Files.writeString(
                    target,
                    "[" + Instant.now() + "] " + message
                        + System.lineSeparator(),
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND
                );
            } catch (Exception ignored) {
                // Ein Fehler im Diagnoselog darf den Batch nicht stören.
            }
        }
    }

    private static String stackTrace(Throwable error) {
        StringWriter buffer = new StringWriter();
        error.printStackTrace(new PrintWriter(buffer));
        return buffer.toString();
    }

    /** JSON-Escaping für Namen, Pfade und Fehlermeldungen. */
    private static String json(String value) {
        if (value == null) {
            return "null";
        }

        StringBuilder output = new StringBuilder();
        output.append('"');

        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"': output.append("\\\""); break;
                case '\\': output.append("\\\\"); break;
                case '\b': output.append("\\b"); break;
                case '\f': output.append("\\f"); break;
                case '\n': output.append("\\n"); break;
                case '\r': output.append("\\r"); break;
                case '\t': output.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        output.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        output.append(c);
                    }
            }
        }

        output.append('"');
        return output.toString();
    }

    private static String jsonNumber(double value) {
        return String.format(Locale.ROOT, "%.2f", value);
    }

    // ============================================================
    // BATCH-FORTSCHRITT
    // ============================================================

    private static class BatchProgress {
        private final int total;
        private int completed;
        private int running;
        private int successful;
        private int incomplete;
        private int failed;

        BatchProgress(int total) {
            this.total = total;
        }

        synchronized String matchStarted() {
            running++;
            return fields();
        }

        synchronized String matchFinished(MatchResult result) {
            if (running > 0) {
                running--;
            }
            completed++;

            if ("COMPLETED".equals(result.status)) {
                successful++;
            } else if ("INCOMPLETE".equals(result.status)) {
                incomplete++;
            } else {
                failed++;
            }
            return fields();
        }

        synchronized String fields() {
            int queued = Math.max(0, total - completed - running);
            double percent = total == 0 ? 0.0 : completed * 100.0 / total;

            return "\"completed\":" + completed + ","
                + "\"total\":" + total + ","
                + "\"running\":" + running + ","
                + "\"queued\":" + queued + ","
                + "\"successful\":" + successful + ","
                + "\"incomplete\":" + incomplete + ","
                + "\"failed\":" + failed + ","
                + "\"percent\":" + jsonNumber(percent);
        }

        synchronized int getSuccessful() { return successful; }
        synchronized int getIncomplete() { return incomplete; }
        synchronized int getFailed() { return failed; }
    }

    // ============================================================
    // PROZESSVERWALTUNG
    // ============================================================

    private static final Set<Process> ACTIVE_PROCESSES =
        ConcurrentHashMap.newKeySet();
    private static final Object PROCESS_LOCK = new Object();
    private static volatile boolean shutdownRequested = false;

    private static void installShutdownHook() {
        Runtime.getRuntime().addShutdownHook(
            new Thread(() -> {
                logDiagnostic("Shutdown-Hook: Beende alle aktiven Prozesse.");
                terminateAllActiveProcesses();
            }, "CommanderBatch-Shutdown")
        );
    }

    private static void registerProcess(Process process) {
        boolean terminateImmediately;

        synchronized (PROCESS_LOCK) {
            terminateImmediately = shutdownRequested;
            if (!terminateImmediately) {
                ACTIVE_PROCESSES.add(process);
            }
        }

        if (terminateImmediately) {
            terminateProcessTree(process);
        }
    }

    private static void unregisterProcess(Process process) {
        if (process == null) {
            return;
        }
        synchronized (PROCESS_LOCK) {
            ACTIVE_PROCESSES.remove(process);
        }
    }

    private static void terminateAllActiveProcesses() {
        List<Process> processes;

        synchronized (PROCESS_LOCK) {
            shutdownRequested = true;
            processes = new ArrayList<>(ACTIVE_PROCESSES);
        }

        for (Process process : processes) {
            terminateProcessTree(process);
        }
    }

    private static void terminateProcessTree(Process process) {
        if (process == null) {
            return;
        }

        boolean interrupted = false;

        try {
            ProcessHandle root = process.toHandle();
            List<ProcessHandle> descendants = new ArrayList<>();

            try {
                descendants = root.descendants().toList();
            } catch (Throwable e) {
                logDiagnostic("Kindprozesse konnten nicht vollständig ermittelt werden: " + e);
            }

            // Zunächst die bekannten Kindprozesse beenden.
            for (int i = descendants.size() - 1; i >= 0; i--) {
                ProcessHandle child = descendants.get(i);
                try {
                    if (child.isAlive()) {
                        child.destroy();
                    }
                } catch (Throwable ignored) {
                    // Beenden der übrigen Prozesse fortsetzen.
                }
            }

            try {
                if (root.isAlive()) {
                    root.destroy();
                }
            } catch (Throwable ignored) {
                // Erzwingendes Beenden folgt gegebenenfalls.
            }

            try {
                process.waitFor(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                interrupted = true;
            }

            // Noch laufende Kindprozesse zwangsweise beenden.
            for (ProcessHandle child : descendants) {
                try {
                    if (child.isAlive()) {
                        child.destroyForcibly();
                    }
                } catch (Throwable ignored) {
                    // Beenden der übrigen Prozesse fortsetzen.
                }
            }

            try {
                if (root.isAlive()) {
                    root.destroyForcibly();
                }
            } catch (Throwable ignored) {
                // Prozess könnte bereits beendet sein.
            }

            try {
                process.waitFor(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                interrupted = true;
            }
        } finally {
            unregisterProcess(process);
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    // ============================================================
    // MAIN
    // ============================================================

    public static void main(String[] args) {
        boolean internalMode = args.length > 0
            && ("--worker".equals(args[0])
                || "--export".equals(args[0])
                || "--list-decks".equals(args[0]));

        try {
            if (args.length > 0 && "--list-decks".equals(args[0])) {
                int exitCode = runDeckLister(args);
                // NeoBoot kann Hintergrundthreads erzeugen. Der
                // Decklisten-Hilfsprozess soll nach der Ausgabe sicher enden.
                System.exit(exitCode);
                return;
            }

            if (args.length > 0 && "--worker".equals(args[0])) {
                int exitCode = runWorker(args);
                if (exitCode != 0) {
                    System.exit(exitCode);
                }
                return;
            }

            if (args.length > 0 && "--export".equals(args[0])) {
                int exitCode = runExporter(args);
                if (exitCode != 0) {
                    System.exit(exitCode);
                }
                return;
            }

            installShutdownHook();
            runCoordinator(args);

        } catch (Throwable e) {
            if (internalMode) {
                // Diese Ausgabe landet durch ProcessBuilder-Redirects
                // in match-XXX.log bzw. deck-export.log.
                e.printStackTrace(System.err);
            } else {
                logDiagnostic("BATCH FAILED:" + System.lineSeparator() + stackTrace(e));
                emitEvent(
                    "batch_failed",
                    "\"errorType\":" + json(e.getClass().getName()) + ","
                        + "\"message\":" + json(e.toString())
                );
                terminateAllActiveProcesses();
            }
            System.exit(1);
        }
    }

    // ============================================================
    // HAUPTPROZESS
    // ============================================================

    private static void runCoordinator(String[] args) throws Exception {
        if (args.length < 2) {
            emitEvent(
                "configuration_error",
                "\"message\":" + json(
                    "Es müssen mindestens eigenes Deck und Gegnerdeck angegeben werden."
                )
            );
            throw new IllegalArgumentException(
                "Aufruf: CommanderBatch <eigenes Deck> <Gegnerdeck> "
                    + "[Spiele=100] [Timeout=900] [Test-AI-Name] "
                    + "[Worker=8] [Gegner-AI-Name]"
            );
        }

        String ownName = args[0];
        String opponentName = args[1];

        int numberOfGames = args.length >= 3
            ? Integer.parseInt(args[2])
            : DEFAULT_GAMES;

        int timeout = args.length >= 4
            ? Integer.parseInt(args[3])
            : DEFAULT_TIMEOUT;

        String testAiName = args.length >= 5
            ? args[4]
            : DEFAULT_TEST_AI_NAME;

        int workerCount = args.length >= 6
            ? Integer.parseInt(args[5])
            : DEFAULT_WORKERS;

        String opponentAiName = args.length >= 7
            ? args[6]
            : DEFAULT_OPPONENT_AI_NAME;

        if (numberOfGames < 1 || timeout < 1 || workerCount < 1) {
            throw new IllegalArgumentException(
                "Spiele, Timeout und Worker müssen größer als 0 sein."
            );
        }

        if (testAiName.isBlank() || opponentAiName.isBlank()) {
            throw new IllegalArgumentException(
                "AI-Namen dürfen nicht leer sein."
            );
        }

        workerCount = Math.min(workerCount, numberOfGames);

        String timestamp = LocalDateTime.now().format(
            DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
        );

        Path resultDir = Path.of("test-results", timestamp).toAbsolutePath();
        Files.createDirectories(resultDir);

        batchLogFile = resultDir.resolve("batch.log");
        logDiagnostic("Batch initialisiert.");

        BatchProgress progress = new BatchProgress(numberOfGames);
        long batchStart = System.currentTimeMillis();

        emitEvent(
            "batch_started",
            "\"ownDeck\":" + json(ownName) + ","
                + "\"opponentDeck\":" + json(opponentName) + ","
                + "\"testAiName\":" + json(testAiName) + ","
                + "\"opponentAiName\":" + json(opponentAiName) + ","
                + "\"totalMatches\":" + numberOfGames + ","
                + "\"workerCount\":" + workerCount + ","
                + "\"matchTimeoutSeconds\":" + timeout + ","
                + "\"workerProcessGraceSeconds\":" + WORKER_PROCESS_GRACE_SECONDS + ","
                + "\"resultDirectory\":" + json(resultDir.toString()) + ","
                + "\"batchLogFile\":" + json(batchLogFile.toString()) + ","
                + progress.fields()
        );

        logDiagnostic(
            "Batch gestartet: " + numberOfGames + " Matches, "
                + workerCount + " Worker, Match-Timeout " + timeout + " Sekunden."
        );

        // --------------------------------------------------------
        // DECKS EINMALIG EXPORTIEREN
        // --------------------------------------------------------

        emitEvent(
            "deck_export_started",
            "\"ownDeck\":" + json(ownName) + ","
                + "\"opponentDeck\":" + json(opponentName) + ","
                + "\"resultDirectory\":" + json(resultDir.toString())
        );

        logDiagnostic("Exportiere beide Decks.");

        exportDecksInSeparateProcess(
            ownName,
            opponentName,
            testAiName,
            opponentAiName,
            resultDir
        );

        String ownExportFilename = deckExportFilename(testAiName, ownName, 1);
        String opponentExportFilename = deckExportFilename(opponentAiName, opponentName, 0);

        emitEvent(
            "deck_export_completed",
            "\"ownDeckFile\":" + json(ownExportFilename) + ","
                + "\"opponentDeckFile\":" + json(opponentExportFilename)
        );

        logDiagnostic(
            "Deckexport abgeschlossen: " + ownExportFilename
                + " ; " + opponentExportFilename
        );

        // --------------------------------------------------------
        // PARALLELE WORKER
        // --------------------------------------------------------

        ExecutorService executor = Executors.newFixedThreadPool(workerCount);
        CompletionService<MatchResult> completionService =
            new ExecutorCompletionService<>(executor);

        List<MatchResult> results = new ArrayList<>();
        boolean batchFinishedNormally = false;

        try {
            // Alle Matches einreichen.
            for (int i = 1; i <= numberOfGames; i++) {
                final int matchNumber = i;

                Callable<MatchResult> task = () -> {
                    synchronized (progress) {
                        String startFields = progress.matchStarted();

                        emitEvent(
                            "match_started",
                            "\"matchNumber\":" + matchNumber + ","
                                + "\"ownDeck\":" + json(ownName) + ","
                                + "\"opponentDeck\":" + json(opponentName) + ","
                                + startFields
                        );

                        emitEvent("progress", startFields);
                    }

                    logDiagnostic("Match " + matchNumber + " gestartet.");

                    MatchResult result;
                    try {
                        result = executeWorker(
                            matchNumber,
                            ownName,
                            opponentName,
                            timeout,
                            testAiName,
                            opponentAiName,
                            resultDir
                        );
                    } catch (Throwable e) {
                        logDiagnostic(
                            "Unerwarteter Fehler bei Match " + matchNumber
                                + ": " + stackTrace(e)
                        );
                        result = new MatchResult(
                            matchNumber, "FAILED", "", "", "", "", 0
                        );
                    }

                    synchronized (progress) {
                        String progressFields = progress.matchFinished(result);

                        emitEvent(
                            "match_completed",
                            "\"matchNumber\":" + matchNumber + ","
                                + "\"status\":" + json(result.status) + ","
                                + "\"winner\":" + json(result.winner) + ","
                                + "\"matchWinner\":" + json(result.matchWinner) + ","
                                + "\"turns\":" + json(result.turns) + ","
                                + "\"decisions\":" + json(result.decisions) + ","
                                + "\"durationSeconds\":" + jsonNumber(result.durationSeconds) + ","
                                + progressFields
                        );

                        emitEvent("progress", progressFields);
                    }

                    logDiagnostic(
                        "Match " + matchNumber + " beendet: " + result.status
                            + " (" + jsonNumber(result.durationSeconds) + " Sekunden)."
                    );

                    return result;
                };

                completionService.submit(task);
            }

            // Ergebnisse in tatsächlicher Abschlussreihenfolge einsammeln.
            for (int i = 0; i < numberOfGames; i++) {
                Future<MatchResult> completedFuture = completionService.take();
                MatchResult result = completedFuture.get();
                results.add(result);

                logDiagnostic(
                    "Ergebnis eingelesen: Match " + result.matchNumber
                        + " - " + result.status
                );
            }

            // ----------------------------------------------------
            // SUMMARY CSV
            // ----------------------------------------------------

            results.sort(
                (a, b) -> Integer.compare(a.matchNumber, b.matchNumber)
            );

            StringBuilder summary = new StringBuilder();
            summary.append(
                "Match;Status;OwnDeck;OwnAI;OpponentDeck;"
                    + "OpponentAI;Winner;MatchWinner;Turns;"
                    + "Decisions;DurationSeconds\n"
            );

            for (MatchResult result : results) {
                summary.append(result.matchNumber).append(';')
                    .append(result.status).append(';')
                    .append(csv(ownName)).append(';')
                    .append(csv(testAiName)).append(';')
                    .append(csv(opponentName)).append(';')
                    .append(csv(opponentAiName)).append(';')
                    .append(csv(result.winner)).append(';')
                    .append(csv(result.matchWinner)).append(';')
                    .append(result.turns).append(';')
                    .append(result.decisions).append(';')
                    .append(String.format(Locale.ROOT, "%.2f", result.durationSeconds))
                    .append('\n');
            }

            Path summaryFile = resultDir.resolve("summary.csv");
            Files.writeString(summaryFile, summary.toString(), StandardCharsets.UTF_8);

            long totalDuration = System.currentTimeMillis() - batchStart;
            double totalDurationSeconds = totalDuration / 1000.0;

            emitEvent(
                "batch_completed",
                "\"summaryFile\":" + json(summaryFile.toString()) + ","
                    + "\"durationSeconds\":" + jsonNumber(totalDurationSeconds) + ","
                    + progress.fields()
            );

            logDiagnostic("Batch abgeschlossen.");
            logDiagnostic("Completed: " + progress.getSuccessful());
            logDiagnostic("Incomplete: " + progress.getIncomplete());
            logDiagnostic("Failed: " + progress.getFailed());
            logDiagnostic("Summary: " + summaryFile);

            batchFinishedNormally = true;

        } finally {
            if (batchFinishedNormally) {
                executor.shutdown();
            } else {
                executor.shutdownNow();
                terminateAllActiveProcesses();
            }
        }
    }

    // ============================================================
    // EINMALIGER DECKEXPORT IN SEPARATEM PROZESS
    // ============================================================

    private static void exportDecksInSeparateProcess(
        String ownName,
        String opponentName,
        String testAiName,
        String opponentAiName,
        Path resultDir
    ) throws Exception {

        String javaExecutable = System.getProperty("java.home")
            + File.separator + "bin" + File.separator + "java.exe";

        String classPath = System.getProperty("java.class.path");

        List<String> command = new ArrayList<>();
        command.add(javaExecutable);
        command.add("-Xms256m");
        command.add("-Xmx1G");
        command.add("-Dforge.assetsDir=./");
        command.add("-Dneo.dataDir=datos");
        command.add("-Dfile.encoding=UTF-8");
        command.add("-cp");
        command.add(classPath);
        command.add("CommanderBatch");
        command.add("--export");
        command.add(ownName);
        command.add(opponentName);
        command.add(testAiName);
        command.add(opponentAiName);
        command.add(resultDir.toString());

        Path exportLog = resultDir.resolve("deck-export.log");

        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(Path.of(".").toAbsolutePath().toFile());
        builder.redirectErrorStream(true);
        builder.redirectOutput(exportLog.toFile());

        Process process = null;

        try {
            process = builder.start();
            registerProcess(process);

            emitEvent(
                "export_process_started",
                "\"pid\":" + process.pid()
            );

            logDiagnostic("Deckexport-Prozess gestartet. PID=" + process.pid());

            boolean finished = process.waitFor(
                EXPORT_PROCESS_TIMEOUT_SECONDS,
                TimeUnit.SECONDS
            );

            if (!finished) {
                appendToFile(
                    exportLog,
                    "DECKEXPORT TIMEOUT: Prozess wurde nach "
                        + EXPORT_PROCESS_TIMEOUT_SECONDS
                        + " Sekunden beendet."
                );

                emitEvent(
                    "error",
                    "\"stage\":\"deck_export\","
                        + "\"message\":"
                        + json("Deckexport hat das Zeitlimit überschritten.")
                );

                logDiagnostic("Deckexport hat das Prozess-Timeout überschritten.");
                terminateProcessTree(process);

                throw new IllegalStateException(
                    "Deckexport-Timeout. Siehe: " + exportLog
                );
            }

            int exitCode = process.exitValue();
            if (exitCode != 0) {
                throw new IllegalStateException(
                    "Deckexport fehlgeschlagen (Exit-Code " + exitCode
                        + "). Siehe: " + exportLog
                );
            }

        } finally {
            if (process != null) {
                if (process.isAlive()) {
                    terminateProcessTree(process);
                } else {
                    unregisterProcess(process);
                }
            }
        }
    }

    // ============================================================
    // COMMANDER-DECKLISTE FÜR DIE GUI
    // ============================================================

    /**
     * Lädt NeoForge einmalig und sendet alle verfügbaren Commander-Decks
     * als JSONL-Ereignisse an den aufrufenden GUI-Prozess.
     *
     * Forge-Initialisierungsausgaben werden in eine separate Logdatei
     * umgeleitet, damit stdout ausschließlich JSONL enthält.
     *
     * Aufruf:
     * CommanderBatch --list-decks <diagnose-logdatei>
     */
    private static int runDeckLister(String[] args) {
        PrintStream protocolOut = System.out;
        PrintStream diagnostics = null;
        Path diagnosticFile = args.length >= 2
            ? Path.of(args[1])
            : Path.of("CommanderBatch-deck-list.log");

        try {
            Path parent = diagnosticFile.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }

            diagnostics = new PrintStream(
                Files.newOutputStream(
                    diagnosticFile,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE
                ),
                true,
                StandardCharsets.UTF_8
            );

            // Während NeoBoot laufen Forge-Konsolenausgaben nur in
            // der Diagnose-Datei, nicht im JSONL-Ausgabekanal.
            System.setOut(diagnostics);

            GuiBase.setInterface(
                new NeoGuiBase(new ConsoleUiDispatcher())
            );
            NeoBoot.loadEngine(null);

            Map<String, String> decks = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

            for (DeckProxy proxy : DeckProxy.getAllCommanderDecks()) {
                Deck deck = proxy.getDeck();
                if (deck == null || deck.getName() == null
                        || deck.getName().isBlank()) {
                    continue;
                }

                // Die bestehende Decksuche wählt ebenfalls den ersten
                // Treffer nach Namen. Daher werden doppelte Namen hier
                // nicht mehrfach in die Dropdowns übernommen.
                decks.putIfAbsent(deck.getName(), proxy.getPath());
            }

            System.setOut(protocolOut);

            for (Map.Entry<String, String> entry : decks.entrySet()) {
                emitEvent(
                    "deck_list_item",
                    "\"name\":" + json(entry.getKey()) + ","
                        + "\"path\":" + json(entry.getValue())
                );
            }

            emitEvent(
                "deck_list_completed",
                "\"count\":" + decks.size()
            );
            return 0;

        } catch (Throwable e) {
            System.setOut(protocolOut);

            emitEvent(
                "deck_list_failed",
                "\"message\":" + json(e.toString())
            );

            if (diagnostics != null) {
                e.printStackTrace(diagnostics);
                diagnostics.flush();
            } else {
                e.printStackTrace(System.err);
            }

            return 1;

        } finally {
            System.setOut(protocolOut);
            if (diagnostics != null) {
                diagnostics.flush();
                diagnostics.close();
            }
        }
    }

    // ============================================================
    // EXPORTER: DECKS LADEN UND EXPORTIEREN
    // ============================================================

    private static int runExporter(String[] args) {
        if (args.length < 6) {
            System.err.println("Ungültige Export-Argumente.");
            return 1;
        }

        String ownName = args[1];
        String opponentName = args[2];
        String testAiName = args[3];
        String opponentAiName = args[4];
        Path resultDir = Path.of(args[5]);

        try {
            Files.createDirectories(resultDir);

            System.out.println("Initialisiere NeoForge für Deckexport...");
            GuiBase.setInterface(new NeoGuiBase(new ConsoleUiDispatcher()));
            NeoBoot.loadEngine(null);

            DeckProxy ownProxy = findCommanderDeckProxy(ownName);
            DeckProxy opponentProxy = findCommanderDeckProxy(opponentName);

            if (ownProxy == null) {
                throw new IllegalArgumentException(
                    "Eigenes Commander-Deck nicht gefunden: " + ownName
                );
            }

            if (opponentProxy == null) {
                throw new IllegalArgumentException(
                    "Gegnerdeck nicht gefunden: " + opponentName
                );
            }

            Path ownExport = exportDeck(
                ownProxy, testAiName, "OWN / TEST DECK", 1, resultDir
            );

            Path opponentExport = exportDeck(
                opponentProxy, opponentAiName, "OPPONENT DECK", 0, resultDir
            );

            System.out.println("Eigenes Deck exportiert: " + ownExport);
            System.out.println("Gegnerdeck exportiert: " + opponentExport);
            return 0;

        } catch (Throwable e) {
            System.err.println("DECKEXPORT-FEHLER:");
            e.printStackTrace();
            return 1;
        }
    }

    // ============================================================
    // DIREKTER EXPORT DES GELADENEN DECKOBJEKTS
    // ============================================================

    private static Path exportDeck(
        DeckProxy proxy,
        String aiName,
        String role,
        int seat,
        Path resultDir
    ) throws Exception {

        Deck deck = proxy.getDeck();
        if (deck == null) {
            throw new IllegalStateException(
                "Deck konnte nicht geladen werden: " + proxy.getName()
            );
        }

        // Lädt verzögert gespeicherte Decksections.
        deck.getMain();

        String filename = deckExportFilename(aiName, deck.getName(), seat);
        Path targetPath = resultDir.resolve(filename);

        StringBuilder output = new StringBuilder();
        output.append("COMMANDER BATCH - DECK EXPORT\n");
        output.append("=============================\n\n");
        output.append("AI PLAYER: ").append(aiName).append('\n');
        output.append("ROLE: ").append(role).append('\n');
        output.append("SEAT: ").append(seat).append('\n');
        output.append("DECK NAME: ").append(deck.getName()).append('\n');
        output.append("FORGE FOLDER: ").append(proxy.getPath()).append('\n');

        int totalCards = 0;
        for (Map.Entry<DeckSection, CardPool> entry : deck) {
            if (entry.getValue() != null) {
                totalCards += entry.getValue().countAll();
            }
        }

        output.append("TOTAL CARDS: ").append(totalCards).append("\n\n");

        List<DeckSection> sectionOrder = new ArrayList<>();
        sectionOrder.add(DeckSection.Commander);
        sectionOrder.add(DeckSection.Main);
        sectionOrder.add(DeckSection.Sideboard);

        for (Map.Entry<DeckSection, CardPool> entry : deck) {
            if (!sectionOrder.contains(entry.getKey())) {
                sectionOrder.add(entry.getKey());
            }
        }

        for (DeckSection section : sectionOrder) {
            CardPool pool = deck.get(section);
            if (pool == null || pool.isEmpty()) {
                continue;
            }

            output.append("========================================\n");
            output.append(section.getLocalizedName())
                .append(" (").append(section.name()).append(")\n");
            output.append("========================================\n");

            List<Map.Entry<PaperCard, Integer>> cards = new ArrayList<>();
            for (Map.Entry<PaperCard, Integer> cardEntry : pool) {
                cards.add(cardEntry);
            }

            cards.sort(
                Comparator
                    .comparing(
                        (Map.Entry<PaperCard, Integer> e) -> e.getKey().getName(),
                        String.CASE_INSENSITIVE_ORDER
                    )
                    .thenComparing(
                        e -> {
                            String edition = e.getKey().getEdition();
                            return edition == null ? "" : edition;
                        },
                        String.CASE_INSENSITIVE_ORDER
                    )
            );

            for (Map.Entry<PaperCard, Integer> cardEntry : cards) {
                PaperCard card = cardEntry.getKey();
                int quantity = cardEntry.getValue();

                output.append(quantity).append("x ").append(card.getName());

                String edition = card.getEdition();
                String collectorNumber = card.getCollectorNumber();

                if (edition != null && !edition.isBlank()) {
                    output.append(" [").append(edition);
                    if (collectorNumber != null && !collectorNumber.isBlank()) {
                        output.append(" #").append(collectorNumber);
                    }
                    output.append(']');
                }

                if (card.isFoil()) {
                    output.append(" (FOIL)");
                }

                output.append('\n');
            }

            output.append('\n');
        }

        Files.writeString(
            targetPath,
            output.toString(),
            StandardCharsets.UTF_8,
            StandardOpenOption.CREATE,
            StandardOpenOption.TRUNCATE_EXISTING,
            StandardOpenOption.WRITE
        );

        System.out.println("[EXPORT] " + role + ": " + targetPath.getFileName());
        return targetPath;
    }

    private static String deckExportFilename(
        String aiName,
        String deckName,
        int seat
    ) {
        return "deck-seat-" + seat
            + "-" + safeFilePart(aiName)
            + "-" + safeFilePart(deckName)
            + ".txt";
    }

    // ============================================================
    // DATEINAMEN BEREINIGEN
    // ============================================================

    private static String safeFilePart(String value) {
        String safe = value
            .trim()
            .replaceAll("[^A-Za-z0-9._-]+", "-")
            .replaceAll("^-+|-+$", "");

        return safe.isBlank() ? "AI" : safe;
    }

    // ============================================================
    // EINEN EIGENSTÄNDIGEN JAVA-WORKER STARTEN
    // ============================================================

    private static MatchResult executeWorker(
        int matchNumber,
        String ownName,
        String opponentName,
        int timeout,
        String testAiName,
        String opponentAiName,
        Path resultDir
    ) {

        String matchId = String.format(Locale.ROOT, "%03d", matchNumber);
        Path logFile = resultDir.resolve("match-" + matchId + ".log");
        Path resultFile = resultDir.resolve("match-" + matchId + "-result.properties");
        long startTime = System.currentTimeMillis();
        Process process = null;

        try {
            Files.deleteIfExists(resultFile);

            String javaExecutable = System.getProperty("java.home")
                + File.separator + "bin" + File.separator + "java.exe";
            String classPath = System.getProperty("java.class.path");

            List<String> command = new ArrayList<>();
            command.add(javaExecutable);
            command.add("-Xms512m");
            command.add("-Xmx2G");
            command.add("-XX:+UseG1GC");
            command.add("-Dforge.assetsDir=./");
            command.add("-Dneo.dataDir=datos");
            command.add("-Dfile.encoding=UTF-8");
            command.add("-cp");
            command.add(classPath);
            command.add("CommanderBatch");
            command.add("--worker");
            command.add(ownName);
            command.add(opponentName);
            command.add(String.valueOf(timeout));
            command.add(testAiName);
            command.add(opponentAiName);
            command.add(resultDir.toString());
            command.add(String.valueOf(matchNumber));

            ProcessBuilder builder = new ProcessBuilder(command);
            builder.directory(Path.of(".").toAbsolutePath().toFile());
            builder.redirectErrorStream(true);
            builder.redirectOutput(logFile.toFile());

            process = builder.start();
            registerProcess(process);

            long processTimeoutSeconds =
                (long) timeout + WORKER_PROCESS_GRACE_SECONDS;

            emitEvent(
                "worker_process_started",
                "\"matchNumber\":" + matchNumber + ","
                    + "\"pid\":" + process.pid() + ","
                    + "\"processTimeoutSeconds\":" + processTimeoutSeconds
            );

            logDiagnostic(
                "Workerprozess für Match " + matchNumber
                    + " gestartet. PID=" + process.pid()
            );

            boolean finished = process.waitFor(
                processTimeoutSeconds,
                TimeUnit.SECONDS
            );

            if (!finished) {
                appendToFile(
                    logFile,
                    "WORKER-PROZESS-TIMEOUT: Der Prozess lief länger als "
                        + processTimeoutSeconds + " Sekunden und wird beendet."
                );

                emitEvent(
                    "worker_process_timeout",
                    "\"matchNumber\":" + matchNumber + ","
                        + "\"pid\":" + process.pid() + ","
                        + "\"timeoutSeconds\":" + processTimeoutSeconds
                );

                logDiagnostic("Workerprozess-Timeout bei Match " + matchNumber);
                terminateProcessTree(process);

                double duration = (System.currentTimeMillis() - startTime) / 1000.0;
                return new MatchResult(matchNumber, "FAILED", "", "", "", "", duration);
            }

            int exitCode = process.exitValue();
            double duration = (System.currentTimeMillis() - startTime) / 1000.0;

            if (Files.exists(resultFile)) {
                Properties properties = new Properties();
                try (var input = Files.newInputStream(resultFile)) {
                    properties.load(input);
                }

                String status = properties.getProperty(
                    "status",
                    exitCode == 0 ? "INCOMPLETE" : "FAILED"
                );

                if (exitCode != 0 && "COMPLETED".equals(status)) {
                    status = "FAILED";
                }

                return new MatchResult(
                    matchNumber,
                    status,
                    properties.getProperty("winner", ""),
                    properties.getProperty("matchWinner", ""),
                    properties.getProperty("turns", ""),
                    properties.getProperty("decisions", ""),
                    duration
                );
            }

            appendToFile(
                logFile,
                System.lineSeparator()
                    + "WORKER FEHLER: Keine Ergebnisdatei vorhanden."
                    + System.lineSeparator()
                    + "Exit-Code: " + exitCode
            );

            return new MatchResult(matchNumber, "FAILED", "", "", "", "", duration);

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            double duration = (System.currentTimeMillis() - startTime) / 1000.0;
            appendToFile(logFile, "WORKER WURDE UNTERBROCHEN: " + e);
            return new MatchResult(matchNumber, "FAILED", "", "", "", "", duration);

        } catch (Throwable e) {
            double duration = (System.currentTimeMillis() - startTime) / 1000.0;
            appendToFile(
                logFile,
                "FEHLER BEIM STARTEN DES WORKERS:" + System.lineSeparator() + stackTrace(e)
            );
            logDiagnostic("Workerstart fehlgeschlagen für Match " + matchNumber + ": " + e);
            return new MatchResult(matchNumber, "FAILED", "", "", "", "", duration);

        } finally {
            if (process != null) {
                if (process.isAlive()) {
                    terminateProcessTree(process);
                } else {
                    unregisterProcess(process);
                }
            }
        }
    }

    // ============================================================
    // WORKER: GENAU EIN MATCH
    // ============================================================

    private static int runWorker(String[] args) {
        if (args.length < 8) {
            System.err.println("Ungültige Worker-Argumente.");
            return 1;
        }

        String ownName = args[1];
        String opponentName = args[2];
        int timeout = Integer.parseInt(args[3]);
        String testAiName = args[4];
        String opponentAiName = args[5];
        Path resultDir = Path.of(args[6]);
        int matchNumber = Integer.parseInt(args[7]);

        String matchId = String.format(Locale.ROOT, "%03d", matchNumber);
        Path gameLogFile = resultDir.resolve("match-" + matchId + "-gamelog.txt");
        Path resultFile = resultDir.resolve("match-" + matchId + "-result.properties");

        Properties properties = new Properties();
        properties.setProperty("status", "FAILED");
        properties.setProperty("winner", "");
        properties.setProperty("matchWinner", "");
        properties.setProperty("turns", "");
        properties.setProperty("decisions", "");

        int exitCode = 0;

        try {
            Files.createDirectories(resultDir);

            System.out.println("==================================");
            System.out.println("Commander Batch Worker");
            System.out.println("Match: " + matchNumber);
            System.out.println();
            System.out.println("Eigenes Deck: " + ownName);
            System.out.println("Testdeck-AI: " + testAiName);
            System.out.println();
            System.out.println("Gegnerdeck: " + opponentName);
            System.out.println("Gegner-AI: " + opponentAiName);
            System.out.println("==================================");
            System.out.println();
            System.out.println("Initialisiere NeoForge...");

            GuiBase.setInterface(new NeoGuiBase(new ConsoleUiDispatcher()));
            NeoBoot.loadEngine(null);

            Deck ownDeck = findCommanderDeck(ownName);
            Deck opponentDeck = findCommanderDeck(opponentName);

            if (ownDeck == null) {
                throw new IllegalArgumentException(
                    "Eigenes Commander-Deck nicht gefunden: " + ownName
                );
            }
            if (opponentDeck == null) {
                throw new IllegalArgumentException(
                    "Gegnerdeck nicht gefunden: " + opponentName
                );
            }

            System.out.println("Decks geladen.");

            // Sitz 0 = Gegnerdeck; Sitz 1 = eigenes Testdeck.
            NeoGame.Seating seating = new NeoGame.Seating() {
                @Override
                public EnumSet<GameType> variants() {
                    return EnumSet.of(NeoFormat.COMMANDER.getGameType());
                }

                @Override
                public RegisteredPlayer human(Deck deck, int index) {
                    return NeoFormat.COMMANDER.register(deck, index);
                }

                @Override
                public RegisteredPlayer opponent(int seat, Deck deck, int index) {
                    return NeoFormat.COMMANDER.register(deck, index);
                }

                @Override
                public LobbyPlayer player(int seat, String defaultName) {
                    LobbyPlayer ai = NeoPlayers.ai(seat, defaultName);
                    if (seat == 0) {
                        ai.setName(opponentAiName);
                    } else if (seat == 1) {
                        ai.setName(testAiName);
                    }
                    return ai;
                }
            };

            System.out.println("Starte AI-vs-AI-Match...");

            NeoGame.Result result = NeoGame.play(
                new Deck(ownDeck),
                1,
                NeoMatchUI.Mode.OBSERVE,
                timeout,
                false,
                null,
                null,
                true,
                NeoFormat.COMMANDER,
                List.of(new Deck(opponentDeck)),
                1,
                seating
            );

            properties.setProperty(
                "status",
                result.completed ? "COMPLETED" : "INCOMPLETE"
            );
            properties.setProperty("winner", String.valueOf(result.winner));
            properties.setProperty("matchWinner", String.valueOf(result.matchWinner));
            properties.setProperty("turns", String.valueOf(result.turns));
            properties.setProperty("decisions", String.valueOf(result.decisions));

            // Bewährte GameLog-Auslesemethode.
            StringBuilder gameLogText = new StringBuilder();

            if (result.lastGame != null && result.lastGame.getGame() != null) {
                GameLog gameLog = result.lastGame.getGame().getGameLog();

                if (gameLog != null) {
                    List<GameLogEntry> entries =
                        gameLog.getLogEntriesForVerbosity(GameLogVerbosity.HIGH);

                    for (GameLogEntry entry : entries) {
                        gameLogText.append('[')
                            .append(entry.type())
                            .append("] ")
                            .append(entry.message())
                            .append(System.lineSeparator());
                    }

                    System.out.println("GameLog-Einträge: " + entries.size());
                } else {
                    gameLogText.append("WARNUNG: GameLog-Objekt ist null.");
                }
            } else {
                gameLogText.append("WARNUNG: Kein letztes Spiel verfügbar.");
            }

            Files.writeString(
                gameLogFile,
                gameLogText.toString(),
                StandardCharsets.UTF_8
            );

            System.out.println("GameLog gespeichert: " + gameLogFile.getFileName());
            System.out.println();
            System.out.println("========== ERGEBNIS ==========");
            System.out.println("Abgeschlossen: " + result.completed);
            System.out.println("Sieger: " + result.winner);
            System.out.println("Match-Sieger: " + result.matchWinner);
            System.out.println("Züge: " + result.turns);
            System.out.println("Entscheidungen: " + result.decisions);
            System.out.println("==============================");

        } catch (Throwable e) {
            exitCode = 1;
            properties.setProperty("status", "FAILED");

            System.err.println();
            System.err.println("WORKER-FEHLER:");
            e.printStackTrace();

            try {
                Files.writeString(
                    gameLogFile,
                    "GameLog konnte nicht erstellt werden."
                        + System.lineSeparator()
                        + stackTrace(e),
                    StandardCharsets.UTF_8
                );
            } catch (Exception ignored) {
                // Ursprünglichen Fehler nicht überschreiben.
            }

        } finally {
            try {
                Files.createDirectories(resultDir);
                try (var output = Files.newOutputStream(resultFile)) {
                    properties.store(output, "Commander Batch Match " + matchNumber);
                }
            } catch (Exception e) {
                System.err.println("Ergebnisdatei konnte nicht geschrieben werden:");
                e.printStackTrace();
                exitCode = 1;
            }
        }

        return exitCode;
    }

    // ============================================================
    // DECK-SUCHE
    // ============================================================

    private static DeckProxy findCommanderDeckProxy(String name) {
        for (DeckProxy proxy : DeckProxy.getAllCommanderDecks()) {
            Deck deck = proxy.getDeck();
            if (deck == null) {
                continue;
            }

            if (deck.getName().equalsIgnoreCase(name)) {
                System.out.println(
                    "Deck gefunden: " + deck.getName()
                        + " [" + proxy.getPath() + "]"
                );
                return proxy;
            }
        }
        return null;
    }

    private static Deck findCommanderDeck(String name) {
        DeckProxy proxy = findCommanderDeckProxy(name);
        return proxy == null ? null : proxy.getDeck();
    }

    // ============================================================
    // HILFSFUNKTIONEN
    // ============================================================

    private static void appendToFile(Path file, String text) {
        try {
            Files.writeString(
                file,
                text + System.lineSeparator(),
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND
            );
        } catch (Exception e) {
            logDiagnostic(
                "Konnte nicht in " + file + " schreiben: " + e
            );
        }
    }

    private static String csv(String value) {
        if (value == null || value.equals("null")) {
            return "";
        }
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    // ============================================================
    // MATCH-ERGEBNIS
    // ============================================================

    private static class MatchResult {
        final int matchNumber;
        final String status;
        final String winner;
        final String matchWinner;
        final String turns;
        final String decisions;
        final double durationSeconds;

        MatchResult(
            int matchNumber,
            String status,
            String winner,
            String matchWinner,
            String turns,
            String decisions,
            double durationSeconds
        ) {
            this.matchNumber = matchNumber;
            this.status = status;
            this.winner = winner;
            this.matchWinner = matchWinner;
            this.turns = turns;
            this.decisions = decisions;
            this.durationSeconds = durationSeconds;
        }
    }
}
