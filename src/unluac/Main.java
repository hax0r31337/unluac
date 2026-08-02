package unluac;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.RandomAccessFile;
import java.io.UnsupportedEncodingException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;

import unluac.decompile.Decompiler;
import unluac.decompile.Output;
import unluac.decompile.OutputProvider;
import unluac.parse.BHeader;
import unluac.parse.LFunction;

public class Main {

  public static String version = "1.2.2.155";
  
  public static void main(String[] args) {
    // Decoded non-ASCII string constants must survive being redirected to a
    // file, so pin stdout to UTF-8 instead of trusting the platform/console
    // default (which varies by JVM version and by whether stdout is a tty).
    try {
      System.setOut(new PrintStream(new FileOutputStream(FileDescriptor.out), true, "UTF-8"));
    } catch(UnsupportedEncodingException e) {
      // UTF-8 is required of every JVM; if it is somehow missing, carry on.
    }
    String fn = null;
    Configuration config = new Configuration();
    for(String arg : args) {
      if(arg.startsWith("-")) {
        // option
        if(arg.equals("--rawstring")) {
          config.rawstring = true;
        } else if(arg.equals("--escape-unicode")) {
          config.escapeUnicode = true;
        } else {
          error("unrecognized option: " + arg, true);
        }
      } else if(fn == null) {
        fn = arg;
      } else {
        error("too many arguments: " + arg, true);
      }
    }
    if(fn == null) {
      error("no input file provided", true);
    } else {
      LFunction lmain = null;
      try {
        lmain = file_to_function(fn, config);
      } catch(IOException e) {
        error(e.getMessage(), false);
      }
      Decompiler d = new Decompiler(lmain);
      d.decompile();
      d.print();
      System.exit(0);
    }
  }
  
  private static void error(String err, boolean usage) {
    System.err.println("unluac v" + version);
    System.err.print("  error: ");
    System.err.println(err);
    if(usage) {
      System.err.println("  usage: java -jar unluac.jar [options] <file>");
    }
    System.exit(1);
  }
  
  private static LFunction file_to_function(String fn, Configuration config) throws IOException {
    RandomAccessFile file = new RandomAccessFile(fn, "r");
    ByteBuffer buffer = ByteBuffer.allocate((int) file.length());
    buffer.order(ByteOrder.LITTLE_ENDIAN);
    int len = (int) file.length();
    FileChannel in = file.getChannel();
    while(len > 0) len -= in.read(buffer);
    buffer.rewind();
    BHeader header = new BHeader(buffer, config);
    return header.main;
  }
  
  public static void decompile(String in, String out) throws IOException {
    decompile(in, out, new Configuration());
  }

  public static void decompile(String in, String out, Configuration config) throws IOException {
    LFunction lmain = file_to_function(in, config);
    Decompiler d = new Decompiler(lmain);
    d.decompile();
    final PrintStream pout = new PrintStream(out, "UTF-8");
    d.print(new Output(new OutputProvider() {

      @Override
      public void print(String s) {
        pout.print(s);
      }
      
      @Override
      public void print(byte b) {
        // write the byte itself; pout.print(b) would emit its decimal value
        pout.write(b);
      }

      @Override
      public void println() {
        pout.println();
      }
      
    }));
    pout.flush();
    pout.close();
  }
  
}
