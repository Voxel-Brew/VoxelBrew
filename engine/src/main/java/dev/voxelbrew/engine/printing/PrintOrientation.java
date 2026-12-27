package dev.voxelbrew.engine.printing;

import dev.voxelbrew.api.model.Transform;
import dev.voxelbrew.api.model.mesh.MeshData;
import dev.voxelbrew.api.model.mesh.MeshValidation;
import dev.voxelbrew.api.model.printing.MeshGeometry;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;

/** Shared automatic bed orientation for desktop and headless preparation. */
public final class PrintOrientation {
    private static final int MAX_TILT_CANDIDATES = 32;
    private static final int NORMAL_BUCKET_SCALE = 100;
    private static final double CONTACT_TOLERANCE_MM = 1e-4;
    private static final double MIN_CONTACT_FRACTION = 0.1;
    private static final double OVERHANG_LIMIT = Math.sqrt(0.5);

    private record Direction(double x, double y, double z) {
        double dot(Direction other) {
            return x * other.x + y * other.y + z * other.z;
        }

        Direction bucket() {
            return new Direction(
                    Math.round(x * NORMAL_BUCKET_SCALE),
                    Math.round(y * NORMAL_BUCKET_SCALE),
                    Math.round(z * NORMAL_BUCKET_SCALE));
        }
    }

    private record Facet(int triangle, Direction normal, double area) {}

    private record Candidate(Direction normal, double area) {}

    private record Score(double overhang, double contact, double height) {
        boolean betterThan(Score other, double minimumContact, double areaTolerance) {
            if (contact == 0 || contact < minimumContact) return false;
            if (other.contact < minimumContact) return true;
            if (Math.abs(overhang - other.overhang) > areaTolerance) return overhang < other.overhang;
            if (Math.abs(contact - other.contact) > areaTolerance) return contact > other.contact;
            return height < other.height - CONTACT_TOLERANCE_MM;
        }
    }

    /** Favor substantial bed contact, fewer steep overhangs, and a compact placement. */
    public static Transform autoOrient(MeshData mesh, Transform current) {
        var tilt = bestTilt(mesh, current);
        var world = MeshGeometry.transform(mesh, current);
        var original = footprint(world, 0);
        var tilted = tilt == Transform.IDENTITY ? world : MeshGeometry.transform(world, tilt);
        var best = footprint(tilted, 0);
        int bestAngle = 0;
        // Bounding rectangle area repeats every quarter turn. Keep the current pose on a tie.
        for (int degrees = -44; degrees <= 45; degrees++) {
            if (degrees == 0) continue;
            var candidate = footprint(tilted, degrees);
            if (candidate.width * candidate.height < best.width * best.height * (1 - 1e-12)) {
                best = candidate;
                bestAngle = degrees;
            }
        }
        if (tilt == Transform.IDENTITY && bestAngle == 0) return current;
        double dz = tilt == Transform.IDENTITY
                ? 0
                : MeshGeometry.bounds(world).minZ()
                        - MeshGeometry.bounds(tilted).minZ();
        return Transform.translation(
                        original.getCenterX() - best.getCenterX(), original.getCenterY() - best.getCenterY(), dz)
                .compose(Transform.rotation(0, 0, bestAngle))
                .compose(tilt)
                .compose(current);
    }

    private static Transform bestTilt(MeshData mesh, Transform current) {
        var facets = new ArrayList<Facet>();
        var directions = new LinkedHashMap<Direction, Candidate>();
        double totalArea = 0;
        for (int triangle = 0; triangle < mesh.triangleCount(); triangle++) {
            var cross = MeshValidation.normal(mesh, triangle);
            double length = Math.hypot(Math.hypot(cross[0], cross[1]), cross[2]);
            if (length < 1e-12) continue;
            var normal = new Direction(cross[0] / length, cross[1] / length, cross[2] / length);
            double area = length / 2;
            facets.add(new Facet(triangle, normal, area));
            directions.merge(
                    normal.bucket(),
                    new Candidate(normal, area),
                    (first, next) -> new Candidate(first.normal(), first.area() + next.area()));
            totalArea += area;
        }
        if (facets.isEmpty()) {
            throw new IllegalArgumentException("Cannot orient a mesh with no nondegenerate triangles");
        }

        var matrix = current.matrix();
        var down = new Direction(-matrix[8], -matrix[9], -matrix[10]);
        var scores = new LinkedHashMap<Direction, Score>();
        scores.put(down, score(mesh, facets, down));
        // Group near-parallel facets and bound the number of whole-mesh scoring passes.
        directions.values().stream()
                .sorted(Comparator.comparingDouble(Candidate::area).reversed())
                .limit(MAX_TILT_CANDIDATES)
                .forEach(candidate ->
                        scores.computeIfAbsent(candidate.normal(), direction -> score(mesh, facets, direction)));

        // Require a share of the available bed contact before comparing overhangs.
        double minimumContact = MIN_CONTACT_FRACTION
                * scores.values().stream().mapToDouble(Score::contact).max().orElseThrow();
        double areaTolerance = totalArea * 1e-9;
        var best = down;
        var bestScore = scores.get(down);
        for (var entry : scores.entrySet()) {
            if (entry.getValue().betterThan(bestScore, minimumContact, areaTolerance)) {
                best = entry.getKey();
                bestScore = entry.getValue();
            }
        }
        if (best == down) return Transform.IDENTITY;
        double x = best.x() * matrix[0] + best.y() * matrix[1] + best.z() * matrix[2];
        double y = best.x() * matrix[4] + best.y() * matrix[5] + best.z() * matrix[6];
        double z = -best.dot(down);
        double azimuth = Math.toDegrees(Math.atan2(y, x));
        double angle = Math.toDegrees(Math.atan2(Math.hypot(x, y), -z));
        return Transform.rotation(0, angle, azimuth).compose(Transform.rotation(0, 0, -azimuth));
    }

    private static Score score(MeshData mesh, List<Facet> facets, Direction down) {
        var projections = new double[mesh.vertexCount()];
        double bed = Double.NEGATIVE_INFINITY;
        double top = Double.POSITIVE_INFINITY;
        for (int vertex = 0; vertex < projections.length; vertex++) {
            double projection = mesh.coordinate(vertex, 0) * down.x()
                    + mesh.coordinate(vertex, 1) * down.y()
                    + mesh.coordinate(vertex, 2) * down.z();
            projections[vertex] = projection;
            bed = Math.max(bed, projection);
            top = Math.min(top, projection);
        }
        double contact = 0;
        double overhang = 0;
        for (var facet : facets) {
            double facingDown = facet.normal().dot(down);
            if (facingDown <= OVERHANG_LIMIT) continue;
            int triangle = facet.triangle();
            if (bed - projections[mesh.vertexIndex(triangle, 0)] <= CONTACT_TOLERANCE_MM
                    && bed - projections[mesh.vertexIndex(triangle, 1)] <= CONTACT_TOLERANCE_MM
                    && bed - projections[mesh.vertexIndex(triangle, 2)] <= CONTACT_TOLERANCE_MM) {
                contact += facet.area();
            } else {
                overhang += facet.area() * (facingDown - OVERHANG_LIMIT);
            }
        }
        return new Score(overhang, contact, bed - top);
    }

    private static Rectangle2D.Double footprint(MeshData world, int degrees) {
        double angle = Math.toRadians(degrees);
        double cos = Math.cos(angle), sin = Math.sin(angle);
        var bounds = new Rectangle2D.Double();
        for (int vertex = 0; vertex < world.vertexCount(); vertex++) {
            double x = world.coordinate(vertex, 0), y = world.coordinate(vertex, 1);
            double rotatedX = cos * x - sin * y, rotatedY = sin * x + cos * y;
            if (vertex == 0) bounds.setRect(rotatedX, rotatedY, 0, 0);
            else bounds.add(rotatedX, rotatedY);
        }
        return bounds;
    }

    /** Rotate about the placed center in world/local axes, preserving bed clearance. */
    public static dev.voxelbrew.api.model.BodyInstance rotate(
            dev.voxelbrew.api.model.BodyInstance source,
            dev.voxelbrew.api.model.mesh.MeshData mesh,
            int axis,
            double degrees,
            boolean local) {
        if (axis < 0 || axis > 2 || !Double.isFinite(degrees)) throw new IllegalArgumentException("Invalid rotation");
        if (Math.abs(degrees) < 1e-9) return source;
        var before = MeshGeometry.bounds(MeshGeometry.transform(mesh, source.transform()));
        double x = (before.minX() + before.maxX()) / 2,
                y = (before.minY() + before.maxY()) / 2,
                z = (before.minZ() + before.maxZ()) / 2;
        var rotation = Transform.rotation(axis == 0 ? degrees : 0, axis == 1 ? degrees : 0, axis == 2 ? degrees : 0);
        var matrix = source.transform().matrix();
        matrix[3] = matrix[7] = matrix[11] = 0;
        var frame = local ? new Transform(matrix) : Transform.IDENTITY;
        rotation = frame.compose(rotation).compose(frame.inverse());
        var placed = Transform.translation(x, y, z)
                .compose(rotation)
                .compose(Transform.translation(-x, -y, -z))
                .compose(source.transform());
        var after = MeshGeometry.bounds(MeshGeometry.transform(mesh, placed));
        return new dev.voxelbrew.api.model.BodyInstance(
                source.id(),
                source.bodyId(),
                Transform.translation(0, 0, before.minZ() - after.minZ()).compose(placed));
    }

    private PrintOrientation() {}
}
