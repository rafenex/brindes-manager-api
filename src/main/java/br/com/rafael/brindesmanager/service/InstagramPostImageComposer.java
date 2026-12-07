package br.com.rafael.brindesmanager.service;

import org.springframework.stereotype.Component;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.*;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;

/**
 * Monta a arte final vertical 4:5 (1024x1280) em duas áreas separadas:
 * - Área superior (ambientação): exibe o fundo gerado a partir da descrição do post.
 * - Área inferior (produto): exibe a foto real selecionada no catálogo em painel próprio,
 *   preservando integralmente a cor, o formato e as proporções do produto sem distorção.
 */
@Component
public class InstagramPostImageComposer {

    public static final int CANVAS_WIDTH = 1024;
    public static final int CANVAS_HEIGHT = 1280;

    // Área superior: ambientação gerada (sem sobreposição do produto)
    public static final int AMBIENT_AREA_HEIGHT = 660;

    // Área inferior: painel próprio para a foto real do catálogo
    public static final int PRODUCT_PANEL_MARGIN_X = 40;
    public static final int PRODUCT_PANEL_Y = AMBIENT_AREA_HEIGHT + 36;
    public static final int PRODUCT_PANEL_WIDTH = CANVAS_WIDTH - (PRODUCT_PANEL_MARGIN_X * 2);
    public static final int PRODUCT_PANEL_HEIGHT = CANVAS_HEIGHT - PRODUCT_PANEL_Y - 40;
    private static final int PRODUCT_INNER_PADDING = 36;
    private static final int PANEL_CORNER_RADIUS = 28;

    public ComposedImage compose(byte[] backgroundBytes, byte[] productPhotoBytes) {
        BufferedImage background = readImage(backgroundBytes, "Não foi possível decodificar o fundo gerado.");
        BufferedImage productRaw = readImage(productPhotoBytes, "Não foi possível decodificar a foto do produto.");

        BufferedImage canvas = new BufferedImage(CANVAS_WIDTH, CANVAS_HEIGHT, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = canvas.createGraphics();
        try {
            applyHighQualityHints(g);

            // 1. Base neutra clara para a área própria do produto
            g.setColor(new Color(248, 250, 252)); // #F8FAFC
            g.fillRect(0, 0, CANVAS_WIDTH, CANVAS_HEIGHT);

            // 2. Área superior separada: ambientação gerada em cover mantendo proporção
            Shape prevClip = g.getClip();
            g.setClip(0, 0, CANVAS_WIDTH, AMBIENT_AREA_HEIGHT);
            drawCover(g, background, CANVAS_WIDTH, AMBIENT_AREA_HEIGHT);
            g.setClip(prevClip);

            // Linha divisória sutil separando ambientação e área do produto
            g.setColor(new Color(226, 232, 240)); // #E2E8F0
            g.fillRect(0, AMBIENT_AREA_HEIGHT, CANVAS_WIDTH, 2);

            // 3. Painel próprio do produto com sombra suave e cantos arredondados
            drawProductCard(g);

            // 4. Foto real do catálogo em escala estritamente proporcional (contain) dentro da área útil
            int maxW = PRODUCT_PANEL_WIDTH - (PRODUCT_INNER_PADDING * 2);
            int maxH = PRODUCT_PANEL_HEIGHT - (PRODUCT_INNER_PADDING * 2);
            double scale = Math.min(
                    (double) maxW / productRaw.getWidth(),
                    (double) maxH / productRaw.getHeight()
            );
            int drawW = Math.max(1, (int) Math.round(productRaw.getWidth() * scale));
            int drawH = Math.max(1, (int) Math.round(productRaw.getHeight() * scale));

            int drawX = PRODUCT_PANEL_MARGIN_X + (PRODUCT_PANEL_WIDTH - drawW) / 2;
            int drawY = PRODUCT_PANEL_Y + (PRODUCT_PANEL_HEIGHT - drawH) / 2;

            g.drawImage(productRaw, drawX, drawY, drawW, drawH, null);
        } finally {
            g.dispose();
        }

        byte[] jpegBytes = encodeJpeg(canvas, 0.92f);
        return new ComposedImage(jpegBytes, "image/jpeg", CANVAS_WIDTH, CANVAS_HEIGHT);
    }

    private void drawProductCard(Graphics2D g) {
        // Sombra suave sob o painel do produto
        g.setColor(new Color(15, 23, 42, 18));
        g.fill(new RoundRectangle2D.Double(
                PRODUCT_PANEL_MARGIN_X + 2,
                PRODUCT_PANEL_Y + 6,
                PRODUCT_PANEL_WIDTH,
                PRODUCT_PANEL_HEIGHT,
                PANEL_CORNER_RADIUS,
                PANEL_CORNER_RADIUS
        ));

        // Cartão branco limpo para destacar a foto real do catálogo
        RoundRectangle2D card = new RoundRectangle2D.Double(
                PRODUCT_PANEL_MARGIN_X,
                PRODUCT_PANEL_Y,
                PRODUCT_PANEL_WIDTH,
                PRODUCT_PANEL_HEIGHT,
                PANEL_CORNER_RADIUS,
                PANEL_CORNER_RADIUS
        );
        g.setColor(Color.WHITE);
        g.fill(card);

        g.setColor(new Color(226, 232, 240));
        g.setStroke(new BasicStroke(2f));
        g.draw(card);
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
