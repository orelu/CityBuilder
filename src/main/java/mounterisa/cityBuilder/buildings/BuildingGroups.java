package mounterisa.cityBuilder.buildings;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Named groups of buildings, so that a random one can be placed. A building can be in several groups. */
public final class BuildingGroups {

    public static final int MAX_BUILDINGS = 50;
    private static final Pattern MEMBER = Pattern.compile("(\\S+) floors:(\\S+)");

    /** A building of a group. Floors is null if they stay like they were saved. */
    public record Member(String name, FloorRange floors) {

        //This is how it is written in the file.
        private static Member read(String text) {
            Matcher matcher = MEMBER.matcher(text);
            //If the floors aren't possible, the building is used like it was saved.
            return matcher.matches() ? new Member(matcher.group(1), FloorRange.read(matcher.group(2))) : new Member(text, null);
        }

        private String write() {
            return floors == null ? name : name+" floors:"+floors.min()+"-"+floors.max();
        }
    }

    private final Path file;

    public BuildingGroups(Path file) {
        this.file = file;
    }

    /** Both are sorted by name. If the file can't be read, it isn't changed either. */
    public Map<String, List<Member>> load() throws IOException, InvalidConfigurationException {
        Map<String, List<Member>> groups = new TreeMap<>();
        if (!Files.exists(file)) {
            return groups;
        }
        YamlConfiguration config = new YamlConfiguration();
        config.load(file.toFile());
        for (String group : config.getKeys(false)) {
            List<Member> buildings = sort(config.getStringList(group).stream().map(Member::read).toList());
            if (!buildings.isEmpty()) {
                groups.put(group, buildings);
            }
        }
        return groups;
    }

    /** A group without buildings is removed. */
    public void set(String group, List<Member> buildings) throws IOException, InvalidConfigurationException {
        Map<String, List<Member>> groups = load();
        groups.put(group, sort(buildings));
        save(groups);
    }

    public void removeFromAll(String building) throws IOException, InvalidConfigurationException {
        Map<String, List<Member>> groups = load();
        if (groups.values().stream().anyMatch(buildings -> buildings.stream().anyMatch(member -> member.name().equals(building)))) {
            groups.replaceAll((group, buildings) -> buildings.stream().filter(member -> !member.name().equals(building)).toList());
            save(groups);
        }
    }

    //Every building can only be there once.
    private static List<Member> sort(List<Member> members) {
        Map<String, Member> sorted = new TreeMap<>();
        members.forEach(member -> sorted.putIfAbsent(member.name(), member));
        return List.copyOf(sorted.values());
    }

    private void save(Map<String, List<Member>> groups) throws IOException {
        YamlConfiguration config = new YamlConfiguration();
        config.options().setHeader(List.of("Use these with /building group:<name> or /cityblock. Change them with /building group add and /building group remove.",
                "With floors:5-15 after a name, a random number of floors is used each time."));
        groups.forEach((group, buildings) -> {
            if (!buildings.isEmpty()) {
                config.set(group, buildings.stream().map(Member::write).toList());
            }
        });
        //If something goes wrong, the old file is still there.
        Path temporary = file.resolveSibling(file.getFileName()+".tmp");
        config.save(temporary.toFile());
        Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
    }
}
