package be.libreuno.app;

import android.nfc.Tag;
import android.nfc.tech.NfcV;
import android.util.Log;

import java.io.IOException;

/**
 * Reads NTAG 5 link temperature implants: BeUno (Dsruptive) and VivoKey Thermo.
 *
 * Both use an NXP NTAG 5 link (ISO 15693, manufacturer code 0x04) as I2C master for a TI sensor
 * at I2C address 0x48. The implant is told apart by the NTAG 5 CID (config block 0x09):
 * VivoKey writes 0xC056, BeUno does not.
 * <ul>
 * <li>BeUno: TMP117 woken in one-shot mode; bytes copied from BeUno.Core.dll.</li>
 * <li>VivoKey Thermo: energy harvesting switched on at run time, then a TMP112 (12 bits,
 * 1/16 degC) or TMP117/TMP119 (1/128 degC), told apart by the device ID register; sequence
 * from the official app com.vivokey.thermo 1.4.</li>
 * </ul>
 * See docs/NFC_PROTOCOL.md.
 */
public final class ImplantReader {

    // BeUno: flags 0x12 = high data rate + "selected" mode, so the tag must be SELECTed first.
    private static final byte[] SET_ONE_SHOT = hex("12D4044802010C00"); // WRITE_I2C: TMP117 reg 0x01 = 0x0C00 (one-shot)
    private static final byte[] POINT_TEMP   = hex("12D404480000");     // WRITE_I2C: pointer -> reg 0x00 (temperature)
    private static final byte[] READ_TEMP    = hex("12D504C801");       // READ_I2C: 2 bytes into SRAM
    private static final byte[] READ_SRAM    = hex("12D2040000");       // READ_SRAM block 0

    /** Same delay as the original app (DelayAfterSetupCommands = 50 ms); TMP117 one-shot takes ~15.5 ms. */
    private static final int CONVERSION_DELAY_MS = 50;

    // NTAG 5 link custom commands and registers (VivoKey Thermo, addressed mode).
    private static final int READ_CONFIG = 0xC0, WRITE_CONFIG = 0xC1, READ_SRAM_CMD = 0xD2,
            WRITE_I2C = 0xD4, READ_I2C = 0xD5;
    private static final int CID_BLOCK = 0x09, EH_REG = 0xA7, I2C_STATUS = 0xAD;
    private static final int VIVOKEY_CID = 0xC056;
    private static final int[] SENSOR_ADDRESSES = {0x48, 0x49, 0x4A, 0x4B};

    public static final class Result {
        public final String uid;
        public final double celsius;
        /** Implant model, e.g. "BeUno" or "VivoKey Thermo (TMP112)". */
        public final String model;
        Result(String uid, double celsius, String model) { this.uid = uid; this.celsius = celsius; this.model = model; }
    }

    /** One ISO 15693 request/response exchange: a real NfcV tag or {@link SimulatedImplant}. */
    public interface Link {
        byte[] transceive(byte[] cmd) throws IOException;
    }

    private ImplantReader() {}

    public static Result read(Tag tag) throws IOException {
        NfcV nfcv = NfcV.get(tag);
        if (nfcv == null) throw new IOException("Not an ISO 15693 (NfcV) tag");
        try {
            nfcv.connect();
            return read(nfcv::transceive, tag.getId());
        } finally {
            try { nfcv.close(); } catch (IOException ignored) { }
        }
    }

    /** @param uid as {@code Tag.getId()} returns it: LSB first, as sent on the air. */
    public static Result read(Link nfcv, byte[] uid) throws IOException {
        if (uid.length != 8 || uid[6] != 0x04) throw new IOException("Not an NXP ISO 15693 chip");
        byte[] cid = custom(nfcv, uid, READ_CONFIG, CID_BLOCK, 0);
        double celsius;
        String model;
        if (cid.length >= 3 && ((cid[2] & 0xFF) << 8 | (cid[1] & 0xFF)) == VIVOKEY_CID) {
            int[] deviceId = new int[1];
            celsius = readThermo(nfcv, uid, deviceId);
            model = "VivoKey Thermo (" + sensorName(deviceId[0]) + ")";
        } else {
            celsius = readBeUno(nfcv, uid);
            model = "BeUno";
        }
        if (celsius <= 0 || celsius >= 60) throw new IOException("Value out of range: " + celsius);
        return new Result(toHex(reverse(uid), 0), celsius, model);
    }

    private static double readBeUno(Link nfcv, byte[] uid) throws IOException {
        byte[] select = new byte[2 + uid.length];
        select[0] = 0x20;      // addressed
        select[1] = 0x25;      // SELECT
        System.arraycopy(uid, 0, select, 2, uid.length);
        send(nfcv, select);

        send(nfcv, SET_ONE_SHOT);
        sleep(CONVERSION_DELAY_MS);
        send(nfcv, POINT_TEMP);
        send(nfcv, READ_TEMP);
        byte[] r = send(nfcv, READ_SRAM);

        // Original app: skip the ISO 15693 flags byte when the response is longer than 4 bytes.
        int o = r.length > 4 ? 1 : 0;
        if (r.length < o + 2) throw new IOException("Response too short");
        short raw = (short) (((r[o] & 0xFF) << 8) | (r[o + 1] & 0xFF));
        if (raw == (short) 0x8000) throw new IOException("Sensor not ready (0x8000)");
        return raw / 128.0;
    }

    /** VivoKey Thermo; {@code deviceId} receives the sensor's device ID register. */
    private static double readThermo(Link nfcv, byte[] uid, int[] deviceId) throws IOException {
        // Power the sensor: trigger energy harvesting, wait for EH_LOAD_OK, then enable the output.
        custom(nfcv, uid, WRITE_CONFIG, EH_REG, 0x08, 0, 0, 0);
        for (int i = 0; (custom(nfcv, uid, READ_CONFIG, EH_REG, 0)[1] & 0x80) == 0; i++)
            if (i == 100) throw new IOException("Energy harvesting not ready: hold the phone closer");
        custom(nfcv, uid, WRITE_CONFIG, EH_REG, 0x09, 0, 0, 0);

        // Find the sensor; its device ID register (0x0F) tells TMP117/TMP119 from TMP112.
        int addr = -1;
        for (int a : SENSOR_ADDRESSES) if (i2cWrite(nfcv, uid, a, 0x0F)) { addr = a; break; }
        if (addr < 0) throw new IOException("No temperature sensor found at 0x48-0x4B");
        custom(nfcv, uid, READ_I2C, addr, 1);
        byte[] id = custom(nfcv, uid, READ_SRAM_CMD, 0, 0);
        deviceId[0] = (id[1] & 0xFF) << 8 | (id[2] & 0xFF);
        boolean fine = (deviceId[0] & 0x0FFF) == 0x117;  // TMP117 0x0117, TMP119 0x2117

        if (!i2cWrite(nfcv, uid, addr, 0x00)) throw new IOException("Failed to set register pointer");
        // A sensor just powered up reads 0x8000 (TMP117) or 0 (TMP112) until its first conversion.
        for (int attempt = 0; ; attempt++) {
            waitI2c(nfcv, uid);
            custom(nfcv, uid, READ_I2C, addr, 1);
            byte[] r = custom(nfcv, uid, READ_SRAM_CMD, 0, 0);
            int raw = (r[1] & 0xFF) << 8 | (r[2] & 0xFF);
            double celsius = fine ? (short) raw / 128.0 : ((short) raw >> 4) / 16.0;
            if (attempt == 7 || (raw != 0x8000 && raw != 0)) return celsius;
            sleep(40);
        }
    }

    private static String sensorName(int deviceId) {
        if (deviceId == 0x0117) return "TMP117";
        if (deviceId == 0x2117) return "TMP119";
        return "TMP112";
    }

    /** WRITE_I2C, then true when the sensor acknowledged it. */
    private static boolean i2cWrite(Link nfcv, byte[] uid, int addr, int data) throws IOException {
        waitI2c(nfcv, uid);
        custom(nfcv, uid, WRITE_I2C, addr, 0, data);
        return (custom(nfcv, uid, READ_CONFIG, I2C_STATUS, 0)[1] & 0x06) == 0x06;
    }

    private static void waitI2c(Link nfcv, byte[] uid) throws IOException {
        for (int i = 0; (custom(nfcv, uid, READ_CONFIG, I2C_STATUS, 0)[1] & 0x01) != 0; i++)
            if (i == 100) throw new IOException("Timeout waiting for I2C bus");
    }

    /** NXP custom command in addressed mode: 22 <cmd> 04 <UID> <params>. */
    private static byte[] custom(Link nfcv, byte[] uid, int cmd, int... params) throws IOException {
        byte[] c = new byte[3 + uid.length + params.length];
        c[0] = 0x22;  // addressed + high data rate
        c[1] = (byte) cmd;
        c[2] = 0x04;  // NXP
        System.arraycopy(uid, 0, c, 3, uid.length);
        for (int i = 0; i < params.length; i++) c[3 + uid.length + i] = (byte) params[i];
        byte[] r = send(nfcv, c);
        if (r.length < 2 && (cmd == READ_CONFIG || cmd == READ_SRAM_CMD)) throw new IOException("Response too short");
        return r;
    }

    private static byte[] send(Link nfcv, byte[] cmd) throws IOException {
        byte[] r = nfcv.transceive(cmd);
        Log.d("LibreTemp", toHex(cmd, 0) + " -> " + (r == null ? "null" : toHex(r, 0)));
        if (r == null || r.length == 0) throw new IOException("No response");
        if ((r[0] & 0x01) != 0) {
            String code = r.length > 1 ? String.format("0x%02X", r[1]) : "?";
            throw new IOException("ISO 15693 error " + code + " on command " + String.format("0x%02X", cmd[1]));
        }
        return r;
    }

    private static void sleep(int ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    static byte[] hex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }

    static String toHex(byte[] b, int from) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < b.length; i++) sb.append(String.format("%02X", b[i]));
        return sb.toString();
    }

    private static byte[] reverse(byte[] b) {
        byte[] r = new byte[b.length];
        for (int i = 0; i < b.length; i++) r[i] = b[b.length - 1 - i];
        return r;
    }
}
