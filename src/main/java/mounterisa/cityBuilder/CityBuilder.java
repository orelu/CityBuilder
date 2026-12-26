package mounterisa.cityBuilder;

import mounterisa.cityBuilder.buildings.BuildingFiles;
import mounterisa.cityBuilder.buildings.BuildingGroups;
import mounterisa.cityBuilder.commands.BuildingCommand;
import mounterisa.cityBuilder.commands.CityBlockCommand;
import mounterisa.cityBuilder.commands.ClearForestCommand;
import mounterisa.cityBuilder.commands.GridCommand;
import mounterisa.cityBuilder.commands.IntersectionCommand;
import mounterisa.cityBuilder.commands.RoadCommand;
import mounterisa.cityBuilder.roads.RoadConfig;
import mounterisa.cityBuilder.roads.RoadStorage;
import mounterisa.cityBuilder.roads.RoadTypes;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Objects;

public final class CityBuilder extends JavaPlugin {

    private RoadConfig roadConfig;
    private RoadStorage storage;
    private RoadTypes roadTypes = RoadTypes.load(new YamlConfiguration());

    @Override
    public void onEnable() {
        roadConfig = new RoadConfig(new File(getDataFolder(), "config.yml"),
                YamlConfiguration.loadConfiguration(Objects.requireNonNull(getTextResource("config.yml"))));
        for (String problem : loadRoadTypes()) {
            getLogger().warning(problem);
        }
        storage = new RoadStorage(new File(getDataFolder(), "roads.db"), getLogger());

        register("clearforest", new ClearForestCommand());
        register("road", new RoadCommand(this, storage));
        register("grid", new GridCommand(this, storage));
        register("intersection", new IntersectionCommand(this, storage));

        BuildingFiles files = new BuildingFiles(getDataFolder().toPath().resolve("buildings"));
        BuildingGroups groups = new BuildingGroups(getDataFolder().toPath().resolve("groups.yml"));
        register("building", new BuildingCommand(this, storage, files, groups));
        register("cityblock", new CityBlockCommand(this, storage, files, groups));
    }

    @Override
    public void onDisable() {
        if (storage != null) {
            storage.close();
        }
    }

    private void register(String name, TabExecutor executor) {
        PluginCommand command = Objects.requireNonNull(getCommand(name));
        command.setExecutor(executor);
        command.setTabCompleter(executor);
    }

    public RoadTypes getRoadTypes() {
        return roadTypes;
    }

    public RoadConfig getRoadConfig() {
        return roadConfig;
    }

    //Returns what is wrong with the config. The road types stay the same if the file can't be read at all.
    public List<String> loadRoadTypes() {
        saveDefaultConfig();
        YamlConfiguration config;
        try {
            config = roadConfig.load();
        } catch (IOException | InvalidConfigurationException e) {
            return List.of("config.yml can't be read or saved: "+e.getMessage());
        }
        roadTypes = RoadTypes.load(config);
        return roadTypes.getProblems();
    }
}
