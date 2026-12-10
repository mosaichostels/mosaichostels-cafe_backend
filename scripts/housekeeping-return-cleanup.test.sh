#!/usr/bin/env bash
# Run: bash scripts/housekeeping-return-cleanup.test.sh
set -euo pipefail

script="$(dirname "$0")/housekeeping-return-cleanup.sh"
stub_dir="$(mktemp -d)"
trap 'rm -rf "$stub_dir"' EXIT
export PATH="$stub_dir:$PATH"
export MONGODB_URI="mongodb://stub/housekeeping"

cat > "$stub_dir/mongosh" <<'STUB'
#!/usr/bin/env node
const assert = require("node:assert/strict");
const [uri, quiet, evalFlag, source] = process.argv.slice(2);
assert.equal(uri, "mongodb://stub/housekeeping");
assert.equal(quiet, "--quiet");
assert.equal(evalFlag, "--eval");

const cutoff = Date.parse("2026-12-01T00:00:00+05:30");
const dates = ["2026-11-30", "2026-12-01", "2026-12-02"];
const fixtures = {
  cleaning_list: [cutoff - 1, cutoff, cutoff + 1].map(addedAt => ({ addedAt })),
  schedule_days: dates.map(date => ({ date })),
  schedule_ticks: dates.map(date => ({ date })),
  schedule_reminders: dates.map(date => ({ date })),
};
const counts = new Set();
const deleted = new Set();
const db = {
  getCollection(name) {
    assert.ok(Object.hasOwn(fixtures, name), name);
    const match = filter => {
      const [field, condition] = Object.entries(filter)[0];
      assert.deepEqual(filter, name === "cleaning_list"
        ? { addedAt: { $lt: cutoff } }
        : { date: { $lt: "2026-12-01" } });
      return doc => doc[field] < condition.$lt;
    };
    return {
      countDocuments(filter) {
        counts.add(name);
        return fixtures[name].filter(match(filter)).length;
      },
      deleteMany(filter) {
        assert.equal(process.env.DRY_RUN, "0");
        assert.equal(counts.size, 4, "count each collection before deleting");
        const matches = match(filter);
        const before = fixtures[name];
        fixtures[name] = before.filter(doc => !matches(doc));
        assert.deepEqual(fixtures[name], before.slice(1));
        deleted.add(name);
        return { deletedCount: before.length - fixtures[name].length };
      }
    };
  }
};

new Function("db", "print", source)(db, console.log);
assert.equal(counts.size, 4);
assert.equal(deleted.size, process.env.DRY_RUN === "1" ? 0 : 4);
STUB
chmod +x "$stub_dir/mongosh"

expect_failure() {
  local message="$1" output
  shift
  if output=$(bash "$script" "$@" 2>&1); then
    echo "Expected failure with arguments: $*" >&2
    exit 1
  fi
  [[ "$output" == *"$message"* ]] || { echo "$output" >&2; exit 1; }
}
expect_failure --cutoff
expect_failure --cutoff --cutoff
expect_failure --cutoff --cutoff 2026-12-1
expect_failure "Invalid --cutoff date" --cutoff 2026-02-30
MONGODB_URI="" expect_failure "MONGODB_URI is not set" --cutoff 2026-12-01

dry=$(bash "$script" --dry-run --cutoff 2026-12-01)
write=$(bash "$script" --cutoff 2026-12-01)
[[ "$dry" == *"Back up"* && "$write" == *"Back up"* ]]
for collection in cleaning_list schedule_days schedule_ticks schedule_reminders; do
  [[ "$dry" == *"$collection: would delete 1"* ]]
  [[ "$write" == *"$collection: matched 1"* && "$write" == *"$collection: deleted 1"* ]]
done
echo "housekeeping cleanup cutoff, dry run and deletion OK"
