package mounterisa.cityBuilder.commands;

import com.sk89q.worldedit.EditSession;
import com.sk89q.worldedit.IncompleteRegionException;
import com.sk89q.worldedit.LocalSession;
import com.sk89q.worldedit.MaxChangedBlocksException;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.bukkit.BukkitPlayer;
import com.sk89q.worldedit.function.mask.BlockTypeMask;
import com.sk89q.worldedit.regions.Region;
import com.sk89q.worldedit.world.block.BlockType;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** /clearforest [types]. Replaces trees and plants inside of the player's WorldEdit selection with air. */
public class ClearForestCommand implements TabExecutor {

    private static final String PERMISSION = "citybuilder.clearforest";

    //Blocks are written as names, as older Minecraft versions don't have all of them.
    private static final Map<String, List<String>> TYPES = new LinkedHashMap<>();

    static {
        TYPES.put("oak_wood", List.of("oak_log", "oak_leaves"));
        TYPES.put("spruce_wood", List.of("spruce_log", "spruce_leaves"));
        TYPES.put("birch_wood", List.of("birch_log", "birch_leaves"));
        TYPES.put("jungle_wood", List.of("jungle_log", "jungle_leaves"));
        TYPES.put("acacia_wood", List.of("acacia_log", "acacia_leaves"));
        TYPES.put("dark_oak_wood", List.of("dark_oak_log", "dark_oak_leaves"));
        TYPES.put("mangrove_wood", List.of("mangrove_log", "mangrove_leaves", "mangrove_roots", "muddy_mangrove_roots"));
        TYPES.put("cherry_wood", List.of("cherry_log", "cherry_leaves"));
        TYPES.put("pale_oak_wood", List.of("pale_oak_log", "pale_oak_leaves", "pale_hanging_moss"));
        TYPES.put("poplar_wood", List.of("poplar_log", "red_poplar_leaves", "orange_poplar_leaves", "yellow_poplar_leaves"));
        TYPES.put("crimson_wood", List.of("crimson_stem", "crimson_hyphae", "nether_wart_block"));
        TYPES.put("warped_wood", List.of("warped_stem", "warped_hyphae", "warped_wart_block"));
        TYPES.put("bamboo_wood", List.of("bamboo"));
        TYPES.put("azalea_wood", List.of("azalea", "flowering_azalea", "azalea_leaves", "flowering_azalea_leaves"));
        TYPES.put("vines", List.of("vine", "weeping_vines", "twisting_vines", "cave_vines", "weeping_vines_plant", "twisting_vines_plant", "cave_vines_plant"));
        TYPES.put("snow", List.of("snow"));
        TYPES.put("mushrooms", List.of("red_mushroom_block", "brown_mushroom_block", "mushroom_stem"));
        TYPES.put("flora", List.of(
                "allium", "azure_bluet", "blue_orchid", "cornflower", "dandelion", "lilac", "lily_of_the_valley", "orange_tulip",
                "oxeye_daisy", "peony", "pink_tulip", "poppy", "red_tulip", "rose_bush", "sunflower", "white_tulip", "wither_rose",
                "brown_mushroom", "red_mushroom", "fern", "short_grass", "large_fern", "lily_pad", "tall_grass", "crimson_roots",
                "crimson_fungus", "warped_roots", "warped_fungus", "pink_petals", "torchflower", "torchflower_crop", "pitcher_crop",
                "pitcher_plant", "open_eyeblossom", "closed_eyeblossom", "wildflowers", "leaf_litter", "bush", "firefly_bush",
                "short_dry_grass", "tall_dry_grass", "cactus_flower", "red_shrub"));
    }

    private final Cooldown cooldown = new Cooldown(3000);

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

        Set<String> types = new LinkedHashSet<>();
        for (String arg : args) {
            String type = arg.toLowerCase(Locale.ROOT);
            if (!TYPES.containsKey(type)) {
                p.sendMessage(ChatColor.RED+"'"+arg+"' isn't a type. You can use: "+String.join(", ", TYPES.keySet())+".");
                return true;
            }
            types.add(type);
        }
        if (types.isEmpty()) {
            //Everything except for flora is cleared by default.
            types.addAll(TYPES.keySet());
            types.remove("flora");
        }

        if (cooldown.isReady(p)) {
            clearForest(p, types);
            cooldown.start(p);
        }
        return true;
    }

    private void clearForest(Player p, Set<String> types) {
        List<BlockType> blocks = new ArrayList<>();
        for (String type : types) {
            for (String name : TYPES.get(type)) {
                BlockType block = BlockType.REGISTRY.get("minecraft:"+name);
                if (block != null) {
                    blocks.add(block);
                }
            }
        }
        if (blocks.isEmpty()) {
            p.sendMessage(ChatColor.RED+"The blocks of this type don't exist in this version of Minecraft.");
            return;
        }

        BukkitPlayer actor = BukkitAdapter.adapt(p);
        LocalSession session = WorldEdit.getInstance().getSessionManager().get(actor);
        Region region;
        try {
            region = session.getSelection(actor.getWorld());
        } catch (IncompleteRegionException e) {
            p.sendMessage(ChatColor.RED+"You must make a WorldEdit selection first.");
            return;
        }

        //This also applies the player's WorldEdit limits.
        EditSession editSession = session.createEditSession(actor);
        try (editSession) {
            BlockType air = BlockType.REGISTRY.get("minecraft:air");
            int affected = editSession.replaceBlocks(region, new BlockTypeMask(editSession, blocks), air.getDefaultState());
            p.sendMessage(ChatColor.LIGHT_PURPLE+"Cleared "+affected+" blocks.");
        } catch (MaxChangedBlocksException e) {
            p.sendMessage(ChatColor.RED+"Stopped, as you can't change more than "+e.getBlockLimit()+" blocks at once.");
        } finally {
            //Lets the player use //undo, even if it was stopped halfway.
            session.remember(editSession);
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        String typed = args[args.length-1].toLowerCase(Locale.ROOT);
        List<String> used = Arrays.asList(args).subList(0, args.length-1);
        return TYPES.keySet().stream().filter(type -> type.startsWith(typed) && !used.contains(type)).toList();
    }
}
