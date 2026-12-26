package mounterisa.cityBuilder.commands;

import mounterisa.cityBuilder.CityBuilder;
import mounterisa.cityBuilder.roads.Road;
import mounterisa.cityBuilder.roads.RoadPlanner;
import mounterisa.cityBuilder.roads.RoadRemover;
import mounterisa.cityBuilder.roads.RoadStorage;
import mounterisa.cityBuilder.roads.RoadType;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.logging.Level;

/**
 * /road <type> <length> [width:] [terrain:] [objects:] [sidewalk:] [fillblock:] [tunnelwalls:] [staysundersurface:]. Builds a road in the direction the player is looking.
 * See RoadOptions for everything after the length.
 * The types are set in config.yml, or with /road create and /road delete.
 */
public class RoadCommand implements TabExecutor {

    private static final String PERMISSION = "citybuilder.road";

    private static final String RELOAD_PERMISSION = "citybuilder.reload";
    private static final String REMOVE_PERMISSION = "citybuilder.removeroad";
    private static final String CLEAR_PERMISSION = "citybuilder.cleardata";

    private final CityBuilder plugin;
    private final RoadStorage storage;
    private final RoadTypeEditor editor;
    private final RoadOptions options;
    private final Cooldown cooldown = new Cooldown(3000);
    private final Confirmations confirmations = new Confirmations();

    public RoadCommand(CityBuilder plugin, RoadStorage storage) {
        this.plugin = plugin;
        this.storage = storage;
        this.editor = new RoadTypeEditor(plugin);
        this.options = new RoadOptions(plugin);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            reload(sender);
            return true;
        }
        if (args.length == 1 && args[0].equalsIgnoreCase("cleardata")) {
            clearData(sender);
            return true;
        }
        if (args.length > 0 && (args[0].equalsIgnoreCase("create") || args[0].equalsIgnoreCase("delete"))) {
            editor.run(sender, args);
            return true;
        }
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Only players can use this command.");
            return true;
        }
        if (args.length == 1 && args[0].equalsIgnoreCase("remove")) {
            remove(p);
            return true;
        }
        if (!p.hasPermission(PERMISSION)) {
            p.sendMessage(ChatColor.RED+"You need the permission "+PERMISSION+" to use this command.");
            return true;
        }
        if (args.length < 2) {
            p.sendMessage(ChatColor.RED+"Usage: /road <type> <length> [width:] [terrain:] [objects:] [sidewalk:] [fillblock:] [tunnelwalls:] [staysundersurface:]");
            p.sendMessage(ChatColor.GRAY+"Use what you need after the length, in any order. For example: /road city 50 terrain:straight fillblock:stone");
            return true;
        }

        RoadType type = options.findType(p, args[0]);
        if (type == null) {
            return true;
        }
        Integer length = options.readLength(p, args[1]);
        RoadOptions.Values values = length == null ? null : options.read(p, type, Arrays.copyOfRange(args, 2, args.length), false);
        if (values != null && cooldown.isReady(p)) {
            Location location = p.getLocation();
            BlockFace direction = getRoadDirection(location.getYaw());
            RoadPlanner.Request request = new RoadPlanner.Request(p.getWorld(), location.getBlockX(), RoadBuilder.getStandingHeight(location), location.getBlockZ(), direction,
                    values.type(), length, values.width(), values.sidewalkWidth(), values.terrainFactor(), values.objectDistance(), values.objects(), values.filling(), values.isFullMap(), values.staysUnder());
            if (isGenerated(request)) {
                RoadBuilder.build(p, storage, RoadPlanner.plan(request, plugin.getRoadTypes(), storage), "Built a "+type.name()+" road that is "+length+" blocks long");
            } else {
                p.sendMessage(ChatColor.RED+"Part of this road is in an area that nobody has been to yet. Explore it first, or make the road shorter.");
            }
            cooldown.start(p);
        }
        return true;
    }

    private void reload(CommandSender sender) {
        if (!sender.hasPermission(RELOAD_PERMISSION)) {
            sender.sendMessage(ChatColor.RED+"You need the permission "+RELOAD_PERMISSION+" to use this command.");
            return;
        }
        List<String> problems = plugin.loadRoadTypes();
        for (String problem : problems) {
            sender.sendMessage(ChatColor.RED+problem);
        }
        sender.sendMessage(ChatColor.GREEN+"You can use these road types: "+String.join(", ", plugin.getRoadTypes().getNames())+".");
    }

    //Removes the road that the player is standing on.
    private void remove(Player p) {
        if (!p.hasPermission(REMOVE_PERMISSION)) {
            p.sendMessage(ChatColor.RED+"You need the permission "+REMOVE_PERMISSION+" to use this command.");
            return;
        }
        Location location = p.getLocation();
        RoadRemover.Plan plan = RoadRemover.plan(p.getWorld(), location.getBlockX(), RoadBuilder.getStandingHeight(location), location.getBlockZ(), plugin.getRoadTypes(), storage);
        if (plan.problem() != null) {
            p.sendMessage(ChatColor.RED+plan.problem());
            return;
        }
        Road road = plan.road();
        int last = road.length()-1;
        int middle = road.width()/2;
        String place = "from "+road.getX(0, middle)+" "+road.getZ(0, middle)+" to "+road.getX(last, middle)+" "+road.getZ(last, middle)+" (x z)";
        if (plugin.getRoadTypes().getSettings().confirmsRemoval() && !confirmations.confirm(p, "remove "+road.type()+" "+road.world()+" "+road.direction()+" "+place)) {
            p.sendMessage(ChatColor.YELLOW+"Are you sure you want to remove this "+road.type()+" road "+place+"? Use the same command again within 30 seconds.");
            if (!plan.isGroundKnown()) {
                p.sendMessage(ChatColor.YELLOW+"The blocks from before it was built weren't saved, so the ground is filled in to match what is next to the road.");
            }
            if (plan.intersections() > 0) {
                p.sendMessage(ChatColor.YELLOW+"This also removes what was added to "+plan.intersections()+(plan.intersections() == 1 ? " intersection" : " intersections")+" with /intersection.");
            }
            return;
        }
        if (RoadBuilder.place(p, plan.changes())) {
            String repaired = plan.repaired() == 0 ? "" : " and repaired "+plan.repaired()+(plan.repaired() == 1 ? " road" : " roads")+" that met it";
            p.sendMessage(ChatColor.GREEN+"Removed the "+road.type()+" road"+repaired+". Use //undo to get it back.");
            if (!plan.isGroundKnown() && !plugin.getRoadTypes().getSettings().confirmsRemoval()) {
                p.sendMessage(ChatColor.YELLOW+"The blocks from before it was built weren't saved, so the ground was filled in to match what is next to the road.");
            }
        }
    }

    //Only forgets where the roads are. The blocks and the road types stay.
    private void clearData(CommandSender sender) {
        if (!sender.hasPermission(CLEAR_PERMISSION)) {
            sender.sendMessage(ChatColor.RED+"You need the permission "+CLEAR_PERMISSION+" to use this command.");
            return;
        }
        try {
            int count = storage.count();
            if (count == 0) {
                sender.sendMessage(ChatColor.RED+"There is no road data to clear.");
                return;
            }
            String roads = count+(count == 1 ? " saved road" : " saved roads");
            if (!confirmations.confirm(sender, "cleardata")) {
                sender.sendMessage(ChatColor.YELLOW+"Are you sure you want to clear the data of "+roads+" in all worlds? This can't be undone. Use the same command again within 30 seconds. "
                        +"The roads and road types stay, but new roads won't make intersections with the roads you have now.");
                return;
            }
            storage.clear();
            plugin.getLogger().info(sender.getName()+" cleared the data of "+roads+".");
            sender.sendMessage(ChatColor.GREEN+"Cleared the data of "+roads+".");
        } catch (SQLException e) {
            plugin.getLogger().log(Level.WARNING, "Could not clear the road data.", e);
            sender.sendMessage(ChatColor.RED+"The road data can't be cleared. The console shows what is wrong.");
        }
    }

    private static final BlockFace[] ROAD_DIRECTIONS = {BlockFace.SOUTH, BlockFace.SOUTH_WEST, BlockFace.WEST, BlockFace.NORTH_WEST,
            BlockFace.NORTH, BlockFace.NORTH_EAST, BlockFace.EAST, BlockFace.SOUTH_EAST};

    //Roads can also be diagonal.
    static BlockFace getRoadDirection(float yaw) {
        return ROAD_DIRECTIONS[Math.floorMod(Math.round(yaw/45), 8)];
    }

    static BlockFace getDirection(float yaw) {
        return switch (Math.floorMod(Math.round(yaw/90), 4)) {
            case 0 -> BlockFace.SOUTH;
            case 1 -> BlockFace.WEST;
            case 2 -> BlockFace.NORTH;
            default -> BlockFace.EAST;
        };
    }

    //Creating new chunks takes too long to do all at once.
    private static boolean isGenerated(RoadPlanner.Request request) {
        World world = request.world();
        BlockFace direction = request.direction();
        boolean isDiagonal = direction.getModX() != 0 && direction.getModZ() != 0;
        double scale = isDiagonal ? Math.sqrt(0.5) : 1;
        //Tunnel walls and streetlights can be next to the road. Diagonal roads can be a bit wider.
        int side = request.width()/2+request.objectDistance()+3;
        int first = -request.objectDistance();
        int last = request.length()+request.objectDistance()+1;
        Set<Long> checked = new HashSet<>();
        //Small enough steps to not miss a chunk that the road only touches at a corner.
        for (int ahead = first; ahead < last+4; ahead += 4) {
            for (int across = -side; across < side+4; across += 4) {
                int along = Math.min(ahead, last);
                int beside = Math.min(across, side);
                int x = request.x()+(int) Math.round((direction.getModX()*along-direction.getModZ()*beside)*scale) >> 4;
                int z = request.z()+(int) Math.round((direction.getModZ()*along+direction.getModX()*beside)*scale) >> 4;
                if (checked.add((long) x << 32 | z & 0xffffffffL) && !world.isChunkGenerated(x, z)) {
                    return false;
                }
            }
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        String typed = args[args.length-1].toLowerCase(Locale.ROOT);
        if (args.length > 1 && (args[0].equalsIgnoreCase("create") || args[0].equalsIgnoreCase("delete"))) {
            List<String> types = args.length == 2 && args[0].equalsIgnoreCase("delete") && sender.hasPermission(RoadTypeEditor.PERMISSION) ? editor.getOwnTypes() : List.of();
            return types.stream().filter(name -> name.startsWith(typed)).toList();
        }
        List<String> suggestions = new ArrayList<>();
        if (args.length == 1) {
            suggestions.addAll(plugin.getRoadTypes().getNames());
            if (sender.hasPermission(RELOAD_PERMISSION)) {
                suggestions.add("reload");
            }
            if (sender.hasPermission(REMOVE_PERMISSION)) {
                suggestions.add("remove");
            }
            if (sender.hasPermission(CLEAR_PERMISSION)) {
                suggestions.add("cleardata");
            }
            if (sender.hasPermission(RoadTypeEditor.PERMISSION)) {
                suggestions.addAll(List.of("create", "delete"));
            }
        } else if (args.length == 2) {
            suggestions.addAll(options.suggestLength());
        } else {
            suggestions.addAll(options.suggest(args[0], Arrays.copyOfRange(args, 2, args.length), typed, false));
        }
        return suggestions.stream().filter(suggestion -> suggestion.startsWith(typed)).toList();
    }
}
