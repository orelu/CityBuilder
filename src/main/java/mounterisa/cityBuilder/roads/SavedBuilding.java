package mounterisa.cityBuilder.roads;

import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;

import java.util.ArrayList;
import java.util.List;

/** Where a building was placed, so that the next one in the same area doesn't replace it. Only some of its blocks are remembered. */
public record SavedBuilding(String world, String name, int minX, int minZ, int maxX, int maxZ, List<Sample> samples) {

    private static final int MAX_SAMPLES = 100;

    record Sample(int x, int y, int z, String material) {
    }

    /** Looks at the blocks that are there now. Only the ones from minY to maxY count. */
    public static SavedBuilding read(World world, String name, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        List<Sample> all = new ArrayList<>();
        for (int y = Math.max(minY, world.getMinHeight()); y <= Math.min(maxY, world.getMaxHeight()-1); y++) {
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    Material material = world.getBlockAt(x, y, z).getType();
                    if (!material.isAir()) {
                        all.add(new Sample(x, y, z, material.name()));
                    }
                }
            }
        }
        List<Sample> samples = new ArrayList<>();
        int count = Math.min(MAX_SAMPLES, all.size());
        for (int i = 0; i < count; i++) {
            samples.add(all.get((int) ((long) i*all.size()/count)));
        }
        return new SavedBuilding(world.getName(), name, minX, minZ, maxX, maxZ, samples);
    }

    //It can be undone, or replaced by something else.
    boolean isStillThere(World world) {
        int matching = 0;
        for (Sample sample : samples) {
            Block block = world.getBlockAt(sample.x(), sample.y(), sample.z());
            if (block.getType().name().equals(sample.material())) {
                matching++;
            }
        }
        return matching*2 > samples.size();
    }

    boolean contains(int x, int z) {
        return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
    }

    String toText() {
        StringBuilder text = new StringBuilder();
        for (Sample sample : samples) {
            text.append(sample.x()).append(',').append(sample.y()).append(',').append(sample.z()).append(',').append(sample.material()).append(' ');
        }
        return text.toString().trim();
    }

    static List<Sample> readSamples(String text) {
        List<Sample> samples = new ArrayList<>();
        for (String sample : text.isEmpty() ? new String[0] : text.split(" ")) {
            String[] parts = sample.split(",");
            samples.add(new Sample(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), parts[3]));
        }
        return samples;
    }
}
