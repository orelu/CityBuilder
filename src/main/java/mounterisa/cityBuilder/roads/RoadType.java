package mounterisa.cityBuilder.roads;

import org.bukkit.Material;
import org.bukkit.Tag;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** What a road looks like, as set in config.yml. Everything that is null isn't used by this type. */
public record RoadType(
        String name,
        int width,
        List<Material> middleBlocks,
        List<Material> roadBlocks,
        int sidewalkWidth,
        List<Material> sidewalkBlocks,
        Steps steps,
        Material roadStep,
        Material middleStep,
        Material sidewalkStep,
        Material roadLight,
        int roadLightSpacing,
        StreetlightStyle streetlight,
        int streetlightSpacing,
        boolean hasRoundTunnels,
        List<Material> tunnelBlocks,
        Material tunnelLight,
        int tunnelLightSpacing,
        RoadPattern pattern
) {

    public enum Steps { NONE, STAIRS, SLABS }

    RoadType withPattern(RoadPattern newPattern) {
        return new RoadType(name, width, middleBlocks, roadBlocks, sidewalkWidth, sidewalkBlocks, steps, roadStep, middleStep, sidewalkStep,
                roadLight, roadLightSpacing, streetlight, streetlightSpacing, hasRoundTunnels, tunnelBlocks, tunnelLight, tunnelLightSpacing, newPattern);
    }

    /** These are used for the walls and the ceiling. */
    public RoadType withTunnelBlocks(List<Material> newBlocks) {
        return new RoadType(name, width, middleBlocks, roadBlocks, sidewalkWidth, sidewalkBlocks, steps, roadStep, middleStep, sidewalkStep,
                roadLight, roadLightSpacing, streetlight, streetlightSpacing, hasRoundTunnels, newBlocks, tunnelLight, tunnelLightSpacing, pattern);
    }

    public boolean hasRaisedSidewalk() {
        return !sidewalkBlocks.isEmpty() && Tag.SLABS.isTagged(sidewalkBlocks.get(0));
    }

    //Every block that can be the surface of this road.
    public Set<Material> getSurfaceBlocks() {
        Set<Material> blocks = new HashSet<>(roadBlocks);
        blocks.addAll(middleBlocks);
        blocks.addAll(sidewalkBlocks);
        if (pattern != null) {
            for (Material block : pattern.getSurfaceBlocks()) {
                blocks.add(block);
                //Every block of a pattern has its own steps.
                Material stairs = MatchingBlocks.findStairs(block);
                Material slab = MatchingBlocks.findSlab(block);
                if (stairs != null) {
                    blocks.add(stairs);
                }
                if (slab != null) {
                    blocks.add(slab);
                }
            }
        }
        for (Material block : new Material[]{roadStep, middleStep, sidewalkStep, roadLight}) {
            if (block != null) {
                blocks.add(block);
            }
        }
        return blocks;
    }
}
