package mounterisa.cityBuilder.roads;

import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.util.BlockVector;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Finds the best place for a building between roads, and prepares the ground there. The front faces the road that is closest to
 * the player. Everything else that isn't a road is covered with the base block.
 */
public final class LotPlanner {

    /** How many blocks can be selected, and how many can change. */
    public static final int MAX_AREA = 40_000;
    private static final int MAX_CHANGES = 1_000_000;

    //Roads can be this far away from the selection.
    private static final int MARGIN = 32;
    //How many rows of a road are checked together.
    private static final int SECTION = 5;
    //Roads that are much higher or lower don't change the height of the ground next to them.
    private static final int MAX_HEIGHT_DIFFERENCE = 12;
    private static final int TUNNEL_HEIGHT = 6;
    private static final int MAX_TUNNEL_DEPTH = 24;
    private static final int MAX_FILL = 64;
    //More ground than this on top of each other isn't a roof.
    private static final int ROOF_HEIGHT = 4;
    private static final int NONE = Integer.MAX_VALUE;

    //Clockwise. A building that isn't turned faces south.
    private static final BlockFace[] FACINGS = {BlockFace.SOUTH, BlockFace.WEST, BlockFace.NORTH, BlockFace.EAST};
    private static final BlockFace[] FLUID_SIDES = {BlockFace.UP, BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST};

    /**
     * The width is measured along the front of the building. The ground layer is the layer of the building that is as high as the
     * ground around it, or -1 if the whole building is on top of the ground. Without a base block, the natural ground is used.
     * Without a distance, the building is as close as possible to the center, or to the middle of the free space if that is null.
     */
    public record Request(World world, int minX, int minZ, int maxX, int maxZ, int playerX, int playerY, int playerZ,
                          int width, int depth, int height, int groundLayer, Material baseBlock, Integer distance, Center center) {
    }

    /** Both are twice the coordinate, as the middle can be between two blocks. */
    public record Center(int doubleX, int doubleZ) {

        static Center of(int minX, int minZ, int maxX, int maxZ) {
            return new Center(minX+maxX, minZ+maxZ);
        }
    }

    /**
     * The changes don't have the building itself. X, y and z are its lowest corner, and turns is how often it has to be turned
     * clockwise. The road is null if there is none, and built is how many blocks would be removed that somebody probably placed.
     */
    public record Plan(Map<BlockVector, BlockData> changes, int x, int y, int z, int turns, int distance, String road, int built, Material ground, String problem) {

        static Plan failed(String problem) {
            return new Plan(Map.of(), 0, 0, 0, 0, 0, null, 0, null, problem);
        }
    }

    //Better ones have a closer road, then a better distance to it, and then a shorter way to the player.
    private record Place(int x, int z, int turns, int gap, Road road, double roadDistance, long gapDifference, long playerDistance) {

        private static final Comparator<Place> BEST_FIRST = Comparator.comparingDouble(Place::roadDistance).thenComparingLong(Place::gapDifference)
                .thenComparingLong(Place::playerDistance);
    }

    private final Request request;
    private final World world;
    private final RoadTypes types;
    private final RoadStorage storage;
    private final Map<BlockVector, BlockData> changes = new HashMap<>();
    private final BlockData air = Material.AIR.createBlockData();

    //All of these have one value for each column, including the margin.
    private final int startX;
    private final int startZ;
    private final int sizeX;
    private final int sizeZ;
    private final Road[] roads;
    private final int[] roadHeights;
    private final int[] tunnels;
    private final boolean[] isReserved;
    private final boolean[] isOccupied;

    private int built = 0;
    //The middle of the free space around each column. Null if a distance is used.
    private Center[] centers;
    //The base block, or the most common block of the natural ground.
    private Material ground;

    private LotPlanner(Request request, RoadTypes types, RoadStorage storage) {
        this.request = request;
        this.world = request.world();
        this.types = types;
        this.storage = storage;
        this.startX = request.minX()-MARGIN;
        this.startZ = request.minZ()-MARGIN;
        this.sizeX = request.maxX()-request.minX()+1+2*MARGIN;
        this.sizeZ = request.maxZ()-request.minZ()+1+2*MARGIN;
        this.roads = new Road[sizeX*sizeZ];
        this.roadHeights = new int[sizeX*sizeZ];
        this.tunnels = new int[sizeX*sizeZ];
        this.isReserved = new boolean[sizeX*sizeZ];
        this.isOccupied = new boolean[sizeX*sizeZ];
        Arrays.fill(tunnels, NONE);
    }

    /** Returns null if the selection isn't too big. */
    public static String findProblem(int minX, int minZ, int maxX, int maxZ) {
        long area = (long) (maxX-minX+1)*(maxZ-minZ+1);
        return area <= MAX_AREA ? null : "Your selection is too big. It covers "+area+" blocks, but at most "+MAX_AREA+" are possible.";
    }

    public static Plan plan(Request request, RoadTypes types, RoadStorage storage) {
        String problem = findProblem(request.minX(), request.minZ(), request.maxX(), request.maxZ());
        return problem != null ? Plan.failed(problem) : new LotPlanner(request, types, storage).plan();
    }

    /** Only covers the ground, without a building. */
    public static Plan planGround(Request request, RoadTypes types, RoadStorage storage) {
        String problem = findProblem(request.minX(), request.minZ(), request.maxX(), request.maxZ());
        return problem != null ? Plan.failed(problem) : new LotPlanner(request, types, storage).planGround();
    }

    private Plan planGround() {
        findRoads();
        findBuildings();
        List<Integer> heights = new ArrayList<>();
        for (int i = 0; i < roads.length; i++) {
            if (roads[i] != null) {
                heights.add(roadHeights[i]);
            }
        }
        heights.sort(null);
        int level = heights.isEmpty() ? request.playerY() : heights.get(heights.size()/2);
        //A building without any blocks.
        Place place = new Place(request.minX(), request.minZ(), 0, 0, null, 0, 0, 0);
        isAboveTunnel(place, level, level);
        String problem = prepareGround(place, level, level);
        return problem != null ? Plan.failed(problem) : new Plan(sortChanges(), place.x(), level, place.z(), 0, 0, null, built, ground, null);
    }

    /** How many blocks above the ground look like somebody placed them. The surface of roads doesn't count. */
    public static int countBuilt(World world, int minX, int minZ, int maxX, int maxZ, RoadTypes types) {
        int count = 0;
        //In the nether, the highest block is the ceiling.
        for (int x = minX; x <= maxX && world.getEnvironment() != World.Environment.NETHER; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                count += countBuilt(world, x, z, types);
            }
        }
        return count;
    }

    private static int countBuilt(World world, int x, int z, RoadTypes types) {
        int count = 0;
        int roadBlocks = 0;
        int ground = 0;
        //A roof can be made of blocks that are also in the ground, so there has to be more than a thin layer of them.
        for (int y = world.getHighestBlockYAt(x, z); y > world.getMinHeight() && ground < ROOF_HEIGHT; y--) {
            Material material = world.getBlockAt(x, y, z).getType();
            ground = Terrain.isGround(material) ? ground+1 : 0;
            if (!isNatural(material)) {
                count++;
                roadBlocks += types.isRoadBlock(material) ? 1 : 0;
            }
        }
        //Houses can be made of the same blocks as roads, but a road is only one block high, or two with a raised sidewalk.
        return count == roadBlocks && count <= 2 ? 0 : count;
    }

    private Plan plan() {
        findRoads();
        findBuildings();
        Place place;
        int level;
        int bottom;
        do {
            place = findPlace();
            if (place == null) {
                return Plan.failed(describeSpace());
            }
            level = findLevel(place);
            bottom = level-request.groundLayer();
        } while (isAboveTunnel(place, level, bottom));

        if (bottom <= world.getMinHeight() || bottom+request.height() > world.getMaxHeight()) {
            return Plan.failed("There isn't enough space for this building between the bottom and the top of the world.");
        }
        String problem = prepareGround(place, level, bottom);
        if (problem != null) {
            return Plan.failed(problem);
        }
        return new Plan(sortChanges(), place.x(), bottom, place.z(), place.turns(), place.gap(), place.road() == null ? null : place.road().type(), built, ground, null);
    }

    // ---- Columns

    private int getIndex(int x, int z) {
        return (x-startX)*sizeZ+z-startZ;
    }

    private boolean isInside(int x, int z) {
        return x >= startX && x < startX+sizeX && z >= startZ && z < startZ+sizeZ;
    }

    private boolean isSelected(int x, int z) {
        return x >= request.minX() && x <= request.maxX() && z >= request.minZ() && z <= request.maxZ();
    }

    private boolean isFree(int x, int z) {
        int index = getIndex(x, z);
        return isSelected(x, z) && roads[index] == null && !isReserved[index] && !isOccupied[index];
    }

    // ---- What is already there

    private void findRoads() {
        Map<BlockVector, BlockData> restored = new HashMap<>();
        int centerX = (request.minX()+request.maxX())/2;
        int centerZ = (request.minZ()+request.maxZ())/2;
        for (SavedIntersection saved : storage.getIntersections(world.getName(), centerX, centerZ, Math.max(sizeX, sizeZ)/2+MARGIN)) {
            if (saved.isStillThere(world)) {
                saved.restore(world, restored);
                //For example rounded corners, which are next to the roads.
                for (SavedIntersection.Change change : saved.changes()) {
                    if (!change.after().getMaterial().isAir() && isInside(change.position().getBlockX(), change.position().getBlockZ())) {
                        isReserved[getIndex(change.position().getBlockX(), change.position().getBlockZ())] = true;
                    }
                }
            }
        }

        //The newest one is first, and covers older ones.
        List<Road> known = storage.getRoads(world.getName(), new RoadStorage.Area(startX, startZ, startX+sizeX-1, startZ+sizeZ-1));
        RoadPlanner tools = RoadPlanner.forRoads(world, types, known, restored);
        for (Road road : known) {
            RoadType type = types.get(road);
            for (int row = 0; type != null && row < road.length(); row += SECTION) {
                int last = Math.min(road.length()-1, row+SECTION-1);
                if (isClose(road, row, last) && tools.isStillThere(road, type, row, last)) {
                    addRows(road, type, row, last, restored);
                }
            }
        }
    }

    private boolean isClose(Road road, int firstRow, int lastRow) {
        for (int row : new int[]{firstRow, lastRow}) {
            for (int lane : new int[]{0, road.width()/2, road.width()-1}) {
                if (isInside(road.getX(row, lane), road.getZ(row, lane))) {
                    return true;
                }
            }
        }
        return false;
    }

    private void addRows(Road road, RoadType type, int firstRow, int lastRow, Map<BlockVector, BlockData> restored) {
        Set<Material> surface = type.getSurfaceBlocks();
        for (int row = firstRow; row <= lastRow; row++) {
            int middle = road.width()/2;
            boolean isTunnel = isTunnel(type, road.getX(row, middle), road.getHeight(row, middle), road.getZ(row, middle));
            for (int lane = -1; lane <= road.width(); lane++) {
                int x = road.getX(row, lane);
                int z = road.getZ(row, lane);
                if (!road.exists(row, lane) || !isInside(x, z)) {
                    continue;
                }
                int index = getIndex(x, z);
                int height = road.getHeight(row, lane);
                boolean isOnRoad = lane >= 0 && lane < road.width();
                if (isOnRoad && type.pattern() == null && isUndone(x, height, z, surface, restored)) {
                    continue;
                }
                if (isTunnel) {
                    tunnels[index] = tunnels[index] == NONE ? height : Math.max(tunnels[index], height);
                } else if (isOnRoad) {
                    if (roads[index] == null) {
                        roads[index] = road;
                        roadHeights[index] = height;
                    }
                } else if (type.streetlight() != null && world.getBlockAt(x, height+1, z).getType() == type.streetlight().pole()) {
                    //Without a sidewalk, streetlights are next to the road.
                    isReserved[index] = true;
                }
            }
        }
    }

    //If a new road is almost in the same place as one that was undone, a part of the old one can look like it is still there.
    private boolean isUndone(int x, int height, int z, Set<Material> surface, Map<BlockVector, BlockData> restored) {
        BlockData original = restored.get(new BlockVector(x, height, z));
        Material material = original != null ? original.getMaterial() : world.getBlockAt(x, height, z).getType();
        return !surface.contains(material) && (Terrain.isGround(material) || material == request.baseBlock());
    }

    //There can be no ground left on top of the ceiling.
    private boolean isTunnel(RoadType type, int x, int height, int z) {
        for (int y = height+TUNNEL_HEIGHT; y <= Math.min(height+MAX_TUNNEL_DEPTH, world.getMaxHeight()-1); y++) {
            Material material = world.getBlockAt(x, y, z).getType();
            if (Terrain.isGround(material) || type.tunnelBlocks().contains(material) || material == type.tunnelLight()) {
                return true;
            }
        }
        return false;
    }

    private void findBuildings() {
        for (SavedBuilding building : storage.getBuildings(world.getName(), new RoadStorage.Area(startX, startZ, startX+sizeX-1, startZ+sizeZ-1))) {
            if (!building.isStillThere(world)) {
                continue;
            }
            for (int x = Math.max(startX, building.minX()); x <= Math.min(startX+sizeX-1, building.maxX()); x++) {
                for (int z = Math.max(startZ, building.minZ()); z <= Math.min(startZ+sizeZ-1, building.maxZ()); z++) {
                    isOccupied[getIndex(x, z)] = true;
                }
            }
        }
    }

    // ---- The place

    //Turned by a quarter, the width of the building is along z.
    private int getSizeX(int turns) {
        return turns%2 == 0 ? request.width() : request.depth();
    }

    private int getSizeZ(int turns) {
        return turns%2 == 0 ? request.depth() : request.width();
    }

    private Place findPlace() {
        int[][] used = countUsed();
        centers = request.distance() == null ? findCenters() : null;
        Place best = null;
        for (int turns = 0; turns < 4; turns++) {
            int[] distances = findDistances(FACINGS[turns]);
            for (int x = request.minX(); x+getSizeX(turns)-1 <= request.maxX(); x++) {
                for (int z = request.minZ(); z+getSizeZ(turns)-1 <= request.maxZ(); z++) {
                    Place place = isSpace(used, x, z, turns) ? createPlace(x, z, turns, distances) : null;
                    if (place != null && (best == null || Place.BEST_FIRST.compare(place, best) < 0)) {
                        best = place;
                    }
                }
            }
        }
        return best != null ? best : findPlaceWithoutRoad(used);
    }

    //Every part of the selection that is between the same roads has its own center.
    private Center[] findCenters() {
        Center[] found = new Center[sizeX*sizeZ];
        if (request.center() != null) {
            Arrays.fill(found, request.center());
            return found;
        }
        for (int i = 0; i < found.length; i++) {
            if (found[i] != null || !isFree(startX+i/sizeZ, startZ+i%sizeZ)) {
                continue;
            }
            List<Integer> part = new ArrayList<>(List.of(i));
            //Replaced when the size of this part is known.
            found[i] = new Center(0, 0);
            int minX = Integer.MAX_VALUE;
            int minZ = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE;
            int maxZ = Integer.MIN_VALUE;
            for (int next = 0; next < part.size(); next++) {
                int x = startX+part.get(next)/sizeZ;
                int z = startZ+part.get(next)%sizeZ;
                minX = Math.min(minX, x);
                minZ = Math.min(minZ, z);
                maxX = Math.max(maxX, x);
                maxZ = Math.max(maxZ, z);
                for (BlockFace side : FACINGS) {
                    int sideX = x+side.getModX();
                    int sideZ = z+side.getModZ();
                    if (isSelected(sideX, sideZ) && isFree(sideX, sideZ) && found[getIndex(sideX, sideZ)] == null) {
                        found[getIndex(sideX, sideZ)] = found[i];
                        part.add(getIndex(sideX, sideZ));
                    }
                }
            }
            Center center = Center.of(minX, minZ, maxX, maxZ);
            part.forEach(index -> found[index] = center);
        }
        return found;
    }

    //How far a building at this place is from the center.
    private long getCenterDistance(int x, int z, int turns) {
        Center center = centers[getIndex(x, z)];
        //Half a block doesn't matter.
        long differenceX = Math.max(0, Math.abs(2L*x+getSizeX(turns)-1-center.doubleX())-1);
        long differenceZ = Math.max(0, Math.abs(2L*z+getSizeZ(turns)-1-center.doubleZ())-1);
        return differenceX*differenceX+differenceZ*differenceZ;
    }

    //How many columns can't be used from the corner of the selection up to each one, so that any rectangle can be checked at once.
    private int[][] countUsed() {
        int[][] used = new int[request.maxX()-request.minX()+2][request.maxZ()-request.minZ()+2];
        for (int i = 1; i < used.length; i++) {
            for (int j = 1; j < used[i].length; j++) {
                used[i][j] = used[i-1][j]+used[i][j-1]-used[i-1][j-1]+(isFree(request.minX()+i-1, request.minZ()+j-1) ? 0 : 1);
            }
        }
        return used;
    }

    private boolean isSpace(int[][] used, int x, int z, int turns) {
        int i = x-request.minX();
        int j = z-request.minZ();
        int endI = i+getSizeX(turns);
        int endJ = j+getSizeZ(turns);
        return used[endI][endJ]-used[i][endJ]-used[endI][j]+used[i][j] == 0;
    }

    //How many blocks there are between each column and the first road in this direction.
    private int[] findDistances(BlockFace facing) {
        int[] distances = new int[sizeX*sizeZ];
        boolean isForward = facing.getModX()+facing.getModZ() > 0;
        for (int i = 0; i < distances.length; i++) {
            int index = isForward ? distances.length-1-i : i;
            int x = startX+index/sizeZ;
            int z = startZ+index%sizeZ;
            int nextX = x+facing.getModX();
            int nextZ = z+facing.getModZ();
            distances[index] = NONE;
            if (isInside(nextX, nextZ)) {
                int next = getIndex(nextX, nextZ);
                if (roads[next] != null) {
                    distances[index] = 0;
                } else if (!isOccupied[next] && distances[next] != NONE) {
                    distances[index] = distances[next]+1;
                }
            }
        }
        return distances;
    }

    //The columns along the front, from one side to the other.
    private int[][] getFront(int x, int z, int turns) {
        BlockFace facing = FACINGS[turns];
        int[][] front = new int[request.width()][];
        for (int i = 0; i < front.length; i++) {
            front[i] = turns%2 == 0 ? new int[]{x+i, facing.getModZ() > 0 ? z+request.depth()-1 : z}
                    : new int[]{facing.getModX() > 0 ? x+request.depth()-1 : x, z+i};
        }
        return front;
    }

    //Returns null if there is no road in front of it.
    private Place createPlace(int x, int z, int turns, int[] distances) {
        int[][] front = getFront(x, z, turns);
        int[] middle = front[front.length/2];
        int middleDistance = distances[getIndex(middle[0], middle[1])];
        if (middleDistance == NONE) {
            return null;
        }
        int gap = middleDistance;
        for (int[] column : front) {
            gap = Math.min(gap, distances[getIndex(column[0], column[1])]);
        }
        Road road = roads[getIndex(middle[0]+(middleDistance+1)*FACINGS[turns].getModX(), middle[1]+(middleDistance+1)*FACINGS[turns].getModZ())];
        double roadDistance = road.getDistance(request.playerX(), request.playerZ())/road.getRowsPerBlock();
        return new Place(x, z, turns, gap, road, roadDistance, getDifference(x, z, turns, gap), getPlayerDistance(middle));
    }

    //Closer than what was asked for is better than further away.
    private long getDifference(int x, int z, int turns, int gap) {
        if (request.distance() == null) {
            return getCenterDistance(x, z, turns);
        }
        return gap <= request.distance() ? request.distance()-gap : MAX_AREA+gap;
    }

    private long getPlayerDistance(int[] column) {
        long x = column[0]-request.playerX();
        long z = column[1]-request.playerZ();
        return x*x+z*z;
    }

    //The front faces the side of the selection that is closest to the player, as if there was a road.
    private Place findPlaceWithoutRoad(int[][] used) {
        int[] outside = {request.playerZ()-request.maxZ(), request.minX()-request.playerX(), request.minZ()-request.playerZ(), request.playerX()-request.maxX()};
        int turns = 0;
        for (int i = 1; i < outside.length; i++) {
            if (outside[i] > outside[turns]) {
                turns = i;
            }
        }
        Place best = null;
        for (int x = request.minX(); x+getSizeX(turns)-1 <= request.maxX(); x++) {
            for (int z = request.minZ(); z+getSizeZ(turns)-1 <= request.maxZ(); z++) {
                if (!isSpace(used, x, z, turns)) {
                    continue;
                }
                int gap = switch (turns) {
                    case 0 -> request.maxZ()-(z+getSizeZ(turns)-1);
                    case 1 -> x-request.minX();
                    case 2 -> z-request.minZ();
                    default -> request.maxX()-(x+getSizeX(turns)-1);
                };
                int[][] front = getFront(x, z, turns);
                Place place = new Place(x, z, turns, gap, null, 0, getDifference(x, z, turns, gap), getPlayerDistance(front[front.length/2]));
                if (best == null || Place.BEST_FIRST.compare(place, best) < 0) {
                    best = place;
                }
            }
        }
        return best;
    }

    private String describeSpace() {
        String needed = "This building is "+request.width()+" wide and "+request.depth()+" deep";
        int[] space = findBiggestSpace();
        if (space[0] == 0) {
            return "There is no free space in your selection. "+needed+". Select an area between roads, without other buildings.";
        }
        return "Your selection isn't big enough. "+needed+", but the biggest free space in it is "+space[0]+" (x) by "+space[1]+" (z). Select a bigger area, or use a smaller building.";
    }

    //The biggest rectangle without roads and buildings.
    private int[] findBiggestSpace() {
        int[] best = {0, 0};
        int[] lengths = new int[request.maxZ()-request.minZ()+1];
        for (int x = request.minX(); x <= request.maxX(); x++) {
            Deque<Integer> open = new ArrayDeque<>();
            for (int i = 0; i <= lengths.length; i++) {
                if (i < lengths.length) {
                    lengths[i] = isFree(x, request.minZ()+i) ? lengths[i]+1 : 0;
                }
                int length = i < lengths.length ? lengths[i] : 0;
                while (!open.isEmpty() && lengths[open.peek()] >= length) {
                    int closed = lengths[open.pop()];
                    int width = i-(open.isEmpty() ? 0 : open.peek()+1);
                    if (closed*width > best[0]*best[1]) {
                        best = new int[]{closed, width};
                    }
                }
                open.push(i);
            }
        }
        return best;
    }

    // ---- The ground

    //The ground is as high as the road in front of the building.
    private int findLevel(Place place) {
        if (place.road() == null) {
            int surface = new Terrain(world, types, Map.of()).findSurface(request.playerX(), request.playerZ(), request.playerY());
            return surface == Terrain.NONE ? request.playerY() : surface;
        }
        int[] distances = findDistances(FACINGS[place.turns()]);
        List<Integer> heights = new ArrayList<>();
        for (int[] column : getFront(place.x(), place.z(), place.turns())) {
            int distance = distances[getIndex(column[0], column[1])];
            if (distance != NONE) {
                heights.add(roadHeights[getIndex(column[0]+(distance+1)*FACINGS[place.turns()].getModX(), column[1]+(distance+1)*FACINGS[place.turns()].getModZ())]);
            }
        }
        heights.sort(null);
        return heights.get(heights.size()/2);
    }

    //Next to a road, the ground is as high as that road. It can change by one with every block further away.
    private int[] findHeights(int level) {
        int[] heights = new int[sizeX*sizeZ];
        int[] distances = new int[sizeX*sizeZ];
        int[] closest = new int[sizeX*sizeZ];
        Arrays.fill(heights, level);
        Arrays.fill(distances, NONE);
        Deque<Integer> queue = new ArrayDeque<>();
        for (int i = 0; i < roads.length; i++) {
            if (roads[i] != null && Math.abs(roadHeights[i]-level) <= MAX_HEIGHT_DIFFERENCE) {
                distances[i] = 0;
                closest[i] = roadHeights[i];
                queue.add(i);
            }
        }
        while (!queue.isEmpty()) {
            int index = queue.remove();
            if (distances[index] > 0) {
                int difference = distances[index]-1;
                heights[index] = Math.clamp(level, closest[index]-difference, closest[index]+difference);
            }
            for (BlockFace side : FACINGS) {
                int x = startX+index/sizeZ+side.getModX();
                int z = startZ+index%sizeZ+side.getModZ();
                if (isInside(x, z) && distances[getIndex(x, z)] == NONE) {
                    distances[getIndex(x, z)] = distances[index]+1;
                    closest[getIndex(x, z)] = closest[index];
                    queue.add(getIndex(x, z));
                }
            }
        }
        return heights;
    }

    //Returns what is wrong, or null.
    private String prepareGround(Place place, int level, int bottom) {
        int[] heights = findHeights(level);
        int endX = place.x()+getSizeX(place.turns())-1;
        int endZ = place.z()+getSizeZ(place.turns())-1;
        Terrain terrain = new Terrain(world, types, Map.of());
        TreeFinder trees = new TreeFinder(world, Map.of());
        for (int x = request.minX(); x <= request.maxX(); x++) {
            for (int z = request.minZ(); z <= request.maxZ(); z++) {
                if (isFree(x, z)) {
                    int surface = terrain.findSurface(x, z, heights[getIndex(x, z)]);
                    if (surface != Terrain.NONE) {
                        trees.search(x, surface, z);
                    }
                }
            }
        }
        for (Block block : trees.getFound()) {
            changes.put(new BlockVector(block.getX(), block.getY(), block.getZ()), air);
        }

        ground = request.baseBlock() != null ? request.baseBlock() : findCommonGround(terrain, heights);
        BlockData filling = Terrain.getFilling(ground).createBlockData();
        for (int x = request.minX(); x <= request.maxX(); x++) {
            for (int z = request.minZ(); z <= request.maxZ(); z++) {
                if (!isFree(x, z)) {
                    continue;
                }
                boolean isBuilding = x >= place.x() && x <= endX && z >= place.z() && z <= endZ;
                int height = isBuilding ? level : heights[getIndex(x, z)];
                int lowest = isBuilding ? Math.min(bottom, height+1) : height+1;
                Material block = request.baseBlock() != null ? ground : pickGround(terrain, x, z, heights[getIndex(x, z)]);
                boolean isUnchanged = request.baseBlock() == null && !isBuilding && world.getBlockAt(x, height, z).getType() == block && !world.getBlockAt(x, height+1, z).getType().isOccluding();
                clearAbove(x, lowest, z, height, isBuilding, isUnchanged);
                if (lowest == height+1) {
                    set(x, height, z, block.createBlockData());
                }
                fillBelow(x, Math.min(lowest, height)-1, z, Terrain.getFilling(block).createBlockData());
                if (changes.size() > MAX_CHANGES) {
                    return "Too many blocks have to change here. Select a smaller area, or one where the ground is about as high as the road.";
                }
            }
        }
        holdBackFluids(place.x(), bottom, place.z(), endX, level, endZ, filling);
        return null;
    }

    private Material findCommonGround(Terrain terrain, int[] heights) {
        Map<Material, Integer> counts = new HashMap<>();
        for (int x = request.minX(); x <= request.maxX(); x++) {
            for (int z = request.minZ(); z <= request.maxZ(); z++) {
                Material material = isFree(x, z) ? findGround(terrain, x, z, heights[getIndex(x, z)]) : null;
                if (material != null) {
                    counts.merge(material, 1, Integer::sum);
                }
            }
        }
        return counts.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(Material.GRASS_BLOCK);
    }

    //Returns null if there is water, or something that isn't a full block.
    private static Material findGround(Terrain terrain, int x, int z, int start) {
        int surface = terrain.findSurface(x, z, start);
        Material material = surface == Terrain.NONE ? null : terrain.getType(x, surface, z);
        return material != null && Terrain.isGround(material) && Filling.isFullBlock(material) ? material : null;
    }

    //Bare dirt is only used if there is no grass around it.
    private Material pickGround(Terrain terrain, int x, int z, int start) {
        Material material = findGround(terrain, x, z, start);
        return material == null || material == Material.DIRT && Terrain.isSoil(ground) ? ground : material;
    }

    //The ground above tunnels stays the same if it would be too thin otherwise. Returns true if the building needs another place because of that.
    private boolean isAboveTunnel(Place place, int level, int bottom) {
        int[] heights = findHeights(level);
        boolean isAbove = false;
        for (int x = request.minX(); x <= request.maxX(); x++) {
            for (int z = request.minZ(); z <= request.maxZ(); z++) {
                int index = getIndex(x, z);
                if (tunnels[index] == NONE || !isFree(x, z)) {
                    continue;
                }
                boolean isBuilding = x >= place.x() && x < place.x()+getSizeX(place.turns()) && z >= place.z() && z < place.z()+getSizeZ(place.turns());
                int lowest = isBuilding ? Math.min(bottom, level+1) : heights[index]+1;
                if (tunnels[index]+TUNNEL_HEIGHT >= lowest-1) {
                    isReserved[index] = true;
                    isAbove |= isBuilding;
                }
            }
        }
        return isAbove;
    }

    private void set(int x, int y, int z, BlockData data) {
        BlockVector position = new BlockVector(x, y, z);
        //With several buildings in the same area, most of the ground is already there.
        if (world.getBlockAt(x, y, z).getBlockData().equals(data)) {
            changes.remove(position);
        } else {
            changes.put(position, data);
        }
    }

    private void clearAbove(int x, int lowest, int z, int ground, boolean isBuilding, boolean keepsPlants) {
        //In the nether, the highest block is the ceiling.
        int top = world.getEnvironment() == World.Environment.NETHER ? ground+Math.max(16, request.height()) : Math.max(ground+request.height(), world.getHighestBlockYAt(x, z)+2);
        for (int y = lowest; y <= Math.min(top, world.getMaxHeight()-1); y++) {
            Material material = world.getBlockAt(x, y, z).getType();
            if (material.isAir() || keepsPlants && ObjectKind.isPlant(material, EnumSet.of(ObjectKind.FLOWERS, ObjectKind.PLANTS))) {
                continue;
            }
            //The rest of this tree is outside of the selection.
            if (!isBuilding && Tag.LEAVES.isTagged(material)) {
                continue;
            }
            if (y > ground && !isNatural(material)) {
                built++;
            }
            set(x, y, z, air);
        }
    }

    private static boolean isNatural(Material material) {
        return !material.isSolid() || Terrain.isGround(material) || Tag.LOGS.isTagged(material) || Tag.LEAVES.isTagged(material) || Tag.WART_BLOCKS.isTagged(material)
                || material == Material.MUSHROOM_STEM || material == Material.BROWN_MUSHROOM_BLOCK || material == Material.RED_MUSHROOM_BLOCK
                || material == Material.CACTUS || material == Material.BAMBOO || material == Material.PUMPKIN || material == Material.MELON;
    }

    private void fillBelow(int x, int start, int z, BlockData filling) {
        int y = start;
        while (y > world.getMinHeight() && start-y < MAX_FILL && !isFirm(world.getBlockAt(x, y, z).getType())) {
            y--;
        }
        //Over the void, only the surface is placed.
        if (start-y >= MAX_FILL || y <= world.getMinHeight()) {
            return;
        }
        for (int i = y+1; i <= start; i++) {
            set(x, i, z, filling);
        }
    }

    private static boolean isFirm(Material material) {
        return !Terrain.isFluid(material) && (Terrain.isGround(material) || material.isOccluding() && !Tag.LOGS.isTagged(material));
    }

    //Otherwise water and lava would flow into the space that was cleared, or into the cellar of the building.
    private void holdBackFluids(int minX, int bottom, int minZ, int maxX, int level, int maxZ, BlockData filling) {
        List<BlockVector> open = new ArrayList<>();
        changes.forEach((position, data) -> {
            if (data.getMaterial().isAir()) {
                open.add(position);
            }
        });
        for (int y = bottom; y <= level; y++) {
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    if (x == minX || x == maxX || z == minZ || z == maxZ) {
                        open.add(new BlockVector(x, y, z));
                    }
                }
            }
        }
        for (BlockVector position : open) {
            for (BlockFace side : FLUID_SIDES) {
                int x = position.getBlockX()+side.getModX();
                int y = position.getBlockY()+side.getModY();
                int z = position.getBlockZ()+side.getModZ();
                boolean isBuilding = x >= minX && x <= maxX && z >= minZ && z <= maxZ && y >= bottom;
                if (!isBuilding && y < world.getMaxHeight() && !changes.containsKey(new BlockVector(x, y, z)) && Terrain.isFluid(world.getBlockAt(x, y, z).getType())) {
                    set(x, y, z, filling);
                }
            }
        }
    }

    //Plants would drop if the block below them was removed first, and sand would fall.
    private Map<BlockVector, BlockData> sortChanges() {
        List<BlockVector> cleared = new ArrayList<>();
        List<BlockVector> placed = new ArrayList<>();
        changes.forEach((position, data) -> (data.getMaterial().isAir() ? cleared : placed).add(position));
        cleared.sort(Comparator.comparingInt(position -> -position.getBlockY()));
        placed.sort(Comparator.comparingInt(BlockVector::getBlockY));
        Map<BlockVector, BlockData> sorted = new LinkedHashMap<>();
        cleared.forEach(position -> sorted.put(position, air));
        placed.forEach(position -> sorted.put(position, changes.get(position)));
        return sorted;
    }
}
