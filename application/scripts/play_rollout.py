from __future__ import annotations

from dataclasses import dataclass
from datetime import date, datetime, timedelta, timezone
from pathlib import Path
from zoneinfo import ZoneInfo

import play_api as play
from play_publish import previous_version, rollout_start
from release_build import Version, tagged_version

FULL_ROLLOUT_AFTER = timedelta(days=3)
CRASH_RATE_LIMIT = 0.0109
ANR_RATE_LIMIT = 0.0047
WORSE_THAN_PREVIOUS = 2.0
WORSE_MARGIN = 0.001
VITALS_TIME_ZONE = "America/Los_Angeles"


@dataclass(frozen=True)
class Rate:
    rate: float | None
    users: int


@dataclass(frozen=True)
class Decision:
    promote: bool
    reasons: list[str]


def vitals_day(moment: datetime) -> date:
    return moment.astimezone(ZoneInfo(VITALS_TIME_ZONE)).date()


def day(value: date) -> dict:
    return {"year": value.year, "month": value.month, "day": value.day, "timeZone": {"id": VITALS_TIME_ZONE}}


def latest_daily_end(session: play.Session, metric_set: str) -> date:
    freshness = play.reporting_freshness(session, metric_set)
    end = play.daily_end(freshness)
    if end is None:
        raise ValueError(play.describe_freshness(metric_set, freshness))
    return end


def weighted_rates(rows: list[dict], metric: str) -> dict[int, Rate]:
    totals: dict[int, list[float]] = {}
    for row in rows:
        code = row_code(row)
        values = {item["metric"]: float(item.get("decimalValue", {}).get("value", "nan"))
                  for item in row.get("metrics", [])}
        users = values.get("distinctUsers", 0.0)
        rate = values.get(metric)
        if code is None or rate is None or rate != rate or users <= 0:
            continue
        total = totals.setdefault(code, [0.0, 0.0])
        total[0] += rate * users
        total[1] += users
    return {code: Rate(weighted / users if users else None, int(users)) for code, (weighted, users) in totals.items()}


def row_code(row: dict) -> int | None:
    return next((dimension_code(item) for item in row.get("dimensions", [])
                 if item.get("dimension") == "versionCode"), None)


def measured_days(rows: list[dict], codes: set[int]) -> int:
    days = set()
    for row in rows:
        users = next((item.get("decimalValue", {}).get("value") for item in row.get("metrics", [])
                      if item.get("metric") == "distinctUsers"), None)
        start = row.get("startTime", {})
        if row_code(row) in codes and float(users or 0) > 0:
            days.add((start.get("year"), start.get("month"), start.get("day")))
    return len(days)


def dimension_code(item: dict) -> int | None:
    value = item.get("int64Value", item.get("stringValue"))
    try:
        return int(value)
    except (TypeError, ValueError):
        return None


def combined(rates: dict[int, Rate], codes: set[int]) -> Rate:
    chosen = [rates[code] for code in codes if code in rates and rates[code].rate is not None]
    users = sum(rate.users for rate in chosen)
    if not users:
        return Rate(None, 0)
    return Rate(sum(rate.rate * rate.users for rate in chosen) / users, users)


def query(session: play.Session, metric_set: str, metric: str, start: date, end: date) -> list[dict]:
    body = {"timelineSpec": {"aggregationPeriod": "DAILY", "startTime": day(start), "endTime": day(end)},
            "dimensions": ["versionCode"], "metrics": [metric, "distinctUsers"], "pageSize": 10000}
    rows = []
    while True:
        response = session.call("POST", f"{play.REPORTING}/{metric_set}:query", f"querying Play vitals {metric}",
                                json=body)
        rows += response.get("rows", [])
        token = response.get("nextPageToken")
        if not token:
            return rows
        body["pageToken"] = token


def decide(name: str, new: Rate, previous: Rate, limit: float) -> list[str]:
    if new.rate is None:
        return [f"no {name} data for the new version yet"]
    reasons = []
    if new.rate >= limit:
        reasons.append(f"{name} {new.rate:.2%} over {new.users} users is at or above Play's {limit:.2%} limit")
    if previous.rate is not None and new.rate > previous.rate * WORSE_THAN_PREVIOUS \
            and new.rate - previous.rate > WORSE_MARGIN:
        reasons.append(f"{name} {new.rate:.2%} is more than {WORSE_THAN_PREVIOUS:g} times the previous "
                       f"version's {previous.rate:.2%}")
    return reasons


def evaluate(version: Version, previous: Version | None, session: play.Session,
             now: datetime) -> tuple[Decision, list[str]]:
    started = rollout_start(version)
    lines = [f"Rollout of {version.name} started {started:%Y-%m-%d %H:%M} UTC"]
    reasons = []
    if now - started < FULL_ROLLOUT_AFTER:
        reasons.append(f"only {(now - started).days} of {FULL_ROLLOUT_AFTER.days} days have passed")
    new_codes = {version.code}
    previous_codes = {previous.code} if previous else set()
    for metric_set, metric, limit, name in (
            ("crashRateMetricSet", "userPerceivedCrashRate", CRASH_RATE_LIMIT, "user perceived crash rate"),
            ("anrRateMetricSet", "userPerceivedAnrRate", ANR_RATE_LIMIT, "user perceived ANR rate")):
        end = latest_daily_end(session, metric_set)
        start = vitals_day(started) + timedelta(days=1)
        if (end - start).days < 1:
            reasons.append(f"Play vitals has no {name} data for a full day since the rollout started")
            continue
        rows = query(session, metric_set, metric, start, end)
        measured = measured_days(rows, new_codes)
        if measured < FULL_ROLLOUT_AFTER.days:
            reasons.append(f"Play vitals has {measured} of {FULL_ROLLOUT_AFTER.days} full days of {name} data "
                           f"from users of the new version")
        rates = weighted_rates(rows, metric)
        new, previous = combined(rates, new_codes), combined(rates, previous_codes)
        lines.append(f"{name} {start} to {end}: new {shown(new)}, previous {shown(previous)}")
        reasons += decide(name, new, previous, limit)
    return Decision(promote=not reasons, reasons=reasons), lines


def production_release(edit: play.Edit, version: Version) -> tuple[dict, dict | None]:
    track = edit.track("production")
    release = play.version_release(track, play.release_name(version.name, version.code), version.code)
    if release is not None and release.get("versionCodes") != [str(version.code)]:
        raise ValueError(f"Play production has {release.get('name')} with version codes "
                         f"{release.get('versionCodes')}, not only {version.code}, sort it out in Play Console")
    return track, release


def shown(rate: Rate) -> str:
    return "no data" if rate.rate is None else f"{rate.rate:.3%} over {rate.users} users"


def rollout(tag: str, key_path: Path, apply: bool, now: datetime | None = None) -> tuple[bool, list[str]]:
    version = tagged_version(tag)
    session = play.session(key_path)
    with play.Edit(session) as edit:
        track, release = production_release(edit, version)
        if release is None:
            raise ValueError(f"Play production has no {version.name} release, run just release-play first")
        if release.get("status") == "completed":
            return True, [f"Play production already serves {version.name} to everyone"]
        if release.get("status") == "halted":
            return False, [f"the {version.name} rollout is halted, it is resumed only by hand"]
        if release.get("status") != "inProgress":
            return False, [f"the {version.name} release is {release.get('status')}, not rolling out"]
        decision, lines = evaluate(version, previous_version(tag), session, now or datetime.now(timezone.utc))
        if not decision.promote:
            return False, lines + [f"holding at {release.get('userFraction', 0):.0%}: {reason}"
                                   for reason in decision.reasons]
        if not apply:
            return True, lines + ["ready for 100%, run with --apply to roll out to everyone"]
        completed = {key: value for key, value in release.items() if key != "userFraction"}
        completed["status"] = "completed"
        edit.set_track("production", play.track_releases(track, completed))
        edit.commit()
    return True, lines + [f"Play production now serves {version.name} to everyone"]


def halt(tag: str, key_path: Path) -> list[str]:
    version = tagged_version(tag)
    session = play.session(key_path)
    with play.Edit(session) as edit:
        track, release = production_release(edit, version)
        if release is None or release.get("status") != "inProgress":
            raise ValueError(f"Play production has no {version.name} rollout in progress to halt")
        edit.set_track("production", play.track_releases(track, {**release, "status": "halted"}))
        edit.commit()
    return [f"halted the {version.name} rollout at {release.get('userFraction', 0):.0%}"]
