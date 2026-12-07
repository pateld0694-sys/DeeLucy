# Bed Check – web app (POC)

A small local web server that the **Bed Check** Android app talks to.
People and beds come from an Excel file, and status checks are saved to a CSV file. There is no database.

## Start it on your Mac

You need Python 3. If `python3 --version` in Terminal doesn't print a version, install Python from python.org.

```
cd DeeLucy/webapp
./start-mac.sh
```

The first run takes about a minute to install Flask and openpyxl. When the server is up, it prints:

```
  Dashboard on this computer:  http://localhost:8000
  Server URL for the phone:    http://192.168.1.23:8000
```

- Open the **dashboard** link in a browser on the Mac.
- Enter the **phone** URL in the Android app (the **Server** button).
- The phone and the Mac must be on the **same Wi-Fi**.
- If macOS asks whether Python may accept incoming connections, click **Allow**.

Stop the server with `Ctrl+C`.

## Configure people and beds: `data/residents.xlsx`

| TagUID | ResidentID | Name | Bed | Room | Ward | Notes | Status | StatusTime |
|---|---|---|---|---|---|---|---|---|
| 04A1B2C3D4E5F6 | R001 | John Smith | A | 101 | North | Fall risk | Sleeping | 2026-12-07 21:25:36 |

- **Status** and **StatusTime** are filled in by the web app every time a check is sent from the phone.
  **StatusTime is the phone's local date and time of the check**, saved as a real Excel date-time,
  so the sheet always shows each person's latest status. If these columns are missing, the web app adds them.
- **Close the file in Excel while the phone is sending checks.** The web app saves the workbook, so if
  Excel has it open, Excel won't show the new values, and saving from Excel overwrites them. If the file
  is locked, the check is still saved to the CSV log and the dashboard, and the server prints a warning.

- **TagUID** is the tag's UID. Colons, spaces and upper/lower case don't matter.
- To find a tag's UID, scan it with the app. Unassigned tags show up in the dashboard's **Unassigned tags scanned** panel, ready to copy into the sheet.
- Save the file and the next scan picks up the change. You can also click **Reload Excel** on the dashboard.
- The sample rows use made-up UIDs. Replace them with your real tags.

## Status log: `data/status_log.csv`

This is the full history. Each Awake / Sleeping / Tossing check is appended as one row: timestamp (the phone's local time), tag, resident, bed, room, status, device, phone_tz (the phone's timezone) and received_at (the Mac's clock when the check arrived).
The file opens in Excel. The dashboard shows each bed's latest status and refreshes every 5 seconds.

## API (used by the Android app)

| Method | Path | Purpose |
|---|---|---|
| GET | `/api/health` | connection test |
| GET | `/api/tag/<uid>` | look up the person and bed for a tag; returns 404 if the tag isn't assigned |
| POST | `/api/status` | body `{"tag_uid": "...", "status": "awake\|sleeping\|tossing", "device": "...", "checked_at": "YYYY-MM-DD HH:MM:SS", "timezone": "..."}`. `checked_at` is the phone's local time; if missing, the server's time is used |
| GET | `/api/dashboard` | data behind the dashboard |

The API has no login and uses plain HTTP. It's meant for a trusted local network as a proof of concept, not for real patient data.
