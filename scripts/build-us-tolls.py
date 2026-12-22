#!/usr/bin/env python3
"""Builds the toll file for the roads around New York (SPEC 7, Toll prices).

Reads tools/tolls/us-roads.json and writes OUT/tolls_us.json. Each road there has the points where
it charges: "at" is [latitude, longitude, heading] on the map, one for each side of the road that
pays, "units" is what a car pays for there (miles, or 1), and "m" is how many metres of road each
way from the point make the gate (250 when left out). The road lines come from OpenStreetMap: this
script follows the toll road through each point in the direction of traffic. A car has gone through
a gate when it drove half of one of its lines.

A rate is one number for all hours, or bands by the kind of day. "other" is the price for a driver
with no pass, or with a pass from another state. "ny" and "nj" are the prices with a New York or
New Jersey E-ZPass, left out where the pass changes nothing.

"unpriced" names the toll roads around these that have no price here. They get gates too, so a
route that drives one shows a least price in place of a total that is too low.

  build-us-tolls.py [--osm FILE] [--out DIR]

--osm keeps the map answer in FILE, and reads it from there when it exists.
Exit 1: a point is not on a toll road any more, which someone has to fix.
"""
import argparse
import json
import math
import os
import re
import sys
import urllib.parse
import urllib.request

UA = "toll-table-build/1.0"
OVERPASS = "https://overpass-api.de/api/interpreter"
BOX = "40.45,-79.85,43.25,-73.25"
ROADS = '["highway"~"^(motorway|trunk|primary|secondary|motorway_link|trunk_link)$"]'
# The second part is Manhattan's congestion charge: the gantries, and the streets they stand on.
QUERY = f"""[out:json][timeout:170];
way{ROADS}["toll"="yes"]({BOX});
out tags geom;
node["highway"="toll_gantry"]["operator"~"^Metropolitan Trans"](40.69,-74.03,40.78,-73.94);
out;
way(bn)["highway"];
out tags geom;"""
# A point further than this from a toll road means the map or the point changed.
SEED_M = 20
SEED_TURN = 40


def dist(a, b):
    k = math.cos(math.radians((a[0] + b[0]) / 2))
    return math.hypot((a[0] - b[0]) * 111320, (a[1] - b[1]) * 111320 * k)


def bearing(a, b):
    k = math.cos(math.radians((a[0] + b[0]) / 2))
    return (math.degrees(math.atan2((b[1] - a[1]) * k, b[0] - a[0])) + 360) % 360


def turn(a, b):
    d = abs(a - b) % 360
    return min(d, 360 - d)


def foot(p, a, b):
    """The point of a..b nearest to p, and its distance."""
    k = math.cos(math.radians(p[0])) * 111320
    ax, ay = (a[1] - p[1]) * k, (a[0] - p[0]) * 111320
    dx, dy = (b[1] - a[1]) * k, (b[0] - a[0]) * 111320
    n = dx * dx + dy * dy
    t = 0 if n == 0 else max(0, min(1, -(ax * dx + ay * dy) / n))
    return (a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t), math.hypot(ax + t * dx, ay + t * dy)


class Map:
    def __init__(self, answer):
        self.ways, self.gantries, seen = [], [], set()
        for e in answer["elements"]:
            if e["type"] == "node":
                self.gantries.append((e["lat"], e["lon"]))
            elif e["id"] not in seen:
                seen.add(e["id"])
                g = [(p["lat"], p["lon"]) for p in e["geometry"]]
                t = e["tags"]
                self.ways.append((g[::-1] if t.get("oneway") == "-1" else g, t))
        self.starts, self.ends = {}, {}
        for w in self.ways:
            self.starts.setdefault(w[0][0], []).append(w)
            self.ends.setdefault(w[0][-1], []).append(w)

    def at(self, p, heading):
        """The way through p going that way: (metres off, way, index, point on it)."""
        best = None
        for w in self.ways:
            for i, (a, b) in enumerate(zip(w[0], w[0][1:])):
                if a == b or min(abs(a[0] - p[0]), abs(b[0] - p[0])) > 0.05 or turn(bearing(a, b), heading) > SEED_TURN:
                    continue
                q, d = foot(p, a, b)
                if best is None or d < best[0]:
                    best = (d, w, i, q)
        return best

    def follow(self, way, i, q, metres, ahead):
        """The road from q, a point on piece i of way, with or against the traffic."""
        out, g, left = [q], way[0], metres
        i = i + 1 if ahead else i
        while left > 0:
            while 0 <= i < len(g) and left > 0:
                d = dist(out[-1], g[i])
                if d >= left:
                    f, a = left / d, out[-1]
                    out.append((a[0] + (g[i][0] - a[0]) * f, a[1] + (g[i][1] - a[1]) * f))
                    left = 0
                elif d > 0:
                    out.append(g[i])
                    left -= d
                i += 1 if ahead else -1
            if left <= 0 or len(out) < 2:
                break
            h = bearing(out[-2], out[-1])

            def bend(w):
                return turn(bearing(w[0][0], w[0][1]) if ahead else bearing(w[0][-1], w[0][-2]), h)

            nexts = [w for w in (self.starts.get(g[-1], []) if ahead else self.ends.get(g[0], [])) if w is not way and bend(w) < 60]
            if not nexts:
                break
            ramp = is_ramp(way)
            way = min(nexts, key=lambda w: (is_ramp(w) != ramp, bend(w)))
            g = way[0]
            i = 1 if ahead else len(g) - 2
        return out

    def line(self, p, heading, metres):
        hit = self.at(p, heading)
        if hit is None or hit[0] > SEED_M:
            sys.exit(f"{p} heading {heading}: no toll road within {SEED_M} m (nearest {hit and round(hit[0])} m)")
        _, way, i, q = hit
        back = self.follow(way, i, q, metres, False)
        return thin(back[::-1] + self.follow(way, i, q, metres, True)[1:]), way


def is_ramp(way):
    return way[1]["highway"].endswith("_link")


def length(line):
    return sum(dist(a, b) for a, b in zip(line, line[1:]))


def thin(line, tolerance=2.0):
    """The line without the points that lie within tolerance metres of the rest."""
    if len(line) < 3:
        return line
    far, at = max((foot(p, line[0], line[-1])[1], i) for i, p in enumerate(line[1:-1], 1))
    if far <= tolerance:
        return [line[0], line[-1]]
    return thin(line[:at + 1], tolerance)[:-1] + thin(line[at:], tolerance)


def gate(units, lines):
    return {
        "units": units,
        "min_m": round(min(length(x) for x in lines) / 2),
        "lines": [" ".join(f"{a:.5f},{b:.5f}" for a, b in x) for x in lines],
    }


def bands(rate):
    if isinstance(rate, dict):
        return {"any": {day: [[m, c, c] for m, c in rate[day]] for day in ("weekday", "weekend")}}
    return {"any": {day: [[0, rate, rate]] for day in ("weekday", "weekend")}}


def road(rid, name, zone, gates, periods):
    pts = [[float(x) for x in p.split(",")] for g in gates for line in g["lines"] for p in line.split(" ")]
    lat, lng = [p[0] for p in pts], [p[1] for p in pts]
    return {
        "id": rid, "name": name, "currency": "USD", "zone": zone, "kind": "gates",
        "box": [round(min(lat) - 0.02, 2), round(min(lng) - 0.02, 2), round(max(lat) + 0.02, 2), round(max(lng) + 0.02, 2)],
        "gates": gates,
        "periods": [{
            "effective": p["effective"], "valid_until": p["valid_until"], "source": p["source"],
            "trip_cents": 0, "fee_cents": 0, "bands": bands(p["other"]),
            "pass_bands": {k: bands(p[k]) for k in ("ny", "nj") if k in p},
        } for p in periods],
    }


def unpriced(m, spec):
    """Gates on the named toll roads, every few kilometres each way, and at the Manhattan gantries
    a car passes on its way in (toward "manhattan", the middle of the charged zone), and in
    the tunnels that end inside that zone ("entries")."""
    names, refs, every = re.compile("|".join(spec["names"])), set(spec["refs"]), spec["every_km"] * 1000
    gates, held = [], []
    for way in m.ways:
        g, t = way
        called = " ".join(t.get(k, "") for k in ("name", "bridge:name"))
        if is_ramp(way) or t.get("toll") != "yes" or not (names.search(called) or t.get("ref") in refs):
            continue
        run = 0
        for i, (a, b) in enumerate(zip(g, g[1:])):
            if a == b or (run > 0 and run < every and i + 2 < len(g)):
                run += dist(a, b)
                continue
            run += dist(a, b)
            h = bearing(a, b)
            if any(dist(a, p) < every and turn(h, x) < 90 for p, x in held):
                continue
            held.append((a, h))
            line = thin(m.follow(way, i, a, 200, False)[::-1] + m.follow(way, i, a, 200, True)[1:])
            if length(line) >= 100:
                gates.append(gate(1, [line]))
    for p in m.gantries:
        for way in m.ways:
            if p in way[0]:
                i = min(way[0].index(p), len(way[0]) - 2)
                if turn(bearing(way[0][i], way[0][i + 1]), bearing(p, spec["manhattan"])) >= 90:
                    break  # on the way out, which is free
                line = thin(m.follow(way, i, p, 40, False)[::-1] + m.follow(way, i, p, 40, True)[1:])
                if length(line) >= 40:
                    gates.append(gate(1, [line]))
                break
    return gates + [gate(1, [m.line((lat, lng), h, 250)[0]]) for lat, lng, h in spec["entries"]]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--osm")
    here = os.path.dirname(os.path.abspath(__file__))
    ap.add_argument("--out", default=os.path.join(here, "..", "app", "src", "main", "assets"))
    ap.add_argument("--show", action="store_true", help="print the road each point is on")
    args = ap.parse_args()
    with open(os.path.join(here, "..", "tools", "tolls", "us-roads.json"), encoding="utf-8") as f:
        spec = json.load(f)
    if args.osm and os.path.exists(args.osm):
        with open(args.osm, encoding="utf-8") as f:
            answer = json.load(f)
    else:
        req = urllib.request.Request(OVERPASS, urllib.parse.urlencode({"data": QUERY}).encode(), {"User-Agent": UA})
        with urllib.request.urlopen(req, timeout=180) as r:
            answer = json.load(r)
        if args.osm:
            with open(args.osm, "w", encoding="utf-8") as f:
                json.dump(answer, f)
    m = Map(answer)
    roads = []
    for r in spec["roads"]:
        gates = []
        for g in r["gates"]:
            lines = []
            for lat, lng, heading in g["at"]:
                line, way = m.line((lat, lng), heading, g.get("m", 250))
                lines.append(line)
                if args.show:
                    t = way[1]
                    print(r["id"], "|", g["what"][:40], "|", t["highway"], t.get("name", ""), t.get("ref", ""), round(length(line)), "m")
            gates.append(gate(g["units"], lines))
        roads.append(road(r["id"], r["name"], spec["zone"], gates, r["periods"]))
    roads.append(road("unpriced", "Other toll roads", spec["zone"], unpriced(m, spec["unpriced"]), []))
    out = {"version": spec["version"], "note": spec["note"], "roads": roads}
    path = os.path.join(args.out, "tolls_us.json")
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        json.dump(out, f, ensure_ascii=False, separators=(",", ":"))
        f.write("\n")
    print(len(roads), "roads,", sum(len(r["gates"]) for r in roads), "gates,", os.path.getsize(path), "bytes")


if __name__ == "__main__":
    main()
