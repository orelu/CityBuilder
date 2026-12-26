package mounterisa.cityBuilder.roads;

import java.util.Arrays;

/** Decides how high each row of a road is. */
public final class RoadHeights {

    private static final int MIN_LEVEL = 3;

    private RoadHeights() {
    }

    /**
     * Terrain is the ground height of each row. With a factor of 0 the road stays at the start height, and with 100 it
     * follows the terrain exactly. In between, the road ignores small bumps and has at most one step every 100/factor
     * blocks, so that a lower factor gives longer level parts.
     */
    static int[] plan(int[] terrain, int start, int factor, double rowsPerBlock) {
        int[] heights = new int[terrain.length];
        if (factor <= 0) {
            Arrays.fill(heights, start);
            return heights;
        }
        if (factor >= 100) {
            return terrain.clone();
        }

        int rowsPerStep = getRowsPerStep(factor, rowsPerBlock);
        double[] ideal = limitSlope(smooth(terrain, (int) Math.round((100-factor)/10.0*rowsPerBlock)), 1.0/rowsPerStep);

        int height = start;
        int lastStep = -rowsPerStep;
        for (int i = 0; i < heights.length; i++) {
            //Waiting until the difference is clearly more than half a block stops the road from going up and down all the time.
            if (Math.abs(ideal[i]-height) >= 0.75 && i-lastStep >= rowsPerStep) {
                height += ideal[i] > height ? 1 : -1;
                lastStep = i;
            }
            heights[i] = height;
        }
        return heights;
    }

    //The factor must be more than 0.
    static int getRowsPerStep(int factor, double rowsPerBlock) {
        return factor >= 100 ? 1 : Math.max(1, (int) Math.round(100.0/factor*rowsPerBlock));
    }

    /**
     * Levels every bump and dip that is shorter than MIN_LEVEL rows, so that stairs never go up and straight back down.
     * Start is the height in front of the first row. Fixed rows don't change.
     */
    static int[] removeBumps(int[] heights, int start, boolean[] fixed) {
        int[] level = heights.clone();
        boolean isChanged = true;
        while (isChanged) {
            isChanged = false;
            int first = 0;
            while (first < level.length) {
                int last = first;
                boolean isFixed = fixed[first];
                while (last+1 < level.length && level[last+1] == level[first]) {
                    last++;
                    isFixed |= fixed[last];
                }
                if (!isFixed && last-first+1 < MIN_LEVEL && last < level.length-1) {
                    int height = level[first];
                    int before = first == 0 ? start : level[first-1];
                    int after = level[last+1];
                    if (height > Math.max(before, after) || height < Math.min(before, after)) {
                        Arrays.fill(level, first, last+1, height > before ? Math.max(before, after) : Math.min(before, after));
                        isChanged = true;
                    }
                }
                first = last+1;
            }
        }
        return level;
    }

    private static double[] smooth(int[] terrain, int radius) {
        double[] smoothed = new double[terrain.length];
        for (int i = 0; i < terrain.length; i++) {
            int from = Math.max(0, i-radius);
            int to = Math.min(terrain.length-1, i+radius);
            smoothed[i] = Arrays.stream(terrain, from, to+1).average().orElse(terrain[i]);
        }
        return smoothed;
    }

    //The road starts climbing before a hill, so it is halfway between going over everything and going under everything.
    private static double[] limitSlope(double[] terrain, double slope) {
        double[] limited = new double[terrain.length];
        for (int i = 0; i < terrain.length; i++) {
            double over = Double.NEGATIVE_INFINITY;
            double under = Double.POSITIVE_INFINITY;
            for (int j = 0; j < terrain.length; j++) {
                double change = Math.abs(i-j)*slope;
                over = Math.max(over, terrain[j]-change);
                under = Math.min(under, terrain[j]+change);
            }
            limited[i] = (over+under)/2;
        }
        return limited;
    }
}
