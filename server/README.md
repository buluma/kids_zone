# Kids Zone server

Collects what Kids Zone records on each device and keeps it longer than the 31 days a device does. Data only flows from a device to the server. It cannot change a rule, unlock a device or give extra time, and devices enforce their rules without it.

## Run

Use the Bun version in `.bun-version`. It has no runtime dependencies.

```sh
bun install --frozen-lockfile
bun run start
```

| Variable | Default | Meaning |
|---|---|---|
| `HOST` | `127.0.0.1` | Address to listen on |
| `PORT` | `8790` | Port to listen on |
| `KIDSZONE_DB` | `data/kidszone.db` | SQLite database, created with access for this user only |

The server speaks plain HTTP. Put it behind a proxy that adds HTTPS before any device uses it.

## Manage

These commands need access to the database, so none of them can be reached over the network. They can run while the server does.

```sh
bun run admin pair Living room tablet   # a code for one device, valid for ten minutes
bun run admin devices
bun run admin revoke 1                  # stop accepting a device, keeping what it sent
bun run admin children
bun run admin merge 3 1                 # child 3 is child 1 on a restored or second device
bun run admin delete-child 2 --yes      # delete a child and everything recorded about them
```

Before deleting a child, delete the profile on the device or revoke the device. Otherwise it sends the profile again.

## Routes

| Route | Access | Purpose |
|---|---|---|
| `POST /v1/pair` | One-time code | Get a device token. Ten wrong codes stop pairing for ten minutes |
| `POST /v1/sync` | Device token | Store one batch |
| `GET /health` | Open | Whether the database answers |

`contract/` has an example of each message. A batch is at most 1 MB and 500 events, and is stored whole or not at all. Sending it again changes nothing, so a device repeats a batch until it gets an answer.

## What it keeps

- Used time for a day never goes down, because a device with a damaged log starts counting again from zero.
- A batch older than the last one adds its events and changes nothing else.
- Every change to a profile and its rules is kept as a version.
- Event types it does not know are stored as they came.
- Events are deleted 400 days after they arrive. Daily totals stay until the child is deleted.
- PIN hashes and photos are dropped if an app ever sends them. Tokens and codes are stored as hashes. The log has no names, tokens or request bodies.

## Checks

```sh
bun test
bun run typecheck
bun run format:check
```
