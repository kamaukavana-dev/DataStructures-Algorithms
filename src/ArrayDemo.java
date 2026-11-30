import javafx.animation.AnimationTimer;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.ChoiceBox;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.Separator;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.ArcType;
import javafx.stage.Stage;

import java.nio.charset.StandardCharsets;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Deque;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class TelemetryConsoleApp extends Application {

    private static final int HISTORY_LIMIT = 60;
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");

    private final ObservableList<JobRecord> jobs = FXCollections.observableArrayList();
    private final Deque<Double> throughputHistory = new ArrayDeque<>(HISTORY_LIMIT);
    private final Random random = new Random();
    private final AtomicInteger jobCounter = new AtomicInteger(100);

    private ScheduledExecutorService workerPool;
    private AnimationTimer renderTimer;

    private volatile double currentLoad = 0.28;
    private volatile double currentThroughput = 140.0;

    @Override
    public void start(Stage stage) {
        seedInitialData();

        Label titleLabel = new Label("SYSTEM TELEMETRY & JOB DISPATCHER");
        titleLabel.getStyleClass().add("header-title");

        Label statusBadge = new Label("STREAMING");
        statusBadge.getStyleClass().add("status-pill");

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Button toggleStreamBtn = new Button("Pause Stream");
        Button burstBtn = new Button("Trigger Burst");
        burstBtn.getStyleClass().add("accent-btn");

        HBox topBar = new HBox(12, titleLabel, statusBadge, spacer, burstBtn, toggleStreamBtn);
        topBar.setAlignment(Pos.CENTER_LEFT);
        topBar.setPadding(new Insets(14, 18, 14, 18));
        topBar.getStyleClass().add("top-bar");

        // Left panel: Custom Canvas telemetry visualizer + reactive metrics
        Canvas telemetryCanvas = new Canvas(440, 230);
        ProgressBar loadBar = new ProgressBar();
        loadBar.setMaxWidth(Double.MAX_VALUE);
        loadBar.progressProperty().bind(Bindings.createDoubleBinding(
                () -> Math.min(1.0, Math.max(0.0, currentLoad)),
                jobs
        ));

        Label queuedCountLabel = new Label();
        queuedCountLabel.textProperty().bind(Bindings.format(
                "Queued Jobs: %d",
                Bindings.size(jobs.filtered(j -> "QUEUED".equals(j.getStatus())))
        ));

        Label doneCountLabel = new Label();
        doneCountLabel.textProperty().bind(Bindings.format(
                "Completed: %d",
                Bindings.size(jobs.filtered(j -> "COMPLETED".equals(j.getStatus())))
        ));

        HBox countersRow = new HBox(20, queuedCountLabel, doneCountLabel);
        countersRow.getStyleClass().add("metrics-row");

        VBox leftPanel = new VBox(
                12,
                sectionLabel("LIVE THROUGHPUT & CPU PRESSURE"),
                telemetryCanvas,
                new Label("Aggregate Worker Pressure"),
                loadBar,
                countersRow
        );
        leftPanel.setPadding(new Insets(16));
        leftPanel.setPrefWidth(470);
        leftPanel.getStyleClass().add("card");

        // Right panel: Interactive job submission + live TableView
        TextField taskNameInput = new TextField();
        taskNameInput.setPromptText("Task name (e.g., index-shard-04)");
        HBox.setHgrow(taskNameInput, Priority.ALWAYS);

        ChoiceBox<String> priorityBox = new ChoiceBox<>(
                FXCollections.observableArrayList("HIGH", "NORMAL", "LOW")
        );
        priorityBox.setValue("NORMAL");

        Button enqueueBtn = new Button("Enqueue");
        enqueueBtn.getStyleClass().add("accent-btn");

        HBox formRow = new HBox(8, taskNameInput, priorityBox, enqueueBtn);

        TableView<JobRecord> table = buildJobTable();
        VBox.setVgrow(table, Priority.ALWAYS);

        Button clearCompletedBtn = new Button("Purge Completed");
        clearCompletedBtn.setOnAction(e -> jobs.removeIf(j -> "COMPLETED".equals(j.getStatus())));

        HBox tableFooter = new HBox(clearCompletedBtn);
        tableFooter.setAlignment(Pos.CENTER_RIGHT);

        VBox rightPanel = new VBox(
                12,
                sectionLabel("DISPATCH QUEUE"),
                formRow,
                table,
                tableFooter
        );
        rightPanel.setPadding(new Insets(16));
        rightPanel.getStyleClass().add("card");
        HBox.setHgrow(rightPanel, Priority.ALWAYS);

        HBox mainContent = new HBox(16, leftPanel, rightPanel);
        mainContent.setPadding(new Insets(16));
        BorderPane.setMargin(mainContent, new Insets(0));

        BorderPane root = new BorderPane();
        root.setTop(topBar);
        root.setCenter(mainContent);

        Scene scene = new Scene(root, 1080, 620);
        scene.getStylesheets().add(buildInlineStylesheet());

        // Event wiring
        Runnable addTaskAction = () -> {
            String raw = taskNameInput.getText().trim();
            String name = raw.isEmpty() ? "worker-task-" + jobCounter.incrementAndGet() : raw;
            int costMs = switch (priorityBox.getValue()) {
                case "HIGH" -> 1200 + random.nextInt(800);
                case "LOW" -> 3200 + random.nextInt(2000);
                default -> 2000 + random.nextInt(1400);
            };
            jobs.add(0, new JobRecord(
                    "JOB-" + jobCounter.incrementAndGet(),
                    name,
                    priorityBox.getValue(),
                    "QUEUED",
                    0,
                    costMs,
                    LocalTime.now().format(TIME_FMT)
            ));
            taskNameInput.clear();
        };

        enqueueBtn.setOnAction(e -> addTaskAction.run());
        taskNameInput.setOnAction(e -> addTaskAction.run());

        burstBtn.setOnAction(e -> {
            for (int i = 0; i < 6; i++) {
                jobs.add(0, new JobRecord(
                        "JOB-" + jobCounter.incrementAndGet(),
                        "burst-batch-" + (i + 1),
                        i < 2 ? "HIGH" : "NORMAL",
                        "QUEUED",
                        0,
                        1500 + random.nextInt(1500),
                        LocalTime.now().format(TIME_FMT)
                ));
            }
            currentThroughput = Math.min(950.0, currentThroughput + 220.0);
        });

        final boolean[] streaming = {true};
        toggleStreamBtn.setOnAction(e -> {
            streaming[0] = !streaming[0];
            if (streaming[0]) {
                toggleStreamBtn.setText("Pause Stream");
                statusBadge.setText("STREAMING");
                statusBadge.getStyleClass().remove("paused");
                renderTimer.start();
            } else {
                toggleStreamBtn.setText("Resume Stream");
                statusBadge.setText("PAUSED");
                if (!statusBadge.getStyleClass().contains("paused")) {
                    statusBadge.getStyleClass().add("paused");
                }
                renderTimer.stop();
            }
        });

        startBackgroundWorkers(streaming);
        startCanvasLoop(telemetryCanvas);

        stage.setTitle("JavaFX Telemetry & Task Scheduler Console");
        stage.setScene(scene);
        stage.show();
    }

    private TableView<JobRecord> buildJobTable() {
        TableView<JobRecord> table = new TableView<>(jobs);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);

        TableColumn<JobRecord, String> idCol = new TableColumn<>("ID");
        idCol.setCellValueFactory(d -> d.getValue().idProperty());
        idCol.setMaxWidth(110);

        TableColumn<JobRecord, String> nameCol = new TableColumn<>("Task");
        nameCol.setCellValueFactory(d -> d.getValue().nameProperty());

        TableColumn<JobRecord, String> prioCol = new TableColumn<>("Priority");
        prioCol.setCellValueFactory(d -> d.getValue().priorityProperty());
        prioCol.setMaxWidth(100);

        TableColumn<JobRecord, String> statusCol = new TableColumn<>("Status");
        statusCol.setCellValueFactory(d -> d.getValue().statusProperty());
        statusCol.setMaxWidth(125);

        TableColumn<JobRecord, Number> progCol = new TableColumn<>("Progress");
        progCol.setCellValueFactory(d -> d.getValue().progressProperty());
        progCol.setCellFactory(col -> new TableCell<>() {
            private final ProgressBar bar = new ProgressBar();

            @Override
            protected void updateItem(Number value, boolean empty) {
                super.updateItem(value, empty);
                if (empty || value == null) {
                    setGraphic(null);
                } else {
                    bar.setProgress(Math.min(1.0, value.doubleValue() / 100.0));
                    bar.setMaxWidth(Double.MAX_VALUE);
                    setGraphic(bar);
                }
            }
        });

        TableColumn<JobRecord, String> timeCol = new TableColumn<>("Created");
        timeCol.setCellValueFactory(d -> d.getValue().createdAtProperty());
        timeCol.setMaxWidth(95);

        table.getColumns().addAll(idCol, nameCol, prioCol, statusCol, progCol, timeCol);
        return table;
    }

    private void startBackgroundWorkers(boolean[] streaming) {
        workerPool = Executors.newScheduledThreadPool(2, r -> {
            Thread t = new Thread(r, "telemetry-worker");
            t.setDaemon(true);
            return t;
        });

        // Sampler: updates synthetic metrics and records throughput history
        workerPool.scheduleAtFixedRate(() -> {
            if (!streaming[0]) return;

            double delta = (random.nextDouble() - 0.48) * 75.0;
            currentThroughput = Math.max(40.0, Math.min(900.0, currentThroughput + delta));

            Platform.runLater(() -> {
                if (throughputHistory.size() >= HISTORY_LIMIT) {
                    throughputHistory.removeFirst();
                }
                throughputHistory.addLast(currentThroughput);
            });
        }, 0, 250, TimeUnit.MILLISECONDS);

        // Scheduler tick: advances running jobs and promotes queued jobs
        workerPool.scheduleAtFixedRate(() -> {
            if (!streaming[0]) return;

            Platform.runLater(() -> {
                int activeCount = 0;
                int queuedCount = 0;

                for (JobRecord job : jobs) {
                    String st = job.getStatus();
                    if ("RUNNING".equals(st)) {
                        activeCount++;
                        int step = Math.max(4, (int) (25000.0 / job.getDurationMs()));
                        int nextProg = Math.min(100, job.getProgress() + step);
                        job.setProgress(nextProg);
                        if (nextProg >= 100) {
                            job.setStatus("COMPLETED");
                        }
                    } else if ("QUEUED".equals(st)) {
                        queuedCount++;
                    }
                }

                // Allow up to 3 concurrent running jobs
                if (activeCount < 3 && queuedCount > 0) {
                    jobs.stream()
                            .filter(j -> "QUEUED".equals(j.getStatus()))
                            .findFirst()
                            .ifPresent(nextJob -> nextJob.setStatus("RUNNING"));
                }

                double targetLoad = Math.min(0.98, 0.12 + (activeCount * 0.22) + (queuedCount * 0.03));
                currentLoad = currentLoad * 0.75 + targetLoad * 0.25;
            });
        }, 250, 250, TimeUnit.MILLISECONDS);
    }

    private void startCanvasLoop(Canvas canvas) {
        renderTimer = new AnimationTimer() {
            @Override
            public void handle(long now) {
                drawTelemetry(canvas);
            }
        };
        renderTimer.start();
    }

    private void drawTelemetry(Canvas canvas) {
        GraphicsContext gc = canvas.getGraphicsContext2D();
        double w = canvas.getWidth();
        double h = canvas.getHeight();

        gc.clearRect(0, 0, w, h);
        gc.setFill(Color.web("#0f172a"));
        gc.fillRoundRect(0, 0, w, h, 10, 10);

        // Subtle horizontal grid lines
        gc.setStroke(Color.web("#1e293b"));
        gc.setLineWidth(1);
        for (int i = 1; i <= 4; i++) {
            double y = (h - 36) * i / 5.0 + 12;
            gc.strokeLine(16, y, w - 135, y);
        }

        // Sparkline plot on the left/center
        double plotLeft = 16;
        double plotRight = w - 140;
        double plotTop = 16;
        double plotHeight = h - 44;

        if (throughputHistory.size() > 1) {
            Double[] pts = throughputHistory.toArray(new Double[0]);
            gc.setStroke(Color.web("#38bdf8"));
            gc.setLineWidth(2.2);
            gc.beginPath();
            for (int i = 0; i < pts.length; i++) {
                double x = plotLeft + (plotRight - plotLeft) * i / (HISTORY_LIMIT - 1.0);
                double norm = Math.min(1.0, pts[i] / 900.0);
                double y = plotTop + plotHeight * (1.0 - norm);
                if (i == 0) gc.moveTo(x, y);
                else gc.lineTo(x, y);
            }
            gc.stroke();
        }

        gc.setFill(Color.web("#94a3b8"));
        gc.fillText(String.format("Throughput: %.0f req/s", currentThroughput), 16, h - 8);

        // Radial gauge on the right
        double cx = w - 66;
        double cy = h / 2.0 - 4;
        double radius = 40;

        gc.setStroke(Color.web("#1e293b"));
        gc.setLineWidth(8);
        gc.strokeOval(cx - radius, cy - radius, radius * 2, radius * 2);

        double angle = -360.0 * Math.min(1.0, Math.max(0.0, currentLoad));
        gc.setStroke(currentLoad > 0.75 ? Color.web("#f87171") : Color.web("#34d399"));
        gc.setLineWidth(8);
        gc.strokeArc(cx - radius, cy - radius, radius * 2, radius * 2, 90, angle, ArcType.OPEN);

        gc.setFill(Color.web("#f8fafc"));
        gc.fillText(String.format("%d%%", (int) Math.round(currentLoad * 100)), cx - 12, cy + 4);
        gc.setFill(Color.web("#94a3b8"));
        gc.fillText("Load", cx - 12, cy + radius + 18);
    }

    private void seedInitialData() {
        for (int i = 0; i < HISTORY_LIMIT; i++) {
            throughputHistory.addLast(130.0 + random.nextDouble() * 80.0);
        }
        jobs.addAll(
                new JobRecord("JOB-101", "ingest-clickstream", "HIGH", "RUNNING", 35, 2200, LocalTime.now().format(TIME_FMT)),
                new JobRecord("JOB-102", "rebuild-search-index", "NORMAL", "QUEUED", 0, 2800, LocalTime.now().format(TIME_FMT)),
                new JobRecord("JOB-103", "compact-wal-segments", "LOW", "QUEUED", 0, 3600, LocalTime.now().format(TIME_FMT)),
                new JobRecord("JOB-100", "warm-auth-cache", "HIGH", "COMPLETED", 100, 1200, LocalTime.now().format(TIME_FMT))
        );
    }

    private Label sectionLabel(String text) {
        Label lbl = new Label(text);
        lbl.getStyleClass().add("section-title");
        return lbl;
    }

    private String buildInlineStylesheet() {
        String css = """
                .root {
                    -fx-background-color: #0b1120;
                    -fx-font-family: "Inter", "Segoe UI", "Ubuntu", sans-serif;
                    -fx-text-fill: #e2e8f0;
                }
                .top-bar {
                    -fx-background-color: #111827;
                    -fx-border-color: #1e293b;
                    -fx-border-width: 0 0 1 0;
                }
                .header-title {
                    -fx-font-size: 15px;
                    -fx-font-weight: bold;
                    -fx-text-fill: #f8fafc;
                }
                .section-title {
                    -fx-font-size: 11px;
                    -fx-font-weight: bold;
                    -fx-text-fill: #94a3b8;
                }
                .status-pill {
                    -fx-background-color: #064e3b;
                    -fx-text-fill: #6ee7b7;
                    -fx-padding: 3 9 3 9;
                    -fx-background-radius: 12;
                    -fx-font-size: 11px;
                    -fx-font-weight: bold;
                }
                .status-pill.paused {
                    -fx-background-color: #451a03;
                    -fx-text-fill: #fcd34d;
                }
                .card {
                    -fx-background-color: #111827;
                    -fx-background-radius: 10;
                    -fx-border-color: #1e293b;
                    -fx-border-radius: 10;
                }
                .metrics-row .label {
                    -fx-text-fill: #cbd5e1;
                    -fx-font-weight: bold;
                }
                .button {
                    -fx-background-color: #1e293b;
                    -fx-text-fill: #f1f5f9;
                    -fx-background-radius: 6;
                    -fx-cursor: hand;
                    -fx-padding: 7 13 7 13;
                }
                .button:hover {
                    -fx-background-color: #334155;
                }
                .accent-btn {
                    -fx-background-color: #0284c7;
                    -fx-text-fill: white;
                    -fx-font-weight: bold;
                }
                .accent-btn:hover {
                    -fx-background-color: #0369a1;
                }
                .text-field, .choice-box {
                    -fx-background-color: #0f172a;
                    -fx-text-fill: #f8fafc;
                    -fx-border-color: #334155;
                    -fx-border-radius: 6;
                    -fx-background-radius: 6;
                }
                .table-view {
                    -fx-background-color: #0f172a;
                    -fx-border-color: #1e293b;
                    -fx-border-radius: 6;
                }
                .table-view .column-header-background {
                    -fx-background-color: #1e293b;
                }
                .table-view .column-header .label {
                    -fx-text-fill: #cbd5e1;
                    -fx-font-weight: bold;
                }
                .table-view .table-cell {
                    -fx-text-fill: #e2e8f0;
                }
                """;
        return "data:text/css;base64," + Base64.getEncoder().encodeToString(css.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public void stop() {
        if (renderTimer != null) renderTimer.stop();
        if (workerPool != null) workerPool.shutdownNow();
    }

    public static void main(String[] args) {
        launch(args);
    }

    public static class JobRecord {
        private final StringProperty id = new SimpleStringProperty();
        private final StringProperty name = new SimpleStringProperty();
        private final StringProperty priority = new SimpleStringProperty();
        private final StringProperty status = new SimpleStringProperty();
        private final IntegerProperty progress = new SimpleIntegerProperty();
        private final int durationMs;
        private final StringProperty createdAt = new SimpleStringProperty();

        public JobRecord(String id, String name, String priority, String status, int progress, int durationMs, String createdAt) {
            this.id.set(id);
            this.name.set(name);
            this.priority.set(priority);
            this.status.set(status);
            this.progress.set(progress);
            this.durationMs = durationMs;
            this.createdAt.set(createdAt);
        }

        public String getStatus() { return status.get(); }
        public void setStatus(String val) { status.set(val); }
        public StringProperty statusProperty() { return status; }

        public int getProgress() { return progress.get(); }
        public void setProgress(int val) { progress.set(val); }
        public IntegerProperty progressProperty() { return progress; }

        public int getDurationMs() { return durationMs; }

        public StringProperty idProperty() { return id; }
        public StringProperty nameProperty() { return name; }
        public StringProperty priorityProperty() { return priority; }
        public StringProperty createdAtProperty() { return createdAt; }
    }
}