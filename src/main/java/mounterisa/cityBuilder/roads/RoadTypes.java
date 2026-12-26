package mounterisa.cityBuilder.roads;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Reads the road types from config.yml. Types with a mistake are left out, so that the others keep working. */
public final class RoadTypes {

    public static final int MIN_WIDTH = 3;
    public static final int MAX_SIDEWALK = 10;

    /** How big roads can be. The pattern length is how much of a road can be selected to create a type. */
    public record Limits(int maxWidth, int maxLength, int maxPatternLength) {
    }

    /** What is used if a command doesn't say anything else. StaysUnder is about roads that start underground or underwater. */
    public record Settings(Filling filling, boolean staysUnder, boolean confirmsRemoval) {
    }

    private static class ConfigException extends Exception {
        ConfigException(String message) {
            super(message);
        }
    }

    private final Map<String, RoadType> types;
    private final Map<String, IntersectionType> intersections = new LinkedHashMap<>();
    private final List<String> brokenIntersectionNames = new ArrayList<>();
    private final Limits limits;
    private final Settings settings;
    private final List<String> problems;
    private final List<String> brokenNames;
    private final Set<Material> surfaceBlocks = new HashSet<>();

    private RoadTypes(Map<String, RoadType> types, Limits limits, Settings settings, List<String> problems, List<String> brokenNames) {
        this.types = types;
        this.limits = limits;
        this.settings = settings;
        this.problems = problems;
        this.brokenNames = brokenNames;
        types.values().forEach(type -> surfaceBlocks.addAll(type.getSurfaceBlocks()));
    }

    //Returns null if there is no type with this name.
    public RoadType get(String name) {
        return types.get(name.toLowerCase(Locale.ROOT));
    }

    public List<String> getNames() {
        return List.copyOf(types.keySet());
    }

    //Returns null if there is no intersection type with this name.
    public IntersectionType getIntersection(String name) {
        return intersections.get(name.toLowerCase(Locale.ROOT));
    }

    public List<String> getIntersectionNames() {
        return List.copyOf(intersections.keySet());
    }

    public List<String> getBrokenIntersectionNames() {
        return brokenIntersectionNames;
    }

    public Limits getLimits() {
        return limits;
    }

    public Settings getSettings() {
        return settings;
    }

    //What is wrong with the types that were left out.
    public List<String> getProblems() {
        return problems;
    }

    public List<String> getBrokenNames() {
        return brokenNames;
    }

    /** The type of this road, with the tunnel walls that it was built with. Returns null if the type was deleted. */
    RoadType get(Road road) {
        RoadType type = get(road.type());
        return type == null || road.tunnelBlocks() == null ? type : type.withTunnelBlocks(road.tunnelBlocks());
    }

    boolean isRoadBlock(Material material) {
        return surfaceBlocks.contains(material);
    }

    public static RoadTypes load(ConfigurationSection config) {
        Map<String, RoadType> types = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        List<String> brokenNames = new ArrayList<>();

        Limits limits = new Limits(readLimit(config, "max-width", 31, MIN_WIDTH, 63, problems), readLimit(config, "max-length", 500, 1, 2000, problems),
                readLimit(config, "max-selection-length", 64, 1, 128, problems));

        String fillName = config.isList("settings.fill-block") ? String.join(",", config.getStringList("settings.fill-block")) : config.getString("settings.fill-block", "none");
        Filling filling = Filling.find(fillName);
        if (filling == null) {
            problems.add("settings.fill-block has '"+fillName+"', which must be none, ground, or one or more full blocks. Using none instead.");
            filling = Filling.NONE;
        }
        Settings settings = new Settings(filling, readSwitch(config, "stays-under-surface", problems), readSwitch(config, "confirm-road-removal", problems));

        Map<String, StreetlightStyle> styles = new LinkedHashMap<>();
        ConfigurationSection styleSection = config.getConfigurationSection("streetlight-styles");
        if (styleSection != null) {
            for (String name : styleSection.getKeys(false)) {
                try {
                    styles.put(name.toLowerCase(Locale.ROOT), readStyle(getSection(styleSection, name)));
                } catch (ConfigException e) {
                    problems.add("Streetlight style "+name+": "+e.getMessage());
                }
            }
        }

        ConfigurationSection typeSection = config.getConfigurationSection("road-types");
        if (typeSection != null) {
            for (String name : typeSection.getKeys(false)) {
                String id = name.toLowerCase(Locale.ROOT);
                try {
                    if (List.of("create", "delete", "reload", "cleardata", "remove").contains(id) || id.contains(" ")) {
                        throw new ConfigException("this name can't be used.");
                    }
                    types.put(id, readType(id, getSection(typeSection, name), styles, limits));
                } catch (ConfigException e) {
                    problems.add("Road type "+name+": "+e.getMessage());
                    brokenNames.add(id);
                }
            }
        }
        if (types.isEmpty()) {
            problems.add("There are no road types that can be used.");
        }
        RoadTypes loaded = new RoadTypes(types, limits, settings, problems, brokenNames);
        loaded.loadIntersections(config.getConfigurationSection("intersection-types"));
        return loaded;
    }

    private void loadIntersections(ConfigurationSection config) {
        if (config == null) {
            return;
        }
        for (String name : config.getKeys(false)) {
            String id = name.toLowerCase(Locale.ROOT);
            try {
                if (RoadConfig.RESERVED_INTERSECTIONS.contains(id) || id.contains(" ")) {
                    throw new ConfigException("this name can't be used.");
                }
                intersections.put(id, readIntersection(id, getSection(config, name)));
            } catch (ConfigException e) {
                problems.add("Intersection type "+name+": "+e.getMessage());
                brokenIntersectionNames.add(id);
            }
        }
    }

    private static IntersectionType readIntersection(String name, ConfigurationSection section) throws ConfigException {
        if (section.contains("pattern")) {
            return new IntersectionType(name, null, null, null, 0, false, readIntersectionPattern(section));
        }
        IntersectionType.Crosswalk crosswalk = null;
        if (section.contains("crosswalk")) {
            Material stripe = readBlock(section, "crosswalk.stripe");
            if (stripe == null) {
                throw new ConfigException("crosswalk.stripe is required if there is a crosswalk.");
            }
            crosswalk = new IntersectionType.Crosswalk(stripe, readBlock(section, "crosswalk.gap"), readNumber(section, "crosswalk.width", 2, 1, 6),
                    readNumber(section, "crosswalk.distance", 0, 0, 10));
        }
        IntersectionType.StopLine stopLine = null;
        if (section.contains("stop-line")) {
            Material block = readBlock(section, "stop-line.block");
            if (block == null) {
                throw new ConfigException("stop-line.block is required if there is a stop line.");
            }
            stopLine = new IntersectionType.StopLine(block, readNumber(section, "stop-line.distance", 1, 0, 10));
        }
        IntersectionType.TrafficLight trafficLight = null;
        if (section.contains("traffic-lights")) {
            Material pole = readBlock(section, "traffic-lights.pole");
            List<Material> lights = readBlocks(section, "traffic-lights.lights");
            int height = readNumber(section, "traffic-lights.height", 7, 5, RoadPattern.MAX_LAYER);
            if (pole == null || lights.isEmpty()) {
                throw new ConfigException("traffic-lights.pole and traffic-lights.lights are required if there are traffic lights.");
            }
            if (height-lights.size() < 4) {
                throw new ConfigException("traffic-lights.lights can have up to "+(height-4)+" blocks with a height of "+height+", so that players fit below them.");
            }
            trafficLight = new IntersectionType.TrafficLight(pole, height, lights);
        }
        int cornerRadius = readNumber(section, "corner-radius", 0, 0, 10);
        if (crosswalk == null && stopLine == null && trafficLight == null && cornerRadius < 2) {
            throw new ConfigException("it has nothing to add. Use crosswalk, stop-line, traffic-lights, a corner-radius of 2 or more, or a pattern.");
        }
        boolean isDrivingLeft = switch (section.getString("drive-on", "right").toLowerCase(Locale.ROOT)) {
            case "left" -> true;
            case "right" -> false;
            default -> throw new ConfigException("drive-on must be right or left.");
        };
        return new IntersectionType(name, crosswalk, stopLine, trafficLight, cornerRadius, isDrivingLeft, null);
    }

    private static IntersectionPattern readIntersectionPattern(ConfigurationSection section) throws ConfigException {
        List<String> lines = section.getStringList("pattern.layers.0");
        int width = lines.isEmpty() ? 0 : lines.get(0).length();
        if (width == 0) {
            throw new ConfigException("pattern.layers must have a layer 0, which is the surface of the intersection.");
        }
        RoadPattern blocks = readPattern(section, width);
        int[] road = readRange(section, "pattern.road", width);
        int[] otherRoad = readRange(section, "pattern.other-road", blocks.length());
        List<BlockFace> sides = new ArrayList<>();
        for (String side : section.getStringList("pattern.sides")) {
            IntersectionPattern.ALL_SIDES.stream().filter(face -> face.name().equalsIgnoreCase(side) && !sides.contains(face)).forEach(sides::add);
        }
        if (sides.size() < 2 || sides.size() != section.getStringList("pattern.sides").size()) {
            throw new ConfigException("pattern.sides must have two or more of north, east, south and west.");
        }
        return new IntersectionPattern(blocks, road[0], road[1], otherRoad[0], otherRoad[1], List.copyOf(sides));
    }

    //In the config, the first one is 1.
    private static int[] readRange(ConfigurationSection section, String path, int max) throws ConfigException {
        List<Integer> numbers = section.getIntegerList(path);
        if (numbers.size() != 2 || numbers.get(0) < 1 || numbers.get(1) < numbers.get(0) || numbers.get(1) > max) {
            throw new ConfigException(path+" must have the first and the last line of the road, from 1 to "+max+".");
        }
        return new int[]{numbers.get(0)-1, numbers.get(1)-1};
    }

    private static int readLimit(ConfigurationSection config, String name, int defaultValue, int min, int max, List<String> problems) {
        try {
            return readNumber(config, "limits."+name, defaultValue, min, max);
        } catch (ConfigException e) {
            problems.add(e.getMessage()+" Using "+defaultValue+" instead.");
            return defaultValue;
        }
    }

    //These are all on by default.
    private static boolean readSwitch(ConfigurationSection config, String name, List<String> problems) {
        String path = "settings."+name;
        if (config.contains(path) && !config.isBoolean(path)) {
            problems.add(path+" must be true or false. Using true instead.");
        }
        return config.getBoolean(path, true);
    }

    private static ConfigurationSection getSection(ConfigurationSection parent, String name) throws ConfigException {
        ConfigurationSection section = parent.getConfigurationSection(name);
        if (section == null) {
            throw new ConfigException("it has no options.");
        }
        return section;
    }

    private static StreetlightStyle readStyle(ConfigurationSection section) throws ConfigException {
        Material pole = readBlock(section, "pole");
        Material light = readBlock(section, "light");
        if (pole == null || light == null) {
            throw new ConfigException("pole and light are required.");
        }
        return new StreetlightStyle(pole, readNumber(section, "height", 4, 3, 6), readNumber(section, "arm-length", 0, 0, 4), light);
    }

    private static RoadType readType(String name, ConfigurationSection section, Map<String, StreetlightStyle> styles, Limits limits) throws ConfigException {
        List<Material> roadBlocks = readBlocks(section, "road-blocks");
        if (roadBlocks.isEmpty()) {
            throw new ConfigException("road-blocks is required.");
        }

        int width = readNumber(section, "width", 5, MIN_WIDTH, limits.maxWidth());
        int sidewalkWidth = 0;
        List<Material> sidewalkBlocks = List.of();
        if (section.getBoolean("sidewalks", section.contains("sidewalk-blocks"))) {
            sidewalkWidth = readNumber(section, "sidewalk-width", 1, 1, MAX_SIDEWALK);
            sidewalkBlocks = readBlocks(section, "sidewalk-blocks");
            if (sidewalkBlocks.isEmpty()) {
                throw new ConfigException("sidewalk-blocks is required if sidewalks is true.");
            }
            long slabs = sidewalkBlocks.stream().filter(Tag.SLABS::isTagged).count();
            if (slabs != 0 && slabs != sidewalkBlocks.size()) {
                throw new ConfigException("sidewalk-blocks must be only slabs, or no slabs.");
            }
            if (width <= 2*sidewalkWidth) {
                throw new ConfigException("the sidewalks are too wide for a road with a width of "+width+".");
            }
        }

        RoadType.Steps steps = switch (section.getString("steps.type", "none").toLowerCase(Locale.ROOT)) {
            case "stairs" -> RoadType.Steps.STAIRS;
            case "slabs" -> RoadType.Steps.SLABS;
            case "none", "false" -> RoadType.Steps.NONE;
            default -> throw new ConfigException("steps.type must be stairs, slabs or none.");
        };
        Material roadStep = null;
        Material middleStep = null;
        Material sidewalkStep = null;
        if (steps != RoadType.Steps.NONE) {
            roadStep = readStep(section, "steps.road", steps, null);
            if (!section.contains("steps.road") && !section.contains("pattern")) {
                throw new ConfigException("steps.road is required if steps are used.");
            }
            middleStep = readStep(section, "steps.middle", steps, roadStep);
            sidewalkStep = readStep(section, "steps.sidewalk", steps, roadStep);
        }

        StreetlightStyle streetlight = null;
        String styleName = section.getString("streetlights.style", "none").toLowerCase(Locale.ROOT);
        if (!styleName.equals("none")) {
            streetlight = styles.get(styleName);
            if (streetlight == null) {
                throw new ConfigException("there is no streetlight style called '"+styleName+"' that works.");
            }
        }

        boolean isRound = switch (section.getString("tunnel.shape", "square").toLowerCase(Locale.ROOT)) {
            case "round" -> true;
            case "square" -> false;
            default -> throw new ConfigException("tunnel.shape must be round or square.");
        };

        return new RoadType(name, width, readBlocks(section, "middle-blocks"), roadBlocks, sidewalkWidth, sidewalkBlocks,
                steps, roadStep, middleStep, sidewalkStep,
                readBlock(section, "road-light.block"), readNumber(section, "road-light.spacing", 8, 1, 500),
                streetlight, readNumber(section, "streetlights.spacing", 12, 2, 500),
                isRound, readBlocks(section, "tunnel.blocks"), readBlock(section, "tunnel.light"), readNumber(section, "tunnel.light-spacing", 8, 1, 500),
                section.contains("pattern") ? readPattern(section, width) : null);
    }

    private static RoadPattern readPattern(ConfigurationSection section, int width) throws ConfigException {
        Map<Character, BlockData> key = new HashMap<>();
        ConfigurationSection keySection = section.getConfigurationSection("pattern.key");
        if (keySection == null) {
            throw new ConfigException("pattern.key is required if there is a pattern.");
        }
        for (String letter : keySection.getKeys(false)) {
            String text = keySection.getString(letter, "");
            if (letter.length() != 1 || letter.equals(".")) {
                throw new ConfigException("pattern.key must have single letters, not '"+letter+"'.");
            }
            try {
                key.put(letter.charAt(0), Bukkit.createBlockData(text));
            } catch (IllegalArgumentException e) {
                throw new ConfigException("pattern.key has '"+text+"', which isn't a block in this version of Minecraft.");
            }
        }

        int length = section.getStringList("pattern.layers.0").size();
        if (length == 0) {
            throw new ConfigException("pattern.layers must have a layer 0, which is the surface of the road.");
        }
        BlockData[][][] blocks = new BlockData[length][width][RoadPattern.MAX_LAYER+1];
        for (String layerName : section.getConfigurationSection("pattern.layers").getKeys(false)) {
            String path = "pattern.layers."+layerName;
            if (!layerName.matches("[0-"+RoadPattern.MAX_LAYER+"]")) {
                throw new ConfigException(path+" must be a number from 0 to "+RoadPattern.MAX_LAYER+".");
            }
            List<String> lines = section.getStringList(path);
            if (lines.size() != length) {
                throw new ConfigException(path+" must have as many lines as layer 0.");
            }
            for (int row = 0; row < length; row++) {
                String line = lines.get(row);
                if (line.length() != width) {
                    throw new ConfigException(path+" has the line '"+line+"', which must have "+width+" letters, like the width of the pattern.");
                }
                for (int lane = 0; lane < width; lane++) {
                    char letter = line.charAt(lane);
                    if (letter != '.' && !key.containsKey(letter)) {
                        throw new ConfigException(path+" uses '"+letter+"', which isn't in pattern.key.");
                    }
                    blocks[row][lane][Integer.parseInt(layerName)] = key.get(letter);
                }
            }
        }
        return new RoadPattern(blocks);
    }

    private static int readNumber(ConfigurationSection section, String path, int defaultValue, int min, int max) throws ConfigException {
        if (!section.contains(path)) {
            return defaultValue;
        }
        int number = section.getInt(path, Integer.MIN_VALUE);
        if (!section.isInt(path) || number < min || number > max) {
            throw new ConfigException(path+" must be a whole number from "+min+" to "+max+".");
        }
        return number;
    }

    private static Material readStep(ConfigurationSection section, String path, RoadType.Steps steps, Material defaultValue) throws ConfigException {
        if (!section.contains(path)) {
            return defaultValue;
        }
        //With none, the block itself is used.
        Material material = readBlock(section, path);
        if (material == null) {
            return null;
        }
        if (!(steps == RoadType.Steps.STAIRS ? Tag.STAIRS : Tag.SLABS).isTagged(material)) {
            throw new ConfigException(path+" must be "+(steps == RoadType.Steps.STAIRS ? "stairs" : "a slab")+", not "+section.getString(path)+".");
        }
        return material;
    }

    //Returns null if this isn't set, or set to "none".
    private static Material readBlock(ConfigurationSection section, String path) throws ConfigException {
        String name = section.getString(path, "none");
        return name.equalsIgnoreCase("none") ? null : toBlock(path, name);
    }

    //A single block can be written without a list.
    private static List<Material> readBlocks(ConfigurationSection section, String path) throws ConfigException {
        List<String> names = section.isList(path) ? section.getStringList(path) : List.of(section.getString(path, "none"));
        List<Material> blocks = new ArrayList<>();
        for (String name : names) {
            if (!name.equalsIgnoreCase("none")) {
                blocks.add(toBlock(path, name));
            }
        }
        return List.copyOf(blocks);
    }

    private static Material toBlock(String path, String name) throws ConfigException {
        Material material = Material.matchMaterial(name);
        if (material == null || !material.isBlock() || material.isAir()) {
            throw new ConfigException(path+" has '"+name+"', which isn't a block in this version of Minecraft.");
        }
        return material;
    }
}
