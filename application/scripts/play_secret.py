from __future__ import annotations

import base64
import json
import os
from pathlib import Path

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.scrypt import Scrypt

FORMAT = "mj-pdf-secret-1"
SCRYPT_N = 2 ** 17
SCRYPT_R = 8
SCRYPT_P = 1
MINIMUM_PASSPHRASE = 12


class SecretError(RuntimeError):
    pass


def derive(passphrase: str, salt: bytes, n: int, r: int, p: int) -> bytes:
    return Scrypt(salt=salt, length=32, n=n, r=r, p=p).derive(passphrase.encode("utf-8"))


def encode(data: bytes) -> str:
    return base64.b64encode(data).decode("ascii")


def encrypt(plain: bytes, passphrase: str, n: int | None = None) -> bytes:
    n = n or SCRYPT_N
    salt = os.urandom(16)
    nonce = os.urandom(12)
    key = derive(passphrase, salt, n, SCRYPT_R, SCRYPT_P)
    sealed = AESGCM(key).encrypt(nonce, plain, FORMAT.encode("ascii"))
    return json.dumps({"format": FORMAT, "kdf": {"name": "scrypt", "n": n, "r": SCRYPT_R, "p": SCRYPT_P,
                                                 "salt": encode(salt)},
                       "nonce": encode(nonce), "ciphertext": encode(sealed)}, indent=2).encode("ascii")


def decrypt(blob: bytes, passphrase: str) -> bytes:
    try:
        envelope = json.loads(blob)
        if envelope.get("format") != FORMAT:
            raise SecretError("the file is not an encrypted Play key")
        kdf = envelope["kdf"]
        key = derive(passphrase, base64.b64decode(kdf["salt"]), kdf["n"], kdf["r"], kdf["p"])
        return AESGCM(key).decrypt(base64.b64decode(envelope["nonce"]), base64.b64decode(envelope["ciphertext"]),
                                   FORMAT.encode("ascii"))
    except InvalidTag as error:
        raise SecretError("wrong passphrase, or the encrypted file was changed") from error
    except (ValueError, KeyError, TypeError) as error:
        raise SecretError("the file is not an encrypted Play key") from error


def terminal_passphrase(prompt: str) -> str:
    try:
        descriptor = os.open("/dev/tty", os.O_RDWR | os.O_NOCTTY)
    except OSError as error:
        raise SecretError("the passphrase can only be typed in your own terminal, and this process has none") \
            from error
    import termios
    try:
        old = termios.tcgetattr(descriptor)
        new = termios.tcgetattr(descriptor)
        new[3] &= ~termios.ECHO
        typed = bytearray()
        try:
            termios.tcsetattr(descriptor, termios.TCSAFLUSH, new)
            os.write(descriptor, prompt.encode("utf-8"))
            while not typed.endswith(b"\n"):
                chunk = os.read(descriptor, 1024)
                if not chunk:
                    break
                typed += chunk
        finally:
            termios.tcsetattr(descriptor, termios.TCSAFLUSH, old)
            os.write(descriptor, b"\n")
    finally:
        os.close(descriptor)
    if not typed.endswith(b"\n"):
        raise SecretError("no passphrase was typed")
    return typed[:-1].decode("utf-8").rstrip("\r")


def protect(plain_path: Path, encrypted_path: Path, validate) -> None:
    plain = plain_path.read_bytes()
    validate(plain)
    if encrypted_path.exists():
        raise SecretError(f"{encrypted_path} already exists, delete it first to replace the key")
    passphrase = terminal_passphrase("New passphrase for the Play key: ")
    if len(passphrase) < MINIMUM_PASSPHRASE:
        raise SecretError(f"the passphrase must be at least {MINIMUM_PASSPHRASE} characters")
    if terminal_passphrase("Type it again: ") != passphrase:
        raise SecretError("the two passphrases differ")
    blob = encrypt(plain, passphrase)
    if decrypt(blob, passphrase) != plain:
        raise SecretError("the encrypted key does not decrypt back to the original")
    encrypted_path.parent.mkdir(parents=True, exist_ok=True)
    temporary = encrypted_path.with_name(f".{encrypted_path.name}.partial")
    descriptor = os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(descriptor, "wb") as output:
        output.write(blob)
        output.flush()
        os.fsync(output.fileno())
    temporary.replace(encrypted_path)
    directory = os.open(encrypted_path.parent, os.O_RDONLY)
    try:
        os.fsync(directory)
    finally:
        os.close(directory)
    plain_path.unlink()


def unlock(encrypted_path: Path) -> bytes:
    if not encrypted_path.is_file():
        raise SecretError(f"no encrypted Play key at {encrypted_path}, run just play-key-protect first")
    blob = encrypted_path.read_bytes()
    return decrypt(blob, terminal_passphrase(f"Passphrase for the Play key {encrypted_path.name}: "))
