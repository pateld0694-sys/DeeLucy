"""
Bed Check POC web app.

- Reads tag → person/bed assignments from an Excel workbook (data/residents.xlsx).
- Android app calls GET /api/tag/<uid> to look up who is assigned to a tag.
- Android app calls POST /api/status to record Awake / Sleeping / Tossing.
- Status updates are appended to data/status_log.csv (opens in Excel). No database.

Run:  python app.py      (listens on all interfaces, port 8000)
"""

import csv
import os
import threading
from datetime import datetime

from flask import Flask, jsonify, render_template, request
from openpyxl import load_workbook

BASE_DIR = os.path.dirname(os.path.abspath(__file__))
DATA_DIR = os.path.join(BASE_DIR, "data")
EXCEL_PATH = os.environ.get("RESIDENTS_XLSX", os.path.join(DATA_DIR, "residents.xlsx"))
LOG_PATH = os.environ.get("STATUS_LOG_CSV", os.path.join(DATA_DIR, "status_log.csv"))
PORT = int(os.environ.get("PORT", "8000"))

VALID_STATUSES = ("awake", "sleeping", "tossing")
LOG_FIELDS = ["timestamp", "tag_uid", "resident_id", "name", "bed", "room", "status", "device"]

app = Flask(__name__)
lock = threading.Lock()

# In-memory state (rebuilt from files on startup)
_residents = {}        # normalized UID -> dict
_excel_mtime = None
_latest_status = {}    # normalized UID -> log row
_unknown_scans = []    # recent scans of tags not in the Excel sheet


def normalize_uid(uid: str) -> str:
    """'04:a2:3b 1C' -> '04A23B1C' so Excel entries match however they were typed."""
    return "".join(ch for ch in str(uid or "").upper() if ch in "0123456789ABCDEF")


def load_residents(force: bool = False) -> None:
    """(Re)load the Excel sheet if it changed on disk. Header names are case-insensitive."""
    global _residents, _excel_mtime
    mtime = os.path.getmtime(EXCEL_PATH)
    if not force and mtime == _excel_mtime:
        return
    wb = load_workbook(EXCEL_PATH, read_only=True, data_only=True)
    ws = wb["Residents"] if "Residents" in wb.sheetnames else wb.worksheets[0]
    rows = ws.iter_rows(values_only=True)
    headers = [str(h or "").strip().lower().replace(" ", "") for h in next(rows)]

    def col(row, *names):
        for n in names:
            if n in headers:
                v = row[headers.index(n)]
                return "" if v is None else str(v).strip()
        return ""

    residents = {}
    for row in rows:
        uid = normalize_uid(col(row, "taguid", "uid", "rfid"))
        if not uid:
            continue
        residents[uid] = {
            "tag_uid": uid,
            "resident_id": col(row, "residentid", "id"),
            "name": col(row, "name", "individual"),
            "bed": col(row, "bed"),
            "room": col(row, "room"),
            "ward": col(row, "ward", "unit"),
            "notes": col(row, "notes"),
        }
    wb.close()
    _residents = residents
    _excel_mtime = mtime
    app.logger.info("Loaded %d residents from %s", len(residents), EXCEL_PATH)


def load_latest_from_log() -> None:
    if not os.path.exists(LOG_PATH):
        return
    with open(LOG_PATH, newline="", encoding="utf-8") as f:
        for row in csv.DictReader(f):
            _latest_status[normalize_uid(row["tag_uid"])] = row


def append_log(row: dict) -> None:
    new_file = not os.path.exists(LOG_PATH)
    with open(LOG_PATH, "a", newline="", encoding="utf-8") as f:
        w = csv.DictWriter(f, fieldnames=LOG_FIELDS)
        if new_file:
            w.writeheader()
        w.writerow(row)


def read_recent_log(limit: int = 50) -> list:
    if not os.path.exists(LOG_PATH):
        return []
    with open(LOG_PATH, newline="", encoding="utf-8") as f:
        rows = list(csv.DictReader(f))
    return list(reversed(rows[-limit:]))


# ---------------------------------------------------------------- API for Android

@app.get("/api/health")
def health():
    return jsonify(ok=True, time=datetime.now().isoformat(timespec="seconds"))


@app.get("/api/tag/<uid>")
def lookup_tag(uid):
    nuid = normalize_uid(uid)
    with lock:
        load_residents()
        person = _residents.get(nuid)
        if person is None:
            _unknown_scans.insert(0, {
                "tag_uid": nuid,
                "timestamp": datetime.now().isoformat(sep=" ", timespec="seconds"),
                "device": request.args.get("device", ""),
            })
            del _unknown_scans[20:]
            return jsonify(found=False, tag_uid=nuid,
                           error="Tag not assigned. Add it to residents.xlsx"), 404
        last = _latest_status.get(nuid)
    return jsonify(found=True, **person,
                   last_status=last["status"] if last else None,
                   last_status_time=last["timestamp"] if last else None)


@app.post("/api/status")
def post_status():
    data = request.get_json(silent=True) or {}
    nuid = normalize_uid(data.get("tag_uid"))
    status = str(data.get("status", "")).lower().strip()
    if status not in VALID_STATUSES:
        return jsonify(ok=False, error=f"status must be one of {VALID_STATUSES}"), 400
    with lock:
        load_residents()
        person = _residents.get(nuid)
        if person is None:
            return jsonify(ok=False, error="Tag not assigned"), 404
        row = {
            "timestamp": datetime.now().isoformat(sep=" ", timespec="seconds"),
            "tag_uid": nuid,
            "resident_id": person["resident_id"],
            "name": person["name"],
            "bed": person["bed"],
            "room": person["room"],
            "status": status,
            "device": str(data.get("device", ""))[:64],
        }
        append_log(row)
        _latest_status[nuid] = row
    return jsonify(ok=True, **row)


# ---------------------------------------------------------------- Dashboard

@app.get("/")
def dashboard():
    return render_template("dashboard.html")


@app.get("/api/dashboard")
def dashboard_data():
    with lock:
        load_residents()
        beds = []
        for uid, p in sorted(_residents.items(), key=lambda kv: (kv[1]["room"], kv[1]["bed"])):
            last = _latest_status.get(uid)
            beds.append({**p,
                         "status": last["status"] if last else None,
                         "status_time": last["timestamp"] if last else None})
        unknown = list(_unknown_scans)
    return jsonify(beds=beds, log=read_recent_log(), unknown=unknown,
                   excel=os.path.basename(EXCEL_PATH))


@app.post("/api/reload")
def reload_excel():
    with lock:
        load_residents(force=True)
        count = len(_residents)
    return jsonify(ok=True, residents=count)


def lan_addresses() -> list:
    import socket
    addrs = set()
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("10.255.255.255", 1))  # no packets sent; picks the LAN interface
        addrs.add(s.getsockname()[0])
        s.close()
    except OSError:
        pass
    return sorted(addrs)


if __name__ == "__main__":
    os.makedirs(DATA_DIR, exist_ok=True)
    load_residents(force=True)
    load_latest_from_log()
    print("\n  Bed Check web app running")
    print(f"  Dashboard on this computer:  http://localhost:{PORT}")
    for ip in lan_addresses():
        print(f"  Server URL for the phone:    http://{ip}:{PORT}")
    print()
    app.run(host="0.0.0.0", port=PORT, debug=False)
