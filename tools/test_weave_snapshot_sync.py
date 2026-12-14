import io
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import weave_snapshot_sync as sync

BASE = "https://example.org/versions/"
NAME = "weave-1770000000000-aabbccddeeff.weavebackup"
ENVELOPE = b"WVBK\x02" + (310000).to_bytes(4, "big") + bytes(64)


def listing(*hrefs):
    elements = "".join(f"<d:response><d:href>{href}</d:href></d:response>" for href in hrefs)
    return f'<d:multistatus xmlns:d="DAV:">{elements}</d:multistatus>'.encode()


class LocalVersions:
    address = BASE

    def __init__(self):
        self.files = {}

    def request(self, method, name="", body=None):
        if method == "PROPFIND":
            return listing(*self.files)
        if method == "PUT":
            if name in self.files:
                raise AssertionError("Attempted to replace an immutable version")
            self.files[name] = body
            return
        return self.files[name]


class SnapshotSyncTest(unittest.TestCase):
    def test_accepts_versions_only_in_the_pinned_directory(self):
        other = NAME.replace("aa", "ff")
        entries = listing(BASE + NAME, "../" + other, "/versions/sub/" + other,
                          "https://elsewhere.example/versions/" + other)
        self.assertEqual({NAME}, sync.versions(BASE, entries))
        with self.assertRaises(ValueError):
            sync.versions(BASE, b"<!DOCTYPE test>" + entries)

    def test_rejects_unsafe_addresses_and_non_envelopes(self):
        for address in ("http://example.org/", BASE + "?log", "https://user@example.org/", BASE[:-1]):
            with self.assertRaises(ValueError):
                sync.Directory(address)
        for value in (b"plain", ENVELOPE[:13], ENVELOPE.replace(b"WVBK", b"zip!")):
            with self.assertRaises(ValueError):
                sync.checked_envelope(value)

    def test_upload_uses_create_only_and_does_not_follow_redirects(self):
        with patch("http.client.HTTPSConnection") as conn:
            server = sync.Directory(BASE)
            response = conn.return_value.getresponse.return_value
            response.status = 201
            server.request("PUT", NAME, ENVELOPE)
            headers = conn.return_value.request.call_args.kwargs["headers"]
            self.assertEqual("*", headers["If-None-Match"])
            response.status = 302
            with self.assertRaises(OSError):
                server.request("GET", NAME)
            self.assertEqual(2, conn.return_value.request.call_count)
            response.status = 200
            response.read = io.BytesIO(ENVELOPE).read
            self.assertEqual(ENVELOPE, server.request("GET", NAME))

    def test_round_trip_is_idempotent_and_never_overwrites(self):
        with tempfile.TemporaryDirectory() as root:
            folder = Path(root)
            endpoint = LocalVersions()
            upload = folder / "manual.weavebackup"
            upload.write_bytes(ENVELOPE)
            self.assertEqual(1, sync.sync(endpoint, folder, upload))
            self.assertEqual(0, sync.sync(endpoint, folder, upload))
            saved = folder / next(iter(endpoint.files))
            self.assertEqual(ENVELOPE, saved.read_bytes())
            saved.write_bytes(ENVELOPE + b"other")
            with self.assertRaises(ValueError):
                sync.sync(endpoint, folder, saved)
            self.assertEqual(ENVELOPE + b"other", saved.read_bytes())


if __name__ == "__main__":
    unittest.main()
