package com.customdiscs.audio;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CoverArtTest {
    @Test
    void labelUsesDominantEmbeddedCoverColorAndFallsBackToGray() throws IOException {
        int dominant = 0xAC4722;
        var image = new BufferedImage(CoverArt.SIDE, CoverArt.SIDE, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                image.setRGB(x, y, x < 48 ? dominant : 0x395A96);
            }
        }
        var png = new ByteArrayOutputStream();
        ImageIO.write(image, "png", png);
        byte[] audio = {1, 2, 3};
        assertEquals(dominant, CoverArt.labelColor(CoverArt.embed(audio, png.toByteArray())));
        assertEquals(0xE0E0E0, CoverArt.labelColor(audio));
    }
}
