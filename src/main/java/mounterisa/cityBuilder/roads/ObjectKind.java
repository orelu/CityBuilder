package mounterisa.cityBuilder.roads;

import org.bukkit.Material;
import org.bukkit.Tag;

import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Natural things that can be cleared. Trees include all leaves. */
public enum ObjectKind {

    TREES("alltrees", "trees"),
    LEAVES("allleaves", "leaves"),
    FLOWERS("allflowers", "flowers"),
    PLANTS("allplants", "plants");

    private static final String ALL = "all";

    //Blocks are written as names, as not every version of Minecraft has all of them.
    private static final Set<Material> FLOWER_BLOCKS = find("sunflower", "lilac", "rose_bush", "peony", "pitcher_plant", "torchflower", "pink_petals", "wildflowers",
            "cactus_flower", "open_eyeblossom", "closed_eyeblossom", "wither_rose");
    private static final Set<Material> PLANT_BLOCKS = find("short_grass", "tall_grass", "fern", "large_fern", "dead_bush", "bush", "firefly_bush", "red_shrub",
            "short_dry_grass", "tall_dry_grass", "leaf_litter", "sweet_berry_bush", "azalea", "flowering_azalea", "brown_mushroom", "red_mushroom", "bamboo",
            "bamboo_sapling", "sugar_cane", "cactus", "cactus_flower", "lily_pad", "big_dripleaf", "big_dripleaf_stem", "small_dripleaf", "crimson_roots",
            "warped_roots", "crimson_fungus", "warped_fungus", "nether_sprouts", "twisting_vines", "twisting_vines_plant");

    private final String option;
    private final String description;

    ObjectKind(String option, String description) {
        this.option = option;
        this.description = description;
    }

    private static Set<Material> find(String... names) {
        return Stream.of(names).map(Material::matchMaterial).filter(material -> material != null).collect(Collectors.toCollection(HashSet::new));
    }

    /** What can be typed in a command. */
    public static List<String> getOptions() {
        return Stream.concat(Stream.of(ALL), Stream.of(values()).map(kind -> kind.option)).toList();
    }

    /** Returns nothing if there is no option with this name. */
    public static Set<ObjectKind> read(String option) {
        if (option.equalsIgnoreCase(ALL)) {
            return EnumSet.allOf(ObjectKind.class);
        }
        return Stream.of(values()).filter(kind -> kind.option.equalsIgnoreCase(option)).collect(Collectors.toSet());
    }

    /** For example trees and flowers. */
    public static String describe(Set<ObjectKind> kinds) {
        List<String> names = Stream.of(values()).filter(kinds::contains).map(kind -> kind.description).toList();
        return names.size() < 2 ? String.join("", names) : String.join(", ", names.subList(0, names.size()-1))+" and "+names.get(names.size()-1);
    }

    static boolean isPlant(Material material, Set<ObjectKind> kinds) {
        return kinds.contains(FLOWERS) && (FLOWER_BLOCKS.contains(material) || Tag.SMALL_FLOWERS.isTagged(material))
                || kinds.contains(PLANTS) && (PLANT_BLOCKS.contains(material) || Tag.SAPLINGS.isTagged(material));
    }
}
