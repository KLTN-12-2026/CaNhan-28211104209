package com.carrental.modules.operation.service;

import com.carrental.exception.DomainException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.*;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/** NV3: private condition photos. Never a static resource; served only through the checked endpoints. */
@Component
public class ConditionPhotoStore {
    static final long MAX_INPUT = 5L * 1024 * 1024, MAX_OUTPUT = 2L * 1024 * 1024;
    static final int MAX_SIDE = 1600;
    private final Path root;
    public ConditionPhotoStore(@Value("${app.condition-photo-directory}") String directory) {
        root = Path.of(directory).toAbsolutePath().normalize();
    }

    /** Re-encodes pixels as JPEG at most 1600 px on the long side: metadata, EXIF and trailing payload are dropped. */
    public byte[] normalize(MultipartFile file, String label) {
        if (file == null || file.isEmpty()) throw DomainException.bad("Thiếu ảnh " + label + ".");
        if (file.getSize() > MAX_INPUT) throw DomainException.bad("Ảnh " + label + " vượt 5 MB.");
        try (var stream = ImageIO.createImageInputStream(file.getInputStream())) {
            var readers = stream == null ? null : ImageIO.getImageReaders(stream);
            if (readers == null || !readers.hasNext()) throw DomainException.bad("Ảnh " + label + " không phải JPEG/PNG hợp lệ.");
            var reader = readers.next();
            try {
                if (!Set.of("JPEG", "JPG", "PNG").contains(reader.getFormatName().toUpperCase(Locale.ROOT)))
                    throw DomainException.bad("Ảnh " + label + " phải là JPEG hoặc PNG.");
                reader.setInput(stream, true, true);
                int w = reader.getWidth(0), h = reader.getHeight(0);
                if (w < 1 || h < 1 || (long) w * h > 30_000_000) throw DomainException.bad("Ảnh " + label + " vượt giới hạn 30 triệu điểm ảnh.");
                BufferedImage source = reader.read(0);
                double scale = Math.min(1.0, (double) MAX_SIDE / Math.max(w, h));
                int tw = Math.max(1, (int) Math.round(w * scale)), th = Math.max(1, (int) Math.round(h * scale));
                var image = new BufferedImage(tw, th, BufferedImage.TYPE_INT_RGB);
                var g = image.createGraphics();
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.setColor(java.awt.Color.WHITE); g.fillRect(0, 0, tw, th);
                g.drawImage(source, 0, 0, tw, th, null); g.dispose();
                var writer = ImageIO.getImageWritersByFormatName("jpeg").next();
                var output = new ByteArrayOutputStream();
                try (var out = ImageIO.createImageOutputStream(output)) {
                    writer.setOutput(out);
                    ImageWriteParam param = writer.getDefaultWriteParam();
                    param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT); param.setCompressionQuality(0.85f);
                    writer.write(null, new IIOImage(image, null, null), param);
                } finally { writer.dispose(); }
                if (output.size() > MAX_OUTPUT) throw DomainException.bad("Ảnh " + label + " sau xử lý quá lớn.");
                return output.toByteArray();
            } finally { reader.dispose(); }
        } catch (IOException e) { throw DomainException.bad("Không đọc được ảnh " + label + "."); }
    }

    public String write(byte[] bytes) {
        String key = UUID.randomUUID() + ".jpg";
        try { Files.createDirectories(root); Files.write(path(key), bytes, StandardOpenOption.CREATE_NEW); return key; }
        catch (IOException e) { throw new IllegalStateException("Không lưu được ảnh hiện trạng."); }
    }
    public byte[] read(String key) {
        try { return Files.readAllBytes(path(key)); } catch (IOException e) { throw DomainException.missing(); }
    }
    /** Only for files written by a request that then failed: nothing references them. */
    public void discard(String key) {
        try { Files.deleteIfExists(path(key)); } catch (IOException | RuntimeException ignored) { /* an orphan file is harmless */ }
    }
    private Path path(String key) {
        if (key == null || !key.matches("[a-f0-9-]{36}\\.jpg")) throw DomainException.missing();
        return root.resolve(key);
    }
}
