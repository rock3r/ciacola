package dev.sebastiano.ciacola.build;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ZipUnixTimesTest {
    // 2026-12-17T03:02:47Z: an odd second, which a DOS time cannot hold.
    private static final long JAR_TIME = 1797476567L;
    private static final long DIR_TIME = 1797476000L;

    @TempDir
    Path dir;

    @Test
    void addsUxFieldWithUtcTimeToEveryEntryAndKeepsTheData() throws IOException {
        Path zip = dir.resolve("app.zip");
        Map<String, byte[]> contents = writeSampleZip(zip);

        ZipUnixTimes.addUxFields(zip);

        assertEquals(
            List.of(
                "Ciacola.app/ central=" + DIR_TIME + " local=" + DIR_TIME,
                "Ciacola.app/app.jar central=" + JAR_TIME + " local=" + JAR_TIME,
                "Ciacola.app/stored.txt central=" + JAR_TIME + " local=" + JAR_TIME),
            ZipUnixTimes.describeUxFields(zip));
        assertContents(zip, contents);
    }

    @Test
    void runningTwiceKeepsOneUxField() throws IOException {
        Path zip = dir.resolve("app.zip");
        Map<String, byte[]> contents = writeSampleZip(zip);

        ZipUnixTimes.addUxFields(zip);
        long sizeAfterFirst = Files.size(zip);
        ZipUnixTimes.addUxFields(zip);

        assertEquals(sizeAfterFirst, Files.size(zip));
        assertContents(zip, contents);
    }

    @Test
    void readsTheTimeFromTheNtfsFieldWhenThereIsNoExtendedTimestamp() throws IOException {
        ByteBuffer ntfs = ByteBuffer.allocate(36).order(ByteOrder.LITTLE_ENDIAN);
        long ticks = JAR_TIME * 10_000_000L + 1_234_567L + 116444736000000000L;
        ntfs.putShort((short) 0x000a).putShort((short) 32).putInt(0).putShort((short) 1).putShort((short) 24)
            .putLong(ticks).putLong(ticks).putLong(ticks);

        assertEquals(JAR_TIME, ZipUnixTimes.utcSeconds(new byte[0], ntfs.array(), "app.jar"));
    }

    @Test
    void failsWhenAnEntryHasNoUtcTime() {
        assertThrows(IOException.class, () -> ZipUnixTimes.utcSeconds(new byte[0], new byte[0], "app.jar"));
    }

    @Test
    void replacesAnOldUxFieldAndKeepsOtherFields() throws IOException {
        ByteBuffer extra = ByteBuffer.allocate(12 + 6).order(ByteOrder.LITTLE_ENDIAN);
        extra.putShort((short) 0x5855).putShort((short) 8).putInt(1).putInt(1);
        extra.putShort((short) 0x7875).putShort((short) 2).put((byte) 7).put((byte) 8);

        byte[] result = ZipUnixTimes.withUx(extra.array(), JAR_TIME);

        assertEquals(6 + 12, result.length);
        assertEquals(JAR_TIME, ZipUnixTimes.findField(result, ZipUnixTimes.UX_ID).getInt(4) & 0xFFFFFFFFL);
        assertEquals(2, ZipUnixTimes.findField(result, 0x7875).remaining());
    }

    /** Writes a zip like Construo's: deflated entries with data descriptors and a 0x5455 field, plus one stored entry. */
    private static Map<String, byte[]> writeSampleZip(Path zip) throws IOException {
        Map<String, byte[]> contents = new LinkedHashMap<>();
        byte[] jar = new byte[200_000];
        for (int i = 0; i < jar.length; i++) jar[i] = (byte) (i * 31 % 251);
        byte[] text = "stored entry".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        try (OutputStream file = Files.newOutputStream(zip); ZipOutputStream out = new ZipOutputStream(file)) {
            ZipEntry folder = new ZipEntry("Ciacola.app/");
            folder.setLastModifiedTime(FileTime.fromMillis(DIR_TIME * 1000));
            out.putNextEntry(folder);
            out.closeEntry();

            ZipEntry jarEntry = new ZipEntry("Ciacola.app/app.jar");
            jarEntry.setLastModifiedTime(FileTime.fromMillis(JAR_TIME * 1000));
            out.putNextEntry(jarEntry);
            out.write(jar);
            out.closeEntry();
            contents.put(jarEntry.getName(), jar);

            ZipEntry stored = new ZipEntry("Ciacola.app/stored.txt");
            stored.setMethod(ZipEntry.STORED);
            stored.setSize(text.length);
            CRC32 crc = new CRC32();
            crc.update(text);
            stored.setCrc(crc.getValue());
            stored.setLastModifiedTime(FileTime.fromMillis(JAR_TIME * 1000));
            out.putNextEntry(stored);
            out.write(text);
            out.closeEntry();
            contents.put(stored.getName(), text);
        }
        return contents;
    }

    private static void assertContents(Path zip, Map<String, byte[]> contents) throws IOException {
        try (ZipFile zipFile = new ZipFile(zip.toFile())) {
            for (Map.Entry<String, byte[]> entry : contents.entrySet()) {
                try (InputStream in = zipFile.getInputStream(zipFile.getEntry(entry.getKey()))) {
                    assertArrayEquals(entry.getValue(), in.readAllBytes(), entry.getKey());
                }
            }
        }
        // Streaming reads use the local headers and data descriptors, so check them too.
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zip))) {
            int seen = 0;
            for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                byte[] data = in.readAllBytes();
                if (contents.containsKey(entry.getName())) {
                    assertArrayEquals(contents.get(entry.getName()), data, entry.getName());
                    seen++;
                }
            }
            assertEquals(contents.size(), seen);
        }
    }
}
