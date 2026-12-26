package mounterisa.cityBuilder.buildings;

import java.util.Random;

/** A building gets a random number of floors between min and max, which can also be the same. */
public record FloorRange(int min, int max) {

    public static final int MIN = 2;
    public static final int MAX = 100;

    /** For example 5-15, or 10 if it is always the same. Returns null if it isn't possible. */
    public static FloorRange read(String text) {
        if (!text.matches("\\d{1,3}(-\\d{1,3})?")) {
            return null;
        }
        String[] numbers = text.split("-");
        int min = Integer.parseInt(numbers[0]);
        int max = Integer.parseInt(numbers[numbers.length-1]);
        return min < MIN || max > MAX || min > max ? null : new FloorRange(min, max);
    }

    public int pick(Random random) {
        return random.nextInt(min, max+1);
    }

    /** For example 5 to 15 floors. */
    public String describe() {
        return (min == max ? "" : min+" to ")+max+" floors";
    }
}
