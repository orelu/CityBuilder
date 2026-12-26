package mounterisa.cityBuilder.roads;

import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;

/**
 * Remembers where roads were built in an SQLite database, so that other roads can make intersections with them.
 * Roads are never removed when they are undone, as they can be redone too. Whoever uses this has to check the blocks.
 * If a road changes, it is saved again, so the newest one that matches the blocks is the right one.
 */
public final class RoadStorage implements AutoCloseable {

    //How often a road in the same place is remembered, for example after it was rebuilt with another type.
    private static final int MAX_VERSIONS = 10;

    //All roads were in this file before there was a database.
    private static final String OLD_FILE = "roads.yml";

    private static final String COLUMNS = "world, x, z, direction, type, width, sidewalk_width, length, heights, tunnel_blocks";

    private final Logger logger;
    //Null if databases don't work at all.
    private Connection connection;

    public RoadStorage(File file, Logger logger) {
        this.logger = logger;
        try {
            Files.createDirectories(file.toPath().toAbsolutePath().getParent());
            connection = open(file.getPath());
        } catch (IOException | SQLException e) {
            logger.log(Level.WARNING, "Could not open "+file+". New roads won't be remembered after a restart until this is fixed.", e);
            try {
                connection = open(":memory:");
            } catch (SQLException memoryException) {
                logger.log(Level.WARNING, "Roads can't be remembered at all, so there won't be any intersections.", memoryException);
            }
            return;
        }
        importOldFile(file.toPath().resolveSibling(OLD_FILE));
    }

    private static Connection open(String path) throws SQLException {
        Connection connection = DriverManager.getConnection("jdbc:sqlite:"+path);
        try (Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE IF NOT EXISTS roads (id INTEGER PRIMARY KEY AUTOINCREMENT, world TEXT NOT NULL, x INTEGER NOT NULL, z INTEGER NOT NULL, "
                    +"direction TEXT NOT NULL, type TEXT NOT NULL, width INTEGER NOT NULL, sidewalk_width INTEGER NOT NULL, length INTEGER NOT NULL, heights TEXT NOT NULL)");
            statement.execute("CREATE INDEX IF NOT EXISTS road_places ON roads (world, x, z)");
            statement.execute("CREATE TABLE IF NOT EXISTS road_blocks (id INTEGER PRIMARY KEY AUTOINCREMENT, road_id INTEGER NOT NULL, blocks BLOB NOT NULL)");
            statement.execute("CREATE INDEX IF NOT EXISTS road_block_roads ON road_blocks (road_id)");
            statement.execute("CREATE TABLE IF NOT EXISTS intersections (id INTEGER PRIMARY KEY AUTOINCREMENT, world TEXT NOT NULL, x INTEGER NOT NULL, y INTEGER NOT NULL, "
                    +"z INTEGER NOT NULL, type TEXT NOT NULL, blocks TEXT NOT NULL)");
            statement.execute("CREATE INDEX IF NOT EXISTS intersection_places ON intersections (world, x, z)");
            statement.execute("CREATE TABLE IF NOT EXISTS buildings (id INTEGER PRIMARY KEY AUTOINCREMENT, world TEXT NOT NULL, name TEXT NOT NULL, min_x INTEGER NOT NULL, "
                    +"min_z INTEGER NOT NULL, max_x INTEGER NOT NULL, max_z INTEGER NOT NULL, blocks TEXT NOT NULL)");
            statement.execute("CREATE INDEX IF NOT EXISTS building_places ON buildings (world, min_x, min_z)");
            statement.execute("CREATE VIRTUAL TABLE IF NOT EXISTS road_areas USING rtree_i32(id, min_x, max_x, min_z, max_z)");
            //This wasn't saved at first.
            boolean hasTunnelBlocks = false;
            try (ResultSet columns = statement.executeQuery("PRAGMA table_info(roads)")) {
                while (columns.next()) {
                    hasTunnelBlocks |= columns.getString("name").equals("tunnel_blocks");
                }
            }
            if (!hasTunnelBlocks) {
                statement.execute("ALTER TABLE roads ADD COLUMN tunnel_blocks TEXT");
            }
        } catch (SQLException e) {
            connection.close();
            throw e;
        }
        return connection;
    }

    @Override
    public void close() {
        if (connection != null) {
            try {
                connection.close();
            } catch (SQLException e) {
                logger.log(Level.WARNING, "Could not close the road data.", e);
            }
            connection = null;
        }
    }

    // ---- Changing

    /** The newest road has to be last. */
    public void add(List<Road> roads) {
        add(roads, List.of());
    }

    /** This has to be used before the plan is built, as it also reads the blocks that will be replaced. The result has to be saved with add. */
    public static List<RoadBlocks> readReplacedBlocks(World world, RoadPlanner.Plan plan) {
        List<RoadBlocks.Change> changes = new ArrayList<>();
        plan.changes().forEach((position, after) -> {
            BlockData before = world.getBlockAt(position.getBlockX(), position.getBlockY(), position.getBlockZ()).getBlockData();
            if (!before.equals(after)) {
                changes.add(new RoadBlocks.Change(position, before, after));
            }
        });
        return RoadBlocks.split(plan.newRoads(), changes);
    }

    public void add(List<Road> roads, List<RoadBlocks> replacedBlocks) {
        if (connection == null) {
            return;
        }
        try {
            change(() -> {
                for (Road road : roads) {
                    add(road);
                }
                for (RoadBlocks blocks : replacedBlocks) {
                    Road road = blocks.road();
                    try (PreparedStatement statement = prepare("INSERT INTO road_blocks (road_id, blocks) SELECT MAX(id), ? FROM roads WHERE world = ? AND x = ? AND z = ? "
                            +"AND direction = ? AND width = ? AND length = ?", blocks.data(), road.world(), road.x(), road.z(), road.direction().name(), road.width(), road.length())) {
                        statement.executeUpdate();
                    }
                }
            });
        } catch (SQLException e) {
            logger.log(Level.WARNING, "Could not save where a road is. Other roads won't make intersections with it.", e);
        }
    }

    /** Forgets every road, and what was added to intersections. */
    public void clear() throws SQLException {
        if (connection == null) {
            throw new SQLException("The database isn't open.");
        }
        change(() -> {
            try (Statement statement = connection.createStatement()) {
                statement.execute("DELETE FROM roads");
                statement.execute("DELETE FROM road_areas");
                statement.execute("DELETE FROM intersections");
                statement.execute("DELETE FROM road_blocks");
            }
        });
    }

    public int count() throws SQLException {
        if (connection == null) {
            return 0;
        }
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM roads")) {
            return result.getInt(1);
        }
    }

    private interface Change {
        void run() throws SQLException;
    }

    //Saves everything or nothing, which is also much faster than saving each road on its own.
    private void change(Change change) throws SQLException {
        connection.setAutoCommit(false);
        try {
            change.run();
            connection.commit();
        } catch (SQLException | RuntimeException e) {
            connection.rollback();
            throw e;
        } finally {
            connection.setAutoCommit(true);
        }
    }

    private PreparedStatement prepare(String sql, Object... values) throws SQLException {
        PreparedStatement statement = connection.prepareStatement(sql);
        for (int i = 0; i < values.length; i++) {
            statement.setObject(i+1, values[i]);
        }
        return statement;
    }

    private void add(Road road) throws SQLException {
        String direction = road.direction().name();
        String heights = road.getHeightText();
        String tunnelBlocks = road.tunnelBlocks() == null ? null : road.tunnelBlocks().stream().map(material -> material.getKey().getKey()).collect(Collectors.joining(","));

        //The new road replaces one that is exactly the same, and the oldest one if there are too many.
        List<Long> replaced = new ArrayList<>();
        int versions = 0;
        try (PreparedStatement statement = prepare("SELECT id, type, sidewalk_width, heights, tunnel_blocks FROM roads WHERE world = ? AND x = ? AND z = ? "
                +"AND direction = ? AND width = ? AND length = ? ORDER BY id DESC", road.world(), road.x(), road.z(), direction, road.width(), road.length());
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                boolean isSame = result.getString("type").equals(road.type()) && result.getInt("sidewalk_width") == road.sidewalkWidth()
                        && result.getString("heights").equals(heights) && Objects.equals(result.getString("tunnel_blocks"), tunnelBlocks);
                if (isSame || ++versions >= MAX_VERSIONS) {
                    replaced.add(result.getLong("id"));
                }
            }
        }
        for (long id : replaced) {
            for (String table : new String[]{"roads", "road_areas"}) {
                try (PreparedStatement statement = prepare("DELETE FROM "+table+" WHERE id = ?", id)) {
                    statement.executeUpdate();
                }
            }
        }

        try (PreparedStatement statement = prepare("INSERT INTO roads ("+COLUMNS+") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", road.world(), road.x(), road.z(),
                direction, road.type(), road.width(), road.sidewalkWidth(), road.length(), heights, tunnelBlocks)) {
            statement.executeUpdate();
        }
        long newId;
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery("SELECT last_insert_rowid()")) {
            newId = result.getLong(1);
        }
        //The blocks from before the road was first built are still needed.
        for (long id : replaced) {
            try (PreparedStatement statement = prepare("UPDATE road_blocks SET road_id = ? WHERE road_id = ?", newId, id)) {
                statement.executeUpdate();
            }
        }
        Area area = Area.of(road);
        try (PreparedStatement statement = prepare("INSERT INTO road_areas VALUES (?, ?, ?, ?, ?)", newId, area.minX(), area.maxX(), area.minZ(), area.maxZ())) {
            statement.executeUpdate();
        }
    }

    // ---- Intersections

    /** Older ones at the same place are kept, as this one can be undone. */
    public void addIntersection(SavedIntersection intersection) {
        if (connection == null) {
            return;
        }
        try {
            change(() -> {
                try (PreparedStatement statement = prepare("INSERT INTO intersections (world, x, y, z, type, blocks) VALUES (?, ?, ?, ?, ?, ?)", intersection.world(),
                        intersection.x(), intersection.y(), intersection.z(), intersection.type(), intersection.toText())) {
                    statement.executeUpdate();
                }
                try (PreparedStatement statement = prepare("DELETE FROM intersections WHERE id IN (SELECT id FROM intersections WHERE world = ? AND x = ? AND y = ? AND z = ? "
                        +"ORDER BY id DESC LIMIT -1 OFFSET "+MAX_VERSIONS+")", intersection.world(), intersection.x(), intersection.y(), intersection.z())) {
                    statement.executeUpdate();
                }
            });
        } catch (SQLException e) {
            logger.log(Level.WARNING, "Could not save what was added to an intersection. It can only be removed with //undo.", e);
        }
    }

    /** Sorted from new to old. */
    List<SavedIntersection> getIntersections(String world, int x, int z, int distance) {
        List<SavedIntersection> found = new ArrayList<>();
        if (connection == null) {
            return found;
        }
        try (PreparedStatement statement = prepare("SELECT x, y, z, type, blocks FROM intersections WHERE world = ? AND x BETWEEN ? AND ? AND z BETWEEN ? AND ? ORDER BY id DESC",
                world, x-distance, x+distance, z-distance, z+distance);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                int savedX = result.getInt("x");
                int savedY = result.getInt("y");
                int savedZ = result.getInt("z");
                try {
                    found.add(new SavedIntersection(world, savedX, savedY, savedZ, result.getString("type"),
                            SavedIntersection.readChanges(result.getString("blocks"), savedX, savedY, savedZ)));
                } catch (RuntimeException e) {
                    logger.log(Level.WARNING, "What was added to the intersection at "+savedX+" "+savedY+" "+savedZ+" can't be read, for example because of a block that doesn't exist anymore.", e);
                }
            }
        } catch (SQLException e) {
            logger.log(Level.WARNING, "Could not read what was added to intersections.", e);
        }
        return found;
    }

    // ---- Buildings

    /** Replaces the ones that were at exactly the same place. */
    public void addBuilding(SavedBuilding building) {
        if (connection == null) {
            return;
        }
        try {
            change(() -> {
                try (PreparedStatement statement = prepare("DELETE FROM buildings WHERE world = ? AND min_x = ? AND min_z = ? AND max_x = ? AND max_z = ?", building.world(),
                        building.minX(), building.minZ(), building.maxX(), building.maxZ())) {
                    statement.executeUpdate();
                }
                try (PreparedStatement statement = prepare("INSERT INTO buildings (world, name, min_x, min_z, max_x, max_z, blocks) VALUES (?, ?, ?, ?, ?, ?, ?)", building.world(),
                        building.name(), building.minX(), building.minZ(), building.maxX(), building.maxZ(), building.toText())) {
                    statement.executeUpdate();
                }
            });
        } catch (SQLException e) {
            logger.log(Level.WARNING, "Could not save where a building is. The next one can be placed over it.", e);
        }
    }

    List<SavedBuilding> getBuildings(String world, Area area) {
        List<SavedBuilding> found = new ArrayList<>();
        if (connection == null) {
            return found;
        }
        try (PreparedStatement statement = prepare("SELECT name, min_x, min_z, max_x, max_z, blocks FROM buildings WHERE world = ? AND min_x <= ? AND max_x >= ? AND min_z <= ? AND max_z >= ?",
                world, area.maxX(), area.minX(), area.maxZ(), area.minZ());
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                found.add(new SavedBuilding(world, result.getString("name"), result.getInt("min_x"), result.getInt("min_z"), result.getInt("max_x"), result.getInt("max_z"),
                        SavedBuilding.readSamples(result.getString("blocks"))));
            }
        } catch (SQLException e) {
            logger.log(Level.WARNING, "Could not read where buildings are.", e);
        }
        return found;
    }

    // ---- Finding

    record Area(int minX, int minZ, int maxX, int maxZ) {

        static Area of(Road road) {
            int minX = Integer.MAX_VALUE;
            int minZ = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE;
            int maxZ = Integer.MIN_VALUE;
            for (int row : new int[]{0, road.length()-1}) {
                for (int lane : new int[]{0, road.width()-1}) {
                    //On a diagonal road, there might not be a block exactly at the corner.
                    minX = Math.min(minX, road.getX(row, lane)-1);
                    minZ = Math.min(minZ, road.getZ(row, lane)-1);
                    maxX = Math.max(maxX, road.getX(row, lane)+1);
                    maxZ = Math.max(maxZ, road.getZ(row, lane)+1);
                }
            }
            return new Area(minX, minZ, maxX, maxZ);
        }

        Area include(Area other) {
            return new Area(Math.min(minX, other.minX), Math.min(minZ, other.minZ), Math.max(maxX, other.maxX), Math.max(maxZ, other.maxZ));
        }
    }

    /** Finds the roads in this area, and the ones that cross those, as they matter if a road has to change its height. Sorted from new to old. */
    List<Road> getRoads(String world, Area area) {
        if (connection == null) {
            return List.of();
        }
        try {
            Area all = area;
            for (Road road : findRoads(world, area)) {
                all = all.include(Area.of(road));
            }
            return findRoads(world, all);
        } catch (SQLException e) {
            logger.log(Level.WARNING, "Could not read where the roads are, so there won't be any intersections.", e);
            return List.of();
        }
    }

    private List<Road> findRoads(String world, Area area) throws SQLException {
        List<Road> roads = new ArrayList<>();
        //CROSS JOIN makes SQLite start with the area.
        try (PreparedStatement statement = prepare("SELECT "+COLUMNS+" FROM road_areas CROSS JOIN roads ON roads.id = road_areas.id "
                +"WHERE max_x >= ? AND min_x <= ? AND max_z >= ? AND min_z <= ? AND world = ? ORDER BY roads.id DESC",
                area.minX(), area.maxX(), area.minZ(), area.maxZ(), world);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                roads.add(readRoad(result));
            }
        }
        return roads;
    }

    /** What was replaced to build the roads in this area, from new to old. */
    List<RoadBlocks> getRoadBlocks(String world, Area area) {
        List<RoadBlocks> found = new ArrayList<>();
        if (connection == null) {
            return found;
        }
        try (PreparedStatement statement = prepare("SELECT "+COLUMNS+", blocks FROM road_areas CROSS JOIN roads ON roads.id = road_areas.id "
                +"JOIN road_blocks ON road_blocks.road_id = roads.id WHERE max_x >= ? AND min_x <= ? AND max_z >= ? AND min_z <= ? AND world = ? ORDER BY road_blocks.id DESC",
                area.minX(), area.maxX(), area.minZ(), area.maxZ(), world);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                found.add(new RoadBlocks(readRoad(result), result.getBytes("blocks")));
            }
        } catch (SQLException e) {
            logger.log(Level.WARNING, "Could not read the blocks from before roads were built.", e);
        }
        return found;
    }

    void warn(String message, Exception e) {
        logger.log(Level.WARNING, message, e);
    }

    private static Road readRoad(ResultSet result) throws SQLException {
        return new Road(result.getString("world"), result.getInt("x"), result.getInt("z"), BlockFace.valueOf(result.getString("direction")),
                result.getString("type"), result.getInt("width"), result.getInt("sidewalk_width"), new int[0]).readHeightText(result.getString("heights"))
                .withTunnelBlocks(readBlocks(result.getString("tunnel_blocks")));
    }

    //Blocks that don't exist anymore are left out.
    private static List<Material> readBlocks(String text) {
        return text == null ? null : Arrays.stream(text.split(",")).filter(name -> !name.isEmpty()).map(Material::matchMaterial).filter(Objects::nonNull).toList();
    }

    private static int[] readHeights(String text) {
        return Arrays.stream(text.split(",")).mapToInt(Integer::parseInt).toArray();
    }

    // ---- The old file

    //The file is renamed afterwards, so that this only happens once.
    private void importOldFile(Path file) {
        if (!Files.exists(file)) {
            return;
        }
        YamlConfiguration config = new YamlConfiguration();
        List<Road> roads = new ArrayList<>();
        try {
            config.load(file.toFile());
            for (String line : config.getStringList("roads")) {
                try {
                    roads.add(readOldLine(line));
                } catch (RuntimeException e) {
                    logger.warning("Skipped a road in "+file.getFileName()+" that can't be read: "+line);
                }
            }
            change(() -> {
                for (Road road : roads) {
                    add(road);
                }
            });
            Files.move(file, file.resolveSibling(OLD_FILE+".old"), StandardCopyOption.REPLACE_EXISTING);
            logger.info("Moved "+roads.size()+" roads from "+OLD_FILE+" to the new database. The old file is now called "+OLD_FILE+".old.");
        } catch (IOException | InvalidConfigurationException | SQLException e) {
            logger.log(Level.WARNING, "Could not move the roads from "+file+" to the new database. This is tried again after a restart.", e);
        }
    }

    private static Road readOldLine(String text) {
        String[] parts = text.split(" ", 8);
        return new Road(parts[7], Integer.parseInt(parts[2]), Integer.parseInt(parts[3]), BlockFace.valueOf(parts[1]), parts[0],
                Integer.parseInt(parts[4]), Integer.parseInt(parts[5]), readHeights(parts[6]));
    }
}
