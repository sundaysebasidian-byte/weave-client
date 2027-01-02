Weave Linux development bundle (unsigned, private)
===================================================
Native amd64 or arm64; no sudo. No live proxy/VPN or core is included.
Tested on Ubuntu 24.04 per architecture; the binary uses host GTK4 and
system shared libraries. Python 3 is required for the local installer.
GTK desktop session and the usual freedesktop launcher are required.
The manifest records the exact ELF's direct shared-library requirements,
not an exhaustive portable system-library closure. See the matching
locked source handoff for third-party source/license inventory.

Obtain the independently verified archive SHA256 through a trusted
private channel. From the matching trusted source checkout, use
python3 linux/portable/bundle.py verify ARCHIVE --sha256 SHA256 --destination NEW_DIRECTORY
The destination must not exist. No bundle member is executed by verification.
The checksum is an integrity pin, not a publisher signature.

In NEW_DIRECTORY, run:
  python3 install-local.py install weave-linux-desktop
Launch Weave Linux Prototype from the desktop application menu.
Close Weave before upgrading or restoring. Install a separately verified
new development bundle by the same command. To review the previous version:
  python3 install-local.py review-rollback
Then explicitly use the shown pins:
  python3 install-local.py rollback --current-receipt CURRENT --previous-snapshot PRIOR
If an upgrade was interrupted and ordinary status/install refuses a mixed
installation, use the exact intended upgrade bundle already verified above,
not a newly selected version. In that bundle's directory, review:
  python3 install-local.py review-interrupted weave-linux-desktop
After closing Weave, explicitly confirm the two shown pins:
  python3 install-local.py recover-interrupted weave-linux-desktop --observed-state STATE --previous-snapshot PRIOR
This restores only the exact retained previous installation when every current
member is present and matches the known old or intended bytes, with the same
launcher format. It retires the abandoned interruption journal after verifying
the restored files. Missing, unknown, changed, or unsafe files are left alone.
A completed replacement must use ordinary rollback instead. This is not
arbitrary corruption or power-loss recovery, and it never changes configuration.
For the current installation:
  python3 install-local.py status
  python3 install-local.py uninstall
Uninstall preserves local settings and profiles. No service, root install,
system network configuration or automatic updater is enabled.
This is not a public or signed production distribution.
