package dev.sebastiano.ciacola.build;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Adds the Info-ZIP "UX" extra field (0x5855) to every entry of a zip.
 *
 * <p>The JDK AOT cache records the modification time of each jar, and the JVM rejects the cache
 * when the time differs. A zip keeps that time in three ways: the DOS time (local time, no time
 * zone, 2-second steps), the extended timestamp field 0x5455 (UTC seconds) and the NTFS field
 * 0x000a. macOS {@code ditto} and Archive Utility read none of the last two: they read their own
 * 0x5855 field, or else the DOS time as local time. So a zip built in UTC and unpacked with ditto
 * in New York moves the jar's time by 5 hours. This class copies the UTC time from 0x5455 (or from
 * 0x000a) into a 0x5855 field, so ditto restores the exact time in every time zone.
 *
 * <p>The entry data is copied byte for byte. The zip must not use Zip64 or encryption.
 */
public final class ZipUnixTimes {
    static final int UX_ID = 0x5855;
    static final int UT_ID = 0x5455;
    static final int NTFS_ID = 0x000a;

    private static final int LOCAL_SIG = 0x04034b50;
    private static final int CENTRAL_SIG = 0x02014b50;
    private static final int END_SIG = 0x06054b50;
    private static final int DESCRIPTOR_SIG = 0x08074b50;
    private static final long NTFS_EPOCH_OFFSET = 116444736000000000L; // 1601-01-01 to 1970-01-01, in 100 ns
    private static final long UINT32 = 0xFFFFFFFFL;

    private ZipUnixTimes() {}

    /** Rewrites [zip] in place, so that every entry has a 0x5855 field with its UTC modification time. */
    public static void addUxFields(Path zip) throws IOException {
        Path tmp = zip.resolveSibling(zip.getFileName() + ".ux.tmp");
        try (FileChannel in = FileChannel.open(zip, StandardOpenOption.READ);
             OutputStream out = Files.newOutputStream(tmp)) {
            rewrite(in, out);
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(tmp);
            throw e;
        }
        Files.move(tmp, zip, StandardCopyOption.REPLACE_EXISTING);
    }

    private static void rewrite(FileChannel in, OutputStream out) throws IOException {
        long size = in.size();
        // The end of central directory record is at least 22 bytes and ends with a comment of at most 64 KiB.
        int tailLength = (int) Math.min(size, 22 + 0xFFFF);
        ByteBuffer tail = read(in, size - tailLength, tailLength);
        int end = -1;
        for (int i = tailLength - 22; i >= 0; i--) {
            if (tail.getInt(i) == END_SIG) {
                end = i;
                break;
            }
        }
        if (end < 0) throw new IOException("Not a zip file: no end of central directory record");
        int entryCount = u16(tail, end + 10);
        long centralSize = u32(tail, end + 12);
        long centralOffset = u32(tail, end + 16);
        if (entryCount == 0xFFFF || centralSize == UINT32 || centralOffset == UINT32) {
            throw new IOException("Zip64 archives are not supported");
        }
        byte[] endRecord = new byte[tailLength - end];
        tail.get(end, endRecord);

        ByteBuffer central = read(in, centralOffset, (int) centralSize);
        ByteArrayOutputStream newCentral = new ByteArrayOutputStream((int) centralSize + entryCount * 12);
        long written = 0;
        int pos = 0;
        for (int n = 0; n < entryCount; n++) {
            if (central.getInt(pos) != CENTRAL_SIG) throw new IOException("Bad central directory entry " + n);
            int flags = u16(central, pos + 8);
            if ((flags & 1) != 0) throw new IOException("Encrypted entries are not supported");
            long compressedSize = u32(central, pos + 20);
            int nameLength = u16(central, pos + 28);
            int extraLength = u16(central, pos + 30);
            int commentLength = u16(central, pos + 32);
            long localOffset = u32(central, pos + 42);
            if (compressedSize == UINT32 || localOffset == UINT32) throw new IOException("Zip64 entries are not supported");
            byte[] centralExtra = slice(central, pos + 46 + nameLength, extraLength);

            // Local header and data.
            ByteBuffer local = read(in, localOffset, 30);
            if (local.getInt(0) != LOCAL_SIG) throw new IOException("Bad local header for entry " + n);
            int localNameLength = u16(local, 26);
            int localExtraLength = u16(local, 28);
            ByteBuffer localRest = read(in, localOffset + 30, localNameLength + localExtraLength);
            byte[] localName = slice(localRest, 0, localNameLength);
            byte[] localExtra = slice(localRest, localNameLength, localExtraLength);
            long dataStart = localOffset + 30 + localNameLength + localExtraLength;
            long dataLength = compressedSize;
            if ((flags & 8) != 0) {
                // A data descriptor follows the data: 12 bytes, or 16 with its optional signature.
                ByteBuffer descriptor = read(in, dataStart + compressedSize, 4);
                dataLength += descriptor.getInt(0) == DESCRIPTOR_SIG ? 16 : 12;
            }

            long utcSeconds = utcSeconds(centralExtra, localExtra, new String(localName, java.nio.charset.StandardCharsets.UTF_8));
            byte[] newLocalExtra = withUx(localExtra, utcSeconds);
            byte[] newCentralExtra = withUx(centralExtra, utcSeconds);

            long newLocalOffset = written;
            byte[] header = new byte[30];
            local.get(0, header);
            ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).putShort(28, (short) newLocalExtra.length);
            out.write(header);
            out.write(localName);
            out.write(newLocalExtra);
            copy(in, dataStart, dataLength, out);
            written += 30 + localName.length + newLocalExtra.length + dataLength;

            byte[] fixed = new byte[46];
            central.get(pos, fixed);
            ByteBuffer fixedBuffer = ByteBuffer.wrap(fixed).order(ByteOrder.LITTLE_ENDIAN);
            fixedBuffer.putShort(30, (short) newCentralExtra.length);
            fixedBuffer.putInt(42, (int) newLocalOffset);
            newCentral.write(fixed);
            newCentral.write(slice(central, pos + 46, nameLength));
            newCentral.write(newCentralExtra);
            newCentral.write(slice(central, pos + 46 + nameLength + extraLength, commentLength));
            pos += 46 + nameLength + extraLength + commentLength;
        }

        byte[] centralBytes = newCentral.toByteArray();
        out.write(centralBytes);
        ByteBuffer endBuffer = ByteBuffer.wrap(endRecord).order(ByteOrder.LITTLE_ENDIAN);
        endBuffer.putInt(12, centralBytes.length);
        endBuffer.putInt(16, (int) written);
        if (written + centralBytes.length > UINT32) throw new IOException("The zip would need Zip64");
        out.write(endRecord);
    }

    /** The entry's UTC modification time in seconds, from the 0x5455 field, or else from the NTFS field. */
    static long utcSeconds(byte[] centralExtra, byte[] localExtra, String name) throws IOException {
        for (byte[] extra : new byte[][] {localExtra, centralExtra}) {
            ByteBuffer field = findField(extra, UT_ID);
            // Flags byte, then the modification time when bit 0 is set.
            if (field != null && field.remaining() >= 5 && (field.get(0) & 1) != 0) {
                return field.getInt(1) & UINT32;
            }
        }
        for (byte[] extra : new byte[][] {localExtra, centralExtra}) {
            ByteBuffer field = findField(extra, NTFS_ID);
            // 4 reserved bytes, then attribute tag 1 with size 24: modification, access and creation times.
            if (field != null && field.remaining() >= 32 && field.getShort(4) == 1 && field.getShort(6) == 24) {
                return Math.floorDiv(field.getLong(8) - NTFS_EPOCH_OFFSET, 10_000_000L);
            }
        }
        throw new IOException("Entry " + name + " has no UTC time (no 0x5455 or 0x000a field)");
    }

    /** Returns [extra] without any old 0x5855 field and with a new one: access and modification time. */
    static byte[] withUx(byte[] extra, long utcSeconds) throws IOException {
        if (utcSeconds > UINT32) throw new IOException("Time does not fit the 0x5855 field: " + utcSeconds);
        ByteArrayOutputStream result = new ByteArrayOutputStream(extra.length + 12);
        ByteBuffer buffer = ByteBuffer.wrap(extra).order(ByteOrder.LITTLE_ENDIAN);
        int pos = 0;
        while (pos + 4 <= extra.length) {
            int id = u16(buffer, pos);
            int length = u16(buffer, pos + 2);
            if (pos + 4 + length > extra.length) break; // A broken last field: keep it as it is.
            if (id != UX_ID) result.write(extra, pos, 4 + length);
            pos += 4 + length;
        }
        if (pos < extra.length) result.write(extra, pos, extra.length - pos);
        ByteBuffer ux = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
        ux.putShort((short) UX_ID).putShort((short) 8).putInt((int) utcSeconds).putInt((int) utcSeconds);
        result.write(ux.array());
        if (result.size() > 0xFFFF) throw new IOException("Extra field too long");
        return result.toByteArray();
    }

    /** The data of the first field with [id] in [extra], or null. */
    static ByteBuffer findField(byte[] extra, int id) {
        ByteBuffer buffer = ByteBuffer.wrap(extra).order(ByteOrder.LITTLE_ENDIAN);
        int pos = 0;
        while (pos + 4 <= extra.length) {
            int fieldId = u16(buffer, pos);
            int length = u16(buffer, pos + 2);
            if (pos + 4 + length > extra.length) return null;
            if (fieldId == id) return buffer.slice(pos + 4, length).order(ByteOrder.LITTLE_ENDIAN);
            pos += 4 + length;
        }
        return null;
    }

    /** The UTC seconds of every entry's 0x5855 field, from the central directory, by name. For tests and checks. */
    public static List<String> describeUxFields(Path zip) throws IOException {
        List<String> result = new ArrayList<>();
        try (FileChannel in = FileChannel.open(zip, StandardOpenOption.READ)) {
            long size = in.size();
            int tailLength = (int) Math.min(size, 22 + 0xFFFF);
            ByteBuffer tail = read(in, size - tailLength, tailLength);
            int end = -1;
            for (int i = tailLength - 22; i >= 0; i--) {
                if (tail.getInt(i) == END_SIG) {
                    end = i;
                    break;
                }
            }
            if (end < 0) throw new IOException("Not a zip file");
            int count = u16(tail, end + 10);
            ByteBuffer central = read(in, u32(tail, end + 16), (int) u32(tail, end + 12));
            int pos = 0;
            for (int n = 0; n < count; n++) {
                int nameLength = u16(central, pos + 28);
                int extraLength = u16(central, pos + 30);
                int commentLength = u16(central, pos + 32);
                String name = new String(slice(central, pos + 46, nameLength), java.nio.charset.StandardCharsets.UTF_8);
                byte[] centralExtra = slice(central, pos + 46 + nameLength, extraLength);
                ByteBuffer localHeader = read(in, u32(central, pos + 42), 30);
                ByteBuffer localRest = read(in, u32(central, pos + 42) + 30, u16(localHeader, 26) + u16(localHeader, 28));
                byte[] localExtra = slice(localRest, u16(localHeader, 26), u16(localHeader, 28));
                ByteBuffer centralUx = findField(centralExtra, UX_ID);
                ByteBuffer localUx = findField(localExtra, UX_ID);
                result.add(name + " central=" + (centralUx == null ? "none" : Long.toString(centralUx.getInt(4) & UINT32))
                    + " local=" + (localUx == null ? "none" : Long.toString(localUx.getInt(4) & UINT32)));
                pos += 46 + nameLength + extraLength + commentLength;
            }
        }
        return result;
    }

    private static ByteBuffer read(FileChannel in, long position, int length) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
        while (buffer.hasRemaining()) {
            if (in.read(buffer, position + buffer.position()) < 0) throw new IOException("Unexpected end of zip");
        }
        return buffer.flip();
    }

    private static void copy(FileChannel in, long position, long length, OutputStream out) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(1 << 16);
        long done = 0;
        while (done < length) {
            buffer.clear().limit((int) Math.min(buffer.capacity(), length - done));
            int n = in.read(buffer, position + done);
            if (n < 0) throw new IOException("Unexpected end of zip");
            out.write(buffer.array(), 0, n);
            done += n;
        }
    }

    private static byte[] slice(ByteBuffer buffer, int offset, int length) {
        byte[] bytes = new byte[length];
        buffer.get(offset, bytes);
        return bytes;
    }

    private static int u16(ByteBuffer buffer, int offset) {
        return buffer.getShort(offset) & 0xFFFF;
    }

    private static long u32(ByteBuffer buffer, int offset) {
        return buffer.getInt(offset) & UINT32;
    }
}
