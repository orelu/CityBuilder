package mounterisa.cityBuilder.commands;

import com.sk89q.worldedit.EditSession;
import com.sk89q.worldedit.LocalSession;
import com.sk89q.worldedit.MaxChangedBlocksException;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.WorldEditException;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.bukkit.BukkitPlayer;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.regions.CuboidRegion;
import mounterisa.cityBuilder.CityBuilder;
import mounterisa.cityBuilder.buildings.BuildingFiles;
import mounterisa.cityBuilder.buildings.BuildingGroups;
import mounterisa.cityBuilder.buildings.FloorRange;
import mounterisa.cityBuilder.roads.LotPlanner;
import mounterisa.cityBuilder.roads.RoadStorage;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.logging.Level;
import java.util.stream.Stream;

/**
 * /building save <name> saves the selected building, and /building <name> [base block] [distance:] [floors:] places it in the selected area between roads.
 * With group:<name> instead of the name, it places a random building of that group. These are changed with /building group.
 */
public class BuildingCommand implements TabExecutor {

    private static final String PERMISSION = "citybuilder.building";
    private static final String SAVE_PERMISSION = "citybuilder.savebuildings";
    private static final Set<String> RESERVED = Set.of("save", "create", "delete", "remove", "place", "list", "reload", "group");
    private static final String FLOORS = "floors:";
    private static final int MAX_SIZE = 128;
    private static final int MAX_BLOCKS = 500_000;

    private final CityBuilder plugin;
    private final RoadStorage storage;
    private final BuildingFiles files;
    private final BuildingGroups groups;
    private final Random random = new Random();
    private final Cooldown cooldown = new Cooldown(3000);
    private final Confirmations confirmations = new Confirmations();

    public BuildingCommand(CityBuilder plugin, RoadStorage storage, BuildingFiles files, BuildingGroups groups) {
        this.plugin = plugin;
        this.storage = storage;
        this.files = files;
        this.groups = groups;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String option = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        boolean isEditing = option.equals("save") || option.equals("delete");
        boolean isGroup = option.equals("group");
        String permission = isEditing || isGroup ? SAVE_PERMISSION : PERMISSION;
        if (!sender.hasPermission(permission)) {
            sender.sendMessage(ChatColor.RED+"You need the permission "+permission+" to use this command.");
            return true;
        }
        if (isGroup) {
            changeGroup(sender, args);
            return true;
        }
        if (isEditing ? args.length != 2 : args.length < 1 || args.length > 4) {
            sender.sendMessage(ChatColor.RED+(isEditing ? "Usage: /building "+option+" <name>. The name can't have spaces." : "Usage: /building <name or group:name> [base block] [distance:] [floors:], or /building save <name>"));
            if (!isEditing) {
                sender.sendMessage(ChatColor.GRAY+"Select the area between the roads with WorldEdit first. For example: /building house stone_bricks distance:2 floors:10");
            }
            return true;
        }
        if (option.equals("delete")) {
            delete(sender, args[1].toLowerCase(Locale.ROOT));
        } else if (!(sender instanceof Player p)) {
            sender.sendMessage("Only players can use this command.");
        } else if (option.equals("save")) {
            save(p, args[1].toLowerCase(Locale.ROOT));
        } else {
            place(p, option, args);
        }
        return true;
    }

    // ---- Saving

    private void save(Player p, String name) {
        if (!BuildingFiles.isName(name) || RESERVED.contains(name)) {
            p.sendMessage(ChatColor.RED+"This name can't be used. Names can have up to 32 letters, numbers, _ and -.");
            return;
        }
        if (files.contains(name)) {
            p.sendMessage(ChatColor.RED+"There already is a building called "+name+". Use another name, or delete it with /building delete "+name+".");
            return;
        }
        CuboidRegion region = RoadTypeEditor.getSelection(p, "Select the building with WorldEdit first. Then stand in front of it, and look at it.");
        if (region == null) {
            return;
        }
        if (region.getWidth() > MAX_SIZE || region.getLength() > MAX_SIZE || region.getVolume() > MAX_BLOCKS) {
            p.sendMessage(ChatColor.RED+"This building is too big. It can be up to "+MAX_SIZE+" wide and deep, with at most "+MAX_BLOCKS+" blocks, including air.");
            return;
        }

        Location location = p.getLocation();
        BlockVector3 min = region.getMinimumPoint();
        BlockVector3 max = region.getMaximumPoint();
        BlockFace direction = RoadCommand.getDirection(location.getYaw());
        String problem = findProblem(location, direction, min, max);
        int ground = findGround(location);
        if (problem == null && (ground < min.y()-1 || ground > max.y())) {
            problem = "The ground below you isn't as high as the building. Stand on the ground in front of it.";
        }
        if (problem == null && isEmpty(p.getWorld(), min, max, ground)) {
            problem = "There is nothing above the ground in your selection.";
        }
        if (problem != null) {
            p.sendMessage(ChatColor.RED+problem);
            return;
        }
        if (!cooldown.isReady(p)) {
            return;
        }
        cooldown.start(p);
        try {
            BuildingFiles.Building building = files.save(name, p.getWorld(), region, direction.getOppositeFace(), ground);
            plugin.getLogger().info(p.getName()+" saved the building "+name+".");
            p.sendMessage(ChatColor.GREEN+"Saved the building "+name+". It is "+building.width()+" wide, "+building.depth()+" deep and "+building.height()
                    +" high, and the side you are looking at is its front. Use /building "+name+" to place it.");
            p.sendMessage(ChatColor.GRAY+(building.countFloors() < 2 ? "I found only 1 floor, so it can't be made into a tower."
                    : "I found "+building.countFloors()+" floors. Add floors: when you place it to make it higher or lower, for example floors:"+2*building.countFloors()+"."));
        } catch (IOException | WorldEditException e) {
            plugin.getLogger().log(Level.WARNING, "Could not save the building "+name+".", e);
            p.sendMessage(ChatColor.RED+"This building can't be saved. The console shows what is wrong.");
        }
    }

    //The front is the side that the player is looking at, so they have to be on that side.
    static String findProblem(Location location, BlockFace direction, BlockVector3 min, BlockVector3 max) {
        int x = location.getBlockX();
        int z = location.getBlockZ();
        boolean isInFront = switch (direction) {
            case NORTH -> z > max.z();
            case SOUTH -> z < min.z();
            case EAST -> x < min.x();
            default -> x > max.x();
        };
        return isInFront ? null : "Stand in front of the building, outside of your selection, and look at it. That side will face the road.";
    }

    //Players can also fly, or stand in grass.
    private static int findGround(Location location) {
        World world = location.getWorld();
        int y = Math.min(RoadBuilder.getStandingHeight(location), world.getMaxHeight()-1);
        while (y > world.getMinHeight() && world.getBlockAt(location.getBlockX(), y, location.getBlockZ()).isPassable()) {
            y--;
        }
        return y;
    }

    private static boolean isEmpty(World world, BlockVector3 min, BlockVector3 max, int ground) {
        for (int y = Math.max(min.y(), ground+1); y <= max.y(); y++) {
            for (int x = min.x(); x <= max.x(); x++) {
                for (int z = min.z(); z <= max.z(); z++) {
                    if (!world.getBlockAt(x, y, z).getType().isAir()) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private void delete(CommandSender sender, String name) {
        if (!files.contains(name)) {
            sender.sendMessage(ChatColor.RED+BuildingChoice.describeUnknown(files, name));
            return;
        }
        if (!confirmations.confirm(sender, "delete "+name)) {
            sender.sendMessage(ChatColor.YELLOW+"Are you sure you want to delete the building "+name+"? This can't be undone. Use the same command again within 30 seconds. "
                    +"Buildings that are already placed stay.");
            return;
        }
        try {
            files.delete(name);
            groups.removeFromAll(name);
            plugin.getLogger().info(sender.getName()+" deleted the building "+name+".");
            sender.sendMessage(ChatColor.GREEN+"Deleted the building "+name+".");
        } catch (IOException | InvalidConfigurationException e) {
            plugin.getLogger().log(Level.WARNING, "Could not delete the building "+name+".", e);
            sender.sendMessage(ChatColor.RED+"This building can't be deleted. The console shows what is wrong.");
        }
    }

    // ---- Groups

    private void changeGroup(CommandSender sender, String[] args) {
        String option = args.length < 2 ? "" : args[1].toLowerCase(Locale.ROOT);
        try {
            Map<String, List<BuildingGroups.Member>> all = groups.load();
            if (option.equals("list") && args.length == 2) {
                if (all.isEmpty()) {
                    sender.sendMessage(ChatColor.RED+"There are no groups yet. Make one with /building group add <group> <buildings>.");
                }
                all.forEach((group, buildings) -> sender.sendMessage(ChatColor.GREEN+group+": "+ChatColor.GRAY+String.join(", ", buildings.stream().map(BuildingCommand::describe).toList())));
                return;
            }
            boolean isAdding = option.equals("add");
            if (!isAdding && !option.equals("remove") || args.length < 4) {
                sender.sendMessage(ChatColor.RED+"Usage: /building group add <group> <buildings> [floors:min-max], /building group remove <group> <buildings> or /building group list");
                return;
            }

            String group = args[2].toLowerCase(Locale.ROOT);
            List<String> typed = Arrays.stream(args).skip(3).map(name -> name.toLowerCase(Locale.ROOT)).distinct().toList();
            List<String> names = typed.stream().filter(name -> !name.startsWith(FLOORS)).toList();
            List<String> floors = typed.stream().filter(name -> name.startsWith(FLOORS)).toList();
            FloorRange range = floors.isEmpty() ? null : FloorRange.read(floors.get(0).substring(FLOORS.length()));
            if (names.isEmpty() || floors.size() > 1 || !floors.isEmpty() && (!isAdding || range == null)) {
                sender.sendMessage(ChatColor.RED+"Use the names of the buildings, and then floors: once if they should get a random number of floors. It has to be from "
                        +FloorRange.MIN+" to "+FloorRange.MAX+". For example: /building group add "+group+" tower floors:5-15");
                return;
            }
            if (!BuildingFiles.isName(group)) {
                sender.sendMessage(ChatColor.RED+"This name can't be used. Names can have up to 32 letters, numbers, _ and -.");
                return;
            }
            if (!isAdding && !all.containsKey(group)) {
                sender.sendMessage(ChatColor.RED+"'"+group+"' isn't a group.");
                return;
            }
            List<BuildingGroups.Member> buildings = new ArrayList<>(all.getOrDefault(group, List.of()));
            for (String name : names) {
                if (isAdding && !files.contains(name)) {
                    sender.sendMessage(ChatColor.RED+BuildingChoice.describeUnknown(files, name));
                    return;
                }
                String floorProblem = range != null ? BuildingChoice.findFloorProblem(files.load(name), range.max()) : null;
                if (floorProblem != null) {
                    sender.sendMessage(ChatColor.RED+name+": "+floorProblem);
                    return;
                }
                //Adding it again can change its floors.
                BuildingGroups.Member old = buildings.stream().filter(member -> member.name().equals(name)).findFirst().orElse(null);
                if (isAdding ? old != null && Objects.equals(old.floors(), range) : old == null) {
                    sender.sendMessage(ChatColor.RED+name+(isAdding ? " is already" : " isn't")+" in the group "+group+".");
                    return;
                }
            }
            buildings.removeIf(member -> names.contains(member.name()));
            if (isAdding) {
                names.forEach(name -> buildings.add(new BuildingGroups.Member(name, range)));
            }
            if (buildings.size() > BuildingGroups.MAX_BUILDINGS) {
                sender.sendMessage(ChatColor.RED+"A group can have up to "+BuildingGroups.MAX_BUILDINGS+" buildings.");
                return;
            }
            groups.set(group, buildings);
            sender.sendMessage(ChatColor.GREEN+(isAdding ? "Added "+String.join(", ", names)+(range != null ? " with "+range.describe() : "")+" to" : "Removed "+String.join(", ", names)+" from")+" the group "+group+". "
                    +(buildings.isEmpty() ? "It has no buildings now, so it was deleted." : "It has "+buildings.size()+(buildings.size() == 1 ? " building" : " buildings")
                    +" now. Use group:"+group+" instead of a name to place a random one."));
        } catch (IOException | InvalidConfigurationException e) {
            plugin.getLogger().log(Level.WARNING, "Could not change the building groups.", e);
            sender.sendMessage(ChatColor.RED+"The groups can't be read or saved. The console shows what is wrong.");
        }
    }

    private static String describe(BuildingGroups.Member member) {
        return member.name()+(member.floors() != null ? " ("+member.floors().describe()+")" : "");
    }

    // ---- Placing

    private void place(Player p, String name, String[] args) {
        List<BuildingGroups.Member> members = BuildingChoice.findMembers(p, files, groups, plugin.getLogger(), name);
        if (members == null) {
            return;
        }
        boolean hasBaseBlock = BuildingOptions.isBaseBlock(args, 1);
        Material baseBlock = null;
        if (hasBaseBlock && !BuildingOptions.isGround(args[1])) {
            baseBlock = BuildingOptions.readBaseBlock(p, args[1]);
            if (baseBlock == null) {
                return;
            }
        }
        BuildingOptions options = BuildingOptions.read(p, List.of(args).subList(hasBaseBlock ? 2 : 1, args.length), false);
        CuboidRegion region = options == null ? null : RoadTypeEditor.getSelection(p, "Select the area between the roads with WorldEdit first.");
        if (region == null || !cooldown.isReady(p)) {
            return;
        }
        BlockVector3 min = region.getMinimumPoint();
        BlockVector3 max = region.getMaximumPoint();
        String problem = LotPlanner.findProblem(min.x(), min.z(), max.x(), max.z());
        if (problem == null && !BuildingPlacer.isGenerated(p.getWorld(), min, max)) {
            problem = "Part of your selection is in an area that nobody has been to yet. Explore it first, or select a smaller area.";
        }
        if (problem != null) {
            p.sendMessage(ChatColor.RED+problem);
            return;
        }
        BuildingChoice choice = BuildingChoice.load(p, files, plugin.getLogger(), name, members, options.floors());
        if (choice == null) {
            return;
        }
        cooldown.start(p);
        Location location = p.getLocation();
        for (BuildingChoice.Option shuffled : choice.shuffle(random)) {
            BuildingChoice.Option option;
            try {
                option = shuffled.pickFloors(random);
            } catch (WorldEditException e) {
                plugin.getLogger().log(Level.WARNING, "Could not change the floors of "+shuffled.name()+".", e);
                option = shuffled;
            }
            LotPlanner.Request request = createRequest(location, min, max, option.building(), baseBlock, options);
            LotPlanner.Plan plan = LotPlanner.plan(request, plugin.getRoadTypes(), storage);
            BuildingChoice.Option lower = plan.problem() == null ? null : findLower(shuffled, option);
            if (lower != null) {
                option = lower;
                request = createRequest(location, min, max, option.building(), baseBlock, options);
                plan = LotPlanner.plan(request, plugin.getRoadTypes(), storage);
            }
            if (plan.problem() == null) {
                place(p, name, option, options, request, plan);
                return;
            }
            problem = plan.problem();
        }
        p.sendMessage(ChatColor.RED+(choice.options().size() > 1 ? "None of the buildings in this group can be placed here. For example: " : "")+problem);
    }

    private BuildingChoice.Option findLower(BuildingChoice.Option shuffled, BuildingChoice.Option picked) {
        try {
            return shuffled.pickLower(picked);
        } catch (WorldEditException e) {
            plugin.getLogger().log(Level.WARNING, "Could not change the floors of "+shuffled.name()+".", e);
            return null;
        }
    }

    private static LotPlanner.Request createRequest(Location location, BlockVector3 min, BlockVector3 max, BuildingFiles.Building building, Material baseBlock, BuildingOptions options) {
        return new LotPlanner.Request(location.getWorld(), min.x(), min.z(), max.x(), max.z(), location.getBlockX(), RoadBuilder.getStandingHeight(location),
                location.getBlockZ(), building.width(), building.depth(), building.height(), building.groundLayer(), baseBlock, options.distance(), null);
    }

    private void place(Player p, String typedName, BuildingChoice.Option option, BuildingOptions options, LotPlanner.Request request, LotPlanner.Plan plan) {
        BuildingFiles.Building building = option.building();
        String name = option.name();
        //The next time, it can be another building of the group.
        String action = "place "+typedName+" "+request.minX()+" "+request.minZ()+" "+request.maxX()+" "+request.maxZ()+" "+options;
        if (plan.built() > 0 && !confirmations.confirm(p, action)) {
            cooldown.stop(p);
            p.sendMessage(ChatColor.YELLOW+"There are "+plan.built()+" blocks in this area that look like somebody built them. They will be removed. "
                    +"Use the same command again within 30 seconds if that is ok.");
            return;
        }

        BukkitPlayer actor = BukkitAdapter.adapt(p);
        LocalSession session = WorldEdit.getInstance().getSessionManager().get(actor);
        EditSession editSession = session.createEditSession(actor);
        try (editSession) {
            BuildingPlacer.place(editSession, building, plan, plan.ground());
        } catch (MaxChangedBlocksException e) {
            p.sendMessage(ChatColor.RED+"This isn't finished, as you can't change more than "+e.getBlockLimit()+" blocks at once. Use //undo to remove it.");
            return;
        } catch (WorldEditException | RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "Could not place the building "+name+".", e);
            p.sendMessage(ChatColor.RED+"This isn't finished. The console shows what is wrong. Use //undo to remove it.");
            return;
        } finally {
            session.remember(editSession);
        }
        BuildingPlacer.remember(p.getWorld(), storage, option, plan);

        boolean hasNewFloors = option.floors() != null && building.countFloors() > 1;
        String blocks = plan.distance() == 1 ? "1 block" : plan.distance()+" blocks";
        p.sendMessage(ChatColor.GREEN+"Placed "+name+(hasNewFloors ? " with "+option.floors()+" floors" : "")+(plan.road() == null ? "" : plan.distance() == 0 ? " right next to the "+plan.road()+" road" : " "+blocks+" away from the "+plan.road()+" road")
                +". Use //undo to remove it.");
        if (plan.road() == null) {
            p.sendMessage(ChatColor.YELLOW+"There is no road that it could face, so it faces the side of your selection that is closest to you.");
        } else if (request.distance() != null && plan.distance() != request.distance()) {
            p.sendMessage(ChatColor.YELLOW+"There was no space to place it "+request.distance()+(request.distance() == 1 ? " block" : " blocks")+" away from that road.");
        }
        if (hasNewFloors && option.floors() > 2 && !building.hasMiddleFloor()) {
            p.sendMessage(ChatColor.YELLOW+"This building only has a bottom and a top floor, so the top floor was repeated without the roof. For stairs that go all the way up, save one with 3 floors.");
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        String typed = args[args.length-1].toLowerCase(Locale.ROOT);
        String option = args[0].toLowerCase(Locale.ROOT);
        boolean canPlace = sender.hasPermission(PERMISSION);
        boolean canSave = sender.hasPermission(SAVE_PERMISSION);
        List<String> suggestions = new ArrayList<>();
        if (args.length == 1) {
            if (canPlace) {
                suggestions.addAll(BuildingChoice.suggest(files, groups));
            }
            if (canSave) {
                suggestions.addAll(List.of("save", "delete", "group"));
            }
        } else if (option.equals("save") || option.equals("delete")) {
            if (args.length == 2 && option.equals("delete") && canSave) {
                suggestions.addAll(files.getNames());
            }
        } else if (option.equals("group")) {
            if (canSave) {
                suggestions.addAll(suggestGroup(args));
            }
        } else if (canPlace && args.length == 2) {
            suggestions.addAll(BuildingOptions.suggestBaseBlocks(typed));
            suggestions.addAll(BuildingOptions.suggest(List.of(), typed, false));
        } else if (canPlace && args.length <= 4) {
            suggestions.addAll(BuildingOptions.suggest(List.of(args).subList(BuildingOptions.isBaseBlock(args, 1) ? 2 : 1, args.length-1), typed, false));
        }
        return suggestions.stream().filter(suggestion -> suggestion.startsWith(typed)).toList();
    }

    private List<String> suggestGroup(String[] args) {
        if (args.length == 2) {
            return List.of("add", "remove", "list");
        }
        try {
            Map<String, List<BuildingGroups.Member>> all = groups.load();
            if (args.length == 3) {
                return List.copyOf(all.keySet());
            }
            List<String> buildings = all.getOrDefault(args[2].toLowerCase(Locale.ROOT), List.of()).stream().map(BuildingGroups.Member::name).toList();
            List<String> typed = List.of(args).subList(3, args.length-1);
            if (args[1].equalsIgnoreCase("remove")) {
                return buildings.stream().filter(name -> !typed.contains(name)).toList();
            }
            //Buildings that are already in the group can get other floors.
            Stream<String> names = files.getNames().stream();
            if (!typed.isEmpty() && typed.stream().noneMatch(name -> name.startsWith(FLOORS))) {
                names = Stream.concat(names, Stream.of(FLOORS+"3-6", FLOORS+"5-15", FLOORS+"10-30"));
            }
            return names.filter(name -> !typed.contains(name)).toList();
        } catch (IOException | InvalidConfigurationException e) {
            return List.of();
        }
    }
}
