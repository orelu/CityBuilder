package mounterisa.cityBuilder.buildings;

import com.sk89q.worldedit.EditSession;
import com.sk89q.worldedit.WorldEditException;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.entity.BaseEntity;
import com.sk89q.worldedit.entity.Entity;
import com.sk89q.worldedit.extent.clipboard.BlockArrayClipboard;
import com.sk89q.worldedit.extent.clipboard.Clipboard;
import com.sk89q.worldedit.extent.clipboard.io.BuiltInClipboardFormat;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardReader;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardWriter;
import com.sk89q.worldedit.function.operation.ForwardExtentCopy;
import com.sk89q.worldedit.function.operation.Operations;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.math.transform.AffineTransform;
import com.sk89q.worldedit.regions.CuboidRegion;
import com.sk89q.worldedit.world.block.BlockState;
import com.sk89q.worldedit.world.block.BlockType;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockFace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Saves buildings as schematics. They are turned so that their front faces south, and their origin is as high as the ground,
 * so nothing else has to be saved.
 */
public final class BuildingFiles {

    private static final String ENDING = ".schem";
    //Animals and monsters aren't a part of the building.
    private static final Set<String> KEPT_ENTITIES = Set.of("minecraft:painting", "minecraft:item_frame", "minecraft:glow_item_frame", "minecraft:armor_stand");
    private static final List<BlockFace> CLOCKWISE = List.of(BlockFace.SOUTH, BlockFace.WEST, BlockFace.NORTH, BlockFace.EAST);

    /** The width is measured along the front. The ground layer is -1 if the whole building is on top of the ground. */
    public record Building(Clipboard clipboard, int width, int depth, int height, int groundLayer, Floors floors) {

        public int countFloors() {
            return floors.count();
        }

        /** If this is false, a tower is made out of copies of the top floor. */
        public boolean hasMiddleFloor() {
            return floors.hasMiddle();
        }

        /** How high it would be with another number of floors. */
        public int getHeight(int newFloors) {
            return floors.arrange(newFloors).stream().mapToInt(Floors.Part::height).sum();
        }
    }

    private final Path folder;

    public BuildingFiles(Path folder) {
        this.folder = folder;
    }

    private Path getFile(String name) {
        return folder.resolve(name+ENDING);
    }

    public boolean contains(String name) {
        return isName(name) && Files.exists(getFile(name));
    }

    /** Other names could lead to a file outside of the folder. */
    public static boolean isName(String name) {
        return name.matches("[a-z0-9_-]{1,32}");
    }

    public List<String> getNames() {
        if (!Files.isDirectory(folder)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(folder)) {
            return files.map(file -> file.getFileName().toString()).filter(file -> file.endsWith(ENDING))
                    .map(file -> file.substring(0, file.length()-ENDING.length())).filter(BuildingFiles::isName).sorted().toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    public void delete(String name) throws IOException {
        Files.delete(getFile(name));
    }

    /** The front is the direction that the front of the building faces now. */
    public Building save(String name, World world, CuboidRegion region, BlockFace front, int groundY) throws IOException, WorldEditException {
        BlockArrayClipboard copied = new BlockArrayClipboard(region);
        copied.setOrigin(region.getMinimumPoint().withY(groundY));
        ForwardExtentCopy copy = new ForwardExtentCopy(BukkitAdapter.adapt(world), region, copied, region.getMinimumPoint());
        copy.setCopyingEntities(true);
        Operations.complete(copy);
        for (Entity entity : List.copyOf(copied.getEntities())) {
            BaseEntity state = entity.getState();
            if (state == null || !KEPT_ENTITIES.contains(state.getType().id())) {
                entity.remove();
            }
        }

        Clipboard turned = turn(copied, (4-CLOCKWISE.indexOf(front))%4);
        Files.createDirectories(folder);
        //If something goes wrong, there is no broken building.
        Path temporary = Files.createTempFile(folder, name, ".tmp");
        try {
            try (ClipboardWriter writer = BuiltInClipboardFormat.SPONGE_V3_SCHEMATIC.getWriter(Files.newOutputStream(temporary))) {
                writer.write(turned);
            }
            Files.move(temporary, getFile(name), StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
        return describe(turned);
    }

    public Building load(String name) throws IOException {
        try (ClipboardReader reader = BuiltInClipboardFormat.SPONGE_V3_SCHEMATIC.getReader(Files.newInputStream(getFile(name)))) {
            return describe(reader.read());
        }
    }

    private static Building describe(Clipboard clipboard) {
        BlockVector3 size = clipboard.getDimensions();
        int groundLayer = clipboard.getOrigin().y()-clipboard.getRegion().getMinimumPoint().y();
        groundLayer = Math.clamp(groundLayer, -1, size.y()-1);
        return new Building(clipboard, size.x(), size.z(), size.y(), groundLayer, findFloors(clipboard, groundLayer));
    }

    private static Floors findFloors(Clipboard clipboard, int groundLayer) {
        BlockVector3 min = clipboard.getRegion().getMinimumPoint();
        BlockVector3 size = clipboard.getDimensions();
        int[][][] blocks = new int[size.y()][size.x()][size.z()];
        boolean[][][] solid = new boolean[size.y()][size.x()][size.z()];
        //Stairs that go the other way are different too.
        Map<BlockState, Integer> numbers = new HashMap<>();
        for (int y = 0; y < size.y(); y++) {
            for (int x = 0; x < size.x(); x++) {
                for (int z = 0; z < size.z(); z++) {
                    BlockState block = clipboard.getBlock(min.add(x, y, z));
                    BlockType type = block.getBlockType();
                    if (!type.getMaterial().isAir()) {
                        blocks[y][x][z] = numbers.computeIfAbsent(block, newBlock -> numbers.size()+1);
                        solid[y][x][z] = type.getMaterial().isMovementBlocker();
                    }
                }
            }
        }
        return Floors.find(blocks, solid, groundLayer);
    }

    /** The bottom and the top floor stay, and the ones between them are repeated or left out. Both numbers have to be at least 2. */
    public static Building withFloors(Building building, int floors) throws WorldEditException {
        Clipboard clipboard = building.clipboard();
        BlockVector3 min = clipboard.getRegion().getMinimumPoint();
        BlockVector3 max = clipboard.getRegion().getMaximumPoint();
        int height = building.getHeight(floors);
        BlockArrayClipboard tower = new BlockArrayClipboard(new CuboidRegion(min, max.withY(min.y()+height-1)));
        tower.setOrigin(clipboard.getOrigin());
        int y = min.y();
        for (Floors.Part part : building.floors().arrange(floors)) {
            CuboidRegion layers = new CuboidRegion(min.withY(min.y()+part.start()), max.withY(min.y()+part.end()-1));
            ForwardExtentCopy copy = new ForwardExtentCopy(clipboard, layers, tower, min.withY(y));
            copy.setCopyingEntities(true);
            Operations.complete(copy);
            y += part.height();
        }
        return new Building(tower, building.width(), building.depth(), height, building.groundLayer(), building.floors());
    }

    private static Clipboard turn(Clipboard clipboard, int turns) throws WorldEditException {
        return turns == 0 ? clipboard : clipboard.transform(new AffineTransform().rotateY(-90*turns));
    }

    /** X, y and z are the lowest corner. Where the building has no floor, the base block is used. */
    public static void place(Building building, int turns, EditSession editSession, int x, int y, int z, Material baseBlock) throws WorldEditException {
        Clipboard clipboard = building.clipboard();
        if (building.groundLayer() >= 0) {
            BlockState base = BukkitAdapter.adapt(baseBlock.createBlockData());
            BlockVector3 min = clipboard.getRegion().getMinimumPoint();
            for (int i = 0; i < building.width(); i++) {
                for (int j = 0; j < building.depth(); j++) {
                    BlockVector3 position = min.add(i, building.groundLayer(), j);
                    if (clipboard.getBlock(position).getBlockType().getMaterial().isAir()) {
                        clipboard.setBlock(position, base);
                    }
                }
            }
        }
        Clipboard turned = turn(clipboard, turns);
        ForwardExtentCopy copy = new ForwardExtentCopy(turned, turned.getRegion(), editSession, BlockVector3.at(x, y, z));
        copy.setCopyingEntities(true);
        Operations.complete(copy);
    }
}
