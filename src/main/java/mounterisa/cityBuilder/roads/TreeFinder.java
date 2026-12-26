package mounterisa.cityBuilder.roads;

import org.bukkit.Axis;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Orientable;
import org.bukkit.block.data.type.Leaves;
import org.bukkit.util.BlockVector;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Finds whole trees, huge mushrooms and huge fungi. Logs only count as a tree if they have natural leaves, or if they look like
 * a fallen tree, so that wooden buildings are left alone.
 */
final class TreeFinder {

    //How far a branch can be from where the tree was found.
    private static final int MAX_BRANCH = 10;
    //Leaves are never further away from a log than this.
    private static final int MAX_LEAF_DISTANCE = 6;
    //The same for the hats of huge mushrooms and fungi, which can also be connected diagonally.
    private static final int MAX_HAT_DISTANCE = 8;
    private static final int MAX_LEAF_HEIGHT = 64;
    private static final int MIN_HAT = 5;
    private static final int HAT_RADIUS = 3;

    //Shorter ones need a stump.
    private static final int MIN_FALLEN = 3;
    private static final int MAX_FALLEN = 12;
    //How far the stump can be from a fallen tree.
    private static final int MAX_STUMP_DISTANCE = 4;

    private static final BlockFace[] SIDES = {BlockFace.UP, BlockFace.DOWN, BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST};
    private static final Set<Material> ATTACHED = Set.of(Material.VINE, Material.COCOA, Material.BEE_NEST, Material.PALE_HANGING_MOSS, Material.MANGROVE_PROPAGULE,
            Material.WEEPING_VINES, Material.WEEPING_VINES_PLANT);
    private static final Set<Material> ON_TOP = Set.of(Material.SNOW, Material.MOSS_CARPET, Material.PALE_MOSS_CARPET, Material.LEAF_LITTER,
            Material.RED_MUSHROOM, Material.BROWN_MUSHROOM);
    private static final Set<Material> MUSHROOM_HAT = Set.of(Material.RED_MUSHROOM_BLOCK, Material.BROWN_MUSHROOM_BLOCK);
    private static final Set<Material> FUNGUS_HAT = Set.of(Material.NETHER_WART_BLOCK, Material.WARPED_WART_BLOCK, Material.SHROOMLIGHT);

    private final World world;
    private final Map<BlockVector, BlockData> planned;
    private final Set<Block> checkedLogs = new HashSet<>();
    private final Set<Block> found = new HashSet<>();

    /** Planned has changes that will be made to the world. Those blocks aren't part of a tree anymore. */
    TreeFinder(World world, Map<BlockVector, BlockData> planned) {
        this.world = world;
        this.planned = planned;
    }

    Set<Block> getFound() {
        return found;
    }

    private boolean isPlanned(Block block) {
        return !planned.isEmpty() && planned.containsKey(new BlockVector(block.getX(), block.getY(), block.getZ()));
    }

    private boolean isLog(Block block) {
        Material material = block.getType();
        return (Tag.LOGS.isTagged(material) || material == Material.MANGROVE_ROOTS || material == Material.CREAKING_HEART || material == Material.MUSHROOM_STEM)
                && !isPlanned(block);
    }

    //Looks for a trunk standing on this ground. Mangrove trunks can start a few blocks above it.
    void search(int x, int groundY, int z) {
        for (int y = groundY+1; y <= Math.min(groundY+8, world.getMaxHeight()-1); y++) {
            Block block = world.getBlockAt(x, y, z);
            if (isLog(block) && !checkedLogs.contains(block)) {
                addTree(block);
            }
        }
    }

    /** Looks for these objects above this ground. */
    void search(int x, int groundY, int z, Set<ObjectKind> kinds) {
        if (kinds.contains(ObjectKind.TREES)) {
            search(x, groundY, z);
        }
        if (kinds.contains(ObjectKind.TREES) || kinds.contains(ObjectKind.LEAVES)) {
            searchLeaves(x, groundY, z);
        }
        for (int y = groundY+1; y < world.getMaxHeight(); y++) {
            Block block = world.getBlockAt(x, y, z);
            if (!ObjectKind.isPlant(block.getType(), kinds) || isPlanned(block)) {
                break;
            }
            found.add(block);
        }
    }

    /** Finds all leaves above this height. The ones that somebody placed stay. */
    void searchLeaves(int x, int startY, int z) {
        int top = world.getEnvironment() == World.Environment.NETHER ? startY+MAX_LEAF_HEIGHT : Math.min(world.getHighestBlockYAt(x, z), startY+MAX_LEAF_HEIGHT);
        Set<Block> leaves = new HashSet<>();
        for (int y = startY+1; y <= Math.min(top, world.getMaxHeight()-1); y++) {
            Block block = world.getBlockAt(x, y, z);
            if (Tag.LEAVES.isTagged(block.getType()) && block.getBlockData() instanceof Leaves data && !data.isPersistent() && !isPlanned(block)) {
                leaves.add(block);
            }
        }
        found.addAll(leaves);
        addAttached(leaves);
    }

    private void addTree(Block start) {
        Set<Block> logs = new HashSet<>(List.of(start));
        Deque<Block> queue = new ArrayDeque<>(logs);
        while (!queue.isEmpty()) {
            Block log = queue.remove();
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        Block next = log.getRelative(dx, dy, dz);
                        if (Math.abs(next.getX()-start.getX()) <= MAX_BRANCH && Math.abs(next.getZ()-start.getZ()) <= MAX_BRANCH
                                && isLog(next) && logs.add(next)) {
                            queue.add(next);
                        }
                    }
                }
            }
        }
        checkedLogs.addAll(logs);

        Set<Block> leaves = findLeaves(logs);
        leaves.addAll(findHat(logs));
        if (leaves.isEmpty() && isFallen(logs)) {
            Set<Block> stump = findStump(logs);
            if (logs.size() >= MIN_FALLEN || !stump.isEmpty()) {
                logs.addAll(stump);
                checkedLogs.addAll(stump);
                found.addAll(logs);
                addAttached(logs);
            }
        } else if (!leaves.isEmpty()) {
            found.addAll(logs);
            found.addAll(leaves);
            addAttached(logs);
            addAttached(leaves);
        }
    }

    private Set<Block> findLeaves(Set<Block> logs) {
        Map<Block, Integer> distances = new HashMap<>();
        Deque<Block> queue = new ArrayDeque<>(logs);
        while (!queue.isEmpty()) {
            Block block = queue.remove();
            int distance = distances.getOrDefault(block, 0)+1;
            if (distance > MAX_LEAF_DISTANCE) {
                continue;
            }
            for (BlockFace side : SIDES) {
                Block next = block.getRelative(side);
                //Leaves know how far away their closest log is. If that is less, they belong to another tree.
                if (!distances.containsKey(next) && next.getBlockData() instanceof Leaves leaves && !leaves.isPersistent() && leaves.getDistance() >= distance && !isPlanned(next)) {
                    distances.put(next, distance);
                    queue.add(next);
                }
            }
        }
        return new HashSet<>(distances.keySet());
    }

    //Returns nothing if there are only a few blocks, as those could be from a building.
    private Set<Block> findHat(Set<Block> logs) {
        Map<Block, Integer> distances = new HashMap<>();
        Deque<Block> queue = new ArrayDeque<>();
        //The ground can have the same blocks.
        int lowest = logs.stream().mapToInt(Block::getY).min().orElseThrow();
        for (Block log : logs) {
            if (getHat(log.getType()) != null) {
                queue.add(log);
            }
        }
        while (!queue.isEmpty()) {
            Block block = queue.remove();
            int distance = distances.getOrDefault(block, 0)+1;
            Set<Material> hat = getHat(block.getType());
            for (int i = 0; i < 27 && distance <= MAX_HAT_DISTANCE; i++) {
                Block next = block.getRelative(i%3-1, i/3%3-1, i/9-1);
                if (next.getY() >= lowest && hat.contains(next.getType()) && !distances.containsKey(next) && !isPlanned(next)) {
                    distances.put(next, distance);
                    queue.add(next);
                }
            }
        }
        if (distances.size() < MIN_HAT) {
            return Set.of();
        }
        Set<Block> hatBlocks = new HashSet<>(distances.keySet());
        //Low parts of a fungus don't always touch the rest.
        for (Block log : logs) {
            for (int x = -HAT_RADIUS; x <= HAT_RADIUS && getHat(log.getType()) != null; x++) {
                for (int z = -HAT_RADIUS; z <= HAT_RADIUS; z++) {
                    Block next = log.getRelative(x, 0, z);
                    if (getHat(log.getType()).contains(next.getType()) && !isPlanned(next)) {
                        hatBlocks.add(next);
                    }
                }
            }
        }
        return hatBlocks;
    }

    //Returns null if neither the trunk nor the hat of a huge mushroom or fungus has this block.
    private static Set<Material> getHat(Material material) {
        if (material == Material.MUSHROOM_STEM || MUSHROOM_HAT.contains(material)) {
            return MUSHROOM_HAT;
        }
        return material == Material.CRIMSON_STEM || material == Material.WARPED_STEM || FUNGUS_HAT.contains(material) ? FUNGUS_HAT : null;
    }

    //Fallen trees are a single straight line of logs on the ground, and nothing that was built touches them.
    private boolean isFallen(Set<Block> logs) {
        if (logs.size() > MAX_FALLEN) {
            return false;
        }
        Block first = logs.iterator().next();
        if (!(first.getBlockData() instanceof Orientable orientable) || orientable.getAxis() == Axis.Y) {
            return false;
        }
        for (Block log : logs) {
            boolean isInLine = log.getY() == first.getY() && (orientable.getAxis() == Axis.X ? log.getZ() == first.getZ() : log.getX() == first.getX());
            if (!isInLine || !log.getBlockData().equals(orientable) || isBuilding(log, logs)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isBuilding(Block log, Set<Block> logs) {
        for (BlockFace side : SIDES) {
            Block next = log.getRelative(side);
            Material material = next.getType();
            if (!logs.contains(next) && material.isSolid() && !Terrain.isGround(material) && !Tag.LEAVES.isTagged(material)) {
                return true;
            }
        }
        return false;
    }

    //The stump is a single log, in line with the fallen tree.
    private Set<Block> findStump(Set<Block> logs) {
        Block first = logs.iterator().next();
        Axis axis = ((Orientable) first.getBlockData()).getAxis();
        for (Block log : logs) {
            for (int i = 1; i <= MAX_STUMP_DISTANCE; i++) {
                for (int side : new int[]{-i, i}) {
                    for (int y = -2; y <= 2; y++) {
                        Block stump = axis == Axis.X ? log.getRelative(side, y, 0) : log.getRelative(0, y, side);
                        if (stump.getType() == first.getType() && !logs.contains(stump) && !isPlanned(stump)
                                && stump.getBlockData() instanceof Orientable orientable && orientable.getAxis() == Axis.Y && !isBuilding(stump, Set.of())
                                && Terrain.isGround(stump.getRelative(BlockFace.DOWN).getType())) {
                            return Set.of(stump);
                        }
                    }
                }
            }
        }
        return Set.of();
    }

    //Adds things that would be left floating, such as vines, and what is on top.
    private void addAttached(Set<Block> blocks) {
        for (Block block : blocks) {
            for (BlockFace side : SIDES) {
                Block next = block.getRelative(side);
                if (side == BlockFace.UP && ON_TOP.contains(next.getType()) && !isPlanned(next)) {
                    found.add(next);
                }
                while (ATTACHED.contains(next.getType()) && !isPlanned(next) && found.add(next)) {
                    next = next.getRelative(BlockFace.DOWN);
                }
            }
        }
    }
}
