package mounterisa.cityBuilder.roads;

import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.util.BlockVector;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Plans several roads along x and z that cross each other. Nothing is built if one of them isn't possible. */
public final class RoadGrid {

    public static final int MAX_ROADS = 50;
    //Between two roads there has to be space for tunnel walls and streetlights.
    private static final int MIN_GAP = 2;
    //The surface of all roads together. More would freeze the server for too long.
    private static final int MAX_BLOCKS = 60_000;

    /** The outer roads are at the edges of the area. Y is only used as the height of straight roads, and to find the ground.
     *  Objects is what is cleared in the whole area, and objectDistance is how far from the roads trees are cleared. */
    public record Request(World world, int minX, int minZ, int maxX, int maxZ, int y, int roadsAlongX, int roadsAlongZ, RoadType type, int width,
                          int sidewalkWidth, int terrainFactor, int objectDistance, Set<ObjectKind> objects, Filling filling, boolean isFullMap) {
    }

    //How many rows of an older road are checked together.
    private static final int CHECKED_ROWS = 5;
    //How many blocks can be searched for trees and other objects.
    private static final int MAX_OBJECT_AREA = 90_000;

    private final Request request;
    private final RoadTypes types;
    private final int sizeX;
    private final int sizeZ;

    private RoadGrid(Request request, RoadTypes types) {
        this.request = request;
        this.types = types;
        this.sizeX = request.maxX()-request.minX()+1;
        this.sizeZ = request.maxZ()-request.minZ()+1;
    }

    /** The area between two roads, or between a road and the edge. */
    public record Lot(int minX, int minZ, int maxX, int maxZ) {

        public int sizeX() {
            return maxX-minX+1;
        }

        public int sizeZ() {
            return maxZ-minZ+1;
        }
    }

    /** Everything in the area of a possible grid that isn't a road. */
    public static List<Lot> getLots(Request request, RoadTypes types) {
        RoadGrid grid = new RoadGrid(request, types);
        List<Lot> lots = new ArrayList<>();
        for (int[] x : grid.findGaps(grid.spread(request.roadsAlongZ(), grid.sizeX), grid.sizeX)) {
            for (int[] z : grid.findGaps(grid.spread(request.roadsAlongX(), grid.sizeZ), grid.sizeZ)) {
                lots.add(new Lot(request.minX()+x[0], request.minZ()+z[0], request.minX()+x[1], request.minZ()+z[1]));
            }
        }
        return lots;
    }

    private List<int[]> findGaps(int[] offsets, int size) {
        List<int[]> gaps = new ArrayList<>();
        int start = 0;
        for (int offset : offsets) {
            if (offset > start) {
                gaps.add(new int[]{start, offset-1});
            }
            start = offset+request.width();
        }
        if (start < size) {
            gaps.add(new int[]{start, size-1});
        }
        return gaps;
    }

    /** Returns why this grid isn't possible, or null. This doesn't look at the world. */
    public static String findProblem(Request request, RoadTypes types) {
        return new RoadGrid(request, types).findProblem();
    }

    public static RoadPlanner.Plan plan(Request request, RoadTypes types, RoadStorage storage) {
        RoadGrid grid = new RoadGrid(request, types);
        String problem = grid.findProblem();
        return problem != null ? RoadPlanner.Plan.failed(problem) : grid.plan(storage);
    }

    private static int getNeededSize(int roads, int width) {
        return roads*width+(roads-1)*MIN_GAP;
    }

    private String findProblem() {
        int width = request.width();
        //Roads along x are next to each other along z.
        int neededX = getNeededSize(request.roadsAlongZ(), width);
        int neededZ = getNeededSize(request.roadsAlongX(), width);
        if (sizeX < neededX || sizeZ < neededZ) {
            return "Your selection is too small. It is "+sizeX+" (x) by "+sizeZ+" (z) blocks, but this grid needs at least "+neededX+" by "+neededZ
                    +", so that its roads, which are "+width+" wide, don't overlap. Select a bigger area, or use fewer or narrower roads.";
        }
        int maxLength = types.getLimits().maxLength();
        if (Math.max(sizeX, sizeZ) > maxLength) {
            return "Your selection is too big. It is "+sizeX+" (x) by "+sizeZ+" (z) blocks, but roads can't be longer than "+maxLength+".";
        }
        long blocks = (long) width*(request.roadsAlongX()*sizeX+request.roadsAlongZ()*sizeZ);
        if (blocks > MAX_BLOCKS) {
            return "This grid is too big to build at once. Its roads have "+blocks+" blocks, but at most "+MAX_BLOCKS+" are possible. Select a smaller area, or use fewer or narrower roads.";
        }
        if (!request.objects().isEmpty() && (long) sizeX*sizeZ > MAX_OBJECT_AREA) {
            return "Your selection is too big to clear everything in it at once. It covers "+(long) sizeX*sizeZ+" blocks, but at most "+MAX_OBJECT_AREA
                    +" are possible. Select a smaller area, or use a distance like objects:10.";
        }
        return null;
    }

    private void clearObjects(Map<BlockVector, BlockData> changes) {
        Terrain terrain = new Terrain(request.world(), types, Map.of());
        TreeFinder trees = new TreeFinder(request.world(), Map.of());
        int[] last = new int[sizeZ];
        Arrays.fill(last, request.y());
        for (int x = request.minX(); x <= request.maxX(); x++) {
            for (int i = 0; i < sizeZ; i++) {
                //Starting at the height of a neighbor makes this work on steep hills too.
                int surface = terrain.findSurface(x, request.minZ()+i, x == request.minX() && i > 0 ? last[i-1] : last[i]);
                if (surface != Terrain.NONE) {
                    last[i] = surface;
                    trees.search(x, surface, request.minZ()+i, request.objects());
                }
                //That can be the bottom of a cave. In the nether, the highest block is the ceiling.
                if (request.world().getEnvironment() != World.Environment.NETHER) {
                    int highest = terrain.findSurface(x, request.minZ()+i, request.world().getHighestBlockYAt(x, request.minZ()+i));
                    if (highest != Terrain.NONE && highest != surface) {
                        trees.search(x, highest, request.minZ()+i, request.objects());
                    }
                }
            }
        }
        BlockData air = Material.AIR.createBlockData();
        for (Block block : trees.getFound()) {
            changes.put(new BlockVector(block.getX(), block.getY(), block.getZ()), air);
        }
    }

    //How far the first block of each road is from the edge.
    private int[] spread(int roads, int size) {
        int[] offsets = new int[roads];
        int space = size-request.width();
        for (int i = 0; i < roads; i++) {
            offsets[i] = roads == 1 ? space/2 : Math.round((float) i*space/(roads-1));
        }
        return offsets;
    }

    private RoadPlanner.Request createRoad(boolean isAlongX, int offset, int y) {
        int width = request.width();
        int x = isAlongX ? request.minX()-1 : request.minX()+offset+width/2;
        int z = isAlongX ? request.minZ()+offset+(width-1)/2 : request.minZ()-1;
        return new RoadPlanner.Request(request.world(), x, y, z, isAlongX ? BlockFace.EAST : BlockFace.SOUTH, request.type(), isAlongX ? sizeX : sizeZ,
                width, request.sidewalkWidth(), request.terrainFactor(), request.objectDistance(), Set.of(), request.filling(), request.isFullMap(), false);
    }

    private RoadPlanner.Plan plan(RoadStorage storage) {
        int[] offsetsX = spread(request.roadsAlongZ(), sizeX);
        int[] offsetsZ = spread(request.roadsAlongX(), sizeZ);
        int[][] nodes = findNodeHeights(offsetsX, offsetsZ);

        Map<BlockVector, BlockData> changes = new LinkedHashMap<>();
        if (!request.objects().isEmpty()) {
            clearObjects(changes);
        }
        List<Road> built = new ArrayList<>();
        List<Road> newRoads = new ArrayList<>();
        //Newest first.
        List<Road> known = new ArrayList<>(storage.getRoads(request.world().getName(),
                new RoadStorage.Area(request.minX(), request.minZ(), request.maxX(), request.maxZ())));
        RoadPlanner tools = RoadPlanner.forRoads(request.world(), types, known, Map.of());
        known.removeIf(old -> isReplaced(old, offsetsX, offsetsZ) || !isThere(old, tools));
        int intersections = 0;
        for (int i = 0; i < offsetsZ.length+offsetsX.length; i++) {
            boolean isAlongX = i < offsetsZ.length;
            int road = isAlongX ? i : i-offsetsZ.length;
            int[] crossed = isAlongX ? offsetsX : offsetsZ;
            List<RoadPlanner.Level> levels = new ArrayList<>();
            for (int j = 0; j < crossed.length; j++) {
                levels.add(new RoadPlanner.Level(crossed[j], crossed[j]+request.width()-1, isAlongX ? nodes[road][j] : nodes[j][road]));
            }

            RoadPlanner.Request next = createRoad(isAlongX, isAlongX ? offsetsZ[road] : offsetsX[road], levels.get(0).height());
            RoadPlanner.Plan plan = RoadPlanner.plan(next, types, known, changes, levels);
            if (plan.problem() != null) {
                return RoadPlanner.Plan.failed("This grid isn't possible here. "+plan.problem());
            }
            plan.changes().forEach((position, data) -> {
                changes.remove(position);
                changes.put(position, data);
            });
            for (Road changed : plan.roads()) {
                built.add(changed);
                known.add(0, changed);
            }
            newRoads.addAll(plan.newRoads());
            intersections += plan.intersections();
        }
        return new RoadPlanner.Plan(changes, built, newRoads, intersections, null);
    }

    //A road that was undone could look like it is there again, as soon as the first roads of this grid are planned.
    private boolean isThere(Road old, RoadPlanner tools) {
        RoadType type = types.get(old);
        for (int row = 0; type != null && row < old.length(); row += CHECKED_ROWS) {
            int last = Math.min(old.length(), row+CHECKED_ROWS)-1;
            if ((isClose(old, row) || isClose(old, last)) && tools.isStillThere(old, type, row, last)) {
                return true;
            }
        }
        return false;
    }

    private boolean isClose(Road old, int row) {
        int x = old.getX(row, old.width()/2);
        int z = old.getZ(row, old.width()/2);
        int distance = old.width()+CHECKED_ROWS;
        return x >= request.minX()-distance && x <= request.maxX()+distance && z >= request.minZ()-distance && z <= request.maxZ()+distance;
    }

    //If a road of this grid is in the same place as an older one, the older one doesn't make intersections anymore.
    private boolean isReplaced(Road old, int[] offsetsX, int[] offsetsZ) {
        if (old.isDiagonal()) {
            return false;
        }
        boolean isAlongX = old.direction().getModX() != 0;
        for (int offset : isAlongX ? offsetsZ : offsetsX) {
            Road road = RoadPlanner.createRoad(createRoad(isAlongX, offset, request.y()));
            for (int row = 0; row < old.length(); row++) {
                if (road.contains(old.getX(row, old.width()/2), old.getZ(row, old.width()/2))) {
                    return true;
                }
            }
        }
        return false;
    }

    //Every intersection gets one height. They are close enough to each other that all roads can reach them.
    private int[][] findNodeHeights(int[] offsetsX, int[] offsetsZ) {
        int[][] nodes = new int[offsetsZ.length][offsetsX.length];
        int[][] groundX = new int[offsetsZ.length][];
        int[][] groundZ = new int[offsetsX.length][];
        boolean isStraight = request.terrainFactor() <= 0;
        for (int i = 0; i < offsetsZ.length && !isStraight; i++) {
            groundX[i] = RoadPlanner.findGround(createRoad(true, offsetsZ[i], request.y()), types);
        }
        for (int j = 0; j < offsetsX.length && !isStraight; j++) {
            groundZ[j] = RoadPlanner.findGround(createRoad(false, offsetsX[j], request.y()), types);
        }
        int middle = request.width()/2;
        for (int i = 0; i < offsetsZ.length; i++) {
            for (int j = 0; j < offsetsX.length; j++) {
                nodes[i][j] = isStraight ? request.y() : Math.floorDiv(groundX[i][offsetsX[j]+middle]+groundZ[j][offsetsZ[i]+middle], 2);
            }
        }
        if (isStraight) {
            return nodes;
        }

        int[] reachX = findReach(offsetsX);
        int[] reachZ = findReach(offsetsZ);
        int[][] heights = new int[offsetsZ.length][offsetsX.length];
        for (int i = 0; i < offsetsZ.length; i++) {
            for (int j = 0; j < offsetsX.length; j++) {
                int over = Integer.MIN_VALUE;
                int under = Integer.MAX_VALUE;
                for (int k = 0; k < offsetsZ.length; k++) {
                    for (int l = 0; l < offsetsX.length; l++) {
                        int difference = Math.abs(reachZ[i]-reachZ[k])+Math.abs(reachX[j]-reachX[l]);
                        over = Math.max(over, nodes[k][l]-difference);
                        under = Math.min(under, nodes[k][l]+difference);
                    }
                }
                heights[i][j] = Math.floorDiv(over+under, 2);
            }
        }
        return heights;
    }

    //How much the height can change from the first road up to each one. Intersections are level, with one more row on each side.
    private int[] findReach(int[] offsets) {
        int rowsPerStep = Math.max(RoadHeights.getRowsPerStep(request.terrainFactor(), 1), RoadPlanner.getMinRowsPerStep(request.type(), false));
        int[] reach = new int[offsets.length];
        for (int i = 1; i < offsets.length; i++) {
            int gap = offsets[i]-offsets[i-1]-request.width();
            reach[i] = reach[i-1]+(gap-1)/rowsPerStep;
        }
        return reach;
    }
}
