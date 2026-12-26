package mounterisa.cityBuilder.roads;

/**
 * Where a new road overlaps an older one. The rows are the ones that overlap, for the new and for the old road.
 * If they meet, both roads are at this height. Otherwise one goes over the other.
 */
record Crossing(Road old, RoadType oldType, int firstRow, int lastRow, int firstOldRow, int lastOldRow, int height, boolean isMeeting) {

    //Changes the heights so that these rows, and one on each side, are level. The rows around them have at most one step every rowsPerStep rows.
    static int[] level(int[] heights, int firstRow, int lastRow, int height, int rowsPerStep) {
        int[] leveled = heights.clone();
        for (int i = 0; i < leveled.length; i++) {
            int distance = Math.max(0, Math.max(firstRow-1-i, i-lastRow-1))/rowsPerStep;
            leveled[i] = Math.clamp(leveled[i], height-distance, height+distance);
        }
        return leveled;
    }
}
