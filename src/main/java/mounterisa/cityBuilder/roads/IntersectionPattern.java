package mounterisa.cityBuilder.roads;

import org.bukkit.block.BlockFace;

import java.util.List;

/**
 * The exact blocks of an intersection, as if the player who copied it was facing north. One road uses the lanes from firstLane to lastLane
 * and goes along the rows. The other one uses the rows from firstRow to lastRow. Sides has the directions in which there is a road.
 */
public record IntersectionPattern(RoadPattern blocks, int firstLane, int lastLane, int firstRow, int lastRow, List<BlockFace> sides) {

    static final List<BlockFace> ALL_SIDES = List.of(BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST);

    public int roadWidth() {
        return lastLane-firstLane+1;
    }

    public int otherRoadWidth() {
        return lastRow-firstRow+1;
    }

    static BlockFace turn(BlockFace side, int turns) {
        return ALL_SIDES.get(Math.floorMod(ALL_SIDES.indexOf(side)+turns, 4));
    }
}
