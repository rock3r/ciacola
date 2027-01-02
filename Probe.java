import java.io.*; import java.lang.foreign.*; import java.lang.invoke.*;
public class Probe {
  static MethodHandle fn(String n, FunctionDescriptor d) { return Linker.nativeLinker().downcallHandle(SymbolLookup.libraryLookup("kernel32", Arena.global()).find(n).get(), d, Linker.Option.captureCallState("GetLastError")); }
  public static void main(String[] a) throws Throwable {
    var out = new StringBuilder("probe " + String.join(",", a));
    try {
      var I = ValueLayout.JAVA_INT; var P = ValueLayout.ADDRESS; var st = Arena.global().allocate(Linker.Option.captureStateLayout());
      var std = fn("GetStdHandle", FunctionDescriptor.of(P, I)); var type = fn("GetFileType", FunctionDescriptor.of(I, P));
      var attach = fn("AttachConsole", FunctionDescriptor.of(I, I)); var cp = fn("GetConsoleOutputCP", FunctionDescriptor.of(I)); var win = fn("GetConsoleWindow", FunctionDescriptor.of(P));
      for (int h : new int[]{-11, -12}) { var x = (MemorySegment) std.invokeExact((MemorySegment) st, h); out.append(" h").append(h).append("=").append(x.address()).append(" type=").append((int) type.invokeExact((MemorySegment) st, x)); }
      System.err.println("PLAIN-ERR"); System.err.flush(); out.append(" errFailed=").append(System.err.checkError());
      out.append(" windowBefore=").append(((MemorySegment) win.invokeExact((MemorySegment) st)).address()).append(" cpBefore=").append((int) cp.invokeExact((MemorySegment) st));
      out.append(" attached=").append((int) attach.invokeExact((MemorySegment) st, -1)).append(" error=").append(st.get(I, 0)).append(" cp=").append((int) cp.invokeExact((MemorySegment) st));
      for (int h : new int[]{-11, -12}) { var x = (MemorySegment) std.invokeExact((MemorySegment) st, h); out.append(" after").append(h).append("=").append(x.address()).append(" type=").append((int) type.invokeExact((MemorySegment) st, x)); }
      try (var c = new PrintStream(new FileOutputStream("CONOUT$"), true)) { c.println("CONOUT-TEXT"); out.append(" conoutFailed=").append(c.checkError()); } catch (Throwable t) { out.append(" conout=").append(t); }
      out.append(" parent=").append(ProcessHandle.current().parent().flatMap(x -> x.info().command()).orElse("?")).append(" me=").append(ProcessHandle.current().info().command().orElse("?"));
    } catch (Throwable t) { out.append(" FAILED ").append(t); }
    System.out.println(out);
    try (var f = new FileWriter("C:\\probe.txt", true)) { f.write(out + "\n"); }
  }
}
