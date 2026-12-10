#!/usr/bin/env bash
# Clear retired-period cleaning and schedule data before housekeeping returns.
# Usage: MONGODB_URI=... scripts/housekeeping-return-cleanup.sh --cutoff YYYY-MM-DD [--dry-run]
set -euo pipefail

usage() {
  echo "Usage: MONGODB_URI=... $0 --cutoff YYYY-MM-DD [--dry-run]" >&2
  exit 2
}

DRY=0
CUTOFF=""
while [ "$#" -gt 0 ]; do
  case "$1" in
    --cutoff)
      [ "$#" -ge 2 ] && [ -z "$CUTOFF" ] && [[ "$2" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}$ ]] || usage
      CUTOFF="$2"
      shift 2
      ;;
    --dry-run)
      DRY=1
      shift
      ;;
    *) usage ;;
  esac
done
[ -n "$CUTOFF" ] || usage

if [ -z "${MONGODB_URI:-}" ]; then
  echo "MONGODB_URI is not set" >&2
  exit 2
fi

echo "Back up cleaning_list, schedule_days, schedule_ticks and schedule_reminders before running cleanup without --dry-run."
DRY_RUN="$DRY" HOUSEKEEPING_CUTOFF="$CUTOFF" TZ=Asia/Kolkata mongosh "$MONGODB_URI" --quiet --eval '
const cutoff = process.env.HOUSEKEEPING_CUTOFF;
const localMidnight = new Date(cutoff + "T00:00:00");
const calendarDate = new Date(cutoff + "T00:00:00Z");
if (!Number.isFinite(calendarDate.getTime()) || calendarDate.toISOString().slice(0, 10) !== cutoff) {
  throw new Error("Invalid --cutoff date: use a valid yyyy-MM-dd");
}

const dry = process.env.DRY_RUN === "1";
const filters = {
  cleaning_list: { addedAt: { $lt: localMidnight.getTime() } },
  schedule_days: { date: { $lt: cutoff } },
  schedule_ticks: { date: { $lt: cutoff } },
  schedule_reminders: { date: { $lt: cutoff } },
};

for (const [name, filter] of Object.entries(filters)) {
  const count = db.getCollection(name).countDocuments(filter);
  print(name + (dry ? ": would delete " : ": matched ") + count);
}
if (!dry) {
  for (const [name, filter] of Object.entries(filters)) {
    const result = db.getCollection(name).deleteMany(filter);
    print(name + ": deleted " + result.deletedCount);
  }
}
'
