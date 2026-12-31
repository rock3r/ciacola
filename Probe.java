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
                            now[0] += System.currentTimeMillis() % 1000000 + " " + f.getTitle() + " " + p + " fsw=" + (w.getGraphicsConfiguration().getDevice().getFullScreenWindow() == w) + " bounds=" + w.getBounds() + " insets=" + w.getInsets()
                                + (m == null ? " no menu bar" : " menu@" + System.identityHashCode(m) + " " + m.getBounds() + " preferred=" + m.getPreferredSize() + " set=" + m.isPreferredSizeSet()) + "\n";
                        }
                    });
                    String key = now[0].replaceAll("(?m)^\\d+ ", "");
                    if (!key.equals(last)) System.out.print(now[0]);
                    last = key;
                    Thread.sleep(20);
                } catch (Throwable e) { System.out.println("PROBE " + e); try { Thread.sleep(500); } catch (InterruptedException i) { return; } }
            }
        });
        t.setDaemon(true); t.start();
        Class.forName(System.getProperty("probe.main")).getMethod("main", String[].class).invoke(null, (Object) a);
    }
}
