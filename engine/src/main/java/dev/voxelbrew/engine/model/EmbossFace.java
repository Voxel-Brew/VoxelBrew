package dev.voxelbrew.engine.model;

import dev.voxelbrew.api.model.FaceSupport;
import dev.voxelbrew.api.model.Feature;
import dev.voxelbrew.api.model.geometry.PlanarFace;
import dev.voxelbrew.engine.geometry.CylindricalFace;
import dev.voxelbrew.engine.persistence.proto.DocumentProto;
import java.util.List;
import java.util.stream.IntStream;

/** Re-identifies a selected face on the target body before passing its index to the kernel. */
public sealed interface EmbossFace {
    // The target body is stored separately so long generated output names bypass FaceSupport's ID limit.
    Feature.BodyRef PLANE_GEOMETRY = new Feature.BodyRef("face", "body");

    record Plane(FaceSupport support) implements EmbossFace {}

    record Cylinder(CylindricalFace.Surface surface) implements EmbossFace {}

    record Legacy(int index) implements EmbossFace {
        public Legacy {
            if (index < 0) throw new IllegalArgumentException("Invalid legacy emboss face index");
        }
    }

    static EmbossFace attach(int index, List<PlanarFace> planes, List<CylindricalFace> cylinders) {
        for (var face : planes) {
            if (face.faceIndex() == index) {
                var plane = new Plane(
                        FaceSupport.attach(PLANE_GEOMETRY, planes, index).support());
                plane.resolve(planes, cylinders);
                return plane;
            }
        }
        for (var face : cylinders) {
            if (face.faceIndex() == index) {
                var cylinder = new Cylinder(face.surface());
                cylinder.resolve(planes, cylinders);
                return cylinder;
            }
        }
        throw new IllegalArgumentException("Select a planar or cylindrical emboss face");
    }

    private static boolean sameNormal(PlanarFace face, FaceSupport support) {
        return Math.abs(face.nx() - support.nx())
                        + Math.abs(face.ny() - support.ny())
                        + Math.abs(face.nz() - support.nz())
                < 1e-8;
    }

    private static IntStream matchingPlanes(Plane plane, List<PlanarFace> planes) {
        var support = plane.support();
        var frame = new PlanarFace(0, support.nx(), support.ny(), support.nz(), 0).frame();
        double[] point;
        try {
            point = support.resolve(planes, frame).apply(0, 0, 0);
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("Missing or ambiguous planar emboss support", failure);
        }
        double offset = point[0] * support.nx() + point[1] * support.ny() + point[2] * support.nz();
        return planes.stream()
                .filter(face -> sameNormal(face, support) && Math.abs(face.offset() - offset) <= 1e-6)
                .mapToInt(PlanarFace::faceIndex);
    }

    private static int uniqueFace(IntStream matches) {
        int[] candidates = matches.limit(2).toArray();
        if (candidates.length == 0) throw new IllegalArgumentException("Missing emboss face support");
        if (candidates.length > 1) throw new IllegalArgumentException("Ambiguous emboss face support");
        return candidates[0];
    }

    static EmbossFace decode(DocumentProto.EmbossFace face) {
        return switch (face.getSurfaceCase()) {
            case PLANE -> {
                var p = face.getPlane();
                yield new Plane(
                        new FaceSupport(PLANE_GEOMETRY, p.getNx(), p.getNy(), p.getNz(), p.getRank(), p.getCount()));
            }
            case CYLINDER -> {
                var c = face.getCylinder();
                yield new Cylinder(new CylindricalFace.Surface(
                        c.getX(), c.getY(), c.getZ(), c.getDx(), c.getDy(), c.getDz(), c.getRadius(), c.getInward()));
            }
            case SURFACE_NOT_SET -> throw new IllegalArgumentException("Missing emboss support geometry");
        };
    }

    default int resolve(List<PlanarFace> planes, List<CylindricalFace> cylinders) {
        return switch (this) {
            case Plane plane -> uniqueFace(matchingPlanes(plane, planes));
            case Cylinder cylinder ->
                uniqueFace(cylinders.stream()
                        .filter(face -> cylinder.surface().matches(face.surface()))
                        .mapToInt(CylindricalFace::faceIndex));
            case Legacy legacy -> legacy.index();
        };
    }

    default DocumentProto.EmbossFace encode() {
        var builder = DocumentProto.EmbossFace.newBuilder();
        return switch (this) {
            case Plane plane -> {
                var p = plane.support();
                yield builder.setPlane(DocumentProto.EmbossFace.Plane.newBuilder()
                                .setNx(p.nx())
                                .setNy(p.ny())
                                .setNz(p.nz())
                                .setRank(p.rank())
                                .setCount(p.count()))
                        .build();
            }
            case Cylinder cylinder -> {
                var c = cylinder.surface();
                yield builder.setCylinder(DocumentProto.EmbossFace.Cylinder.newBuilder()
                                .setX(c.x())
                                .setY(c.y())
                                .setZ(c.z())
                                .setDx(c.dx())
                                .setDy(c.dy())
                                .setDz(c.dz())
                                .setRadius(c.radius())
                                .setInward(c.inward()))
                        .build();
            }
            case Legacy ignored -> throw new IllegalArgumentException("Legacy emboss support requires version 1");
        };
    }
}
