package com.lanlink.client;

import javax.imageio.ImageIO;
import javax.swing.ImageIcon;
import javax.swing.JComponent;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.URL;

/** Loads the supplied SYNQ artwork for the splash branding and compact app icons. */
final class SynqLogo extends JComponent {
    private static final BufferedImage ARTWORK = loadArtwork();
    private static final int CROP_X = 450, CROP_Y = 420, CROP_WIDTH = 1100, CROP_HEIGHT = 800;
    private final BufferedImage mark;
    private final int size;

    SynqLogo(int size) {
        this.size = size;
        this.mark = createMark(size);
        setOpaque(false);
        setPreferredSize(new Dimension(size, size));
        setMinimumSize(new Dimension(size, size));
        setMaximumSize(new Dimension(size, size));
    }

    static ImageIcon fullLogoIcon(int size) {
        Image scaled = ARTWORK.getScaledInstance(size, size, Image.SCALE_SMOOTH);
        return new ImageIcon(scaled);
    }

    static BufferedImage iconImage(int size) { return createMark(size); }

    private static BufferedImage loadArtwork() {
        URL resource = SynqLogo.class.getResource("/images/synq-tech-logo.png");
        if (resource == null) throw new IllegalStateException("Missing SYNQ logo resource");
        try { return ImageIO.read(resource); }
        catch (IOException ex) { throw new IllegalStateException("Unable to load SYNQ logo", ex); }
    }

    private static BufferedImage createMark(int size) {
        BufferedImage result = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = result.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        int x = Math.max(0, Math.min(CROP_X, ARTWORK.getWidth() - 1));
        int y = Math.max(0, Math.min(CROP_Y, ARTWORK.getHeight() - 1));
        int width = Math.min(CROP_WIDTH, ARTWORK.getWidth() - x);
        int height = Math.min(CROP_HEIGHT, ARTWORK.getHeight() - y);
        g.drawImage(ARTWORK, 0, 0, size, size, x, y, x + width, y + height, null);
        g.dispose();
        return result;
    }

    @Override protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.drawImage(mark, 0, 0, Math.min(size, getWidth()), Math.min(size, getHeight()), null);
        g.dispose();
    }
}
