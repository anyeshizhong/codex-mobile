package local.suixing.codex;

import android.content.*;
import android.hardware.*;
import android.hardware.camera2.*;
import android.hardware.usb.*;
import android.os.*;
import android.util.Base64;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.*;

/**
 * Unified Android hardware service layer (L4).
 * Exposes device, USB, sensors, serial/ESP32, and workspace storage over a single dispatch interface.
 */
final class HardwareService {
    private HardwareService() {}

    static JSONObject dispatch(Context ctx, JSONObject req) {
        String id = req != null ? req.optString("id", "") : "";
        JSONObject out = new JSONObject();
        try {
            out.put("id", id);
            if (req == null) throw new IOException("硬件请求为空");
            String cap = req.optString("cap", "");
            String op = req.optString("op", "");
            JSONObject params = req.optJSONObject("params");
            if (params == null) params = new JSONObject();
            Object result;
            switch (cap) {
                case "device":
                    result = handleDevice(ctx, op);
                    break;
                case "usb":
                    result = handleUsb(ctx, op);
                    break;
                case "sensors":
                    result = handleSensors(ctx, op, params);
                    break;
                case "serial":
                    result = handleSerial(ctx, op, params);
                    break;
                case "storage":
                    result = handleStorage(ctx, op, params);
                    break;
                default:
                    throw new IOException("不支持的硬件能力: " + cap);
            }
            out.put("ok", true);
            out.put("result", result);
        } catch (Exception e) {
            try {
                out.put("ok", false);
                String msg = e.getMessage();
                out.put("error", (msg == null || msg.isEmpty()) ? e.getClass().getSimpleName() : msg);
            } catch (JSONException ignored) {}
        }
        return out;
    }

    private static JSONObject handleDevice(Context ctx, String op) throws Exception {
        if (!"capabilities".equals(op) && !"info".equals(op)) {
            throw new IOException("不支持的 device 操作: " + op);
        }
        JSONObject info = new JSONObject();
        info.put("model", Build.MODEL);
        info.put("manufacturer", Build.MANUFACTURER);
        info.put("sdkInt", Build.VERSION.SDK_INT);
        info.put("release", Build.VERSION.RELEASE);
        info.put("abi", Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "");

        Intent bat = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (bat != null) {
            int level = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = bat.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            int status = bat.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            JSONObject b = new JSONObject();
            b.put("percent", scale > 0 ? (level * 100 / scale) : level);
            b.put("charging", status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL);
            info.put("battery", b);
        }

        File work = PhoneRuntime.project(ctx);
        StatFs fs = new StatFs(work.exists() ? work.getPath() : Environment.getDataDirectory().getPath());
        info.put("storage", new JSONObject()
            .put("freeBytes", fs.getAvailableBytes())
            .put("totalBytes", fs.getTotalBytes()));

        SensorManager sm = (SensorManager) ctx.getSystemService(Context.SENSOR_SERVICE);
        info.put("sensorCount", sm != null ? sm.getSensorList(Sensor.TYPE_ALL).size() : 0);

        UsbManager um = ctx.getSystemService(UsbManager.class);
        info.put("usbCount", um != null ? um.getDeviceList().size() : 0);

        CameraManager cm = (CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
        info.put("cameraCount", cm != null ? cm.getCameraIdList().length : 0);

        info.put("capabilities", new JSONArray(Arrays.asList("device", "usb", "sensors", "serial", "storage")));
        return info;
    }

    private static JSONObject handleUsb(Context ctx, String op) throws Exception {
        if (!"list".equals(op)) throw new IOException("不支持的 usb 操作: " + op);
        UsbManager um = ctx.getSystemService(UsbManager.class);
        JSONArray list = new JSONArray();
        if (um != null) {
            for (UsbDevice d : um.getDeviceList().values()) {
                boolean serialSupported = d.getVendorId() == 0x1a86 && d.getProductId() == 0x7523;
                list.put(new JSONObject()
                    .put("deviceId", d.getDeviceId())
                    .put("vendorId", d.getVendorId())
                    .put("productId", d.getProductId())
                    .put("deviceName", d.getDeviceName())
                    .put("productName", d.getProductName() == null ? "" : d.getProductName())
                    .put("serialSupported", serialSupported)
                    .put("hasPermission", um.hasPermission(d)));
            }
        }
        return new JSONObject().put("devices", list);
    }

    private static int resolveSensorType(JSONObject params) throws Exception {
        if (params.has("type") && params.opt("type") instanceof Integer) {
            return params.getInt("type");
        }
        String name = params.optString("sensor", "accelerometer").toLowerCase(Locale.US);
        switch (name) {
            case "accelerometer": case "acc": return Sensor.TYPE_ACCELEROMETER;
            case "gyroscope": case "gyro": return Sensor.TYPE_GYROSCOPE;
            case "magnetometer": case "mag": return Sensor.TYPE_MAGNETIC_FIELD;
            case "light": return Sensor.TYPE_LIGHT;
            case "pressure": return Sensor.TYPE_PRESSURE;
            case "linear_acceleration": return Sensor.TYPE_LINEAR_ACCELERATION;
            case "gravity": return Sensor.TYPE_GRAVITY;
            default: throw new IOException("未知传感器名称: " + name);
        }
    }

    private static JSONObject handleSensors(Context ctx, String op, JSONObject params) throws Exception {
        SensorManager sm = (SensorManager) ctx.getSystemService(Context.SENSOR_SERVICE);
        if (sm == null) throw new IOException("系统不支持传感器服务");
        if ("list".equals(op)) {
            JSONArray arr = new JSONArray();
            for (Sensor s : sm.getSensorList(Sensor.TYPE_ALL)) {
                arr.put(new JSONObject()
                    .put("name", s.getName())
                    .put("type", s.getType())
                    .put("stringType", s.getStringType())
                    .put("vendor", s.getVendor())
                    .put("minDelayUs", s.getMinDelay())
                    .put("maxRange", s.getMaximumRange()));
            }
            return new JSONObject().put("sensors", arr);
        }
        if (!"sample".equals(op)) throw new IOException("不支持的 sensors 操作: " + op);
        int type = resolveSensorType(params);
        Sensor sensor = sm.getDefaultSensor(type);
        if (sensor == null) throw new IOException("设备缺少该传感器 (type=" + type + ")");
        int rateHz = Math.max(1, Math.min(200, params.optInt("rateHz", 50)));
        int durationMs = Math.max(50, Math.min(10000, params.optInt("durationMs", 1000)));
        int periodUs = Math.max(sensor.getMinDelay(), 1000000 / rateHz);

        HandlerThread thread = new HandlerThread("suixing-sensor");
        thread.start();
        JSONArray samples = new JSONArray();
        CountDownLatch done = new CountDownLatch(1);
        SensorEventListener listener = new SensorEventListener() {
            public void onSensorChanged(SensorEvent event) {
                synchronized (samples) {
                    if (samples.length() >= 4000) return;
                    JSONArray row = new JSONArray();
                    row.put(event.timestamp);
                    for (float v : event.values) {
                        try { row.put((double) v); } catch (JSONException ignored) { row.put(0); }
                    }
                    samples.put(row);
                }
            }
            public void onAccuracyChanged(Sensor s, int accuracy) {}
        };
        try {
            Handler h = new Handler(thread.getLooper());
            if (!sm.registerListener(listener, sensor, periodUs, h)) {
                throw new IOException("无法启动传感器采集");
            }
            h.postDelayed(done::countDown, durationMs);
            done.await(durationMs + 2000L, TimeUnit.MILLISECONDS);
        } finally {
            sm.unregisterListener(listener);
            thread.quitSafely();
        }
        return new JSONObject()
            .put("sensor", sensor.getName())
            .put("type", sensor.getType())
            .put("requestedRateHz", rateHz)
            .put("durationMs", durationMs)
            .put("count", samples.length())
            .put("samples", samples);
    }

    private static int pickSerialDeviceId(Context ctx, JSONObject params) throws IOException {
        int deviceId = params.optInt("deviceId", 0);
        if (deviceId > 0) return deviceId;
        UsbManager um = ctx.getSystemService(UsbManager.class);
        if (um == null) throw new IOException("系统不支持 USB Host");
        List<Integer> found = new ArrayList<>();
        for (UsbDevice d : um.getDeviceList().values()) {
            if (d.getVendorId() == 0x1a86 && d.getProductId() == 0x7523) {
                found.add(d.getDeviceId());
            }
        }
        if (found.isEmpty()) throw new IOException("未检测到 USB 串口设备");
        if (found.size() > 1) throw new IOException("检测到多个串口设备，请指定 deviceId");
        return found.get(0);
    }

    private static JSONObject handleSerial(Context ctx, String op, JSONObject params) throws Exception {
        if ("list".equals(op)) {
            UsbManager um = ctx.getSystemService(UsbManager.class);
            JSONArray list = new JSONArray();
            if (um != null) {
                for (UsbDevice d : um.getDeviceList().values()) {
                    if (d.getVendorId() == 0x1a86 && d.getProductId() == 0x7523) {
                        list.put(new JSONObject()
                            .put("deviceId", d.getDeviceId())
                            .put("vendorId", d.getVendorId())
                            .put("productId", d.getProductId())
                            .put("productName", d.getProductName() == null ? "" : d.getProductName())
                            .put("hasPermission", um.hasPermission(d)));
                    }
                }
            }
            return new JSONObject().put("ports", list);
        }

        int deviceId = pickSerialDeviceId(ctx, params);
        int baudRate = params.optInt("baudRate", 115200);
        if ("read".equals(op) || "exchange".equals(op)) {
            int durationMs = Math.max(50, Math.min(10000, params.optInt("durationMs", 2000)));
            int maxBytes = Math.max(1, Math.min(32768, params.optInt("maxBytes", 8192)));
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            boolean truncated = false;
            try (SerialLink link = SerialLink.open(ctx, deviceId, baudRate)) {
                if ("exchange".equals(op)) {
                    String text = params.optString("text", "");
                    if (text.isEmpty()) throw new IOException("exchange 需要提供 text 参数");
                    link.port.write(text.getBytes(StandardCharsets.US_ASCII), 1000);
                }
                long end = SystemClock.elapsedRealtime() + durationMs;
                while (SystemClock.elapsedRealtime() < end) {
                    Thread.sleep(40);
                    byte[] chunk = link.drain();
                    int take = Math.min(maxBytes - buf.size(), chunk.length);
                    if (take > 0) buf.write(chunk, 0, take);
                    if (chunk.length > take || buf.size() >= maxBytes) {
                        truncated = true;
                        break;
                    }
                }
            }
            byte[] raw = buf.toByteArray();
            return new JSONObject()
                .put("deviceId", deviceId)
                .put("baudRate", baudRate)
                .put("bytes", raw.length)
                .put("truncated", truncated)
                .put("text", new String(raw, StandardCharsets.UTF_8))
                .put("base64", Base64.encodeToString(raw, Base64.NO_WRAP));
        }

        if ("esp_identify".equals(op)) {
            boolean auto = !"manual".equals(params.optString("mode", "auto"));
            try (SerialLink link = SerialLink.open(ctx, deviceId, 115200)) {
                if (auto) {
                    SerialLink.setControlLines(link.port, false, true);
                    Thread.sleep(100);
                    SerialLink.setControlLines(link.port, true, false);
                    Thread.sleep(50);
                    SerialLink.setControlLines(link.port, false, false);
                }
                Thread.sleep(50);
                link.drain();
                EspSync sync = new EspSync();
                boolean synced = false;
                for (int attempt = 0; attempt < 5 && !synced; attempt++) {
                    link.port.write(EspSync.request(), 1000);
                    long until = SystemClock.elapsedRealtime() + 450;
                    while (SystemClock.elapsedRealtime() < until) {
                        byte[] chunk = link.receive(100);
                        if (chunk.length > 0 && sync.accept(chunk)) {
                            synced = true;
                            break;
                        }
                    }
                }
                if (!synced) throw new IOException("ESP32 ROM 同步失败");
                EspFlash.Wire wire = new EspFlash.Wire() {
                    public void beforeErase() {}
                    public void send(byte[] packet) throws Exception { link.port.write(packet, 1000); }
                    public byte[] receive() throws Exception { return link.receive(100); }
                    public void progress(int percent) {}
                };
                int magic = EspFlash.identify(wire);
                return new JSONObject()
                    .put("deviceId", deviceId)
                    .put("synced", true)
                    .put("magic", magic)
                    .put("magicHex", String.format(Locale.US, "0x%08x", magic));
            }
        }

        throw new IOException("不支持的 serial 操作: " + op);
    }

    private static JSONObject handleStorage(Context ctx, String op, JSONObject params) throws Exception {
        File root = PhoneRuntime.project(ctx);
        if ("list".equals(op)) {
            JSONArray items = new JSONArray();
            File[] files = root.listFiles();
            if (files != null) {
                Arrays.sort(files, Comparator.comparing(File::getName));
                for (File f : files) {
                    items.put(new JSONObject()
                        .put("name", f.getName())
                        .put("size", f.length())
                        .put("isDir", f.isDirectory()));
                }
            }
            return new JSONObject().put("root", root.getAbsolutePath()).put("items", items);
        }
        if ("verify".equals(op)) {
            String name = params.optString("name", "");
            ProjectCheck r = ProjectCheck.digest(root, name);
            return new JSONObject().put("name", name).put("size", r.length).put("sha256", r.hex);
        }
        throw new IOException("不支持的 storage 操作: " + op);
    }
}
