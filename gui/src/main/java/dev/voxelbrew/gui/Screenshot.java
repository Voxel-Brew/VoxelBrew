package dev.voxelbrew.gui;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.image.Image;
import javafx.scene.image.PixelFormat;
import javax.imageio.ImageIO;

final class Screenshot {
    static void save(Scene scene, Path path) throws IOException {
        save(scene.snapshot(null), path);
    }

    static void save(Node node, Path path) throws IOException {
        save(node.snapshot(null, null), path);
    }

    private static void save(Image snapshot, Path path) throws IOException {
        int width = (int) snapshot.getWidth(), height = (int) snapshot.getHeight();
        int[] pixels = new int[width * height];
        snapshot.getPixelReader().getPixels(0, 0, width, height, PixelFormat.getIntArgbInstance(), pixels, 0, width);
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, width, height, pixels, 0, width);
        Path parent = path.toAbsolutePath().getParent();
        if (parent == null) throw new java.io.IOException("Expected a screenshot file: " + path);
        Files.createDirectories(parent);
        ImageIO.write(image, "png", path.toFile());
    }

    private Screenshot() {}
}
