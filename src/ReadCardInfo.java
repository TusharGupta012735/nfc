import AcsCommon.*;
import Pcsc.*;
import java.util.Scanner;

public class ReadCardInfo {
    private static Acr1552U reader;

    public static void main(String[] args) {
        Scanner scanner = null;
        try {
            System.out.println("Initializing NFC Reader...");

            // Initialize the reader
            reader = new Acr1552U();
            reader.setEventHandler(new Pcsc.ReaderEvent());
            reader.establishContext();

            // List available readers
            String[] readerList = reader.listTerminals();
            if (readerList.length == 0) {
                System.out.println("No NFC readers found.");
                return;
            }

            // Show available readers
            System.out.println("\nAvailable readers:");
            for (int i = 0; i < readerList.length; i++) {
                System.out.println((i + 1) + ". " + readerList[i]);
            }

            // Connect to the first reader
            System.out.println("\nConnecting to: " + readerList[0]);
            reader.connect(0, "*"); // Connect to first reader with any protocol

            // Configure reader for ISO14443A cards
            Acr1552U.PICC_POLLING_OPTION pollingOption = new Acr1552U.PICC_POLLING_OPTION();
            pollingOption.enablePolling = true;
            pollingOption.enablePart3 = true; // Enable ISO 14443-3 Type A
            pollingOption.enablePart4 = true; // Enable ISO 14443-4 Type A
            pollingOption.pollInterval = 0x01; // Normal polling interval
            reader.setPollingOption(pollingOption);

            // Set polling for ISO14443A cards
            reader.setPollingType(Acr1552U.CONTACTLESS_CARD_TYPE_ISO14443A_3);

            scanner = new Scanner(System.in);
            boolean running = true;

            while (running) {
                System.out.println("\nCard Reader Menu:");
                System.out.println("1. Read Card Information");
                System.out.println("2. Get Reader Information");
                System.out.println("3. Exit");
                System.out.print("Choose an option (1-3): ");

                int choice = scanner.nextInt();
                scanner.nextLine(); // Consume newline

                switch (choice) {
                    case 1:
                        readCardInfo();
                        break;
                    case 2:
                        showReaderInfo();
                        break;
                    case 3:
                        running = false;
                        break;
                    default:
                        System.out.println("Invalid option. Please try again.");
                }
            }

        } catch (Exception e) {
            System.out.println("Error: " + e.getMessage());
            e.printStackTrace();
        } finally {
            if (scanner != null) {
                scanner.close();
            }
            try {
                if (reader != null) {
                    if (reader.isConnectionActive()) {
                        reader.disconnect();
                    }
                }
            } catch (Exception e) {
                System.out.println("Error while disconnecting: " + e.getMessage());
            }
        }
    }

    private static void readCardInfo() {
        try {
            System.out.println("\nPlease place your card on the reader...");

            // Check for card presence
            byte status = reader.getPCDPICCStatus();
            if ((status & 0x02) != 0x02) {
                Thread.sleep(1000); // Wait a second
                status = reader.getPCDPICCStatus();
                if ((status & 0x02) != 0x02) {
                    System.out.println("No card detected!");
                    return;
                }
            }

            // Get card type
            int piccType = reader.getPICCType();
            System.out.println("\nCard Type: " + getCardTypeName(piccType));

            // Read card UID
            AcsCommon.Apdu apdu = new Apdu();
            byte[] command = new byte[] { (byte) 0xFF, (byte) 0xCA, 0x00, 0x00, 0x00 };
            reader.setCommandData(apdu, command, 0x0A); // Expect up to 10 bytes (UID + SW)
            reader.sendControlCommand(apdu);
            byte[] response = apdu.getReceiveData();

            if (response != null && response.length > 2) {
                System.out.println("Card UID: " + bytesToHex(response, response.length - 2));

                // Try to read card data from different blocks
                for (int block = 0; block <= 4; block++) {
                    try {
                        command = new byte[] { (byte) 0xFF, (byte) 0xB0, 0x00, (byte) block, 0x10 };
                        reader.setCommandData(apdu, command, 0x12);
                        reader.sendControlCommand(apdu);
                        response = apdu.getReceiveData();

                        if (response != null && response.length > 2) {
                            System.out.println("Block " + block + " Data: " +
                                    bytesToHex(response, response.length - 2));
                            System.out.println("Block " + block + " ASCII: " +
                                    new String(response, 0, response.length - 2).replaceAll("[^\\x20-\\x7E]", "."));
                        }
                    } catch (Exception e) {
                        // Skip blocks that can't be read
                        continue;
                    }
                }
            }

        } catch (Exception e) {
            System.out.println("Error reading card: " + e.getMessage());
        }
    }

    private static void showReaderInfo() {
        try {
            System.out.println("\nReader Information:");
            System.out.println("Firmware Version: " + reader.getFirmwareVersion());
            System.out.println("Serial Number: " + reader.getSerialNumber());

            // Get LED status
            byte ledState = reader.getLEDState();
            System.out.println("LED1 State: " + ((ledState & 0x01) == 0x01 ? "ON" : "OFF"));
            System.out.println("LED2 State: " + ((ledState & 0x02) == 0x02 ? "ON" : "OFF"));

            // Get polling settings
            Acr1552U.PICC_POLLING_OPTION polling = reader.getPollingOption();
            System.out.println("\nPolling Settings:");
            System.out.println("Polling Enabled: " + polling.enablePolling);
            System.out.println("ISO14443-3 Support: " + polling.enablePart3);
            System.out.println("ISO14443-4 Support: " + polling.enablePart4);

            // Get supported card types
            int cardTypes = reader.getPollingType();
            System.out.println("\nSupported Card Types:");
            if ((cardTypes & Acr1552U.CONTACTLESS_CARD_TYPE_ISO14443A_3) != 0)
                System.out.println("- ISO14443A-3");
            if ((cardTypes & Acr1552U.CONTACTLESS_CARD_TYPE_ISO14443B_3) != 0)
                System.out.println("- ISO14443B-3");
            if ((cardTypes & Acr1552U.CONTACTLESS_CARD_TYPE_FELICA) != 0)
                System.out.println("- FeliCa");
            if ((cardTypes & Acr1552U.CONTACTLESS_CARD_TYPE_ISO15693_3) != 0)
                System.out.println("- ISO15693-3");

        } catch (Exception e) {
            System.out.println("Error getting reader info: " + e.getMessage());
        }
    }

    private static String getCardTypeName(int piccType) {
        if ((piccType & Acr1552U.CONTACTLESS_CARD_TYPE_ISO14443A_3) != 0)
            return "ISO14443A-3";
        if ((piccType & Acr1552U.CONTACTLESS_CARD_TYPE_ISO14443B_3) != 0)
            return "ISO14443B-3";
        if ((piccType & Acr1552U.CONTACTLESS_CARD_TYPE_FELICA) != 0)
            return "FeliCa";
        if ((piccType & Acr1552U.CONTACTLESS_CARD_TYPE_ISO15693_3) != 0)
            return "ISO15693-3";
        return "Unknown";
    }

    private static String bytesToHex(byte[] bytes, int length) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < length; i++) {
            sb.append(String.format("%02X", bytes[i]));
            if (i < length - 1) {
                sb.append(" ");
            }
        }
        return sb.toString();
    }
}