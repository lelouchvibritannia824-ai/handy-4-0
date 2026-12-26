package de.taschenhandy;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

/** Fotos in .minecraft/screenshots/handy */
public final class Photos {
    private static final Identifier PREVIEW = Identifier.fromNamespaceAndPath("taschenhandy", "preview");
    private static List<Path> cache;
    private static Path loaded;
    public static int width = 16, height = 9;

    private Photos() {}

    private static Path dir() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve("screenshots").resolve("handy");
    }

    public static List<Path> list() {
        if (cache != null) return cache;
        cache = new ArrayList<>();
        if (Files.isDirectory(dir())) {
            try (Stream<Path> s = Files.list(dir())) {
                s.filter(p -> p.toString().endsWith(".png"))
                        .sorted(Comparator.reverseOrder()).forEach(cache::add);
            } catch (IOException e) {
                System.err.println("Taschenhandy: " + e);
            }
        }
        return cache;
    }

    public static void capture(Minecraft mc) {
        String name = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss-SSS")) + ".png";
        Screenshot.takeScreenshot(mc.getMainRenderTarget(), image -> CompletableFuture.runAsync(() -> {
            boolean ok = true;
            try (image) {
                Files.createDirectories(dir());
                image.writeToFile(dir().resolve(name));
            } catch (IOException e) {
                ok = false;
                System.err.println("Taschenhandy: " + e);
            }
            String text = ok ? "Foto gespeichert" : "Foto konnte nicht gespeichert werden";
            mc.execute(() -> {
                cache = null;
                if (mc.player != null) mc.player.displayClientMessage(Component.literal(text), true);
            });
        }));
    }

    /** Laedt das Foto als Textur, null bei Fehler. */
    public static Identifier texture(Path photo) {
        if (photo.equals(loaded)) return PREVIEW;
        try (InputStream in = Files.newInputStream(photo)) {
            NativeImage image = NativeImage.read(in);
            width = image.getWidth();
            height = image.getHeight();
            Minecraft.getInstance().getTextureManager()
                    .register(PREVIEW, new DynamicTexture(() -> "taschenhandy_preview", image));
            loaded = photo;
            return PREVIEW;
        } catch (IOException e) {
            return null;
        }
    }

    public static void delete(Path photo) {
        try {
            Files.deleteIfExists(photo);
        } catch (IOException e) {
            System.err.println("Taschenhandy: " + e);
        }
        cache = null;
        loaded = null;
    }
}
