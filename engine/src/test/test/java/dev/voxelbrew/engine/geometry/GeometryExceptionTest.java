package dev.voxelbrew.engine.geometry;

import static org.assertj.core.api.Assertions.assertThat;

import dev.voxelbrew.util.i18n.TranslationCatalogs;
import java.nio.file.Path;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GeometryExceptionTest {
    @TempDir
    Path directory;

    @Test
    void localizesInvalidBrepDiagnosticAndKeepsOperationContext() {
        var translations = TranslationCatalogs.forLocale(Locale.forLanguageTag("pl"), directory);
        var failure = new GeometryException("fillet", "geometry.error.invalidBrep", translations);

        assertThat(failure).hasMessage("fillet: Wynik nie jest prawidłową reprezentacją brzegową (B-rep).");
    }

    @Test
    void translatesTheRevolutionOperationAndZeroVolumeCause() {
        var translations = TranslationCatalogs.forLocale(Locale.forLanguageTag("pl"), directory);
        var failure =
                new GeometryException("profile revolution", GeometryException.REVOLUTION_ZERO_VOLUME, translations);

        assertThat(failure).hasMessage("Obrót: Wokół tej osi powstałaby bryła o zerowej objętości. Wybierz inną oś.");
        assertThat(failure.getMessageKey()).isEqualTo(GeometryException.REVOLUTION_ZERO_VOLUME);
    }
}
