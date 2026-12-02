#!/usr/bin/env python3
"""
smsenc.py - Reference implementation of the SMSENC1 envelope format.
Identical crypto to the Android apps (forwarder + reader), for desktop use:

    python3 smsenc.py encrypt  --passphrase "my secret phrase"  "From: +123\n\nHello"
    python3 smsenc.py decrypt  --passphrase "my secret phrase"  "SMSENC1:...."
    echo "secret text" | python3 smsenc.py encrypt --passphrase "my secret phrase"

Format SMSENC1:
    wire text   = "SMSENC1:" + Base64( version || salt || iv || ciphertext+tag )
    version     = 1 byte  (0x01)
    salt        = 16 bytes, random per message
    iv / nonce  = 12 bytes, random per message
    key         = PBKDF2-HMAC-SHA256(passphrase UTF-8, salt, 210_000 iterations, 32 bytes)
    cipher      = AES-256-GCM, 128-bit tag, AAD = b"SMSENC1"

Requires: pip install cryptography
"""
import argparse
import base64
import os
import re
import sys

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.pbkdf2 import PBKDF2HMAC

PREFIX = "SMSENC1:"
VERSION = 0x01
SALT_LEN = 16
IV_LEN = 12
ITERATIONS = 210_000
AAD = b"SMSENC1"


def derive_key(passphrase: str, salt: bytes) -> bytes:
    kdf = PBKDF2HMAC(algorithm=hashes.SHA256(), length=32, salt=salt, iterations=ITERATIONS)
    return kdf.derive(passphrase.encode("utf-8"))


def encrypt(passphrase: str, plaintext: str, salt: bytes = None, iv: bytes = None) -> str:
    salt = salt or os.urandom(SALT_LEN)
    iv = iv or os.urandom(IV_LEN)
    key = derive_key(passphrase, salt)
    ct = AESGCM(key).encrypt(iv, plaintext.encode("utf-8"), AAD)
    blob = bytes([VERSION]) + salt + iv + ct
    return PREFIX + base64.b64encode(blob).decode("ascii")


def extract_envelope(text: str) -> str:
    m = re.search(r"SMSENC1:([A-Za-z0-9+/=]+)", text)
    if not m:
        raise ValueError("No SMSENC1 envelope found in text")
    return m.group(0) if False else PREFIX + m.group(1)


def decrypt(passphrase: str, wire: str) -> str:
    envelope = extract_envelope(wire)
    blob = base64.b64decode(envelope[len(PREFIX):])
    if len(blob) < 1 + SALT_LEN + IV_LEN + 16 or blob[0] != VERSION:
        raise ValueError("Invalid SMSENC1 envelope")
    salt = blob[1:1 + SALT_LEN]
    iv = blob[1 + SALT_LEN:1 + SALT_LEN + IV_LEN]
    ct = blob[1 + SALT_LEN + IV_LEN:]
    key = derive_key(passphrase, salt)
    try:
        return AESGCM(key).decrypt(iv, ct, AAD).decode("utf-8")
    except InvalidTag:
        raise ValueError("Decryption failed: wrong passphrase or corrupted message")


def main():
    ap = argparse.ArgumentParser(description="Encrypt/decrypt SMSENC1 messages")
    ap.add_argument("mode", choices=["encrypt", "decrypt"])
    ap.add_argument("--passphrase", required=True)
    ap.add_argument("text", nargs="?", help="Text to process (reads stdin if omitted)")
    # parse_intermixed_args: allow the text after --passphrase, e.g.
    #   smsenc.py decrypt --passphrase "secret" "SMSENC1:..."
    args = ap.parse_intermixed_args()
    text = args.text if args.text is not None else sys.stdin.read().rstrip("\n")
    try:
        out = encrypt(args.passphrase, text) if args.mode == "encrypt" else decrypt(args.passphrase, text)
    except ValueError as e:
        print(f"Error: {e}", file=sys.stderr)
        sys.exit(1)
    print(out)


if __name__ == "__main__":
    main()
