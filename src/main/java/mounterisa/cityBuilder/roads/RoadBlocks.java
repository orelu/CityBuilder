package mounterisa.cityBuilder.roads;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.block.data.BlockData;
import org.bukkit.util.BlockVector;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

/** Every block that was changed to build a road, compressed. This is used to get the ground back when the road is removed. */
public record RoadBlocks(Road road, byte[] data) {

    record Change(BlockVector position, BlockData before, BlockData after) {
    }

    static RoadBlocks create(Road road, List<Change> changes) {
        Map<BlockData, Integer> blocks = new HashMap<>();
        List<BlockData> sorted = new ArrayList<>();
        for (Change change : changes) {
            for (BlockData block : new BlockData[]{change.before(), change.after()}) {
                if (blocks.putIfAbsent(block, sorted.size()) == null) {
                    sorted.add(block);
                }
            }
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new DeflaterOutputStream(bytes))) {
            out.writeInt(sorted.size());
            for (BlockData block : sorted) {
                out.writeUTF(block.getAsString());
            }
            out.writeInt(changes.size());
            for (Change change : changes) {
                out.writeShort(change.position().getBlockX()-road.x());
                out.writeShort(change.position().getBlockY());
                out.writeShort(change.position().getBlockZ()-road.z());
                out.writeShort(blocks.get(change.before()));
                out.writeShort(blocks.get(change.after()));
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return new RoadBlocks(road, bytes.toByteArray());
    }

    /** Only returns the changes at these positions. */
    List<Change> read(Predicate<BlockVector> isWanted) throws IOException {
        List<Change> changes = new ArrayList<>();
        try (DataInputStream in = new DataInputStream(new InflaterInputStream(new ByteArrayInputStream(data)))) {
            BlockData[] blocks = new BlockData[in.readInt()];
            for (int i = 0; i < blocks.length; i++) {
                blocks[i] = Bukkit.createBlockData(in.readUTF());
            }
            int count = in.readInt();
            for (int i = 0; i < count; i++) {
                BlockVector position = new BlockVector(road.x()+in.readShort(), in.readShort(), road.z()+in.readShort());
                BlockData before = blocks[in.readUnsignedShort()];
                BlockData after = blocks[in.readUnsignedShort()];
                if (isWanted.test(position)) {
                    changes.add(new Change(position, before, after));
                }
            }
        }
        return changes;
    }

    /** Splits the changes of a grid, so that each of its roads can be removed on its own. */
    static List<RoadBlocks> split(List<Road> roads, List<Change> changes) {
        List<List<Change>> parts = new ArrayList<>();
        roads.forEach(road -> parts.add(new ArrayList<>()));
        for (Change change : changes) {
            if (roads.size() == 1) {
                parts.get(0).add(change);
                continue;
            }
            //Trees between two roads would only come back in part.
            if (isTree(change.before().getMaterial())) {
                continue;
            }
            int closest = 0;
            int smallest = Integer.MAX_VALUE;
            for (int i = 0; i < roads.size(); i++) {
                int distance = roads.get(i).getDistance(change.position().getBlockX(), change.position().getBlockZ());
                if (distance == 0) {
                    //Where they meet, this belongs to both.
                    parts.get(i).add(change);
                }
                if (distance < smallest) {
                    smallest = distance;
                    closest = i;
                }
            }
            if (smallest > 0) {
                parts.get(closest).add(change);
            }
        }
        List<RoadBlocks> split = new ArrayList<>();
        for (int i = 0; i < roads.size(); i++) {
            split.add(create(roads.get(i), parts.get(i)));
        }
        return split;
    }

    private static boolean isTree(Material material) {
        return Tag.LOGS.isTagged(material) || Tag.LEAVES.isTagged(material) || Tag.WART_BLOCKS.isTagged(material) || material == Material.SHROOMLIGHT
                || material == Material.MUSHROOM_STEM || material == Material.BROWN_MUSHROOM_BLOCK || material == Material.RED_MUSHROOM_BLOCK;
    }
}
