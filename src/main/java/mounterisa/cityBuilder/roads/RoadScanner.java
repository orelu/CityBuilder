package mounterisa.cityBuilder.roads;

import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.TileState;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Leaves;
import org.bukkit.block.data.type.Slab;
import org.bukkit.util.BlockVector;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.IntPredicate;

/** Makes a road type out of a road in the world, or a pattern out of an intersection. */
public final class RoadScanner {

    /** Notes are about things that were left out. If there is a problem, there is no type. */
    public record Result(RoadType type, List<String> notes, String problem) {
    }

    private static class NotARoadException extends Exception {
        NotARoadException(String message) {
            super(message);
        }
    }

    private static final int MAX_MATERIALS = 16;
    private static final int MAX_INTERSECTION = 64;
    //How far a selection can go past the sides of the road.
    private static final int MAX_MARGIN = 20;

    private final World world;
    private final BlockVector min;
    private final BlockVector max;
    private final BlockFace direction;
    private final RoadTypes.Limits limits;
    private final List<String> notes = new ArrayList<>();

    private int rows;
    private int lanes;
    private int level;
    private BlockData[][][] blocks;

    private RoadScanner(World world, BlockVector min, BlockVector max, BlockFace direction, RoadTypes.Limits limits) {
        this.world = world;
        this.min = min;
        this.max = max;
        this.direction = direction;
        this.limits = limits;
    }

    public static Result scan(World world, BlockVector min, BlockVector max, BlockFace direction, String name, RoadTypes.Limits limits) {
        RoadScanner scanner = new RoadScanner(world, min, max, direction, limits);
        try {
            return new Result(scanner.scan(name), scanner.notes, null);
        } catch (NotARoadException e) {
            return new Result(null, List.of(), e.getMessage());
        }
    }

    /** Like for a road type, there is no pattern if there is a problem. */
    public record IntersectionResult(IntersectionPattern pattern, List<String> notes, String problem) {
    }

    /** Storage is used to find out where the roads are. This also works for intersections that were built by hand, if there is natural ground next to the roads. */
    public static IntersectionResult scanIntersection(World world, BlockVector min, BlockVector max, BlockFace direction, RoadTypes types, RoadStorage storage) {
        RoadScanner scanner = new RoadScanner(world, min, max, direction, types.getLimits());
        try {
            return new IntersectionResult(scanner.scanIntersection(types, storage), scanner.notes, null);
        } catch (NotARoadException e) {
            return new IntersectionResult(null, List.of(), e.getMessage());
        }
    }

    private IntersectionPattern scanIntersection(RoadTypes types, RoadStorage storage) throws NotARoadException {
        int sizeX = max.getBlockX()-min.getBlockX()+1;
        int sizeZ = max.getBlockZ()-min.getBlockZ()+1;
        rows = direction.getModX() != 0 ? sizeX : sizeZ;
        lanes = direction.getModX() != 0 ? sizeZ : sizeX;
        if (Math.max(rows, lanes) > MAX_INTERSECTION) {
            throw new NotARoadException("Your selection is "+sizeX+" by "+sizeZ+" blocks. An intersection can be up to "+MAX_INTERSECTION+" by "+MAX_INTERSECTION+".");
        }
        level = findLevel();
        readBlocks();
        checkRoof();
        for (int row = 0; row < rows; row++) {
            for (int lane = 0; lane < lanes; lane++) {
                if (isOutside(row, lane)) {
                    leaveOut(row, lane);
                }
            }
        }

        IntersectionPlanner.Place place = IntersectionPlanner.find(world, new BlockVector(min.getBlockX(), level, min.getBlockZ()), max, types, storage);
        IntersectionPattern pattern = place != null ? createKnownPattern(place) : createPattern();
        checkIntersection(pattern);
        return pattern;
    }

    private IntersectionPattern createKnownPattern(IntersectionPlanner.Place place) throws NotARoadException {
        int firstRow = Integer.MAX_VALUE;
        int lastRow = -1;
        int firstLane = Integer.MAX_VALUE;
        int lastLane = -1;
        for (int row = 0; row < rows; row++) {
            for (int lane = 0; lane < lanes; lane++) {
                Block block = getBlock(row, lane, level);
                if (block.getX() >= place.minX() && block.getX() <= place.maxX() && block.getZ() >= place.minZ() && block.getZ() <= place.maxZ()) {
                    firstRow = Math.min(firstRow, row);
                    lastRow = Math.max(lastRow, row);
                    firstLane = Math.min(firstLane, lane);
                    lastLane = Math.max(lastLane, lane);
                }
            }
        }
        List<BlockFace> sides = place.sides().stream().map(side -> IntersectionPattern.turn(side, -RoadPattern.getTurns(direction))).toList();
        if (sides.contains(BlockFace.SOUTH) && firstRow == 0 || sides.contains(BlockFace.NORTH) && lastRow == rows-1
                || sides.contains(BlockFace.WEST) && firstLane == 0 || sides.contains(BlockFace.EAST) && lastLane == lanes-1) {
            throw new NotARoadException("Your selection must also have a part of every road that leaves the intersection.");
        }
        return new IntersectionPattern(new RoadPattern(blocks).turnFrom(direction), firstLane, lastLane, firstRow, lastRow, sides);
    }

    //Finds the roads at the edges of the selection.
    private IntersectionPattern createPattern() throws NotARoadException {
        trim();
        int[] ahead = findRoad(lane -> blocks[rows-1][lane][0] != null, lanes);
        int[] behind = findRoad(lane -> blocks[0][lane][0] != null, lanes);
        int[] left = findRoad(row -> blocks[row][0][0] != null, rows);
        int[] right = findRoad(row -> blocks[row][lanes-1][0] != null, rows);
        int[] road = ahead != null ? ahead : behind;
        int[] otherRoad = left != null ? left : right;
        if (road == null || otherRoad == null) {
            throw new NotARoadException("This doesn't look like an intersection. Select one where straight roads meet, with a part of every road and the ground next to them.");
        }
        if (ahead != null && behind != null && !Arrays.equals(ahead, behind) || left != null && right != null && !Arrays.equals(left, right)) {
            throw new NotARoadException("The roads on opposite sides of this intersection have different widths, or don't line up.");
        }
        List<BlockFace> sides = new ArrayList<>();
        if (ahead != null) sides.add(BlockFace.NORTH);
        if (right != null) sides.add(BlockFace.EAST);
        if (behind != null) sides.add(BlockFace.SOUTH);
        if (left != null) sides.add(BlockFace.WEST);
        return new IntersectionPattern(new RoadPattern(blocks).turnFrom(direction), road[0], road[1], otherRoad[0], otherRoad[1], List.copyOf(sides));
    }

    //Returns the first and last position of the road at one edge, or null if there is none.
    private static int[] findRoad(IntPredicate isRoad, int size) throws NotARoadException {
        int[] found = null;
        int first = -1;
        for (int i = 0; i <= size; i++) {
            if (i < size && isRoad.test(i)) {
                first = first < 0 ? i : first;
            } else if (first >= 0) {
                if (i-first >= RoadTypes.MIN_WIDTH && (found == null || i-first > found[1]-found[0]+1)) {
                    found = new int[]{first, i-1};
                }
                first = -1;
            }
        }
        //The side of a road that goes past, instead of one that leaves the intersection.
        if (found != null && found[1]-found[0]+1 == size) {
            return null;
        }
        return found;
    }

    private void checkIntersection(IntersectionPattern pattern) throws NotARoadException {
        int surface = 0;
        int walkable = 0;
        int total = 0;
        Set<Material> materials = new HashSet<>();
        for (int row = 0; row < rows; row++) {
            for (int lane = 0; lane < lanes; lane++) {
                boolean isInLanes = lane >= pattern.firstLane() && lane <= pattern.lastLane();
                boolean isInRows = row >= pattern.firstRow() && row <= pattern.lastRow();
                boolean isRoad = isInLanes && (isInRows || pattern.sides().contains(row < pattern.firstRow() ? BlockFace.SOUTH : BlockFace.NORTH))
                        || isInRows && !isInLanes && pattern.sides().contains(lane < pattern.firstLane() ? BlockFace.WEST : BlockFace.EAST);
                if (!isRoad) {
                    continue;
                }
                total++;
                if (blocks[row][lane][0] != null) {
                    surface++;
                    materials.add(blocks[row][lane][0].getMaterial());
                }
                if (isWalkable(row, lane)) {
                    walkable++;
                }
            }
        }
        if (surface*4 < total*3 || walkable*2 < total) {
            throw new NotARoadException("This doesn't look like a level intersection, as there are gaps or something is in the way. Select a flat one.");
        }
        if (materials.size() > MAX_MATERIALS) {
            throw new NotARoadException("This doesn't look like an intersection, as its surface has "+materials.size()+" different blocks. The most is "+MAX_MATERIALS+".");
        }
    }

    private RoadType scan(String name) throws NotARoadException {
        int sizeX = max.getBlockX()-min.getBlockX()+1;
        int sizeZ = max.getBlockZ()-min.getBlockZ()+1;
        rows = direction.getModX() != 0 ? sizeX : sizeZ;
        lanes = direction.getModX() != 0 ? sizeZ : sizeX;
        if (rows > limits.maxPatternLength() || lanes > limits.maxWidth()+MAX_MARGIN) {
            throw new NotARoadException("Your selection is "+lanes+" wide and "+rows+" long in the direction you are facing. A road can be up to "
                    +limits.maxWidth()+" wide, and the selection up to "+limits.maxPatternLength()+" long.");
        }

        level = findLevel();
        readBlocks();
        checkRoof();
        leaveOutGround();
        trim();
        if (lanes < RoadTypes.MIN_WIDTH || lanes > limits.maxWidth()) {
            throw new NotARoadException("This road is "+lanes+" wide. Roads must be "+RoadTypes.MIN_WIDTH+" to "+limits.maxWidth()+" wide.");
        }
        checkRoad();
        blocks = Arrays.copyOf(blocks, findRepeat(blocks, Arrays::deepEquals));
        rows = blocks.length;
        return createType(name);
    }

    // ---- Reading the world

    //Row 0 is the closest to where the player is looking from, and lane 0 is on the left.
    private Block getBlock(int row, int lane, int y) {
        int x = switch (direction) {
            case EAST -> min.getBlockX()+row;
            case WEST -> max.getBlockX()-row;
            case SOUTH -> max.getBlockX()-lane;
            default -> min.getBlockX()+lane;
        };
        int z = switch (direction) {
            case EAST -> min.getBlockZ()+lane;
            case WEST -> max.getBlockZ()-lane;
            case SOUTH -> min.getBlockZ()+row;
            default -> max.getBlockZ()-row;
        };
        return world.getBlockAt(x, y, z);
    }

    private static boolean isSolid(Material material) {
        return material.isSolid() && !Tag.LEAVES.isTagged(material);
    }

    private static boolean isBottomSlab(BlockData data) {
        return data instanceof Slab slab && slab.getType() == Slab.Type.BOTTOM;
    }

    //Finds the height that most of the road has. Sidewalks can be selected by their slabs, so this also looks one block below.
    private int findLevel() throws NotARoadException {
        Map<Integer, Integer> heights = new TreeMap<>();
        int total = 0;
        for (int row = 0; row < rows; row++) {
            for (int lane = 0; lane < lanes; lane++) {
                int y = max.getBlockY();
                int lowest = Math.max(world.getMinHeight(), min.getBlockY()-1);
                while (y >= lowest && !isSolid(getBlock(row, lane, y).getType())) {
                    y--;
                }
                if (y < lowest || Terrain.isNatural(getBlock(row, lane, y).getType())) {
                    continue;
                }
                if (y > world.getMinHeight() && isBottomSlab(getBlock(row, lane, y).getBlockData())) {
                    Material below = getBlock(row, lane, y-1).getType();
                    if (isSolid(below) && !Terrain.isNatural(below)) {
                        y--;
                    }
                }
                heights.merge(y, 1, Integer::sum);
                total++;
            }
        }
        if (total == 0) {
            throw new NotARoadException("There is only natural ground or air in your selection. Select the blocks of a road.");
        }
        int mostCommon = heights.entrySet().stream().max(Map.Entry.comparingByValue()).orElseThrow().getKey();
        //Wide sidewalks can be bigger than the road between them.
        return heights.getOrDefault(mostCommon-1, 0)*5 >= total ? mostCommon-1 : mostCommon;
    }

    //Also finds a roof above the selection.
    private boolean isCovered(int row, int lane) {
        for (int y = level+2; y <= Math.min(level+RoadPattern.MAX_LAYER, world.getMaxHeight()-1); y++) {
            if (isSolid(getBlock(row, lane, y).getType())) {
                return true;
            }
        }
        return false;
    }

    private void checkRoof() throws NotARoadException {
        int surface = 0;
        int covered = 0;
        for (int row = 0; row < rows; row++) {
            for (int lane = 0; lane < lanes; lane++) {
                if (blocks[row][lane][0] != null && !isNatural(row, lane)) {
                    surface++;
                    if (isCovered(row, lane)) {
                        covered++;
                    }
                }
            }
        }
        if (covered*2 > surface) {
            throw new NotARoadException("This looks like a building or a tunnel. Select a road that is open at the top.");
        }
    }

    private void readBlocks() {
        //Sidewalks are often one block higher than what was selected.
        int top = Math.max(level+1, Math.min(max.getBlockY(), level+RoadPattern.MAX_LAYER));
        top = Math.min(top, world.getMaxHeight()-1);
        blocks = new BlockData[rows][lanes][top-level+1];
        Set<String> skipped = new TreeSet<>();
        boolean isCutOff = false;

        for (int row = 0; row < rows; row++) {
            for (int lane = 0; lane < lanes; lane++) {
                Block surface = getBlock(row, lane, level);
                if (isSolid(surface.getType())) {
                    blocks[row][lane][0] = surface.getBlockData();
                }
                for (int y = level+1; y <= top; y++) {
                    Block block = getBlock(row, lane, y);
                    if (!isPartOfRoad(block)) {
                        continue;
                    }
                    if (block.getState() instanceof TileState) {
                        skipped.add(block.getType().name().toLowerCase(Locale.ROOT));
                    } else {
                        blocks[row][lane][y-level] = block.getBlockData();
                    }
                }
                if (top+1 < world.getMaxHeight() && blocks[row][lane][top-level] != null && isPartOfRoad(getBlock(row, lane, top+1))) {
                    isCutOff = true;
                    if (top == level+1) {
                        blocks[row][lane][1] = null;
                    }
                }
            }
        }
        if (!skipped.isEmpty()) {
            notes.add("These blocks can't be copied and were left out: "+String.join(", ", skipped)+".");
        }
        if (isCutOff) {
            notes.add("Some things on the road are higher than your selection, or more than "+RoadPattern.MAX_LAYER+" blocks high, and aren't complete. "
                    +"To include streetlights, delete this type, use //expand "+RoadPattern.MAX_LAYER+" up and try again.");
        }
    }

    private static boolean isPartOfRoad(Block block) {
        Material material = block.getType();
        return !material.isAir() && !Terrain.isFluid(material) && !Tag.REPLACEABLE.isTagged(material) && !Tag.FLOWERS.isTagged(material)
                && !(block.getBlockData() instanceof Leaves leaves && !leaves.isPersistent());
    }

    private boolean isNatural(int row, int lane) {
        return blocks[row][lane][0] != null && Terrain.isNatural(blocks[row][lane][0].getMaterial());
    }

    //Roads can have uneven sides, or a selection that is too wide. Natural ground in the middle of a road is part of it.
    private void leaveOutGround() {
        for (int row = 0; row < rows; row++) {
            int left = 0;
            while (left < lanes && isOutside(row, left)) {
                leaveOut(row, left++);
            }
            int right = lanes-1;
            while (right > left && isOutside(row, right)) {
                leaveOut(row, right--);
            }
        }
    }

    private boolean isOutside(int row, int lane) {
        if (blocks[row][lane][0] != null && !isNatural(row, lane)) {
            return false;
        }
        //Slabs that are directly on the ground are a sidewalk.
        BlockData above = blocks[row][lane][1];
        return above == null || Terrain.isNatural(above.getMaterial())
                || !Tag.SLABS.isTagged(above.getMaterial()) && !above.getMaterial().isOccluding() || Tag.LOGS.isTagged(above.getMaterial());
    }

    private void leaveOut(int row, int lane) {
        blocks[row][lane][0] = null;
        //Streetlights next to the road are kept, but hills and trees aren't.
        for (int layer = 1; layer < blocks[row][lane].length; layer++) {
            BlockData data = blocks[row][lane][layer];
            if (data != null && (Terrain.isNatural(data.getMaterial()) || Tag.LOGS.isTagged(data.getMaterial()))) {
                blocks[row][lane][layer] = null;
            }
        }
    }

    private void trim() throws NotARoadException {
        int firstRow = 0;
        int lastRow = rows-1;
        while (firstRow <= lastRow && isEmptyRow(firstRow)) {
            firstRow++;
        }
        while (lastRow > firstRow && isEmptyRow(lastRow)) {
            lastRow--;
        }
        if (firstRow > lastRow) {
            throw new NotARoadException("There is no road in your selection.");
        }
        blocks = Arrays.copyOfRange(blocks, firstRow, lastRow+1);
        rows = blocks.length;

        int firstLane = 0;
        int lastLane = lanes-1;
        while (isEmptyLane(firstLane)) {
            firstLane++;
        }
        while (isEmptyLane(lastLane)) {
            lastLane--;
        }
        for (int row = 0; row < rows; row++) {
            blocks[row] = Arrays.copyOfRange(blocks[row], firstLane, lastLane+1);
        }
        lanes = lastLane-firstLane+1;
    }

    private boolean isEmptyRow(int row) {
        return Arrays.stream(blocks[row]).allMatch(column -> column[0] == null);
    }

    private boolean isEmptyLane(int lane) {
        return Arrays.stream(blocks).allMatch(row -> Arrays.stream(row[lane]).allMatch(data -> data == null));
    }

    // ---- Finding out if this is a road

    private boolean isWalkable(int row, int lane) {
        BlockData[] column = blocks[row][lane];
        return column[0] != null && (column[1] == null || !isSolid(column[1].getMaterial()) || isBottomSlab(column[1]))
                && (column.length < 3 || column[2] == null || !isSolid(column[2].getMaterial()));
    }

    private void checkRoad() throws NotARoadException {
        int surface = 0;
        boolean isRepeatable = true;
        Set<Material> materials = new HashSet<>();
        for (int row = 0; row < rows; row++) {
            int rowSurface = 0;
            int walkable = 0;
            boolean isConnected = false;
            for (int lane = 0; lane < lanes; lane++) {
                BlockData[] column = blocks[row][lane];
                if (column[0] != null) {
                    rowSurface++;
                    materials.add(column[0].getMaterial());
                }
                if (isWalkable(row, lane)) {
                    walkable++;
                    //As the pattern repeats, the first row comes after the last one.
                    isConnected |= isWalkable(Math.floorMod(row-1, rows), lane);
                }
            }
            if (walkable == 0 || walkable*3 < rowSurface) {
                throw new NotARoadException("This doesn't look like a level road. It is blocked, has a gap or changes its height "+(row+1)
                        +" blocks into the selection. Select a flat part of the road.");
            }
            if (row == 0) {
                isRepeatable = isConnected;
            } else if (!isConnected) {
                throw new NotARoadException("This road isn't connected "+(row+1)+" blocks into the selection.");
            }
            surface += rowSurface;
        }
        if (!isRepeatable) {
            throw new NotARoadException("The end of this road doesn't line up with its start, so it can't be repeated.");
        }

        if (surface*2 < rows*lanes) {
            throw new NotARoadException("Less than half of your selection is a road. Select a smaller area.");
        }
        if (materials.size() > MAX_MATERIALS) {
            throw new NotARoadException("This doesn't look like a road, as its surface has "+materials.size()+" different blocks. The most is "+MAX_MATERIALS+".");
        }
        if (isSideways()) {
            throw new NotARoadException("You seem to be facing the side of the road. Look along the road and try again.");
        }
    }

    //From the side, every row is a single lane of the road, and they are the same from both ends.
    private boolean isSideways() {
        if (rows < RoadTypes.MIN_WIDTH || lanes <= rows) {
            return false;
        }
        for (int row = 0; row < rows; row++) {
            for (int lane = 0; lane < lanes; lane++) {
                if (getLook(row, lane) == null || getLook(row, lane) != getLook(row, 0) || getLook(row, lane) != getLook(rows-1-row, lane)) {
                    return false;
                }
            }
        }
        for (int row = 1; row < rows; row++) {
            if (getLook(row, 0) != getLook(0, 0)) {
                return true;
            }
        }
        return false;
    }

    // ---- Creating the type

    private interface Comparison<T> {
        boolean isEqual(T first, T second);
    }

    //Returns how many rows there are before everything repeats. It has to be there at least twice to be sure.
    private static <T> int findRepeat(T[] rows, Comparison<T> comparison) {
        for (int length = 1; length*2 <= rows.length; length++) {
            boolean isRepeating = true;
            for (int row = length; row < rows.length && isRepeating; row++) {
                isRepeating = comparison.isEqual(rows[row], rows[row-length]);
            }
            if (isRepeating) {
                return length;
            }
        }
        return rows.length;
    }

    private boolean isRaised(int row, int lane) {
        return isBottomSlab(blocks[row][lane][1]);
    }

    //The block that can be seen from above, without streetlights and other things on the road.
    private Material getLook(int row, int lane) {
        BlockData data = blocks[row][lane][isRaised(row, lane) ? 1 : 0];
        return data == null ? null : data.getMaterial();
    }

    private static List<Material> sortByCount(List<Material> materials) {
        Map<Material, Integer> counts = new LinkedHashMap<>();
        materials.forEach(material -> counts.merge(material, 1, Integer::sum));
        return counts.entrySet().stream().sorted(Map.Entry.<Material, Integer>comparingByValue().reversed())
                .filter(entry -> entry.getValue()*7 >= materials.size()).limit(4).map(Map.Entry::getKey).toList();
    }

    //Returns null if most of the lane isn't a road.
    private Material getLaneLook(int lane) {
        Map<Material, Integer> counts = new HashMap<>();
        for (int row = 0; row < rows; row++) {
            counts.merge(getLook(row, lane) == null ? Material.AIR : getLook(row, lane), 1, Integer::sum);
        }
        Material look = counts.entrySet().stream().max(Map.Entry.comparingByValue()).orElseThrow().getKey();
        return look.isAir() ? null : look;
    }

    //Returns how many lanes on both sides are a sidewalk. Both sides have to look the same.
    private int findSidewalkWidth() {
        Material look = getLaneLook(0);
        if (look == null || look != getLaneLook(lanes-1)) {
            return 0;
        }
        int left = 0;
        while (left < lanes && getLaneLook(left) == look) {
            left++;
        }
        int right = 0;
        while (right < lanes && getLaneLook(lanes-1-right) == look) {
            right++;
        }
        int width = Math.min(left, right);
        return width*2 < lanes && width <= RoadTypes.MAX_SIDEWALK ? width : 0;
    }

    private RoadType createType(String name) throws NotARoadException {
        int sidewalkWidth = findSidewalkWidth();
        Material sidewalk = sidewalkWidth > 0 ? getLaneLook(0) : null;

        List<Material> roadway = new ArrayList<>();
        Material[] middle = new Material[rows];
        boolean hasMiddle = lanes-2*sidewalkWidth > 2;
        for (int row = 0; row < rows; row++) {
            middle[row] = getLook(row, lanes/2);
            hasMiddle &= middle[row] != null;
        }
        for (int row = 0; row < rows; row++) {
            for (int lane = sidewalkWidth; lane < lanes-sidewalkWidth; lane++) {
                boolean isMiddle = lane == (lanes-1)/2 || lane == lanes/2;
                if (blocks[row][lane][0] != null && !(hasMiddle && isMiddle)) {
                    roadway.add(blocks[row][lane][0].getMaterial());
                }
            }
        }
        if (roadway.isEmpty()) {
            throw new NotARoadException("There is no road between the sides of your selection.");
        }
        List<Material> roadBlocks = sortByCount(roadway);
        if (roadBlocks.isEmpty()) {
            roadBlocks = List.of(roadway.get(0));
        }
        Material mainBlock = roadBlocks.get(0);

        List<Material> middleBlocks = List.of();
        if (hasMiddle && Arrays.stream(middle).anyMatch(material -> material != mainBlock)) {
            middleBlocks = List.of(Arrays.copyOf(middle, findRepeat(middle, Object::equals)));
        }

        Material middleMain = middleBlocks.isEmpty() ? mainBlock : sortByCount(middleBlocks).stream().filter(block -> block != mainBlock).findFirst().orElse(mainBlock);
        Material tunnel = MatchingBlocks.findTunnelBlock(sidewalk != null ? sidewalk : mainBlock);
        RoadType type = new RoadType(name, lanes, middleBlocks, roadBlocks, sidewalkWidth, sidewalk == null ? List.of() : List.of(sidewalk),
                RoadType.Steps.STAIRS, MatchingBlocks.findStairs(mainBlock), MatchingBlocks.findStairs(middleMain),
                MatchingBlocks.findStairs(sidewalk == null ? mainBlock : sidewalk), null, 8, null, 12,
                false, List.of(tunnel), findLight(tunnel), 8, null);
        if (isSimple(type)) {
            return type;
        }
        //Every block of a pattern has its own steps.
        return new RoadType(name, lanes, middleBlocks, roadBlocks, sidewalkWidth, type.sidewalkBlocks(), RoadType.Steps.STAIRS, null, null, null, null, 8, null, 12,
                false, type.tunnelBlocks(), type.tunnelLight(), 8, new RoadPattern(blocks).turnFrom(direction));
    }

    //Uses the same light as the road, if it has one that can be part of a ceiling.
    private Material findLight(Material tunnel) {
        for (BlockData[][] row : blocks) {
            for (BlockData[] column : row) {
                for (BlockData data : column) {
                    if (data != null && (data.getMaterial() == Material.SEA_LANTERN || data.getMaterial() == Material.GLOWSTONE
                            || data.getMaterial() == Material.SHROOMLIGHT || data.getMaterial().name().endsWith("_FROGLIGHT"))) {
                        return data.getMaterial();
                    }
                }
            }
        }
        return MatchingBlocks.isWood(tunnel) ? Material.GLOWSTONE : Material.SEA_LANTERN;
    }

    //Simple roads don't need a pattern, so they can be built in any width.
    private boolean isSimple(RoadType type) {
        if (type.roadBlocks().size() != 1) {
            return false;
        }
        for (int row = 0; row < rows; row++) {
            for (int lane = 0; lane < lanes; lane++) {
                boolean isSidewalk = lane < type.sidewalkWidth() || lane >= lanes-type.sidewalkWidth();
                boolean isMiddle = lane == (lanes-1)/2 || lane == lanes/2;
                Material expected = isSidewalk ? type.sidewalkBlocks().get(0)
                        : isMiddle && !type.middleBlocks().isEmpty() ? type.middleBlocks().get(row%type.middleBlocks().size()) : type.roadBlocks().get(0);
                boolean isRaised = isSidewalk && type.hasRaisedSidewalk();
                BlockData[] column = blocks[row][lane];
                if (getLook(row, lane) != expected || isRaised(row, lane) != isRaised
                        || Arrays.stream(column).skip(isRaised ? 2 : 1).anyMatch(data -> data != null)
                        || !isRaised && !column[0].equals(expected.createBlockData())) {
                    return false;
                }
            }
        }
        return true;
    }
}
