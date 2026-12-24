import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;
import java.util.TreeSet;

/**
 * Compiles a plain-text domain list into blocklist.bin: a sorted array of 64-bit
 * FNV-1a host hashes, little-endian. Sorting is signed-ascending (TreeSet<Long>),
 * matching ContentBlocker's signed binary search. The hashing MUST stay identical
 * to ContentBlocker.fnv1a in the app.
 *
 *   javac BlockListGen.java
 *   java  BlockListGen blocklist_domains.txt ../app/src/main/assets/blocklist.bin
 */
public class BlockListGen {

    static final long FNV_OFFSET = 0xcbf29ce484222325L;
    static final long FNV_PRIME = 0x100000001b3L;

    public static void main(String[] args) throws IOException {
        if (args.length < 2) {
            System.err.println("args: <domains.txt> <out.bin>");
            System.exit(2);
        }
        List<String> lines = Files.readAllLines(Paths.get(args[0]), StandardCharsets.UTF_8);
        TreeSet<Long> sorted = new TreeSet<>(); // natural (signed) order + dedup
        int read = 0;
        for (String raw : lines) {
            String s = raw.trim().toLowerCase();
            if (s.isEmpty() || s.charAt(0) == '#') continue;
            sorted.add(fnv1a(s));
            read++;
        }
        ByteBuffer buf = ByteBuffer.allocate(sorted.size() * 8).order(ByteOrder.LITTLE_ENDIAN);
        for (long v : sorted) buf.putLong(v);
        Files.write(Paths.get(args[1]), buf.array());
        System.out.println("read=" + read + " unique=" + sorted.size() + " bytes=" + (sorted.size() * 8));
    }

    static long fnv1a(String s) {
        long h = FNV_OFFSET;
        for (int i = 0; i < s.length(); i++) {
            h ^= (s.charAt(i) & 0xFF);
            h *= FNV_PRIME;
        }
        return h;
    }
}
