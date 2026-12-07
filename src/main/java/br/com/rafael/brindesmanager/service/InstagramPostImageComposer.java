package br.com.rafael.brindesmanager.service;

import org.springframework.stereotype.Component;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.*;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Iterator;

/**
 * Monta a arte final vertical 4:5 (1024x1280) compondo a foto real selecionada do catálogo
 * sobre o fundo gerado, preservando integralmente a cor, o formato e as proporções do produto.
 */
@Component
public class InstagramPostImageComposer {

    public static final int CANVAS_WIDTH = 1024;
    public static final int CANVAS_HEIGHT = 1280;
    private static final int MAX_PRODUCT_WIDTH = 680;
    private static final int MAX_PRODUCT_HEIGHT = 740;

    public ComposedImage compose(byte[] backgroundBytes, byte[] productPhotoBytes) {
        BufferedImage background = readImage(backgroundBytes, "Não foi possível decodificar o fundo gerado.");
        BufferedImage productRaw = readImage(productPhotoBytes, "Não foi possível decodificar a foto do produto.");

        BufferedImage canvas = new BufferedImage(CANVAS_WIDTH, CANVAS_HEIGHT, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = canvas.createGraphics();
        try {
            applyHighQualityHints(g);
            drawCover(g, background, CANVAS_WIDTH, CANVAS_HEIGHT);

            BufferedImage productCutout = prepareProductCutout(productRaw);
            Rectangle bounds = findVisibleBounds(productCutout);
            BufferedImage cropped = productCutout.getSubimage(bounds.x, bounds.y, bounds.width, bounds.height);

            // Escala estritamente proporcional preservando formato e proporções reais do produto
            double scale = Math.min(
                    (double) MAX_PRODUCT_WIDTH / cropped.getWidth(),
                    (double) MAX_PRODUCT_HEIGHT / cropped.getHeight()
            );
            int drawW = Math.max(1, (int) Math.round(cropped.getWidth() * scale));
            int drawH = Math.max(1, (int) Math.round(cropped.getHeight() * scale));

            int drawX = (CANVAS_WIDTH - drawW) / 2;
            int idealY = (int) Math.round(CANVAS_HEIGHT * 0.56 - drawH * 0.5);
            int drawY = Math.max(140, Math.min(CANVAS_HEIGHT - drawH - 110, idealY));

            drawContactShadow(g, drawX, drawY, drawW, drawH);
            g.drawImage(cropped, drawX, drawY, drawW, drawH, null);
        } finally {
            g.dispose();
        }

        byte[] jpegBytes = encodeJpeg(canvas, 0.92f);
        return new ComposedImage(jpegBytes, "image/jpeg", CANVAS_WIDTH, CANVAS_HEIGHT);
    }

    private BufferedImage readImage(byte[] bytes, String errorMessage) {
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException(errorMessage);
        }
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
            if (image == null || image.getWidth() <= 0 || image.getHeight() <= 0) {
                throw new IllegalArgumentException(errorMessage);
            }
            return image;
        } catch (IOException ex) {
            throw new IllegalArgumentException(errorMessage, ex);
        }
    }

    private void drawCover(Graphics2D g, BufferedImage src, int targetW, int targetH) {
        double srcRatio = (double) src.getWidth() / src.getHeight();
        double targetRatio = (double) targetW / targetH;

        int cropW;
        int cropH;
        int cropX;
        int cropY;
        if (srcRatio > targetRatio) {
            cropH = src.getHeight();
            cropW = (int) Math.round(cropH * targetRatio);
            cropX = (src.getWidth() - cropW) / 2;
            cropY = 0;
        } else {
            cropW = src.getWidth();
            cropH = (int) Math.round(cropW / targetRatio);
            cropX = 0;
            cropY = (src.getHeight() - cropH) / 2;
        }
        g.drawImage(src, 0, 0, targetW, targetH, cropX, cropY, cropX + cropW, cropY + cropH, null);
    }

    /**
     * Se a foto do catálogo já tiver transparência nas bordas, preserva-a.
     * Caso contrário, se possuir fundo claro uniforme conectado às bordas (típico de foto de catálogo),
     * remove apenas o fundo conectado às bordas preservando 100% do produto interno.
     */
    BufferedImage prepareProductCutout(BufferedImage src) {
        int w = src.getWidth();
        int h = src.getHeight();
        BufferedImage argb = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = argb.createGraphics();
        try {
            g.drawImage(src, 0, 0, null);
        } finally {
            g.dispose();
        }

        if (hasCornerTransparency(argb)) {
            return argb;
        }

        int[] corners = {
                argb.getRGB(0, 0),
                argb.getRGB(w - 1, 0),
                argb.getRGB(0, h - 1),
                argb.getRGB(w - 1, h - 1)
        };
        int bgR = 0, bgG = 0, bgB = 0;
        for (int c : corners) {
            bgR += (c >> 16) & 0xFF;
            bgG += (c >> 8) & 0xFF;
            bgB += c & 0xFF;
        }
        bgR /= 4;
        bgG /= 4;
        bgB /= 4;

        // Aplica recorte automático apenas se as bordas forem um fundo claro e uniforme (estúdio/catálogo)
        if (!isUniformLightBackground(corners, bgR, bgG, bgB)) {
            return argb;
        }

        boolean[] visited = new boolean[w * h];
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        int hardThreshold = 34;
        int softThreshold = 58;

        for (int x = 0; x < w; x++) {
            enqueueIfNearBg(argb, x, 0, w, bgR, bgG, bgB, hardThreshold, visited, queue);
            enqueueIfNearBg(argb, x, h - 1, w, bgR, bgG, bgB, hardThreshold, visited, queue);
        }
        for (int y = 0; y < h; y++) {
            enqueueIfNearBg(argb, 0, y, w, bgR, bgG, bgB, hardThreshold, visited, queue);
            enqueueIfNearBg(argb, w - 1, y, w, bgR, bgG, bgB, hardThreshold, visited, queue);
        }

        int removedCount = 0;
        int[] dx = {1, -1, 0, 0};
        int[] dy = {0, 0, 1, -1};

        while (!queue.isEmpty()) {
            int idx = queue.poll();
            int x = idx % w;
            int y = idx / w;
            int rgb = argb.getRGB(x, y);
            argb.setRGB(x, y, rgb & 0x00FFFFFF);
            removedCount++;

            for (int d = 0; d < 4; d++) {
                int nx = x + dx[d];
                int ny = y + dy[d];
                if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue;
                int nIdx = ny * w + nx;
                if (visited[nIdx]) continue;
                double dist = colorDistance(argb.getRGB(nx, ny), bgR, bgG, bgB);
                if (dist <= hardThreshold) {
                    visited[nIdx] = true;
                    queue.add(nIdx);
                } else if (dist <= softThreshold) {
                    // Suavização anti-aliasing de 1px na fronteira do produto
                    visited[nIdx] = true;
                    int nRgb = argb.getRGB(nx, ny);
                    int alpha = (int) Math.round(255.0 * (dist - hardThreshold) / (softThreshold - hardThreshold));
                    alpha = Math.max(0, Math.min(255, alpha));
                    argb.setRGB(nx, ny, (alpha << 24) | (nRgb & 0x00FFFFFF));
                }
            }
        }

        // Proteção: se quase toda a imagem fosse removida (ex.: produto totalmente branco sem contraste), mantém original
        if (removedCount > (long) w * h * 97 / 100) {
            BufferedImage fallback = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            Graphics2D fg = fallback.createGraphics();
            try {
                fg.drawImage(src, 0, 0, null);
            } finally {
                fg.dispose();
            }
            return fallback;
        }
        return argb;
    }

    private boolean hasCornerTransparency(BufferedImage img) {
        int w = img.getWidth();
        int h = img.getHeight();
        int transparentCorners = 0;
        int[] corners = {
                img.getRGB(0, 0),
                img.getRGB(w - 1, 0),
                img.getRGB(0, h - 1),
                img.getRGB(w - 1, h - 1)
        };
        for (int c : corners) {
            int alpha = (c >>> 24) & 0xFF;
            if (alpha < 240) {
                transparentCorners++;
            }
        }
        return transparentCorners >= 2;
    }

    private boolean isUniformLightBackground(int[] corners, int bgR, int bgG, int bgB) {
        if (bgR < 215 || bgG < 215 || bgB < 215) {
            return false;
        }
        for (int c : corners) {
            if (colorDistance(c, bgR, bgG, bgB) > 28) {
                return false;
            }
        }
        return true;
    }

    private void enqueueIfNearBg(BufferedImage img, int x, int y, int w, int bgR, int bgG, int bgB,
                                 int threshold, boolean[] visited, ArrayDeque<Integer> queue) {
        int idx = y * w + x;
        if (visited[idx]) return;
        if (colorDistance(img.getRGB(x, y), bgR, bgG, bgB) <= threshold) {
            visited[idx] = true;
            queue.add(idx);
        }
    }

    private double colorDistance(int rgb, int r2, int g2, int b2) {
        int dr = ((rgb >> 16) & 0xFF) - r2;
        int dg = ((rgb >> 8) & 0xFF) - g2;
        int db = (rgb & 0xFF) - b2;
        return Math.sqrt(dr * dr + dg * dg + db * db);
    }

    private Rectangle findVisibleBounds(BufferedImage img) {
        int w = img.getWidth();
        int h = img.getHeight();
        int minX = w, minY = h, maxX = -1, maxY = -1;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int alpha = (img.getRGB(x, y) >>> 24) & 0xFF;
                if (alpha > 15) {
                    if (x < minX) minX = x;
                    if (y < minY) minY = y;
                    if (x > maxX) maxX = x;
                    if (y > maxY) maxY = y;
                }
            }
        }
        if (maxX < minX || maxY < minY) {
            return new Rectangle(0, 0, w, h);
        }
        int pad = 2;
        minX = Math.max(0, minX - pad);
        minY = Math.max(0, minY - pad);
        maxX = Math.min(w - 1, maxX + pad);
        maxY = Math.min(h - 1, maxY + pad);
        return new Rectangle(minX, minY, maxX - minX + 1, maxY - minY + 1);
    }

    private void drawContactShadow(Graphics2D g, int drawX, int drawY, int drawW, int drawH) {
        int shadowW = Math.max(40, (int) Math.round(drawW * 0.78));
        int shadowH = Math.max(18, (int) Math.round(drawH * 0.08));
        int cx = drawX + drawW / 2;
        int cy = drawY + drawH - Math.max(4, shadowH / 4);

        Graphics2D sg = (Graphics2D) g.create();
        try {
            sg.translate(cx, cy);
            sg.scale(1.0, (double) shadowH / shadowW);
            float radius = shadowW / 2.0f;
            RadialGradientPaint paint = new RadialGradientPaint(
                    new Point2D.Float(0, 0),
                    radius,
                    new float[]{0.0f, 0.55f, 1.0f},
                    new Color[]{
                            new Color(15, 23, 42, 75),
                            new Color(15, 23, 42, 32),
                            new Color(15, 23, 42, 0)
                    }
            );
            sg.setPaint(paint);
            sg.fillOval((int) -radius, (int) -radius, shadowW, shadowW);
        } finally {
            sg.dispose();
        }
    }

    private void applyHighQualityHints(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    }

    private byte[] encodeJpeg(BufferedImage image, float quality) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpg");
            if (!writers.hasNext()) {
                ImageIO.write(image, "jpg", baos);
                return baos.toByteArray();
            }
            ImageWriter writer = writers.next();
            try (MemoryCacheImageOutputStream out = new MemoryCacheImageOutputStream(baos)) {
                writer.setOutput(out);
                ImageWriteParam param = writer.getDefaultWriteParam();
                if (param.canWriteCompressed()) {
                    param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                    param.setCompressionQuality(quality);
                }
                writer.write(null, new IIOImage(image, null, null), param);
            } finally {
                writer.dispose();
            }
            return baos.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Erro ao codificar a arte final 4:5 em JPEG.", ex);
        }
    }

    public record ComposedImage(byte[] bytes, String contentType, int width, int height) {}
}
