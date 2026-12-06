package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.exception.BusinessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;

@Component
public class ImageProcessor {

    public static final long MAX_UPLOAD_BYTES = 10L * 1024L * 1024L; // 10 MB
    public static final int MAX_DIMENSION = 1600;
    private static final float JPEG_QUALITY = 0.85f;

    public record ProcessedImage(byte[] bytes, String contentType, String extension, int width, int height) {}

    public ProcessedImage validateAndOptimize(byte[] rawBytes) {
        if (rawBytes == null || rawBytes.length == 0) {
            throw new BusinessException("O arquivo de imagem é obrigatório.");
        }
        if (rawBytes.length > MAX_UPLOAD_BYTES) {
            throw new ResponseStatusException(
                    HttpStatus.PAYLOAD_TOO_LARGE,
                    "A imagem excede o limite máximo de 10 MB."
            );
        }

        if (!isSupportedMagicBytes(rawBytes)) {
            throw new BusinessException("Formato de imagem inválido. Envie um arquivo real JPG, PNG ou WebP.");
        }

        BufferedImage decoded;
        try {
            decoded = ImageIO.read(new ByteArrayInputStream(rawBytes));
        } catch (IOException ex) {
            throw new BusinessException("Não foi possível ler o arquivo de imagem. Verifique se o arquivo não está corrompido.");
        }

        if (decoded == null || decoded.getWidth() <= 0 || decoded.getHeight() <= 0) {
            throw new BusinessException("Conteúdo de imagem inválido ou corrompido. Envie JPG, PNG ou WebP válido.");
        }

        boolean preserveAlpha = hasEffectiveTransparency(decoded);
        BufferedImage resized = resizeIfNeeded(decoded, preserveAlpha);

        try {
            if (preserveAlpha) {
                byte[] pngBytes = encodePng(resized);
                return new ProcessedImage(pngBytes, "image/png", "png", resized.getWidth(), resized.getHeight());
            }
            byte[] jpegBytes = encodeJpeg(resized);
            return new ProcessedImage(jpegBytes, "image/jpeg", "jpg", resized.getWidth(), resized.getHeight());
        } catch (IOException ex) {
            throw new BusinessException("Não foi possível otimizar a imagem enviada.");
        }
    }

    private boolean isSupportedMagicBytes(byte[] bytes) {
        if (bytes.length < 12) {
            return false;
        }
        // JPEG: FF D8 FF
        if ((bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8 && (bytes[2] & 0xFF) == 0xFF) {
            return true;
        }
        // PNG: 89 50 4E 47 0D 0A 1A 0A
        if ((bytes[0] & 0xFF) == 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4E && bytes[3] == 0x47
                && bytes[4] == 0x0D && bytes[5] == 0x0A && bytes[6] == 0x1A && bytes[7] == 0x0A) {
            return true;
        }
        // WebP: RIFF....WEBP
        return bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
                && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P';
    }

    private boolean hasEffectiveTransparency(BufferedImage image) {
        if (!image.getColorModel().hasAlpha()) {
            return false;
        }
        int width = image.getWidth();
        int height = image.getHeight();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int alpha = (image.getRGB(x, y) >>> 24) & 0xFF;
                if (alpha < 255) {
                    return true;
                }
            }
        }
        return false;
    }

    private BufferedImage resizeIfNeeded(BufferedImage source, boolean preserveAlpha) {
        int srcW = source.getWidth();
        int srcH = source.getHeight();
        int targetW = srcW;
        int targetH = srcH;

        // Never upscale smaller images
        if (srcW > MAX_DIMENSION || srcH > MAX_DIMENSION) {
            double scale = Math.min((double) MAX_DIMENSION / srcW, (double) MAX_DIMENSION / srcH);
            targetW = Math.max(1, (int) Math.round(srcW * scale));
            targetH = Math.max(1, (int) Math.round(srcH * scale));
        }

        int imageType = preserveAlpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB;
        BufferedImage output = new BufferedImage(targetW, targetH, imageType);
        Graphics2D g = output.createGraphics();
        try {
            if (!preserveAlpha) {
                g.setColor(Color.WHITE);
                g.fillRect(0, 0, targetW, targetH);
            }
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.drawImage(source, 0, 0, targetW, targetH, null);
        } finally {
            g.dispose();
        }
        return output;
    }

    private byte[] encodePng(BufferedImage image) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", out)) {
            throw new IOException("PNG encoder unavailable");
        }
        return out.toByteArray();
    }

    private byte[] encodeJpeg(BufferedImage image) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) {
            throw new IOException("JPEG encoder unavailable");
        }
        ImageWriter writer = writers.next();
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(ios);
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (param.canWriteCompressed()) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(JPEG_QUALITY);
            }
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }
}
