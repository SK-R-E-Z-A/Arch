import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;

/**
 * Compiles domain lists into blocklist.bin: a sorted array of 64-bit
 * FNV-1a host hashes, little-endian. Sorting is signed-ascending (TreeSet<Long>),
 * matching ContentBlocker's signed binary search. The hashing MUST stay identical
 * to ContentBlocker.fnv1a in the app.
 *
 * Lists may hold bare domains or hosts-file lines ("0.0.0.0 ads.example.com"). Entries already
 * covered by a listed parent are dropped, as are entries that would match an allowlisted host.
 *
 *   cd tools
 *   java BlockListGen.java ../app/src/main/assets/blocklist.bin allowlist_domains.txt \
 *        blocklist_domains.txt lists/adaway.txt lists/stevenblack.txt
 */
public class BlockListGen {

    static final long FNV_OFFSET = 0xcbf29ce484222325L;
    static final long FNV_PRIME = 0x100000001b3L;

    public static void main(String[] args) throws IOException {
        if (args.length < 3) {
            System.err.println("args: <out.bin> <allowlist.txt> <list.txt>...");
            System.exit(2);
        }
        Set<String> domains = new HashSet<>();
        for (int i = 2; i < args.length; i++) read(args[i], domains);
        int read = domains.size();
        for (String allowed : read(args[1], new HashSet<>())) {
            for (String s = allowed; s != null; s = parent(s)) {
                if (domains.remove(s)) System.out.println("allowlist dropped " + s);
            }
        }
        TreeSet<Long> sorted = new TreeSet<>(); // natural (signed) order
        for (String s : domains) {
            String p = parent(s);
            while (p != null && !domains.contains(p)) p = parent(p);
            if (p == null) sorted.add(fnv1a(s));
        }
        ByteBuffer buf = ByteBuffer.allocate(sorted.size() * 8).order(ByteOrder.LITTLE_ENDIAN);
        for (long v : sorted) buf.putLong(v);
        Files.write(Paths.get(args[0]), buf.array());
        System.out.println("read=" + read + " unique=" + sorted.size() + " bytes=" + (sorted.size() * 8));
    }

    static Set<String> read(String file, Set<String> out) throws IOException {
        for (String raw : Files.readAllLines(Paths.get(file), StandardCharsets.UTF_8)) {
            String[] fields = raw.replaceFirst("#.*", "").trim().toLowerCase().split("\\s+");
            String host = fields[fields.length - 1];
            if (host.contains(".") && !host.equals("0.0.0.0")) out.add(host); // skips blanks, localhost
        }
        return out;
    }

    /** "a.b.com" -> "b.com" -> "com" -> null */
    static String parent(String host) {
        int dot = host.indexOf('.');
        return dot < 0 ? null : host.substring(dot + 1);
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
