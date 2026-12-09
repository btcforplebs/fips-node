# FIPS Node (beta), working name

A standalone iOS app that runs a FIPS mesh node all day in a packet tunnel,
with a settings screen over the node config. It holds no Nostr Vault code
and no account keys. The mesh key is its own.

- `rust/`: `fipsnode`, the node as a static library with a C ABI (S1). See
  `rust/README.md`.
- `app/`: the container app and the packet tunnel extension, still to come
  (S2 and later).

Folder: `~/.buzz/REPOS/fips-apple` (iOS and Mac), renamed from `fips-node-ios`
to match `fips-android`. Bundle IDs, app group and the name "FIPS Node" are
unchanged.

This is a local repository only. It has no remote yet, because pushing would
publish it.
