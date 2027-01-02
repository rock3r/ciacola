import java.awt.*; import java.awt.datatransfer.*; import java.awt.dnd.*; import java.io.*; import java.util.*; import javax.swing.*;
public class DropProbe { public static void main(String[] a) throws Exception {
  PrintStream o = new PrintStream(new FileOutputStream(a[0]), true, "UTF-8");
  EventQueue.invokeLater(() -> { JFrame f = new JFrame("probe"); f.setBounds(50, 50, 700, 700); f.setAlwaysOnTop(false);
    new DropTarget(f.getContentPane(), DnDConstants.ACTION_COPY, new DropTargetAdapter() { public void drop(DropTargetDropEvent e) {
      o.println("#### drop, actions " + e.getSourceActions()); e.acceptDrop(DnDConstants.ACTION_COPY); Transferable t = e.getTransferable(); Set<String> seen = new HashSet<>();
      for (DataFlavor d : t.getTransferDataFlavors()) { String m = d.getMimeType(); boolean main = d.equals(DataFlavor.javaFileListFlavor) || d.equals(DataFlavor.imageFlavor) || m.contains("java.lang.String");
        if (!main) { if (seen.add(m.split(";")[0])) o.println("offers " + m); continue; }
        try { Object v = t.getTransferData(d); String s = String.valueOf(v); o.println("READ " + m + " = " + s.substring(0, Math.min(300, s.length())).replace('\n', '|')); if (v instanceof java.util.List<?> l) for (Object x : l) o.println("   file " + x + " exists " + ((File) x).exists() + " size " + ((File) x).length()); }
        catch (Throwable x) { StringWriter w = new StringWriter(); x.printStackTrace(new PrintWriter(w)); o.println("FAIL " + m + " " + w.toString().lines().limit(14).toList()); } }
      e.dropComplete(true); } }, true);
    f.setVisible(true); }); } }
