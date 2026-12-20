package dev.voxelbrew.gui;

import dev.voxelbrew.api.userconfig.UserConfigService;
import dev.voxelbrew.util.update.UpdateCancellation;
import dev.voxelbrew.util.update.UpdateLevel;
import dev.voxelbrew.util.update.UpdateService;
import dev.voxelbrew.util.update.UpdateServiceFactory;
import java.io.IOException;
import javafx.concurrent.Task;

/** A release lookup and the service that can prepare its selected release. */
final class UpdateCheck extends Task<UpdateCheck.Result> {
    private final UpdateServiceFactory factory;
    private final UserConfigService configuration;
    private final UpdateCancellation cancellation = new UpdateCancellation();

    record Result(UpdateService service, UpdateService.Check selection) {}

    UpdateCheck(UpdateServiceFactory factory, UserConfigService configuration) {
        this.factory = factory;
        this.configuration = configuration;
    }

    @Override
    protected Result call() throws IOException {
        cancellation.check();
        var service = factory.create();
        var request = new UpdateService.Request(null, false, UpdateLevel.load(configuration));
        return new Result(service, service.check(request, cancellation));
    }

    void stop() {
        cancel();
        cancellation.cancel();
    }
}
