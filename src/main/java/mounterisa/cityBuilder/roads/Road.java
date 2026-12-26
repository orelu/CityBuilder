package mounterisa.cityBuilder.roads;

import org.bukkit.Material;
import org.bukkit.block.BlockFace;

import java.util.Arrays;
import java.util.List;
import java.util.StringJoiner;
import java.util.stream.Collectors;

/**
 * Where a road is. It starts in front of x and z, and each row is one step further. Lane 0 is the left edge.
 * Heights has the height of the surface of each row. If the blocks of a row can have different heights, laneHeights has the
 * height for each row and lane, and otherwise it is null.
 *
 * TunnelBlocks are the walls of its tunnels. If they aren't known, this is null, and they are the ones of the type.
 *
 * On a diagonal road, the rows and lanes are diagonal lines of blocks that only touch at their corners, so they are closer
 * together than on a straight road. Every second position between them has no block (see exists).
 */
public record Road(String world, int x, int z, BlockFace direction, String type, int width, int sidewalkWidth, int[] heights, int[][] laneHeights,
                   List<Material> tunnelBlocks) {

    private static final double DIAGONAL = Math.sqrt(2);

    Road(String world, int x, int z, BlockFace direction, String type, int width, int sidewalkWidth, int[] heights) {
        this(world, x, z, direction, type, width, sidewalkWidth, heights, null, null);
    }

    /** The length and the widths are in blocks. A diagonal road gets as many rows and lanes as it needs to be about that size. */
    static Road create(String world, int x, int z, BlockFace direction, String type, int length, int width, int sidewalkWidth) {
        if (!isDiagonal(direction)) {
            return new Road(world, x, z, direction, type, width, sidewalkWidth, new int[length]);
        }
        int sidewalk = (int) Math.ceil(sidewalkWidth*DIAGONAL);
        //An odd number, so that there is a middle.
        int roadway = 2*(int) Math.round(((width-2*sidewalkWidth)*DIAGONAL-1)/2)+1;
        return new Road(world, x, z, direction, type, roadway+2*sidewalk, sidewalk, new int[(int) Math.round(length*DIAGONAL)]);
    }

    static boolean isDiagonal(BlockFace direction) {
        return direction.getModX() != 0 && direction.getModZ() != 0;
    }

    public boolean isDiagonal() {
        return isDiagonal(direction);
    }

    public int length() {
        return heights.length;
    }

    public Road withHeights(int[] newHeights) {
        return new Road(world, x, z, direction, type, width, sidewalkWidth, newHeights, laneHeights, tunnelBlocks);
    }

    Road withLaneHeights(int[][] newLaneHeights) {
        return new Road(world, x, z, direction, type, width, sidewalkWidth, heights, newLaneHeights, tunnelBlocks);
    }

    Road withTunnelBlocks(List<Material> newBlocks) {
        return new Road(world, x, z, direction, type, width, sidewalkWidth, heights, laneHeights, newBlocks);
    }

    /** Lanes outside of the road are as high as its edge. */
    public int getHeight(int row, int lane) {
        return laneHeights == null ? heights[row] : laneHeights[row][Math.clamp(lane, 0, width-1)];
    }

    /** Positions outside of the road are as high as the closest part of it. */
    public int getHeightAt(int blockX, int blockZ) {
        return getHeight(Math.clamp(getRow(blockX, blockZ), 0, length()-1), getLane(blockX, blockZ));
    }

    boolean isLevel(int row) {
        return laneHeights == null || Arrays.stream(laneHeights[row]).allMatch(height -> height == heights[row]);
    }

    boolean isSameHeight(Road other, int row) {
        return heights[row] == other.heights[row] && (laneHeights == null ? other.laneHeights == null : Arrays.equals(laneHeights[row], other.laneHeights[row]));
    }

    int getHighest(int row) {
        return laneHeights == null ? heights[row] : Arrays.stream(laneHeights[row]).max().orElse(heights[row]);
    }

    /** For example 64,65 or, with different heights in a row, 64:64 64 65,65:65 65 65. */
    String getHeightText() {
        StringJoiner rows = new StringJoiner(",");
        for (int row = 0; row < heights.length; row++) {
            rows.add(laneHeights == null ? String.valueOf(heights[row])
                    : heights[row]+":"+Arrays.stream(laneHeights[row]).mapToObj(String::valueOf).collect(Collectors.joining(" ")));
        }
        return rows.toString();
    }

    Road readHeightText(String text) {
        String[] rows = text.split(",");
        int[] newHeights = Arrays.stream(rows).mapToInt(row -> Integer.parseInt(row.split(":")[0])).toArray();
        int[][] newLaneHeights = !text.contains(":") ? null
                : Arrays.stream(rows).map(row -> Arrays.stream(row.split(":")[1].split(" ")).mapToInt(Integer::parseInt).toArray()).toArray(int[][]::new);
        return new Road(world, x, z, direction, type, width, sidewalkWidth, newHeights, newLaneHeights, tunnelBlocks);
    }

    /** How many rows there are for each block of length. */
    double getRowsPerBlock() {
        return isDiagonal() ? DIAGONAL : 1;
    }

    int getWidthInBlocks() {
        return (int) Math.round(width/getRowsPerBlock());
    }

    /** If there is a block at this row and lane. */
    public boolean exists(int row, int lane) {
        return !isDiagonal() || (row+1-(lane-(width-1)/2))%2 == 0;
    }

    //Rows and lanes outside of the road can be used too. If there is no block, this is the one before it in the same lane.
    public int getX(int row, int lane) {
        int side = lane-(width-1)/2;
        int ahead = exists(row, lane) ? row+1 : row;
        int distance = direction.getModX()*ahead - direction.getModZ()*side;
        return x + (isDiagonal() ? distance/2 : distance);
    }

    public int getZ(int row, int lane) {
        int side = lane-(width-1)/2;
        int ahead = exists(row, lane) ? row+1 : row;
        int distance = direction.getModZ()*ahead + direction.getModX()*side;
        return z + (isDiagonal() ? distance/2 : distance);
    }

    public int getRow(int blockX, int blockZ) {
        return (blockX-x)*direction.getModX() + (blockZ-z)*direction.getModZ() - 1;
    }

    public int getLane(int blockX, int blockZ) {
        return (width-1)/2 - (blockX-x)*direction.getModZ() + (blockZ-z)*direction.getModX();
    }

    public boolean contains(int blockX, int blockZ) {
        int row = getRow(blockX, blockZ);
        int lane = getLane(blockX, blockZ);
        return row >= 0 && row < length() && lane >= 0 && lane < width;
    }

    /** How many rows or lanes there are between this position and the road. 0 is on the road. */
    int getDistance(int blockX, int blockZ) {
        int row = getRow(blockX, blockZ);
        int lane = getLane(blockX, blockZ);
        return Math.max(0, Math.max(Math.max(-row, row-length()+1), Math.max(-lane, lane-width+1)));
    }

    /** The same road can be saved several times, with another type or other heights. */
    boolean isSamePlace(Road other) {
        return x == other.x && z == other.z && direction == other.direction && width == other.width && length() == other.length() && world.equals(other.world);
    }

    public boolean isSidewalk(int lane) {
        return lane < sidewalkWidth || lane >= width-sidewalkWidth;
    }

    //The middle is one block wide, or two if the width is even.
    public boolean isMiddle(int lane) {
        return lane == (width-1)/2 || lane == width/2;
    }

    /** Counts the blocks along a lane. */
    int getStep(int row) {
        return isDiagonal() ? row/2 : row;
    }

    /** True once every time this many blocks have passed. */
    boolean isEvery(int spacing, int row, int lane) {
        if (!isDiagonal()) {
            return row%spacing == spacing/2;
        }
        int rows = Math.max(2, 2*(int) Math.round(spacing*DIAGONAL/2));
        int first = exists(rows/2, lane) ? rows/2 : rows/2+1;
        return row%rows == first%rows;
    }

    public boolean isPerpendicularTo(Road other) {
        return direction.getModX()*other.direction.getModX() + direction.getModZ()*other.direction.getModZ() == 0;
    }

    public boolean isParallelTo(Road other) {
        return direction == other.direction || direction == other.direction.getOppositeFace();
    }

    /** If another road that crosses this one also continues behind it, on the side that is closest to this lane. */
    boolean isContinuedBy(Road other, int otherRow, int lane) {
        double lanesPerRow = -direction.getModZ()*other.direction.getModX() + direction.getModX()*other.direction.getModZ();
        if (other.isDiagonal()) {
            lanesPerRow /= 2;
        }
        boolean isLeft = lane < width/2;
        int rows = (int) Math.ceil((isLeft ? lane+1 : width-lane)/Math.abs(lanesPerRow));
        int outside = otherRow + (lanesPerRow > 0 != isLeft ? rows : -rows);
        return outside >= 0 && outside < other.length();
    }
}
