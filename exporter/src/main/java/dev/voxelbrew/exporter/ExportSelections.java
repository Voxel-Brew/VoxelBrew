package dev.voxelbrew.exporter;

import dev.voxelbrew.api.model.*;
import dev.voxelbrew.api.model.mesh.MeshOptions;
import dev.voxelbrew.api.model.printing.ManufacturingModel;
import dev.voxelbrew.engine.model.*;
import dev.voxelbrew.engine.printing.ManufacturingModels;
import dev.voxelbrew.engine.printing.PlateFilaments;
import java.util.HashMap;

@lombok.experimental.UtilityClass
public class ExportSelections {

    public static ModelView view(
            ExportSelection selection, CadDocument document, Evaluation evaluation, MeshOptions options) {
        if (selection.body() != null && selection.instance() != null) {
            throw new IllegalArgumentException("Select a body or an instance, not both");
        }
        ModelView view;
        if (selection.space() == ExportSelection.Space.DESIGN) {
            if (selection.contents() != ExportSelection.Contents.MODEL || selection.instance() != null) {
                throw new IllegalArgumentException(
                        "Support solids and build instances require BUILD_PLATE coordinate space");
            }
            view = ModelViews.from(evaluation);
        } else {
            view = ModelViews.from(
                    withFilaments(document, ManufacturingModels.from(document, evaluation, options)),
                    selection.contents());
        }
        if (selection.body() != null) view = ModelViews.select(view, selection.body());
        if (selection.instance() != null) view = ModelViews.selectInstance(view, selection.instance());
        return view;
    }

    static ManufacturingModel withFilaments(CadDocument document, ManufacturingModel model) {
        var settings = new HashMap<>(model.setup().workspaceSettings());
        settings.putAll(PlateFilaments.from(document, model).metadata());
        return new ManufacturingModel(
                model.documentId(),
                model.revision(),
                model.setup().withWorkspaceSettings(settings),
                model.profile(),
                model.meshes());
    }
}
