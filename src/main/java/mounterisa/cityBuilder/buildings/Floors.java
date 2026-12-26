package mounterisa.cityBuilder.buildings;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The floors of a building. The bottom floor has everything below it too, and the top floor has the roof. When the number of
 * floors changes, these two stay, and the ones between them are repeated or left out.
 */
final class Floors {

    //A floor needs at least this many layers of space above it.
    private static final int MIN_SPACE = 2;
    //How much of the inside has to be solid. There can be stairs and elevators.
    private static final double MIN_FLOOR = 0.5;
    //If this much of the outline ends at one layer, that is a sloped roof.
    private static final double MIN_ROOF_EDGE = 0.15;
    //Floors with less in common than this have another shape, for example where a tower gets narrower.
    private static final double MIN_SAME_SHAPE = 0.9;
    //For buildings that are empty inside.
    private static final double MIN_SAME_LAYER = 0.95;
    private static final int MIN_FLOOR_HEIGHT = 3;
    private static final int MAX_FLOOR_HEIGHT = 12;
    private static final int PLAIN_FLOOR_HEIGHT = 4;

    /** Layers of the building, without the last one. */
    record Part(int start, int end) {
        int height() {
            return end-start;
        }
    }

    //The first index is the layer. Air is 0.
    private final int[][][] blocks;
    private final boolean[][][] solid;
    private final int height;
    private final int groundLayer;
    //The highest solid layer of each column, or -1.
    private final int[][] tops;

    //Where each floor starts, except for the bottom one.
    private List<Integer> starts;
    private int roof;

    private Floors(int[][][] blocks, boolean[][][] solid, int groundLayer) {
        this.blocks = blocks;
        this.solid = solid;
        this.height = blocks.length;
        this.groundLayer = groundLayer;
        this.tops = new int[blocks[0].length][blocks[0][0].length];
        for (int[] row : tops) {
            Arrays.fill(row, -1);
        }
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < tops.length; x++) {
                for (int z = 0; z < tops[x].length; z++) {
                    if (solid[y][x][z]) {
                        tops[x][z] = y;
                    }
                }
            }
        }
    }

    static Floors find(int[][][] blocks, boolean[][][] solid, int groundLayer) {
        Floors floors = new Floors(blocks, solid, groundLayer);
        floors.findByInside();
        if (floors.count() < 2) {
            floors.findByWalls();
        }
        return floors;
    }

    int count() {
        return starts.size()+1;
    }

    /** If this is false, the top floor has to be repeated. */
    boolean hasMiddle() {
        return count() > 2;
    }

    // ---- Finding

    private void findByInside() {
        List<Integer> found = new ArrayList<>();
        int space = 0;
        for (int y = groundLayer+1; y < height; y++) {
            double floorPart = getFloorPart(y);
            if (floorPart < MIN_FLOOR) {
                space += floorPart < 0 ? 0 : 1;
                continue;
            }
            //Otherwise it still belongs to the floor below, for example if that is two blocks thick.
            if (space >= MIN_SPACE) {
                found.add(y);
            }
            space = 0;
        }
        //There is only a floor if something is above it, so the last one is the roof.
        roof = found.isEmpty() ? height : found.removeLast();
        starts = found;
        if (starts.isEmpty()) {
            return;
        }
        int edge = findRoofEdge(starts.getLast());
        if (edge < roof) {
            roof = edge;
        }
        //This is only the space below a sloped roof.
        if (roof-starts.getLast() <= MIN_SPACE) {
            roof = starts.removeLast();
        }
    }

    //Returns how much of the inside is solid at this layer, or -1 if there is nothing but walls.
    private double getFloorPart(int y) {
        int inside = 0;
        int count = 0;
        for (int x = 0; x < tops.length; x++) {
            for (int z = 0; z < tops[x].length; z++) {
                //Columns that end below this layer are outside, for example where a tower gets narrower.
                if (tops[x][z] >= y && !isWall(x, y, z)) {
                    inside++;
                    count += solid[y][x][z] ? 1 : 0;
                }
            }
        }
        return inside == 0 ? -1 : (double) count/inside;
    }

    //Walls also continue above and below.
    private boolean isWall(int x, int y, int z) {
        return solid[y][x][z] && (y == 0 || solid[y-1][x][z]) && y+1 < height && solid[y+1][x][z];
    }

    private int findRoofEdge(int start) {
        int total = 0;
        int[] ends = new int[height];
        for (int[] row : tops) {
            for (int top : row) {
                if (top > start) {
                    total++;
                    ends[top]++;
                }
            }
        }
        for (int y = start+1; y < height; y++) {
            if (ends[y] >= total*MIN_ROOF_EDGE) {
                return y;
            }
        }
        return height;
    }

    //Without floors inside, this finds the longest part where the same layers are repeated.
    private void findByWalls() {
        starts = new ArrayList<>();
        roof = height;
        int bestStart = 0;
        int bestHeight = 0;
        int bestRepeats = 0;
        for (int floorHeight = MIN_FLOOR_HEIGHT; floorHeight <= MAX_FLOOR_HEIGHT; floorHeight++) {
            int start = groundLayer+1;
            for (int y = groundLayer+1; y <= height; y++) {
                if (y+floorHeight < height && getSimilarity(blocks[y], blocks[y+floorHeight]) >= MIN_SAME_LAYER) {
                    continue;
                }
                int repeats = (y-start)/floorHeight+1;
                if (y-start >= floorHeight && repeats*floorHeight > bestRepeats*bestHeight) {
                    bestStart = start;
                    bestHeight = floorHeight;
                    bestRepeats = repeats;
                }
                start = y+1;
            }
        }
        if (bestRepeats == 0) {
            return;
        }
        if (getSimilarity(blocks[bestStart], blocks[bestStart+1]) >= MIN_SAME_LAYER && getSimilarity(blocks[bestStart+1], blocks[bestStart+2]) >= MIN_SAME_LAYER) {
            //The walls are plain, so floors can have any height.
            int layers = bestRepeats*bestHeight;
            bestHeight = PLAIN_FLOOR_HEIGHT;
            bestRepeats = layers/bestHeight;
        }
        for (int i = 0; i < bestRepeats; i++) {
            starts.add(bestStart+i*bestHeight);
        }
        roof = bestStart+bestRepeats*bestHeight;
        //What is below is too small for its own floor.
        if (!starts.isEmpty() && bestStart-(groundLayer+1) < MIN_FLOOR_HEIGHT) {
            starts.removeFirst();
        }
    }

    //How many of the columns that have a block in one of the layers have the same one in both.
    private static double getSimilarity(int[][] a, int[][] b) {
        int total = 0;
        int same = 0;
        for (int x = 0; x < a.length; x++) {
            for (int z = 0; z < a[x].length; z++) {
                if (a[x][z] != 0 || b[x][z] != 0) {
                    total++;
                    same += a[x][z] == b[x][z] ? 1 : 0;
                }
            }
        }
        return total == 0 ? 0 : (double) same/total;
    }

    // ---- Changing the number of floors

    private Part getFloor(int index) {
        return new Part(starts.get(index), index+1 < starts.size() ? starts.get(index+1) : roof);
    }

    /** From the bottom to the top. There have to be at least 2 floors, before and after. */
    List<Part> arrange(int floors) {
        List<Part> parts = new ArrayList<>();
        parts.add(new Part(0, starts.get(0)));
        int middle = floors-2;
        if (hasMiddle()) {
            List<List<Part>> sections = findSections();
            int[] counts = spread(sections, middle);
            for (int i = 0; i < counts.length; i++) {
                int pattern = findPattern(sections.get(i));
                for (int j = 0; j < counts[i]; j++) {
                    //Even if they look the same, signs and chests can be different.
                    parts.add(sections.get(i).get(j < sections.get(i).size() ? j : j%pattern));
                }
            }
        } else {
            for (int i = 0; i < middle; i++) {
                parts.add(getFloor(0));
            }
        }
        //The top floor and the roof.
        parts.add(new Part(starts.getLast(), height));
        return parts;
    }

    //Floors between the bottom and the top that are next to each other and have the same shape.
    private List<List<Part>> findSections() {
        List<List<Part>> sections = new ArrayList<>();
        for (int i = 0; i < starts.size()-1; i++) {
            Part floor = getFloor(i);
            if (sections.isEmpty() || isLedge(floor) || isLedge(sections.getLast().getLast()) || !hasSameShape(sections.getLast().getLast(), floor)) {
                sections.add(new ArrayList<>());
            }
            sections.getLast().add(floor);
        }
        return sections;
    }

    private boolean hasSameShape(Part a, Part b) {
        return getSimilarity(getOutline(a.end()-1), getOutline(b.end()-1)) >= MIN_SAME_SHAPE;
    }

    //If the building gets narrower right above this floor. That would look wrong more than once.
    private boolean isLedge(Part floor) {
        return getSimilarity(getOutline(floor.start()), getOutline(floor.end()-1)) < MIN_SAME_SHAPE;
    }

    //The columns that aren't outside at this layer.
    private int[][] getOutline(int y) {
        int[][] outline = new int[tops.length][tops[0].length];
        for (int x = 0; x < outline.length; x++) {
            for (int z = 0; z < outline[x].length; z++) {
                outline[x][z] = tops[x][z] >= y ? 1 : 0;
            }
        }
        return outline;
    }

    //After how many floors they look the same again. If they alternate between two, that is 2, even if there are 3 or 5 of them.
    private int findPattern(List<Part> floors) {
        for (int length = 1; length < floors.size(); length++) {
            boolean isPattern = true;
            for (int i = length; i < floors.size() && isPattern; i++) {
                isPattern = looksSame(floors.get(i-length), floors.get(i));
            }
            if (isPattern) {
                return length;
            }
        }
        return floors.size();
    }

    private boolean looksSame(Part a, Part b) {
        for (int i = 0; i < a.height(); i++) {
            if (a.height() != b.height() || !Arrays.deepEquals(blocks[a.start()+i], blocks[b.start()+i])) {
                return false;
            }
        }
        return true;
    }

    //Every section gets its share, and at least one floor if there are enough.
    private int[] spread(List<List<Part>> sections, int floors) {
        int[] counts = new int[sections.size()];
        int left = floors;
        if (floors >= counts.length) {
            Arrays.fill(counts, 1);
            left -= counts.length;
        }
        boolean hasOnlyLedges = sections.stream().allMatch(section -> isLedge(section.get(0)));
        for (; left > 0; left--) {
            int next = -1;
            for (int i = 0; i < counts.length; i++) {
                if (counts[i] > 0 && !hasOnlyLedges && isLedge(sections.get(i).get(0))) {
                    continue;
                }
                if (next < 0 || (double) (counts[i]+1)/sections.get(i).size() < (double) (counts[next]+1)/sections.get(next).size()) {
                    next = i;
                }
            }
            counts[next]++;
        }
        return counts;
    }
}
