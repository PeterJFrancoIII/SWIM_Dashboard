import argparse
import json
import os
import random
import time
from datetime import UTC, datetime
from itertools import cycle
from pathlib import Path


DEFAULT_PACKETS_PATH = "./dashboard-data/packets.jsonl"
STATIONS = ("KMIA", "KJFK", "KLGA")


def packets_path() -> Path:
    return Path(os.getenv("PACKETS_JSONL", DEFAULT_PACKETS_PATH))


def build_packet(station: str) -> dict[str, object]:
    now = datetime.now(UTC)
    temperature = round(random.uniform(18.0, 32.0), 1)
    dewpoint = round(temperature - random.uniform(2.0, 8.0), 1)
    wind_speed = random.randint(3, 28)
    pressure = round(random.uniform(1004.0, 1024.0), 1)

    return {
        "ingest_time_utc": now.isoformat(),
        "station": station,
        "observed_time_utc": now.isoformat(),
        "packet_type": "METAR",
        "raw_message": (
            f"{station} {now:%d%H%MZ} AUTO "
            f"{wind_speed:03d}KT 10SM CLR {temperature:.0f}/{dewpoint:.0f} "
            f"A{int(pressure * 0.02953 * 100):04d}"
        ),
        "parsed": {
            "temperature": temperature,
            "dewpoint": dewpoint,
            "wind_speed": wind_speed,
            "pressure": pressure,
        },
    }


def main() -> None:
    parser = argparse.ArgumentParser(description="Append synthetic packet rows to dashboard JSONL.")
    parser.add_argument("--output", type=Path, default=packets_path(), help="JSONL path to append to.")
    parser.add_argument("--count", type=int, default=0, help="Number of packets to write. Defaults to forever.")
    parser.add_argument("--interval", type=float, default=1.0, help="Seconds between packets.")
    parser.add_argument("--malformed", action="store_true", help="Append one malformed line after sample packets.")
    args = parser.parse_args()

    path = args.output
    path.parent.mkdir(parents=True, exist_ok=True)
    station_cycle = cycle(STATIONS)

    print(f"Appending sample packets to {path}")
    try:
        with path.open("a", encoding="utf-8") as handle:
            count = 0
            while args.count <= 0 or count < args.count:
                packet = build_packet(next(station_cycle))
                handle.write(json.dumps(packet, separators=(",", ":")) + "\n")
                handle.flush()
                count += 1

                print(f"{packet['ingest_time_utc']} {packet['station']} {packet['raw_message']}")

                if args.malformed and count % len(STATIONS) == 0:
                    handle.write("this is intentionally malformed jsonl for dashboard resilience\n")
                    handle.flush()
                    print("Appended malformed JSONL line.")

                if args.count <= 0 or count < args.count:
                    time.sleep(args.interval)
    except KeyboardInterrupt:
        print("\nStopped sample packet generator.")


if __name__ == "__main__":
    main()
