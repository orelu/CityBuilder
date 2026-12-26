package mounterisa.cityBuilder.roads;

import org.bukkit.Material;
import org.bukkit.block.data.BlockData;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Changes config.yml. It is always read again first, so that nothing that was edited by hand is lost. */
public final class RoadConfig {

    private static final String TYPES = "road-types";
    private static final String INTERSECTIONS = "intersection-types";

    //These are options of /intersection.
    public static final List<String> RESERVED_INTERSECTIONS = List.of("create", "delete", "remove");

    private final File file;
    private final YamlConfiguration defaults;

    /** Defaults is the config.yml that comes with the plugin. */
    public RoadConfig(File file, YamlConfiguration defaults) {
        this.file = file;
        this.defaults = defaults;
    }

    /** Reads the config, and adds the parts of the default one that are missing. */
    public YamlConfiguration load() throws IOException, InvalidConfigurationException {
        YamlConfiguration config = read();
        boolean isChanged = false;
        for (String path : List.of("limits", "settings", TYPES, "streetlight-styles", INTERSECTIONS)) {
            boolean isNew = !config.contains(path);
            for (String name : defaults.getConfigurationSection(path).getKeys(false)) {
                if (findKey(config, path, name) == null) {
                    copy(config, path+"."+name);
                    isChanged = true;
                }
            }
            if (isNew) {
                config.setComments(path, defaults.getComments(path));
            }
        }
        if (isChanged) {
            save(config);
        }
        return config;
    }

    //Base types come with the plugin and can't be deleted.
    public boolean isBaseType(String name) {
        return defaults.contains(TYPES+"."+name.toLowerCase(Locale.ROOT));
    }

    public boolean isBaseIntersection(String name) {
        return defaults.contains(INTERSECTIONS+"."+name.toLowerCase(Locale.ROOT));
    }

    /** Returns false if there already is a type with this name, even if it has a mistake. */
    public boolean add(RoadType type) throws IOException, InvalidConfigurationException {
        YamlConfiguration config = read();
        if (findKey(config, TYPES, type.name()) != null) {
            return false;
        }
        write(config.createSection(TYPES+"."+type.name()), type);
        save(config);
        return true;
    }

    /** Also finds types that have a mistake. */
    public boolean contains(String name) throws IOException, InvalidConfigurationException {
        return findKey(read(), TYPES, name) != null;
    }

    /** Returns false if there is no type with this name. */
    public boolean delete(String name) throws IOException, InvalidConfigurationException {
        return !isBaseType(name) && delete(TYPES, name);
    }

    /** Returns false if there already is an intersection type with this name, even if it has a mistake. */
    public boolean addIntersection(String name, IntersectionPattern pattern) throws IOException, InvalidConfigurationException {
        YamlConfiguration config = read();
        if (findKey(config, INTERSECTIONS, name) != null) {
            return false;
        }
        ConfigurationSection section = config.createSection(INTERSECTIONS+"."+name+".pattern");
        section.set("road", List.of(pattern.firstLane()+1, pattern.lastLane()+1));
        section.set("other-road", List.of(pattern.firstRow()+1, pattern.lastRow()+1));
        section.set("sides", pattern.sides().stream().map(side -> side.name().toLowerCase(Locale.ROOT)).toList());
        writePattern(section, pattern.blocks());
        save(config);
        return true;
    }

    public boolean containsIntersection(String name) throws IOException, InvalidConfigurationException {
        return findKey(read(), INTERSECTIONS, name) != null;
    }

    public boolean deleteIntersection(String name) throws IOException, InvalidConfigurationException {
        return !isBaseIntersection(name) && delete(INTERSECTIONS, name);
    }

    private boolean delete(String path, String name) throws IOException, InvalidConfigurationException {
        YamlConfiguration config = read();
        String key = findKey(config, path, name);
        if (key == null) {
            return false;
        }
        config.set(path+"."+key, null);
        save(config);
        return true;
    }

    private YamlConfiguration read() throws IOException, InvalidConfigurationException {
        YamlConfiguration config = new YamlConfiguration();
        config.load(file);
        return config;
    }

    //If the server stops while saving, the old file is still complete.
    private void save(YamlConfiguration config) throws IOException {
        config.options().width(1000);
        Path temporary = file.toPath().resolveSibling(file.getName()+".tmp");
        Files.writeString(temporary, config.saveToString(), StandardCharsets.UTF_8);
        Files.move(temporary, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    //Names can be written in any case. Returns null if this is missing or empty.
    private static String findKey(ConfigurationSection config, String path, String name) {
        ConfigurationSection section = config.getConfigurationSection(path);
        if (section != null) {
            for (String key : section.getKeys(false)) {
                if (key.equalsIgnoreCase(name) && section.get(key) != null) {
                    return key;
                }
            }
        }
        return null;
    }

    private void copy(YamlConfiguration config, String path) {
        ConfigurationSection section = defaults.getConfigurationSection(path);
        if (section == null) {
            config.set(path, defaults.get(path));
        } else {
            for (String key : section.getKeys(false)) {
                copy(config, path+"."+key);
            }
        }
        config.setComments(path, defaults.getComments(path));
    }

    // ---- Writing a type

    private static String getName(Material material) {
        return material.name().toLowerCase(Locale.ROOT);
    }

    private static String getStepName(Material step) {
        return step == null ? "none" : getName(step);
    }

    private static List<String> getNames(List<Material> materials) {
        return materials.stream().map(RoadConfig::getName).toList();
    }

    private static void write(ConfigurationSection section, RoadType type) {
        section.set("width", type.width());
        if (!type.middleBlocks().isEmpty()) {
            section.set("middle-blocks", getNames(type.middleBlocks()));
        }
        section.set("road-blocks", getNames(type.roadBlocks()));
        section.set("sidewalks", !type.sidewalkBlocks().isEmpty());
        if (!type.sidewalkBlocks().isEmpty()) {
            section.set("sidewalk-width", type.sidewalkWidth());
            section.set("sidewalk-blocks", getNames(type.sidewalkBlocks()));
        }
        section.set("steps.type", type.steps().name().toLowerCase(Locale.ROOT));
        //Every block of a pattern has its own steps.
        if (type.pattern() == null) {
            section.set("steps.road", getStepName(type.roadStep()));
            section.set("steps.middle", getStepName(type.middleStep()));
            section.set("steps.sidewalk", getStepName(type.sidewalkStep()));
        }
        section.set("tunnel.shape", type.hasRoundTunnels() ? "round" : "square");
        section.set("tunnel.blocks", getNames(type.tunnelBlocks()));
        section.set("tunnel.light", getName(type.tunnelLight()));
        section.set("tunnel.light-spacing", type.tunnelLightSpacing());
        if (type.pattern() != null) {
            writePattern(section.createSection("pattern"), type.pattern());
        }
    }

    /** How many different blocks a pattern can have. Each one is a letter in the config. */
    public static final int MAX_LETTERS = 52;

    private static char getLetter(int index) {
        return (char) (index < 26 ? 'a'+index : 'A'+index-26);
    }

    static String getText(BlockData data) {
        String text = data.equals(data.getMaterial().createBlockData()) ? getName(data.getMaterial()) : data.getAsString();
        return text.replaceFirst("^minecraft:", "");
    }

    /** Returns how many letters a pattern needs. */
    public static int countLetters(RoadPattern pattern) {
        return getLetters(pattern).size();
    }

    private static Map<String, Character> getLetters(RoadPattern pattern) {
        Map<String, Character> letters = new LinkedHashMap<>();
        for (int layer = 0; layer < pattern.layers(); layer++) {
            for (int row = 0; row < pattern.length(); row++) {
                for (int lane = 0; lane < pattern.width(); lane++) {
                    BlockData data = pattern.get(row, lane, layer);
                    if (data != null) {
                        letters.putIfAbsent(getText(data), getLetter(letters.size()));
                    }
                }
            }
        }
        return letters;
    }

    private static void writePattern(ConfigurationSection section, RoadPattern pattern) {
        Map<String, Character> letters = getLetters(pattern);
        letters.forEach((text, letter) -> section.set("key."+letter, text));
        for (int layer = 0; layer < pattern.layers(); layer++) {
            List<String> lines = new ArrayList<>();
            boolean isEmpty = true;
            for (int row = 0; row < pattern.length(); row++) {
                StringBuilder line = new StringBuilder();
                for (int lane = 0; lane < pattern.width(); lane++) {
                    BlockData data = pattern.get(row, lane, layer);
                    line.append(data == null ? '.' : letters.get(getText(data)));
                    isEmpty &= data == null;
                }
                lines.add(line.toString());
            }
            if (!isEmpty) {
                section.set("layers."+layer, lines);
            }
        }
    }
}
