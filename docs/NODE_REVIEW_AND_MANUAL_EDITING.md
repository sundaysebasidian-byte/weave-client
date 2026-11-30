# Review identical nodes

In **Subscriptions → Identical nodes**, open a group to see each original source, node name, and any direct favorite, default-route or per-app fixed-route binding. Opening this view does not merge, delete or select nodes.

A match requires the same typed values for every supported configuration field, except the display name. The review recognizes simple HTTP, SOCKS5, Shadowsocks, Trojan, VMess and VLESS dictionaries. Nested transport options, unfamiliar fields and out-of-scope records are skipped rather than guessed. A review checks up to 24 sources and 4,000 nodes, with a 4 MiB limit per encrypted source and 16 MiB total. The app indicates incomplete results. Fingerprints are temporary and never displayed.

**Edit local tags together** applies one local tag to all members of a group with verified identities. Mixed tags are never cleared by simply opening the editor. The latest change can be undone from the same review. A newer tag edit (even one that reuses the same text), refresh or restore invalidates the old selection. Tags are encrypted on this device and are not included in exported subscriptions or backups.

# Create and edit manual nodes

**New SOCKS5 node** supports TCP over an ASCII hostname or canonical IPv4 address and a port from 1 to 65535. Choose either no authentication or a username/password pair. Leave existing credentials unchanged or explicitly replace both. The form does not connect on save. Select the node as a fixed exit or deliberately add it to a group; creating it does not add it to automatic routing.

**Organize manual nodes** lets you select up to 64 nodes, preview a numbered name prefix, change a local tag, or do both. Leave the prefix blank to keep names; leave **Change tags** off to keep individual tags. A rename changes only the node name and, if it still matches the old name, its subscription title. Stable source and node IDs stay unchanged. Reconnect if an edited node is already in use.

Imported nodes, other protocols, TLS, UDP and IPv6 literals are not supported by the manual editor. Unknown settings prevent editing, rather than being discarded. Existing interface-name and IP-version strings are preserved without being editable. A changed source or tag invalidates a stale batch; no other row in that batch is committed.
