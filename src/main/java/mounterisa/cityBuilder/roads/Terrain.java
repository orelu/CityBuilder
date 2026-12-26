package mounterisa.cityBuilder.roads;

import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.util.BlockVector;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Finds the natural ground, ignoring trees, plants and buildings. The top of water and lava counts as ground too. */
final class Terrain {

    static final int NONE = Integer.MIN_VALUE;

    //Higher walls than this are gone through, instead of over.
    private static final int MAX_CLIMB = 64;

    private static final Set<Material> FLUIDS = find("water", "lava", "bubble_column", "kelp", "kelp_plant", "seagrass", "tall_seagrass");
    private static final Set<Material> SOIL = find("grass_block", "podzol", "mycelium", "dirt_path", "farmland");
    //Some of these don't exist in every version of Minecraft.
    private static final Set<Material> GROUND = find(
            "dirt", "coarse_dirt", "rooted_dirt", "mud", "muddy_mangrove_roots", "clay", "gravel", "suspicious_gravel", "sand", "red_sand",
            "suspicious_sand", "sandstone", "red_sandstone", "stone", "infested_stone", "deepslate", "infested_deepslate", "granite",
            "diorite", "andesite", "tuff", "calcite", "dripstone_block", "moss_block", "pale_moss_block", "snow_block", "powder_snow",
            "ice", "packed_ice", "blue_ice", "obsidian", "bedrock", "sculk", "smooth_basalt", "sulfur", "potent_sulfur", "cinnabar",
            "netherrack", "crimson_nylium", "warped_nylium", "soul_sand", "soul_soil", "basalt", "blackstone", "magma_block", "end_stone");

    //Only blocks that are hardly ever used for roads.
    private static final Set<Material> NATURAL = find("grass_block", "dirt", "podzol", "mycelium", "farmland", "sand", "red_sand", "stone", "deepslate",
            "snow_block", "netherrack", "end_stone");

    static {
        GROUND.addAll(FLUIDS);
        GROUND.addAll(SOIL);
    }

    private final World world;
    private final RoadTypes types;
    private final Map<BlockVector, BlockData> planned;

    /** Planned has changes that will be made to the world before anything that uses this. */
    Terrain(World world, RoadTypes types, Map<BlockVector, BlockData> planned) {
        this.world = world;
        this.types = types;
        this.planned = planned;
    }

    private static Set<Material> find(String... names) {
        Set<Material> materials = new HashSet<>();
        for (String name : names) {
            Material material = Material.matchMaterial(name);
            if (material != null) {
                materials.add(material);
            }
        }
        return materials;
    }

    static boolean isGround(Material material) {
        return GROUND.contains(material) || material.name().endsWith("_ORE") || Tag.TERRACOTTA.isTagged(material);
    }

    //If this is next to a road, it isn't part of it.
    static boolean isNatural(Material material) {
        return NATURAL.contains(material) || isFluid(material);
    }

    static boolean isSoil(Material material) {
        return SOIL.contains(material);
    }

    static boolean isFluid(Material material) {
        return FLUIDS.contains(material);
    }

    //What to put on top of this block to make the ground higher.
    static Material getFilling(Material ground) {
        return SOIL.contains(ground) ? Material.DIRT : ground;
    }

    Material getType(int x, int y, int z) {
        BlockData data = planned.isEmpty() ? null : planned.get(new BlockVector(x, y, z));
        return data != null ? data.getMaterial() : world.getBlockAt(x, y, z).getType();
    }

    //Also finds older roads, so that crossing one doesn't make a dip.
    private boolean isSurface(int x, int y, int z) {
        Material material = getType(x, y, z);
        return isGround(material) || types.isRoadBlock(material) && y > world.getMinHeight() && isGround(getType(x, y-1, z));
    }

    /** Finds the ground closest to a height, below water and in caves. Returns the same height if it is too far away, or in solid ground. */
    int findFloor(int x, int z, int start, int maxClimb, int maxDrop) {
        if (isFloor(x, start, z)) {
            for (int y = start; y < start+maxClimb; y++) {
                if (!isGround(getType(x, y+1, z)) || isFluid(getType(x, y+1, z))) {
                    return y;
                }
            }
            return start;
        }
        for (int y = start-1; y >= Math.max(world.getMinHeight(), start-maxDrop); y--) {
            if (isFloor(x, y, z)) {
                return y;
            }
        }
        return start;
    }

    private boolean isFloor(int x, int y, int z) {
        return isSurface(x, y, z) && !isFluid(getType(x, y, z));
    }

    /**
     * Finds the ground above or below a height. Starting from the height of the row before it, instead of from the sky,
     * makes this work in caves, below buildings and in the nether. Returns NONE if there is only air below.
     */
    int findSurface(int x, int z, int start) {
        int y = Math.clamp(start, world.getMinHeight(), world.getMaxHeight()-1);
        if (isSurface(x, y, z)) {
            int top = Math.min(world.getMaxHeight()-1, y+MAX_CLIMB);
            int climbed = y;
            while (climbed < top && isGround(getType(x, climbed+1, z))) {
                climbed++;
            }
            return climbed == top ? y : climbed;
        }
        while (y >= world.getMinHeight()) {
            if (isSurface(x, y, z)) {
                return y;
            }
            y--;
        }
        return NONE;
    }
}
