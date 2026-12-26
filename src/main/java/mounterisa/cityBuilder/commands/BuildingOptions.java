package mounterisa.cityBuilder.commands;

import mounterisa.cityBuilder.buildings.FloorRange;
import mounterisa.cityBuilder.roads.Filling;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/** What can be set for buildings, for example distance:2 floors:10 or floors:5-15. Without a distance, buildings are placed in the middle. Floors is null if they stay like they were saved. */
record BuildingOptions(Integer distance, FloorRange floors, int buildings) {

    private static final RoadOptions.NumberArgument DISTANCE = new RoadOptions.NumberArgument("distance", "distance to the road", 0, 50, List.of("0", "1", "2", "3", "5"));
    private static final RoadOptions.NumberArgument FLOORS = new RoadOptions.NumberArgument("floors", "number of floors", FloorRange.MIN, FloorRange.MAX, List.of("5", "10", "20", "3-6", "5-15", "10-30"));
    private static final RoadOptions.NumberArgument BUILDINGS = new RoadOptions.NumberArgument("buildings", "number of buildings in each block", 1, 20, List.of("1", "2", "4", "10", "20"));

    private static final List<String> BASE_BLOCKS = Arrays.stream(Material.values()).filter(Filling::isFullBlock)
            .map(material -> material.getKey().getKey()).sorted().toList();

    private static List<RoadOptions.NumberArgument> getArguments(boolean isCityBlock) {
        return isCityBlock ? List.of(DISTANCE, FLOORS, BUILDINGS) : List.of(DISTANCE, FLOORS);
    }

    private static int getSeparator(String argument) {
        return Math.max(argument.indexOf(':'), argument.indexOf('='));
    }

    //Returns null if this isn't an option for buildings.
    private static RoadOptions.NumberArgument find(String argument, boolean isCityBlock) {
        int separator = getSeparator(argument);
        String key = separator < 0 ? "" : argument.substring(0, separator);
        return getArguments(isCityBlock).stream().filter(option -> option.key().equalsIgnoreCase(key)).findFirst().orElse(null);
    }

    static boolean isForCityBlock(String argument) {
        return find(argument, true) != null;
    }

    //With /building, a number without a name is the distance. Returns null after telling the player what is wrong.
    static BuildingOptions read(Player p, List<String> args, boolean isCityBlock) {
        Map<RoadOptions.NumberArgument, Integer> values = new HashMap<>();
        FloorRange floors = null;
        for (String argument : args) {
            RoadOptions.NumberArgument option = getSeparator(argument) < 0 ? DISTANCE : find(argument, isCityBlock);
            if (option == null) {
                p.sendMessage(ChatColor.RED+"I don't know what '"+argument+"' is for. You can use distance: and floors:, for example distance:2 floors:10 or floors:5-15.");
                return null;
            }
            if (option == FLOORS) {
                if (floors != null) {
                    p.sendMessage(ChatColor.RED+"You set the "+option.name()+" twice.");
                    return null;
                }
                floors = FloorRange.read(argument.substring(getSeparator(argument)+1));
                if (floors == null) {
                    p.sendMessage(ChatColor.RED+"The number of floors must be a whole number from "+FloorRange.MIN+" to "+FloorRange.MAX+", or a random one like floors:5-15.");
                    return null;
                }
                continue;
            }
            Integer number = RoadOptions.readNumber(p, argument.substring(getSeparator(argument)+1), option);
            if (number == null) {
                return null;
            }
            if (values.put(option, number) != null) {
                p.sendMessage(ChatColor.RED+"You set the "+option.name()+" twice.");
                return null;
            }
        }
        return new BuildingOptions(values.get(DISTANCE), floors, values.getOrDefault(BUILDINGS, 1));
    }

    //Suggests the ones that aren't used yet. In a city block there are many other options, so the values only come after the name.
    static List<String> suggest(List<String> used, String typed, boolean isCityBlock) {
        List<String> suggestions = new ArrayList<>();
        for (RoadOptions.NumberArgument option : getArguments(isCityBlock)) {
            boolean isUsed = used.stream().anyMatch(argument -> argument.toLowerCase(Locale.ROOT).startsWith(option.key()) || !isCityBlock && option == DISTANCE && getSeparator(argument) < 0);
            if (isUsed) {
                continue;
            }
            if (isCityBlock && getSeparator(typed) < 0) {
                suggestions.add(option.key()+":");
            } else {
                option.suggestions().forEach(value -> suggestions.add(option.key()+":"+value));
            }
        }
        return suggestions;
    }

    // ---- Base blocks

    private static final String GROUND = "ground";

    //The base block can be left out, so this could also be an option.
    static boolean isBaseBlock(String[] args, int index) {
        return index < args.length && getSeparator(args[index].replaceFirst("^minecraft:", "")) < 0 && !args[index].matches("\\d+");
    }

    static boolean isGround(String name) {
        return name.equalsIgnoreCase(GROUND);
    }

    static List<String> suggestBaseBlocks(String typed) {
        String name = typed.startsWith("minecraft:") ? typed.substring(10) : typed;
        return Stream.concat(Stream.of(GROUND), BASE_BLOCKS.stream()).filter(block -> block.startsWith(name)).toList();
    }

    //Returns null after telling the player what is wrong.
    static Material readBaseBlock(Player p, String name) {
        Material material = Material.matchMaterial(name);
        if (material == null || !Filling.isFullBlock(material)) {
            p.sendMessage(ChatColor.RED+"'"+name+"' can't be the base block. Use a full block, for example stone_bricks, or leave it out to keep the ground.");
            return null;
        }
        return material;
    }
}
