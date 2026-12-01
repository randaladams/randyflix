#!/bin/sh
# Sets up RandyFlix's weekly jobs on the Pi:
#   Sundays 3:00 AM  IMDb info for the library (imdb_update.py -> imdb.json)
#   Sundays 4:30 AM  channel guide check (check_catalog.py)
# Run it once, as the user that owns the RandyFlix folder:
#     sh /path/to/_randyflix/tools/install.sh
# Running it again just replaces the schedule. To remove both:
#     sh /path/to/_randyflix/tools/install.sh --remove
set -e
DIR="$(cd "$(dirname "$0")" && pwd)"
TAG="# randyflix-catalog-check"
TAG2="# randyflix-imdb-update"

if ! command -v python3 >/dev/null 2>&1; then
    echo "python3 is needed: sudo apt install python3"
    exit 1
fi

# Everything except our old lines, then (unless removing) the new ones.
CURRENT="$(crontab -l 2>/dev/null | grep -v "$TAG" | grep -v "$TAG2" || true)"
if [ "$1" = "--remove" ]; then
    printf '%s\n' "$CURRENT" | grep -v '^$' | crontab - || crontab -r
    echo "Weekly RandyFlix jobs removed."
    exit 0
fi
LINE="30 4 * * 0 python3 \"$DIR/check_catalog.py\" >> \"$DIR/check_catalog.log\" 2>&1 $TAG"
LINE2="0 3 * * 0 python3 \"$DIR/imdb_update.py\" >> \"$DIR/imdb_update.log\" 2>&1 $TAG2"
{ printf '%s\n' "$CURRENT" | grep -v '^$' || true; echo "$LINE2"; echo "$LINE"; } | crontab -

echo "Scheduled, Sundays:"
echo "  3:00 AM  IMDb info      -> $(dirname "$DIR")/imdb.json   (log: $DIR/imdb_update.log)"
echo "  4:30 AM  channel check  -> $(dirname "$DIR")/catalog-report.txt   (log: $DIR/check_catalog.log)"
echo
echo "To make the IMDb info now (downloads about 1.3 GB, takes a while):"
echo "  python3 \"$DIR/imdb_update.py\""
