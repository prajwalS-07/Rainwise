package com.example;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.nio.file.Files;
import java.nio.file.Path;
import java.net.URISyntaxException;
import io.github.cdimascio.dotenv.Dotenv;

final class Database {
    private static final Dotenv dotenv = loadDotenv();

    record BuildingRow(String id, String name, String location, double area, String surface, double runoff,
                       double tankCapacity, double waterLevel) {
        @Override public String toString() { return name + " (" + id + ")"; }
    }
    record RainRow(String date, String building, double rainfall, double harvested) {}
    record Summary(int buildings, double roofArea, double rainfall, double harvested) {}
    record AnalyticsRow(String id, String building, double harvested, double usage) {}

    private final String url = setting("DB_URL", "jdbc:postgresql://localhost:5432/rainwater");
    private final String user = setting("DB_USER", "postgres");
    private final String password = setting("DB_PASSWORD", "");

    private static String setting(String key, String fallback) {
        String value = dotenv.get(key);
        if (value == null || value.isBlank()) value = System.getenv(key);
        if (value == null || value.isBlank()) value = System.getenv("RAINWATER_" + key);
        return value == null || value.isBlank() ? fallback : value;
    }

    private static Dotenv loadDotenv() {
        Path start = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        try {
            Path classes = Path.of(Database.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            if (Files.isDirectory(classes)) start = classes.toAbsolutePath().normalize();
            else start = classes.toAbsolutePath().normalize().getParent();
        } catch (URISyntaxException | RuntimeException ignored) { }
        for (Path directory = start; directory != null; directory = directory.getParent()) {
            if (Files.isRegularFile(directory.resolve(".env"))) {
                return Dotenv.configure().directory(directory.toString()).ignoreIfMissing().load();
            }
        }
        return Dotenv.configure().directory(Path.of(System.getProperty("user.dir")).toAbsolutePath().toString())
                .ignoreIfMissing().load();
    }

    private Connection connect() throws SQLException {
        return DriverManager.getConnection(url, user, password);
    }

    String connectionDescription() { return url; }

    void initialize() throws SQLException {
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            statement.executeUpdate("""
                CREATE TABLE IF NOT EXISTS buildings (
                    building_id VARCHAR(10) PRIMARY KEY,
                    name VARCHAR(100) NOT NULL,
                    location VARCHAR(160) NOT NULL DEFAULT '',
                    roof_area DOUBLE PRECISION NOT NULL CHECK (roof_area > 0),
                    surface VARCHAR(100) NOT NULL,
                    runoff_coefficient DOUBLE PRECISION NOT NULL CHECK (runoff_coefficient > 0 AND runoff_coefficient <= 1),
                    tank_capacity_liters DOUBLE PRECISION NOT NULL CHECK (tank_capacity_liters >= 0),
                    water_level_liters DOUBLE PRECISION NOT NULL CHECK (water_level_liters >= 0 AND water_level_liters <= tank_capacity_liters)
                )
                """);
            statement.executeUpdate("ALTER TABLE buildings ADD COLUMN IF NOT EXISTS location VARCHAR(160) NOT NULL DEFAULT ''");
            statement.executeUpdate("CREATE SEQUENCE IF NOT EXISTS building_id_sequence");
            statement.executeUpdate("ALTER TABLE buildings ALTER COLUMN building_id SET DEFAULT ('B' || LPAD(nextval('building_id_sequence')::text, 9, '0'))");
            statement.execute("SELECT setval('building_id_sequence', GREATEST(1, COALESCE((SELECT MAX(SUBSTRING(building_id FROM 2)::bigint) FROM buildings WHERE building_id ~ '^B[0-9]{9}$'), 0) + 1), false)");
            statement.executeUpdate("""
                CREATE TABLE IF NOT EXISTS rainfall_records (
                    id BIGSERIAL PRIMARY KEY,
                    building_id VARCHAR(10) NOT NULL REFERENCES buildings(building_id) ON DELETE CASCADE,
                    recorded_on DATE NOT NULL,
                    rainfall_mm DOUBLE PRECISION NOT NULL CHECK (rainfall_mm >= 0)
                )
                """);
            statement.executeUpdate("""
                CREATE TABLE IF NOT EXISTS water_usage (
                    id BIGSERIAL PRIMARY KEY,
                    building_id VARCHAR(10) NOT NULL REFERENCES buildings(building_id) ON DELETE CASCADE,
                    used_on DATE NOT NULL,
                    liters DOUBLE PRECISION NOT NULL CHECK (liters > 0)
                )
                """);
        }
    }

    String saveBuilding(String id, String name, String location, double area, String surface, double runoff,
                      double capacity, double level) throws SQLException {
        try (Connection c = connect()) {
            if (id == null) {
                String sql = "INSERT INTO buildings(name,location,roof_area,surface,runoff_coefficient,tank_capacity_liters,water_level_liters) VALUES (?,?,?,?,?,?,?) RETURNING building_id";
                try (PreparedStatement p = c.prepareStatement(sql)) {
                    bindBuilding(p, name, location, area, surface, runoff, capacity, level);
                    try (ResultSet result = p.executeQuery()) { result.next(); return result.getString(1); }
                }
            }
            String sql = "UPDATE buildings SET name=?,location=?,roof_area=?,surface=?,runoff_coefficient=?,tank_capacity_liters=?,water_level_liters=? WHERE building_id=?";
            try (PreparedStatement p = c.prepareStatement(sql)) {
                bindBuilding(p, name, location, area, surface, runoff, capacity, level);
                p.setString(8, id);
                if (p.executeUpdate() == 0) throw new SQLException("Building no longer exists. Refresh and try again.");
                return id;
            }
        }
    }

    private void bindBuilding(PreparedStatement p, String name, String location, double area, String surface,
                              double runoff, double capacity, double level) throws SQLException {
        p.setString(1, name); p.setString(2, location); p.setDouble(3, area); p.setString(4, surface);
        p.setDouble(5, runoff); p.setDouble(6, capacity); p.setDouble(7, level);
    }

    List<BuildingRow> buildings() throws SQLException {
        List<BuildingRow> rows = new ArrayList<>();
        try (Connection c = connect(); Statement s = c.createStatement();
             ResultSet r = s.executeQuery("SELECT * FROM buildings ORDER BY name")) {
            while (r.next()) rows.add(new BuildingRow(r.getString("building_id"), r.getString("name"), r.getString("location"),
                    r.getDouble("roof_area"), r.getString("surface"), r.getDouble("runoff_coefficient"),
                    r.getDouble("tank_capacity_liters"), r.getDouble("water_level_liters")));
        }
        return rows;
    }

    void saveRainfall(String buildingId, LocalDate date, double mm) throws SQLException {
        try (Connection c = connect(); PreparedStatement p = c.prepareStatement(
                "INSERT INTO rainfall_records(building_id,recorded_on,rainfall_mm) VALUES(?,?,?)")) {
            p.setString(1, buildingId); p.setObject(2, date); p.setDouble(3, mm); p.executeUpdate();
        }
    }

    void saveUsage(String buildingId, LocalDate date, double liters) throws SQLException {
        try (Connection c = connect(); PreparedStatement p = c.prepareStatement(
                "INSERT INTO water_usage(building_id,used_on,liters) VALUES(?,?,?)")) {
            p.setString(1, buildingId); p.setObject(2, date); p.setDouble(3, liters); p.executeUpdate();
        }
    }

    List<RainRow> recentRainfall() throws SQLException {
        List<RainRow> rows = new ArrayList<>();
        String sql = """
            SELECT r.recorded_on,b.name,r.rainfall_mm,
                   r.rainfall_mm*b.roof_area*b.runoff_coefficient AS harvested
            FROM rainfall_records r JOIN buildings b USING(building_id)
            ORDER BY r.recorded_on DESC,r.id DESC LIMIT 100
            """;
        try (Connection c = connect(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql)) {
            while (r.next()) rows.add(new RainRow(r.getDate(1).toString(), r.getString(2), r.getDouble(3), r.getDouble(4)));
        }
        return rows;
    }

    Summary summary() throws SQLException {
        int count = 0; double area = 0;
        try (Connection c = connect(); Statement s = c.createStatement();
             ResultSet r = s.executeQuery("SELECT COUNT(*),COALESCE(SUM(roof_area),0) FROM buildings")) {
            if (r.next()) { count = r.getInt(1); area = r.getDouble(2); }
        }
        String sql = """
            SELECT COALESCE(SUM(r.rainfall_mm),0),
                   COALESCE(SUM(r.rainfall_mm*b.roof_area*b.runoff_coefficient),0)
            FROM rainfall_records r JOIN buildings b USING(building_id)
            """;
        try (Connection c = connect(); PreparedStatement p = c.prepareStatement(sql)) {
            try (ResultSet r = p.executeQuery()) { r.next(); return new Summary(count, area, r.getDouble(1), r.getDouble(2)); }
        }
    }

    List<AnalyticsRow> analytics(LocalDate start, LocalDate endExclusive) throws SQLException {
        List<AnalyticsRow> rows = new ArrayList<>();
        String sql = """
            SELECT b.building_id,b.name,
              COALESCE((SELECT SUM(r.rainfall_mm*b.roof_area*b.runoff_coefficient) FROM rainfall_records r
                WHERE r.building_id=b.building_id AND r.recorded_on >= ? AND r.recorded_on < ?),0),
              COALESCE((SELECT SUM(u.liters) FROM water_usage u
                WHERE u.building_id=b.building_id AND u.used_on >= ? AND u.used_on < ?),0)
            FROM buildings b ORDER BY b.name
            """;
        try (Connection c = connect(); PreparedStatement p = c.prepareStatement(sql)) {
            p.setObject(1, start); p.setObject(2, endExclusive); p.setObject(3, start); p.setObject(4, endExclusive);
            try (ResultSet r = p.executeQuery()) {
                while (r.next()) rows.add(new AnalyticsRow(r.getString(1), r.getString(2), r.getDouble(3), r.getDouble(4)));
            }
        }
        return rows;
    }

    boolean buildingExists(String id) throws SQLException {
        try (Connection c = connect(); PreparedStatement p = c.prepareStatement("SELECT 1 FROM buildings WHERE building_id=?")) {
            p.setString(1, id);
            try (ResultSet r = p.executeQuery()) { return r.next(); }
        }
    }

    void deleteBuilding(String id) throws SQLException {
        try (Connection c = connect(); PreparedStatement p = c.prepareStatement("DELETE FROM buildings WHERE building_id=?")) {
            p.setString(1, id);
            if (p.executeUpdate() == 0) throw new SQLException("Building no longer exists. Refresh and try again.");
        }
    }
}
