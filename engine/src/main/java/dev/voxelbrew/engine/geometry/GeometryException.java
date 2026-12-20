package dev.voxelbrew.engine.geometry;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.util.services.Services;

/** A diagnostic from the real geometry kernel; no native exception crosses JNI. */
public final class GeometryException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    public static final String REVOLUTION_ZERO_VOLUME = "geometry.revolve.zeroVolume";

    @lombok.Getter
    private final String messageKey;

    private static String displayOperation(String operation, TranslationService translations) {
        return switch (operation) {
            case "profile revolution", "face revolution", "geometry.revolve.title" ->
                translations.translate("geometry.revolve.title");
            default -> operation;
        };
    }

    public GeometryException(String message) {
        super(message);
        messageKey = "";
    }

    public GeometryException(String operation, String messageKey) {
        this(operation, messageKey, Services.load(TranslationService.class));
    }

    GeometryException(String operation, String messageKey, TranslationService translations) {
        super(displayOperation(operation, translations) + ": " + translations.translate(messageKey));
        this.messageKey = messageKey;
    }
}
