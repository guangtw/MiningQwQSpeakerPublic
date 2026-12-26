package com.example.client;

import org.junit.Test;
import java.awt.image.BufferedImage;
import java.io.*;
import javax.imageio.ImageIO;
import static org.junit.Assert.*;

public class AlbumHeaderTest {
    @Test public void validatesDimensionsBeforeNativeDecoding() throws Exception {
        for (int width : new int[]{2048, 2049}) {
            var data = new ByteArrayOutputStream();
            ImageIO.write(new BufferedImage(width, 2, BufferedImage.TYPE_INT_RGB), "png", data);
            if (width == 2048) AlbumArtCachePolicy.validateImage(data.toByteArray());
            else assertThrows(IOException.class, () -> AlbumArtCachePolicy.validateImage(data.toByteArray()));
        }
        assertThrows(IOException.class, () -> AlbumArtCachePolicy.validateImage(new byte[30]));
    }
}
