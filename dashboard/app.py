import json
import os
from collections import deque
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

import pandas as pd
import streamlit as st
from streamlit_autorefresh import st_autorefresh


DEFAULT_PACKETS_PATH = "./dashboard-data/packets.jsonl"
MAX_RECENT_LINES = 5000
DEFAULT_REFRESH_SECONDS = 3
RECENT_PACKET_COLUMNS = [
    "ingest_time_utc",
    "observed_time_utc",
    "station",
    "packet_type",
    "raw_message",
]


def packet_path() -> Path:
    return Path(os.getenv("PACKETS_JSONL", DEFAULT_PACKETS_PATH))


def read_recent_jsonl(path: Path, max_lines: int = MAX_RECENT_LINES) -> tuple[list[dict[str, Any]], int]:
    rows: list[dict[str, Any]] = []
    malformed_count = 0

    if not path.exists():
        return rows, malformed_count

    with path.open("r", encoding="utf-8") as handle:
        recent_lines = deque(handle, maxlen=max_lines)

    for line in recent_lines:
        line = line.strip()
        if not line:
            continue

        try:
            value = json.loads(line)
        except json.JSONDecodeError:
            malformed_count += 1
            continue

        if isinstance(value, dict):
            rows.append(value)
        else:
            malformed_count += 1

    return rows, malformed_count


def normalize_packets(rows: list[dict[str, Any]]) -> pd.DataFrame:
    if not rows:
        return pd.DataFrame(columns=RECENT_PACKET_COLUMNS)

    dataframe = pd.json_normalize(rows, sep=".")

    for column in RECENT_PACKET_COLUMNS:
        if column not in dataframe.columns:
            dataframe[column] = "" if column not in {"ingest_time_utc", "observed_time_utc"} else pd.NaT

    dataframe["station"] = dataframe["station"].fillna("UNKNOWN").replace("", "UNKNOWN").astype(str)
    dataframe["packet_type"] = dataframe["packet_type"].fillna("").astype(str)
    dataframe["raw_message"] = dataframe["raw_message"].fillna("").astype(str)

    for column in ("ingest_time_utc", "observed_time_utc"):
        dataframe[column] = pd.to_datetime(dataframe[column], errors="coerce", utc=True)

    return dataframe


def station_options(dataframe: pd.DataFrame) -> tuple[list[str], int]:
    stations = sorted(set(dataframe["station"].dropna().astype(str)))
    default_station = next((station for station in stations if station != "UNKNOWN"), "UNKNOWN")
    if default_station not in stations and stations:
        default_station = stations[0]
    return stations, stations.index(default_station) if default_station in stations else 0


def numeric_parsed_columns(dataframe: pd.DataFrame) -> list[str]:
    columns: list[str] = []

    for column in dataframe.columns:
        if not column.startswith("parsed."):
            continue
        series = pd.to_numeric(dataframe[column], errors="coerce")
        if series.notna().any():
            columns.append(column)

    return sorted(columns, key=lambda name: name.replace("parsed.", ""))


def latest_timestamp(dataframe: pd.DataFrame, column: str) -> pd.Timestamp | None:
    valid_values = dataframe[column].dropna()
    if valid_values.empty:
        return None
    return valid_values.max()


def format_timestamp(value: pd.Timestamp | None) -> str:
    if value is None or pd.isna(value):
        return "Unavailable"
    return value.isoformat()


def format_age(value: pd.Timestamp | None) -> str:
    if value is None or pd.isna(value):
        return "Unavailable"

    age_seconds = max(0, int((datetime.now(UTC) - value.to_pydatetime()).total_seconds()))
    if age_seconds < 60:
        return f"{age_seconds}s"
    if age_seconds < 3600:
        return f"{age_seconds // 60}m {age_seconds % 60}s"
    return f"{age_seconds // 3600}h {(age_seconds % 3600) // 60}m"


def display_latest_summary(dataframe: pd.DataFrame, station: str) -> None:
    latest_ingest = latest_timestamp(dataframe, "ingest_time_utc")
    latest_observed = latest_timestamp(dataframe, "observed_time_utc")
    ingest_times = dataframe["ingest_time_utc"].dropna()
    now = pd.Timestamp.now(tz="UTC")

    packets_last_5m = int((ingest_times >= now - pd.Timedelta(minutes=5)).sum())
    packets_last_hour = int((ingest_times >= now - pd.Timedelta(hours=1)).sum())

    first_row = st.columns(4)
    first_row[0].metric("Selected Station", station)
    first_row[1].metric("Packet Count", f"{len(dataframe):,}")
    first_row[2].metric("Latest Ingest Time", format_timestamp(latest_ingest))
    first_row[3].metric("Latest Observed Time", format_timestamp(latest_observed))

    second_row = st.columns(3)
    second_row[0].metric("Latest Packet Age", format_age(latest_ingest))
    second_row[1].metric("Packets Last 5 Minutes", f"{packets_last_5m:,}")
    second_row[2].metric("Packets Last Hour", f"{packets_last_hour:,}")


def display_time_series(dataframe: pd.DataFrame, selected_parsed_field: str | None) -> None:
    x_column = "chart_time_utc"
    chart_dataframe = dataframe.copy()
    chart_dataframe[x_column] = chart_dataframe["observed_time_utc"].combine_first(
        chart_dataframe["ingest_time_utc"]
    )
    chart_dataframe = chart_dataframe.dropna(subset=[x_column]).sort_values(x_column)
    if chart_dataframe.empty:
        st.info("No parseable timestamps found for charting.")
        return

    if selected_parsed_field:
        chart_dataframe[selected_parsed_field] = pd.to_numeric(chart_dataframe[selected_parsed_field], errors="coerce")
        chart_dataframe = chart_dataframe.dropna(subset=[selected_parsed_field])
        if chart_dataframe.empty:
            st.info(f"No chartable `{selected_parsed_field.replace('parsed.', '')}` values found.")
            return
        st.line_chart(chart_dataframe, x=x_column, y=selected_parsed_field)
        return

    packet_counts = (
        chart_dataframe.set_index(x_column)
        .resample("1min")
        .size()
        .rename("packet_count")
        .reset_index()
    )
    st.line_chart(packet_counts, x=x_column, y="packet_count")


def display_recent_packets(dataframe: pd.DataFrame) -> None:
    table_dataframe = dataframe.copy()
    table_dataframe["raw_message"] = table_dataframe["raw_message"].str.slice(0, 160)
    table_dataframe = table_dataframe.sort_values("ingest_time_utc", ascending=False, na_position="last")

    st.dataframe(
        table_dataframe[RECENT_PACKET_COLUMNS].head(100),
        use_container_width=True,
        hide_index=True,
    )


def main() -> None:
    st.set_page_config(page_title="Realtime Station Time Series", layout="wide")
    st.title("Realtime Station Time Series")

    refresh_seconds = st.sidebar.slider("Refresh interval", min_value=2, max_value=5, value=DEFAULT_REFRESH_SECONDS)
    st_autorefresh(interval=refresh_seconds * 1000, key="packet_refresh")

    path = packet_path()
    st.sidebar.caption(f"Reading `{path}`")

    rows, malformed_count = read_recent_jsonl(path)
    if not path.exists():
        st.warning(f"Packet file not found: `{path}`")
        st.info("Run `python dashboard/generate_sample_packets.py` to create local sample data.")
        return

    if malformed_count:
        st.sidebar.warning(f"Ignored {malformed_count:,} malformed recent JSONL line(s).")

    dataframe = normalize_packets(rows)
    if dataframe.empty:
        st.info("No packet rows found yet.")
        return

    stations, default_station_index = station_options(dataframe)
    selected_station = st.sidebar.selectbox("Station", stations, index=default_station_index)
    station_dataframe = dataframe[dataframe["station"] == selected_station].copy()

    available_parsed_fields = numeric_parsed_columns(station_dataframe)
    selected_parsed_field = None
    if available_parsed_fields:
        selected_parsed_field = st.sidebar.selectbox(
            "Numeric parsed field",
            available_parsed_fields,
            format_func=lambda field: field.replace("parsed.", ""),
        )

    if station_dataframe.empty:
        st.info(f"No recent packets for station `{selected_station}`.")
        return

    display_latest_summary(station_dataframe, selected_station)

    st.subheader("Time Series")
    display_time_series(station_dataframe, selected_parsed_field)

    st.subheader("Recent Packets")
    display_recent_packets(station_dataframe)


if __name__ == "__main__":
    main()
