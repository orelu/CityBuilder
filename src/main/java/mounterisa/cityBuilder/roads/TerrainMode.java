package mounterisa.cityBuilder.roads;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** How a road follows the ground. The factor is explained in RoadHeights. */
public enum TerrainMode {

    //Stays at the same height.
    STRAIGHT(0),
    //Long level parts, with at most one step every 4 blocks.
    SOFTFOLLOW(25),
    //Shorter level parts, with at most one step every 2 blocks.
    HARDFOLLOW(50),
    //Every row matches the ground, and is level from one side to the other.
    HORIZONTALMAP(100),
    //Every single block matches the ground.
    FULLMAP(100);

    //What HORIZONTALMAP was called before there was FULLMAP.
    private static final String OLD_NAME = "maptoterrain";

    private final int factor;

    TerrainMode(int factor) {
        this.factor = factor;
    }

    public int getFactor() {
        return factor;
    }

    public static List<String> getNames() {
        return Arrays.stream(values()).map(mode -> mode.name().toLowerCase(Locale.ROOT)).toList();
    }

    /** Returns null if there is no mode with this name. */
    public static TerrainMode find(String name) {
        if (name.equalsIgnoreCase(OLD_NAME)) {
            return HORIZONTALMAP;
        }
        return Arrays.stream(values()).filter(mode -> mode.name().equalsIgnoreCase(name)).findFirst().orElse(null);
    }
}
