import javax.smartcardio.*;
import java.util.Arrays;

public class MifareUpdateExample {
    public static void main(String[] args) {
        try {
            TerminalFactory factory = TerminalFactory.getDefault();
            CardTerminals terminals = factory.terminals();
            CardTerminal terminal = terminals.list().get(0);

            System.out.println("Waiting for card...");
            terminal.waitForCardPresent(0);
            Card card = terminal.connect("T=1");
            CardChannel channel = card.getBasicChannel();
            System.out.println("Card connected.");

            // Get ATR and UID
            byte[] atr = card.getATR().getBytes();
            System.out.println("ATR: " + bytesToHex(atr));

            // GET UID
            CommandAPDU getUID = new CommandAPDU(new byte[] { (byte) 0xFF, (byte) 0xCA, 0x00, 0x00, 0x00 });
            ResponseAPDU uidResponse = channel.transmit(getUID);
            System.out.println("UID: " + bytesToHex(uidResponse.getData()));

            // Mifare Classic 1K = 16 sectors × 4 blocks (each 16 bytes)
            // Try to read all blocks
            for (int block = 0; block < 64; block++) {
                // Authenticate sector first
                int sector = block / 4;
                byte[] authCmd = new byte[] {
                        (byte) 0xFF, (byte) 0x86, 0x00, 0x00, 0x05,
                        0x01, (byte) 0x00, (byte) block, 0x60, 0x00 // Key A auth
                };
                ResponseAPDU authResp = channel.transmit(new CommandAPDU(authCmd));

                if (authResp.getSW1() == 0x90) {
                    // Read block
                    byte[] readCmd = new byte[] { (byte) 0xFF, (byte) 0xB0, 0x00, (byte) block, 0x10 };
                    ResponseAPDU readResp = channel.transmit(new CommandAPDU(readCmd));

                    if (readResp.getSW1() == 0x90) {
                        System.out.println("Block " + block + ": " + bytesToHex(readResp.getData()));
                    } else {
                        System.out.println("Failed to read block " + block);
                    }
                } else {
                    System.out.println("Auth failed for sector " + sector);
                }
            }

            // ✅ Example: Update a block safely
            int targetBlock = 4; // change this to the desired block (not trailer blocks!)
            String newData = "Hello Tushar"; // <= new info to append
            byte[] newBytes = newData.getBytes("ASCII");

            // Read existing block data
            byte[] readCmd = new byte[] { (byte) 0xFF, (byte) 0xB0, 0x00, (byte) targetBlock, 0x10 };
            ResponseAPDU readResp = channel.transmit(new CommandAPDU(readCmd));
            byte[] oldData = readResp.getData();

            // Merge (keep old content, append new text within 16 bytes)
            byte[] updatedBlock = Arrays.copyOf(oldData, 16);
            int pos = Math.min(16 - newBytes.length, 0);
            System.arraycopy(newBytes, 0, updatedBlock, pos, Math.min(newBytes.length, 16));

            // Write back
            byte[] writeCmd = new byte[21];
            writeCmd[0] = (byte) 0xFF;
            writeCmd[1] = (byte) 0xD6;
            writeCmd[2] = 0x00;
            writeCmd[3] = (byte) targetBlock;
            writeCmd[4] = 0x10;
            System.arraycopy(updatedBlock, 0, writeCmd, 5, 16);
            ResponseAPDU writeResp = channel.transmit(new CommandAPDU(writeCmd));

            if (writeResp.getSW1() == 0x90) {
                System.out.println("✅ Block " + targetBlock + " updated successfully!");
            } else {
                System.out.println("❌ Write failed, SW1: " + writeResp.getSW1());
            }

            card.disconnect(false);

        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes)
            sb.append(String.format("%02X", b));
        return sb.toString();
    }
}
