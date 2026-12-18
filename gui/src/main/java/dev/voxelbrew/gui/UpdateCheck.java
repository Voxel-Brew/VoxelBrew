package dev.voxelbrew.gui;

import dev.voxelbrew.util.update.UpdateCancellation;
import dev.voxelbrew.util.update.UpdateService;
import dev.voxelbrew.util.update.UpdateServiceFactory;
import java.io.IOException;
import javafx.concurrent.Task;

/** A release lookup and the service that can prepare its selected release. */
final class UpdateCheck extends Task<UpdateCheck.Result> {
    private final UpdateServiceFactory factory;
    private final UpdateService.Request request;
    private final UpdateCancellation cancellation = new UpdateCancellation();

    record Result(UpdateService service, UpdateService.Check selection) {}

    UpdateCheck(UpdateServiceFactory factory, boolean force) {
        this.factory = factory;
        this.request = new UpdateService.Request(null, force);
    }

    @Override
    protected Result call() throws IOException {
        cancellation.check();
        var service = factory.create();
        return new Result(service, service.check(request, cancellation));
    }

    void stop() {
        cancel();
        cancellation.cancel();
    }
}
