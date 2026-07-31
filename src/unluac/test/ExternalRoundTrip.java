package unluac.test;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import unluac.Configuration;
import unluac.Main;

/**
 * Optional smoke test over an external (uncommitted) corpus of compiled
 * .luac files, e.g. the private NeoX corpus (PLAN.md Phase 0, task 5).
 *
 * Usage: ExternalRoundTrip <directory>
 *
 * Every *.luac file under the directory is decompiled with the default
 * pipeline and the output recompiled with the matching system luac
 * (chosen by the version byte in the bytecode header). There is no
 * bytecode comparison -- this only catches crashes and output that does
 * not parse. Files whose Lua version has no system compiler are skipped.
 */
public class ExternalRoundTrip {

  private static final String WORK_DIR = "build/roundtrip-external";

  public static void main(String[] args) throws IOException {
    if(args.length != 1) {
      System.err.println("usage: ExternalRoundTrip <directory>");
      System.exit(2);
    }
    File root = new File(args[0]);
    List<File> files = new ArrayList<>();
    collect(root, files);
    Collections.sort(files);
    if(files.isEmpty()) {
      System.err.println("No .luac files found under " + root);
      System.exit(1);
    }
    new File(WORK_DIR).mkdirs();

    int pass = 0, skipped = 0;
    List<String> failures = new ArrayList<>();
    for(File file : files) {
      int version = versionByte(file);
      if(version != 0x51 && version != 0x53) {
        skipped++;
        continue;
      }
      LuaSpec spec = new LuaSpec(version);
      String decompiled = WORK_DIR + "/out.lua";
      String recompiled = WORK_DIR + "/out.luac";
      String reason = null;
      try {
        Configuration config = new Configuration();
        config.deadVariables = true;
        config.eliminateAssignments = true;
        Main.decompile(file.getPath(), decompiled, config);
      } catch(Throwable e) {
        reason = "decompile threw " + e;
      }
      if(reason == null) {
        try {
          LuaC.compile(spec, decompiled, recompiled);
        } catch(IOException e) {
          reason = "output does not recompile";
        }
      }
      if(reason == null) {
        pass++;
      } else {
        failures.add(file + ": " + reason);
        System.out.println("FAIL " + file + " (" + reason + ")");
      }
    }
    System.out.println();
    System.out.println("passed " + pass + ", failed " + failures.size() + ", skipped " + skipped
        + " of " + files.size() + " files");
    if(!failures.isEmpty()) {
      System.exit(1);
    }
  }

  private static void collect(File dir, List<File> out) {
    File[] entries = dir.listFiles();
    if(entries == null) {
      return;
    }
    for(File entry : entries) {
      if(entry.isDirectory()) {
        collect(entry, out);
      } else if(entry.getName().endsWith(".luac")) {
        out.add(entry);
      }
    }
  }

  private static int versionByte(File file) {
    try(RandomAccessFile in = new RandomAccessFile(file, "r")) {
      byte[] header = new byte[5];
      in.readFully(header);
      if(header[0] != 0x1B || header[1] != 'L' || header[2] != 'u' || header[3] != 'a') {
        return -1;
      }
      return header[4] & 0xFF;
    } catch(IOException e) {
      return -1;
    }
  }

}
