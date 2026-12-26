package mounterisa.cityBuilder.commands;

import com.sk89q.worldedit.WorldEditException;
import mounterisa.cityBuilder.buildings.BuildingFiles;
import mounterisa.cityBuilder.buildings.BuildingGroups;
import mounterisa.cityBuilder.buildings.FloorRange;
import org.bukkit.ChatColor;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

/** One building, or all buildings of a group. */
record BuildingChoice(boolean isGroup, List<Option> options) {

    static final String GROUP = "group:";
    private static final int MAX_TOWER_BLOCKS = 1_000_000;

    /** Floors is null if they stay like they were saved. Range is null if the number of floors isn't random. */
    record Option(String name, BuildingFiles.Building building, Integer floors, FloorRange range) {

        //Uses a random number of floors, if this building has that.
        Option pickFloors(Random random) throws WorldEditException {
            return range == null ? this : withFloors(range.pick(random));
        }

        //If the one that was picked is too high, a lower one might still be possible. Returns null if there isn't one.
        Option pickLower(Option picked) throws WorldEditException {
            return range == null || picked.floors() == null || picked.floors() <= range.min() ? null : withFloors(range.min());
        }

        private Option withFloors(int number) throws WorldEditException {
            return new Option(name, number == building.countFloors() ? building : BuildingFiles.withFloors(building, number), number, null);
        }
    }

    private static boolean isGroup(String name) {
        return name.toLowerCase(Locale.ROOT).startsWith(GROUP);
    }

    //Name is a building, or group: and a group. Returns null after telling the player what is wrong.
    static List<BuildingGroups.Member> findMembers(Player p, BuildingFiles files, BuildingGroups groups, Logger logger, String name) {
        name = name.toLowerCase(Locale.ROOT);
        if (isGroup(name)) {
            return findGroup(p, files, groups, logger, name.substring(GROUP.length()));
        }
        if (!files.contains(name)) {
            p.sendMessage(ChatColor.RED+describeUnknown(files, name));
            return null;
        }
        return List.of(new BuildingGroups.Member(name, null));
    }

    //Members are the buildings from findMembers. Floors is used for all of them, or null. Returns null after telling the player what is wrong.
    static BuildingChoice load(Player p, BuildingFiles files, Logger logger, String typedName, List<BuildingGroups.Member> members, FloorRange floors) {
        boolean isGroup = isGroup(typedName);
        List<Option> options = new ArrayList<>();
        String problem = null;
        for (BuildingGroups.Member member : members) {
            String building = member.name();
            try {
                BuildingFiles.Building loaded = files.load(building);
                //In a group, there can be small houses next to towers.
                FloorRange range = floors == null ? member.floors() : isGroup && loaded.countFloors() < 2 ? null : floors;
                boolean isFixed = range != null && range.min() == range.max();
                if (isFixed && range.max() == loaded.countFloors()) {
                    range = null;
                }
                String floorProblem = range == null ? null : findFloorProblem(loaded, range.max());
                if (floorProblem != null && floors != null) {
                    problem = floorProblem;
                    continue;
                }
                boolean isChanged = range != null && floorProblem == null;
                //This way, the same floors aren't added again for every building.
                options.add(isChanged && isFixed ? new Option(building, BuildingFiles.withFloors(loaded, range.max()), range.max(), null)
                        : new Option(building, loaded, null, isChanged ? range : null));
            } catch (IOException | WorldEditException | RuntimeException e) {
                logger.log(Level.WARNING, "Could not read the building "+building+".", e);
                problem = "The building "+building+" can't be read. The console shows what is wrong.";
            }
        }
        if (options.isEmpty()) {
            p.sendMessage(ChatColor.RED+problem);
            return null;
        }
        return new BuildingChoice(isGroup, options);
    }

    private static List<BuildingGroups.Member> findGroup(Player p, BuildingFiles files, BuildingGroups groups, Logger logger, String group) {
        try {
            Map<String, List<BuildingGroups.Member>> all = groups.load();
            if (!all.containsKey(group)) {
                p.sendMessage(ChatColor.RED+(all.isEmpty() ? "There are no groups yet. Make one with /building group add <group> <buildings>."
                        : "'"+group+"' isn't a group. You can use: "+String.join(", ", all.keySet())+"."));
                return null;
            }
            List<BuildingGroups.Member> members = all.get(group).stream().filter(member -> files.contains(member.name())).toList();
            if (members.isEmpty()) {
                p.sendMessage(ChatColor.RED+"None of the buildings in the group "+group+" exist anymore.");
                return null;
            }
            return members;
        } catch (IOException | InvalidConfigurationException e) {
            logger.log(Level.WARNING, "Could not read the building groups.", e);
            p.sendMessage(ChatColor.RED+"The groups can't be read. The console shows what is wrong.");
            return null;
        }
    }

    static String describeUnknown(BuildingFiles files, String name) {
        List<String> names = files.getNames();
        return names.isEmpty() ? "There are no buildings yet. Select one with WorldEdit, look at its front and use /building save <name>."
                : "'"+name+"' isn't a building. You can use: "+String.join(", ", names)+".";
    }

    static String findFloorProblem(BuildingFiles.Building building, int floors) {
        if (building.countFloors() < 2) {
            return "I found only 1 floor in this building, so I can't tell what to repeat. Save one with at least 2 floors, or better 3.";
        }
        long blocks = (long) building.width()*building.depth()*building.getHeight(floors);
        return blocks <= MAX_TOWER_BLOCKS ? null : "This tower would be too big. It has "+blocks+" blocks, including air, but at most "+MAX_TOWER_BLOCKS+" are possible. Use fewer floors.";
    }

    //The first one that fits is used, so that a random one is placed.
    List<Option> shuffle(Random random) {
        List<Option> shuffled = new ArrayList<>(options);
        Collections.shuffle(shuffled, random);
        return shuffled;
    }

    static List<String> suggest(BuildingFiles files, BuildingGroups groups) {
        List<String> names = files.getNames();
        try {
            return Stream.concat(names.stream(), groups.load().keySet().stream().map(group -> GROUP+group)).toList();
        } catch (IOException | InvalidConfigurationException e) {
            return names;
        }
    }
}
