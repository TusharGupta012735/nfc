import express from "express";
import { exec } from "child_process";
import cors from "cors";

const app = express();
app.use(cors());
app.use(express.json());

// ✅ Route to read NFC
app.get("/nfc/read", (req, res) => {
  exec("java -cp ./nfc SmartMifareReader", (err, stdout, stderr) => {
    if (err) {
      console.error(stderr);
      return res.status(500).json({ error: "Failed to read NFC" });
    }
    res.json({ output: stdout.trim() });
  });
});

// ✅ Route to write NFC
app.post("/nfc/write", (req, res) => {
  const { text } = req.body;
  exec(`java -cp ./nfc SmartMifareWriter "${text}"`, (err, stdout, stderr) => {
    if (err) {
      console.error(stderr);
      return res.status(500).json({ error: "Failed to write NFC" });
    }
    res.json({ output: stdout.trim() });
  });
});

app.listen(3000, () =>
  console.log("✅ NFC API running on http://localhost:3000")
);
