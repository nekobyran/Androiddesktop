package cn.paperfly.workbench.model;

/** Percentage of the former standard speed for a mouse connected to the companion. */
public final class MouseSpeed {
    public static final int MIN = 1;
    public static final int DEFAULT = 50;
    public static final int MAX = 100;

    private MouseSpeed() {}

    public static boolean valid(int percent) {
        return percent >= MIN && percent <= MAX;
    }

    public static int normalize(int percent) {
        return valid(percent) ? percent : DEFAULT;
    }

    public static float gain(int percent) {
        return .5f * normalize(percent) / MAX;
    }
}
