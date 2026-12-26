package mounterisa.cityBuilder.roads;

import org.bukkit.Material;

/** The light hangs at the end of the arm, or stands on top of the pole if there is no arm. */
public record StreetlightStyle(Material pole, int height, int armLength, Material light) {
}
