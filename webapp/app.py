"""
Bed Check POC web app.

- Reads tag → person/bed assignments from an Excel workbook (data/residents.xlsx).
- Android app calls GET /api/tag/<uid> to look up who is assigned to a tag.
- Android app calls POST /api/status to record Awake / Sleeping / Tossing
  (with the phone's local date/time of the check).
- Each status update is written to the person's Status / StatusTime columns in
  residents.xlsx, and appended to data/status_log.csv as history. No database.

Run:  python app.py      (listens on all interfaces, port 8000)
"""

from __future__ import annotations  # allows "str | None" on the older Python 3.9 that ships with macOS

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
# timestamp = the phone's local date/time of the check; received_at = server clock when it arrived
LOG_FIELDS = ["timestamp", "tag_uid", "resident_id", "name", "bed", "room", "status", "device",
              "phone_tz", "received_at"]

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
            "status": col(row, "status").lower(),
            "status_time": col(row, "statustime", "lastchecked"),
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


def phone_time(value) -> str | None:
    """Validates the phone's local time ('YYYY-MM-DD HH:MM:SS'); None if missing or malformed."""
    try:
        return datetime.strptime(str(value).strip(), "%Y-%m-%d %H:%M:%S").isoformat(sep=" ")
    except (TypeError, ValueError):
        return None


def latest_status(uid: str, person: dict):
    """Newest of: the Status column in Excel, or an update held in memory (if Excel couldn't be written)."""
    excel = (person.get("status") or None, person.get("status_time") or "")
    mem = _latest_status.get(uid)
    if mem and mem["timestamp"] >= excel[1]:
        return mem["status"], mem["timestamp"]
    return excel if excel[0] else (None, None)


def write_status_to_excel(uid: str, status: str, timestamp: str) -> str | None:
    """Writes Status/StatusTime on the person's row. Returns None on success, else an error message."""
    global _excel_mtime
    try:
        wb = load_workbook(EXCEL_PATH)
        ws = wb["Residents"] if "Residents" in wb.sheetnames else wb.worksheets[0]
        headers = [str(c.value or "").strip().lower().replace(" ", "") for c in ws[1]]

        def ensure_col(name: str) -> int:
            key = name.lower()
            if key in headers:
                return headers.index(key) + 1
            col = len(headers) + 1
            ws.cell(row=1, column=col, value=name)
            ws.cell(row=1, column=col)._style = ws.cell(row=1, column=1)._style  # copy header style
            headers.append(key)
            return col

        uid_col = next((headers.index(n) + 1 for n in ("taguid", "uid", "rfid") if n in headers), None)
        if uid_col is None:
            return "No TagUID column in Excel"
        status_col = ensure_col("Status")
        time_col = ensure_col("StatusTime")
        for r in range(2, ws.max_row + 1):
            if normalize_uid(ws.cell(row=r, column=uid_col).value) == uid:
                ws.cell(row=r, column=status_col, value=status.capitalize())
                tcell = ws.cell(row=r, column=time_col, value=datetime.fromisoformat(timestamp))
                tcell.number_format = "yyyy-mm-dd hh:mm:ss"  # real Excel date-time: sortable/filterable
                break
        else:
            return "Tag row not found in Excel"
        # Save to a temp file then swap in, so a crash never leaves a half-written workbook.
        tmp = EXCEL_PATH + ".tmp.xlsx"
        wb.save(tmp)
        os.replace(tmp, EXCEL_PATH)
        _excel_mtime = None  # force reload on next read
        return None
    except PermissionError:
        return "Excel file is locked (close it in Excel and the next update will be written)"
    except Exception as e:  # keep the API working even if Excel can't be updated
        return f"Could not update Excel: {e}"


def append_log(row: dict) -> None:
    new_file = not os.path.exists(LOG_PATH)
    if not new_file:
        with open(LOG_PATH, newline="", encoding="utf-8") as f:
            header = next(csv.reader(f), [])
        if header != LOG_FIELDS:  # log from an older version: keep it, start a new one
            os.replace(LOG_PATH, LOG_PATH.replace(".csv", f"_old_{int(datetime.now().timestamp())}.csv"))
            new_file = True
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
        last_status, last_time = latest_status(nuid, person)
    return jsonify(found=True, **person, last_status=last_status, last_status_time=last_time)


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
        received_at = datetime.now().isoformat(sep=" ", timespec="seconds")
        row = {
            "timestamp": phone_time(data.get("checked_at")) or received_at,
            "tag_uid": nuid,
            "resident_id": person["resident_id"],
            "name": person["name"],
            "bed": person["bed"],
            "room": person["room"],
            "status": status,
            "device": str(data.get("device", ""))[:64],
            "phone_tz": str(data.get("timezone", ""))[:40],
            "received_at": received_at,
        }
        append_log(row)
        _latest_status[nuid] = row
        excel_error = write_status_to_excel(nuid, status, row["timestamp"])
        if excel_error:
            app.logger.warning(excel_error)
    return jsonify(ok=True, excel_updated=excel_error is None, excel_error=excel_error, **row)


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
            st, st_time = latest_status(uid, p)
            beds.append({**p, "status": st, "status_time": st_time})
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
