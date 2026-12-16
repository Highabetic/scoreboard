#!/usr/bin/env python3
"""Downloads every NFL and MLB team's name, colors and logo from ESPN into the app's assets.

Run from the project folder before building:  python3 scripts/fetch_team_assets.py

The logos are trademarks, so the downloaded files are gitignored and never committed.
"""
import io
import json
import os
import sys
import urllib.request

from PIL import Image  # Pillow: pip install pillow

LOGO_SIZE = 512

LEAGUES = {
    "nfl": "https://site.api.espn.com/apis/site/v2/sports/football/nfl/teams",
    "mlb": "https://site.api.espn.com/apis/site/v2/sports/baseball/mlb/teams",
}
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSETS = os.path.join(ROOT, "app", "src", "main", "assets")


def get(url):
    req = urllib.request.Request(url, headers={"User-Agent": "scoreboard-build"})
    with urllib.request.urlopen(req, timeout=30) as r:
        return r.read()


def pick_logo(logos):
    # Prefer ESPN's versions made for black backgrounds, then the normal full logo.
    for wanted in (["primary_logo_on_black_color"], ["full", "dark"], ["full", "default"], ["default"]):
        for logo in logos:
            if all(r in logo.get("rel", []) for r in wanted) and "scoreboard" not in logo.get("rel", []):
                return logo["href"]
    return logos[0]["href"] if logos else None


def main():
    for league, url in LEAGUES.items():
        data = json.loads(get(url))
        teams = data["sports"][0]["leagues"][0]["teams"]
        logo_dir = os.path.join(ASSETS, "logos", league)
        os.makedirs(logo_dir, exist_ok=True)
        out = []
        for entry in teams:
            t = entry["team"]
            abbr = t["abbreviation"].lower()
            logo_file = None
            href = pick_logo(t.get("logos", []))
            if href:
                try:
                    # ESPN's files can be 4096px; shrink them so the phone can load them quickly.
                    img = Image.open(io.BytesIO(get(href))).convert("RGBA")
                    img = img.crop(img.getbbox() or (0, 0, img.width, img.height))
                    img.thumbnail((LOGO_SIZE, LOGO_SIZE), Image.LANCZOS)
                    img.save(os.path.join(logo_dir, abbr + ".png"), optimize=True)
                    logo_file = "logos/%s/%s.png" % (league, abbr)
                except Exception as e:  # noqa: BLE001 - a missing logo falls back to the abbreviation
                    print("  no logo for %s: %s" % (t["displayName"], e), file=sys.stderr)
            out.append({
                "fullName": t["displayName"],
                "abbr": t["abbreviation"],
                "nickname": t.get("shortDisplayName") or t.get("name"),
                "color": "#" + t.get("color", "555555"),
                "altColor": "#" + t.get("alternateColor", "999999"),
                "logo": logo_file,
            })
        os.makedirs(os.path.join(ASSETS, "teams"), exist_ok=True)
        with open(os.path.join(ASSETS, "teams", league + ".json"), "w") as f:
            json.dump(out, f, indent=1)
        print("%s: %d teams" % (league, len(out)))


if __name__ == "__main__":
    main()
