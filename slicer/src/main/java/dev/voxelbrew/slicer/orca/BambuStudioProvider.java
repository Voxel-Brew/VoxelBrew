package dev.voxelbrew.slicer.orca;

import dev.voxelbrew.api.i18n.TranslationService;
import dev.voxelbrew.api.model.printing.Cancellation;
import dev.voxelbrew.api.userconfig.UserConfigService;
import dev.voxelbrew.slicer.internal.ExecutableDiscovery;
import dev.voxelbrew.slicer.internal.ProcessSlicerProvider;
import dev.voxelbrew.util.services.Services;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

public final class BambuStudioProvider extends ProcessSlicerProvider {
    public BambuStudioProvider() {
        this(Services.load(TranslationService.class), Services.load(UserConfigService.class));
    }

    public BambuStudioProvider(
            @lombok.NonNull TranslationService translations, @lombok.NonNull UserConfigService configuration) {
        super(OrcaSlicerBackend::bambuStudio, translations, configuration);
    }

    @Override
    public List<Path> discoverExecutables(Cancellation cancellation) {
        return ExecutableDiscovery.find(
                "bambu-studio",
                "bambu-studio.exe",
                Path.of("Contents", "MacOS", "BambuStudio"),
                Set.of("bambu studio", "bambustudio", "bambu-studio"),
                true,
                List.of(),
                cancellation);
    }
}
