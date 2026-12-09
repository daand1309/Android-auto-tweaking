#!/usr/bin/env python3
"""
Builds the garages list (`garages-nl.txt`) that Drive Mode shows live free spaces from.

    python3 build_garages.py garages-nl.txt [--date yyyymmdd] [--verify]

Source: the RDW's open parking data (SPDP v2, https://npropendata.rdw.nl/parkingdata/v2/, open data). Kept: the
public garages and P+R sites that publish live free spaces (a `dynamicDataUrl`, not `limitedAccess`), and only those
whose live data was updated in the last 14 days (many feeds died years ago). Per garage only its id, the entrance
for cars (WGS84), its capacity and a short name: no operator, address, phone numbers or contact people.

Format (UTF-8 text, the app's `roads/GaragePack.kt` reads it):
    DMGA<TAB>1<TAB>yyyymmdd<TAB>count
    id<TAB>latE6<TAB>lonE6<TAB>capacity<TAB>name        (one line per garage, sorted by id)
The app fetches  https://npropendata.rdw.nl/parkingdata/v2/dynamic/<id>  for the garages near the car.
"""
import argparse
import datetime
import json
import re
import sys
import time
import urllib.request

INDEX_URL = "https://npropendata.rdw.nl/parkingdata/v2/"
MAX_AGE_S = 14 * 24 * 3600
NAME_MAX = 32
UA = "DriveMusic-roads-builder"


def get_json(url, tries=4):
    for k in range(tries):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": UA, "Accept": "application/json"})
            with urllib.request.urlopen(req, timeout=30) as r:
                return json.load(r)
        except Exception as e:   # noqa: BLE001 - network: retry, then give up on this one
            if k == tries - 1:
                print(f"  gave up on {url}: {e}", file=sys.stderr)
                return None
            time.sleep(2 * (k + 1))


def short_name(name):
    """'Parkeergarage Brinklaan (op werkdagen zijn ...)' -> 'Brinklaan'; tabs/newlines never reach the file."""
    n = re.sub(r"\s*\(.*?\)\s*", " ", name or "")
    n = re.sub(r"(?i)^(parkeergarage|parkeerterrein|garage)\s+", "", n.strip())
    n = re.sub(r"\s+", " ", n).strip() or (name or "").strip()
    n = n.replace("\t", " ").replace("\n", " ")
    return n if len(n) <= NAME_MAX else n[: NAME_MAX - 1].rstrip() + "…"


def entrance(info):
    """(lat, lon) of the car entrance, else any access point, else None."""
    aps = info.get("accessPoints") or []
    for want in (True, None):
        for a in aps:
            if want and not a.get("isVehicleEntrance"):
                continue
            for loc in a.get("accessPointLocation") or []:
                la, lo = loc.get("latitude"), loc.get("longitude")
                if isinstance(la, (int, float)) and isinstance(lo, (int, float)) and 50.5 < la < 53.8 and 3.2 < lo < 7.3:
                    return la, lo
    return None


def capacity(info, live):
    c = (live or {}).get("parkingCapacity")
    if isinstance(c, int) and c > 0:
        return c
    for s in info.get("specifications") or []:
        if isinstance(s.get("capacity"), int) and s["capacity"] > 0:
            return s["capacity"]
    return 0


def row(ident, info, live):
    """A garage's line, or None if it can't be used."""
    if not re.fullmatch(r"[0-9a-fA-F-]{8,64}", ident or ""):
        return None
    at = entrance(info)
    if at is None:
        return None
    return f"{ident}\t{round(at[0] * 1e6)}\t{round(at[1] * 1e6)}\t{capacity(info, live)}\t{short_name(info.get('name'))}"


def write(path, rows, date):
    rows = sorted(rows)
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(f"DMGA\t1\t{date}\t{len(rows)}\n")
        for r in rows:
            f.write(r + "\n")


def verify(path):
    with open(path, encoding="utf-8") as f:
        lines = f.read().split("\n")
    head = lines[0].split("\t")
    assert head[0] == "DMGA" and head[1] == "1" and len(head[2]) == 8, head
    body = [ln for ln in lines[1:] if ln]
    assert int(head[3]) == len(body), (head, len(body))
    for ln in body:
        p = ln.split("\t")
        assert len(p) == 5 and int(p[1]) and int(p[2]) and int(p[3]) >= 0 and p[4], ln
    print(f"verify: {len(body)} garages")


def self_test():
    info = {"name": "Parkeergarage Brinklaan (op werkdagen zijn 125 plaatsen gereserveerd)",
            "specifications": [{"capacity": 234}],
            "accessPoints": [{"isVehicleEntrance": False, "accessPointLocation": [{"latitude": 52.2, "longitude": 5.1}]},
                             {"isVehicleEntrance": True, "accessPointLocation": [{"latitude": 52.211131, "longitude": 5.96}]}]}
    assert short_name(info["name"]) == "Brinklaan", short_name(info["name"])
    assert row("abc-123-def", info, None) == "abc-123-def\t52211131\t5960000\t234\tBrinklaan"
    assert row("abc-123-def", info, {"parkingCapacity": 300}).split("\t")[3] == "300"
    assert row("x y", info, None) is None
    assert row("abc-123-def", {"name": "Nowhere", "accessPoints": []}, None) is None
    assert short_name("P+R " + "x" * 60).endswith("…") and len(short_name("P+R " + "x" * 60)) == NAME_MAX
    print("self-test OK")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("output", nargs="?")
    ap.add_argument("--date", help="build date yyyymmdd (default: today, UTC)")
    ap.add_argument("--verify", action="store_true")
    ap.add_argument("--self-test", action="store_true", help="test the parsing offline, write nothing")
    args = ap.parse_args()
    if args.self_test:
        self_test()
        return
    if not args.output:
        ap.error("output is required")
    date = int(args.date) if args.date else int(datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%d"))
    index = get_json(INDEX_URL)
    if not index:
        raise SystemExit("the RDW index didn't answer")
    live_ones = [f for f in index.get("ParkingFacilities", []) if f.get("dynamicDataUrl") and not f.get("limitedAccess")]
    print(f"{len(index.get('ParkingFacilities', []))} facilities, {len(live_ones)} public with live data")
    now = time.time()
    rows, stale, bad = [], 0, 0
    for i, f in enumerate(live_ones):
        dyn = get_json(f["dynamicDataUrl"])
        live = ((dyn or {}).get("parkingFacilityDynamicInformation") or {}).get("facilityActualStatus") or {}
        if not isinstance(live.get("lastUpdated"), (int, float)) or now - live["lastUpdated"] > MAX_AGE_S:
            stale += 1
            continue
        st = get_json(f["staticDataUrl"])
        info = (st or {}).get("parkingFacilityInformation")
        r = row(f.get("identifier"), info, live) if info else None
        if r is None:
            bad += 1
            continue
        rows.append(r)
        if (i + 1) % 50 == 0:
            print(f"  ... {i + 1}/{len(live_ones)}", flush=True)
        time.sleep(0.05)   # polite
    print(f"kept {len(rows)} garages; {stale} with no live update in 14 days, {bad} without a usable location")
    if not rows:
        raise SystemExit("no garages kept")
    write(args.output, rows, date)
    if args.verify:
        verify(args.output)


if __name__ == "__main__":
    main()
