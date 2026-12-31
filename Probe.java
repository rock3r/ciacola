import java.awt.*;
import javax.swing.*;
import java.util.*;

public class Probe {
    public static void main(String[] a) throws Exception {
        Thread t = new Thread(() -> {
            String last = "";
            while (true) {
                try {
                    String[] now = { "" };
                    SwingUtilities.invokeAndWait(() -> {
                        for (Window w : Window.getWindows()) if (w instanceof JFrame f && w.isShowing()) {
                            JMenuBar m = f.getJMenuBar(); Object p = "?";
                            try { p = w.getClass().getMethod("getPlacement").invoke(w); } catch (Exception e) { p = e; }
                            now[0] += f.getTitle() + " " + p + " fsw=" + (w.getGraphicsConfiguration().getDevice().getFullScreenWindow() == w) + " bounds=" + w.getBounds() + " insets=" + w.getInsets()
                                + (m == null ? " no menu bar" : " menu@" + System.identityHashCode(m) + " " + m.getBounds() + " preferred=" + m.getPreferredSize() + " set=" + m.isPreferredSizeSet()) + "\n";
                        }
                    });
                    if (!now[0].equals(last)) System.out.print("PROBE " + System.currentTimeMillis() % 1000000 + "\n" + now[0]);
                    last = now[0];
                    Thread.sleep(20);
                } catch (Throwable e) { System.out.println("PROBE " + e); try { Thread.sleep(500); } catch (InterruptedException i) { return; } }
            }
        });
        t.setDaemon(true); t.start();
        Class.forName(System.getProperty("probe.main")).getMethod("main", String[].class).invoke(null, (Object) a);
    }
}
