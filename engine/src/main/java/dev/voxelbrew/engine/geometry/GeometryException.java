package dev.voxelbrew.engine.geometry;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.util.services.Services;

/** A diagnostic from the real geometry kernel; no native exception crosses JNI. */
public final class GeometryException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public GeometryException(String message) {
        super(message);
    }

    GeometryException(String operation, String messageKey) {
        this(operation, messageKey, Services.load(TranslationService.class));
    }

    GeometryException(String operation, String messageKey, TranslationService translations) {
        super(operation + ": " + translations.translate(messageKey));
    }
}
