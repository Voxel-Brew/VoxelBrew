package dev.voxelbrew.printer.internal;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.OptionalDouble;

@lombok.experimental.UtilityClass
public class TransportValues {
    public static JsonObject object(JsonElement value) {
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : new JsonObject();
    }

    public static JsonArray array(JsonElement value) {
        return value != null && value.isJsonArray() ? value.getAsJsonArray() : new JsonArray();
    }

    public static String string(JsonElement value) {
        return value != null && value.isJsonPrimitive() ? value.getAsString() : "";
    }

    public static String at(JsonArray values, int index) {
        return index < values.size() ? string(values.get(index)) : "";
    }

    public static int index(JsonElement value) {
        try {
            return Integer.parseInt(string(value));
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    public static String color(String value) {
        String hex = value.replaceFirst("^#", "");
        return hex.matches("(?i)[0-9a-f]{6}([0-9a-f]{2})?") ? "#" + hex.substring(0, 6) : value;
    }

    public static OptionalDouble number(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) return OptionalDouble.empty();
        double v = object.get(key).getAsDouble();
        return Double.isFinite(v) ? OptionalDouble.of(v) : OptionalDouble.empty();
    }
}
