"""Unified Python SDK for controlling and reading paired Suixing Android hardware."""
from pathlib import Path
import sys

_ROOT = str(Path(__file__).resolve().parents[1])
if _ROOT not in sys.path:
    sys.path.insert(0, _ROOT)

from pc.bridge import hardware_bridge


class _DeviceAPI:
    def __init__(self, phone):
        self._phone = phone

    def info(self):
        return self._phone.call("device", "info")

    def capabilities(self):
        return self._phone.call("device", "capabilities")


class _UsbAPI:
    def __init__(self, phone):
        self._phone = phone

    def list(self):
        return self._phone.call("usb", "list").get("devices", [])


class _SensorsAPI:
    def __init__(self, phone):
        self._phone = phone

    def list(self):
        return self._phone.call("sensors", "list").get("sensors", [])

    def sample(self, sensor="accelerometer", rate=50, duration=1.0, sensor_type=None):
        """Sample a phone sensor at `rate` Hz for `duration` seconds."""
        duration_ms = max(50, min(10000, int(round(float(duration) * 1000))))
        params = {"rateHz": int(rate), "durationMs": duration_ms}
        if sensor_type is not None:
            params["type"] = int(sensor_type)
        else:
            params["sensor"] = str(sensor)
        timeout = max(self._phone.timeout, duration_ms / 1000.0 + 5.0)
        return self._phone.call("sensors", "sample", params, timeout=timeout)


class _SerialAPI:
    def __init__(self, phone):
        self._phone = phone

    def list(self):
        return self._phone.call("serial", "list").get("ports", [])

    def read(self, baudrate=115200, duration=2.0, max_bytes=8192, device_id=0):
        duration_ms = max(50, min(10000, int(round(float(duration) * 1000))))
        params = {
            "baudRate": int(baudrate),
            "durationMs": duration_ms,
            "maxBytes": int(max_bytes),
        }
        if device_id:
            params["deviceId"] = int(device_id)
        timeout = max(self._phone.timeout, duration_ms / 1000.0 + 5.0)
        return self._phone.call("serial", "read", params, timeout=timeout)

    def exchange(self, text, baudrate=115200, duration=1.5, max_bytes=8192, device_id=0):
        duration_ms = max(50, min(10000, int(round(float(duration) * 1000))))
        params = {
            "text": str(text),
            "baudRate": int(baudrate),
            "durationMs": duration_ms,
            "maxBytes": int(max_bytes),
        }
        if device_id:
            params["deviceId"] = int(device_id)
        timeout = max(self._phone.timeout, duration_ms / 1000.0 + 5.0)
        return self._phone.call("serial", "exchange", params, timeout=timeout)


class _Esp32API:
    def __init__(self, phone):
        self._phone = phone

    def identify(self, mode="auto", device_id=0):
        params = {"mode": str(mode)}
        if device_id:
            params["deviceId"] = int(device_id)
        return self._phone.call("serial", "esp_identify", params, timeout=max(self._phone.timeout, 15.0))


class _StorageAPI:
    def __init__(self, phone):
        self._phone = phone

    def list(self):
        return self._phone.call("storage", "list")

    def verify(self, name):
        return self._phone.call("storage", "verify", {"name": str(name)})


class Phone:
    """Client handle to the paired Android phone's unified hardware service."""

    def __init__(self, timeout=15.0, transport=None):
        self.timeout = float(timeout)
        self._transport = transport or hardware_bridge.call
        self.device = _DeviceAPI(self)
        self.usb = _UsbAPI(self)
        self.sensors = _SensorsAPI(self)
        self.serial = _SerialAPI(self)
        self.esp32 = _Esp32API(self)
        self.storage = _StorageAPI(self)

    @classmethod
    def connect(cls, timeout=15.0, verify=False, transport=None):
        phone = cls(timeout=timeout, transport=transport)
        if verify:
            phone.capabilities()
        return phone

    def call(self, cap, op, params=None, timeout=None):
        return self._transport(cap, op, params or {}, timeout=timeout or self.timeout)

    def capabilities(self):
        return self.device.capabilities()

    def info(self):
        return self.device.info()
