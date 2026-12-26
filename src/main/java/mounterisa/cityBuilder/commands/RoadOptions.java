package mounterisa.cityBuilder.commands;

import mounterisa.cityBuilder.CityBuilder;
import mounterisa.cityBuilder.roads.Filling;
import mounterisa.cityBuilder.roads.ObjectKind;
import mounterisa.cityBuilder.roads.RoadType;
import mounterisa.cityBuilder.roads.RoadTypes;
import mounterisa.cityBuilder.roads.TerrainMode;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The options of /road and /grid: [width:] [terrain:] [objects:] [sidewalk:] [fillblock:] [tunnelwalls:]. They can be in any order.
 * /road also has [staysundersurface:].
 * The values also work without a name, if they are in this order.
 */
class RoadOptions {

    /** With /grid, objects are cleared in the whole selection. StaysUnder is only used by /road. The type has the tunnel walls that were chosen. */
    record Values(int width, int sidewalkWidth, int terrainFactor, int objectDistance, Set<ObjectKind> objects, Filling filling, boolean isFullMap, boolean staysUnder,
                  RoadType type) {
    }

    record NumberArgument(String key, String name, int min, int max, List<String> suggestions) {
    }

    //The terrain is the factor of a TerrainMode, and is typed as the name of the mode.
    private static final int TERRAIN = 2;
    private static final int OBJECTS = 3;
    private static final int MAX_OBJECT_DISTANCE = 25;

    private static final String FILL = "fillblock";
    private static final String TUNNEL = "tunnelwalls";
    private static final String UNDER = "staysundersurface";

    private static final List<String> TUNNEL_BLOCKS = Arrays.stream(Material.values()).filter(RoadOptions::isTunnelBlock)
            .map(material -> material.getKey().getKey()).sorted().toList();

    private final CityBuilder plugin;

    RoadOptions(CityBuilder plugin) {
        this.plugin = plugin;
    }

    private List<NumberArgument> getNumbers() {
        RoadTypes.Limits limits = plugin.getRoadTypes().getLimits();
        return List.of(
                new NumberArgument("length", "length", 1, limits.maxLength(), List.of("25", "50", "100")),
                new NumberArgument("width", "width", RoadTypes.MIN_WIDTH, limits.maxWidth(), List.of("5", "7", "9")),
                new NumberArgument("terrain", "terrain", 0, 100, TerrainMode.getNames()),
                new NumberArgument("objects", "distance", 0, MAX_OBJECT_DISTANCE, List.of("0", "5", "10", "25")),
                new NumberArgument("sidewalk", "sidewalk width", 1, RoadTypes.MAX_SIDEWALK, List.of("1", "2", "3")));
    }

    //These return null after telling the player what is wrong.
    RoadType findType(Player p, String name) {
        RoadType type = plugin.getRoadTypes().get(name);
        if (type == null) {
            p.sendMessage(ChatColor.RED+"'"+name+"' isn't a road type. You can use: "+String.join(", ", plugin.getRoadTypes().getNames())+".");
        }
        return type;
    }

    static Integer readNumber(Player p, String value, NumberArgument argument) {
        if (!value.matches("\\d{1,6}") || Integer.parseInt(value) < argument.min() || Integer.parseInt(value) > argument.max()) {
            p.sendMessage(ChatColor.RED+"The "+argument.name()+" must be a whole number from "+argument.min()+" to "+argument.max()+".");
            return null;
        }
        return Integer.parseInt(value);
    }

    Integer readLength(Player p, String value) {
        return readNumber(p, value, getNumbers().get(0));
    }

    //Args only has what comes after the type and the length.
    Values read(Player p, RoadType type, String[] args, boolean isGrid) {
        int[] numbers = {0, type.width(), TerrainMode.HARDFOLLOW.getFactor(), 0, type.sidewalkWidth()};
        Set<Integer> used = new HashSet<>();
        Set<ObjectKind> objects = new HashSet<>();
        RoadTypes.Settings settings = plugin.getRoadTypes().getSettings();
        Filling filling = null;
        List<Material> tunnelBlocks = null;
        Boolean staysUnder = null;
        boolean isFullMap = false;
        boolean hasNames = false;
        for (int i = 0; i < args.length; i++) {
            if (isOption(args[i], FILL)) {
                if (filling != null) {
                    p.sendMessage(ChatColor.RED+"You set the fill block twice.");
                    return null;
                }
                filling = Filling.find(args[i].substring(getSeparator(args[i])+1));
                if (filling == null) {
                    p.sendMessage(ChatColor.RED+"The fill must be one or more full blocks, for example fillblock:stone or fillblock:stone,andesite. You can also use fillblock:ground to match the ground, or fillblock:none.");
                    return null;
                }
                hasNames = true;
                continue;
            }
            if (isOption(args[i], TUNNEL)) {
                if (tunnelBlocks != null) {
                    p.sendMessage(ChatColor.RED+"You set the tunnel walls twice.");
                    return null;
                }
                tunnelBlocks = readTunnelBlocks(p, args[i].substring(getSeparator(args[i])+1));
                if (tunnelBlocks == null) {
                    return null;
                }
                hasNames = true;
                continue;
            }
            if (args[i].equalsIgnoreCase("fill")) {
                p.sendMessage(ChatColor.RED+"Use "+FILL+": with a block instead, for example "+FILL+":stone. To match the ground, use "+FILL+":ground.");
                return null;
            }
            if (isOption(args[i], UNDER) && !isGrid) {
                String value = args[i].substring(getSeparator(args[i])+1).toLowerCase(Locale.ROOT);
                if (staysUnder != null || !value.equals("true") && !value.equals("false")) {
                    p.sendMessage(ChatColor.RED+"Use "+UNDER+":true or "+UNDER+":false once.");
                    return null;
                }
                staysUnder = value.equals("true");
                hasNames = true;
                continue;
            }
            int index = i+1;
            String value = args[i];
            int separator = getSeparator(args[i]);
            if (separator >= 0) {
                hasNames = true;
                index = getIndex(args[i].substring(0, separator));
                value = args[i].substring(separator+1);
            } else if (hasNames || index >= numbers.length) {
                index = -1;
            }
            if (index < 0) {
                p.sendMessage(ChatColor.RED+"I don't know what '"+args[i]+"' is for. You can use width:, terrain:, objects:, sidewalk:, fillblock: and tunnelwalls:"+(isGrid ? "" : ", and "+UNDER+":")+", for example width:7.");
                return null;
            }
            NumberArgument argument = getNumbers().get(index);
            if (!used.add(index)) {
                p.sendMessage(ChatColor.RED+"You set the "+argument.name()+" twice.");
                return null;
            }
            if (index == TERRAIN) {
                TerrainMode mode = TerrainMode.find(value);
                if (mode == null) {
                    p.sendMessage(ChatColor.RED+"The terrain must be one of these: "+String.join(", ", TerrainMode.getNames())+". For example: terrain:straight");
                    return null;
                }
                if (mode == TerrainMode.FULLMAP && type.pattern() != null) {
                    p.sendMessage(ChatColor.RED+"The road type "+type.name()+" has a fixed pattern, so its rows must be level. Use terrain:horizontalmap instead.");
                    return null;
                }
                isFullMap = mode == TerrainMode.FULLMAP;
                numbers[index] = mode.getFactor();
                continue;
            }
            if (index == OBJECTS) {
                Integer distance = readObjects(p, value, argument, objects, isGrid);
                if (distance == null) {
                    return null;
                }
                numbers[index] = distance;
                continue;
            }
            Integer number = readNumber(p, value, argument);
            if (number == null) {
                return null;
            }
            numbers[index] = number;
        }

        int width = numbers[1];
        int sidewalkWidth = numbers[4];
        if (type.pattern() != null && (width != type.width() || used.contains(4) && sidewalkWidth != type.sidewalkWidth())) {
            p.sendMessage(ChatColor.RED+"The road type "+type.name()+" has a fixed pattern, so its width is always "+type.width()+" and its sidewalks can't change.");
            return null;
        }
        if (used.contains(4)) {
            if (type.sidewalkBlocks().isEmpty()) {
                p.sendMessage(ChatColor.RED+"The road type "+type.name()+" has no sidewalks.");
                return null;
            }
            if (width <= 2*sidewalkWidth) {
                p.sendMessage(ChatColor.RED+"These sidewalks are too wide for a road with a width of "+width+".");
                return null;
            }
        } else {
            //Narrow roads get smaller sidewalks.
            sidewalkWidth = Math.min(sidewalkWidth, (width-1)/2);
        }

        return new Values(width, sidewalkWidth, numbers[TERRAIN], numbers[OBJECTS], objects, filling != null ? filling : settings.filling(),
                isFullMap, staysUnder != null ? staysUnder : settings.staysUnder(),
                tunnelBlocks != null ? type.withTunnelBlocks(tunnelBlocks) : type);
    }

    //Returns null after telling the player what is wrong.
    private static List<Material> readTunnelBlocks(Player p, String value) {
        List<Material> blocks = new ArrayList<>();
        for (String name : value.split(",", -1)) {
            Material material = Material.matchMaterial(name);
            if (material == null || !isTunnelBlock(material)) {
                p.sendMessage(ChatColor.RED+(name.isEmpty() ? "Use one or more blocks for the tunnel walls" : "'"+name+"' can't be used for tunnel walls. Use full blocks or glass that can't fall down")
                        +", for example tunnelwalls:stone_bricks,cracked_stone_bricks.");
                return null;
            }
            blocks.add(material);
        }
        return List.copyOf(blocks);
    }

    //Sand and gravel would fall from the ceiling.
    private static boolean isTunnelBlock(Material material) {
        boolean isGlass = material.name().equals("GLASS") || material.name().endsWith("_GLASS");
        return !material.isLegacy() && material.isBlock() && !material.hasGravity() && (isGlass || Filling.isFullBlock(material));
    }

    //For example 10, alltrees or allflowers,allplants. Returns the distance, or null after telling the player what is wrong.
    private static Integer readObjects(Player p, String value, NumberArgument argument, Set<ObjectKind> objects, boolean isGrid) {
        Integer distance = null;
        for (String part : value.split(",", -1)) {
            Set<ObjectKind> kinds = ObjectKind.read(part);
            objects.addAll(kinds);
            if (!kinds.isEmpty()) {
                continue;
            }
            if (distance != null || !part.matches("\\d+")) {
                p.sendMessage(ChatColor.RED+"Objects can be a distance to clear trees, for example objects:10, or one or more of these: "+String.join(", ", ObjectKind.getOptions())
                        +". For example: objects:alltrees,allflowers");
                return null;
            }
            distance = readNumber(p, part, argument);
            if (distance == null) {
                return null;
            }
        }
        //A road has no selection, so this is as far as possible.
        return distance != null ? distance : isGrid ? 0 : MAX_OBJECT_DISTANCE;
    }

    //Both width:7 and width=7 work. Returns -1 if there is no name.
    private static int getSeparator(String argument) {
        int colon = argument.indexOf(':');
        int equals = argument.indexOf('=');
        return colon < 0 || equals < 0 ? Math.max(colon, equals) : Math.min(colon, equals);
    }

    private static boolean isOption(String argument, String key) {
        int separator = getSeparator(argument);
        return separator >= 0 && argument.substring(0, separator).equalsIgnoreCase(key);
    }

    //Returns -1 if there is no option with this name. The length always comes first, so it isn't one.
    private int getIndex(String key) {
        //The old name still works.
        if (key.equalsIgnoreCase("trees")) {
            return OBJECTS;
        }
        List<NumberArgument> numbers = getNumbers();
        for (int i = 1; i < numbers.size(); i++) {
            if (numbers.get(i).key().equalsIgnoreCase(key)) {
                return i;
            }
        }
        return -1;
    }

    List<String> suggestLength() {
        return getNumbers().get(0).suggestions();
    }

    //The last value of an option that can have several of them, with commas between them.
    private static String getLast(String typed, int separator) {
        return typed.substring(Math.max(separator, typed.lastIndexOf(','))+1);
    }

    private static String getBeforeLast(String typed, int separator) {
        return typed.substring(0, Math.max(separator, typed.lastIndexOf(','))+1);
    }

    //Suggests the names that aren't used yet, or values if a name is already typed.
    List<String> suggest(String typeName, String[] args, String typed, boolean isGrid) {
        Set<Integer> used = new HashSet<>();
        boolean isFilled = false;
        boolean hasTunnelBlocks = false;
        boolean isUnderSet = isGrid;
        for (int i = 0; i < args.length-1; i++) {
            isFilled |= isOption(args[i], FILL);
            hasTunnelBlocks |= isOption(args[i], TUNNEL);
            isUnderSet |= isOption(args[i], UNDER);
            int separator = getSeparator(args[i]);
            used.add(separator >= 0 ? getIndex(args[i].substring(0, separator)) : i+1);
        }
        RoadType type = plugin.getRoadTypes().get(typeName);
        if (type != null && type.pattern() != null) {
            used.addAll(List.of(1, 4));
        } else if (type != null && type.sidewalkBlocks().isEmpty()) {
            used.add(4);
        }

        List<String> options = new ArrayList<>();
        int separator = getSeparator(typed);
        for (int i = 1; i < getNumbers().size(); i++) {
            NumberArgument argument = getNumbers().get(i);
            if (used.contains(i)) {
                continue;
            }
            if (separator < 0) {
                options.add(argument.key()+":");
            } else if (typed.substring(0, separator).equals(argument.key())) {
                for (String value : argument.suggestions()) {
                    options.add(typed.substring(0, separator+1)+value);
                }
                if (i == OBJECTS) {
                    //More of them can follow after a comma.
                    ObjectKind.getOptions().forEach(option -> options.add(getBeforeLast(typed, separator)+option));
                }
            }
        }
        if (!isFilled && separator < 0) {
            options.add(FILL+":");
        } else if (!isFilled && isOption(typed, FILL)) {
            boolean isFirst = !typed.contains(",");
            if (isFirst) {
                options.add(FILL+":none");
            }
            BuildingOptions.suggestBaseBlocks(getLast(typed, separator)).stream().filter(block -> isFirst || !BuildingOptions.isGround(block))
                    .forEach(block -> options.add(getBeforeLast(typed, separator)+block));
        }
        if (!hasTunnelBlocks && separator < 0) {
            options.add(TUNNEL+":");
        } else if (!hasTunnelBlocks && isOption(typed, TUNNEL)) {
            TUNNEL_BLOCKS.stream().filter(block -> block.startsWith(getLast(typed, separator))).forEach(block -> options.add(getBeforeLast(typed, separator)+block));
        }
        if (!isUnderSet && separator < 0) {
            options.add(UNDER+":");
        } else if (!isUnderSet && isOption(typed, UNDER)) {
            options.addAll(List.of(UNDER+":true", UNDER+":false"));
        }
        return options;
    }
}
