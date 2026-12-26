package mounterisa.cityBuilder.roads;

import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.MultipleFacing;
import org.bukkit.block.data.type.Lantern;
import org.bukkit.block.data.type.Slab;
import org.bukkit.block.data.type.Stairs;
import org.bukkit.block.data.type.Wall;
import org.bukkit.util.BlockVector;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.IntStream;

/** Works out every block that has to change to build a road, without changing the world. */
public final class RoadPlanner {

    /** The road starts in front of x and z. The length and the widths are in blocks. Y is the height of its surface there.
     *  Objects is what is cleared up to objectDistance blocks away, which is only trees if it is empty.
     *  IsFullMap gives every block its own height, for a terrain factor of 100. If staysUnder is true, a road that starts underground or underwater doesn't go up to the surface. */
    public record Request(World world, int x, int y, int z, BlockFace direction, RoadType type, int length, int width, int sidewalkWidth,
                          int terrainFactor, int objectDistance, Set<ObjectKind> objects, Filling filling, boolean isFullMap, boolean staysUnder) {
    }

    /** Roads are the new ones, and the older ones that had to change. If there is a problem, the rest is empty. */
    public record Plan(Map<BlockVector, BlockData> changes, List<Road> roads, List<Road> newRoads, int intersections, String problem) {
        static Plan failed(String problem) {
            return new Plan(Map.of(), List.of(), List.of(), 0, problem);
        }
    }

    /** Rows that have to be at this height, as another road will meet this one there. */
    record Level(int firstRow, int lastRow, int height) {
    }

    //How much space there is above the road.
    public static final int CLEARANCE = 5;
    //Streetlights are never higher than this.
    private static final int LIGHT_CLEARANCE = RoadPattern.MAX_LAYER;
    //The highest round tunnel, with its ceiling.
    private static final int MAX_TUNNEL = 10;
    //Hills that are too low for a tunnel are opened up.
    private static final int MAX_CUT = 8;
    //Wide round tunnels are higher than this, but their top can stick out of a hill.
    private static final int MAX_COVER = 7;
    //Shorter gaps between two tunnels are closed.
    private static final int MIN_TUNNEL_GAP = 5;
    //A tunnel that is shorter than this looks like a single arch.
    private static final int MIN_TUNNEL = 3;
    //How far roads that stay underground follow the ground of a cave.
    private static final int MAX_CAVE_CLIMB = 8;
    private static final int MAX_CAVE_DROP = 16;
    //If the ground is filled, the road still crosses gaps that are deeper than this as a bridge.
    private static final int MAX_FILL = 64;
    //Used as the ground height of rows that are known to be in a tunnel.
    private static final int TUNNEL = Integer.MAX_VALUE;
    //Roads with at least this much height between them don't meet. One goes over the other.
    private static final int BRIDGE_HEIGHT = 7;
    private static final int MAX_CHECKED_DISTANCE = 10;
    private static final Set<Material> TALL_PLANTS = Set.of(Material.BAMBOO, Material.SUGAR_CANE, Material.CACTUS);
    private static final Set<Material> LOW_PLANTS = Set.of(Material.SHORT_GRASS, Material.TALL_GRASS, Material.FERN, Material.LARGE_FERN, Material.DEAD_BUSH,
            Material.SUNFLOWER, Material.LILAC, Material.ROSE_BUSH, Material.PEONY, Material.PINK_PETALS, Material.WILDFLOWERS, Material.LEAF_LITTER, Material.BUSH,
            Material.FIREFLY_BUSH, Material.SHORT_DRY_GRASS, Material.TALL_DRY_GRASS, Material.SWEET_BERRY_BUSH, Material.BROWN_MUSHROOM, Material.RED_MUSHROOM,
            Material.SUGAR_CANE, Material.LILY_PAD);
    //Fluids don't flow up.
    private static final List<BlockFace> FLUID_SIDES = List.of(BlockFace.UP, BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST);

    private final Request request;
    private final World world;
    private final RoadTypes types;
    private final List<Road> knownRoads;
    private final Map<BlockVector, BlockData> planned;
    private final List<Level> levels;
    private final Terrain terrain;
    private final Map<BlockVector, BlockData> changes = new LinkedHashMap<>();
    private final BlockData air = Material.AIR.createBlockData();

    private final Map<List<Object>, RoadPattern> patterns = new HashMap<>();
    private final Map<List<Object>, DiagonalPattern> diagonalPatterns = new HashMap<>();

    //False if this is only used to look at roads that are already there.
    private final boolean isBuilding;

    private Road road;
    private List<Crossing> crossings = List.of();

    private RoadPlanner(Request request, RoadTypes types, List<Road> knownRoads, Map<BlockVector, BlockData> planned, List<Level> levels) {
        this.request = request;
        this.world = request.world();
        this.types = types;
        this.knownRoads = knownRoads;
        this.planned = planned;
        this.levels = levels;
        this.terrain = new Terrain(world, types, planned);
        this.isBuilding = request.type() != null;
    }

    /** Later changes replace earlier ones at the same position. */
    public static Plan plan(Request request, RoadTypes types, RoadStorage storage) {
        return plan(request, types, storage.getRoads(request.world().getName(), RoadStorage.Area.of(createRoad(request))), Map.of(), List.of());
    }

    /** For several roads that are built together. Known roads are sorted from new to old, and planned has the changes of the roads before this one. */
    static Plan plan(Request request, RoadTypes types, List<Road> knownRoads, Map<BlockVector, BlockData> planned, List<Level> levels) {
        return new RoadPlanner(request, types, knownRoads, planned, levels).plan();
    }

    /** For using parts of this without building a road. */
    static RoadPlanner forRoads(World world, RoadTypes types, List<Road> knownRoads, Map<BlockVector, BlockData> planned) {
        return new RoadPlanner(new Request(world, 0, 0, 0, BlockFace.NORTH, null, 0, 0, 0, 0, 0, Set.of(), Filling.NONE, false, false), types, knownRoads, planned, List.of());
    }

    Map<BlockVector, BlockData> getChanges() {
        return changes;
    }

    Terrain getTerrain() {
        return terrain;
    }

    /** The height of the ground at each row. */
    static int[] findGround(Request request, RoadTypes types) {
        RoadPlanner planner = new RoadPlanner(request, types, List.of(), Map.of(), List.of());
        Road road = planner.createRoad();
        return findRowHeights(road, planner.findSurfaces(road, request.y()), request.y());
    }

    private Road createRoad() {
        return createRoad(request);
    }

    static Road createRoad(Request request) {
        return Road.create(request.world().getName(), request.x(), request.z(), request.direction(), request.type().name(), request.length(), request.width(), request.sidewalkWidth())
                .withTunnelBlocks(request.type().tunnelBlocks());
    }

    private void set(int x, int y, int z, BlockData data) {
        BlockVector position = new BlockVector(x, y, z);
        changes.remove(position);
        changes.put(position, data);
    }

    //Returns null if the type has no pattern, or if it was changed after this road was built.
    RoadPattern getPattern(Road road, RoadType type) {
        if (type.pattern() == null) {
            return null;
        }
        if (road.isDiagonal()) {
            DiagonalPattern pattern = getDiagonalPattern(road, type);
            return pattern == null ? null : pattern.surface();
        }
        if (type.pattern().width() != road.width()) {
            return null;
        }
        return patterns.computeIfAbsent(List.of(type.name(), road.direction()), key -> type.pattern().turnTo(road.direction()));
    }

    private DiagonalPattern getDiagonalPattern(Road road, RoadType type) {
        if (type.pattern() == null || !road.isDiagonal()) {
            return null;
        }
        DiagonalPattern pattern = diagonalPatterns.computeIfAbsent(List.of(type.name(), road.direction()), key -> {
            Road shape = Road.create(road.world(), 0, 0, road.direction(), type.name(), 1, type.width(), type.sidewalkWidth());
            return DiagonalPattern.create(type.pattern(), type.sidewalkWidth(), shape);
        });
        return pattern.surface().width() == road.width() ? pattern : null;
    }

    //Always picks the same block at the same position.
    static Material pick(List<Material> blocks, int x, int y, int z) {
        long hash = x*73428767L ^ y*912931L ^ z*42317861L;
        hash = (hash ^ hash >>> 15)*0x2545F4914F6CDD1DL;
        return blocks.get(Math.floorMod(hash >>> 20, blocks.size()));
    }

    //An older road can still have sidewalks after they were removed from its type.
    static List<Material> getSidewalkBlocks(RoadType type) {
        return type.sidewalkBlocks().isEmpty() ? type.roadBlocks() : type.sidewalkBlocks();
    }

    private Plan plan() {
        road = createRoad();
        int[][] surfaces = findSurfaces(road, request.y());
        int[] ground = findRowHeights(road, surfaces, request.y());
        if (request.staysUnder() && request.terrainFactor() > 0 && isUnder(request.x(), request.y(), request.z())) {
            int[][] underSurfaces = findUnderSurfaces();
            int[] underGround = findRowHeights(road, underSurfaces, request.y());
            if (staysUnder(RoadHeights.plan(underGround, request.y(), request.terrainFactor(), road.getRowsPerBlock()))) {
                surfaces = underSurfaces;
                ground = underGround;
            }
        }
        int[] heights = applyLevels(RoadHeights.plan(ground, request.y(), request.terrainFactor(), road.getRowsPerBlock()));
        heights = RoadHeights.removeBumps(heights, request.y(), findFixedRows());

        crossings = findCrossings(road.withHeights(heights));
        int[] target = ground.clone();
        for (Crossing crossing : crossings) {
            if (crossing.isMeeting()) {
                Arrays.fill(target, crossing.firstRow(), crossing.lastRow()+1, crossing.height());
            }
        }
        heights = applyLevels(RoadHeights.plan(target, request.y(), request.terrainFactor(), road.getRowsPerBlock()));
        for (Crossing crossing : crossings) {
            if (crossing.isMeeting()) {
                heights = Crossing.level(heights, crossing.firstRow(), crossing.lastRow(), crossing.height(), getMinRowsPerStep(road, request.type()));
            }
        }
        heights = RoadHeights.removeBumps(heights, request.y(), findFixedRows());
        //Roads of a grid don't start where the player is.
        int start = levels.isEmpty() ? request.y() : heights[0];
        for (Crossing crossing : crossings) {
            for (int row = crossing.firstRow(); row <= crossing.lastRow(); row++) {
                int difference = Math.abs(heights[row]-crossing.height());
                if (crossing.isMeeting() ? difference != 0 : difference < BRIDGE_HEIGHT) {
                    return Plan.failed("This road crosses other roads that are close together, but at different heights. Try another place or terrain option.");
                }
            }
        }
        for (Level level : levels) {
            for (int row = level.firstRow(); row <= level.lastRow(); row++) {
                if (heights[row] != level.height()) {
                    return Plan.failed("There already is a road close to one of the new intersections, at a different height. Remove it, or select another area.");
                }
            }
        }
        for (int height : heights) {
            if (height <= world.getMinHeight() || height+MAX_TUNNEL >= world.getMaxHeight()) {
                return Plan.failed("This road would be too close to the top or bottom of the world.");
            }
        }
        road = road.withHeights(heights);

        boolean[] tunnels = findTunnels(surfaces);
        for (int row = 0; row < road.length(); row++) {
            ground[row] = tunnels[row] ? TUNNEL : Math.min(ground[row], heights[row]);
        }
        for (Crossing crossing : crossings) {
            for (int row = crossing.firstRow(); crossing.isMeeting() && row <= crossing.lastRow(); row++) {
                if (isCovered(road, row, crossing.height(), crossing.oldType())) {
                    ground[row] = TUNNEL;
                }
            }
        }

        if (request.isFullMap()) {
            road = road.withLaneHeights(findLaneHeights(surfaces, ground));
        }

        clearTrees(ground);
        List<Road> changedRoads = new ArrayList<>();
        for (Crossing crossing : crossings) {
            if (crossing.isMeeting()) {
                //On a straight road that is crossed at a right angle, everything that is cut is part of the rows that are replaced.
                if (crossing.old().isDiagonal() || !crossing.old().isPerpendicularTo(road)) {
                    clearThings(crossing.old(), crossing.oldType(), crossing.firstOldRow(), crossing.lastOldRow(), block -> road.contains(block.getBlockX(), block.getBlockZ()));
                }
                Road changed = levelOldRoad(crossing);
                if (changed == null) {
                    return Plan.failed("The road that this one crosses is too steep here, and has another intersection close by. Try another place.");
                }
                if (changed != crossing.old()) {
                    changedRoads.add(changed);
                }
            }
        }

        for (int row = 0; row < road.length(); row++) {
            prepareRow(road, request.type(), row, ground[row], surfaces[row], crossings, 0, request.filling());
        }
        for (int row = 0; row < road.length(); row++) {
            placeRow(road, request.type(), row, start, crossings);
        }
        for (int row = 0; row < road.length(); row++) {
            placeTop(road, request.type(), row, start, ground[row], crossings);
        }
        //The newest road has to be last.
        changedRoads.add(road);
        holdBackFluids(changedRoads);
        return new Plan(changes, changedRoads, List.of(road), (int) crossings.stream().filter(Crossing::isMeeting).count(), null);
    }

    /** Places these rows of a road again, after another road that met it there was removed. Only the part where that road was is changed. */
    Map<BlockVector, BlockData> repair(Road old, RoadType type, Set<Integer> rows, Predicate<BlockVector> isRemoved) {
        List<Crossing> others = findCrossings(old);
        for (int row : rows) {
            for (int lane = 0; lane < old.width(); lane++) {
                if (old.exists(row, lane)) {
                    set(old.getX(row, lane), old.getHeight(row, lane)+1, old.getZ(row, lane), air);
                }
            }
        }
        for (int row : rows) {
            placeRow(old, type, row, old.heights()[0], others);
        }
        changes.keySet().removeIf(isRemoved.negate());

        //There were no streetlights next to the intersection.
        Set<Integer> nearRows = new TreeSet<>();
        for (int row : rows) {
            for (int near = Math.max(0, row-1); near <= Math.min(old.length()-1, row+1); near++) {
                nearRows.add(near);
            }
        }
        for (int row : nearRows) {
            placeTop(old, type, row, old.heights()[0], isCovered(old, row, old.heights()[row], type) ? TUNNEL : old.heights()[row], others);
        }
        return changes;
    }

    /** Closes the gap in the walls and the ceiling of a tunnel where another road was removed. IsKnown is false if it wasn't saved where this tunnel is. */
    Map<BlockVector, BlockData> repairTunnel(Road old, RoadType type, List<Integer> rows, Predicate<BlockVector> isRemoved, boolean isKnown) {
        if (rows.isEmpty() || !isKnown && !hasCeiling(old, type, rows.get(0)-1) && !hasCeiling(old, type, rows.get(rows.size()-1)+1)) {
            return changes;
        }
        List<Crossing> others = findCrossings(old);
        for (int row : rows) {
            if (isCovered(old, row, old.heights()[row], type)) {
                placeTunnel(old, type, row, others);
            }
        }
        changes.keySet().removeIf(isRemoved.negate());
        return changes;
    }

    private boolean hasCeiling(Road old, RoadType type, int row) {
        if (row < 0 || row >= old.length()) {
            return false;
        }
        int lane = old.exists(row, old.width()/2) ? old.width()/2 : old.width()/2-1;
        Material material = terrain.getType(old.getX(row, lane), old.heights()[row]+getTunnelHeight(old, type, lane)+1, old.getZ(row, lane));
        return type.tunnelBlocks().contains(material) || material == type.tunnelLight();
    }

    // ---- Heights

    //A slab is only half a step, so it needs a full row behind it before the next one.
    private static int getMinRowsPerStep(Road road, RoadType type) {
        return getMinRowsPerStep(type, road.isDiagonal());
    }

    static int getMinRowsPerStep(RoadType type, boolean isDiagonal) {
        return type.steps() == RoadType.Steps.SLABS || isDiagonal && type.steps() == RoadType.Steps.STAIRS ? 2 : 1;
    }

    private int[] applyLevels(int[] heights) {
        for (Level level : levels) {
            heights = Crossing.level(heights, level.firstRow(), level.lastRow(), level.height(), getMinRowsPerStep(road, request.type()));
        }
        return heights;
    }

    private boolean[] findFixedRows() {
        boolean[] fixed = new boolean[road.length()];
        for (int row = 0; row < fixed.length; row++) {
            fixed[row] = isNextToCrossing(crossings, row, 1);
            for (Level level : levels) {
                fixed[row] |= row >= level.firstRow()-1 && row <= level.lastRow()+1;
            }
        }
        return fixed;
    }

    //If there is enough ground or water above this height for a tunnel.
    private boolean isUnder(int x, int y, int z) {
        if (world.getEnvironment() == World.Environment.NETHER) {
            //There is a roof above everything.
            return false;
        }
        int top = world.getHighestBlockYAt(x, z);
        while (top > y && !Terrain.isGround(terrain.getType(x, top, z))) {
            top--;
        }
        return top >= y+getCover();
    }

    //Only if the whole road is below the surface.
    private boolean staysUnder(int[] heights) {
        for (int row = 0; row < road.length(); row++) {
            for (int lane : new int[]{0, road.width()/2, road.width()-1}) {
                if (road.exists(row, lane) && !isUnder(road.getX(row, lane), heights[row], road.getZ(row, lane))) {
                    return false;
                }
            }
        }
        return true;
    }

    //Like findSurfaces, but this follows the ground below water. Underground, the road stays at the same height, except if it should match the ground of a cave.
    private int[][] findUnderSurfaces() {
        int[][] surfaces = new int[road.length()][road.width()];
        int[] last = new int[road.width()];
        Arrays.fill(last, request.y());
        boolean followsGround = request.terrainFactor() >= 100 || Terrain.isFluid(terrain.getType(request.x(), request.y()+1, request.z()))
                || Terrain.isFluid(terrain.getType(request.x(), request.y()+2, request.z()));
        for (int row = 0; row < road.length(); row++) {
            for (int lane = 0; lane < road.width(); lane++) {
                if (!road.exists(row, lane)) {
                    surfaces[row][lane] = Terrain.NONE;
                    continue;
                }
                int x = road.getX(row, lane);
                int z = road.getZ(row, lane);
                int y = terrain.findFloor(x, z, last[lane], MAX_CAVE_CLIMB, MAX_CAVE_DROP);
                if (followsGround && y != last[lane] && isUnder(x, y, z)) {
                    last[lane] = y;
                }
                surfaces[row][lane] = last[lane];
            }
        }
        return surfaces;
    }

    //Every lane follows the ground on its own, but intersections and tunnels are level.
    private int[][] findLaneHeights(int[][] surfaces, int[] ground) {
        boolean[] fixed = findFixedRows();
        int rowsPerStep = getMinRowsPerStep(road, request.type());
        int[][] laneHeights = new int[road.length()][road.width()];
        for (int lane = 0; lane < road.width(); lane++) {
            int[] heights = new int[road.length()];
            for (int row = 0; row < heights.length; row++) {
                int surface = surfaces[row][lane];
                //On a diagonal road, every second position has no block.
                heights[row] = surface != Terrain.NONE ? surface : row > 0 ? heights[row-1] : road.heights()[row];
            }
            heights = RoadHeights.removeBumps(heights, heights[0], fixed);
            for (Level level : levels) {
                heights = Crossing.level(heights, level.firstRow(), level.lastRow(), level.height(), rowsPerStep);
            }
            for (Crossing crossing : crossings) {
                if (crossing.isMeeting()) {
                    heights = Crossing.level(heights, crossing.firstRow(), crossing.lastRow(), crossing.height(), rowsPerStep);
                }
            }
            for (int row = 0; row < heights.length; row++) {
                laneHeights[row][lane] = heights[row];
            }
        }

        int[] distances = new int[road.length()];
        Arrays.fill(distances, road.length());
        for (int row = 0; row < distances.length; row++) {
            int current = row;
            boolean isBridge = crossings.stream().anyMatch(crossing -> !crossing.isMeeting() && current >= crossing.firstRow()-1 && current <= crossing.lastRow()+1);
            boolean isAtEdge = Arrays.stream(laneHeights[row]).anyMatch(height -> height <= world.getMinHeight() || height+MAX_TUNNEL >= world.getMaxHeight());
            if (ground[row] == TUNNEL || isBridge || isAtEdge) {
                for (int i = 0; i < distances.length; i++) {
                    distances[i] = Math.min(distances[i], Math.abs(i-row)/rowsPerStep);
                }
            }
        }
        for (int row = 0; row < distances.length; row++) {
            for (int lane = 0; lane < road.width() && distances[row] < road.length(); lane++) {
                laneHeights[row][lane] = Math.clamp(laneHeights[row][lane], road.heights()[row]-distances[row], road.heights()[row]+distances[row]);
            }
        }
        return laneHeights;
    }

    private int[][] findSurfaces(Road road, int start) {
        int[][] surfaces = new int[road.length()][road.width()];
        int[] last = new int[road.width()];
        Arrays.fill(last, start);
        for (int row = 0; row < road.length(); row++) {
            for (int lane = 0; lane < road.width(); lane++) {
                surfaces[row][lane] = !road.exists(row, lane) ? Terrain.NONE : terrain.findSurface(road.getX(row, lane), road.getZ(row, lane), last[lane]);
                if (surfaces[row][lane] != Terrain.NONE) {
                    last[lane] = surfaces[row][lane];
                }
            }
        }
        return surfaces;
    }

    //Every row is level, so this uses the height in the middle of all its lanes. Rows without ground stay level with the one before.
    private static int[] findRowHeights(Road road, int[][] surfaces, int start) {
        int[] heights = new int[surfaces.length];
        int last = start;
        for (int row = 0; row < surfaces.length; row++) {
            IntStream found = Arrays.stream(surfaces[row]);
            if (road.isDiagonal() && surfaces.length > 1) {
                //Only two rows together have all lanes.
                found = IntStream.concat(found, Arrays.stream(surfaces[row == 0 ? 1 : row-1]));
            }
            int[] sorted = found.filter(y -> y != Terrain.NONE).sorted().toArray();
            if (sorted.length > 0) {
                last = sorted[sorted.length/2];
            }
            heights[row] = last;
        }
        return heights;
    }

    // ---- Intersections

    List<Crossing> findCrossings(Road road) {
        return findCrossings(road, !isBuilding);
    }

    private List<Crossing> findCrossings(Road road, boolean isBuilt) {
        List<Crossing> found = new ArrayList<>();
        //The same road can be saved several times. The newest one that is really there counts.
        Set<List<Object>> foundRoads = new HashSet<>();
        List<Road> realRoads = new ArrayList<>();
        for (Road old : knownRoads) {
            RoadType oldType = types.get(old);
            if (!isBuilt) {
                if (oldType == null || !isClose(road, old) || !isReal(old, oldType, road, realRoads)) {
                    continue;
                }
                realRoads.add(old);
            }
            List<Object> id = List.of(old.x(), old.z(), old.direction(), old.width(), old.length());
            if (oldType == null || old.isParallelTo(road) || foundRoads.contains(id)) {
                continue;
            }

            int firstRow = Integer.MAX_VALUE;
            int lastRow = -1;
            int firstOldRow = Integer.MAX_VALUE;
            int lastOldRow = -1;
            for (int row = 0; row < road.length() && isClose(road, old); row++) {
                for (int lane = 0; lane < road.width(); lane++) {
                    int x = road.getX(row, lane);
                    int z = road.getZ(row, lane);
                    if (road.exists(row, lane) && old.contains(x, z)) {
                        firstRow = Math.min(firstRow, row);
                        lastRow = row;
                        firstOldRow = Math.min(firstOldRow, old.getRow(x, z));
                        lastOldRow = Math.max(lastOldRow, old.getRow(x, z));
                    }
                }
            }
            if (lastRow < 0 || !(isBuilt ? isThereNextTo(old, oldType, firstOldRow, lastOldRow) : isStillThere(old, oldType, firstOldRow, lastOldRow))) {
                continue;
            }
            if (!isBuilt) {
                //If another road was almost in the same place, only one of them is really there. Undone roads can still look like the other one.
                int first = firstOldRow;
                int last = lastOldRow;
                Crossing similar = found.stream().filter(crossing -> isSamePart(old, first, last, crossing.old())).findFirst().orElse(null);
                if (similar != null && getMatch(old, oldType, first, last) <= getMatch(similar.old(), similar.oldType(), similar.firstOldRow(), similar.lastOldRow())) {
                    continue;
                }
                found.remove(similar);
            }
            foundRoads.add(id);

            int[] oldHeights = Arrays.copyOfRange(old.heights(), firstOldRow, lastOldRow+1);
            Arrays.sort(oldHeights);
            int height = oldHeights[oldHeights.length/2];
            boolean isMeeting = false;
            for (int row = firstRow; row <= lastRow; row++) {
                isMeeting |= Math.abs(road.heights()[row]-height) < BRIDGE_HEIGHT;
            }
            found.add(new Crossing(old, oldType, firstRow, lastRow, firstOldRow, lastOldRow, height, isMeeting));
        }
        return found;
    }

    //Where an undone road was crossed by one that is still there, a part of it looks like it is there too. So this only counts the rest of it, close to the new road.
    private boolean isReal(Road old, RoadType oldType, Road road, List<Road> newerRoads) {
        int matching = 0;
        int total = 0;
        for (int row = 0; row < old.length(); row++) {
            int x = old.getX(row, old.width()/2);
            int z = old.getZ(row, old.width()/2);
            int height = old.getHeight(row, old.width()/2);
            if (road.getDistance(x, z) <= MAX_CHECKED_DISTANCE && newerRoads.stream().noneMatch(newer -> newer.contains(x, z) && Math.abs(newer.getHeightAt(x, z)-height) <= 1)) {
                total++;
                matching += isStillThere(old, oldType, row, row) ? 1 : 0;
            }
        }
        return total > 0 && matching*2 >= total;
    }

    //If the middle of these rows is on the other road too, at the same height.
    private static boolean isSamePart(Road road, int firstRow, int lastRow, Road other) {
        for (int row = firstRow; row <= lastRow; row++) {
            int x = road.getX(row, road.width()/2);
            int z = road.getZ(row, road.width()/2);
            if (!road.isParallelTo(other) || !other.contains(x, z) || Math.abs(other.getHeightAt(x, z)-road.getHeight(row, road.width()/2)) > 1) {
                return false;
            }
        }
        return true;
    }

    //Most roads are too far away to look at every block.
    private static boolean isClose(Road a, Road b) {
        int distance = a.length()+a.width()+b.length()+b.width();
        return Math.abs(a.x()-b.x()) <= distance && Math.abs(a.z()-b.z()) <= distance;
    }

    //If both roads are already built, the newer one covers the older one where they meet.
    private boolean isThereNextTo(Road old, RoadType oldType, int firstRow, int lastRow) {
        return firstRow > 0 && isStillThere(old, oldType, Math.max(0, firstRow-3), firstRow-1)
                || lastRow < old.length()-1 && isStillThere(old, oldType, lastRow+1, Math.min(old.length()-1, lastRow+3));
    }

    //Roads can be undone, or replaced by something else.
    boolean isStillThere(Road old, RoadType oldType, int firstRow, int lastRow) {
        return getMatch(old, oldType, firstRow, lastRow) >= 0.5;
    }

    //How much of the surface has blocks of this road, from 0 to 1.
    private double getMatch(Road old, RoadType oldType, int firstRow, int lastRow) {
        Set<Material> blocks = oldType.getSurfaceBlocks();
        RoadPattern pattern = getPattern(old, oldType);
        int matching = 0;
        int total = 0;
        for (int row = firstRow; row <= lastRow; row++) {
            for (int lane = 0; lane < old.width(); lane++) {
                if (!old.exists(row, lane) || pattern != null && !pattern.isRecognizable(row, lane)) {
                    continue;
                }
                total++;
                if (blocks.contains(terrain.getType(old.getX(row, lane), old.getHeight(row, lane), old.getZ(row, lane)))) {
                    matching++;
                }
            }
        }
        return total == 0 ? 0 : (double) matching/total;
    }

    //Makes the older road level where they meet. Returns the same road if it already is, or null if that isn't possible.
    private Road levelOldRoad(Crossing crossing) {
        Road old = crossing.old();
        int[] heights = Crossing.level(old.heights(), crossing.firstOldRow(), crossing.lastOldRow(), crossing.height(), getMinRowsPerStep(old, crossing.oldType()));
        boolean isLevel = true;
        for (int row = Math.max(0, crossing.firstOldRow()-1); row <= Math.min(heights.length-1, crossing.lastOldRow()+1); row++) {
            isLevel &= old.isLevel(row);
        }
        if (Arrays.equals(heights, old.heights()) && isLevel) {
            return old;
        }
        //Only the part around the intersection changes.
        boolean[] fixed = new boolean[heights.length];
        for (int row = 0; row < fixed.length; row++) {
            boolean isNearChange = false;
            for (int i = Math.max(0, row-2); i <= Math.min(fixed.length-1, row+2); i++) {
                isNearChange |= heights[i] != old.heights()[i];
            }
            fixed[row] = !isNearChange || row >= crossing.firstOldRow()-1 && row <= crossing.lastOldRow()+1;
        }
        heights = RoadHeights.removeBumps(heights, heights[0], fixed);

        Road leveled = old.withHeights(heights);
        if (old.laneHeights() != null) {
            int[][] laneHeights = new int[old.length()][old.width()];
            for (int lane = 0; lane < old.width(); lane++) {
                int column = lane;
                int[] lanes = Crossing.level(Arrays.stream(old.laneHeights()).mapToInt(row -> row[column]).toArray(),
                        crossing.firstOldRow(), crossing.lastOldRow(), crossing.height(), getMinRowsPerStep(old, crossing.oldType()));
                for (int row = 0; row < lanes.length; row++) {
                    laneHeights[row][lane] = lanes[row];
                }
            }
            leveled = leveled.withLaneHeights(laneHeights);
        }
        List<Crossing> others = new ArrayList<>(findCrossings(old, true));
        //The new road replaces older ones that are in the same place.
        others.removeIf(other -> other.old().isParallelTo(road) && other.firstRow() <= crossing.lastOldRow() && other.lastRow() >= crossing.firstOldRow());
        int[][] surfaces = findSurfaces(old, old.heights()[0]);
        int[] ground = findRowHeights(old, surfaces, old.heights()[0]);
        List<Integer> rows = new ArrayList<>();
        for (int row = 0; row < heights.length; row++) {
            //The rows next to a changed one may need other stairs.
            boolean isChanged = false;
            for (int i = Math.max(0, row-1); i <= Math.min(heights.length-1, row+1); i++) {
                isChanged |= !leveled.isSameHeight(old, i);
            }
            boolean isInside = row >= crossing.firstOldRow() && row <= crossing.lastOldRow();
            //If the roads don't cross at a right angle, only a part of these rows is replaced by the new road.
            if (!isChanged || isInside && old.isPerpendicularTo(road)) {
                continue;
            }
            for (Crossing other : others) {
                if (row >= other.firstRow()-1 && row <= other.lastRow()+1) {
                    return null;
                }
            }
            rows.add(row);
        }
        List<Integer> lightRows = new ArrayList<>();
        if (old.isDiagonal() && !rows.isEmpty()) {
            //The arms of streetlights can be above other rows, so these are moved separately.
            lightRows = clearThings(old, crossing.oldType(), rows.get(0), rows.get(rows.size()-1), block -> rows.contains(old.getRow(block.getBlockX(), block.getBlockZ())));
            lightRows.removeIf(row -> row >= crossing.firstOldRow()-1-LIGHT_CLEARANCE && row <= crossing.lastOldRow()+1+LIGHT_CLEARANCE);
        }
        for (int row : rows) {
            boolean isCovered = isCovered(old, row, old.heights()[row], crossing.oldType());
            if (isCovered) {
                ground[row] = TUNNEL;
            }
            //A road that was on the ground shouldn't end up above a gap.
            boolean isOnGround = Terrain.isGround(terrain.getType(old.getX(row, old.width()/2), old.heights()[row]-1, old.getZ(row, old.width()/2)));
            prepareRow(leveled, crossing.oldType(), row, ground[row], surfaces[row], List.of(), isCovered ? 0 : old.getHighest(row)+LIGHT_CLEARANCE,
                    request.filling().isUsed() || !isOnGround ? request.filling() : Filling.GROUND);
        }
        for (int row : rows) {
            placeRow(leveled, crossing.oldType(), row, heights[0], List.of());
        }
        RoadPattern pattern = getPattern(old, crossing.oldType());
        for (int row : rows) {
            boolean isCut = row >= crossing.firstOldRow()-1 && row <= crossing.lastOldRow()+1 && !old.isPerpendicularTo(road);
            if (pattern != null) {
                placePatternTop(leveled, crossing.oldType(), pattern, row, heights[0], List.of(), isCut || isTight(leveled, row, ground[row], List.of()));
            } else if (!isCut && !old.isDiagonal()) {
                placeStreetlights(leveled, crossing.oldType(), row, ground[row], List.of());
            }
        }
        for (int row : lightRows) {
            placeThings(leveled, crossing.oldType(), row, ground[row], List.of());
            if (pattern == null) {
                placeStreetlights(leveled, crossing.oldType(), row, ground[row], List.of());
            }
        }
        return leveled;
    }

    private static Crossing getCrossing(List<Crossing> crossings, int x, int z, boolean isMeeting) {
        for (Crossing crossing : crossings) {
            if (crossing.isMeeting() == isMeeting && crossing.old().contains(x, z)) {
                return crossing;
            }
        }
        return null;
    }

    private static boolean isNextToCrossing(List<Crossing> crossings, int row, int distance) {
        return crossings.stream().anyMatch(crossing -> crossing.isMeeting() && row >= crossing.firstRow()-distance && row <= crossing.lastRow()+distance);
    }

    // ---- Clearing and filling

    //Trees on the road itself are always cleared, but the ones on top of a tunnel stay.
    private void clearTrees(int[] ground) {
        TreeFinder trees = new TreeFinder(world, planned);
        int distance = (int) Math.round(request.objectDistance()*road.getRowsPerBlock());
        for (int row = -distance; row < road.length()+distance; row++) {
            int closestRow = Math.clamp(row, 0, road.length()-1);
            if (isTunnel(road, closestRow, ground[closestRow], crossings)) {
                continue;
            }
            int height = road.heights()[closestRow];
            for (int lane = -distance; lane < road.width()+distance; lane++) {
                if (!road.exists(row, lane)) {
                    continue;
                }
                int x = road.getX(row, lane);
                int z = road.getZ(row, lane);
                int surface = terrain.findSurface(x, z, height);
                boolean isOnRoad = row == closestRow && lane >= 0 && lane < road.width();
                if (surface != Terrain.NONE && (isOnRoad || request.objects().isEmpty())) {
                    trees.search(x, surface, z);
                }
                if (surface != Terrain.NONE) {
                    trees.search(x, surface, z, request.objects());
                }
                if (isOnRoad) {
                    //Branches of trees that stand next to the road.
                    trees.searchLeaves(x, height, z);
                }
            }
        }
        for (Block block : trees.getFound()) {
            set(block.getX(), block.getY(), block.getZ(), air);
        }
    }

    //How high the ground has to be above the road for a tunnel.
    private int getCover() {
        return Math.min(getTunnelHeight(road, request.type(), road.width()/2), MAX_COVER);
    }

    //A tunnel starts as soon as there is enough ground around it.
    private boolean[] findTunnels(int[][] surfaces) {
        boolean[] tunnels = new boolean[road.length()];
        int cover = getCover();
        for (int row = 0; row < tunnels.length; row++) {
            int covered = 0;
            int lanes = 0;
            for (int lane = 0; lane < road.width(); lane++) {
                if (!road.exists(row, lane)) {
                    continue;
                }
                lanes++;
                int filled = 0;
                boolean isFilled = false;
                for (int i = 1; i <= cover; i++) {
                    isFilled = Terrain.isGround(terrain.getType(road.getX(row, lane), road.heights()[row]+i, road.getZ(row, lane)));
                    filled += isFilled ? 1 : 0;
                }
                covered += isFilled && filled*2 > cover ? 1 : 0;
            }
            tunnels[row] = covered*2 > lanes;
        }

        int first = 0;
        while (first < tunnels.length) {
            int last = first;
            while (last+1 < tunnels.length && tunnels[last+1] == tunnels[first]) {
                last++;
            }
            int firstRow = first;
            int lastRow = last;
            boolean isInside = first > 0 && last < tunnels.length-1;
            if (isInside && !tunnels[first] && last-first+1 < MIN_TUNNEL_GAP
                    && crossings.stream().noneMatch(crossing -> crossing.firstRow() <= lastRow+1 && crossing.lastRow() >= firstRow-1)) {
                Arrays.fill(tunnels, first, last+1, true);
            }
            first = last+1;
        }
        first = 0;
        while (first < tunnels.length) {
            int last = first;
            while (last+1 < tunnels.length && tunnels[last+1] == tunnels[first]) {
                last++;
            }
            boolean isInside = first > 0 && last < tunnels.length-1;
            if (isInside && tunnels[first] && last-first+1 < MIN_TUNNEL) {
                boolean isLow = true;
                for (int row = first; row <= last; row++) {
                    int height = road.heights()[row];
                    isLow &= Arrays.stream(surfaces[row]).allMatch(surface -> surface <= height+2*MAX_CUT);
                }
                Arrays.fill(tunnels, first, last+1, !isLow);
            }
            first = last+1;
        }
        return tunnels;
    }

    //Finds out if an older road is in a tunnel. Its streetlights don't count.
    boolean isCovered(Road road, int row, int rowHeight, RoadType oldType) {
        int height = road.laneHeights() == null ? rowHeight : Math.max(rowHeight, road.getHeight(row, road.width()/2));
        int x = road.getX(row, road.width()/2);
        int z = road.getZ(row, road.width()/2);
        for (int y = height+4; y <= height+MAX_TUNNEL+1; y++) {
            Material material = terrain.getType(x, y, z);
            if (Terrain.isGround(material) || oldType.tunnelBlocks().contains(material)) {
                return true;
            }
        }
        return false;
    }

    //Roads that go below another road are never lined, as there might not be enough space.
    private static boolean isTunnel(Road road, int row, int ground, List<Crossing> crossings) {
        return ground > road.heights()[row]+MAX_CUT
                && crossings.stream().noneMatch(crossing -> !crossing.isMeeting() && row >= crossing.firstRow() && row <= crossing.lastRow());
    }

    private void prepareRow(Road road, RoadType type, int row, int ground, int[] surfaces, List<Crossing> crossings, int clearTo, Filling filling) {
        boolean isTunnel = isTunnel(road, row, ground, crossings);
        RoadPattern pattern = getPattern(road, type);
        for (int lane = 0; lane < road.width(); lane++) {
            if (!road.exists(row, lane)) {
                continue;
            }
            int x = road.getX(row, lane);
            int z = road.getZ(row, lane);
            int height = road.getHeight(row, lane);
            int surface = surfaces[lane];
            Crossing bridge = getCrossing(crossings, x, z, false);

            int top = height+CLEARANCE;
            if (isTunnel) {
                top = height+getTunnelHeight(road, type, lane);
            } else if (surface != Terrain.NONE && surface > height && surface <= height+2*MAX_CUT) {
                //Also clears the plants on top of the hill.
                top = Math.max(top, surface+2);
            }
            //Removes the streetlights of the older road.
            if (!isTunnel && isNextToCrossing(crossings, row, 1)) {
                top = Math.max(top, height+LIGHT_CLEARANCE);
            }
            top = Math.max(top, clearTo);
            //The rest of these would break and drop items.
            while (!isTunnel && top+1 < world.getMaxHeight() && TALL_PLANTS.contains(terrain.getType(x, top+1, z)) && TALL_PLANTS.contains(terrain.getType(x, top, z))) {
                top++;
            }
            if (bridge != null && bridge.height() > height) {
                top = Math.min(top, bridge.height()-1);
            }
            for (int y = height+1; y <= Math.min(top, world.getMaxHeight()-1); y++) {
                BlockData changed = changes.get(new BlockVector(x, y, z));
                if (changed != null ? !changed.getMaterial().isAir() : !terrain.getType(x, y, z).isAir()) {
                    set(x, y, z, air);
                }
            }

            boolean isHole = pattern != null && pattern.isHole(row, lane);
            if (isHole && !isTunnel && surface > height && Terrain.isSoil(terrain.getType(x, surface, z)) && Terrain.isGround(terrain.getType(x, height, z))) {
                //The hill was opened up, so this is the top of the ground now.
                set(x, height, z, terrain.getType(x, surface, z).createBlockData());
            }
            //The road below a bridge must stay open.
            boolean canFill = filling.isUsed() && surface != Terrain.NONE && (bridge == null || bridge.height() > height);
            if (isHole && canFill && surface == height-1 && !Terrain.isFluid(terrain.getType(x, surface, z))) {
                set(x, height, z, terrain.getType(x, surface, z).createBlockData());
            }
            if (canFill && surface < height-1 && surface >= height-1-MAX_FILL) {
                Material groundType = terrain.getType(x, surface, z);
                if (!Terrain.isFluid(groundType)) {
                    for (int y = surface+1; y < height; y++) {
                        Material current = terrain.getType(x, y, z);
                        if (!Terrain.isGround(current) || Terrain.isFluid(current)) {
                            set(x, y, z, filling.create(groundType, x, y, z));
                        }
                    }
                    if (isHole) {
                        set(x, height, z, groundType.createBlockData());
                    }
                }
            }
        }
        if (isTunnel) {
            placeTunnel(road, type, row, crossings);
        }
    }

    //Places walls where water or lava would flow into the space above the roads.
    private void holdBackFluids(List<Road> roads) {
        List<Material> walls = request.type().tunnelBlocks().isEmpty() ? request.type().roadBlocks() : request.type().tunnelBlocks();
        for (Map.Entry<BlockVector, BlockData> change : List.copyOf(changes.entrySet())) {
            int x = change.getKey().getBlockX();
            int y = change.getKey().getBlockY();
            int z = change.getKey().getBlockZ();
            if (change.getValue().getMaterial().isOccluding() || roads.stream().noneMatch(road -> road.contains(x, z) && y > road.getHeightAt(x, z))) {
                continue;
            }
            for (BlockFace side : FLUID_SIDES) {
                BlockVector next = new BlockVector(x+side.getModX(), y+side.getModY(), z+side.getModZ());
                if (!changes.containsKey(next) && Terrain.isFluid(terrain.getType(next.getBlockX(), next.getBlockY(), next.getBlockZ()))) {
                    changes.put(next, pick(walls, next.getBlockX(), next.getBlockY(), next.getBlockZ()).createBlockData());
                }
            }
        }
    }

    // ---- Tunnels

    //How many blocks are free above this lane. There is no space outside of the road.
    private static int getTunnelHeight(Road road, RoadType type, int lane) {
        if (lane < 0 || lane >= road.width()) {
            return 0;
        }
        if (!type.hasRoundTunnels()) {
            return CLEARANCE;
        }
        double side = (lane-(road.width()-1)/2.0)/(road.width()/2.0);
        return 3+(int) Math.round(Math.clamp(road.getWidthInBlocks()/2, 2, 6)*Math.sqrt(1-side*side));
    }

    //Places the walls and the ceiling around the free space.
    private void placeTunnel(Road road, RoadType type, int row, List<Crossing> crossings) {
        int height = road.heights()[row];
        for (int lane = -1; lane <= road.width(); lane++) {
            if (!road.exists(row, lane)) {
                continue;
            }
            int x = road.getX(row, lane);
            int z = road.getZ(row, lane);
            int free = getTunnelHeight(road, type, lane);
            int highest = Math.max(free, Math.max(getTunnelHeight(road, type, lane-1), getTunnelHeight(road, type, lane+1)))+1;
            for (int i = free+1; i <= highest; i++) {
                int y = height+i;
                //Walls must not go through the road that this one meets.
                if (getCrossing(crossings, x, z, true) != null && terrain.getType(x, y, z).isAir()) {
                    continue;
                }
                if (type.tunnelLight() != null && lane == road.width()/2 && i == free+1 && road.isEvery(type.tunnelLightSpacing(), row, lane)) {
                    set(x, y, z, type.tunnelLight().createBlockData());
                } else if (!type.tunnelBlocks().isEmpty()) {
                    set(x, y, z, pick(type.tunnelBlocks(), x, y, z).createBlockData());
                }
            }
            //Plants on top of a low hill can't stand on the tunnel, and would drop items.
            for (int y = height+highest+1; y < world.getMaxHeight() && isPlant(terrain.getType(x, y, z)); y++) {
                set(x, y, z, air);
            }
        }
    }

    private static boolean isPlant(Material material) {
        return TALL_PLANTS.contains(material) || LOW_PLANTS.contains(material) || Tag.SMALL_FLOWERS.isTagged(material) || Tag.SAPLINGS.isTagged(material);
    }

    // ---- The road

    private void placeRow(Road road, RoadType type, int row, int start, List<Crossing> crossings) {
        RoadPattern pattern = getPattern(road, type);
        for (int lane = 0; lane < road.width(); lane++) {
            if (!road.exists(row, lane)) {
                continue;
            }
            int x = road.getX(row, lane);
            int z = road.getZ(row, lane);
            int height = road.getHeight(row, lane);
            int before = row == 0 ? start : road.getHeight(row-1, lane);
            int after = row == road.length()-1 ? height : road.getHeight(row+1, lane);
            BlockFace sideways = null;
            if (road.laneHeights() != null) {
                if (hasNeighbor(road, row, lane, height+1)) {
                    before = before == height-1 ? before : height+1;
                    after = after == height-1 ? after : height+1;
                }
                sideways = findSidewaysStep(road, row, lane);
            }
            Crossing crossing = getCrossing(crossings, x, z, true);
            if (crossing != null) {
                placeIntersection(road, type, row, lane, crossing);
            } else if (pattern != null) {
                placePattern(road, type, pattern, row, lane, before, after);
            } else if (road.isSidewalk(lane)) {
                placeSidewalk(road, type, x, height, z, before, after, sideways);
            } else {
                boolean isMiddle = road.isMiddle(lane) && !type.middleBlocks().isEmpty();
                boolean isLight = road.isMiddle(lane) && type.roadLight() != null && road.isEvery(type.roadLightSpacing(), row, lane);
                Material block = isLight ? type.roadLight()
                        : isMiddle ? type.middleBlocks().get(road.getStep(row)%type.middleBlocks().size()) : pick(type.roadBlocks(), x, height, z);
                placeWithStep(road, type, block.createBlockData(), isMiddle ? getMiddleStep(type, block) : type.roadStep(), x, height, z, before, after, sideways);
            }
        }
    }

    //If a block next to this one, that is part of the road, has this height.
    private static boolean hasNeighbor(Road road, int row, int lane, int height) {
        int[][] offsets = road.isDiagonal() ? new int[][]{{-1, -1}, {-1, 1}, {1, -1}, {1, 1}} : new int[][]{{-1, 0}, {1, 0}, {0, -1}, {0, 1}};
        for (int[] offset : offsets) {
            int otherRow = row+offset[0];
            int otherLane = lane+offset[1];
            if (otherRow >= 0 && otherRow < road.length() && otherLane >= 0 && otherLane < road.width() && road.getHeight(otherRow, otherLane) == height) {
                return true;
            }
        }
        return false;
    }

    //Where the high side of stairs is if the block to the left or right is one lower, or null.
    private static BlockFace findSidewaysStep(Road road, int row, int lane) {
        for (int side : new int[]{-1, 1}) {
            if (!road.isDiagonal() && lane+side >= 0 && lane+side < road.width() && road.getHeight(row, lane+side) == road.getHeight(row, lane)-1) {
                return getFace(road.getX(row, lane-side)-road.getX(row, lane), road.getZ(row, lane-side)-road.getZ(row, lane));
            }
        }
        return null;
    }

    //The gaps of a dashed line look like the rest of the road.
    private static Material getMiddleStep(RoadType type, Material block) {
        return type.roadBlocks().contains(block) ? type.roadStep() : type.middleStep();
    }

    private void placePattern(Road road, RoadType type, RoadPattern pattern, int row, int lane, int before, int after) {
        BlockData data = pattern.get(row, lane, 0);
        if (data == null) {
            return;
        }
        int x = road.getX(row, lane);
        int z = road.getZ(row, lane);
        int height = road.heights()[row];
        if (pattern.layers() > 1 && pattern.get(row, lane, 1) != null) {
            //There is something on top, so stairs wouldn't help.
            set(x, height, z, data);
            return;
        }
        //Blocks that don't have their own stairs or slab stay as they are.
        boolean needsSlab = road.isDiagonal() || type.steps() == RoadType.Steps.SLABS;
        Material step = needsSlab ? MatchingBlocks.findSlab(data.getMaterial()) : MatchingBlocks.findStairs(data.getMaterial());
        placeWithStep(road, type, data, step, x, height, z, before, after, null);
    }

    //If there is no space for tall things.
    private static boolean isTight(Road road, int row, int ground, List<Crossing> crossings) {
        return isTunnel(road, row, ground, crossings) || isNextToCrossing(crossings, row, 1)
                || crossings.stream().anyMatch(crossing -> row >= crossing.firstRow() && row <= crossing.lastRow() && crossing.height() > road.heights()[row]);
    }

    //The things of diagonal patterns are placed completely or not at all.
    private void placeThings(Road road, RoadType type, int row, int ground, List<Crossing> crossings) {
        if (isTight(road, row, ground, crossings)) {
            return;
        }
        for (Map<BlockVector, BlockData> blocks : createThings(road, type, row)) {
            if (blocks.keySet().stream().allMatch(block -> road.contains(block.getBlockX(), block.getBlockZ())
                    && getCrossing(crossings, block.getBlockX(), block.getBlockZ(), true) == null)) {
                blocks.forEach((position, data) -> set(position.getBlockX(), position.getBlockY(), position.getBlockZ(), data));
            }
        }
    }

    private List<Map<BlockVector, BlockData>> createThings(Road road, RoadType type, int row) {
        DiagonalPattern pattern = getDiagonalPattern(road, type);
        List<Map<BlockVector, BlockData>> things = new ArrayList<>();
        if (pattern == null) {
            return things;
        }
        for (DiagonalPattern.Thing thing : pattern.things()) {
            if (row%pattern.surface().length() == thing.row()) {
                Map<BlockVector, BlockData> blocks = new LinkedHashMap<>();
                thing.blocks().forEach((offset, data) -> blocks.put(new BlockVector(road.getX(row, thing.lane())+offset.getBlockX(),
                        road.heights()[row]+offset.getBlockY(), road.getZ(row, thing.lane())+offset.getBlockZ()), data));
                things.add(blocks);
            }
        }
        return things;
    }

    //Places everything of a pattern that is above the surface.
    private void placePatternTop(Road road, RoadType type, RoadPattern pattern, int row, int start, List<Crossing> crossings, boolean isTight) {
        int height = road.heights()[row];
        boolean isStep = (row == 0 ? start : road.heights()[row-1]) == height+1 || row < road.length()-1 && road.heights()[row+1] == height+1;
        for (int lane = 0; lane < road.width(); lane++) {
            int x = road.getX(row, lane);
            int z = road.getZ(row, lane);
            if (!road.exists(row, lane) || getCrossing(crossings, x, z, true) != null || isTight && pattern.isTall(row, lane)) {
                continue;
            }
            for (int layer = 1; layer < pattern.layers(); layer++) {
                BlockData data = pattern.get(row, lane, layer);
                if (data != null) {
                    boolean isSidewalkStep = layer == 1 && isStep && data instanceof Slab slab && slab.getType() == Slab.Type.BOTTOM;
                    set(x, height+layer, z, isSidewalkStep ? createSlab(data.getMaterial(), Slab.Type.DOUBLE) : data);
                }
            }
        }
    }

    /**
     * The roadway of both roads stays open and has no lines. Sidewalks only stop where the other road continues behind them,
     * so that corners and roads that end at another one keep theirs.
     */
    private void placeIntersection(Road road, RoadType type, int row, int lane, Crossing crossing) {
        Road old = crossing.old();
        int x = road.getX(row, lane);
        int z = road.getZ(row, lane);
        int height = road.heights()[row];
        int oldRow = old.getRow(x, z);
        int oldLane = old.getLane(x, z);

        RoadPattern pattern = getPattern(road, type);
        if (pattern != null && pattern.isHole(row, lane)) {
            //This road isn't here, so the older one continues.
            RoadPattern oldPattern = getPattern(old, crossing.oldType());
            if (old.isSidewalk(oldLane)) {
                placeSidewalk(old, crossing.oldType(), x, height, z, height, height, null);
            } else if (oldPattern == null || !oldPattern.isHole(oldRow, oldLane)) {
                set(x, height, z, pick(crossing.oldType().roadBlocks(), x, height, z).createBlockData());
            }
            return;
        }

        boolean isSidewalk = road.isSidewalk(lane);
        boolean isOldSidewalk = old.isSidewalk(oldLane);
        boolean oldContinues = road.isContinuedBy(old, oldRow, lane);
        boolean continues = old.isContinuedBy(road, row, oldLane);

        if (isSidewalk && (isOldSidewalk || !oldContinues)) {
            placeSidewalk(road, type, x, height, z, height, height, null);
        } else if (isOldSidewalk && !isSidewalk && !continues) {
            placeSidewalk(old, crossing.oldType(), x, height, z, height, height, null);
        } else {
            RoadType surface = isSidewalk ? crossing.oldType() : type;
            set(x, height, z, pick(surface.roadBlocks(), x, height, z).createBlockData());
        }
    }

    private void placeSidewalk(Road road, RoadType type, int x, int height, int z, int before, int after, BlockFace sideways) {
        Material block = pick(getSidewalkBlocks(type), x, height, z);
        if (!type.hasRaisedSidewalk()) {
            placeWithStep(road, type, block.createBlockData(), type.sidewalkStep(), x, height, z, before, after, sideways);
            return;
        }
        set(x, height, z, createSlab(block, Slab.Type.DOUBLE));
        //A full slab next to a higher row makes two half steps, so nobody has to jump.
        boolean isStep = before == height+1 || after == height+1;
        set(x, height+1, z, createSlab(block, isStep ? Slab.Type.DOUBLE : Slab.Type.BOTTOM));
    }

    static BlockData createSlab(Material material, Slab.Type slabType) {
        Slab slab = (Slab) material.createBlockData();
        slab.setType(slabType);
        return slab;
    }

    //The slab that matches these stairs. Slabs stay the same.
    private static Material getSlab(Material step) {
        return step == null || Tag.SLABS.isTagged(step) ? step : Material.matchMaterial(step.name().replace("_STAIRS", "_SLAB"));
    }

    private void placeWithStep(Road road, RoadType type, BlockData block, Material step, int x, int height, int z, int before, int after, BlockFace sideways) {
        BlockData data = block;
        if (data instanceof Slab && getPattern(road, type) == null) {
            data = createSlab(data.getMaterial(), Slab.Type.DOUBLE);
        }

        boolean isBelowStep = before == height+1 || after == height+1;
        if (road.isDiagonal()) {
            //Stairs can't face diagonally.
            Material slab = getSlab(step);
            if (type.steps() != RoadType.Steps.NONE && isBelowStep && slab != null) {
                set(x, height+1, z, createSlab(slab, Slab.Type.BOTTOM));
            }
        } else if (type.steps() == RoadType.Steps.STAIRS && step != null && (before == height-1 || after == height-1 || sideways != null)) {
            //Stairs are part of the higher row. Their high side is the direction they face.
            Stairs stairs = (Stairs) step.createBlockData();
            stairs.setFacing(before == height-1 ? road.direction() : after == height-1 ? road.direction().getOppositeFace() : sideways);
            data = stairs;
        } else if (type.steps() == RoadType.Steps.SLABS && step != null && isBelowStep) {
            //Slabs are on top of the lower row.
            set(x, height+1, z, createSlab(step, Slab.Type.BOTTOM));
        }
        set(x, height, z, data);
    }

    // ---- Streetlights

    private void placeTop(Road road, RoadType type, int row, int start, int ground, List<Crossing> crossings) {
        RoadPattern pattern = getPattern(road, type);
        if (pattern != null) {
            placePatternTop(road, type, pattern, row, start, crossings, isTight(road, row, ground, crossings));
            placeThings(road, type, row, ground, crossings);
        } else {
            placeStreetlights(road, type, row, ground, crossings);
        }
    }

    private void placeStreetlights(Road road, RoadType type, int row, int ground, List<Crossing> crossings) {
        StreetlightStyle style = type.streetlight();
        if (style == null || isTight(road, row, ground, crossings)) {
            return;
        }
        for (boolean isLeft : new boolean[]{true, false}) {
            int lane = getStreetlightLane(road, isLeft);
            if (road.isEvery(type.streetlightSpacing(), row, lane)) {
                Map<BlockVector, BlockData> blocks = createStreetlight(road, type, row, lane, isLeft ? 1 : -1);
                //On a diagonal road, the arm can reach an intersection that starts further along the road.
                if (blocks.keySet().stream().allMatch(block -> getCrossing(crossings, block.getBlockX(), block.getBlockZ(), true) == null)) {
                    blocks.forEach((position, data) -> set(position.getBlockX(), position.getBlockY(), position.getBlockZ(), data));
                }
            }
        }
    }

    //Without a sidewalk, streetlights are next to the road.
    private static int getStreetlightLane(Road road, boolean isLeft) {
        int outside = road.sidewalkWidth() > 0 ? 0 : 1;
        return isLeft ? -outside : road.width()-1+outside;
    }

    private static Map<BlockVector, BlockData> createStreetlight(Road road, RoadType type, int row, int lane, int inwards) {
        Map<BlockVector, BlockData> blocks = new LinkedHashMap<>();
        StreetlightStyle style = type.streetlight();
        int x = road.getX(row, lane);
        int z = road.getZ(row, lane);
        int height = road.getHeight(row, lane);

        //The pole needs a full block below it.
        Material base = pick(road.sidewalkWidth() > 0 ? getSidewalkBlocks(type) : type.roadBlocks(), x, height, z);
        BlockData baseData = base.createBlockData();
        if (baseData instanceof Slab slab) {
            slab.setType(Slab.Type.DOUBLE);
        }
        blocks.put(new BlockVector(x, height, z), baseData);

        //The arms from both sides must not touch each other.
        int armLength = Math.min(style.armLength(), (road.width()-1)/2-1);
        int top = height+style.height();
        for (int y = height+1; y <= top; y++) {
            blocks.put(new BlockVector(x, y, z), style.pole().createBlockData());
        }
        if (armLength <= 0) {
            blocks.put(new BlockVector(x, top+1, z), style.light().createBlockData());
            return blocks;
        }

        //Arms can't be diagonal, so on a diagonal road they are along z.
        BlockFace face = road.isDiagonal() ? getFace(0, road.direction().getModX()*inwards) : getFace(road.getX(row, lane+inwards)-x, road.getZ(row, lane+inwards)-z);
        blocks.put(new BlockVector(x, top, z), connect(style.pole().createBlockData(), true, face));
        for (int i = 1; i <= armLength; i++) {
            int armX = x+i*face.getModX();
            int armZ = z+i*face.getModZ();
            BlockData arm = style.pole().createBlockData();
            blocks.put(new BlockVector(armX, top, armZ), i == armLength ? connect(arm, false, face.getOppositeFace()) : connect(arm, false, face, face.getOppositeFace()));
            if (i == armLength) {
                BlockData light = style.light().createBlockData();
                if (light instanceof Lantern lantern) {
                    lantern.setHanging(true);
                }
                blocks.put(new BlockVector(armX, top-1, armZ), light);
            }
        }
        return blocks;
    }

    //Completely removes streetlights, and tall things of patterns, that have a cut block. Returns their rows.
    List<Integer> clearThings(Road old, RoadType type, int firstRow, int lastRow, Predicate<BlockVector> isCut) {
        List<Integer> cleared = new ArrayList<>();
        RoadPattern pattern = getPattern(old, type);
        int reach = LIGHT_CLEARANCE;
        for (int row = Math.max(0, firstRow-reach); row <= Math.min(old.length()-1, lastRow+reach); row++) {
            Map<BlockVector, BlockData> blocks = new HashMap<>();
            if (old.isDiagonal() && pattern != null) {
                for (Map<BlockVector, BlockData> thing : createThings(old, type, row)) {
                    if (clearIfCut(thing, null, old.heights()[row], isCut) && !cleared.contains(row)) {
                        cleared.add(row);
                    }
                }
            } else if (pattern != null) {
                for (int lane = 0; lane < old.width(); lane++) {
                    for (int layer = 1; layer < pattern.layers() && pattern.isTall(row, lane); layer++) {
                        if (pattern.get(row, lane, layer) != null) {
                            blocks.put(new BlockVector(old.getX(row, lane), old.heights()[row]+layer, old.getZ(row, lane)), pattern.get(row, lane, layer));
                        }
                    }
                }
                if (clearIfCut(blocks, null, old.heights()[row], isCut)) {
                    cleared.add(row);
                }
            } else if (type.streetlight() != null) {
                for (boolean isLeft : new boolean[]{true, false}) {
                    int lane = getStreetlightLane(old, isLeft);
                    if (old.isEvery(type.streetlightSpacing(), row, lane)) {
                        blocks = createStreetlight(old, type, row, lane, isLeft ? 1 : -1);
                        Material sidewalk = old.sidewalkWidth() > 0 && type.hasRaisedSidewalk() ? type.sidewalkBlocks().get(0) : null;
                        if (clearIfCut(blocks, sidewalk, old.getHeight(row, lane), isCut) && !cleared.contains(row)) {
                            cleared.add(row);
                        }
                    }
                }
            }
        }
        return cleared;
    }

    //Sidewalk is the slab that belongs below the pole, or null.
    private boolean clearIfCut(Map<BlockVector, BlockData> blocks, Material sidewalk, int height, Predicate<BlockVector> isCut) {
        if (blocks.keySet().stream().noneMatch(isCut)) {
            return false;
        }
        BlockVector bottom = null;
        for (Map.Entry<BlockVector, BlockData> block : blocks.entrySet()) {
            int x = block.getKey().getBlockX();
            int y = block.getKey().getBlockY();
            int z = block.getKey().getBlockZ();
            if (y > height && terrain.getType(x, y, z) == block.getValue().getMaterial()) {
                set(x, y, z, air);
                if (y == height+1) {
                    bottom = block.getKey();
                }
            }
        }
        if (bottom != null && sidewalk != null) {
            set(bottom.getBlockX(), bottom.getBlockY(), bottom.getBlockZ(), createSlab(sidewalk, Slab.Type.BOTTOM));
        }
        return true;
    }

    static BlockFace getFace(int modX, int modZ) {
        if (modX != 0) {
            return modX > 0 ? BlockFace.EAST : BlockFace.WEST;
        }
        return modZ > 0 ? BlockFace.SOUTH : BlockFace.NORTH;
    }

    //Fences, bars and walls don't connect to each other on their own.
    static BlockData connect(BlockData data, boolean isPole, BlockFace... faces) {
        for (BlockFace face : faces) {
            if (data instanceof MultipleFacing facing) {
                facing.setFace(face, true);
            } else if (data instanceof Wall wall) {
                wall.setHeight(face, Wall.Height.LOW);
                wall.setUp(isPole);
            }
        }
        return data;
    }
}
