# Realtime Station Time Series

A small local Streamlit dashboard for viewing packet rows emitted to JSONL by `DashboardJsonlOutput`.

It is intentionally independent of the Java JMS/Solace connection code and does not require external services or broker credentials.

## Install

```bash
python -m pip install -r dashboard/requirements.txt
```

## Generate Sample Data

In one terminal, run:

```bash
python dashboard/generate_sample_packets.py
```

The generator appends one fake packet per second for `KMIA`, `KJFK`, and `KLGA` to:

```text
./dashboard-data/packets.jsonl
```

Useful options:

```bash
python dashboard/generate_sample_packets.py --count 6 --malformed
python dashboard/generate_sample_packets.py --interval 0.5
PACKETS_JSONL=/tmp/packets.jsonl python dashboard/generate_sample_packets.py
```

## Run Dashboard

In another terminal, run:

```bash
PACKETS_JSONL=./dashboard-data/packets.jsonl streamlit run dashboard/app.py
```

The dashboard refreshes every 3 seconds by default. Use the sidebar slider to choose 2-5 seconds.

## JSONL Schema

The dashboard expects the locked Java output schema:

```json
{
  "ingest_time_utc": "2026-05-23T21:14:00Z",
  "station": "KMIA",
  "observed_time_utc": "2026-05-23T21:14:00Z",
  "packet_type": "METAR",
  "raw_message": "KMIA 232114Z AUTO 09012KT 10SM CLR 27/21 A2997",
  "parsed": {
    "temperature": 27.4,
    "dewpoint": 21.2,
    "wind_speed": 12,
    "pressure": 1014.8
  }
}
```

Malformed JSONL rows are skipped. Missing or blank stations become `UNKNOWN`. Only the most recent 5000 lines are read so large files stay responsive.
