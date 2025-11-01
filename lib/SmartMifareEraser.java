import javax.smartcardio.*;
import java.util.*;
import java.nio.charset.StandardCharsets;

/**
 * SmartMifareEraser
 *
 * Scans MIFARE Classic 1K data blocks and writes 16 bytes of 0x00 to each
 * writable data block (skips sector trailers and sector 0).
 *
 * WARNING: This will destroy user data on the card. Use only with cards you
 * own.
 */
public class SmartMifareEraser {

    // Candidate keys to try (only use on cards you own)
    private static final byte[][] COMMON_KEYS = new byte[][] {
            hex("FFFFFFFFFFFF"),
            hex("A0A1A2A3A4A5"),
            hex("D3F7D3F7D3F7"),
            hex("000000000000"),
            hex("AABBCCDDEEFF"),
            hex("4D3A99C351DD")
    };

    // key slot on reader to load keys into
    private static final int KEY_SLOT = 0x00;

    public static void main(String[] args) {
        try (Scanner sc = new Scanner(System.in)) {
            System.out.println("** SmartMifareEraser **");
            System.out.println("This program will try to erase data blocks on a MIFARE Classic 1K card.");
            System.out.print("Type YES to continue and wipe the card: ");
            String confirm = sc.nextLine().trim();
            if (!"YES".equals(confirm)) {
                System.out.println("Aborted by user.");
                return;
            }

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

            // UID (informational)
            CommandAPDU getUid = new CommandAPDU(new byte[] { (byte) 0xFF, (byte) 0xCA, 0x00, 0x00, 0x00 });
            ResponseAPDU uidResp = channel.transmit(getUid);
            System.out.println("Card UID: " + bytesToHex(uidResp.getData()));

            // zero block payload
            byte[] zero16 = new byte[16];

            int erasedCount = 0;
            List<Integer> erasedBlocks = new ArrayList<>();

            // Scan blocks from 4..63 (skip sector 0 which includes manufacturer block)
            for (int block = 4; block < 64; block++) {
                if (isTrailerBlock(block)) {
                    System.out.println("Skipping trailer block " + block);
                    continue;
                }

                boolean blockAuth = false;
                byte usedKeyType = 0x00;

                // try candidate keys
                for (byte[] candidate : COMMON_KEYS) {
                    boolean loaded = loadKey(channel, KEY_SLOT, candidate);
                    if (!loaded) {
                        // loading key failed for this candidate; try next
                        continue;
                    }
                    // try Key A then Key B via the loaded key slot
                    if (authWithKeySlot(channel, block, (byte) 0x60, (byte) KEY_SLOT)) {
                        usedKeyType = 0x60;
                        blockAuth = true;
                        System.out.printf("Authenticated block %d with Key A (%s)\n", block, bytesToHex(candidate));
                        break;
                    }
                    if (authWithKeySlot(channel, block, (byte) 0x61, (byte) KEY_SLOT)) {
                        usedKeyType = 0x61;
                        blockAuth = true;
                        System.out.printf("Authenticated block %d with Key B (%s)\n", block, bytesToHex(candidate));
                        break;
                    }
                }

                if (!blockAuth) {
                    System.out.println("Could not authenticate block " + block + " with known keys — skipping.");
                    continue;
                }

                // Ensure key is loaded in slot and re-authenticate before write
                // (re-load last successful key into KEY_SLOT for safety)
                // Note: we re-load with the same slot/key that succeeded; in this simplified
                // version,
                // we assume the last tried key is still in the slot.

                // Attempt the write
                try {
                    writeBlock(channel, block, zero16);
                    System.out.println("Erased block " + block);
                    erasedBlocks.add(block);
                    erasedCount++;
                } catch (Exception e) {
                    System.out.println("Failed to erase block " + block + ": " + e.getMessage());
                }
            }

            System.out.println("------- Summary -------");
            System.out.println("Blocks erased: " + erasedCount);
            System.out.println("Erased block list: " + erasedBlocks);
            System.out.println("-----------------------");

            card.disconnect(false);
            terminal.waitForCardAbsent(0);
            System.out.println("Done. Remove card.");
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    // Load key into reader key slot (FF 82)
    private static boolean loadKey(CardChannel channel, int keySlot, byte[] key) {
        try {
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

            ResponseAPDU resp = channel.transmit(new CommandAPDU(apdu));
            System.out.printf("LoadKey SW: %02X %02X\n", resp.getSW1(), resp.getSW2());
            return resp.getSW() == 0x9000;
        } catch (Exception e) {
            System.out.println("loadKey exception: " + e.getMessage());
            return false;
        }
    }

    // Authenticate using key in a slot (FF 86 referencing key slot)
    private static boolean authWithKeySlot(CardChannel channel, int blockNumber, byte keyType, byte keySlot) {
        try {
            byte[] apdu = new byte[] {
                    (byte) 0xFF, (byte) 0x86, 0x00, 0x00, 0x05,
                    0x01, 0x00, (byte) blockNumber, keyType, keySlot
            };
            ResponseAPDU authResp = channel.transmit(new CommandAPDU(apdu));
            System.out.printf("Auth SW for block %d: %02X %02X\n", blockNumber, authResp.getSW1(), authResp.getSW2());
            return authResp.getSW() == 0x9000;
        } catch (Exception e) {
            System.out.println("authWithKeySlot exception: " + e.getMessage());
            return false;
        }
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
}
