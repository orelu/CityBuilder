package mounterisa.cityBuilder.roads;

import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.Tag;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Finds stairs and tunnel blocks that fit the blocks of a road. */
final class MatchingBlocks {

    private static final List<Material> TUNNEL_BLOCKS = List.of(Material.STONE_BRICKS, Material.SMOOTH_STONE, Material.POLISHED_ANDESITE,
            Material.POLISHED_DIORITE, Material.DEEPSLATE_BRICKS, Material.POLISHED_BLACKSTONE_BRICKS, Material.BRICKS, Material.MUD_BRICKS,
            Material.SMOOTH_SANDSTONE, Material.SMOOTH_RED_SANDSTONE, Material.QUARTZ_BRICKS, Material.PRISMARINE_BRICKS,
            Material.OAK_PLANKS, Material.SPRUCE_PLANKS, Material.DARK_OAK_PLANKS);
    //These look too bright or too much like a toy on a whole wall.
    private static final List<String> COLORFUL = List.of("CONCRETE", "WOOL", "TERRACOTTA", "GLASS", "COPPER");

    private static final Map<Material, Optional<Material>> STAIRS = new ConcurrentHashMap<>();
    private static final Map<Material, Optional<Material>> SLABS = new ConcurrentHashMap<>();

    private MatchingBlocks() {
    }

    //For example stone_bricks and oak_planks become stone_brick and oak.
    private static String getBaseName(Material material) {
        String name = material.name();
        for (String ending : List.of("_SLAB", "_STAIRS", "_PLANKS", "_BLOCK")) {
            if (name.endsWith(ending)) {
                return name.substring(0, name.length()-ending.length());
            }
        }
        return name.endsWith("BRICKS") || name.endsWith("TILES") ? name.substring(0, name.length()-1) : name;
    }

    /** Returns null if there are no stairs of this block. */
    static Material findStairs(Material material) {
        return STAIRS.computeIfAbsent(material, key -> Optional.ofNullable(Material.matchMaterial(getBaseName(key)+"_STAIRS"))).orElse(null);
    }

    /** Returns null if there is no slab of this block. */
    static Material findSlab(Material material) {
        return SLABS.computeIfAbsent(material, key -> Optional.ofNullable(Material.matchMaterial(getBaseName(key)+"_SLAB"))).orElse(null);
    }

    static Material findTunnelBlock(Material material) {
        String name = getBaseName(material);
        Material full = material;
        if (Tag.SLABS.isTagged(material) || Tag.STAIRS.isTagged(material)) {
            full = null;
            for (String option : new String[]{name+"_PLANKS", name+"_BLOCK", name+"S", name}) {
                full = full == null ? Material.matchMaterial(option) : full;
            }
        }
        if (full != null && full.isOccluding() && !full.hasGravity() && !Terrain.isNatural(full) && !full.name().contains("DIRT")
                && COLORFUL.stream().noneMatch(full.name()::contains)) {
            return full;
        }
        return findClosest(material, TUNNEL_BLOCKS);
    }

    static boolean isWood(Material material) {
        return Tag.PLANKS.isTagged(material) || Tag.LOGS.isTagged(material);
    }

    private static Color getColor(Material material) {
        return material.createBlockData().getMapColor();
    }

    private static Material findClosest(Material material, Collection<Material> options) {
        Color color = getColor(material);
        Material closest = null;
        int smallest = Integer.MAX_VALUE;
        for (Material option : options) {
            Color other = getColor(option);
            int red = color.getRed()-other.getRed();
            int green = color.getGreen()-other.getGreen();
            int blue = color.getBlue()-other.getBlue();
            int difference = red*red+green*green+blue*blue;
            if (difference < smallest) {
                smallest = difference;
                closest = option;
            }
        }
        return closest;
    }
}
