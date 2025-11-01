import javax.smartcardio.*;
import java.util.*;
import java.nio.charset.StandardCharsets;

/**
 * Multi-block MIFARE Classic writer for ACS ACR readers using PC/SC commands.
 *
 * - Splits a UTF-8 text payload into 16-byte chunks.
 * - Finds writable data blocks (skips sector 0 and trailer blocks).
 * - Authenticates per block using keys loaded into a key slot (FF 82 / FF 86).
 * - Writes sequentially to available blocks, skipping blocks that can't be
 * authenticated.
 * - Verifies by reading written blocks and reassembling the bytes.
 *
 * Use only with cards you own / are authorized to modify.
 */
public class SmartMifareWriter {

    // Candidate keys to try (only use on cards you own)
    private static final byte[][] COMMON_KEYS = new byte[][] {
            hex("FFFFFFFFFFFF"),
    };

    // Where to try loading found key (slot number)
    private static final int KEY_SLOT = 0x00;

    public static void main(String[] args) {
        try {
            TerminalFactory factory = TerminalFactory.getDefault();
            List<CardTerminal> terminals = factory.terminals().list();
            if (terminals.isEmpty()) {
                System.out.println("No NFC reader detected.");
                return;
            }

            CardTerminal terminal = terminals.get(0);
            System.out.println("Using reader: " + terminal.getName());
            System.out.println("Place the card...");

            terminal.waitForCardPresent(0);
            Card card = terminal.connect("*");
            CardChannel channel = card.getBasicChannel();

            // UID
            CommandAPDU getUid = new CommandAPDU(new byte[] { (byte) 0xFF, (byte) 0xCA, 0x00, 0x00, 0x00 });
            ResponseAPDU uidResp = channel.transmit(getUid);
            System.out.println("Card UID: " + bytesToHex(uidResp.getData()));

            // The text to write (change as needed)
            String text = "a";
            System.out.println("Text length (chars): " + text.length());

            // Convert to bytes (UTF-8)
            byte[] payload = text.getBytes(StandardCharsets.UTF_8);

            // Split into 16-byte chunks
            List<byte[]> chunks = chunkBytes(payload, 16);
            System.out.println("Will write " + chunks.size() + " block(s) of 16 bytes.");

            // Find writable blocks and write sequentially
            List<Integer> writtenBlocks = new ArrayList<>();
            int needed = chunks.size();
            int written = 0;

            // We'll scan blocks from 4..63 (skip sector 0)
            for (int block = 4; block < 64 && written < needed; block++) {
                if (isTrailerBlock(block))
                    continue; // never touch trailer blocks
                // Try candidate keys to auth this block
                boolean blockReady = false;
                byte[] usedKey = null;
                byte usedKeyType = 0x00;
                for (byte[] candidate : COMMON_KEYS) {
                    boolean loaded = loadKey(channel, KEY_SLOT, candidate);
                    if (!loaded) {
                        // loading key failed — could be reader refusal; try next candidate
                        continue;
                    }
                    AuthResult ar = tryAuthAsAorB(channel, block, (byte) KEY_SLOT);
                    System.out.printf("Tried key %s on block %d -> %s\n", bytesToHex(candidate), block,
                            (ar.success ? (ar.keyType == 0x60 ? "KeyA SUCCESS" : "KeyB SUCCESS") : "FAIL"));
                    if (ar.success) {
                        // we can attempt to read block to check permissions / emptiness
                        byte[] blockData = readBlock(channel, block);
                        // even if read fails (null), we may still be able to write depending on access
                        // bits;
                        // decide policy: prefer blocks that are empty or readable
                        boolean isEmpty = false;
                        if (blockData != null) {
                            isEmpty = isDataBlockEmpty(blockData);
                        } else {
                            // If we couldn't read, prefer not to write unless user instructs otherwise.
                            isEmpty = false;
                        }
                        // Accept block if it's empty OR if we can read it and it's safe to overwrite.
                        // For now prefer empty blocks only (safe).
                        if (isEmpty) {
                            blockReady = true;
                            usedKey = candidate;
                            usedKeyType = ar.keyType;
                            break;
                        } else {
                            // not empty -> skip to next block (this preserves existing data)
                            blockReady = false;
                        }
                    }
                }

                if (!blockReady) {
                    // block not suitable (either no auth or not empty) -> skip
                    continue;
                }

                // reload the used key into key slot before write and authenticate using key
                // slot
                boolean reload = loadKey(channel, KEY_SLOT, usedKey);
                if (!reload) {
                    System.out.println("Failed to reload key before write; skipping block " + block);
                    continue;
                }
                boolean auth = authWithKeySlot(channel, block, usedKeyType, (byte) KEY_SLOT);
                if (!auth) {
                    System.out.println("Auth failed just before write for block " + block + "; skipping.");
                    continue;
                }

                // write chunk
                try {
                    writeBlock(channel, block, chunks.get(written));
                    System.out.println("Wrote chunk " + (written + 1) + " to block " + block);
                    writtenBlocks.add(block);
                    written++;
                } catch (Exception e) {
                    System.out.println("Write failed for block " + block + ": " + e.getMessage());
                    // try continue to next block
                }
            }

            if (written < needed) {
                System.out
                        .println("⚠️ Could not find enough empty/authenticatable blocks to write the entire payload.");
                System.out.printf("Wrote %d of %d chunks.\n", written, needed);
            } else {
                System.out.println("✅ Successfully wrote " + written + " blocks.");
            }

            // Verify: read back all written blocks and reassemble
            if (!writtenBlocks.isEmpty()) {
                byte[] assembled = new byte[writtenBlocks.size() * 16];
                int off = 0;
                for (int b : writtenBlocks) {
                    // try to auth using any known key so we can read for verify
                    boolean couldRead = false;
                    for (byte[] candidate : COMMON_KEYS) {
                        if (!loadKey(channel, KEY_SLOT, candidate))
                            continue;
                        AuthResult ar = tryAuthAsAorB(channel, b, (byte) KEY_SLOT);
                        if (!ar.success)
                            continue;
                        // authenticated; read
                        byte[] d = readBlock(channel, b);
                        if (d != null) {
                            System.arraycopy(d, 0, assembled, off, Math.min(d.length, 16));
                            off += 16;
                            couldRead = true;
                            break;
                        }
                    }
                    if (!couldRead) {
                        System.out.println("Could not read back block " + b + " during verify.");
                    }
                }
                // trim trailing zeros
                int lastNonZero = assembled.length;
                while (lastNonZero > 0 && assembled[lastNonZero - 1] == 0x00)
                    lastNonZero--;
                byte[] trimmed = Arrays.copyOf(assembled, lastNonZero);
                String readText = new String(trimmed, StandardCharsets.UTF_8);
                System.out.println("🧾 Verify read (assembled): " + readText);
            } else {
                System.out.println("No blocks were written; skipping verify.");
            }

            card.disconnect(false);
            terminal.waitForCardAbsent(0);

        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    // small container to return auth result
    private static class AuthResult {
        boolean success;
        byte keyType;

        AuthResult(boolean s, byte t) {
            success = s;
            keyType = t;
        }
    }

    // Try Key A (0x60) then Key B (0x61) using key already loaded into keySlot.
    private static AuthResult tryAuthAsAorB(CardChannel channel, int blockNumber, byte keySlot) {
        boolean aOk = authWithKeySlot(channel, blockNumber, (byte) 0x60, keySlot);
        if (aOk)
            return new AuthResult(true, (byte) 0x60);
        boolean bOk = authWithKeySlot(channel, blockNumber, (byte) 0x61, keySlot);
        if (bOk)
            return new AuthResult(true, (byte) 0x61);
        return new AuthResult(false, (byte) 0x00);
    }

    // Load key into reader key slot (FF 82)
    private static boolean loadKey(CardChannel channel, int keySlot, byte[] key) {
        try {
            // Build APDU: FF 82 00 <keySlot> 06 <key[6]>
            byte p1 = 0x00;
            byte p2 = (byte) keySlot;
            byte lc = 0x06;
            byte[] apdu = new byte[5 + 6];
            apdu[0] = (byte) 0xFF;
            apdu[1] = (byte) 0x82;
            apdu[2] = p1;
            apdu[3] = p2;
            apdu[4] = lc;
            System.arraycopy(key, 0, apdu, 5, 6);

            CommandAPDU loadKeyCmd = new CommandAPDU(apdu);
            ResponseAPDU resp = channel.transmit(loadKeyCmd);
            System.out.printf("LoadKey SW: %02X %02X\n", resp.getSW1(), resp.getSW2());
            return resp.getSW() == 0x9000;
        } catch (Exception e) {
            System.out.println("loadKey exception: " + e.getMessage());
            return false;
        }
    }

    // Authenticate using key in a slot (FF 86 referencing key slot)
    // keyType: 0x60 = Key A, 0x61 = Key B
    private static boolean authWithKeySlot(CardChannel channel, int blockNumber, byte keyType, byte keySlot) {
        try {
            // FF 86 00 00 05 01 00 <block> <keyType> <keySlot>
            byte[] apdu = new byte[] {
                    (byte) 0xFF, (byte) 0x86, 0x00, 0x00, 0x05,
                    0x01, 0x00, (byte) blockNumber, keyType, keySlot
            };
            CommandAPDU authCmd = new CommandAPDU(apdu);
            ResponseAPDU authResp = channel.transmit(authCmd);
            System.out.printf("Auth SW for block %d: %02X %02X\n", blockNumber, authResp.getSW1(), authResp.getSW2());
            return authResp.getSW() == 0x9000;
        } catch (Exception e) {
            System.out.println("authWithKeySlot exception: " + e.getMessage());
            return false;
        }
    }

    // Read a 16-byte block using FF B0 (standard read command for many PC/SC
    // readers)
    private static byte[] readBlock(CardChannel channel, int blockNumber) {
        try {
            byte[] cmd = new byte[] { (byte) 0xFF, (byte) 0xB0, 0x00, (byte) blockNumber, 0x10 };
            ResponseAPDU resp = channel.transmit(new CommandAPDU(cmd));
            if (resp.getSW() == 0x9000)
                return resp.getData();
        } catch (Exception ignored) {
        }
        return null;
    }

    // Write a 16-byte block using FF D6. Refuses to write to trailer blocks.
    private static void writeBlock(CardChannel channel, int block, byte[] data16) throws Exception {
        if (isTrailerBlock(block)) {
            throw new Exception(
                    "Refusing to write to a sector trailer block (" + block + ") — would overwrite KeyA/KeyB.");
        }
        if (data16 == null || data16.length != 16) {
            throw new Exception("data16 must be exactly 16 bytes");
        }

        byte[] write = new byte[5 + 16];
        write[0] = (byte) 0xFF;
        write[1] = (byte) 0xD6;
        write[2] = 0x00;
        write[3] = (byte) block;
        write[4] = 0x10;
        System.arraycopy(data16, 0, write, 5, 16);

        ResponseAPDU resp = channel.transmit(new CommandAPDU(write));
        if (resp.getSW() != 0x9000)
            throw new Exception("Write failed SW=" + Integer.toHexString(resp.getSW()));
    }

    // helper to check if a block is a sector trailer
    private static boolean isTrailerBlock(int block) {
        return (block % 4) == 3;
    }

    // Utility hex -> bytes
    private static byte[] hex(String s) {
        s = s.replaceAll("[^0-9A-Fa-f]", "");
        int len = s.length() / 2;
        byte[] out = new byte[len];
        for (int i = 0; i < len; i++) {
            out[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        }
        return out;
    }

    private static String bytesToHex(byte[] bytes) {
        if (bytes == null || bytes.length == 0)
            return "";
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes)
            sb.append(String.format("%02X:", b));
        return sb.length() > 0 ? sb.substring(0, sb.length() - 1) : "";
    }

    private static List<byte[]> chunkBytes(byte[] src, int chunkSize) {
        List<byte[]> out = new ArrayList<>();
        int i = 0;
        while (i < src.length) {
            int len = Math.min(chunkSize, src.length - i);
            byte[] chunk = new byte[chunkSize];
            System.arraycopy(src, i, chunk, 0, len);
            // remainder of chunk is zero-filled
            out.add(chunk);
            i += len;
        }
        if (src.length == 0) {
            out.add(new byte[chunkSize]);
        }
        return out;
    }

    private static boolean isDataBlockEmpty(byte[] data) {
        if (data == null || data.length == 0)
            return true;
        for (byte b : data) {
            if (b != 0x00 && b != (byte) 0xFF)
                return false;
        }
        return true;
    }
}
