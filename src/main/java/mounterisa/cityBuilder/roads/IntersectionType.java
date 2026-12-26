package mounterisa.cityBuilder.roads;

import org.bukkit.Material;

import java.util.List;

/** What is added to an intersection, as set in config.yml. Everything that is null isn't used by this type. If there is a pattern, only that is used. */
public record IntersectionType(String name, Crosswalk crosswalk, StopLine stopLine, TrafficLight trafficLight, int cornerRadius, boolean isDrivingLeft,
                               IntersectionPattern pattern) {

    /** The gap is what is between two stripes. If it is null, the blocks of the road are used. */
    public record Crosswalk(Material stripe, Material gap, int width, int distance) {
    }

    /** The distance is from the crosswalk, or from the intersection if there is none. */
    public record StopLine(Material block, int distance) {
    }

    /** The lights hang at the end of the arm, from top to bottom. */
    public record TrafficLight(Material pole, int height, List<Material> lights) {
    }
}
