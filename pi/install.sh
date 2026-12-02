#!/bin/sh
# Sets up RandyFlix's scheduled jobs on the Pi:
#   Every 6 hours    TV guide schedules (guide_update.py -> guide.json, guide-report.txt)
#   Sundays 3:00 AM  IMDb info for the library (imdb_update.py -> imdb.json)
#   Sundays 4:30 AM  channel guide check (check_catalog.py)
# Run it once, as the user that owns the RandyFlix folder:
#     sh /path/to/_randyflix/tools/install.sh
# Running it again just replaces the schedule. To remove them all:
#     sh /path/to/_randyflix/tools/install.sh --remove
set -e
DIR="$(cd "$(dirname "$0")" && pwd)"
TAG="# randyflix-catalog-check"
TAG2="# randyflix-imdb-update"
TAG3="# randyflix-guide-update"

if ! command -v python3 >/dev/null 2>&1; then
    echo "python3 is needed: sudo apt install python3"
    exit 1
fi

# Everything except our old lines, then (unless removing) the new ones.
CURRENT="$(crontab -l 2>/dev/null | grep -v "$TAG" | grep -v "$TAG2" | grep -v "$TAG3" || true)"
if [ "$1" = "--remove" ]; then
    printf '%s\n' "$CURRENT" | grep -v '^$' | crontab - || crontab -r
    echo "Scheduled RandyFlix jobs removed."
    exit 0
fi
LINE="30 4 * * 0 python3 \"$DIR/check_catalog.py\" >> \"$DIR/check_catalog.log\" 2>&1 $TAG"
LINE2="0 3 * * 0 python3 \"$DIR/imdb_update.py\" >> \"$DIR/imdb_update.log\" 2>&1 $TAG2"
LINE3="15 */6 * * * python3 \"$DIR/guide_update.py\" >> \"$DIR/guide_update.log\" 2>&1 $TAG3"
{ printf '%s\n' "$CURRENT" | grep -v '^$' || true; echo "$LINE3"; echo "$LINE2"; echo "$LINE"; } | crontab -

echo "Scheduled:"
echo "  every 6 hours    TV guide       -> $(dirname "$DIR")/guide.json   (report: guide-report.txt)"
echo "  Sundays 3:00 AM  IMDb info      -> $(dirname "$DIR")/imdb.json"
echo "  Sundays 4:30 AM  channel check  -> $(dirname "$DIR")/catalog-report.txt"
echo
echo "Making the TV guide now (about a minute)..."
python3 "$DIR/guide_update.py" | tail -n 3
