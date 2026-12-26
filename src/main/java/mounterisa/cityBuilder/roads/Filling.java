package mounterisa.cityBuilder.roads;

import org.bukkit.Material;
import org.bukkit.block.data.BlockData;

import java.util.ArrayList;
import java.util.List;

/** What the gap between a road and the ground below it is filled with. Several blocks are mixed randomly. Without a block, it looks like the ground. */
public record Filling(boolean isUsed, List<Material> blocks) {

    public static final Filling NONE = new Filling(false, List.of());
    public static final Filling GROUND = new Filling(true, List.of());

    public static boolean isFullBlock(Material material) {
        return !material.isLegacy() && material.isBlock() && material.isSolid() && material.isOccluding();
    }

    /** The name is none, ground, or one or more blocks with commas between them. Returns null if it is something else. */
    public static Filling find(String name) {
        if (name.equalsIgnoreCase("none")) {
            return NONE;
        }
        if (name.equalsIgnoreCase("ground")) {
            return GROUND;
        }
        List<Material> blocks = new ArrayList<>();
        for (String part : name.split(",", -1)) {
            Material material = Material.matchMaterial(part.trim());
            if (material == null || !isFullBlock(material)) {
                return null;
            }
            blocks.add(material);
        }
        return new Filling(true, List.copyOf(blocks));
    }

    BlockData create(Material ground, int x, int y, int z) {
        return (blocks.isEmpty() ? Terrain.getFilling(ground) : RoadPlanner.pick(blocks, x, y, z)).createBlockData();
    }
}
