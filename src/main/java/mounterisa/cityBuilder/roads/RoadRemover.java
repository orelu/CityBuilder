package mounterisa.cityBuilder.roads;

import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Lantern;
import org.bukkit.util.BlockVector;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Works out how to remove a road. The blocks from before it was built are used where they are known, and otherwise the ground next to the road.
 * Nothing is deleted from the storage, as this can be undone. Roads that aren't there anymore are ignored anyway.
 */
public final class RoadRemover {

    /** Repaired is how many other roads met this one. Intersections is how many of them had something that was added with /intersection. */
    public record Plan(Road road, Map<BlockVector, BlockData> changes, int repaired, int intersections, boolean isGroundKnown, String problem) {
        static Plan failed(String problem) {
            return new Plan(null, Map.of(), 0, 0, true, problem);
        }
    }

    //A place on the ground next to the road.
    private record Ground(int height, Material block) {
    }

    //Roads with at least this much height between them don't meet.
    private static final int BRIDGE_HEIGHT = 7;
    //Trees that were cleared can be this far away.
    private static final int MARGIN = 30;
    private static final int MAX_SIDE = 8;
    private static final int MAX_HILL = 16;
    //There is always at least this much space in a tunnel.
    private static final int TUNNEL_SPACE = 3;
    private static final int MAX_TUNNEL = 11;

    private final World world;
    private final RoadTypes types;
    private final RoadStorage storage;
    //If each row of a road is in a tunnel.
    private final Map<Road, Map<Integer, Boolean>> tunnels = new HashMap<>();
    //Everything that is different when the road is gone.
    private final Map<BlockVector, BlockData> result = new HashMap<>();

    private Road road;
    private List<Road> known = List.of();
    private final List<Road> removed = new ArrayList<>();
    //The other roads that are really there, from new to old.
    private final List<Road> others = new ArrayList<>();
    private final Set<Road> newerOthers = new HashSet<>();

    private RoadRemover(World world, RoadTypes types, RoadStorage storage) {
        this.world = world;
        this.types = types;
        this.storage = storage;
    }

    /** Removes the road that a player is standing on. */
    public static Plan plan(World world, int x, int y, int z, RoadTypes types, RoadStorage storage) {
        return new RoadRemover(world, types, storage).plan(x, y, z);
    }

    private Plan plan(int x, int y, int z) {
        String problem = findRoad(x, y, z);
        if (problem != null) {
            return Plan.failed(problem);
        }

        RoadStorage.Area area = RoadStorage.Area.of(road);
        int centerX = (area.minX()+area.maxX())/2;
        int centerZ = (area.minZ()+area.maxZ())/2;
        int distance = Math.max(area.maxX()-area.minX(), area.maxZ()-area.minZ())/2+MARGIN;
        Map<BlockVector, BlockData> allRestored = new HashMap<>();
        int intersections = 0;
        for (SavedIntersection saved : storage.getIntersections(world.getName(), centerX, centerZ, distance)) {
            if (saved.isStillThere(world)) {
                saved.restore(world, allRestored);
                //The center can be next to the road, if it only starts there.
                if (road.getDistance(saved.x(), saved.z()) <= 3 && Math.abs(getHeight(road, saved.x(), saved.z())-saved.y()) < BRIDGE_HEIGHT) {
                    saved.restore(world, result);
                    intersections++;
                }
            }
        }

        known = storage.getRoads(world.getName(), area);
        sortRoads(RoadPlanner.forRoads(world, types, known, allRestored));
        List<RoadBlocks> history = storage.getRoadBlocks(world.getName(),
                new RoadStorage.Area(area.minX()-MARGIN, area.minZ()-MARGIN, area.maxX()+MARGIN, area.maxZ()+MARGIN));
        if (!restoreGround(history)) {
            return Plan.failed("The blocks from before this road was built can't be read. The console shows what is wrong.");
        }
        boolean isGroundKnown = !fillGround(history);
        clearStreetlights();
        int repaired = repairOthers(history);

        result.entrySet().removeIf(change -> getCurrent(change.getKey()).equals(change.getValue()));
        return new Plan(road, sortChanges(), repaired, intersections, isGroundKnown, null);
    }

    // ---- Finding roads

    private String findRoad(int x, int y, int z) {
        Map<BlockVector, BlockData> restored = new HashMap<>();
        for (SavedIntersection saved : storage.getIntersections(world.getName(), x, z, 40)) {
            if (saved.isStillThere(world)) {
                saved.restore(world, restored);
            }
        }
        List<Road> close = storage.getRoads(world.getName(), new RoadStorage.Area(x, z, x, z));
        RoadPlanner tools = RoadPlanner.forRoads(world, types, close, restored);
        for (Road other : close) {
            RoadType type = types.get(other);
            if (type == null || !other.contains(x, z) || Math.abs(getHeight(other, x, z)-y) > 2) {
                continue;
            }
            int row = other.getRow(x, z);
            if (!tools.isStillThere(other, type, Math.max(0, row-2), Math.min(other.length()-1, row+2))) {
                continue;
            }
            if (road != null && !road.isParallelTo(other)) {
                return "Several roads meet here. Stand on the one you want to remove, a few blocks away from the intersection.";
            }
            //A shorter one in the same place is a part of it.
            if (road == null || other.length() > road.length()) {
                road = other;
            }
        }
        return road == null ? "There is no road here. Stand on one that was built with /road or /grid." : null;
    }

    private void sortRoads(RoadPlanner tools) {
        boolean isNewer = true;
        for (Road other : known) {
            if (other.isSamePlace(road)) {
                removed.add(other);
                isNewer = false;
                continue;
            }
            if (others.stream().anyMatch(other::isSamePlace) || !isThere(tools, other)) {
                continue;
            }
            if (isPartOf(other, road)) {
                removed.add(other);
                continue;
            }
            //It was undone or replaced, but the newer road looks the same.
            if (others.stream().anyMatch(newer -> isPartOf(other, newer))) {
                continue;
            }
            others.add(other);
            if (isNewer) {
                newerOthers.add(other);
            }
        }
    }

    //If most of it is in the same place as another road.
    private static boolean isPartOf(Road other, Road road) {
        if (!other.isParallelTo(road)) {
            return false;
        }
        int inside = 0;
        for (int row = 0; row < other.length(); row++) {
            int x = other.getX(row, other.width()/2);
            int z = other.getZ(row, other.width()/2);
            if (road.contains(x, z) && Math.abs(getHeight(road, x, z)-getHeight(other, x, z)) <= 1) {
                inside++;
            }
        }
        return inside*2 >= other.length();
    }

    //Only looks at the part close to the road, but not at what is below or above it.
    private boolean isThere(RoadPlanner tools, Road other) {
        RoadType type = types.get(other);
        if (type == null) {
            return false;
        }
        int matching = 0;
        int total = 0;
        int matchingInside = 0;
        int inside = 0;
        for (int row = 0; row < other.length(); row++) {
            int x = other.getX(row, other.width()/2);
            int z = other.getZ(row, other.width()/2);
            int distance = road.getDistance(x, z);
            if (distance > 10 || others.stream().anyMatch(newer -> newer.contains(x, z) && Math.abs(getHeight(newer, x, z)-getHeight(other, x, z)) <= 1)) {
                continue;
            }
            boolean isThere = tools.isStillThere(other, type, row, row);
            if (distance > 0) {
                total++;
                matching += isThere ? 1 : 0;
            } else {
                inside++;
                matchingInside += isThere ? 1 : 0;
            }
        }
        return total > 0 ? matching*2 >= total : other.isParallelTo(road) && inside > 0 && matchingInside*2 >= inside;
    }

    private static int getHeight(Road road, int x, int z) {
        return road.getHeightAt(x, z);
    }

    private boolean isMeeting(Road other, int x, int z) {
        return Math.abs(getHeight(other, x, z)-getHeight(road, x, z)) < BRIDGE_HEIGHT;
    }

    //Blocks that belong to another road.
    private boolean isKept(int x, int y, int z) {
        for (Road other : others) {
            //If a road was built on top of a part of another one, that part comes back.
            if (!other.contains(x, z) || other.isParallelTo(road) && !newerOthers.contains(other)) {
                continue;
            }
            int height = getHeight(other, x, z);
            if (y > height+TUNNEL_SPACE && isMeeting(other, x, z) && isInTunnel(other, other.getRow(x, z))) {
                //The ceiling of the removed road is replaced by the one from before.
                continue;
            }
            if (isMeeting(other, x, z) || (height > getHeight(road, x, z) ? y >= height : y < height+BRIDGE_HEIGHT)) {
                return true;
            }
        }
        return false;
    }

    private boolean isInTunnel(Road other, int row) {
        return tunnels.computeIfAbsent(other, key -> new HashMap<>()).computeIfAbsent(row, key ->
                RoadPlanner.forRoads(world, types, List.of(), Map.of()).isCovered(other, row, other.heights()[row], types.get(other)));
    }

    private boolean isRemoved(Road other) {
        return removed.stream().anyMatch(other::isSamePlace);
    }

    // ---- The ground

    private BlockData getCurrent(BlockVector position) {
        return world.getBlockAt(position.getBlockX(), position.getBlockY(), position.getBlockZ()).getBlockData();
    }

    private BlockData getResult(BlockVector position) {
        BlockData data = result.get(position);
        return data != null ? data : getCurrent(position);
    }

    //Blocks that somebody changed since then stay. Grass can grow on dirt, and fences can connect to something else.
    private static boolean isSame(BlockData current, RoadBlocks.Change change) {
        Material after = change.after().getMaterial();
        if (after == change.before().getMaterial()) {
            return current.equals(change.after());
        }
        return current.getMaterial() == after || after == Material.DIRT && current.getMaterial() == Material.GRASS_BLOCK;
    }

    private boolean isOnRoad(BlockVector position) {
        return road.contains(position.getBlockX(), position.getBlockZ());
    }

    //Another road can have changed the height of this one, with the walls of its tunnels.
    private boolean isHeightChange(Road other, BlockVector position) {
        int distance = other.getDistance(position.getBlockX(), position.getBlockZ());
        return isOnRoad(position) ? distance > 0 : distance > 1 && road.getDistance(position.getBlockX(), position.getBlockZ()) == 1;
    }

    //Raised sidewalks were removed where the other road continued.
    private boolean isClearedSidewalk(Road old, RoadBlocks.Change change) {
        BlockVector position = change.position();
        RoadType type = types.get(old);
        return type != null && isOnRoad(position) && position.getBlockY() == getHeight(road, position.getBlockX(), position.getBlockZ())+1
                && type.getSurfaceBlocks().contains(change.after().getMaterial()) && getResult(position).getMaterial().isAir();
    }

    //Where the surface is still like it was built. Its height can have been different then than it is now.
    private Set<List<Integer>> findSurfaces(RoadBlocks blocks) throws IOException {
        Set<List<Integer>> surfaces = new HashSet<>();
        RoadType type = types.get(blocks.road());
        if (type != null) {
            for (RoadBlocks.Change change : blocks.read(position -> blocks.road().contains(position.getBlockX(), position.getBlockZ()))) {
                Material after = change.after().getMaterial();
                if (type.getSurfaceBlocks().contains(after) && getResult(change.position()).getMaterial() == after) {
                    surfaces.add(List.of(change.position().getBlockX(), change.position().getBlockZ()));
                }
            }
        }
        return surfaces;
    }

    //For positions next to a road, this looks at the closest block of it.
    //If nothing was changed there when the road was built, it had the same block.
    private boolean isSurfaceOf(Road old, int x, int z, Set<List<Integer>> surfaces, Set<BlockVector> changed) {
        RoadType type = types.get(old);
        int row = Math.clamp(old.getRow(x, z), 0, old.length()-1);
        int lane = Math.clamp(old.getLane(x, z), 0, old.width()-1);
        BlockVector surface = new BlockVector(old.getX(row, lane), old.getHeight(row, lane), old.getZ(row, lane));
        return type != null && (surfaces.contains(List.of(surface.getBlockX(), surface.getBlockZ())) || type.getSurfaceBlocks().contains(getResult(surface).getMaterial()) || !changed.contains(surface) && isSurface(surface));
    }

    //If the height of another road was changed for this one, but that road isn't there anymore.
    private boolean isPartOfGoneRoad(RoadBlocks.Change change) {
        int x = change.position().getBlockX();
        int z = change.position().getBlockZ();
        Material before = change.before().getMaterial();
        return !road.contains(x, z) && known.stream().anyMatch(other -> {
            RoadType type = types.get(other);
            //The walls of tunnels are next to the road.
            boolean isTunnel = type != null && (type.tunnelBlocks().contains(before) && !Terrain.isGround(before) || before == type.tunnelLight());
            if (type == null || other.getDistance(x, z) > (isTunnel ? 1 : 0) || isRemoved(other) || others.stream().anyMatch(other::isSamePlace)) {
                return false;
            }
            if (isTunnel) {
                return true;
            }
            //The space above it was filled if it became higher.
            return before.isAir() ? !change.after().getMaterial().isAir() && change.position().getBlockY() < getHeight(other, x, z) : (type.getSurfaceBlocks().contains(before) || type.streetlight() != null && (before == type.streetlight().pole() || before == type.streetlight().light()));
        });
    }

    //A streetlight or the block below it.
    private static boolean isLight(Set<BlockVector> lights, BlockVector position) {
        return lights.contains(position) || lights.contains(new BlockVector(position.getBlockX(), position.getBlockY()+1, position.getBlockZ()));
    }

    private Set<BlockVector> findStreetlights() {
        RoadPlanner lights = RoadPlanner.forRoads(world, types, known, new HashMap<>(result));
        lights.clearThings(road, types.get(road), 0, road.length()-1, block -> !isKept(block.getBlockX(), block.getBlockY(), block.getBlockZ()));
        return new HashSet<>(lights.getChanges().keySet());
    }

    //The surface can look different than when it was built, after an intersection was added or removed.
    private boolean isSurface(BlockVector position) {
        int x = position.getBlockX();
        int z = position.getBlockZ();
        int layer = position.getBlockY()-getHeight(road, x, z);
        return road.contains(x, z) && (layer == 0 || layer == 1) && types.get(road).getSurfaceBlocks().contains(getResult(position).getMaterial());
    }

    //Goes back in time, through everything that was built here. If another road that isn't there anymore was below this one, it doesn't come back.
    private boolean restoreGround(List<RoadBlocks> history) {
        try {
            Set<BlockVector> positions = new HashSet<>();
            Set<BlockVector> started = new HashSet<>();
            Set<BlockVector> changed = new HashSet<>();
            Set<BlockVector> lights = findStreetlights();
            //If the history got to when the road was built.
            boolean[] isStarted = {false};
            for (RoadBlocks blocks : history) {
                boolean isRemoved = isRemoved(blocks.road());
                boolean isOther = others.stream().anyMatch(other -> other.isSamePlace(blocks.road()));
                //If two roads used the same block where they met, only the older one has the ground from before.
                blocks.read(position -> (isRemoved || (isOther ? isHeightChange(blocks.road(), position) : isOnRoad(position) || isLight(lights, position))) && !isKept(position.getBlockX(), position.getBlockY(), position.getBlockZ())).forEach(change -> {
                    positions.add(change.position());
                    if (isOther || isOnRoad(change.position()) || isLight(lights, change.position())) {
                        started.add(change.position());
                    }
                });
            }
            for (RoadBlocks blocks : history) {
                boolean isRemoved = isRemoved(blocks.road());
                boolean isOther = others.stream().anyMatch(other -> other.isSamePlace(blocks.road()));
                Map<List<Integer>, Boolean> wasThere = new HashMap<>();
                List<RoadBlocks.Change> changes = blocks.read(positions::contains);
                if (!isRemoved && !isOther && isStarted[0]) {
                    //What a newer road changed on this one stayed when it was removed.
                    //If that road was already gone when the newer one was built, its blocks don't count.
                    Set<List<Integer>> surfaces = findSurfaces(blocks);
                    changes.removeIf(change -> !wasThere.computeIfAbsent(List.of(change.position().getBlockX(), change.position().getBlockZ()),
                            column -> isSurfaceOf(blocks.road(), column.get(0), column.get(1), surfaces, changed)));
                }
                isStarted[0] |= isRemoved;
                for (RoadBlocks.Change change : changes) {
                    BlockVector position = change.position();
                    boolean isPlacedLater = !isOther && !changed.contains(position) && (isSurface(position) || isClearedSidewalk(blocks.road(), change)
                            || lights.contains(position));
                    if (!isSame(getResult(position), change) && !isPlacedLater || isRemoved && isPartOfGoneRoad(change)) {
                        continue;
                    }
                    if (isRemoved || (!isOther || isHeightChange(blocks.road(), position)) && started.contains(position)) {
                        result.put(position, change.before());
                        started.add(position);
                        changed.add(position);
                    } else if (isOther) {
                        positions.remove(position);
                    }
                }
            }
            restoreBelowGoneRoads(history, positions);
            clearSidewalks(history, changed);
            return true;
        } catch (IOException | RuntimeException e) {
            storage.warn("Could not read the blocks from before a road was built.", e);
            return false;
        }
    }

    //Where the block from before belonged to an older road that is gone too, this looks for what was there before that road.
    private void restoreBelowGoneRoads(List<RoadBlocks> history, Set<BlockVector> positions) throws IOException {
        Map<BlockVector, RoadBlocks.Change> newer = new HashMap<>();
        for (RoadBlocks blocks : history) {
            boolean isRemoved = isRemoved(blocks.road());
            if (!isRemoved && (types.get(blocks.road()) == null || others.stream().anyMatch(other -> other.isSamePlace(blocks.road())))) {
                continue;
            }
            for (RoadBlocks.Change change : blocks.read(positions::contains)) {
                RoadBlocks.Change later = newer.get(change.position());
                if (later == null) {
                    if (isRemoved) {
                        newer.put(change.position(), change);
                    }
                    continue;
                }
                Material left = getResult(change.position()).getMaterial();
                Material between = later.before().getMaterial();
                if (change.after().getMaterial() == between && change.before().getMaterial() != between
                        && (left == between || left == later.after().getMaterial())) {
                    result.put(change.position(), change.before());
                    newer.put(change.position(), new RoadBlocks.Change(change.position(), change.before(), change.before()));
                }
            }
        }
    }

    //Raised sidewalks can have been placed later too, when an intersection was removed. There was nothing on the road there before.
    private void clearSidewalks(List<RoadBlocks> history, Set<BlockVector> changed) {
        if (history.stream().noneMatch(blocks -> blocks.road().isSamePlace(road))) {
            return;
        }
        for (int row = 0; row < road.length(); row++) {
            for (int lane = 0; lane < road.width(); lane++) {
                BlockVector position = new BlockVector(road.getX(row, lane), road.getHeight(row, lane)+1, road.getZ(row, lane));
                if (road.exists(row, lane) && !changed.contains(position) && isSurface(position)
                        && !isKept(position.getBlockX(), position.getBlockY(), position.getBlockZ())) {
                    result.put(position, Material.AIR.createBlockData());
                }
            }
        }
    }

    //For roads from before their blocks were saved. Returns false if there was nothing to do.
    private boolean fillGround(List<RoadBlocks> history) {
        List<Road> unknown = known.stream().filter(other -> types.get(other) != null && others.stream().noneMatch(other::isSamePlace)
                && history.stream().noneMatch(blocks -> blocks.road().isSamePlace(other))).toList();
        if (unknown.isEmpty()) {
            return false;
        }
        boolean isRoadUnknown = unknown.stream().anyMatch(other -> other.isSamePlace(road));
        RoadType type = types.get(road);
        if (isRoadUnknown) {
            RoadPlanner lights = RoadPlanner.forRoads(world, types, known, result);
            lights.clearThings(road, type, 0, road.length()-1, block -> !isKept(block.getBlockX(), block.getBlockY(), block.getBlockZ()));
            lights.getChanges().forEach(result::putIfAbsent);
        }

        Terrain terrain = new Terrain(world, types, new HashMap<>(result));
        Map<BlockVector, BlockData> filled = new HashMap<>();
        //The poles of streetlights can be next to the road.
        int side = isRoadUnknown && road.sidewalkWidth() == 0 && type.streetlight() != null ? 1 : 0;
        boolean isFilled = false;
        for (int row = 0; row < road.length(); row++) {
            Ground left = findGround(terrain, row, true);
            Ground right = findGround(terrain, row, false);
            boolean isTunnel = isTunnel(terrain, row, type);
            for (int lane = -side; lane < road.width()+side; lane++) {
                int x = road.getX(row, lane);
                int z = road.getZ(row, lane);
                if (!road.exists(row, lane) || others.stream().anyMatch(other -> other.contains(x, z) && isMeeting(other, x, z))) {
                    continue;
                }
                boolean isOutside = lane < 0 || lane >= road.width();
                if (isOutside && !road.isEvery(type.streetlightSpacing(), row, lane)) {
                    continue;
                }
                for (Road old : unknown) {
                    int height = isOutside ? road.getHeight(row, lane) : old.contains(x, z) ? getHeight(old, x, z) : Integer.MIN_VALUE;
                    if (height != Integer.MIN_VALUE && types.get(old).getSurfaceBlocks().contains(terrain.getType(x, height, z))
                            && Math.abs(height-road.getHeight(row, lane)) < BRIDGE_HEIGHT) {
                        fillColumn(terrain, filled, x, height, z, types.get(old), getGround(left, right, lane), isTunnel);
                        isFilled = true;
                        break;
                    }
                }
            }
            for (int lane : new int[]{-1, road.width()}) {
                if (isTunnel && isRoadUnknown && road.exists(row, lane)) {
                    fillWall(terrain, filled, road.getX(row, lane), road.getHeight(row, lane), road.getZ(row, lane), type);
                }
            }
        }
        filled.forEach((position, data) -> {
            if (!isKept(position.getBlockX(), position.getBlockY(), position.getBlockZ())) {
                result.put(position, data);
            }
        });
        return isFilled;
    }

    //Some can have been placed later, when an intersection was removed.
    private void clearStreetlights() {
        Terrain terrain = new Terrain(world, types, new HashMap<>(result));
        for (BlockVector position : findStreetlights()) {
            result.put(position, Material.AIR.createBlockData());
            int x = position.getBlockX();
            int z = position.getBlockZ();
            int height = getHeight(road, x, z);
            BlockVector base = new BlockVector(x, height, z);
            //Without a sidewalk, they stand on a block next to the road.
            if (position.getBlockY() == height+1 && !road.contains(x, z) && types.get(road).roadBlocks().contains(getResult(base).getMaterial())) {
                Ground ground = findGround(terrain, Math.clamp(road.getRow(x, z), 0, road.length()-1), road.getLane(x, z) < 0);
                result.put(base, (ground == null || ground.height() < height ? Material.AIR : ground.block()).createBlockData());
            }
        }
    }

    private boolean isTunnel(Terrain terrain, int row, RoadType type) {
        int x = road.getX(row, road.width()/2);
        int z = road.getZ(row, road.width()/2);
        int height = road.getHeight(row, road.width()/2);
        if (others.stream().anyMatch(other -> other.contains(x, z) && getHeight(other, x, z) > height)) {
            return false;
        }
        for (int y = height+4; y <= height+MAX_TUNNEL; y++) {
            Material material = terrain.getType(x, y, z);
            if (Terrain.isGround(material) || type.tunnelBlocks().contains(material) || material == type.tunnelLight()) {
                return true;
            }
        }
        return false;
    }

    //Returns the closest natural ground on this side of the road, or null.
    private Ground findGround(Terrain terrain, int row, boolean isLeft) {
        int height = road.getHeight(row, isLeft ? 0 : road.width()-1);
        for (int i = 1; i <= MAX_SIDE; i++) {
            int lane = isLeft ? -i : road.width()-1+i;
            int x = road.getX(row, lane);
            int z = road.getZ(row, lane);
            if (!road.exists(row, lane) || others.stream().anyMatch(other -> other.contains(x, z))) {
                continue;
            }
            int surface = terrain.findSurface(x, z, height);
            if (surface != Terrain.NONE && Terrain.isGround(terrain.getType(x, surface, z))) {
                return new Ground(Math.min(surface, height+MAX_HILL), terrain.getType(x, surface, z));
            }
        }
        return null;
    }

    private Ground getGround(Ground left, Ground right, int lane) {
        if (left == null || right == null) {
            return left == null ? right : left;
        }
        double part = (lane+1.0)/(road.width()+1);
        return new Ground((int) Math.round(left.height()+(right.height()-left.height())*part), part < 0.5 ? left.block() : right.block());
    }

    private static boolean isPartOf(RoadType type, Material material) {
        return type.getSurfaceBlocks().contains(material) || type.tunnelBlocks().contains(material) || material == type.tunnelLight();
    }

    private void fillColumn(Terrain terrain, Map<BlockVector, BlockData> filled, int x, int height, int z, RoadType type, Ground ground, boolean isTunnel) {
        if (isTunnel) {
            Material below = terrain.getType(x, height-1, z);
            Material filling = Terrain.isGround(below) && !Terrain.isFluid(below) ? Terrain.getFilling(below) : Material.STONE;
            for (int y = height; y <= height+MAX_TUNNEL; y++) {
                Material material = terrain.getType(x, y, z);
                if (!material.isAir() && !isPartOf(type, material)) {
                    break;
                }
                filled.put(new BlockVector(x, y, z), filling.createBlockData());
            }
            return;
        }

        BlockData air = Material.AIR.createBlockData();
        //Raised sidewalks and half steps.
        if (isPartOf(type, terrain.getType(x, height+1, z))) {
            filled.put(new BlockVector(x, height+1, z), air);
        }
        if (type.pattern() != null) {
            Set<Material> things = type.pattern().getAllBlocks();
            for (int y = height+1; y <= height+RoadPattern.MAX_LAYER; y++) {
                if (things.contains(terrain.getType(x, y, z))) {
                    filled.put(new BlockVector(x, y, z), air);
                }
            }
        }
        if (ground == null || ground.height() < height) {
            filled.put(new BlockVector(x, height, z), air);
            //The top of the ground that was below the road.
            if (ground != null && Terrain.isSoil(ground.block()) && terrain.getType(x, height-1, z) == Material.DIRT) {
                filled.put(new BlockVector(x, height-1, z), ground.block().createBlockData());
            }
            return;
        }
        for (int y = height; y <= ground.height(); y++) {
            Material material = terrain.getType(x, y, z);
            if (y == height || material.isAir() || isPartOf(type, material)) {
                filled.put(new BlockVector(x, y, z), (y == ground.height() ? ground.block() : Terrain.getFilling(ground.block())).createBlockData());
            }
        }
    }

    private static void fillWall(Terrain terrain, Map<BlockVector, BlockData> filled, int x, int height, int z, RoadType type) {
        for (int y = height+1; y <= height+MAX_TUNNEL; y++) {
            if (type.tunnelBlocks().contains(terrain.getType(x, y, z))) {
                filled.put(new BlockVector(x, y, z), Material.STONE.createBlockData());
            }
        }
    }

    // ---- Other roads

    //The roads that met this one get their lines, sidewalks and streetlights back.
    private int repairOthers(List<RoadBlocks> history) {
        int repaired = 0;
        Map<BlockVector, BlockData> withoutRoad = new HashMap<>(result);
        List<Road> left = known.stream().filter(other -> !isRemoved(other)).toList();
        //From old to new, as the newest one is on top.
        for (Road other : others.reversed()) {
            if (other.isParallelTo(road)) {
                continue;
            }
            Set<Integer> rows = new LinkedHashSet<>();
            Set<Integer> tunnelRows = new LinkedHashSet<>();
            for (int row = 0; row < other.length(); row++) {
                for (int lane = -1; lane <= other.width(); lane++) {
                    int x = other.getX(row, lane);
                    int z = other.getZ(row, lane);
                    if (other.exists(row, lane) && road.getDistance(x, z) <= 1 && isMeeting(other, x, z)) {
                        tunnelRows.add(row);
                        if (road.contains(x, z) && lane >= 0 && lane < other.width()) {
                            rows.add(row);
                        }
                    }
                }
            }
            if (rows.isEmpty()) {
                continue;
            }
            repaired++;
            boolean isKnown = history.stream().anyMatch(blocks -> blocks.road().isSamePlace(other));
            Set<BlockVector> walls = isKnown ? findTunnelWalls(history, other) : Set.of();
            RoadPlanner.forRoads(world, types, left, withoutRoad).repairTunnel(other, types.get(other), List.copyOf(tunnelRows),
                    position -> isKnown ? walls.contains(position) : isNextToRoad(position), isKnown).forEach(result::put);
            //The walls of the removed road can also be on the sidewalks next to it.
            tunnelRows.removeIf(row -> !isInTunnel(other, row));
            rows.addAll(tunnelRows);
            RoadPlanner.forRoads(world, types, left, withoutRoad).repair(other, types.get(other), rows,
                    position -> isOnRoad(position) || isNextToRoad(position) && tunnelRows.contains(other.getRow(position.getBlockX(), position.getBlockZ()))).forEach(result::put);
        }
        return repaired;
    }

    private boolean isNextToRoad(BlockVector position) {
        return road.getDistance(position.getBlockX(), position.getBlockZ()) <= 1;
    }

    //Where the tunnels of the other road were when it was built.
    private Set<BlockVector> findTunnelWalls(List<RoadBlocks> history, Road other) {
        RoadType type = types.get(other);
        Set<BlockVector> walls = new HashSet<>();
        try {
            for (RoadBlocks blocks : history) {
                if (blocks.road().isSamePlace(other)) {
                    blocks.read(this::isNextToRoad).stream()
                            .filter(change -> type.tunnelBlocks().contains(change.after().getMaterial()) || change.after().getMaterial() == type.tunnelLight())
                            .forEach(change -> walls.add(change.position()));
                }
            }
        } catch (IOException | RuntimeException e) {
            storage.warn("Could not read where the tunnels of a road are.", e);
        }
        return walls;
    }

    //Things that hang or stand on something else must be removed before that, and placed after it.
    private Map<BlockVector, BlockData> sortChanges() {
        List<Map.Entry<BlockVector, BlockData>> cleared = new ArrayList<>();
        List<Map.Entry<BlockVector, BlockData>> placed = new ArrayList<>();
        for (Map.Entry<BlockVector, BlockData> change : result.entrySet()) {
            (change.getValue().getMaterial().isAir() ? cleared : placed).add(change);
        }
        cleared.sort(Comparator.<Map.Entry<BlockVector, BlockData>>comparingInt(change -> getCurrent(change.getKey()) instanceof Lantern ? 0 : 1)
                .thenComparingInt(change -> -change.getKey().getBlockY()));
        placed.sort(Comparator.<Map.Entry<BlockVector, BlockData>>comparingInt(change -> change.getValue().getMaterial().isOccluding() ? 0 : 1)
                .thenComparingInt(change -> change.getKey().getBlockY()));
        Map<BlockVector, BlockData> sorted = new LinkedHashMap<>();
        cleared.forEach(change -> sorted.put(change.getKey(), change.getValue()));
        placed.forEach(change -> sorted.put(change.getKey(), change.getValue()));
        return sorted;
    }
}
