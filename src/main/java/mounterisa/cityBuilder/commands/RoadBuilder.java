package mounterisa.cityBuilder.commands;

import com.sk89q.worldedit.EditSession;
import com.sk89q.worldedit.LocalSession;
import com.sk89q.worldedit.MaxChangedBlocksException;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.bukkit.BukkitPlayer;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.world.block.BlockState;
import mounterisa.cityBuilder.roads.RoadBlocks;
import mounterisa.cityBuilder.roads.RoadPlanner;
import mounterisa.cityBuilder.roads.RoadStorage;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Slab;
import org.bukkit.entity.Player;
import org.bukkit.util.BlockVector;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Builds a finished plan with WorldEdit. */
final class RoadBuilder {

    private RoadBuilder() {
    }

    //The height of the block that the player is standing on.
    static int getStandingHeight(Location location) {
        Block feet = location.getBlock();
        Material material = feet.getType();
        boolean isThin = material == Material.SNOW || material.name().endsWith("_CARPET") || feet.getBlockData() instanceof Slab slab && slab.getType() == Slab.Type.BOTTOM;
        //Raised sidewalks, carpets and snow are on top of the road or the ground.
        if (isThin && feet.getRelative(BlockFace.DOWN).getType().isSolid()) {
            return feet.getY()-1;
        }
        return (int) Math.ceil(location.getY())-1;
    }

    //What was built is the start of the message.
    static void build(Player p, RoadStorage storage, RoadPlanner.Plan plan, String built) {
        if (plan.problem() != null) {
            p.sendMessage(ChatColor.RED+plan.problem());
            return;
        }

        List<RoadBlocks> replaced = RoadStorage.readReplacedBlocks(p.getWorld(), plan);
        if (!place(p, plan.changes())) {
            return;
        }
        storage.add(plan.roads(), replaced);
        String intersections = plan.intersections() == 0 ? "" : " with "+plan.intersections()+(plan.intersections() == 1 ? " intersection" : " intersections");
        p.sendMessage(ChatColor.GREEN+built+intersections+". Use //undo to remove it.");
    }

    //Returns false after telling the player if this isn't finished.
    static boolean place(Player p, Map<BlockVector, BlockData> changes) {
        BukkitPlayer actor = BukkitAdapter.adapt(p);
        LocalSession session = WorldEdit.getInstance().getSessionManager().get(actor);
        //This also applies the player's WorldEdit limits.
        Map<BlockVector3, BlockState> blocks = new LinkedHashMap<>();
        changes.forEach((position, data) ->
                blocks.put(BlockVector3.at(position.getBlockX(), position.getBlockY(), position.getBlockZ()), BukkitAdapter.adapt(data)));
        try {
            placeBlocks(session, session.createEditSession(actor), blocks);
        } catch (MaxChangedBlocksException e) {
            p.sendMessage(ChatColor.RED+"This isn't finished, as you can't change more than "+e.getBlockLimit()+" blocks at once. Use //undo to remove it.");
            return false;
        }
        return true;
    }

    //Everything is one step for //undo, even if the road isn't finished.
    static void placeBlocks(LocalSession session, EditSession editSession, Map<BlockVector3, BlockState> blocks) throws MaxChangedBlocksException {
        try (editSession) {
            for (Map.Entry<BlockVector3, BlockState> block : blocks.entrySet()) {
                editSession.setBlock(block.getKey(), block.getValue());
            }
        } finally {
            session.remember(editSession);
        }
    }
}
