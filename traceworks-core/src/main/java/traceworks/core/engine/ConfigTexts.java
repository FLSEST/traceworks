package traceworks.core.engine;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Every text a block configuration holds, the texts of nested blocks included (switch cases, a dead {@code blocks}
 * list): what a rule reads that asks whether any text of a block names something, wherever it stands.
 */
public final class ConfigTexts {

    /** Protection against pathologically deep configs; real definitions stay far below it. */
    private static final int MAX_DEPTH = 12;

    private ConfigTexts() {
    }

    /** All texts of the config, nested ones included, in the order of the config; empty for {@code null}. */
    public static List<String> all(Map<String, Object> config) {
        List<String> out = new ArrayList<>();
        collect(config, out, 0);
        return out;
    }

    private static void collect(Object value, List<String> out, int depth) {
        if (value == null || depth > MAX_DEPTH) {
            return;
        }
        if (value instanceof String text) {
            out.add(text);
        } else if (value instanceof Map<?, ?> map) {
            map.values().forEach(v -> collect(v, out, depth + 1));
        } else if (value instanceof Collection<?> items) {
            items.forEach(item -> collect(item, out, depth + 1));
        }
    }
}
