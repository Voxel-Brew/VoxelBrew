package dev.voxelbrew.util.update;

import dev.voxelbrew.api.userconfig.UserConfigService;
import java.util.Locale;

/** The largest version change allowed by a release check. */
public enum UpdateLevel {
    PATCH,
    MINOR,
    MAJOR;

    private static final String CONFIG_KEY = "update.level";

    public static UpdateLevel load(UserConfigService configuration) {
        return configuration
                .readUserConfig(CONFIG_KEY)
                .map(value -> switch (value) {
                    case "patch" -> PATCH;
                    case "major" -> MAJOR;
                    default -> MINOR;
                })
                .orElse(MINOR);
    }

    static UpdateLevel between(ReleaseVersion current, ReleaseVersion newer) {
        if (newer.major() != current.major()) return MAJOR;
        if (newer.minor() != current.minor()) return MINOR;
        return PATCH;
    }

    public void save(UserConfigService configuration) {
        configuration.saveUserConfig(CONFIG_KEY, name().toLowerCase(Locale.ROOT));
    }
}
