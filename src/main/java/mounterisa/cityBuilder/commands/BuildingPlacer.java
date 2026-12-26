package mounterisa.cityBuilder.commands;

import com.sk89q.worldedit.EditSession;
import com.sk89q.worldedit.WorldEditException;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.function.operation.Operations;
import com.sk89q.worldedit.math.BlockVector3;
import mounterisa.cityBuilder.buildings.BuildingFiles;
import mounterisa.cityBuilder.roads.LotPlanner;
import mounterisa.cityBuilder.roads.RoadGrid;
import mounterisa.cityBuilder.roads.RoadPlanner;
import mounterisa.cityBuilder.roads.RoadBlocks;
import mounterisa.cityBuilder.roads.RoadStorage;
import mounterisa.cityBuilder.roads.RoadTypes;
import mounterisa.cityBuilder.roads.SavedBuilding;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.util.BlockVector;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** Places buildings and whole city blocks. Everything in the same edit session is one step for //undo. */
final class BuildingPlacer {

    //More would freeze the server for too long. This includes the air in the buildings.
    private static final long MAX_CITY_BLOCKS = 3_000_000;
    private static final int MAX_BUILDINGS = 200;

    /** Empty is how many blocks between the roads have no building. */
    record Result(int blocks, int buildings, int empty, boolean isStopped) {
    }

    private BuildingPlacer() {
    }

    //The next plan has to see these blocks, so they are placed right away.
    private static void place(EditSession editSession, Map<BlockVector, BlockData> changes) throws WorldEditException {
        for (Map.Entry<BlockVector, BlockData> change : changes.entrySet()) {
            editSession.setBlock(RoadTypeEditor.toVector3(change.getKey()), BukkitAdapter.adapt(change.getValue()));
        }
        Operations.complete(editSession.commit());
    }

    static void place(EditSession editSession, BuildingFiles.Building building, LotPlanner.Plan plan, Material baseBlock) throws WorldEditException {
        //The ground has to be there before the building.
        place(editSession, plan.changes());
        BuildingFiles.place(building, plan.turns(), editSession, plan.x(), plan.y(), plan.z(), baseBlock);
        Operations.complete(editSession.commit());
    }

    static void remember(World world, RoadStorage storage, BuildingChoice.Option option, LotPlanner.Plan plan) {
        BuildingFiles.Building building = option.building();
        boolean isTurned = plan.turns()%2 != 0;
        int maxX = plan.x()+(isTurned ? building.depth() : building.width())-1;
        int maxZ = plan.z()+(isTurned ? building.width() : building.depth())-1;
        storage.addBuilding(SavedBuilding.read(world, option.name(), plan.x(), plan.y()+building.groundLayer()+1, plan.z(), maxX, plan.y()+building.height()-1, maxZ));
    }

    /** Returns null if one of the buildings can fit between the roads. */
    static String findSpaceProblem(RoadGrid.Request grid, RoadTypes types, BuildingChoice choice) {
        int[] biggest = {0, 0};
        for (RoadGrid.Lot lot : RoadGrid.getLots(grid, types)) {
            for (BuildingChoice.Option option : choice.options()) {
                int width = option.building().width();
                int depth = option.building().depth();
                if (width <= lot.sizeX() && depth <= lot.sizeZ() || depth <= lot.sizeX() && width <= lot.sizeZ()) {
                    return null;
                }
            }
            if ((long) lot.sizeX()*lot.sizeZ() > (long) biggest[0]*biggest[1]) {
                biggest = new int[]{lot.sizeX(), lot.sizeZ()};
            }
        }
        BuildingFiles.Building building = choice.options().get(0).building();
        return "Your selection isn't big enough. The blocks between the roads would be "+biggest[0]+" (x) by "+biggest[1]+" (z), but "
                +(choice.isGroup() ? "no building of this group fits there" : "this building is "+building.width()+" wide and "+building.depth()+" deep")
                +". Select a bigger area, or use fewer or narrower roads.";
    }

    static Result placeCityBlock(EditSession editSession, RoadGrid.Request grid, RoadPlanner.Plan roads, RoadTypes types, RoadStorage storage, BuildingChoice choice,
                                 BuildingOptions options, Material baseBlock, Random random) throws WorldEditException {
        World world = grid.world();
        List<RoadBlocks> replaced = RoadStorage.readReplacedBlocks(world, roads);
        place(editSession, roads.changes());
        storage.add(roads.roads(), replaced);

        List<RoadGrid.Lot> lots = RoadGrid.getLots(grid, types);
        //The buildings face different roads.
        int[] sides = random.ints(lots.size(), 0, 4).toArray();
        int[] counts = new int[lots.size()];
        boolean[] isFull = new boolean[lots.size()];
        int buildings = 0;
        long blocks = 0;
        boolean isStopped = false;
        //Without a distance, buildings are in the middle of equal parts of the area.
        List<List<LotPlanner.Center>> centers = lots.stream().map(lot -> options.distance() == null && options.buildings() > 1 ? findCenters(lot, choice, options.buildings()) : List.<LotPlanner.Center>of()).toList();
        Integer[] distances = new Integer[lots.size()];
        Arrays.setAll(distances, i -> options.distance() == null && options.buildings() > 1 && centers.get(i).isEmpty() ? Integer.valueOf(0) : options.distance());
        //Every area gets its first building before any gets a second one.
        for (int round = 0; round < options.buildings() && !isStopped; round++) {
            for (int i = 0; i < counts.length && !isStopped; i++) {
                if (isFull[i]) {
                    continue;
                }
                if (blocks >= MAX_CITY_BLOCKS || buildings >= MAX_BUILDINGS) {
                    isStopped = true;
                    continue;
                }
                BuildingChoice.Option placed = placeRandom(editSession, world, lots.get(i), (sides[i]+round)%4, grid.y(), types, storage, choice, distances[i],
                        centers.get(i).isEmpty() ? null : centers.get(i).get(round), baseBlock, random);
                if (placed == null) {
                    isFull[i] = true;
                    continue;
                }
                BuildingFiles.Building building = placed.building();
                blocks += (long) building.width()*building.depth()*building.height();
                buildings++;
                counts[i]++;
            }
        }

        int empty = 0;
        for (int i = 0; i < counts.length; i++) {
            if (counts[i] == 0) {
                empty++;
                LotPlanner.Plan ground = LotPlanner.planGround(createRequest(world, lots.get(i), sides[i], grid.y(), null, baseBlock, 0, null), types, storage);
                if (ground.problem() == null) {
                    place(editSession, ground.changes());
                }
            }
        }
        return new Result(lots.size(), buildings, empty, isStopped);
    }

    //One for each building, or nothing if there isn't enough space for all of them. Then they are placed next to the roads, where more of them fit.
    private static List<LotPlanner.Center> findCenters(RoadGrid.Lot lot, BuildingChoice choice, int buildings) {
        int biggest = choice.options().stream().mapToInt(option -> Math.max(option.building().width(), option.building().depth())).max().orElseThrow();
        int bestColumns = 0;
        for (int columns = 1; columns <= buildings; columns++) {
            int rows = (buildings+columns-1)/columns;
            //In the middle, there would be no road to face.
            if (columns > 2 && rows > 2) {
                continue;
            }
            double sizeX = (double) lot.sizeX()/columns;
            double sizeZ = (double) lot.sizeZ()/rows;
            boolean fits = Math.min((int) sizeX, (int) sizeZ) > biggest;
            if (fits && (bestColumns == 0 || Math.abs(sizeX-sizeZ) < Math.abs((double) lot.sizeX()/bestColumns-(double) lot.sizeZ()/((buildings+bestColumns-1)/bestColumns)))) {
                bestColumns = columns;
            }
        }
        List<LotPlanner.Center> centers = new ArrayList<>();
        for (int i = 0; i < buildings && bestColumns > 0; i++) {
            int rows = (buildings+bestColumns-1)/bestColumns;
            int column = i%bestColumns;
            int row = i/bestColumns;
            centers.add(new LotPlanner.Center(2*lot.minX()-1+(2*column+1)*lot.sizeX()/bestColumns, 2*lot.minZ()-1+(2*row+1)*lot.sizeZ()/rows));
        }
        return centers;
    }

    //The side of the area that is closest to this center, so that the building there faces the road next to it.
    private static int findSide(RoadGrid.Lot lot, LotPlanner.Center center, int preferred) {
        int[] distances = {2*lot.maxZ()-center.doubleZ(), center.doubleX()-2*lot.minX(), center.doubleZ()-2*lot.minZ(), 2*lot.maxX()-center.doubleX()};
        int best = preferred;
        for (int side = 0; side < distances.length; side++) {
            //Differences because of rounding don't count.
            best = distances[side] < distances[best]-2 ? side : best;
        }
        return best;
    }

    //Returns null if no building fits.
    private static BuildingChoice.Option placeRandom(EditSession editSession, World world, RoadGrid.Lot lot, int side, int y, RoadTypes types, RoadStorage storage,
                                                     BuildingChoice choice, Integer distance, LotPlanner.Center center, Material baseBlock, Random random) throws WorldEditException {
        int buildingSide = center == null ? side : findSide(lot, center, side);
        for (BuildingChoice.Option shuffled : choice.shuffle(random)) {
            BuildingChoice.Option option = shuffled.pickFloors(random);
            LotPlanner.Plan plan = LotPlanner.plan(createRequest(world, lot, buildingSide, y, option.building(), baseBlock, distance, center), types, storage);
            BuildingChoice.Option lower = plan.problem() == null ? null : shuffled.pickLower(option);
            if (lower != null) {
                option = lower;
                plan = LotPlanner.plan(createRequest(world, lot, buildingSide, y, option.building(), baseBlock, distance, center), types, storage);
            }
            if (plan.problem() == null) {
                place(editSession, option.building(), plan, plan.ground());
                remember(world, storage, option, plan);
                return option;
            }
        }
        return null;
    }

    //As if a player was standing on the road in the middle of one side.
    private static LotPlanner.Request createRequest(World world, RoadGrid.Lot lot, int side, int y, BuildingFiles.Building building, Material baseBlock, Integer distance, LotPlanner.Center center) {
        int x = side == 1 ? lot.minX()-1 : side == 3 ? lot.maxX()+1 : (lot.minX()+lot.maxX())/2;
        int z = side == 0 ? lot.maxZ()+1 : side == 2 ? lot.minZ()-1 : (lot.minZ()+lot.maxZ())/2;
        return new LotPlanner.Request(world, lot.minX(), lot.minZ(), lot.maxX(), lot.maxZ(), x, y, z, building == null ? 0 : building.width(), building == null ? 0 : building.depth(),
                building == null ? 0 : building.height(), building == null ? 0 : building.groundLayer(), baseBlock, distance, center);
    }

    static boolean isGenerated(World world, BlockVector3 min, BlockVector3 max) {
        //Trees can reach a bit further than the selection.
        for (int x = min.x()-16 >> 4; x <= max.x()+16 >> 4; x++) {
            for (int z = min.z()-16 >> 4; z <= max.z()+16 >> 4; z++) {
                if (!world.isChunkGenerated(x, z)) {
                    return false;
                }
            }
        }
        return true;
    }
}
