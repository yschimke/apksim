package dev.apksim.art;

import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.util.concurrent.BlockingQueue;
import javax.swing.*;

/** A desktop window on the same pixels and event queue as headless control. */
final class Display extends JPanel implements AutoCloseable {
  private final BlockingQueue<Control.Request> queue;
  private JFrame window;
  private BufferedImage frame;

  Display(String name, BlockingQueue<Control.Request> requests) throws Exception {
    queue = requests;
    SwingUtilities.invokeAndWait(() -> {
      window = new JFrame(name + " — apksim (art)");
      window.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
      window.addWindowListener(new WindowAdapter() {
        @Override public void windowClosing(WindowEvent e) { send("quit"); }
      });
      window.setContentPane(this);
      addMouseListener(new MouseAdapter() {
        private int x, y;
        private boolean pressed;
        @Override public void mousePressed(MouseEvent e) {
          pressed = ready();
          if (!pressed) return;
          x = e.getX() * frame.getWidth() / getWidth();
          y = e.getY() * frame.getHeight() / getHeight();
        }
        @Override public void mouseReleased(MouseEvent e) {
          if (!pressed) return;
          pressed = false;
          if (!ready()) return;
          int endX = e.getX() * frame.getWidth() / getWidth();
          int endY = e.getY() * frame.getHeight() / getHeight();
          if (Math.abs(x - endX) + Math.abs(y - endY) < 12) send("tap " + x + " " + y);
          else send("drag " + x + " " + y + " " + endX + " " + endY);
        }
      });
      addMouseWheelListener(e -> {
        if (!ready()) return;
        int x = e.getX() * frame.getWidth() / getWidth();
        int y = e.getY() * frame.getHeight() / getHeight();
        send("drag " + x + " " + y + " " + x + " " + (y - Math.round(e.getPreciseWheelRotation() * 144)));
      });
      window.setFocusTraversalKeysEnabled(false);
      window.addKeyListener(new KeyAdapter() {
        @Override public void keyTyped(KeyEvent e) {
          if (!Character.isISOControl(e.getKeyChar())) send("type " + e.getKeyChar());
        }
        @Override public void keyPressed(KeyEvent e) {
          String key = switch (e.getKeyCode()) {
            case KeyEvent.VK_ESCAPE -> "back";
            case KeyEvent.VK_UP -> "key DPAD_UP";
            case KeyEvent.VK_DOWN -> "key DPAD_DOWN";
            case KeyEvent.VK_LEFT -> "key DPAD_LEFT";
            case KeyEvent.VK_RIGHT -> "key DPAD_RIGHT";
            case KeyEvent.VK_ENTER -> "key DPAD_CENTER";
            case KeyEvent.VK_TAB -> e.isShiftDown() ? "key TAB shift" : "key TAB";
            case KeyEvent.VK_BACK_SPACE -> "key DEL";
            default -> null;
          };
          if (key != null) send(key);
        }
      });
    });
  }

  private boolean ready() { return frame != null && getWidth() > 0 && getHeight() > 0; }

  private void send(String line) {
    Control.Request r = new Control.Request(line, true);
    r.sent().countDown(); // no socket waiting for a reply
    queue.offer(r);
  }

  void show(BufferedImage image) throws Exception {
    // Bound the number of full-size frames retained when the desktop falls behind.
    SwingUtilities.invokeAndWait(() -> {
      if (frame == null || image.getWidth() != frame.getWidth() || image.getHeight() != frame.getHeight()) {
        Rectangle screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        double scale = Math.min(1, Math.min(screen.width * 0.85 / image.getWidth(), screen.height * 0.85 / image.getHeight()));
        setPreferredSize(new Dimension((int) (image.getWidth() * scale), (int) (image.getHeight() * scale)));
        window.pack();
        window.setLocationRelativeTo(null);
        window.setVisible(true);
      }
      frame = image;
      repaint();
    });
  }

  @Override protected void paintComponent(Graphics g) {
    super.paintComponent(g);
    if (frame == null) return;
    ((Graphics2D) g).setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
    g.drawImage(frame, 0, 0, getWidth(), getHeight(), null);
  }

  @Override public void close() { SwingUtilities.invokeLater(window::dispose); }
}
