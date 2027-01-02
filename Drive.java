import java.awt.*;
import java.awt.datatransfer.*;
import java.awt.event.*;
import java.io.File;
import java.nio.file.*;
import java.util.*;
import javax.imageio.ImageIO;

/** Runs the lines of a script against the real desktop: start, wait, shot, click, double, type, key, files. */
public class Drive {
    static Robot robot;
    static Process app;

    static void press(String combo) {
        java.util.List<Integer> keys = new ArrayList<>();
        for (String k : combo.split("\\+")) {
            int code = switch (k) {
                case "ctrl" -> KeyEvent.VK_CONTROL; case "alt" -> KeyEvent.VK_ALT; case "shift" -> KeyEvent.VK_SHIFT;
                case "win" -> KeyEvent.VK_WINDOWS; case "enter" -> KeyEvent.VK_ENTER; case "esc" -> KeyEvent.VK_ESCAPE; case "tab" -> KeyEvent.VK_TAB;
                case "f10" -> KeyEvent.VK_F10; case "menu" -> KeyEvent.VK_CONTEXT_MENU; case "up" -> KeyEvent.VK_UP; case "space" -> KeyEvent.VK_SPACE; case "home" -> KeyEvent.VK_HOME; case "down" -> KeyEvent.VK_DOWN; case "f5" -> KeyEvent.VK_F5; case "f6" -> KeyEvent.VK_F6; case "f7" -> KeyEvent.VK_F7; case "f8" -> KeyEvent.VK_F8; case "f9" -> KeyEvent.VK_F9; case "f4" -> KeyEvent.VK_F4; case "f2" -> KeyEvent.VK_F2; case "end" -> KeyEvent.VK_END; case "right" -> KeyEvent.VK_RIGHT; case "left" -> KeyEvent.VK_LEFT;
                default -> { if (k.length() > 1) throw new IllegalArgumentException(k); yield KeyEvent.getExtendedKeyCodeForChar(k.charAt(0)); }
            };
            keys.add(code);
        }
        for (int k : keys) { robot.keyPress(k); robot.delay(30); }
        Collections.reverse(keys);
        for (int k : keys) { robot.keyRelease(k); robot.delay(30); }
    }

    static void click(String[] p, int times, int button) {
        robot.mouseMove(Integer.parseInt(p[1]), Integer.parseInt(p[2])); robot.delay(200);
        for (int i = 0; i < times; i++) { robot.mousePress(button); robot.delay(40); robot.mouseRelease(button); robot.delay(60); }
    }

    public static void main(String[] args) throws Exception {
        robot = new Robot();
        int n = 0;
        for (String line : Files.readAllLines(Path.of(args[0]))) {
            if (line.isBlank() || line.startsWith("#")) continue;
            String[] p = line.split(" ");
            String rest = line.contains(" ") ? line.substring(line.indexOf(' ') + 1) : "";
            System.out.println("> " + line);
            switch (p[0]) {
                case "start" -> {
                    java.util.List<String> cmd = new ArrayList<>(java.util.List.of(args[1]));
                    if (!rest.isEmpty()) cmd.add(rest.replace("~", System.getProperty("user.home")));
                    var builder = new ProcessBuilder(cmd).directory(new File(args[1]).getParentFile()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(new File("app.log")));
                    if (System.getProperty("app.options") != null) builder.environment().put("JAVA_TOOL_OPTIONS", System.getProperty("app.options"));
                    app = builder.start();
                }
                case "options" -> System.setProperty("app.options", rest);
                case "cat" -> System.out.println("  " + Files.readString(Path.of(rest.replace("~", System.getProperty("user.home")))));
                case "wait" -> Thread.sleep(Long.parseLong(p[1]) * 1000);
                case "exited" -> { boolean done = app.waitFor(30, java.util.concurrent.TimeUnit.SECONDS); System.out.println("app ended: " + done + (done ? " code " + app.exitValue() : "")); }
                case "scroll" -> { robot.mouseMove(Integer.parseInt(p[1]), Integer.parseInt(p[2])); for (int i = 0; i < Integer.parseInt(p[3]); i++) { robot.mouseWheel(1); robot.delay(150); } }
                case "kill" -> { app.descendants().forEach(ProcessHandle::destroyForcibly); app.destroyForcibly().waitFor(); }
                case "shot" -> ImageIO.write(robot.createScreenCapture(new Rectangle(Toolkit.getDefaultToolkit().getScreenSize())), "png", new File(String.format("%02d-%s.png", ++n, p[1])));
                case "click" -> click(p, 1, InputEvent.BUTTON1_DOWN_MASK);
                case "rclick" -> click(p, 1, InputEvent.BUTTON3_DOWN_MASK);
                case "double" -> click(p, 2, InputEvent.BUTTON1_DOWN_MASK);
                case "type" -> { Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(rest.replace("~", System.getProperty("user.home"))), null); robot.delay(200); press("ctrl+v"); }
                case "key" -> press(p[1]);
                // As a double click: Explorer starts the program, so the program may take the foreground.
                case "run" -> { press("win+r"); robot.delay(1500);
                    String c = rest.replace("APP", "\"" + args[1] + "\"");
                    Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(c), null); robot.delay(300); press("ctrl+v"); robot.delay(300); press("enter"); }
                case "count" -> System.out.println("  running: " + ProcessHandle.allProcesses().filter(h -> h.info().command().orElse("").toLowerCase().endsWith("ciacola.exe")).count());
                case "files" -> Files.walkFileTree(Path.of(rest.replace("~", System.getProperty("user.home"))), new SimpleFileVisitor<Path>() {
                    public FileVisitResult visitFile(Path f, java.nio.file.attribute.BasicFileAttributes at) { System.out.println("  " + f + " " + at.size() + " " + at.lastModifiedTime()); return FileVisitResult.CONTINUE; }
                    public FileVisitResult visitFileFailed(Path f, java.io.IOException e) { System.out.println("  cannot read " + f); return FileVisitResult.CONTINUE; }
                });
                case "socket" -> { File[] all = new File(rest.replace("~", System.getProperty("user.home"))).listFiles(); for (File f : all) System.out.println("  " + f.getName() + " File.exists=" + f.exists() + " noFollow=" + Files.exists(f.toPath(), LinkOption.NOFOLLOW_LINKS)); }
                // A picture as the Snipping Tool copies it.
                case "copy-picture" -> { var i = new java.awt.image.BufferedImage(600, 400, java.awt.image.BufferedImage.TYPE_INT_RGB); var g = i.createGraphics(); g.setColor(Color.ORANGE); g.fillRect(0, 0, 600, 400); g.setColor(Color.BLUE); g.fillOval(150, 50, 300, 300); g.dispose();
                    ImageIO.write(i, "png", new File("C:\\talks\\picture.png"));
                    Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new Transferable() {
                        public DataFlavor[] getTransferDataFlavors() { return new DataFlavor[] { DataFlavor.imageFlavor }; }
                        public boolean isDataFlavorSupported(DataFlavor f) { return f.equals(DataFlavor.imageFlavor); }
                        public Object getTransferData(DataFlavor f) { return i; } }, null); }
                case "copy-file" -> { var l = java.util.List.of(new File(rest));
                    Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new Transferable() {
                        public DataFlavor[] getTransferDataFlavors() { return new DataFlavor[] { DataFlavor.javaFileListFlavor }; }
                        public boolean isDataFlavorSupported(DataFlavor f) { return f.equals(DataFlavor.javaFileListFlavor); }
                        public Object getTransferData(DataFlavor f) { return l; } }, null); }
                case "entries" -> { try (var z = new java.util.zip.ZipFile(rest)) { z.stream().forEach(x -> System.out.println("  " + x.getName() + " " + x.getSize())); } }
                case "sh" -> new ProcessBuilder("cmd", "/c", rest).inheritIO().start().waitFor();
                case "delete" -> Files.delete(Path.of(rest.replace("~", System.getProperty("user.home"))));
                case "dup" -> { String[] h = rest.split("\\|"); Files.createDirectories(Path.of(h[1]).getParent()); Files.copy(Path.of(h[0]), Path.of(h[1])); }
                case "drag" -> { int a = Integer.parseInt(p[1]), b = Integer.parseInt(p[2]), c = Integer.parseInt(p[3]), d = Integer.parseInt(p[4]);
                    robot.mouseMove(a, b); robot.delay(400); robot.mousePress(InputEvent.BUTTON1_DOWN_MASK); robot.delay(300);
                    for (int i = 1; i <= 40; i++) { robot.mouseMove(a + (c - a) * i / 40, b + (d - b) * i / 40); robot.delay(40); }
                    robot.delay(600); ImageIO.write(robot.createScreenCapture(new Rectangle(Toolkit.getDefaultToolkit().getScreenSize())), "png", new File(String.format("%02d-held.png", ++n)));
                    robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK); }
                case "mkdir" -> Files.createDirectories(Path.of(rest));
                case "has" -> { String[] h = rest.split("\\|"); try (var z = new java.util.zip.ZipFile(h[0])) { boolean ok = false; for (var x : z.stream().toList()) if (x.getName().endsWith(".json")) ok |= new String(z.getInputStream(x).readAllBytes(), "UTF-8").contains(h[1]); System.out.println("  document has '" + h[1] + "': " + ok); } }
                default -> throw new IllegalArgumentException(line);
            }
        }
    }
}
