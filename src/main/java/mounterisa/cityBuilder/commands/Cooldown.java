package mounterisa.cityBuilder.commands;

import org.bukkit.ChatColor;
import org.bukkit.entity.Player;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Makes players wait between uses of a command. */
class Cooldown {

    private final long millis;
    private final Map<UUID, Long> readyAt = new HashMap<>();

    Cooldown(long millis) {
        this.millis = millis;
    }

    //Tells the player how long they have to wait if it isn't ready.
    boolean isReady(Player p) {
        long timeLeft = readyAt.getOrDefault(p.getUniqueId(), 0L) - System.currentTimeMillis();
        if (timeLeft > 0) {
            p.sendMessage(ChatColor.RED+"You must wait "+(timeLeft+999)/1000+" seconds before using this command again.");
            return false;
        }
        return true;
    }

    void start(Player p) {
        readyAt.put(p.getUniqueId(), System.currentTimeMillis()+millis);
    }

    void stop(Player p) {
        readyAt.remove(p.getUniqueId());
    }
}
