package mounterisa.cityBuilder.roads;

import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.MultipleFacing;
import org.bukkit.block.data.type.Wall;
import org.bukkit.util.BlockVector;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A pattern for a diagonal road. The surface is stretched, so that it fits the rows and lanes of the road. Streetlights and other tall
 * things would fall apart that way, so they stay in one piece, and are turned to the closest direction that isn't diagonal.
 */
record DiagonalPattern(RoadPattern surface, List<Thing> things) {

    /** The blocks are relative to the block of the road at this row and lane. Y is the layer. */
    record Thing(int row, int lane, Map<BlockVector, BlockData> blocks) {
    }

    private record Column(int row, int lane) {
    }

    //Things that are longer than this follow the road, like the surface.
    private static final int MAX_THING_ROWS = 3;

    private static final BlockFace[] SIDES = {BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST};

    /** The pattern goes north, and has a sidewalk of this width. Only the direction and the widths of the road are used. */
    static DiagonalPattern create(RoadPattern pattern, int sidewalkWidth, Road road) {
        //Every second position has no block, so this has to be an even number to repeat.
        int length = 2*Math.max(1, (int) Math.round(pattern.length()*road.getRowsPerBlock()/2));
        int turns = RoadPattern.getTurns(road.direction().getModX() > 0 ? BlockFace.EAST : BlockFace.WEST);

        List<Map<Column, Integer>> groups = findThings(pattern);
        Set<Column> used = new HashSet<>();
        for (Map<Column, Integer> group : groups) {
            group.keySet().forEach(column -> used.add(new Column(Math.floorMod(column.row(), pattern.length()), column.lane())));
        }

        BlockData[][][] blocks = new BlockData[length][road.width()][pattern.layers()];
        for (int row = 0; row < length; row++) {
            int oldRow = (int) ((row+0.5)*pattern.length()/length);
            for (int lane = 0; lane < road.width(); lane++) {
                int oldLane = stretch(lane, road.width(), road.sidewalkWidth(), pattern.width(), sidewalkWidth);
                int layers = used.contains(new Column(oldRow, oldLane)) ? 1 : pattern.layers();
                for (int layer = 0; layer < layers; layer++) {
                    BlockData data = pattern.get(oldRow, oldLane, layer);
                    blocks[row][lane][layer] = data == null ? null : RoadPattern.rotate(data, turns);
                }
            }
        }
        RoadPattern surface = new RoadPattern(blocks);
        connect(surface, road.direction());

        List<Thing> things = new ArrayList<>();
        for (Map<Column, Integer> group : groups) {
            things.add(createThing(pattern, sidewalkWidth, road, length, turns, group));
        }
        return new DiagonalPattern(surface, things);
    }

    //Finds the lane at the same place of a road with other widths. Both sides are mirrored.
    private static int stretch(int lane, int width, int sidewalk, int newWidth, int newSidewalk) {
        if (lane > (width-1)/2) {
            return newWidth-1-stretch(width-1-lane, width, sidewalk, newWidth, newSidewalk);
        }
        if (lane < sidewalk) {
            return (int) ((lane+0.5)*newSidewalk/sidewalk);
        }
        return newSidewalk+(int) ((lane-sidewalk+0.5)*(newWidth-2*newSidewalk)/(width-2*sidewalk));
    }

    private static boolean isTall(RoadPattern pattern, int row, int lane) {
        for (int layer = 2; layer < pattern.layers(); layer++) {
            if (pattern.get(row, lane, layer) != null) {
                return true;
            }
        }
        return false;
    }

    private static boolean isConnected(RoadPattern pattern, Column a, Column b) {
        for (int layer = 1; layer < pattern.layers(); layer++) {
            if (pattern.get(a.row(), a.lane(), layer) != null && pattern.get(b.row(), b.lane(), layer) != null) {
                return true;
            }
        }
        return false;
    }

    //Tall columns that touch each other are one thing. The rows can be outside of the pattern, if a thing continues in the next repeat.
    private static List<Map<Column, Integer>> findThings(RoadPattern pattern) {
        List<Map<Column, Integer>> things = new ArrayList<>();
        Set<Column> checked = new HashSet<>();
        for (int row = 0; row < pattern.length(); row++) {
            for (int lane = 0; lane < pattern.width(); lane++) {
                if (!isTall(pattern, row, lane) || checked.contains(new Column(row, lane))) {
                    continue;
                }
                Map<Column, Integer> thing = new HashMap<>();
                Deque<Column> queue = new ArrayDeque<>(List.of(new Column(row, lane)));
                thing.put(queue.peek(), row);
                int first = row;
                int last = row;
                //Something that never ends would be found again in every repeat.
                while (!queue.isEmpty() && last-first <= pattern.length()+MAX_THING_ROWS) {
                    Column column = queue.remove();
                    checked.add(new Column(Math.floorMod(column.row(), pattern.length()), column.lane()));
                    first = Math.min(first, column.row());
                    last = Math.max(last, column.row());
                    for (BlockFace side : SIDES) {
                        Column next = new Column(column.row()+side.getModZ(), column.lane()+side.getModX());
                        if (next.lane() >= 0 && next.lane() < pattern.width() && isTall(pattern, next.row(), next.lane())
                                && isConnected(pattern, column, next) && thing.putIfAbsent(next, next.row()) == null) {
                            queue.add(next);
                        }
                    }
                }
                if (last-first < Math.min(MAX_THING_ROWS, pattern.length())) {
                    things.add(thing);
                }
            }
        }
        return things;
    }

    private static Thing createThing(RoadPattern pattern, int sidewalkWidth, Road road, int length, int turns, Map<Column, Integer> columns) {
        //The part that stands on the road stays at the right place.
        Column base = null;
        for (Column column : columns.keySet()) {
            boolean isStanding = pattern.get(column.row(), column.lane(), 1) != null;
            boolean isBaseStanding = base != null && pattern.get(base.row(), base.lane(), 1) != null;
            if (base == null || isStanding && !isBaseStanding || isStanding == isBaseStanding
                    && (column.row() < base.row() || column.row() == base.row() && column.lane() < base.lane())) {
                base = column;
            }
        }

        int lane = stretch(base.lane(), pattern.width(), sidewalkWidth, road.width(), road.sidewalkWidth());
        int row = Math.floorMod((int) Math.floor((Math.floorMod(base.row(), pattern.length())+0.5)*length/pattern.length()), length);
        if (!road.exists(row, lane)) {
            row = (row+1)%length;
        }

        int modX = road.direction().getModX();
        int modZ = road.direction().getModZ();
        Map<BlockVector, BlockData> blocks = new HashMap<>();
        for (Column column : columns.keySet()) {
            int ahead = column.row()-base.row();
            int side = column.lane()-base.lane();
            int newLane = lane+side-modZ*modX*ahead;
            for (int layer = 1; layer < pattern.layers() && newLane >= 0 && newLane < road.width(); layer++) {
                BlockData data = pattern.get(column.row(), column.lane(), layer);
                if (data != null) {
                    blocks.put(new BlockVector(modX*ahead, layer, modX*side), RoadPattern.rotate(data, turns));
                }
            }
        }
        return new Thing(row, lane, blocks);
    }

    private static boolean canConnect(BlockData data) {
        return data instanceof MultipleFacing || data instanceof Wall;
    }

    //Fences, bars and walls along the road have other neighbors now.
    private static void connect(RoadPattern pattern, BlockFace direction) {
        for (int row = 0; row < pattern.length(); row++) {
            for (int lane = 0; lane < pattern.width(); lane++) {
                for (int layer = 1; layer < pattern.layers(); layer++) {
                    BlockData data = pattern.get(row, lane, layer);
                    for (BlockFace side : SIDES) {
                        if (!canConnect(data)) {
                            break;
                        }
                        int nextRow = row+direction.getModX()*side.getModX()+direction.getModZ()*side.getModZ();
                        int nextLane = lane-direction.getModZ()*side.getModX()+direction.getModX()*side.getModZ();
                        BlockData next = nextLane < 0 || nextLane >= pattern.width() ? null : pattern.get(nextRow, nextLane, layer);
                        boolean isConnected = next != null && (canConnect(next) || next.getMaterial().isOccluding());
                        if (data instanceof MultipleFacing facing && facing.getAllowedFaces().contains(side)) {
                            facing.setFace(side, isConnected);
                        } else if (data instanceof Wall wall) {
                            wall.setHeight(side, isConnected ? Wall.Height.LOW : Wall.Height.NONE);
                            wall.setUp(true);
                        }
                    }
                }
            }
        }
    }
}
