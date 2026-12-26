package mounterisa.cityBuilder.commands;

import com.sk89q.worldedit.IncompleteRegionException;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.regions.CuboidRegion;
import com.sk89q.worldedit.regions.Region;
import mounterisa.cityBuilder.CityBuilder;
import mounterisa.cityBuilder.roads.RoadConfig;
import mounterisa.cityBuilder.roads.RoadScanner;
import mounterisa.cityBuilder.roads.RoadType;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.entity.Player;
import org.bukkit.util.BlockVector;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.logging.Level;
import java.util.stream.Stream;

/** /road create <name> makes a road type out of the player's selection, and /road delete <name> deletes one. */
class RoadTypeEditor {

    static final String PERMISSION = "citybuilder.roadtypes";
    static final List<String> RESERVED_NAMES = List.of("create", "delete", "reload", "cleardata", "remove");

    //Looking further up or down than this counts as facing up or down.
    private static final int MAX_PITCH = 60;

    private final CityBuilder plugin;
    private final Confirmations confirmations = new Confirmations();
    private final Cooldown cooldown = new Cooldown(3000);

    RoadTypeEditor(CityBuilder plugin) {
        this.plugin = plugin;
    }

    void run(CommandSender sender, String[] args) {
        if (!sender.hasPermission(PERMISSION)) {
            sender.sendMessage(ChatColor.RED+"You need the permission "+PERMISSION+" to use this command.");
            return;
        }
        if (args.length != 2) {
            sender.sendMessage(ChatColor.RED+"Usage: /road "+args[0].toLowerCase(Locale.ROOT)+" <name>. The name can't have spaces.");
            return;
        }
        String name = args[1].toLowerCase(Locale.ROOT);
        try {
            if (args[0].equalsIgnoreCase("delete")) {
                delete(sender, name);
            } else if (sender instanceof Player p) {
                create(p, name);
            } else {
                sender.sendMessage("Only players can use this command.");
            }
        } catch (IOException | InvalidConfigurationException e) {
            plugin.getLogger().log(Level.WARNING, "Could not change config.yml.", e);
            sender.sendMessage(ChatColor.RED+"config.yml can't be read or saved, so nothing was changed. The console shows what is wrong.");
        }
    }

    private void create(Player p, String name) throws IOException, InvalidConfigurationException {
        if (!name.matches("[a-z0-9_-]{1,32}") || RESERVED_NAMES.contains(name)) {
            p.sendMessage(ChatColor.RED+"This name can't be used. Names can have up to 32 letters, numbers, _ and -.");
            return;
        }
        if (Math.abs(p.getLocation().getPitch()) > MAX_PITCH) {
            p.sendMessage(ChatColor.RED+"You are looking too far "+(p.getLocation().getPitch() > 0 ? "down" : "up")+". Look along the road.");
            return;
        }
        CuboidRegion region = getSelection(p, "Select a part of a road with WorldEdit first.");
        if (region == null) {
            return;
        }
        if (cooldown.isReady(p)) {
            cooldown.start(p);
            create(p, name, toVector(region.getMinimumPoint()), toVector(region.getMaximumPoint()));
        }
    }

    //Returns null after telling the player what is wrong.
    static CuboidRegion getSelection(Player p, String hint) {
        try {
            Region region = WorldEdit.getInstance().getSessionManager().get(BukkitAdapter.adapt(p)).getSelection(BukkitAdapter.adapt(p.getWorld()));
            if (region instanceof CuboidRegion cuboid) {
                return cuboid;
            }
            p.sendMessage(ChatColor.RED+"Your selection must be a box. Use //sel cuboid and select it again.");
        } catch (IncompleteRegionException e) {
            p.sendMessage(ChatColor.RED+hint);
        }
        return null;
    }

    static BlockVector3 toVector3(BlockVector position) {
        return BlockVector3.at(position.getBlockX(), position.getBlockY(), position.getBlockZ());
    }

    static BlockVector toVector(BlockVector3 position) {
        return new BlockVector(position.x(), position.y(), position.z());
    }

    void create(Player p, String name, BlockVector min, BlockVector max) throws IOException, InvalidConfigurationException {
        RoadScanner.Result result = RoadScanner.scan(p.getWorld(), min, max, RoadCommand.getDirection(p.getLocation().getYaw()), name,
                plugin.getRoadTypes().getLimits());
        if (result.problem() != null) {
            p.sendMessage(ChatColor.RED+result.problem());
            return;
        }
        RoadType type = result.type();
        if (type.pattern() != null && RoadConfig.countLetters(type.pattern()) > RoadConfig.MAX_LETTERS) {
            p.sendMessage(ChatColor.RED+"This road has too many different blocks. Select a shorter part of it, or leave out what is on it.");
            return;
        }
        if (!plugin.getRoadConfig().add(type)) {
            p.sendMessage(ChatColor.RED+"There already is a road type called "+name+" in config.yml. Use another name, or delete it with /road delete "+name+".");
            return;
        }
        plugin.loadRoadTypes();
        plugin.getLogger().info(p.getName()+" created the road type "+name+".");

        p.sendMessage(ChatColor.GREEN+"Created the road type "+name+". It is "+type.width()+" wide"
                +(type.pattern() == null || type.pattern().length() == 1 ? "" : " and repeats every "+type.pattern().length()+" blocks")
                +". Use /road "+name+" <length> to build it.");
        result.notes().forEach(note -> p.sendMessage(ChatColor.YELLOW+note));
    }

    private void delete(CommandSender sender, String name) throws IOException, InvalidConfigurationException {
        if (plugin.getRoadConfig().isBaseType(name)) {
            sender.sendMessage(ChatColor.RED+name+" comes with the plugin and can't be deleted.");
            return;
        }
        //Types with a mistake can be deleted too.
        if (plugin.getRoadTypes().get(name) == null && !plugin.getRoadConfig().contains(name)) {
            sender.sendMessage(ChatColor.RED+"'"+name+"' isn't a road type.");
            return;
        }
        if (!confirmations.confirm(sender, name)) {
            sender.sendMessage(ChatColor.YELLOW+"Are you sure you want to delete the road type "+name+"? Use the same command again within 30 seconds. "
                    +"Roads that were built with it stay, but new roads won't make intersections with them.");
            return;
        }
        if (!plugin.getRoadConfig().delete(name)) {
            sender.sendMessage(ChatColor.RED+name+" isn't in config.yml anymore.");
            return;
        }
        plugin.loadRoadTypes();
        plugin.getLogger().info(sender.getName()+" deleted the road type "+name+".");
        sender.sendMessage(ChatColor.GREEN+"Deleted the road type "+name+".");
    }

    //The types that can be deleted.
    List<String> getOwnTypes() {
        return Stream.concat(plugin.getRoadTypes().getNames().stream(), plugin.getRoadTypes().getBrokenNames().stream()).filter(name -> !plugin.getRoadConfig().isBaseType(name)).toList();
    }
}
