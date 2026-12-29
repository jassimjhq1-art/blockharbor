#!/usr/bin/env python3
"""Write an HTTPS update feed for a signed Block Harbor release."""
import argparse
import hashlib
import json
import re
import subprocess
from pathlib import Path
from urllib.parse import urlsplit

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("apk", type=Path)
parser.add_argument("apk_url")
parser.add_argument("--build-tools", required=True, type=Path)
parser.add_argument("--notes", default="")
parser.add_argument("--out", type=Path, default=Path("update.json"))
args = parser.parse_args()

url = urlsplit(args.apk_url)
if url.scheme != "https" or not url.hostname or url.username is not None or url.fragment:
    parser.error("apk_url must be a public HTTPS URL for this APK")
if len(args.notes) > 4000:
    parser.error("notes must contain at most 4000 characters")
subprocess.run([args.build_tools / "apksigner", "verify", args.apk], check=True)
badging = subprocess.check_output([args.build_tools / "aapt2", "dump", "badging", args.apk], text=True)
package = re.search(r"package: name='com\.blockharbor\.app' versionCode='(\d+)' versionName='([^']+)'", badging)
if not package:
    parser.error("APK is not a Block Harbor release")
version_code, version_name = package.groups()
if len(version_name) > 60:
    parser.error("versionName must contain at most 60 characters")
with args.apk.open("rb") as apk:
    checksum = hashlib.file_digest(apk, "sha256").hexdigest()
feed = {
    "versionCode": int(version_code),
    "versionName": version_name,
    "apkUrl": args.apk_url,
    "sha256": checksum,
    "notes": args.notes,
}
args.out.write_text(json.dumps(feed, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
