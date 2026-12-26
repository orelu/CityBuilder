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
import mounterisa.cityBuilder.roads.LotPlanner;
import mounterisa.cityBuilder.roads.RoadGrid;
import mounterisa.cityBuilder.roads.RoadPlanner;
import mounterisa.cityBuilder.roads.RoadStorage;
import mounterisa.cityBuilder.roads.RoadType;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.logging.Level;

/**
 * /cityblock <roads along x> <roads along z> <road type> <building> [base block] builds a grid of roads in the player's selection, with buildings between them.
 * After that, everything from RoadOptions and BuildingOptions can be used in any order.
 */
public class CityBlockCommand implements TabExecutor {

    private static final String PERMISSION = "citybuilder.cityblock";
    private static final int REQUIRED = 4;

    private final CityBuilder plugin;
    private final RoadStorage storage;
    private final BuildingFiles files;
    private final BuildingGroups groups;
    private final RoadOptions roadOptions;
    private final Cooldown cooldown = new Cooldown(3000);
    private final Confirmations confirmations = new Confirmations();
    private final Random random = new Random();

    public CityBlockCommand(CityBuilder plugin, RoadStorage storage, BuildingFiles files, BuildingGroups groups) {
        this.plugin = plugin;
        this.storage = storage;
        this.files = files;
        this.groups = groups;
        this.roadOptions = new RoadOptions(plugin);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Only players can use this command.");
            return true;
        }
        if (!p.hasPermission(PERMISSION)) {
            p.sendMessage(ChatColor.RED+"You need the permission "+PERMISSION+" to use this command.");
            return true;
        }
        if (args.length < REQUIRED) {
            p.sendMessage(ChatColor.RED+"Usage: /cityblock <roads along x> <roads along z> <road type> <building or group:name> [base block] [buildings:] [distance:] [floors:] and everything from /grid");
            p.sendMessage(ChatColor.GRAY+"Select an area with WorldEdit first. For example: /cityblock 3 3 city group:houses stone_bricks buildings:4 terrain:softfollow");
            return true;
        }

        boolean hasBaseBlock = BuildingOptions.isBaseBlock(args, REQUIRED);
        int firstOption = hasBaseBlock ? REQUIRED+1 : REQUIRED;
        List<String> forBuildings = new ArrayList<>();
        List<String> forRoads = new ArrayList<>();
        for (String argument : Arrays.copyOfRange(args, firstOption, args.length)) {
            (BuildingOptions.isForCityBlock(argument) ? forBuildings : forRoads).add(argument);
        }
        Integer alongX = RoadOptions.readNumber(p, args[0], GridCommand.ALONG_X);
        Integer alongZ = alongX == null ? null : RoadOptions.readNumber(p, args[1], GridCommand.ALONG_Z);
        RoadType type = alongZ == null ? null : roadOptions.findType(p, args[2]);
        List<BuildingGroups.Member> members = type == null ? null : BuildingChoice.findMembers(p, files, groups, plugin.getLogger(), args[3]);
        if (members == null) {
            return true;
        }
        Material baseBlock = null;
        if (hasBaseBlock && !BuildingOptions.isGround(args[REQUIRED])) {
            baseBlock = BuildingOptions.readBaseBlock(p, args[REQUIRED]);
            if (baseBlock == null) {
                return true;
            }
        }
        BuildingOptions options = BuildingOptions.read(p, forBuildings, true);
        RoadOptions.Values values = options == null ? null : roadOptions.read(p, type, forRoads.toArray(String[]::new), true);
        CuboidRegion region = values == null ? null : RoadTypeEditor.getSelection(p, "Select the area for the city block with WorldEdit first.");
        if (region == null || !cooldown.isReady(p)) {
            return true;
        }
        BlockVector3 min = region.getMinimumPoint();
        BlockVector3 max = region.getMaximumPoint();
        RoadGrid.Request grid = new RoadGrid.Request(p.getWorld(), min.x(), min.z(), max.x(), max.z(), RoadBuilder.getStandingHeight(p.getLocation()), alongX, alongZ, values.type(),
                values.width(), values.sidewalkWidth(), values.terrainFactor(), values.objectDistance(), values.objects(), values.filling(), values.isFullMap());
        String problem = LotPlanner.findProblem(min.x(), min.z(), max.x(), max.z());
        if (problem == null) {
            problem = RoadGrid.findProblem(grid, plugin.getRoadTypes());
        }
        if (problem == null && !BuildingPlacer.isGenerated(p.getWorld(), min, max)) {
            problem = "Part of your selection is in an area that nobody has been to yet. Explore it first, or select a smaller area.";
        }
        if (problem != null) {
            p.sendMessage(ChatColor.RED+problem);
            return true;
        }
        BuildingChoice choice = BuildingChoice.load(p, files, plugin.getLogger(), args[3], members, options.floors());
        if (choice != null) {
            build(p, grid, choice, options, baseBlock, String.join(" ", args));
        }
        return true;
    }

    private void build(Player p, RoadGrid.Request grid, BuildingChoice choice, BuildingOptions options, Material baseBlock, String typed) {
        String problem = BuildingPlacer.findSpaceProblem(grid, plugin.getRoadTypes(), choice);
        if (problem != null) {
            p.sendMessage(ChatColor.RED+problem);
            return;
        }
        int built = LotPlanner.countBuilt(grid.world(), grid.minX(), grid.minZ(), grid.maxX(), grid.maxZ(), plugin.getRoadTypes());
        if (built > 0 && !confirmations.confirm(p, typed+" "+grid.minX()+" "+grid.minZ()+" "+grid.maxX()+" "+grid.maxZ())) {
            p.sendMessage(ChatColor.YELLOW+"There are "+built+" blocks in this area that look like somebody built them. Most of them will be removed. "
                    +"Use the same command again within 30 seconds if that is ok.");
            return;
        }
        cooldown.start(p);
        RoadPlanner.Plan roads = RoadGrid.plan(grid, plugin.getRoadTypes(), storage);
        if (roads.problem() != null) {
            p.sendMessage(ChatColor.RED+roads.problem());
            return;
        }

        BukkitPlayer actor = BukkitAdapter.adapt(p);
        LocalSession session = WorldEdit.getInstance().getSessionManager().get(actor);
        EditSession editSession = session.createEditSession(actor);
        BuildingPlacer.Result result;
        try (editSession) {
            result = BuildingPlacer.placeCityBlock(editSession, grid, roads, plugin.getRoadTypes(), storage, choice, options, baseBlock, random);
        } catch (MaxChangedBlocksException e) {
            p.sendMessage(ChatColor.RED+"This isn't finished, as you can't change more than "+e.getBlockLimit()+" blocks at once. Use //undo to remove it.");
            return;
        } catch (WorldEditException | RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "Could not finish a city block.", e);
            p.sendMessage(ChatColor.RED+"This isn't finished. The console shows what is wrong. Use //undo to remove it.");
            return;
        } finally {
            session.remember(editSession);
        }

        p.sendMessage(ChatColor.GREEN+"Built a grid of "+grid.type().name()+" roads with "+describe(result.buildings(), "building")+" in "+describe(result.blocks(), "block")
                +". Use //undo to remove everything.");
        if (result.isStopped()) {
            p.sendMessage(ChatColor.YELLOW+"There are fewer buildings than possible, as more would be too much at once.");
        } else if (result.empty() > 0) {
            p.sendMessage(ChatColor.YELLOW+"No building fit into "+describe(result.empty(), "block")+", so only the ground was covered there.");
        }
    }

    private static String describe(int count, String name) {
        return count+" "+name+(count == 1 ? "" : "s");
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        String typed = args[args.length-1].toLowerCase(Locale.ROOT);
        List<String> suggestions = new ArrayList<>();
        if (!sender.hasPermission(PERMISSION)) {
            return suggestions;
        }
        if (args.length <= 2) {
            suggestions.addAll(GridCommand.SUGGESTIONS);
        } else if (args.length == 3) {
            suggestions.addAll(plugin.getRoadTypes().getNames());
        } else if (args.length == 4) {
            suggestions.addAll(BuildingChoice.suggest(files, groups));
        } else {
            if (args.length == REQUIRED+1) {
                suggestions.addAll(BuildingOptions.suggestBaseBlocks(typed));
            }
            int firstOption = args.length > REQUIRED+1 && BuildingOptions.isBaseBlock(args, REQUIRED) ? REQUIRED+1 : REQUIRED;
            List<String> used = List.of(args).subList(firstOption, args.length-1);
            suggestions.addAll(BuildingOptions.suggest(used, typed, true));
            List<String> forRoads = new ArrayList<>(used.stream().filter(argument -> !BuildingOptions.isForCityBlock(argument)).toList());
            forRoads.add(typed);
            suggestions.addAll(roadOptions.suggest(args[2], forRoads.toArray(String[]::new), typed, true));
        }
        return suggestions.stream().filter(suggestion -> suggestion.startsWith(typed)).toList();
    }
}
