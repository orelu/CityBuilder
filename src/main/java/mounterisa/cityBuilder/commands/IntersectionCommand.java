package mounterisa.cityBuilder.commands;

import com.sk89q.worldedit.regions.CuboidRegion;
import mounterisa.cityBuilder.CityBuilder;
import mounterisa.cityBuilder.roads.IntersectionPattern;
import mounterisa.cityBuilder.roads.IntersectionPlanner;
import mounterisa.cityBuilder.roads.IntersectionType;
import mounterisa.cityBuilder.roads.RoadConfig;
import mounterisa.cityBuilder.roads.RoadScanner;
import mounterisa.cityBuilder.roads.RoadStorage;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.block.BlockFace;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.entity.Player;
import org.bukkit.util.BlockVector;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.logging.Level;
import java.util.stream.Stream;

/**
 * /intersection <type> adds crosswalks, traffic lights and so on to the closest intersection, and /intersection remove removes them again.
 * The types are set in config.yml, or with /intersection create and /intersection delete.
 */
public class IntersectionCommand implements TabExecutor {

    private static final String PERMISSION = "citybuilder.intersection";
    private static final String TYPES_PERMISSION = "citybuilder.intersectiontypes";

    private final CityBuilder plugin;
    private final RoadStorage storage;
    private final Cooldown cooldown = new Cooldown(1000);
    private final Confirmations confirmations = new Confirmations();

    public IntersectionCommand(CityBuilder plugin, RoadStorage storage) {
        this.plugin = plugin;
        this.storage = storage;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String option = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        boolean isEditing = option.equals("create") || option.equals("delete");
        String permission = isEditing ? TYPES_PERMISSION : PERMISSION;
        if (!sender.hasPermission(permission)) {
            sender.sendMessage(ChatColor.RED+"You need the permission "+permission+" to use this command.");
            return true;
        }
        if (args.length != (isEditing ? 2 : 1)) {
            sender.sendMessage(ChatColor.RED+(isEditing ? "Usage: /intersection "+option+" <name>. The name can't have spaces." : "Usage: /intersection <type>, or /intersection remove"));
            return true;
        }
        try {
            if (option.equals("delete")) {
                delete(sender, args[1].toLowerCase(Locale.ROOT));
            } else if (!(sender instanceof Player p)) {
                sender.sendMessage("Only players can use this command.");
            } else if (option.equals("create")) {
                create(p, args[1].toLowerCase(Locale.ROOT));
            } else {
                build(p, option);
            }
        } catch (IOException | InvalidConfigurationException e) {
            plugin.getLogger().log(Level.WARNING, "Could not change config.yml.", e);
            sender.sendMessage(ChatColor.RED+"config.yml can't be read or saved, so nothing was changed. The console shows what is wrong.");
        }
        return true;
    }

    private void build(Player p, String name) {
        boolean isRemoving = name.equals("remove");
        IntersectionType type = plugin.getRoadTypes().getIntersection(name);
        if (type == null && !isRemoving) {
            p.sendMessage(ChatColor.RED+"'"+name+"' isn't an intersection type. You can use: "+String.join(", ", plugin.getRoadTypes().getIntersectionNames())+".");
            return;
        }
        if (!cooldown.isReady(p)) {
            return;
        }
        cooldown.start(p);

        Location location = p.getLocation();
        int height = RoadBuilder.getStandingHeight(location);
        IntersectionPlanner.Plan plan = isRemoving ? IntersectionPlanner.planRemoval(p.getWorld(), location.getBlockX(), height, location.getBlockZ(), storage)
                : IntersectionPlanner.plan(p.getWorld(), location.getBlockX(), height, location.getBlockZ(), RoadCommand.getDirection(location.getYaw()), type,
                plugin.getRoadTypes(), storage);
        if (plan.problem() != null) {
            p.sendMessage(ChatColor.RED+plan.problem());
            return;
        }
        if (plan.changes().isEmpty()) {
            p.sendMessage(ChatColor.YELLOW+"This intersection already looks like this.");
            return;
        }
        if (!RoadBuilder.place(p, plan.changes())) {
            return;
        }
        if (isRemoving) {
            p.sendMessage(ChatColor.GREEN+"Removed "+plan.saved().type()+" from this intersection. Use //undo to get it back.");
            return;
        }
        storage.addIntersection(plan.saved());
        p.sendMessage(ChatColor.GREEN+"Added "+name+" to this intersection. Use //undo or /intersection remove to remove it.");
        plan.notes().forEach(note -> p.sendMessage(ChatColor.YELLOW+note));
    }

    private void create(Player p, String name) throws IOException, InvalidConfigurationException {
        if (!name.matches("[a-z0-9_-]{1,32}") || RoadConfig.RESERVED_INTERSECTIONS.contains(name)) {
            p.sendMessage(ChatColor.RED+"This name can't be used. Names can have up to 32 letters, numbers, _ and -.");
            return;
        }
        CuboidRegion region = RoadTypeEditor.getSelection(p, "Select an intersection with WorldEdit first, with a part of every road that meets there.");
        if (region != null && cooldown.isReady(p)) {
            cooldown.start(p);
            create(p, name, RoadTypeEditor.toVector(region.getMinimumPoint()), RoadTypeEditor.toVector(region.getMaximumPoint()));
        }
    }

    void create(Player p, String name, BlockVector min, BlockVector max) throws IOException, InvalidConfigurationException {
        BlockFace direction = RoadCommand.getDirection(p.getLocation().getYaw());
        RoadScanner.IntersectionResult result = RoadScanner.scanIntersection(p.getWorld(), min, max, direction, plugin.getRoadTypes(), storage);
        if (result.problem() != null) {
            p.sendMessage(ChatColor.RED+result.problem());
            return;
        }
        IntersectionPattern pattern = result.pattern();
        if (RoadConfig.countLetters(pattern.blocks()) > RoadConfig.MAX_LETTERS) {
            p.sendMessage(ChatColor.RED+"This intersection has too many different blocks. Select a smaller area, or leave out what is on it.");
            return;
        }
        if (!plugin.getRoadConfig().addIntersection(name, pattern)) {
            p.sendMessage(ChatColor.RED+"There already is an intersection type called "+name+" in config.yml. Use another name, or delete it with /intersection delete "+name+".");
            return;
        }
        plugin.loadRoadTypes();
        plugin.getLogger().info(p.getName()+" created the intersection type "+name+".");
        p.sendMessage(ChatColor.GREEN+"Created the intersection type "+name+", for "+pattern.sides().size()+" roads that meet, "+pattern.roadWidth()+" and "
                +pattern.otherRoadWidth()+" wide. Use /intersection "+name+" at another intersection like this one.");
        result.notes().forEach(note -> p.sendMessage(ChatColor.YELLOW+note));
    }

    private void delete(CommandSender sender, String name) throws IOException, InvalidConfigurationException {
        if (plugin.getRoadConfig().isBaseIntersection(name)) {
            sender.sendMessage(ChatColor.RED+name+" comes with the plugin and can't be deleted.");
            return;
        }
        if (!plugin.getRoadConfig().containsIntersection(name)) {
            sender.sendMessage(ChatColor.RED+"'"+name+"' isn't an intersection type.");
            return;
        }
        if (!confirmations.confirm(sender, name)) {
            sender.sendMessage(ChatColor.YELLOW+"Are you sure you want to delete the intersection type "+name+"? Use the same command again within 30 seconds. "
                    +"Intersections that already use it stay.");
            return;
        }
        plugin.getRoadConfig().deleteIntersection(name);
        plugin.loadRoadTypes();
        plugin.getLogger().info(sender.getName()+" deleted the intersection type "+name+".");
        sender.sendMessage(ChatColor.GREEN+"Deleted the intersection type "+name+".");
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        List<String> suggestions = new ArrayList<>();
        if (args.length == 1) {
            if (sender.hasPermission(PERMISSION)) {
                suggestions.addAll(plugin.getRoadTypes().getIntersectionNames());
                suggestions.add("remove");
            }
            if (sender.hasPermission(TYPES_PERMISSION)) {
                suggestions.addAll(List.of("create", "delete"));
            }
        } else if (args.length == 2 && args[0].equalsIgnoreCase("delete") && sender.hasPermission(TYPES_PERMISSION)) {
            Stream.concat(plugin.getRoadTypes().getIntersectionNames().stream(), plugin.getRoadTypes().getBrokenIntersectionNames().stream())
                    .filter(name -> !plugin.getRoadConfig().isBaseIntersection(name)).forEach(suggestions::add);
        }
        String typed = args[args.length-1].toLowerCase(Locale.ROOT);
        return suggestions.stream().filter(suggestion -> suggestion.startsWith(typed)).toList();
    }
}
