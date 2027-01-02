import java.io.*; import java.lang.foreign.*; import java.lang.invoke.*; import java.nio.charset.*;
public class Probe {
  static MethodHandle fn(String n, FunctionDescriptor d) { var l = Linker.nativeLinker(); return l.downcallHandle(SymbolLookup.libraryLookup("kernel32", Arena.global()).find(n).get(), d); }
  public static void main(String[] a) throws Throwable {
    var I = ValueLayout.JAVA_INT; var P = ValueLayout.ADDRESS;
    var std = fn("GetStdHandle", FunctionDescriptor.of(P, I)); var type = fn("GetFileType", FunctionDescriptor.of(I, P));
    var attach = fn("AttachConsole", FunctionDescriptor.of(I, I)); var cp = fn("GetConsoleOutputCP", FunctionDescriptor.of(I));
    var out = new StringBuilder("probe " + a[0]);
    for (int h : new int[]{-11, -12}) { var x = (MemorySegment) std.invokeExact(h); out.append(" h").append(h).append("=").append(x.address()).append(" type=").append((int) type.invokeExact(x)); }
    System.err.println("PLAIN-ERR " + a[0]); System.err.flush(); out.append(" errFailed=").append(System.err.checkError());
    out.append(" attached=").append((int) attach.invokeExact(-1)).append(" cp=").append((int) cp.invokeExact());
    try (var c = new PrintStream(new FileOutputStream("CONOUT$"), true, "IBM437")) { c.println("CONOUT " + a[0] + " caf\u00e9"); out.append(" conoutFailed=").append(c.checkError()); } catch (Throwable t) { out.append(" conout=").append(t); }
    out.append(" stdout.encoding=").append(System.getProperty("stdout.encoding")).append(" native=").append(System.getProperty("native.encoding")).append(" caf\u00e9");
    System.out.println(out);
    try (var f = new FileWriter("C:\\probe.txt", true)) { f.write(out + "\n"); }
  }
}
