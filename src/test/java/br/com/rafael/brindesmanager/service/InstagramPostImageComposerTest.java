package br.com.rafael.brindesmanager.service;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

class InstagramPostImageComposerTest {

    @Test
    void composesEr143bBlueInDedicatedAreaSeparateFromGeneratedAmbientBackgroundPreservingProportions() throws Exception {
        InstagramPostImageComposer composer = new InstagramPostImageComposer();

        // Fundo já gerado (ambientação bege quente) — sem gastar nova geração de IA
        byte[] existingGeneratedBackground = createSolidJpeg(1024, 1280, new Color(224, 198, 168));

        // Foto real de catálogo da ER143B azul (retangular 600x800 para verificar preservação exata de proporção)
        BufferedImage er143bBlueCatalog = new BufferedImage(600, 800, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = er143bBlueCatalog.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, 600, 800);
        // Corpo azul da ER143B
        g.setColor(new Color(20, 85, 200));
        g.fillRoundRect(160, 80, 280, 640, 32, 32);
        g.dispose();

        ByteArrayOutputStream productOut = new ByteArrayOutputStream();
        ImageIO.write(er143bBlueCatalog, "jpg", productOut);

        InstagramPostImageComposer.ComposedImage composed =
                composer.compose(existingGeneratedBackground, productOut.toByteArray());

        assertThat(composed.width()).isEqualTo(1024);
        assertThat(composed.height()).isEqualTo(1280);
        assertThat(composed.contentType()).isEqualTo("image/jpeg");

        BufferedImage result = ImageIO.read(new ByteArrayInputStream(composed.bytes()));
        assertThat(result.getWidth()).isEqualTo(1024);
        assertThat(result.getHeight()).isEqualTo(1280);

        // 1. Área superior (ambientação separada, y=300): contém apenas o fundo bege gerado, sem o azul do produto
        Color ambientCenter = new Color(result.getRGB(512, 300));
        assertThat(ambientCenter.getRed()).isBetween(210, 238);
        assertThat(ambientCenter.getGreen()).isBetween(185, 212);
        assertThat(ambientCenter.getBlue()).isBetween(155, 182);

        // 2. Área inferior própria do produto (y=968, centro do painel): preserva o azul intenso da ER143B real
        int productCenterY = InstagramPostImageComposer.PRODUCT_PANEL_Y
                + InstagramPostImageComposer.PRODUCT_PANEL_HEIGHT / 2;
        Color productCenter = new Color(result.getRGB(512, productCenterY));
        assertThat(productCenter.getBlue()).isGreaterThan(165);
        assertThat(productCenter.getBlue()).isGreaterThan(productCenter.getRed() + 100);

        // 3. Lateral esquerda do painel do produto permanece branca (sem esticar a foto retangular 600x800)
        Color cardLeftWhite = new Color(result.getRGB(100, productCenterY));
        assertThat(cardLeftWhite.getRed()).isGreaterThan(240);
        assertThat(cardLeftWhite.getGreen()).isGreaterThan(240);
        assertThat(cardLeftWhite.getBlue()).isGreaterThan(240);
    }

    private byte[] createSolidJpeg(int width, int height, Color color) throws Exception {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(color);
        g.fillRect(0, 0, width, height);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", out);
        return out.toByteArray();
    }
}
