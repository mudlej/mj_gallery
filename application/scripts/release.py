#!/usr/bin/env python3
from __future__ import annotations

import argparse
import sys
from pathlib import Path

from release_build import DEFAULT_LOCALE, METADATA, PLAY_KEY, PLAY_TRACKS, REPOSITORY_ROOT


def shown(path: Path) -> str:
    try:
        return str(path.relative_to(REPOSITORY_ROOT))
    except ValueError:
        return str(path)


def command_bump(options: argparse.Namespace) -> int:
    import play_publish
    version, changed = play_publish.bump(options.version)
    print(f"Version {version.name}, code {version.code}. Changed: {', '.join(shown(path) for path in changed)}")
    print(f"Write the store notes in {shown(METADATA / DEFAULT_LOCALE / 'changelogs' / f'{version.code}.txt')} "
          f"and each language's, then run just store-notes")
    return 0


def command_play_publish(options: argparse.Namespace) -> int:
    import play_publish
    if not 0 < options.fraction <= 1:
        print("release.py: --fraction must be above 0 and at most 1", file=sys.stderr)
        return 2
    for line in play_publish.publish(options.tag, options.track, options.fraction, options.draft, options.play_key):
        print(line)
    return 0


def command_listing(options: argparse.Namespace) -> int:
    import play_api
    import store_listing
    problems = store_listing.listing_problems()
    if problems:
        raise ValueError("the store listing is not ready:\n  " + "\n  ".join(problems))
    session = play_api.session(options.play_key)
    session.headers()
    with play_api.Edit(session) as edit:
        done = store_listing.update_listings(edit, apply=options.apply)
        if done and options.apply:
            edit.commit()
    for line in done or ["the Play store listing already matches fastlane/metadata"]:
        print(line)
    if done and not options.apply:
        print("dry run, nothing changed on Play; run again with --apply")
    return 0


def command_rollout(options: argparse.Namespace) -> int:
    import play_rollout
    if options.halt:
        ready, lines = True, play_rollout.halt(options.tag, options.play_key)
    else:
        ready, lines = play_rollout.rollout(options.tag, options.play_key, options.apply)
    for line in lines:
        print(line)
    return 0 if ready else 1


def command_status(options: argparse.Namespace) -> int:
    import play_publish
    import release_status
    from release_build import tagged_version
    version = tagged_version(play_publish.latest_tag())
    channels = release_status.status(version, options.play_key if options.play else None)
    width = max(len(channel.name) for channel in channels)
    print(f"Latest tag: v{version.name}, code {version.code}")
    for channel in channels:
        mark = "    " if not channel.checked else "ok  " if channel.version == version.name else "old "
        print(f"{mark}{channel.name.ljust(width)}  {channel.version or 'unknown'}  {channel.detail}")
    return 0 if release_status.all_current(channels, version.name) else 1


def command_play_probe(options: argparse.Namespace) -> int:
    import play_api
    for line in play_api.probe(play_api.session(options.play_key)):
        print(line)
    return 0


def command_play_key_protect(options: argparse.Namespace) -> int:
    import play_api
    target = play_api.protect_key(options.key, options.play_key)
    print(f"Encrypted the Play key into {target} and deleted {options.key.expanduser()}")
    return 0


def add_play_key(command: argparse.ArgumentParser) -> None:
    command.add_argument("--play-key", type=Path, default=PLAY_KEY, metavar="PATH",
                         help=f"encrypted Play service account key, default {PLAY_KEY} (shared with MJ PDF); its "
                              f"passphrase is asked for on the terminal")


def parser() -> argparse.ArgumentParser:
    result = argparse.ArgumentParser(
        prog="release.py", description="MJ Gallery release steps for Play and the stores.",
        epilog="Exit status: 0 on success, 1 when a step or check fails or is holding, 2 usage.")
    commands = result.add_subparsers(dest="command", required=True, metavar="COMMAND")

    bump = commands.add_parser("bump", help="set the new versionName and the next versionCode (+10) and create the "
                                            f"empty {DEFAULT_LOCALE} store notes, on a clean working tree")
    bump.add_argument("version", help="new version, such as 1.2.0")
    bump.set_defaults(handler=command_bump)

    publish = commands.add_parser(
        "play-publish", help="after just publish-release: upload the tag's signed bundle from signed/ to a Play "
                             "track with the tag's store notes; production starts a staged rollout; a second run "
                             "resumes")
    publish.add_argument("tag", help="release tag, such as v1.1.0")
    publish.add_argument("--track", choices=PLAY_TRACKS, default="production")
    publish.add_argument("--fraction", type=float, default=0.2, metavar="SHARE",
                         help="share of production users the rollout starts with, default 0.2")
    publish.add_argument("--draft", action="store_true",
                         help="create a draft release to roll out in Play Console, as Play requires while the app "
                              "has never been published")
    add_play_key(publish)
    publish.set_defaults(handler=command_play_publish)

    listing = commands.add_parser("listing", help="update the Play store texts, phone screenshots and feature graphic "
                                                  "of every language from fastlane/metadata; a dry run without "
                                                  "--apply")
    listing.add_argument("--apply", action="store_true", help="commit the changes to Play")
    add_play_key(listing)
    listing.set_defaults(handler=command_listing)

    rollout = commands.add_parser(
        "rollout", help="read Play vitals for the tag's production rollout; exit 0 when 3 days have passed and its "
                        "crash and ANR rates are under Play's limits and at most twice the previous version's "
                        "(rises under 0.1 percentage points pass), 1 while holding")
    rollout.add_argument("tag", help="release tag, such as v1.1.0")
    action = rollout.add_mutually_exclusive_group()
    action.add_argument("--apply", action="store_true", help="when ready, roll out to everyone")
    action.add_argument("--halt", action="store_true", help="halt the rollout in progress")
    add_play_key(rollout)
    rollout.set_defaults(handler=command_rollout)

    status = commands.add_parser("status", help="show the version on the GitHub release, F-Droid, IzzyOnDroid and "
                                                "each Play track; exit 0 only when all serve the latest tag")
    status.add_argument("--play", action="store_true", help="also read Play, which asks for the key passphrase")
    add_play_key(status)
    status.set_defaults(handler=command_status)

    probe = commands.add_parser("play-probe", help="sign in to Play and show the tracks, bundles, listing languages "
                                                   "and vitals data, changing nothing")
    add_play_key(probe)
    probe.set_defaults(handler=command_play_probe)

    protect = commands.add_parser("play-key-protect", help="encrypt a downloaded Play service account key with a "
                                                           "passphrase, then delete the plain file")
    protect.add_argument("key", type=Path, metavar="JSON", help="the downloaded service account key")
    add_play_key(protect)
    protect.set_defaults(handler=command_play_key_protect)
    return result


def main(argv: list[str] | None = None) -> int:
    options = parser().parse_args(argv)
    try:
        return options.handler(options)
    except ModuleNotFoundError as error:
        module = (error.name or "unknown").split(".")[0]
        print(f"release.py: the Python module {module} is missing, install python3-{module} in the mj-gallery box",
              file=sys.stderr)
        return 1
    except (RuntimeError, ValueError, OSError) as error:
        print(f"release.py: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
