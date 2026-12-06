from __future__ import annotations

import base64
import json
import time
from dataclasses import dataclass
from datetime import date
from pathlib import Path

import requests
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding

from release_build import PACKAGE_NAME, PLAY_KEY

PUBLISHER_SCOPE = "https://www.googleapis.com/auth/androidpublisher"
REPORTING_SCOPE = "https://www.googleapis.com/auth/playdeveloperreporting"
PUBLISHER = f"https://androidpublisher.googleapis.com/androidpublisher/v3/applications/{PACKAGE_NAME}"
PUBLISHER_UPLOAD = f"https://androidpublisher.googleapis.com/upload/androidpublisher/v3/applications/{PACKAGE_NAME}"
REPORTING = f"https://playdeveloperreporting.googleapis.com/v1beta1/apps/{PACKAGE_NAME}"
TIMEOUT_SECONDS = 60
UPLOAD_TIMEOUT_SECONDS = 600


class PlayError(RuntimeError):
    pass


def base64url(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def signed_assertion(key: dict, scopes: list[str], now: int) -> str:
    header = {"alg": "RS256", "typ": "JWT", "kid": key["private_key_id"]}
    claims = {"iss": key["client_email"], "scope": " ".join(scopes), "aud": key["token_uri"],
              "iat": now, "exp": now + 3600}
    signing_input = f"{base64url(json.dumps(header).encode())}.{base64url(json.dumps(claims).encode())}"
    private_key = serialization.load_pem_private_key(key["private_key"].encode(), password=None)
    signature = private_key.sign(signing_input.encode(), padding.PKCS1v15(), hashes.SHA256())
    return f"{signing_input}.{base64url(signature)}"


def parse_key(data: bytes) -> dict:
    try:
        key = json.loads(data)
    except ValueError as error:
        raise PlayError("the Play key is not JSON") from error
    missing = [field for field in ("client_email", "private_key", "private_key_id", "token_uri") if field not in key]
    if not isinstance(key, dict) or key.get("type") != "service_account" or missing:
        raise PlayError("the Play key is not a Google service account key")
    return key


def load_key(path: Path) -> dict:
    import play_secret
    try:
        return parse_key(play_secret.unlock(path.expanduser()))
    except play_secret.SecretError as error:
        raise PlayError(str(error)) from error


def protect_key(plain_path: Path, encrypted_path: Path = PLAY_KEY) -> Path:
    import play_secret
    target = encrypted_path.expanduser()
    try:
        play_secret.protect(plain_path.expanduser(), target, parse_key)
    except play_secret.SecretError as error:
        raise PlayError(str(error)) from error
    return target


def failure(response: requests.Response, action: str) -> PlayError:
    return PlayError(f"{action} failed with HTTP {response.status_code}: {error_message(response)[:500]}")


def error_message(response: requests.Response) -> str:
    try:
        body = response.json()
    except ValueError:
        return response.text.strip()
    error = body.get("error") if isinstance(body, dict) else None
    if isinstance(error, dict) and isinstance(error.get("message"), str):
        return error["message"].strip()
    if isinstance(error, str):
        description = body.get("error_description")
        return f"{error}: {description}" if isinstance(description, str) else error
    return response.text.strip()


@dataclass
class Session:
    key: dict
    scopes: list[str]
    token: str | None = None
    expires: float = 0.0

    @property
    def account(self) -> str:
        return self.key["client_email"]

    def headers(self) -> dict:
        if self.token is None or time.time() > self.expires - 60:
            now = int(time.time())
            response = requests.post(self.key["token_uri"], timeout=TIMEOUT_SECONDS, data={
                "grant_type": "urn:ietf:params:oauth:grant-type:jwt-bearer",
                "assertion": signed_assertion(self.key, self.scopes, now),
            })
            if response.status_code != 200:
                raise failure(response, f"signing in as {self.account}")
            body = response.json()
            self.token = body["access_token"]
            self.expires = now + int(body.get("expires_in", 3600))
        return {"Authorization": f"Bearer {self.token}"}

    def call(self, method: str, url: str, action: str, **arguments) -> dict:
        response = requests.request(method, url, headers=self.headers(),
                                    timeout=arguments.pop("timeout", TIMEOUT_SECONDS), **arguments)
        if response.status_code >= 300:
            raise failure(response, action)
        return response.json() if response.content else {}


def session(key_path: Path) -> Session:
    return Session(load_key(key_path), [PUBLISHER_SCOPE, REPORTING_SCOPE])


class Edit:
    def __init__(self, play: Session):
        self.play = play
        self.id = play.call("POST", f"{PUBLISHER}/edits", "opening a Play edit")["id"]
        self.open = True

    def url(self, path: str = "") -> str:
        return f"{PUBLISHER}/edits/{self.id}{path}"

    def upload_url(self, path: str) -> str:
        return f"{PUBLISHER_UPLOAD}/edits/{self.id}{path}?uploadType=media"

    def get(self, path: str, action: str) -> dict:
        return self.play.call("GET", self.url(path), action)

    def tracks(self) -> list[dict]:
        return self.get("/tracks", "reading the Play tracks").get("tracks", [])

    def track(self, name: str) -> dict:
        return self.get(f"/tracks/{name}", f"reading the Play {name} track")

    def apks(self) -> list[dict]:
        return self.get("/apks", "listing the Play APKs").get("apks", [])

    def bundles(self) -> list[dict]:
        return self.get("/bundles", "listing the Play bundles").get("bundles", [])

    def listings(self) -> list[dict]:
        return self.get("/listings", "reading the Play store listings").get("listings", [])

    def upload_bundle(self, path: Path) -> dict:
        with path.open("rb") as stream:
            return self._upload("/bundles", stream, "application/octet-stream", f"uploading {path.name} to Play")

    def listing(self, language: str) -> dict | None:
        response = requests.get(self.url(f"/listings/{language}"), headers=self.play.headers(), timeout=TIMEOUT_SECONDS)
        if response.status_code == 404:
            return None
        if response.status_code >= 300:
            raise failure(response, f"reading the {language} store listing")
        return response.json()

    def images(self, language: str, kind: str) -> list[dict]:
        return self.get(f"/listings/{language}/{kind}", f"reading the {language} {kind}").get("images", [])

    def replace_images(self, language: str, kind: str, paths: list[Path]) -> None:
        self.play.call("DELETE", self.url(f"/listings/{language}/{kind}"), f"removing the {language} {kind}")
        for path in paths:
            content_type = "image/png" if path.suffix.lower() == ".png" else "image/jpeg"
            with path.open("rb") as stream:
                self._upload(f"/listings/{language}/{kind}", stream, content_type,
                             f"uploading {path.name} to the {language} {kind}")

    def set_listing(self, language: str, title: str, short: str, full: str) -> None:
        self.play.call("PUT", self.url(f"/listings/{language}"), f"updating the {language} store listing",
                       json={"language": language, "title": title, "shortDescription": short,
                             "fullDescription": full})

    def _upload(self, path: str, stream, content_type: str, action: str) -> dict:
        headers = {**self.play.headers(), "Content-Type": content_type}
        response = requests.post(self.upload_url(path), headers=headers, data=stream, timeout=UPLOAD_TIMEOUT_SECONDS)
        if response.status_code >= 300:
            raise failure(response, action)
        return response.json() if response.content else {}

    def set_track(self, name: str, releases: list[dict]) -> dict:
        return self.play.call("PUT", self.url(f"/tracks/{name}"), f"updating the Play {name} track",
                              json={"track": name, "releases": releases})

    def commit(self) -> None:
        self.play.call("POST", self.url(":commit"), "committing the Play edit")
        self.open = False

    def abandon(self) -> None:
        if self.open:
            try:
                self.play.call("DELETE", self.url(), "discarding the Play edit")
            finally:
                self.open = False

    def __enter__(self) -> Edit:
        return self

    def __exit__(self, *exception) -> None:
        self.abandon()


def release_name(name: str, code: int) -> str:
    return f"MJ Gallery v{name} ({code})"


def release_body(name: str, codes: list[int], notes: dict[str, str], fraction: float | None,
                 draft: bool = False) -> dict:
    release = {"name": name, "versionCodes": [str(code) for code in sorted(codes)],
               "releaseNotes": [{"language": language, "text": text.strip()}
                                for language, text in sorted(notes.items())]}
    if draft:
        release["status"] = "draft"
    elif fraction is None or fraction >= 1:
        release["status"] = "completed"
    elif 0 < fraction < 1:
        release["status"] = "inProgress"
        release["userFraction"] = fraction
    else:
        raise ValueError(f"the rollout fraction {fraction} is not between 0 and 1")
    return release


def version_release(track: dict, name: str, code: int) -> dict | None:
    return next((release for release in track.get("releases", [])
                 if str(code) in release.get("versionCodes", []) or release.get("name") == name), None)


REPLACED_BY = {
    "draft": ("draft",),
    "inProgress": ("inProgress", "halted"),
    "halted": ("inProgress", "halted"),
    "completed": ("inProgress", "halted", "completed"),
}


def track_releases(track: dict, release: dict) -> list[dict]:
    replaced = REPLACED_BY[release["status"]]
    codes = set(release.get("versionCodes", []))
    others = [other for other in track.get("releases", [])
              if not codes & set(other.get("versionCodes", [])) and other.get("status") not in replaced]
    return others + [release]


def describe_track(track: dict) -> list[str]:
    lines = []
    for release in track.get("releases", []):
        fraction = release.get("userFraction")
        share = f" at {fraction:.0%}" if fraction is not None else ""
        lines.append(f"{track['track']}: {release.get('name', 'unnamed')} {release.get('status')}{share}, "
                     f"version codes {', '.join(release.get('versionCodes', [])) or 'none'}")
    return lines or [f"{track['track']}: no releases"]


def reporting_freshness(play: Session, metric_set: str) -> dict:
    return play.call("GET", f"{REPORTING}/{metric_set}", f"reading Play vitals {metric_set}")


def daily_end(freshness: dict) -> date | None:
    entries = freshness.get("freshnessInfo", {}).get("freshnesses", [])
    daily = next((item for item in entries if item.get("aggregationPeriod") == "DAILY"), None)
    end = (daily or {}).get("latestEndTime") or {}
    try:
        return date(int(end["year"]), int(end["month"]), int(end["day"]))
    except (KeyError, TypeError, ValueError):
        return None


def describe_freshness(metric_set: str, freshness: dict) -> str:
    end = daily_end(freshness)
    if end is not None:
        return f"Vitals {metric_set}: daily data for the days before {end.isoformat()}"
    periods = [item.get("aggregationPeriod") for item in freshness.get("freshnessInfo", {}).get("freshnesses", [])]
    return f"Vitals {metric_set}: no daily data, Play returned periods {periods or 'none'}"


def probe(play: Session) -> list[str]:
    lines = [f"Signed in as {play.account}"]
    with Edit(play) as edit:
        for track in edit.tracks():
            lines += describe_track(track)
            for release in track.get("releases", []):
                languages = sorted(note["language"] for note in release.get("releaseNotes", []))
                if languages:
                    lines.append(f"  release notes in {len(languages)} languages: {', '.join(languages)}")
        apks = edit.apks()
        bundles = edit.bundles()
        latest_apk = max((int(apk["versionCode"]) for apk in apks), default=None)
        latest_bundle = max((int(bundle["versionCode"]) for bundle in bundles), default=None)
        lines.append(f"Uploaded APKs: {len(apks)}, latest version code {latest_apk}")
        lines.append(f"Uploaded bundles: {len(bundles)}, latest version code {latest_bundle}")
        lines.append("Store listing languages: " + ", ".join(sorted(listing["language"] for listing in edit.listings())))
    for metric_set in ("crashRateMetricSet", "anrRateMetricSet"):
        lines.append(describe_freshness(metric_set, reporting_freshness(play, metric_set)))
    return lines
