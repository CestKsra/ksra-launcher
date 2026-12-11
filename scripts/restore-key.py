#!/usr/bin/env python3
"""Restore the release signing key from the KSRA_KEYSTORE secret.

The secret is base64 of a JSON document:
    {"jks_b64": "...", "store_pass": "...", "key_pass": "...", "alias": "ksra"}

Writes the keystore to $RUNNER_TEMP and exports the Gradle signing variables
through $GITHUB_ENV. Nothing is printed: no key material, no passwords.
"""
import base64
import json
import os

blob = os.environ["KSRA_KEYSTORE"]
data = json.loads(base64.b64decode(blob))
path = os.path.join(os.environ.get("RUNNER_TEMP", "/tmp"), "ksra.jks")
with open(path, "wb") as fh:
    fh.write(base64.b64decode(data["jks_b64"]))
os.chmod(path, 0o600)

with open(os.environ["GITHUB_ENV"], "a", encoding="utf-8") as fh:
    fh.write("KSRA_KEYSTORE_FILE=%s\n" % path)
    fh.write("KSRA_KEYSTORE_PASS=%s\n" % data["store_pass"])
    fh.write("KSRA_KEY_PASS=%s\n" % data["key_pass"])
    fh.write("KSRA_KEY_ALIAS=%s\n" % data.get("alias", "ksra"))

print("signing key restored")
