package mounterisa.cityBuilder.roads;

import org.bukkit.Material;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.structure.StructureRotation;

import java.util.HashSet;
import java.util.Set;

/**
 * The exact blocks of a road, which repeat along it. They are blocks[row][lane][layer], as if the road goes north.
 * Diagonal roads use a DiagonalPattern.
 * Layer 0 is the surface. Null means that nothing is placed there. If the surface is null, the ground stays as it is.
 */
public record RoadPattern(BlockData[][][] blocks) {

    //The highest layer. Lights that are higher would touch roads that go over this one.
    public static final int MAX_LAYER = 7;

    public int length() {
        return blocks.length;
    }

    public int width() {
        return blocks[0].length;
    }

    public int layers() {
        return blocks[0][0].length;
    }

    public BlockData get(int row, int lane, int layer) {
        return blocks[Math.floorMod(row, blocks.length)][lane][layer];
    }

    public boolean isHole(int row, int lane) {
        return get(row, lane, 0) == null;
    }

    //Parts that look like the ground around the road can't be used to find out if the road is still there.
    boolean isRecognizable(int row, int lane) {
        return !isHole(row, lane) && !Terrain.isNatural(get(row, lane, 0).getMaterial());
    }

    //Things that would be in the way in tunnels and next to intersections, such as streetlights.
    boolean isTall(int row, int lane) {
        for (int layer = 3; layer < layers(); layer++) {
            if (get(row, lane, layer) != null) {
                return true;
            }
        }
        return layers() > 2 && get(row, lane, 2) != null && get(row, lane, 1) == null;
    }

    //Also everything above the surface.
    Set<Material> getAllBlocks() {
        Set<Material> materials = new HashSet<>();
        for (BlockData[][] row : blocks) {
            for (BlockData[] column : row) {
                for (BlockData data : column) {
                    if (data != null) {
                        materials.add(data.getMaterial());
                    }
                }
            }
        }
        return materials;
    }

    Set<Material> getSurfaceBlocks() {
        Set<Material> materials = new HashSet<>();
        for (int row = 0; row < length(); row++) {
            for (int lane = 0; lane < width(); lane++) {
                if (isRecognizable(row, lane)) {
                    materials.add(get(row, lane, 0).getMaterial());
                }
            }
        }
        return materials;
    }

    static int getTurns(BlockFace direction) {
        return switch (direction) {
            case EAST -> 1;
            case SOUTH -> 2;
            case WEST -> 3;
            default -> 0;
        };
    }

    static BlockData rotate(BlockData data, int turns) {
        BlockData rotated = data.clone();
        if (turns != 0) {
            rotated.rotate(switch (turns) {
                case 1 -> StructureRotation.CLOCKWISE_90;
                case 2 -> StructureRotation.CLOCKWISE_180;
                default -> StructureRotation.COUNTERCLOCKWISE_90;
            });
        }
        return rotated;
    }

    //Turns stairs, fences and so on, so that they fit a road in this direction.
    RoadPattern turnTo(BlockFace direction) {
        return turn(getTurns(direction));
    }

    //For blocks that were copied from a road in this direction.
    RoadPattern turnFrom(BlockFace direction) {
        return turn(Math.floorMod(-getTurns(direction), 4));
    }

    private RoadPattern turn(int turns) {
        BlockData[][][] turned = new BlockData[length()][width()][layers()];
        for (int row = 0; row < length(); row++) {
            for (int lane = 0; lane < width(); lane++) {
                for (int layer = 0; layer < layers(); layer++) {
                    BlockData data = blocks[row][lane][layer];
                    turned[row][lane][layer] = data == null ? null : rotate(data, turns);
                }
            }
        }
        return new RoadPattern(turned);
    }
}
