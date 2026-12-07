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
    void composesEr143bBlueRealCatalogPhotoOnto4x5BackgroundPreservingBlueColorAndProportions() throws Exception {
        InstagramPostImageComposer composer = new InstagramPostImageComposer();

        // Fundo 4:5 bege claro simulando mesa clara gerada pelo FLUX.2 Klein 4B
        byte[] backgroundBytes = createSolidJpeg(1024, 1280, new Color(235, 224, 206));

        // Foto de catálogo simulando a ER143B azul em fundo branco (formato vertical de garrafa/caneta)
        BufferedImage er143bCatalog = new BufferedImage(600, 600, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = er143bCatalog.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, 600, 600);
        // Produto ER143B azul no centro (180x420)
        g.setColor(new Color(22, 82, 195));
        g.fillRoundRect(210, 90, 180, 420, 28, 28);
        g.dispose();

        ByteArrayOutputStream productOut = new ByteArrayOutputStream();
        ImageIO.write(er143bCatalog, "jpg", productOut);

        InstagramPostImageComposer.ComposedImage composed = composer.compose(backgroundBytes, productOut.toByteArray());

        assertThat(composed.width()).isEqualTo(1024);
        assertThat(composed.height()).isEqualTo(1280);
        assertThat(composed.contentType()).isEqualTo("image/jpeg");

        BufferedImage result = ImageIO.read(new ByteArrayInputStream(composed.bytes()));
        assertThat(result.getWidth()).isEqualTo(1024);
        assertThat(result.getHeight()).isEqualTo(1280);

        // Canto superior esquerdo deve preservar o fundo bege claro (não o branco do catálogo)
        Color corner = new Color(result.getRGB(40, 40));
        assertThat(corner.getRed()).isBetween(220, 245);
        assertThat(corner.getBlue()).isLessThan(220);

        // Centro da arte final deve preservar a cor azul intensa da ER143B real
        Color center = new Color(result.getRGB(512, 700));
        assertThat(center.getBlue()).isGreaterThan(160);
        assertThat(center.getBlue()).isGreaterThan(center.getRed() + 90);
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
