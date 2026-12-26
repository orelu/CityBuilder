package mounterisa.cityBuilder.commands;

import org.bukkit.command.CommandSender;

import java.util.HashMap;
import java.util.Map;

/** Makes sure that a command is used twice before it deletes something. */
class Confirmations {

    private static final int CONFIRM_MILLIS = 30_000;

    private record Confirmation(String action, long time) {
    }

    private final Map<String, Confirmation> confirmations = new HashMap<>();

    //Returns true if the same action was already asked for in the last 30 seconds. Otherwise, the next time counts.
    boolean confirm(CommandSender sender, String action) {
        Confirmation confirmation = confirmations.remove(sender.getName());
        if (confirmation != null && confirmation.action().equals(action) && System.currentTimeMillis()-confirmation.time() <= CONFIRM_MILLIS) {
            return true;
        }
        confirmations.put(sender.getName(), new Confirmation(action, System.currentTimeMillis()));
        return false;
    }
}
