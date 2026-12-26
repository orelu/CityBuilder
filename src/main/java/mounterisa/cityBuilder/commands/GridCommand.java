package mounterisa.cityBuilder.commands;

import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.regions.CuboidRegion;
import mounterisa.cityBuilder.CityBuilder;
import mounterisa.cityBuilder.roads.ObjectKind;
import mounterisa.cityBuilder.roads.RoadGrid;
import mounterisa.cityBuilder.roads.RoadStorage;
import mounterisa.cityBuilder.roads.RoadType;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * /grid <roads along x> <roads along z> <type> [width:] [terrain:] [objects:] [sidewalk:] [fillblock:] [tunnelwalls:]. Builds a grid of roads in the player's selection.
 * See RoadOptions for everything after the type.
 */
public class GridCommand implements TabExecutor {

    private static final String PERMISSION = "citybuilder.grid";
    static final List<String> SUGGESTIONS = List.of("2", "3", "4", "5");
    static final RoadOptions.NumberArgument ALONG_X = new RoadOptions.NumberArgument("x", "number of roads along x", 1, RoadGrid.MAX_ROADS, SUGGESTIONS);
    static final RoadOptions.NumberArgument ALONG_Z = new RoadOptions.NumberArgument("z", "number of roads along z", 1, RoadGrid.MAX_ROADS, SUGGESTIONS);

    private final CityBuilder plugin;
    private final RoadStorage storage;
    private final RoadOptions options;
    private final Cooldown cooldown = new Cooldown(3000);

    public GridCommand(CityBuilder plugin, RoadStorage storage) {
        this.plugin = plugin;
        this.storage = storage;
        this.options = new RoadOptions(plugin);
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
        if (args.length < 3) {
            p.sendMessage(ChatColor.RED+"Usage: /grid <roads along x> <roads along z> <type> [width:] [terrain:] [objects:] [sidewalk:] [fillblock:] [tunnelwalls:]");
            p.sendMessage(ChatColor.GRAY+"Select an area with WorldEdit first. For example: /grid 3 4 city terrain:softfollow objects:alltrees");
            return true;
        }

        Integer alongX = RoadOptions.readNumber(p, args[0], ALONG_X);
        Integer alongZ = alongX == null ? null : RoadOptions.readNumber(p, args[1], ALONG_Z);
        RoadType type = alongZ == null ? null : options.findType(p, args[2]);
        RoadOptions.Values values = type == null ? null : options.read(p, type, Arrays.copyOfRange(args, 3, args.length), true);
        CuboidRegion region = values == null ? null : RoadTypeEditor.getSelection(p, "Select the area for the grid with WorldEdit first.");
        if (region != null && cooldown.isReady(p)) {
            BlockVector3 min = region.getMinimumPoint();
            BlockVector3 max = region.getMaximumPoint();
            build(p, new RoadGrid.Request(p.getWorld(), min.x(), min.z(), max.x(), max.z(), RoadBuilder.getStandingHeight(p.getLocation()), alongX, alongZ, values.type(),
                    values.width(), values.sidewalkWidth(), values.terrainFactor(), values.objectDistance(), values.objects(), values.filling(), values.isFullMap()));
            cooldown.start(p);
        }
        return true;
    }

    void build(Player p, RoadGrid.Request request) {
        //This is checked first, as the selection can be huge.
        String problem = RoadGrid.findProblem(request, plugin.getRoadTypes());
        if (problem != null) {
            p.sendMessage(ChatColor.RED+problem);
            return;
        }
        //Trees can reach a bit further than the selection.
        int side = request.objects().isEmpty() ? request.objectDistance()+1 : 16;
        for (int x = request.minX()-side >> 4; x <= request.maxX()+side >> 4; x++) {
            for (int z = request.minZ()-side >> 4; z <= request.maxZ()+side >> 4; z++) {
                if (!request.world().isChunkGenerated(x, z)) {
                    p.sendMessage(ChatColor.RED+"Part of your selection is in an area that nobody has been to yet. Explore it first, or select a smaller area.");
                    return;
                }
            }
        }
        RoadBuilder.build(p, storage, RoadGrid.plan(request, plugin.getRoadTypes(), storage), (request.objects().isEmpty() ? "Built" : "Cleared all "+ObjectKind.describe(request.objects())+" and built")+" a grid with "+request.roadsAlongX()+" "+request.type().name()
                +(request.roadsAlongX() == 1 ? " road" : " roads")+" along x and "+request.roadsAlongZ()+" along z,");
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        String typed = args[args.length-1].toLowerCase(Locale.ROOT);
        List<String> suggestions;
        if (args.length < 3) {
            suggestions = SUGGESTIONS;
        } else if (args.length == 3) {
            suggestions = plugin.getRoadTypes().getNames();
        } else {
            suggestions = options.suggest(args[2], Arrays.copyOfRange(args, 3, args.length), typed, true);
        }
        return suggestions.stream().filter(suggestion -> suggestion.startsWith(typed)).toList();
    }
}
