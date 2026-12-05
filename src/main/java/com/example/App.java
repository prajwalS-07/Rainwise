package com.example;

import core.Building;
import core.HarvestCalculator;
import javafx.application.Application;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.geometry.Side;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.ScrollEvent;
import javafx.scene.chart.BarChart;
import javafx.scene.chart.CategoryAxis;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.layout.*;
import javafx.stage.Stage;
import javafx.util.Duration;
import javafx.util.StringConverter;

import java.sql.SQLException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.IdentityHashMap;
import java.util.Map;

public class App extends Application {
    private static final Map<String, Double> SURFACES = new LinkedHashMap<>();
    static {
        SURFACES.put("Roofs, Steeply Sloping", 0.925);
        SURFACES.put("Roofs, Small Flat", 0.925);
        SURFACES.put("Roofs, Large Flat", 0.85);
        SURFACES.put("Concrete", 0.825);
        SURFACES.put("Asphalt", 0.825);
        SURFACES.put("Gravel", 0.55);
        SURFACES.put("Earth", 0.50);
        SURFACES.put("Grass, Good Condition", 0.395);
    }

    private final Database database = new Database();
    private final Button connectionStatus = new Button("Connecting to PostgreSQL…");
    private final Label message = new Label();
    private final HBox toast = new HBox(16, message);
    private final TableView<Database.BuildingRow> buildingsTable = new TableView<>();
    private final TableView<Database.RainRow> rainfallTable = new TableView<>();
    private final ListView<Database.AnalyticsRow> analyticsList = new ListView<>();
    private final ComboBox<String> analyticsPeriod = new ComboBox<>(FXCollections.observableArrayList("1 day", "1 week", "1 month", "Custom"));
    private BarChart<String, Number> analyticsChart;
    private final Label analyticsTotals = new Label("Rain collected: 0 L   |   Water used: 0 L");
    private final ComboBox<Database.BuildingRow> rainfallBuilding = new ComboBox<>();
    private final ComboBox<Database.BuildingRow> usageBuilding = new ComboBox<>();
    private final Label overflowPreview = new Label("Estimated overflow · enter rainfall to preview");
    private VBox dashboardContent;
    private TilePane dashboardCards;
    private TabPane navigationTabs;
    private final Map<TextField, Label> fieldErrors = new IdentityHashMap<>();
    private final Map<String, Database.BuildingRow> buildingCache = new LinkedHashMap<>();
    private LocalDate analyticsStart;
    private LocalDate analyticsEndExclusive;
    private String expandedBuildingId;
    private String simpleAnalyticsPeriod = "1 month";
    private Timeline toastTimeout;
    private boolean schemaReady;

    @Override
    public void start(Stage stage) {
        try {
            database.initialize();
            schemaReady = true;
            connectionStatus.setText("Connected · PostgreSQL");
            connectionStatus.getStyleClass().add("status-connected");
        } catch (SQLException e) {
            connectionStatus.setText("Unavailable · click to refresh");
            connectionStatus.getStyleClass().add("status-error");
        }

        BorderPane root = new BorderPane();
        root.getStyleClass().add("app-root");
        root.setTop(header());
        navigationTabs = new TabPane();
        navigationTabs.getTabs().addAll(
                tab("Overview", overview()),
                tab("Buildings", buildingsView()),
                tab("Rainfall & usage", recordsView()));
        root.setCenter(navigationTabs);
        toast.getStyleClass().add("toast"); toast.setAlignment(Pos.CENTER_LEFT);
        message.getStyleClass().add("message-bar"); HBox.setHgrow(message, Priority.ALWAYS);
        StackPane toastHost = new StackPane(toast); toastHost.setAlignment(Pos.CENTER);
        root.setBottom(toastHost); toast.setVisible(false); toast.setManaged(false);
        BorderPane.setMargin(navigationTabs, new Insets(16, 32, 24, 32));

        Scene scene = new Scene(root, 1184, 792);
        scene.getStylesheets().add(getClass().getResource("/com/example/app.css").toExternalForm());
        stage.setTitle("Rainwise · Harvest monitor");
        stage.setMinWidth(720);
        stage.setMinHeight(560);
        stage.setScene(scene);
        Runnable resizeLayout = () -> {
            double width = scene.getWidth(), height = scene.getHeight();
            root.getStyleClass().removeAll("compact-window", "regular-window", "large-window");
            root.getStyleClass().add(width < 900 || height < 640 ? "compact-window" : width > 1450 ? "large-window" : "regular-window");
            if (analyticsChart != null) {
                double chartHeight = Math.max(210, Math.min(320, height * 0.35));
                analyticsChart.setPrefHeight(chartHeight);
                analyticsList.setPrefHeight(chartHeight);
            }
        };
        scene.widthProperty().addListener((o, old, value) -> resizeLayout.run());
        scene.heightProperty().addListener((o, old, value) -> resizeLayout.run());
        resizeLayout.run();
        stage.show();
        refreshAll();
    }

    private Node header() {
        HBox brand = new HBox(12);
        brand.setAlignment(Pos.CENTER_LEFT);
        Label mark = new Label("R");
        mark.getStyleClass().add("brand-mark");
        VBox title = new VBox(2, new Label("RainWise"), new Label("A clear view of every drop"));
        title.getChildren().get(0).getStyleClass().add("brand-title");
        title.getChildren().get(1).getStyleClass().add("brand-subtitle");
        brand.getChildren().addAll(mark, title);
        Region spacer = new Region(); HBox.setHgrow(spacer, Priority.ALWAYS);
        Button refresh = new Button("↻  Refresh data");
        refresh.getStyleClass().add("quiet-button"); refresh.setOnAction(e -> refreshAll());
        Button addBuilding = new Button("⌂  +  Add building");
        addBuilding.getStyleClass().add("add-building-button");
        addBuilding.setOnAction(e -> { if (navigationTabs != null) navigationTabs.getSelectionModel().select(1); });
        connectionStatus.setGraphic(new Label("⌁"));
        connectionStatus.setOnAction(e -> refreshAll());
        VBox status = new VBox(4, connectionStatus, new Label("Database connection"));
        status.setAlignment(Pos.CENTER_RIGHT);
        status.getChildren().get(1).getStyleClass().add("muted");
        HBox bar = new HBox(16, brand, spacer, addBuilding, refresh, status);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(16, 32, 16, 32));
        bar.getStyleClass().add("topbar");
        return bar;
    }

    private Tab tab(String name, Node content) {
        ScrollPane page = new ScrollPane(content);
        page.setFitToWidth(true);
        page.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        page.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        page.getStyleClass().add("page-scroll");
        page.addEventFilter(ScrollEvent.SCROLL, event -> {
            if (event.isControlDown()) return;
            Node target = event.getTarget() instanceof Node node ? node : null;
            for (Node node = target; node != null && node != page; node = node.getParent()) {
                if (node instanceof ListView<?> || node instanceof TableView<?> || node instanceof ComboBoxBase<?> || node instanceof TextInputControl) return;
            }
            double overflow = content.getLayoutBounds().getHeight() - page.getViewportBounds().getHeight();
            if (overflow > 0) {
                page.setVvalue(Math.max(0, Math.min(1, page.getVvalue() - event.getDeltaY() * 1.7 / overflow)));
                event.consume();
            }
        });
        Tab tab = new Tab(name, page); tab.setClosable(false); return tab;
    }

    private Node overview() {
        dashboardContent = new VBox(16);
        dashboardContent.setPadding(new Insets(16, 8, 16, 8));
        dashboardCards = new TilePane(); dashboardCards.setHgap(16); dashboardCards.setVgap(16);
        dashboardCards.setPrefColumns(4); dashboardCards.setPrefTileWidth(240); dashboardCards.setPrefTileHeight(112);
        dashboardCards.getChildren().addAll(metricCard("REGISTERED BUILDINGS", "—", "Buildings in your portfolio", "aqua"),
                metricCard("TOTAL ROOF AREA", "—", "Square metres connected", "blue"),
                metricCard("TOTAL RAINFALL", "—", "Millimetres recorded overall", "gold"),
                metricCard("HARVEST POTENTIAL", "—", "Estimated litres overall", "green"));

        CategoryAxis xAxis = new CategoryAxis(); xAxis.setLabel("Building");
        xAxis.setTickLabelsVisible(true); xAxis.setTickMarkVisible(true);
        NumberAxis yAxis = new NumberAxis(); yAxis.setLabel("Litres (log scale)"); yAxis.setForceZeroInRange(true);
        yAxis.setTickLabelsVisible(true); yAxis.setTickMarkVisible(true);
        yAxis.setTickLabelFormatter(new StringConverter<>() {
            @Override public String toString(Number value) { return formatLogTick(value.doubleValue()); }
            @Override public Number fromString(String value) { return 0; }
        });
        analyticsChart = new BarChart<>(xAxis, yAxis);
        analyticsChart.setAnimated(false); analyticsChart.setLegendVisible(true); analyticsChart.setLegendSide(Side.BOTTOM);
        analyticsChart.setCategoryGap(28); analyticsChart.setBarGap(12);
        configureAnalyticsList();
        analyticsPeriod.setValue("1 month"); analyticsPeriod.getStyleClass().add("input");
        analyticsPeriod.setOnAction(e -> loadAnalytics());
        Button customRange = new Button("Custom dates"); customRange.getStyleClass().add("quiet-button");
        customRange.setOnAction(e -> chooseAnalyticsRange());
        HBox chartHeader = new HBox(16, new Label("Buildings analytics"), new Region(), analyticsPeriod, customRange);
        chartHeader.setAlignment(Pos.CENTER_LEFT); HBox.setHgrow(chartHeader.getChildren().get(1), Priority.ALWAYS);
        chartHeader.getChildren().get(0).getStyleClass().add("section-title");
        VBox chartPanel = new VBox(8, analyticsChart, analyticsTotals);
        analyticsTotals.getStyleClass().add("analytics-totals");
        VBox.setVgrow(analyticsChart, Priority.ALWAYS);
        HBox analyticsContent = new HBox(16, analyticsList, chartPanel);
        analyticsList.setPrefWidth(360); analyticsList.setMinWidth(280); analyticsList.setMaxWidth(400);
        HBox.setHgrow(chartPanel, Priority.ALWAYS); chartPanel.setMaxWidth(Double.MAX_VALUE);
        VBox analytics = new VBox(12, chartHeader, analyticsContent); analytics.getStyleClass().add("panel");
        dashboardContent.getChildren().addAll(analytics, dashboardCards);
        return dashboardContent;
    }

    private void openSelectedBuilding(Database.AnalyticsRow selected) {
        if (selected == null) return;
        navigationTabs.getSelectionModel().select(1);
        buildingsTable.getItems().stream().filter(row -> row.id().equals(selected.id())).findFirst().ifPresent(row -> {
            buildingsTable.getSelectionModel().select(row); buildingsTable.scrollTo(row);
        });
    }

    private void configureAnalyticsList() {
        analyticsList.setCellFactory(list -> new BuildingAnalyticsCell());
        analyticsList.setPlaceholder(new Label("Add a building to see its analytics."));
        analyticsList.getStyleClass().add("building-list");
    }

    private final class BuildingAnalyticsCell extends ListCell<Database.AnalyticsRow> {
        @Override protected void updateItem(Database.AnalyticsRow row, boolean empty) {
            super.updateItem(row, empty);
            if (empty || row == null) { setGraphic(null); setText(null); return; }
            Database.BuildingRow building = buildingCache.get(row.id());
            VBox card = new VBox(8); card.getStyleClass().add("building-item");
            VBox summary = new VBox(4);
            Label name = new Label("🏢  " + row.building()); name.getStyleClass().add("building-name");
            Label serial = new Label("🔢  Building ID  " + row.id()); serial.getStyleClass().add("building-serial");
            Label rainLine = new Label("🌧️  Collected  " + fmt(row.harvested()) + " L");
            Label usageLine = new Label("🚰  Used  " + fmt(row.usage()) + " L");
            Label savedLine = new Label("💧  Saved  " + fmt(row.harvested() - row.usage()) + " L");
            summary.getChildren().addAll(name, serial);
            rainLine.getStyleClass().add("building-detail"); usageLine.getStyleClass().add("building-detail");
            savedLine.getStyleClass().add(row.harvested() - row.usage() >= 0 ? "balance-positive" : "balance-negative");
            card.getChildren().addAll(summary, rainLine, usageLine, savedLine);
            boolean expanded = row.id().equals(expandedBuildingId);
            if (expanded && building != null) {
                Label roof = new Label("📐  Roof area  " + fmt(building.area()) + " m²  ·  Surface  " + building.surface());
                Label runoff = new Label("💦  Runoff coefficient  " + fmt(building.runoff()));
                Label location = new Label("📍  " + building.location());
                Label tank = new Label("🛢️  Tank  " + fmt(building.tankCapacity()) + " L  ·  Current level  " + fmt(building.waterLevel()) + " L");
                roof.getStyleClass().add("building-detail"); runoff.getStyleClass().add("building-detail");
                location.getStyleClass().add("building-detail"); tank.getStyleClass().add("building-detail");
                Button edit = new Button("Edit"); edit.getStyleClass().add("quiet-button"); edit.setOnAction(e -> openSelectedBuilding(row));
                edit.setOnMouseClicked(e -> e.consume());
                HBox actions = new HBox(8, edit);
                card.getChildren().addAll(roof, runoff, location, tank, actions);
                card.getStyleClass().add("building-item-expanded");
            }
            card.setOnMouseClicked(e -> {
                expandedBuildingId = expanded ? null : row.id();
                analyticsList.getSelectionModel().select(row); analyticsList.refresh();
            });
            setGraphic(card); setText(null);
        }
    }

    private void loadAnalytics() {
        String period = analyticsPeriod.getValue() == null ? simpleAnalyticsPeriod : analyticsPeriod.getValue();
        if ("Custom".equals(period)) { chooseAnalyticsRange(); return; }
        simpleAnalyticsPeriod = period;
        int days = switch (period) {
            case "1 day" -> 1; case "1 week" -> 7; default -> 30;
        };
        showAnalytics(LocalDate.now().minusDays(days - 1L), LocalDate.now().plusDays(1));
    }

    private void chooseAnalyticsRange() {
        DatePicker from = new DatePicker(LocalDate.now().minusDays(6)), to = new DatePicker(LocalDate.now());
        Dialog<ButtonType> dialog = new Dialog<>(); dialog.setTitle("Choose analytics dates");
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        VBox content = new VBox(16, labeled("From", from), labeled("To", to)); content.setPadding(new Insets(24)); dialog.getDialogPane().setContent(content);
        if (dialog.showAndWait().filter(ButtonType.OK::equals).isEmpty()) { analyticsPeriod.setValue(simpleAnalyticsPeriod); return; }
        if (from.getValue() == null || to.getValue() == null || to.getValue().isBefore(from.getValue())) {
            notify("Choose a valid date range."); analyticsPeriod.setValue(simpleAnalyticsPeriod); return;
        }
        if (ChronoUnit.DAYS.between(from.getValue(), to.getValue()) >= 30) {
            notify("Choose a range of at most 30 days."); analyticsPeriod.setValue(simpleAnalyticsPeriod); return;
        }
        showAnalytics(from.getValue(), to.getValue().plusDays(1));
    }

    private void showAnalytics(LocalDate start, LocalDate endExclusive) {
        try {
            analyticsStart = start; analyticsEndExclusive = endExclusive;
            var rows = database.analytics(start, endExclusive); analyticsList.setItems(FXCollections.observableArrayList(rows));
            CategoryAxis categories = (CategoryAxis) analyticsChart.getXAxis();
            categories.setCategories(FXCollections.observableArrayList(rows.stream()
                    .map(row -> row.building() + " · " + row.id()).toList()));
            analyticsTotals.setText(rows.size() + " buildings   ·   🌧️  Total collected  "
                    + fmt(rows.stream().mapToDouble(Database.AnalyticsRow::harvested).sum())
                    + " L       🚰  Total used  " + fmt(rows.stream().mapToDouble(Database.AnalyticsRow::usage).sum()) + " L");
            XYChart.Series<String, Number> rain = new XYChart.Series<>(); rain.setName("Rain collected");
            XYChart.Series<String, Number> used = new XYChart.Series<>(); used.setName("Water used");
            rows.forEach(row -> {
                String category = row.building() + " · " + row.id();
                XYChart.Data<String, Number> rainBar = new XYChart.Data<>(category, logLitres(row.harvested()));
                XYChart.Data<String, Number> usageBar = new XYChart.Data<>(category, logLitres(row.usage()));
                rainBar.nodeProperty().addListener((observable, oldNode, node) -> { if (node != null) {
                    Tooltip.install(node, new Tooltip(row.building() + " · Rain collected: " + fmt(row.harvested()) + " L"));
                    node.setOnMouseClicked(e -> selectAnalyticsRow(row));
                }});
                usageBar.nodeProperty().addListener((observable, oldNode, node) -> { if (node != null) {
                    Tooltip.install(node, new Tooltip(row.building() + " · Water used: " + fmt(row.usage()) + " L"));
                    node.setOnMouseClicked(e -> selectAnalyticsRow(row));
                }});
                rain.getData().add(rainBar); used.getData().add(usageBar);
            });
            analyticsChart.getData().setAll(rain, used);
            analyticsList.refresh();
        } catch (SQLException e) { notifyError(e); }
    }

    private void selectAnalyticsRow(Database.AnalyticsRow row) {
        expandedBuildingId = row.id();
        analyticsList.getSelectionModel().select(row);
        analyticsList.scrollTo(row);
        analyticsList.refresh();
    }

    private double logLitres(double litres) {
        return Math.log10(Math.max(0, litres) + 1);
    }

    private String formatLogTick(double logValue) {
        double litres = Math.pow(10, logValue) - 1;
        if (litres >= 1_000_000) return String.format("%.1fM", litres / 1_000_000);
        if (litres >= 1_000) return String.format("%.1fk", litres / 1_000);
        return String.format("%.0f", litres);
    }

    private VBox metricCard(String label, String value, String detail, String color) {
        Label cap = new Label(label); cap.getStyleClass().add("metric-label");
        Label number = new Label(value); number.getStyleClass().addAll("metric-value", color);
        Label note = new Label(detail); note.getStyleClass().add("muted");
        VBox card = new VBox(8, cap, number, note); card.getStyleClass().add("metric-card");
        card.setMinWidth(180); return card;
    }

    private Node buildingsView() {
        Label title = new Label("Buildings"); title.getStyleClass().add("page-title");
        Label sub = new Label("Register a roof and its connected storage tank. Select a row to edit it."); sub.getStyleClass().add("muted");
        VBox form = new VBox(12); form.getStyleClass().add("panel"); form.setPrefWidth(384); form.setMinWidth(360);
        Label formTitle = new Label("Building details"); formTitle.getStyleClass().add("section-title");
        final String[] editingId = {null};
        TextField name = field("Building name");
        TextField location = field("City or town, country");
        TextField area = field("Roof area in m²");
        ComboBox<String> surface = new ComboBox<>(FXCollections.observableArrayList(SURFACES.keySet()));
        surface.setPromptText("Roof / surface type"); surface.setMaxWidth(Double.MAX_VALUE); surface.getStyleClass().add("input");
        CheckBox directRunoff = new CheckBox("I know the runoff coefficient");
        TextField directCoefficient = field("Runoff coefficient (0 to 1)"); directCoefficient.setDisable(true);
        directRunoff.setOnAction(e -> { surface.setDisable(directRunoff.isSelected()); directCoefficient.setDisable(!directRunoff.isSelected()); });
        TextField capacity = field("Tank capacity (litres)");
        TextField level = field("Current water level (litres)");
        Label coeff = new Label("Runoff coefficient is selected from surface type."); coeff.getStyleClass().add("muted"); coeff.setWrapText(true);
        Button save = new Button("Save building"); save.getStyleClass().add("primary-button"); save.setMaxWidth(Double.MAX_VALUE);
        Button clear = new Button("Clear form"); clear.getStyleClass().add("quiet-button"); clear.setMaxWidth(Double.MAX_VALUE);
        Button delete = new Button("Delete selected building"); delete.getStyleClass().add("quiet-button"); delete.setMaxWidth(Double.MAX_VALUE);
        delete.setOnAction(e -> {
            if (editingId[0] == null) { notify("Select a building from the list to delete it."); return; }
            String id = editingId[0];
            try {
                if (!database.buildingExists(id)) {
                    editingId[0] = null;
                    name.clear(); location.clear(); area.clear(); capacity.clear(); level.clear(); surface.getSelectionModel().clearSelection();
                    buildingsTable.getSelectionModel().clearSelection();
                    refreshAll(); notify("Building " + id + " not found. It may already have been deleted.");
                    return;
                }
                Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
                        "Delete this building and all its rainfall and usage records? This cannot be undone.", ButtonType.OK, ButtonType.CANCEL);
                confirm.setHeaderText("Delete building");
                if (confirm.showAndWait().filter(ButtonType.OK::equals).isEmpty()) { notify("Delete cancelled."); return; }
                database.deleteBuilding(id);
                editingId[0] = null;
                name.clear(); location.clear(); area.clear(); capacity.clear(); level.clear(); surface.getSelectionModel().clearSelection();
                buildingsTable.getSelectionModel().clearSelection();
                refreshAll(); showToast("Building " + id + " deleted.");
            } catch (Exception ex) { notify("Could not delete building: " + (ex.getMessage() == null ? "Unknown error." : ex.getMessage())); }
        });
        surface.setOnAction(e -> coeff.setText(String.format("Runoff coefficient · %.3f", SURFACES.get(surface.getValue()))));
        save.setOnAction(e -> {
            try {
                String buildingName = required(name, "Building name");
                String buildingLocation = required(location, "Location");
                String selectedSurface = directRunoff.isSelected() ? "Custom" : surface.getValue();
                if (!directRunoff.isSelected() && selectedSurface == null) throw new IllegalArgumentException("Choose a roof surface type.");
                double roof = positive(area, "Roof area", false);
                double tank = positive(capacity, "Tank capacity", true);
                double water = positive(level, "Water level", true);
                if (water > tank) { markInput(level, false, "Water level cannot exceed tank capacity."); throw new IllegalArgumentException("Water level cannot exceed tank capacity."); }
                if (buildingName.length() > 100) { markInput(name, false, "Building name must be 100 characters or fewer."); throw new IllegalArgumentException("Building name must be 100 characters or fewer."); }
                if (buildingLocation.length() > 160) { markInput(location, false, "Location must be 160 characters or fewer."); throw new IllegalArgumentException("Location must be 160 characters or fewer."); }
                double coefficient = directRunoff.isSelected() ? positive(directCoefficient, "Runoff coefficient", false) : SURFACES.get(selectedSurface);
                if (coefficient > 1) { markInput(directCoefficient, false, "Runoff coefficient must be at most 1."); throw new IllegalArgumentException("Runoff coefficient must be at most 1."); }
                Building building = new Building(buildingName, roof, coefficient);
                String savedId = database.saveBuilding(editingId[0], building.getBuildingName(), buildingLocation, building.getRoofArea(),
                        selectedSurface, building.getRunOff(), tank, water);
                editingId[0] = null;
                refreshAll(); showToast("Building saved. ID " + savedId + ".");
            } catch (Exception ex) { notifyError(ex); }
        });
        clear.setOnAction(e -> { editingId[0] = null; name.clear(); location.clear(); area.clear(); capacity.clear(); level.clear(); surface.getSelectionModel().clearSelection(); buildingsTable.getSelectionModel().clearSelection(); });
        form.getChildren().addAll(formTitle, labeled("Name", name), labeled("City / town and country", location), labeled("Roof area", area),
                labeled("Surface type", surface), directRunoff, labeled("Runoff coefficient", directCoefficient), coeff,
                labeled("Tank capacity", capacity), labeled("Current level", level), save, clear, delete);

        configureBuildingsTable();
        buildingsTable.setPlaceholder(new Label("No buildings yet. Add your first one here."));
        buildingsTable.getSelectionModel().selectedItemProperty().addListener((o, old, row) -> {
            if (row != null) { editingId[0] = row.id(); name.setText(row.name()); location.setText(row.location()); area.setText(fmt(row.area()));
                if (SURFACES.containsKey(row.surface())) { directRunoff.setSelected(false); surface.setDisable(false); directCoefficient.setDisable(true); surface.setValue(row.surface()); }
                else { directRunoff.setSelected(true); surface.setDisable(true); directCoefficient.setDisable(false); directCoefficient.setText(fmt(row.runoff())); }
                capacity.setText(fmt(row.tankCapacity())); level.setText(fmt(row.waterLevel())); }
        });
        VBox listing = new VBox(12, new Label("Your buildings"), buildingsTable); listing.getStyleClass().add("panel");
        listing.setPrefWidth(700); listing.setMinWidth(360); listing.setPrefHeight(560);
        listing.getChildren().get(0).getStyleClass().add("section-title"); VBox.setVgrow(buildingsTable, Priority.ALWAYS);
        FlowPane body = new FlowPane(16, 16, listing, form); body.setAlignment(Pos.TOP_LEFT); body.setPrefWrapLength(1100);
        VBox.setVgrow(body, Priority.ALWAYS);
        VBox page = new VBox(5, title, sub, body); page.setPadding(new Insets(15, 2, 8, 2)); page.setSpacing(10); VBox.setVgrow(body, Priority.ALWAYS);
        return page;
    }

    private void configureBuildingsTable() {
        buildingsTable.getColumns().setAll(
                column("ID", r -> r.id(), 75), column("Building", r -> r.name(), 140), column("Location", r -> r.location(), 150),
                column("Roof m²", r -> fmt(r.area()), 85), column("Surface", r -> r.surface(), 165),
                column("Runoff", r -> fmt(r.runoff()), 75), column("Tank L", r -> fmt(r.tankCapacity()), 90),
                column("Stored L", r -> fmt(r.waterLevel()), 90),
                column("Tank use", r -> r.tankCapacity() == 0 ? "—" : fmt(r.waterLevel() * 100 / r.tankCapacity()) + "%", 85));
        buildingsTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
    }

    private Node recordsView() {
        Label title = new Label("Rainfall & water use"); title.getStyleClass().add("page-title");
        Label sub = new Label("Log rainfall and the water drawn from each building’s stored supply."); sub.getStyleClass().add("muted");
        rainfallBuilding.setPromptText("Choose building"); usageBuilding.setPromptText("Choose building");
        rainfallBuilding.getStyleClass().add("input"); usageBuilding.getStyleClass().add("input");
        DatePicker rainDate = new DatePicker(LocalDate.now()); DatePicker usageDate = new DatePicker(LocalDate.now());
        TextField mm = field("Rainfall in mm"); TextField liters = field("Water used in litres");
        overflowPreview.getStyleClass().add("muted");
        Button fetchWeather = new Button("Fetch rainfall from weather");
        fetchWeather.getStyleClass().add("quiet-button"); fetchWeather.setMaxWidth(Double.MAX_VALUE);
        Button logRain = new Button("Save rainfall"); logRain.getStyleClass().add("primary-button");
        Button logUsage = new Button("Save usage"); logUsage.getStyleClass().add("primary-button");
        fetchWeather.setOnAction(e -> {
            Database.BuildingRow building = rainfallBuilding.getValue();
            LocalDate date = rainDate.getValue();
            if (building == null) { notify("Choose a building first."); return; }
            if (date == null) { notify("Choose the date for the rainfall lookup."); return; }
            fetchWeather.setDisable(true);
            fetchWeather.setText("Fetching weather…");
            Task<WeatherService.RainfallReading> lookup = new Task<>() {
                @Override protected WeatherService.RainfallReading call() throws Exception {
                    return new WeatherService().getRainfall(building.location(), date);
                }
            };
            lookup.setOnSucceeded(done -> {
                WeatherService.RainfallReading reading = lookup.getValue();
                mm.setText(fmt(reading.millimeters()));
                notify("Loaded " + fmt(reading.millimeters()) + " mm for " + reading.location()
                        + " on " + reading.date() + " · " + reading.source() + ". Review it, then save.");
                fetchWeather.setDisable(false); fetchWeather.setText("Fetch rainfall from weather");
            });
            lookup.setOnFailed(failed -> {
                Throwable problem = lookup.getException();
                notify("Weather lookup failed: " + (problem == null ? "Unknown error." : problem.getMessage()));
                fetchWeather.setDisable(false); fetchWeather.setText("Fetch rainfall from weather");
            });
            Thread worker = new Thread(lookup, "weather-api-request");
            worker.setDaemon(true); worker.start();
        });
        logRain.setOnAction(e -> { try {
            Database.BuildingRow b = rainfallBuilding.getValue(); if (b == null) throw new IllegalArgumentException("Choose a building.");
            LocalDate date = rainDate.getValue(); if (date == null) throw new IllegalArgumentException("Choose a date.");
            database.saveRainfall(b.id(), date, positive(mm, "Rainfall", true)); mm.clear(); refreshAll(); showToast("Rainfall saved.");
        } catch (Exception ex) { notifyError(ex); }});
        logUsage.setOnAction(e -> { try {
            Database.BuildingRow b = usageBuilding.getValue(); if (b == null) throw new IllegalArgumentException("Choose a building.");
            LocalDate date = usageDate.getValue(); if (date == null) throw new IllegalArgumentException("Choose a date.");
            database.saveUsage(b.id(), date, positive(liters, "Water used", false)); liters.clear(); refreshAll(); showToast("Water usage saved.");
        } catch (Exception ex) { notifyError(ex); }});
        Label weatherCredit = new Label("Weather data by Open-Meteo.com · CC BY 4.0");
        weatherCredit.getStyleClass().add("muted");
        VBox rainForm = new VBox(12, new Label("Record rainfall"), labeled("Building", rainfallBuilding),
                labeled("Date", rainDate), labeled("Rainfall", mm), fetchWeather, overflowPreview, weatherCredit, logRain);
        VBox usageForm = new VBox(12, new Label("Record water use"), labeled("Building", usageBuilding), labeled("Date", usageDate), labeled("Litres used", liters), logUsage);
        rainfallBuilding.valueProperty().addListener((o, old, value) -> updateOverflowPreview(value, mm));
        mm.textProperty().addListener((o, old, value) -> updateOverflowPreview(rainfallBuilding.getValue(), mm));
        rainForm.getChildren().get(0).getStyleClass().add("section-title"); usageForm.getChildren().get(0).getStyleClass().add("section-title");
        rainForm.getStyleClass().add("panel"); usageForm.getStyleClass().add("panel"); rainForm.setPrefWidth(330); usageForm.setPrefWidth(330);
        HBox forms = new HBox(16, rainForm, usageForm); forms.setAlignment(Pos.CENTER);
        configureRainfallTable(); rainfallTable.setPlaceholder(new Label("Rainfall records will appear here."));
        VBox history = new VBox(12, new Label("Recent rainfall · harvest estimates are in litres"), rainfallTable);
        history.getChildren().get(0).getStyleClass().add("section-title"); history.getStyleClass().add("panel"); VBox.setVgrow(rainfallTable, Priority.ALWAYS);
        VBox page = new VBox(10, title, sub, forms, history); page.setPadding(new Insets(15, 2, 8, 2)); VBox.setVgrow(history, Priority.ALWAYS);
        return page;
    }

    private void configureRainfallTable() {
        rainfallTable.getColumns().setAll(column("Date", r -> r.date(), 120), column("Building", r -> r.building(), 220),
                column("Rainfall mm", r -> fmt(r.rainfall()), 140), column("Harvest estimate L", r -> fmt(r.harvested()), 180));
        rainfallTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
    }

    private void updateOverflowPreview(Database.BuildingRow building, TextField rainfall) {
        try {
            if (building == null || rainfall.getText().isBlank()) {
                overflowPreview.setText("Estimated overflow · enter rainfall to preview");
                return;
            }
            double mm = Double.parseDouble(rainfall.getText().trim());
            if (!Double.isFinite(mm) || mm < 0) throw new NumberFormatException();
            Building roof = new Building(building.id(), building.name(), building.area(), building.runoff());
            double harvest = HarvestCalculator.estimate(roof, mm);
            double excess = Math.max(0, building.waterLevel() + harvest - building.tankCapacity());
            overflowPreview.setText("Estimated harvest " + fmt(harvest) + " L  ·  potential overflow " + fmt(excess) + " L");
        } catch (NumberFormatException e) {
            overflowPreview.setText("Enter a valid non-negative rainfall amount.");
        }
    }

    private void refreshAll() {
        try {
            if (!schemaReady) { database.initialize(); schemaReady = true; }
            var buildings = FXCollections.observableArrayList(database.buildings());
            buildingCache.clear();
            buildings.forEach(building -> buildingCache.put(building.id(), building));
            buildingsTable.setItems(buildings);
            rainfallBuilding.setItems(FXCollections.observableArrayList(buildings));
            usageBuilding.setItems(FXCollections.observableArrayList(buildings));
            rainfallTable.setItems(FXCollections.observableArrayList(database.recentRainfall()));
            Database.Summary summary = database.summary();
            connectionStatus.setText("Connected · PostgreSQL");
            connectionStatus.getStyleClass().remove("status-error");
            if (!connectionStatus.getStyleClass().contains("status-connected")) connectionStatus.getStyleClass().add("status-connected");
            if (dashboardContent != null) {
                setMetric(dashboardCards, 0, String.valueOf(summary.buildings()));
                setMetric(dashboardCards, 1, fmt(summary.roofArea()) + " m²");
                setMetric(dashboardCards, 2, fmt(summary.rainfall()) + " mm");
                setMetric(dashboardCards, 3, fmt(summary.harvested()) + " L");
            }
            if (analyticsChart != null) {
                if (analyticsStart != null && analyticsEndExclusive != null) showAnalytics(analyticsStart, analyticsEndExclusive);
                else loadAnalytics();
            }
        } catch (SQLException e) {
            String detail = e.getMessage() == null ? "Unknown connection error" : e.getMessage();
            connectionStatus.setText("Unavailable · click to refresh");
            connectionStatus.getStyleClass().remove("status-connected");
            if (!connectionStatus.getStyleClass().contains("status-error")) connectionStatus.getStyleClass().add("status-error");
            notify("PostgreSQL error: " + detail);
        }
    }

    private void setMetric(TilePane cards, int cardIndex, String value) {
        VBox card = (VBox) cards.getChildren().get(cardIndex);
        ((Label) card.getChildren().get(1)).setText(value);
    }

    private <T> TableColumn<T, String> column(String title, java.util.function.Function<T, String> value, double width) {
        TableColumn<T, String> column = new TableColumn<>(title);
        column.setCellValueFactory(cell -> new SimpleStringProperty(value.apply(cell.getValue())));
        column.setPrefWidth(width); return column;
    }

    private VBox labeled(String caption, Node input) {
        Label label = new Label(caption); label.getStyleClass().add("field-label");
        if (input instanceof TextField field) field.getStyleClass().add("input");
        if (input instanceof DatePicker picker) picker.getStyleClass().add("input");
        if (input instanceof Region region) region.setMaxWidth(Double.MAX_VALUE);
        if (input instanceof TextField field) {
            Label error = new Label(); error.getStyleClass().add("input-error"); error.setManaged(false); error.setVisible(false);
            fieldErrors.put(field, error);
            field.textProperty().addListener((observable, before, after) -> {
                field.getStyleClass().removeAll("field-invalid", "field-valid");
                if (!after.isBlank()) field.getStyleClass().add("field-valid");
                error.setText(""); error.setManaged(false); error.setVisible(false);
            });
            return new VBox(5, label, input, error);
        }
        return new VBox(5, label, input);
    }

    private TextField field(String prompt) { TextField field = new TextField(); field.setPromptText(prompt); return field; }

    private String required(TextField field, String label) {
        String value = field.getText().trim();
        if (value.isEmpty()) { markInput(field, false, label + " is required."); throw new IllegalArgumentException(label + " is required."); }
        markInput(field, true, "");
        return value;
    }

    private double positive(TextField field, String label, boolean allowZero) {
        try {
            double value = Double.parseDouble(required(field, label));
            if (!Double.isFinite(value) || (allowZero ? value < 0 : value <= 0)) {
                markInput(field, false, label + (allowZero ? " cannot be negative." : " must be greater than zero."));
                throw new IllegalArgumentException(label + (allowZero ? " cannot be negative." : " must be greater than zero."));
            }
            markInput(field, true, "");
            return value;
        } catch (NumberFormatException e) { markInput(field, false, label + " must be a number."); throw new IllegalArgumentException(label + " must be a number."); }
    }

    private void markInput(TextField field, boolean valid, String errorText) {
        field.getStyleClass().removeAll("field-invalid", "field-valid");
        field.getStyleClass().add(valid ? "field-valid" : "field-invalid");
        Label error = fieldErrors.get(field);
        if (error != null) {
            error.setText(errorText);
            error.setManaged(!valid); error.setVisible(!valid); error.setOpacity(0);
            if (!valid) {
                javafx.animation.FadeTransition fade = new javafx.animation.FadeTransition(javafx.util.Duration.millis(160), error);
                fade.setFromValue(0); fade.setToValue(1); fade.play();
            }
        }
    }

    private String fmt(double value) { return String.format("%.2f", value); }
    private void showToast(String text) {
        if (toastTimeout != null) toastTimeout.stop();
        message.setText(text);
        toast.setVisible(true); toast.setManaged(true);
        toastTimeout = new Timeline(new KeyFrame(Duration.seconds(5), e -> hideToast()));
        toastTimeout.playFromStart();
    }

    private void hideToast() {
        toast.setVisible(false); toast.setManaged(false);
    }

    private void notify(String text) { showToast(text); }
    private void notifyError(Exception e) { notify(e.getMessage() == null ? "Something went wrong." : e.getMessage()); }

    @Override public void stop() { }

    public static void main(String[] args) { launch(args); }
}

