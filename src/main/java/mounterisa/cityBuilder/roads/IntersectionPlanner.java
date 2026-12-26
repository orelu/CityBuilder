package mounterisa.cityBuilder.roads;

import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.MultipleFacing;
import org.bukkit.block.data.type.Slab;
import org.bukkit.util.BlockVector;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Finds intersections of known roads, and works out every block that has to change to add something to them. */
public final class IntersectionPlanner {

    /** Changes has everything that has to be placed, and saved is what to remember about it. Notes are about things that didn't fit. */
    public record Plan(Map<BlockVector, BlockData> changes, SavedIntersection saved, Set<String> notes, String problem) {
        static Plan failed(String problem) {
            return new Plan(Map.of(), null, Set.of(), problem);
        }
    }

    /** Where the roads of an intersection are, for copying it. */
    public record Place(int minX, int minZ, int maxX, int maxZ, List<BlockFace> sides) {
    }

    //One of the roads that leave the intersection. The first row is the one next to it, and usable is how many rows are free and level.
    private record Arm(Road road, RoadType type, int firstRow, int step, int usable) {
        int getRow(int distance) {
            return firstRow+step*distance;
        }

        int getModX() {
            return road.direction().getModX()*step;
        }

        int getModZ() {
            return road.direction().getModZ()*step;
        }

        int toRows(int blocks) {
            return (int) Math.round(blocks*road.getRowsPerBlock());
        }
    }

    private record Box(int minX, int minZ, int maxX, int maxZ) {
        int getDistance(Box other) {
            int x = Math.max(0, Math.max(other.minX-maxX, minX-other.maxX));
            int z = Math.max(0, Math.max(other.minZ-maxZ, minZ-other.maxZ));
            return Math.max(x, z);
        }

        Box include(Box other) {
            return new Box(Math.min(minX, other.minX), Math.min(minZ, other.minZ), Math.max(maxX, other.maxX), Math.max(maxZ, other.maxZ));
        }
    }

    //Two roads that are both really there and meet.
    private record Meeting(Road first, Crossing crossing, Box box) {
    }

    private record Junction(Box box, int height, List<Arm> arms, boolean isStraight) {
    }

    //How far away the player can be from an intersection.
    private static final int MAX_DISTANCE = 10;
    private static final int MAX_HEIGHT_DIFFERENCE = 5;
    private static final int SEARCH_DISTANCE = 40;
    //Two roads that start next to each other on both sides of a third one belong to the same intersection. Roads of a grid are always further apart.
    private static final int MAX_GAP = 2;
    private static final int MAX_ARM = 8;
    //Below this, nothing can be in the way of a player.
    private static final int WALKING_HEIGHT = 3;
    //How much higher or lower the ground can be where a corner is rounded.
    private static final int MAX_CORNER_DIFFERENCE = 3;

    private final World world;
    private final RoadTypes types;
    private final RoadStorage storage;
    private final Map<Road, List<Crossing>> crossings = new HashMap<>();
    private final Set<String> notes = new TreeSet<>();
    //What this intersection looks like when it is finished.
    private final Map<BlockVector, BlockData> placed = new LinkedHashMap<>();

    private List<Road> roads;
    private RoadPlanner tools;
    private Map<BlockVector, BlockData> restored = Map.of();
    private Junction junction;
    private boolean isCovered;

    private IntersectionPlanner(World world, RoadTypes types, RoadStorage storage) {
        this.world = world;
        this.types = types;
        this.storage = storage;
    }

    /** Adds this type to the intersection that is the closest to the player. Whatever was added to it before is removed. */
    public static Plan plan(World world, int x, int y, int z, BlockFace direction, IntersectionType type, RoadTypes types, RoadStorage storage) {
        return new IntersectionPlanner(world, types, storage).plan(x, y, z, direction, type);
    }

    /** Removes everything that was added to the closest intersection. */
    public static Plan planRemoval(World world, int x, int y, int z, RoadStorage storage) {
        SavedIntersection closest = null;
        for (SavedIntersection saved : storage.getIntersections(world.getName(), x, z, MAX_DISTANCE*2)) {
            if (Math.abs(saved.y()-y) <= MAX_HEIGHT_DIFFERENCE && saved.isStillThere(world)
                    && (closest == null || saved.getDistance(x, z) < closest.getDistance(x, z))) {
                closest = saved;
            }
        }
        if (closest == null) {
            return Plan.failed("There is nothing to remove here. Stand on an intersection that was changed with /intersection.");
        }
        Map<BlockVector, BlockData> changes = new LinkedHashMap<>();
        closest.restore(world, changes);
        return new Plan(changes, closest, Set.of(), null);
    }

    /** Returns null if there is no intersection of known roads that is completely inside of this area, or if its roads are diagonal. */
    public static Place find(World world, BlockVector min, BlockVector max, RoadTypes types, RoadStorage storage) {
        IntersectionPlanner planner = new IntersectionPlanner(world, types, storage);
        int x = (min.getBlockX()+max.getBlockX())/2;
        int z = (min.getBlockZ()+max.getBlockZ())/2;
        planner.junction = planner.findJunction(x, min.getBlockY(), z);
        Junction junction = planner.junction;
        if (junction == null || !junction.isStraight() || junction.box().minX() < min.getBlockX() || junction.box().minZ() < min.getBlockZ()
                || junction.box().maxX() > max.getBlockX() || junction.box().maxZ() > max.getBlockZ()) {
            return null;
        }
        Box box = junction.box();
        return new Place(box.minX(), box.minZ(), box.maxX(), box.maxZ(), junction.arms().stream().map(IntersectionPlanner::getSide).toList());
    }

    private Plan plan(int x, int y, int z, BlockFace direction, IntersectionType type) {
        junction = findJunction(x, y, z);
        if (junction == null) {
            return Plan.failed("There is no intersection here. Stand on one where roads that were built with /road or /grid meet.");
        }
        if (junction.height()+RoadPattern.MAX_LAYER+1 >= world.getMaxHeight()) {
            return Plan.failed("This intersection is too close to the top of the world.");
        }
        Arm someArm = junction.arms().isEmpty() ? null : junction.arms().get(0);
        if (someArm == null) {
            return Plan.failed("The roads of this intersection end here, so there is no space for anything.");
        }
        int centerX = (junction.box().minX()+junction.box().maxX())/2;
        int centerZ = (junction.box().minZ()+junction.box().maxZ())/2;
        isCovered = tools.isCovered(someArm.road(), someArm.getRow(-1), junction.height(), someArm.type());

        if (type.pattern() != null) {
            String problem = placePattern(type, direction);
            if (problem != null) {
                return Plan.failed(problem);
            }
        } else {
            placeParts(type);
        }
        if (placed.isEmpty()) {
            return Plan.failed("Nothing of "+type.name()+" fits here. "+String.join(" ", notes));
        }

        //Streetlights that are in the way are removed completely.
        for (Arm arm : junction.arms()) {
            int lastRow = arm.getRow(arm.usable()+RoadPattern.MAX_LAYER);
            tools.clearThings(arm.road(), arm.type(), Math.min(arm.firstRow(), lastRow), Math.max(arm.firstRow(), lastRow),
                    block -> block.getBlockY() > junction.height() && placed.containsKey(block));
        }
        Map<BlockVector, BlockData> added = new LinkedHashMap<>(tools.getChanges());
        placed.forEach((position, data) -> {
            added.remove(position);
            added.put(position, data);
        });

        List<SavedIntersection.Change> saved = new ArrayList<>();
        added.forEach((position, data) -> {
            BlockData before = getBefore(position);
            if (!before.equals(data)) {
                saved.add(new SavedIntersection.Change(position, before, data));
            }
        });
        Map<BlockVector, BlockData> changes = new LinkedHashMap<>(restored);
        added.forEach((position, data) -> {
            changes.remove(position);
            changes.put(position, data);
        });
        changes.entrySet().removeIf(change -> getCurrent(change.getKey()).equals(change.getValue()));
        //Iron bars and fences can have connected to something next to them.
        if (changes.entrySet().stream().allMatch(change -> change.getValue() instanceof MultipleFacing && getCurrent(change.getKey()).getMaterial() == change.getValue().getMaterial())) {
            changes.clear();
        }
        return new Plan(changes, new SavedIntersection(world.getName(), centerX, junction.height(), centerZ, type.name(), saved), notes, null);
    }

    private BlockData getCurrent(BlockVector position) {
        return world.getBlockAt(position.getBlockX(), position.getBlockY(), position.getBlockZ()).getBlockData();
    }

    private BlockData getBefore(BlockVector position) {
        BlockData data = restored.get(position);
        return data != null ? data : getCurrent(position);
    }

    // ---- Finding the intersection

    //Whatever was added to intersections before is ignored, so that only the roads count.
    private Junction findJunction(int x, int y, int z) {
        List<SavedIntersection> saved = storage.getIntersections(world.getName(), x, z, SEARCH_DISTANCE).stream().filter(old -> old.isStillThere(world)).toList();
        Map<BlockVector, BlockData> allRestored = new HashMap<>();
        saved.forEach(old -> old.restore(world, allRestored));
        roads = storage.getRoads(world.getName(), new RoadStorage.Area(x-SEARCH_DISTANCE, z-SEARCH_DISTANCE, x+SEARCH_DISTANCE, z+SEARCH_DISTANCE));
        tools = RoadPlanner.forRoads(world, types, roads, allRestored);
        roads = findRealRoads(x, z);
        tools = RoadPlanner.forRoads(world, types, roads, allRestored);

        Box player = new Box(x, z, x, z);
        List<Meeting> meetings = new ArrayList<>();
        for (Road road : roads) {
            RoadStorage.Area area = RoadStorage.Area.of(road);
            if (types.get(road) == null || player.getDistance(new Box(area.minX(), area.minZ(), area.maxX(), area.maxZ())) > SEARCH_DISTANCE) {
                continue;
            }
            for (Crossing crossing : getCrossings(road)) {
                //The other way around, this only finds the road if it is really there.
                if (crossing.isMeeting() && getCrossings(crossing.old()).stream().anyMatch(other -> other.old() == road)) {
                    meetings.add(new Meeting(road, crossing, getBox(road, crossing)));
                }
            }
        }
        Meeting closest = meetings.stream().filter(meeting -> meeting.box().getDistance(player) <= MAX_DISTANCE && Math.abs(meeting.crossing().height()-y) <= MAX_HEIGHT_DIFFERENCE)
                .min(Comparator.comparingInt(meeting -> meeting.box().getDistance(player))).orElse(null);
        if (closest == null) {
            return null;
        }

        int height = closest.crossing().height();
        Set<Meeting> found = new HashSet<>(Set.of(closest));
        Box box = closest.box();
        boolean isGrowing = true;
        while (isGrowing) {
            isGrowing = false;
            for (Meeting meeting : meetings) {
                if (!found.contains(meeting) && meeting.crossing().height() == height && meeting.box().getDistance(box) <= MAX_GAP) {
                    found.add(meeting);
                    box = box.include(meeting.box());
                    isGrowing = true;
                }
            }
        }

        boolean isStraight = found.stream().noneMatch(meeting -> meeting.first().isDiagonal() || meeting.crossing().old().isDiagonal());
        if (isStraight) {
            //A road can also start in the middle of another one.
            for (Meeting meeting : found) {
                box = box.include(getFullWidth(meeting.first(), meeting.crossing().firstRow()));
            }
        }
        List<Arm> arms = new ArrayList<>();
        //Sorted from new to old, like the roads.
        for (Road road : roads) {
            int firstRow = Integer.MAX_VALUE;
            int lastRow = -1;
            for (Meeting meeting : found) {
                if (meeting.first() == road) {
                    firstRow = Math.min(firstRow, meeting.crossing().firstRow());
                    lastRow = Math.max(lastRow, meeting.crossing().lastRow());
                }
            }
            if (lastRow >= 0) {
                addArm(arms, road, firstRow-1, -1, height, found);
                addArm(arms, road, lastRow+1, 1, height, found);
            }
        }

        //Only this intersection is changed. The others stay as they are.
        Map<BlockVector, BlockData> ownRestored = new HashMap<>();
        for (SavedIntersection old : saved) {
            if (Math.abs(old.y()-height) <= MAX_HEIGHT_DIFFERENCE && new Box(old.x(), old.z(), old.x(), old.z()).getDistance(box) <= MAX_GAP) {
                old.restore(world, ownRestored);
            }
        }
        restored = ownRestored;
        tools = RoadPlanner.forRoads(world, types, roads, restored);
        return new Junction(box, height, arms, isStraight);
    }

    //Where a new road covers a part of one that was undone, the old one can look like it is still there. So this only counts the rest of it.
    private List<Road> findRealRoads(int x, int z) {
        List<Road> real = new ArrayList<>();
        //The newest one is first.
        for (Road road : roads) {
            RoadType type = types.get(road);
            int matching = 0;
            int total = 0;
            for (int row = 0; type != null && row < road.length(); row++) {
                int middleX = road.getX(row, road.width()/2);
                int middleZ = road.getZ(row, road.width()/2);
                int height = road.getHeight(row, road.width()/2);
                if (Math.max(Math.abs(middleX-x), Math.abs(middleZ-z)) > SEARCH_DISTANCE || real.stream().anyMatch(newer -> newer.contains(middleX, middleZ)
                        && Math.abs(newer.getHeightAt(middleX, middleZ)-height) <= 1)) {
                    continue;
                }
                total++;
                matching += tools.isStillThere(road, type, row, row) ? 1 : 0;
            }
            if (total > 0 && matching*2 >= total) {
                real.add(road);
            }
        }
        return real;
    }

    private List<Crossing> getCrossings(Road road) {
        return crossings.computeIfAbsent(road, key -> tools.findCrossings(road));
    }

    private static Box getBox(Road road, Crossing crossing) {
        Box box = null;
        for (int row = crossing.firstRow(); row <= crossing.lastRow(); row++) {
            for (int lane = 0; lane < road.width(); lane++) {
                int x = road.getX(row, lane);
                int z = road.getZ(row, lane);
                if (road.exists(row, lane) && crossing.old().contains(x, z)) {
                    Box block = new Box(x, z, x, z);
                    box = box == null ? block : box.include(block);
                }
            }
        }
        return box;
    }

    private static Box getFullWidth(Road road, int row) {
        Box start = new Box(road.getX(row, 0), road.getZ(row, 0), road.getX(row, 0), road.getZ(row, 0));
        Box end = new Box(road.getX(row, road.width()-1), road.getZ(row, road.width()-1), road.getX(row, road.width()-1), road.getZ(row, road.width()-1));
        return start.include(end);
    }

    private void addArm(List<Arm> arms, Road road, int firstRow, int step, int height, Set<Meeting> found) {
        RoadType type = types.get(road);
        int free = step > 0 ? road.length()-firstRow : firstRow+1;
        if (free <= 0) {
            return;
        }
        int checkedRow = firstRow+step*(Math.min(free, 3)-1);
        if (!tools.isStillThere(road, type, Math.min(firstRow, checkedRow), Math.max(firstRow, checkedRow))) {
            return;
        }
        //The space between two intersections is shared.
        for (Crossing crossing : getCrossings(road)) {
            boolean isOther = crossing.isMeeting() && found.stream().noneMatch(meeting -> meeting.first() == road && meeting.crossing() == crossing);
            int gap = step > 0 ? crossing.firstRow()-firstRow : firstRow-crossing.lastRow();
            if (isOther && gap >= 0) {
                free = Math.min(free, gap/2);
            }
        }
        int usable = 0;
        while (usable < free && isLevel(road, firstRow+step*usable, height)) {
            usable++;
        }
        int nextRow = firstRow+step*usable;
        if (nextRow >= 0 && nextRow < road.length() && !isLevel(road, nextRow, height)) {
            //There are stairs or slabs at the end.
            usable = Math.max(0, usable-(road.isDiagonal() ? 2 : 1));
        }
        Arm arm = new Arm(road, type, firstRow, step, usable);
        if (arms.stream().noneMatch(other -> other.getModX() == arm.getModX() && other.getModZ() == arm.getModZ())) {
            arms.add(arm);
        }
    }

    private static boolean isLevel(Road road, int row, int height) {
        return road.heights()[row] == height && road.isLevel(row);
    }

    private static BlockFace getSide(Arm arm) {
        return RoadPlanner.getFace(arm.getModX(), arm.getModZ());
    }

    // ---- Placing

    private void set(int x, int y, int z, BlockData data) {
        BlockVector position = new BlockVector(x, y, z);
        placed.remove(position);
        placed.put(position, data);
    }

    private void clear(int x, int z, int highest) {
        for (int y = junction.height()+1; y <= junction.height()+highest; y++) {
            set(x, y, z, Material.AIR.createBlockData());
        }
    }

    //Tunnels, and roads that go over this one.
    private boolean isBlocked(int x, int y, int z, RoadType type) {
        Material material = tools.getTerrain().getType(x, y, z);
        return Terrain.isGround(material) || y > junction.height()+1 && type.tunnelBlocks().contains(material)
                || roads.stream().anyMatch(road -> road.contains(x, z) && road.getHeightAt(x, z) > junction.height()+1
                && y >= road.getHeightAt(x, z) && types.isRoadBlock(tools.getTerrain().getType(x, road.getHeightAt(x, z), z)));
    }

    private void placeParts(IntersectionType type) {
        Map<Arm, Integer> corners = new HashMap<>();
        if (type.cornerRadius() > 0) {
            placeCorners(type.cornerRadius(), corners);
        }
        for (Arm arm : junction.arms()) {
            int corner = corners.getOrDefault(arm, 0);
            int next = corner;
            IntersectionType.Crosswalk crosswalk = type.crosswalk();
            if (crosswalk != null) {
                int first = Math.max(corner, arm.toRows(crosswalk.distance()));
                int end = first+arm.toRows(crosswalk.width());
                if (end <= arm.usable()) {
                    placeCrosswalk(arm, crosswalk, first, end);
                    next = end;
                } else {
                    notes.add("Some roads are too short or steep for a crosswalk.");
                }
            }
            IntersectionType.StopLine stopLine = type.stopLine();
            if (stopLine != null) {
                int first = next+arm.toRows(stopLine.distance());
                int end = first+arm.toRows(1)+(arm.road().isDiagonal() ? 1 : 0);
                if (end <= arm.usable()) {
                    placeStopLine(arm, type, stopLine.block(), first, end);
                } else {
                    notes.add("Some roads are too short or steep for a stop line.");
                }
            }
            if (type.trafficLight() != null && !placeTrafficLight(arm, type, corner)) {
                notes.add("There isn't enough space for some of the traffic lights.");
            }
        }
    }

    //Returns false if this isn't part of the roadway.
    private boolean isRoadway(Arm arm, int row, int lane) {
        RoadPattern pattern = tools.getPattern(arm.road(), arm.type());
        return arm.road().exists(row, lane) && !arm.road().isSidewalk(lane) && (pattern == null || !pattern.isHole(row, lane));
    }

    private void paint(Arm arm, int row, int lane, Material block) {
        int x = arm.road().getX(row, lane);
        int z = arm.road().getZ(row, lane);
        Material material = block != null ? block : RoadPlanner.pick(arm.type().roadBlocks(), x, junction.height(), z);
        clear(x, z, WALKING_HEIGHT);
        set(x, junction.height(), z, createFull(material));
    }

    private static BlockData createFull(Material material) {
        return Tag.SLABS.isTagged(material) ? RoadPlanner.createSlab(material, Slab.Type.DOUBLE) : material.createBlockData();
    }

    private void placeCrosswalk(Arm arm, IntersectionType.Crosswalk crosswalk, int first, int end) {
        for (int distance = first; distance < end; distance++) {
            for (int lane = 0; lane < arm.road().width(); lane++) {
                if (isRoadway(arm, arm.getRow(distance), lane)) {
                    int stripe = lane-arm.road().sidewalkWidth();
                    //The lanes of a diagonal road only touch at their corners.
                    boolean isStripe = (arm.road().isDiagonal() ? stripe/2 : stripe)%2 == 0;
                    paint(arm, arm.getRow(distance), lane, isStripe ? crosswalk.stripe() : crosswalk.gap());
                }
            }
        }
    }

    //If the traffic towards the intersection uses the lanes with high numbers.
    private static boolean isIncomingHigh(Arm arm, IntersectionType type) {
        return arm.step() < 0 != type.isDrivingLeft();
    }

    private static List<Integer> getIncomingLanes(Arm arm, IntersectionType type) {
        Road road = arm.road();
        List<Integer> all = new ArrayList<>();
        List<Integer> incoming = new ArrayList<>();
        for (int lane = road.sidewalkWidth(); lane < road.width()-road.sidewalkWidth(); lane++) {
            all.add(lane);
            boolean isHigh = lane > road.width()/2;
            boolean isLow = lane < (road.width()-1)/2;
            //Without a line in the middle, both halves of an even road are complete.
            if (road.width()%2 == 0) {
                isHigh = lane >= road.width()/2;
                isLow = !isHigh;
            }
            if (isIncomingHigh(arm, type) ? isHigh : isLow) {
                incoming.add(lane);
            }
        }
        return incoming.isEmpty() ? all : incoming;
    }

    private void placeStopLine(Arm arm, IntersectionType type, Material block, int first, int end) {
        for (int distance = first; distance < end; distance++) {
            for (int lane : getIncomingLanes(arm, type)) {
                if (isRoadway(arm, arm.getRow(distance), lane)) {
                    paint(arm, arm.getRow(distance), lane, block);
                }
            }
        }
    }

    private boolean placeTrafficLight(Arm arm, IntersectionType type, int distance) {
        IntersectionType.TrafficLight light = type.trafficLight();
        Road road = arm.road();
        boolean isHigh = isIncomingHigh(arm, type);
        int outside = road.sidewalkWidth() > 0 ? 0 : 1;
        int lane = isHigh ? road.width()-1+outside : -outside;
        int inwards = isHigh ? -1 : 1;
        if (!road.exists(arm.getRow(distance), lane)) {
            distance++;
        }
        int row = arm.getRow(distance);
        if (isCovered || row < 0 || row >= road.length() || !isLevel(road, row, junction.height())) {
            return false;
        }

        List<Integer> lanes = getIncomingLanes(arm, type);
        int armLength = Math.clamp(Math.abs(lanes.get(lanes.size()/2)-lane), 1, MAX_ARM);
        int x = road.getX(row, lane);
        int z = road.getZ(row, lane);
        //Like the arms of streetlights, these can't be diagonal.
        BlockFace face = road.isDiagonal() ? RoadPlanner.getFace(0, road.direction().getModX()*inwards)
                : RoadPlanner.getFace(road.getX(row, lane+inwards)-x, road.getZ(row, lane+inwards)-z);
        int height = junction.height();
        int top = height+light.height();

        Map<BlockVector, BlockData> blocks = new LinkedHashMap<>();
        for (int y = height+1; y < top; y++) {
            blocks.put(new BlockVector(x, y, z), light.pole().createBlockData());
        }
        blocks.put(new BlockVector(x, top, z), RoadPlanner.connect(light.pole().createBlockData(), true, face));
        for (int i = 1; i <= armLength; i++) {
            BlockData data = light.pole().createBlockData();
            blocks.put(new BlockVector(x+i*face.getModX(), top, z+i*face.getModZ()), i == armLength ? RoadPlanner.connect(data, false, face.getOppositeFace())
                    : RoadPlanner.connect(data, false, face, face.getOppositeFace()));
        }
        for (int i = 0; i < light.lights().size(); i++) {
            blocks.put(new BlockVector(x+armLength*face.getModX(), top-1-i, z+armLength*face.getModZ()), light.lights().get(i).createBlockData());
        }
        if (blocks.keySet().stream().anyMatch(block -> isBlocked(block.getBlockX(), block.getBlockY(), block.getBlockZ(), arm.type()))) {
            return false;
        }
        //Without a sidewalk, the pole is next to the road, where a building can be.
        if (road.sidewalkWidth() == 0 && !isFreeForPole(x, z, top, arm.type().streetlight())) {
            return false;
        }
        //The pole needs a full block below it.
        List<Material> base = road.sidewalkWidth() > 0 ? RoadPlanner.getSidewalkBlocks(arm.type()) : arm.type().roadBlocks();
        set(x, height, z, createFull(RoadPlanner.pick(base, x, height, z)));
        blocks.forEach((position, data) -> set(position.getBlockX(), position.getBlockY(), position.getBlockZ(), data));
        return true;
    }

    //Streetlights are removed if they are in the way.
    private boolean isFreeForPole(int x, int z, int top, StreetlightStyle streetlight) {
        for (int y = junction.height()+1; y <= top; y++) {
            Material material = tools.getTerrain().getType(x, y, z);
            boolean isStreetlight = streetlight != null && (material == streetlight.pole() || material == streetlight.light());
            if (material.isSolid() && !isStreetlight && !Tag.LEAVES.isTagged(material)) {
                return false;
            }
        }
        return true;
    }

    // ---- Rounded corners

    //Used gets how many rows of each arm are part of a corner.
    private void placeCorners(int maxRadius, Map<Arm, Integer> used) {
        if (!junction.isStraight()) {
            notes.add("Only the corners of straight roads can be rounded.");
            return;
        }
        for (Arm arm : junction.arms()) {
            for (Arm other : junction.arms()) {
                if (arm.getModZ() == 0 || other.getModX() == 0) {
                    continue;
                }
                int radius = maxRadius;
                while (radius >= 2 && !placeCorner(arm, other, radius)) {
                    radius--;
                }
                if (radius >= 2) {
                    used.merge(arm, Math.max(0, radius-other.road().sidewalkWidth()), Math::max);
                    used.merge(other, Math.max(0, radius-arm.road().sidewalkWidth()), Math::max);
                }
                if (radius < 2) {
                    notes.add("Some corners can't be rounded, as a road is too steep there or something is next to it.");
                } else if (radius < maxRadius) {
                    notes.add("Some corners are less round, as there isn't enough space.");
                }
            }
        }
    }

    //The curb is a quarter of a circle, with the sidewalk around it. The first arm goes along z and the second one along x. Returns false if it doesn't fit.
    private boolean placeCorner(Arm alongZ, Arm alongX, int radius) {
        Road roadZ = alongZ.road();
        Road roadX = alongX.road();
        //The outermost row of a corner is only sidewalk, so there can be stairs next to it.
        if (radius-roadX.sidewalkWidth() > alongZ.usable()+1 || radius-roadZ.sidewalkWidth() > alongX.usable()+1) {
            return false;
        }
        int sideX = alongX.getModX();
        int sideZ = alongZ.getModZ();
        int edgeX = getRoadwayEdge(alongZ, sideX, true);
        int edgeZ = getRoadwayEdge(alongX, sideZ, false);
        RoadType sidewalkType = roadZ.sidewalkWidth() >= roadX.sidewalkWidth() ? alongZ.type() : alongX.type();
        int sidewalkWidth = Math.max(roadZ.sidewalkWidth(), roadX.sidewalkWidth());

        int height = junction.height();
        Map<BlockVector, BlockData> blocks = new LinkedHashMap<>();
        for (int i = 0; i < radius; i++) {
            for (int j = 0; j < radius; j++) {
                double distance = Math.hypot(radius-i-0.5, radius-j-0.5);
                boolean isRoad = distance > radius;
                //A bit wider, so that the sidewalk has no gaps.
                if (!isRoad && (sidewalkWidth == 0 || distance <= radius-sidewalkWidth-0.5)) {
                    continue;
                }
                int x = edgeX+sideX*(i+1);
                int z = edgeZ+sideZ*(j+1);
                boolean isOutside = !roadZ.contains(x, z) && !roadX.contains(x, z);
                if (isOutside && !isFreeGround(x, z, MAX_CORNER_DIFFERENCE)) {
                    return false;
                }
                boolean isSteep = roadZ.contains(x, z) && !roadX.contains(x, z) && j-roadX.sidewalkWidth() >= alongZ.usable()
                        || roadX.contains(x, z) && !roadZ.contains(x, z) && i-roadZ.sidewalkWidth() >= alongX.usable();
                if (isSteep) {
                    if (isRoad) {
                        return false;
                    }
                    //This is already a sidewalk.
                    continue;
                }
                if (isOutside) {
                    fillCorner(blocks, x, z);
                }
                for (int y = height+1; y <= height+(isOutside ? RoadPlanner.CLEARANCE : 1); y++) {
                    blocks.put(new BlockVector(x, y, z), Material.AIR.createBlockData());
                }
                Material block = RoadPlanner.pick(isRoad ? alongZ.type().roadBlocks() : RoadPlanner.getSidewalkBlocks(sidewalkType), x, height, z);
                blocks.put(new BlockVector(x, height, z), createFull(block));
                if (!isRoad && sidewalkType.hasRaisedSidewalk()) {
                    blocks.put(new BlockVector(x, height+1, z), RoadPlanner.createSlab(block, Slab.Type.BOTTOM));
                }
            }
        }
        //What is already there doesn't have to be placed again, as this would also remove streetlights.
        blocks.entrySet().removeIf(block -> tools.getTerrain().getType(block.getKey().getBlockX(), block.getKey().getBlockY(), block.getKey().getBlockZ())
                == block.getValue().getMaterial() && getBefore(block.getKey()).equals(block.getValue()));
        blocks.forEach((position, data) -> set(position.getBlockX(), position.getBlockY(), position.getBlockZ(), data));
        return true;
    }

    //The x or z of the outermost block of the roadway on this side.
    private static int getRoadwayEdge(Arm arm, int side, boolean isX) {
        Road road = arm.road();
        int first = isX ? road.getX(arm.firstRow(), road.sidewalkWidth()) : road.getZ(arm.firstRow(), road.sidewalkWidth());
        int last = isX ? road.getX(arm.firstRow(), road.width()-1-road.sidewalkWidth()) : road.getZ(arm.firstRow(), road.width()-1-road.sidewalkWidth());
        return side > 0 ? Math.max(first, last) : Math.min(first, last);
    }

    //Buildings, trees, hills and other roads stay.
    private boolean isFreeGround(int x, int z) {
        return isFreeGround(x, z, 1);
    }

    //So that the corner isn't in the air if the ground is lower.
    private void fillCorner(Map<BlockVector, BlockData> blocks, int x, int z) {
        int surface = tools.getTerrain().findSurface(x, z, junction.height());
        Material ground = tools.getTerrain().getType(x, surface, z);
        for (int y = surface+1; y < junction.height(); y++) {
            blocks.put(new BlockVector(x, y, z), (Terrain.isFluid(ground) ? Material.DIRT : Terrain.getFilling(ground)).createBlockData());
        }
    }

    private boolean isFreeGround(int x, int z, int maxDifference) {
        int height = junction.height();
        int surface = tools.getTerrain().findSurface(x, z, height);
        if (Math.abs(surface-height) > maxDifference || roads.stream().anyMatch(road -> road.contains(x, z) && Math.abs(road.getHeightAt(x, z)-height) <= RoadPlanner.CLEARANCE)
                && types.isRoadBlock(tools.getTerrain().getType(x, height, z))) {
            return false;
        }
        for (int y = surface+1; y <= height+RoadPlanner.CLEARANCE; y++) {
            Material material = tools.getTerrain().getType(x, y, z);
            if (material.isSolid() && !Tag.LEAVES.isTagged(material)) {
                return false;
            }
        }
        return true;
    }

    // ---- Copied intersections

    //Returns what is wrong, or null.
    private String placePattern(IntersectionType type, BlockFace playerDirection) {
        IntersectionPattern pattern = type.pattern();
        if (!junction.isStraight()) {
            return type.name()+" was copied from another intersection, so it can't be used where roads are diagonal.";
        }
        Box box = junction.box();
        List<BlockFace> sides = junction.arms().stream().map(IntersectionPlanner::getSide).toList();
        for (int i = 0; i < 4; i++) {
            int turns = Math.floorMod(RoadPattern.getTurns(playerDirection)+i, 4);
            BlockFace direction = IntersectionPattern.turn(BlockFace.NORTH, turns);
            int sizeX = box.maxX()-box.minX()+1;
            int sizeZ = box.maxZ()-box.minZ()+1;
            boolean isAlongX = direction.getModX() != 0;
            Set<BlockFace> turned = new HashSet<>();
            pattern.sides().forEach(side -> turned.add(IntersectionPattern.turn(side, turns)));
            if (pattern.roadWidth() == (isAlongX ? sizeZ : sizeX) && pattern.otherRoadWidth() == (isAlongX ? sizeX : sizeZ) && turned.equals(new HashSet<>(sides))) {
                placePattern(pattern, direction);
                return null;
            }
        }
        return type.name()+" was made for "+pattern.sides().size()+" roads that meet, "+pattern.roadWidth()+" and "+pattern.otherRoadWidth()+" wide. Here, "
                +sides.size()+" roads meet, "+(box.maxX()-box.minX()+1)+" and "+(box.maxZ()-box.minZ()+1)+" wide.";
    }

    private void placePattern(IntersectionPattern pattern, BlockFace direction) {
        RoadPattern blocks = pattern.blocks().turnTo(direction);
        Box box = junction.box();
        int aheadX = direction.getModX();
        int aheadZ = direction.getModZ();
        int rightX = -aheadZ;
        int rightZ = aheadX;
        //Where the first row and lane of the intersection are.
        int startX = aheadX+rightX > 0 ? box.minX() : box.maxX();
        int startZ = aheadZ+rightZ > 0 ? box.minZ() : box.maxZ();
        int highest = isCovered ? WALKING_HEIGHT : RoadPattern.MAX_LAYER;

        for (int row = 0; row < blocks.length(); row++) {
            for (int lane = 0; lane < blocks.width(); lane++) {
                int ahead = row-pattern.firstRow();
                int right = lane-pattern.firstLane();
                int x = startX+ahead*aheadX+right*rightX;
                int z = startZ+ahead*aheadZ+right*rightZ;
                int outsideX = Math.max(box.minX()-x, x-box.maxX());
                int outsideZ = Math.max(box.minZ()-z, z-box.maxZ());
                if (!isUsable(x < box.minX() ? BlockFace.WEST : BlockFace.EAST, outsideX) || !isUsable(z < box.minZ() ? BlockFace.NORTH : BlockFace.SOUTH, outsideZ)) {
                    notes.add("Some roads are too short or steep, so the outer part was left out there.");
                    continue;
                }
                boolean isCorner = outsideX > 0 && outsideZ > 0;
                if (isCorner && !blocks.isHole(row, lane) && !isFreeGround(x, z)) {
                    notes.add("There is something in the way next to the roads, so not everything was placed.");
                    continue;
                }
                placeColumn(blocks, row, lane, x, z, highest, isCorner);
            }
        }
    }

    private boolean isUsable(BlockFace side, int distance) {
        return distance <= 0 || junction.arms().stream().noneMatch(arm -> getSide(arm) == side && distance > arm.usable());
    }

    private void placeColumn(RoadPattern blocks, int row, int lane, int x, int z, int highest, boolean isCorner) {
        int height = junction.height();
        RoadType type = junction.arms().get(0).type();
        if (!blocks.isHole(row, lane)) {
            set(x, height, z, blocks.get(row, lane, 0));
        } else if (isCorner && tools.getTerrain().findSurface(x, z, height) != height) {
            //Things that stand on the ground would be inside of it or in the air.
            return;
        }
        for (int layer = 1; layer <= highest; layer++) {
            BlockData data = layer < blocks.layers() ? blocks.get(row, lane, layer) : null;
            if (data == null && isCorner && blocks.isHole(row, lane) || isBlocked(x, height+layer, z, type)) {
                continue;
            }
            set(x, height+layer, z, data == null ? Material.AIR.createBlockData() : data);
        }
    }
}
