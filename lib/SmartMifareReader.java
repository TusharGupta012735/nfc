import javax.smartcardio.*;
import java.util.*;
import java.nio.charset.StandardCharsets;

public class SmartMifareReader {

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
            System.out.println("Present a card...");
            terminal.waitForCardPresent(0);
            Card card = terminal.connect("*");
            CardChannel channel = card.getBasicChannel();

            // Get UID
            CommandAPDU getUidCmd = new CommandAPDU(new byte[] {
                    (byte) 0xFF, (byte) 0xCA, 0x00, 0x00, 0x00
            });
            ResponseAPDU uidResp = channel.transmit(getUidCmd);
            String uid = bytesToHex(uidResp.getData()).replace(" ", "");

            // Common keys to try
            byte[][] commonKeys = new byte[][] {
                    hex("FFFFFFFFFFFF"),
                    hex("A0A1A2A3A4A5"),
                    hex("D3F7D3F7D3F7"),
                    hex("000000000000"),
                    hex("AABBCCDDEEFF"),
                    hex("4D3A99C351DD")
            };

            int keySlot = 0x00;
            boolean anyAuth = false;
            StringBuilder readableData = new StringBuilder();

            // Go through all 16 sectors
            for (int sector = 0; sector < 16; sector++) {
                int firstBlockOfSector = sector * 4;
                int probeBlock = (sector == 0) ? 1 : firstBlockOfSector;

                AuthResult successfulAuth = null;

                // Try known keys
                for (byte[] key : commonKeys) {
                    if (!loadKey(channel, keySlot, key))
                        continue;
                    AuthResult ar = tryAuthAsAorB(channel, probeBlock, (byte) keySlot);
                    if (ar.success) {
                        successfulAuth = ar;
                        anyAuth = true;
                        break;
                    }
                }

                if (successfulAuth == null)
                    continue;

                // Read data blocks (skip trailers & manufacturer)
                for (int b = firstBlockOfSector; b < firstBlockOfSector + 4; b++) {
                    if (sector == 0 && b == 0)
                        continue;
                    if ((b % 4) == 3)
                        continue;

                    byte[] data = readBlock(channel, b);
                    if (data != null) {
                        String text = new String(data).trim().replaceAll("[^\\p{Print}]", "");
                        if (!text.isEmpty())
                            readableData.append(text).append(" ");
                    }
                }
            }

            if (!anyAuth) {
                System.out.println("No known default key worked for any sector. You may need the real keys.");
            } else {
                System.out.println("UID: " + uid + " | Data: " + readableData.toString().trim());
            }

            card.disconnect(false);
            terminal.waitForCardAbsent(0);

        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    // container for auth result
    private static class AuthResult {
        boolean success;
        byte keyType;

        AuthResult(boolean s, byte t) {
            success = s;
            keyType = t;
        }
    }

    private static AuthResult tryAuthAsAorB(CardChannel channel, int blockNumber, byte keySlot) {
        boolean aOk = authWithKeySlot(channel, blockNumber, (byte) 0x60, keySlot);
        if (aOk)
            return new AuthResult(true, (byte) 0x60);
        boolean bOk = authWithKeySlot(channel, blockNumber, (byte) 0x61, keySlot);
        if (bOk)
            return new AuthResult(true, (byte) 0x61);
        return new AuthResult(false, (byte) 0x00);
    }

    private static boolean loadKey(CardChannel channel, int keySlot, byte[] key) {
        try {
            byte[] apdu = new byte[11];
            apdu[0] = (byte) 0xFF;
            apdu[1] = (byte) 0x82;
            apdu[2] = 0x00;
            apdu[3] = (byte) keySlot;
            apdu[4] = 0x06;
            System.arraycopy(key, 0, apdu, 5, 6);
            ResponseAPDU resp = channel.transmit(new CommandAPDU(apdu));
            return resp.getSW() == 0x9000;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean authWithKeySlot(CardChannel channel, int blockNumber, byte keyType, byte keySlot) {
        try {
            byte[] apdu = new byte[] {
                    (byte) 0xFF, (byte) 0x86, 0x00, 0x00, 0x05,
                    0x01, 0x00, (byte) blockNumber, keyType, keySlot
            };
            ResponseAPDU resp = channel.transmit(new CommandAPDU(apdu));
            return resp.getSW() == 0x9000;
        } catch (Exception e) {
            return false;
        }
    }

    private static byte[] readBlock(CardChannel channel, int blockNumber) {
        try {
            byte[] apdu = new byte[] { (byte) 0xFF, (byte) 0xB0, 0x00, (byte) blockNumber, 0x10 };
            ResponseAPDU resp = channel.transmit(new CommandAPDU(apdu));
            if (resp.getSW() == 0x9000)
                return resp.getData();
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] hex(String s) {
        s = s.replaceAll("[^0-9A-Fa-f]", "");
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++)
            out[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return out;
    }

    private static String bytesToHex(byte[] bytes) {
        if (bytes == null)
            return "";
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes)
            sb.append(String.format("%02X ", b));
        return sb.toString().trim();
    }
}
