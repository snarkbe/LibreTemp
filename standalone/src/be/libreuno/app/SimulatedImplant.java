package be.libreuno.app;

import android.os.SystemClock;

import java.io.IOException;
import java.util.Calendar;
import java.util.Random;

/**
 * Virtual implants, emulated at the byte level: an NXP NTAG 5 link (ISO 15693) forwarding I2C to
 * a TI sensor. {@link ImplantReader} talks to them exactly as to the real chips, so a simulated
 * reading exercises the whole protocol.
 * <ul>
 * <li>{@link #BEUNO}: TMP117 always powered, read with a one-shot conversion (15.5 ms; the result
 * register reads 0x8000 until then). DeviceId E004015053494D55 ("SIMU").</li>
 * <li>{@link #THERMO}: VivoKey CID 0xC056; the TMP112 is powered only once energy harvesting has
 * been triggered and enabled, and its result register reads 0 until the first conversion
 * (26 ms). DeviceId E004015053494D54 ("SIMT").</li>
 * </ul>
 * Temperature: circadian body curve (low ~36.3 °C at 04:00, high ~37.0 °C at 18:00) + noise,
 * quantised to the sensor's resolution.
 */
final class SimulatedImplant implements ImplantReader.Link {

    static final SimulatedImplant BEUNO = new SimulatedImplant(false);
    static final SimulatedImplant THERMO = new SimulatedImplant(true);

    /** DeviceIds of the virtual implants (UID reversed) start with this ("E0 04 01 50 'SIM'"). */
    static final String DEVICE_PREFIX = "E004015053494D";

    static boolean isSimulatedUid(String uid) {
        return uid.toUpperCase(java.util.Locale.ROOT).startsWith(DEVICE_PREFIX);
    }

    /** True for a history line (ts;uid;raw) read from a virtual implant; older ones carry " (simulated)". */
    static boolean isSimulated(String historyLine) {
        String uid = historyLine.split(";")[1];
        return isSimulatedUid(uid) || uid.contains("(");
    }

    private static final int SENSOR = 0x48;

    private final boolean thermo;
    /** As Tag.getId() would return it (LSB first). */
    private final byte[] uid;
    private final Random random = new Random();
    private boolean selected;
    private int pointer;                 // sensor register pointer
    private long conversionDoneAt = -1;  // uptime ms; -1 = no conversion started
    private int ehPolls = -1;            // Thermo: polls left before EH_LOAD_OK; -1 = not triggered
    private boolean powered;             // Thermo: sensor supplied by energy harvesting
    private boolean i2cAck;              // last I2C transaction acknowledged
    private final byte[] sram = new byte[4];

    private SimulatedImplant(boolean thermo) {
        this.thermo = thermo;
        uid = ImplantReader.hex(thermo ? "544D4953500104E0" : "554D4953500104E0");
    }

    ImplantReader.Result read() throws IOException {
        synchronized (this) {
            selected = false;
            ehPolls = -1;
            powered = !thermo;
            conversionDoneAt = -1;
        }
        return ImplantReader.read(this, uid);
    }

    @Override
    public synchronized byte[] transceive(byte[] c) throws IOException {
        SystemClock.sleep(4 + random.nextInt(6));  // RF round trip
        int cmd = c[1] & 0xFF;
        boolean addressed = (c[0] & 0x20) != 0;
        if (cmd == 0x25) {  // SELECT, addressed: 20 25 <uid>
            if (c.length != 10 || !uidMatches(c, 2)) throw new IOException("Tag was lost.");
            selected = true;
            return ok();
        }
        if (addressed ? c.length < 11 || !uidMatches(c, 3) : (c[0] & 0x10) == 0 || !selected)
            throw new IOException("Tag was lost.");
        if (c[2] != 0x04) return error(0x01);  // custom commands need NXP (0x04)
        int p = addressed ? 11 : 3;            // first parameter byte
        switch (cmd) {
            case 0xC0: {  // READ_CONFIG: <block> <count-1>
                switch (c[p] & 0xFF) {
                    case 0x09:  // CID: VivoKey 0xC056; BeUno rev 1, product 1, company 4
                        return thermo ? ok(0x56, 0xC0, 0x00, 0x00) : ok(0x21, 0x10, 0x00, 0x00);
                    case 0xA7:  // EH status: bit 7 EH_LOAD_OK
                        if (ehPolls > 0) ehPolls--;
                        return ok(ehPolls == 0 || !thermo ? 0x80 : 0x00, 0, 0, 0);
                    case 0xAD:  // I2C master status: bit 0 busy, bits 1-2 = 11 on success
                        return ok(i2cAck ? 0x06 : 0x00, 0, 0, 0);
                    default:
                        return ok(0x00, 0x00, 0x00, 0x00);
                }
            }
            case 0xC1: {  // WRITE_CONFIG: <block> <4 bytes>
                if ((c[p] & 0xFF) == 0xA7 && thermo) {
                    if (c[p + 1] == 0x08) ehPolls = 2 + random.nextInt(3);        // trigger
                    else if (c[p + 1] == 0x09 && ehPolls == 0 && !powered) {     // enable output
                        powered = true;
                        conversionDoneAt = SystemClock.uptimeMillis() + 26;      // TMP112 first conversion
                    }
                }
                return ok();
            }
            case 0xD4: {  // WRITE_I2C: <addr> <len-1> <data...>
                i2cAck = powered && (c[p] & 0x7F) == SENSOR;
                if (!i2cAck) return thermo ? ok() : error(0x0F);
                int n = (c[p + 1] & 0xFF) + 1;
                pointer = c[p + 2] & 0xFF;
                if (!thermo && pointer == 0x01 && n == 3 && (c[p + 3] & 0x0C) == 0x0C)  // MOD = one-shot
                    conversionDoneAt = SystemClock.uptimeMillis() + 16;
                return ok();
            }
            case 0xD5: {  // READ_I2C: <addr> <len-1>, result lands in SRAM
                i2cAck = powered && (c[p] & 0x7F) == SENSOR;
                if (!i2cAck) return thermo ? ok() : error(0x0F);
                int v;
                if (pointer == 0x00) v = temperatureRegister();
                else if (thermo) v = (pointer & 0x03) == 0x03 ? 0x4B00 : 0x60A0;  // TMP112: T_HIGH / config reset
                else v = pointer == 0x0F ? 0x0117 : 0x0220;                        // TMP117: device ID / config reset
                sram[0] = (byte) (v >> 8);
                sram[1] = (byte) v;
                return ok();
            }
            case 0xD2:  // READ_SRAM: <block> <count-1>
                return ok(sram[0] & 0xFF, sram[1] & 0xFF, sram[2] & 0xFF, sram[3] & 0xFF);
            default:
                return error(0x01);  // command not supported
        }
    }

    private int temperatureRegister() {
        long now = SystemClock.uptimeMillis();
        if (conversionDoneAt < 0 || now < conversionDoneAt) return thermo ? 0x0000 : 0x8000;
        if (!thermo) conversionDoneAt = -1;  // one-shot: next reading needs a new conversion
        Calendar cal = Calendar.getInstance();
        double h = cal.get(Calendar.HOUR_OF_DAY) + cal.get(Calendar.MINUTE) / 60.0;
        double celsius = 36.65 - 0.35 * Math.cos(2 * Math.PI * (h - 4) / 24) + random.nextGaussian() * 0.08;
        return thermo ? ((int) Math.round(celsius * 16) << 4) & 0xFFFF : (int) Math.round(celsius * 128) & 0xFFFF;
    }

    private boolean uidMatches(byte[] c, int at) {
        for (int i = 0; i < 8; i++) if (c[at + i] != uid[i]) return false;
        return true;
    }

    private static byte[] ok(int... data) {
        byte[] r = new byte[1 + data.length];
        for (int i = 0; i < data.length; i++) r[1 + i] = (byte) data[i];
        return r;
    }

    private static byte[] error(int code) {
        return new byte[]{0x01, (byte) code};
    }
}
