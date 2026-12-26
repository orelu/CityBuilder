package mounterisa.cityBuilder.roads;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.util.BlockVector;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** What was added to an intersection. The blocks from before are kept, so that it can be removed or replaced later. */
public record SavedIntersection(String world, int x, int y, int z, String type, List<Change> changes) {

    record Change(BlockVector position, BlockData before, BlockData after) {

        //Fences and bars can connect to something else later. If the block only changed its state, that has to be the same.
        boolean isStillThere(World world) {
            BlockData current = world.getBlockAt(position.getBlockX(), position.getBlockY(), position.getBlockZ()).getBlockData();
            return before.getMaterial() == after.getMaterial() ? current.equals(after) : current.getMaterial() == after.getMaterial();
        }
    }

    int getDistance(int otherX, int otherZ) {
        return Math.max(Math.abs(x-otherX), Math.abs(z-otherZ));
    }

    //It can be undone, or replaced by something else.
    boolean isStillThere(World world) {
        return changes.stream().filter(change -> change.isStillThere(world)).count()*2 > changes.size();
    }

    //Blocks that somebody changed since then stay. If something is already in the map, that is newer.
    void restore(World world, Map<BlockVector, BlockData> restored) {
        for (Change change : changes) {
            if (change.isStillThere(world)) {
                restored.putIfAbsent(change.position(), change.before());
            }
        }
    }

    //The first lines are the different blocks, and the last one has the positions with the numbers of the two blocks.
    String toText() {
        Map<String, Integer> blocks = new LinkedHashMap<>();
        StringBuilder positions = new StringBuilder();
        for (Change change : changes) {
            positions.append(change.position().getBlockX()-x).append(',').append(change.position().getBlockY()-y).append(',').append(change.position().getBlockZ()-z);
            for (BlockData data : new BlockData[]{change.before(), change.after()}) {
                blocks.putIfAbsent(data.getAsString(), blocks.size());
                positions.append(',').append(blocks.get(data.getAsString()));
            }
            positions.append(' ');
        }
        return String.join("\n", blocks.keySet())+"\n"+positions.toString().trim();
    }

    static List<Change> readChanges(String text, int x, int y, int z) {
        String[] lines = text.split("\n");
        List<BlockData> blocks = new ArrayList<>();
        for (int i = 0; i < lines.length-1; i++) {
            blocks.add(Bukkit.createBlockData(lines[i]));
        }
        List<Change> changes = new ArrayList<>();
        for (String position : lines[lines.length-1].split(" ")) {
            String[] parts = position.split(",");
            changes.add(new Change(new BlockVector(x+Integer.parseInt(parts[0]), y+Integer.parseInt(parts[1]), z+Integer.parseInt(parts[2])),
                    blocks.get(Integer.parseInt(parts[3])), blocks.get(Integer.parseInt(parts[4]))));
        }
        return changes;
    }
}
