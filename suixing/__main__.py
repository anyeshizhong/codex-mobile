"""CLI entrypoint for quick AI/developer hardware queries: `python -m suixing <cmd>`."""
import argparse
import json
from suixing import Phone


def main(argv=None):
    parser = argparse.ArgumentParser(prog="suixing", description="Suixing unified phone hardware CLI")
    sub = parser.add_subparsers(dest="cmd", required=True)
    sub.add_parser("capabilities", help="Query phone device info and capabilities")
    sub.add_parser("usb", help="List USB host devices")
    sub.add_parser("sensors", help="List available sensors")

    p_sample = sub.add_parser("sample", help="Sample a sensor")
    p_sample.add_argument("sensor", nargs="?", default="accelerometer")
    p_sample.add_argument("--rate", type=int, default=50)
    p_sample.add_argument("--duration", type=float, default=1.0)

    sub.add_parser("serial-list", help="List USB serial ports")
    p_sread = sub.add_parser("serial-read", help="Read from USB serial port")
    p_sread.add_argument("--baud", type=int, default=115200)
    p_sread.add_argument("--duration", type=float, default=2.0)

    p_esp = sub.add_parser("esp-identify", help="Identify connected ESP32 chip")
    p_esp.add_argument("--mode", choices=["auto", "manual"], default="auto")

    sub.add_parser("storage-list", help="List CodexWork files on phone")

    args = parser.parse_args(argv)
    phone = Phone.connect()
    if args.cmd == "capabilities":
        out = phone.capabilities()
    elif args.cmd == "usb":
        out = phone.usb.list()
    elif args.cmd == "sensors":
        out = phone.sensors.list()
    elif args.cmd == "sample":
        out = phone.sensors.sample(sensor=args.sensor, rate=args.rate, duration=args.duration)
    elif args.cmd == "serial-list":
        out = phone.serial.list()
    elif args.cmd == "serial-read":
        out = phone.serial.read(baudrate=args.baud, duration=args.duration)
    elif args.cmd == "esp-identify":
        out = phone.esp32.identify(mode=args.mode)
    elif args.cmd == "storage-list":
        out = phone.storage.list()
    else:
        raise ValueError(args.cmd)
    print(json.dumps(out, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
