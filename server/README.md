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
| `PORT` | `8790` | Port for the devices |
| `REPORTS_PORT` | `8791` | Port for the reports |
| `TZ` | The computer's | Time zone that decides what counts as today |
| `KIDSZONE_DB` | `data/kidszone.db` | SQLite database, created with access for this user only |

The server speaks plain HTTP. Put it behind a proxy that adds HTTPS before any device uses it. Devices and reports have separate ports, so each can be offered to different people. Neither port answers the other's routes.

### With Docker

`compose.yaml` builds an image from this folder. It offers the devices' port on this computer's loopback address and publishes the reports' port nowhere, so only a proxy on the same Docker network can reach the reports. Put these in `.env` next to it:

| Variable | Meaning |
|---|---|
| `TZ` | Time zone, such as `Africa/Nairobi` |
| `DATA_DIR` | Folder for the database. It has to exist and belong to `OWNER` |
| `OWNER` | User and group that own the database, `1000:1000` by default |
| `PROXY_NETWORK` | Existing Docker network of the proxy |
| `DEVICES_PORT` | Loopback port for the devices, `8790` by default |

```sh
docker compose up --detach --build --wait
docker compose exec server bun src/admin.ts password
docker compose exec server bun src/admin.ts pair Living room tablet
```

Point an HTTPS name at `kids-zone:8791` in the proxy for the reports. For the devices, add HTTPS in front of `127.0.0.1:8790` with a certificate Android trusts. With Tailscale that is `tailscale serve --bg --https=8444 8790`, and the address to enter in Kids Zone is the computer's `ts.net` name with `:8444`.

A child's device on a Tailscale network can reach whatever the network's policy allows, which is everything by default. Give it a tag and allow that tag this one port only.

To update, pull and run the first command again. To go back, check out the earlier version and do the same. A database from a newer version is refused, so restore the copy from before the update if the update changed the database.

Back up with `sqlite3 kidszone.db ".backup copy.db"`. Copying the file alone can miss recent changes while the server runs.

## Manage

These commands need access to the database, so none of them can be reached over the network. They can run while the server does.

```sh
bun run admin password                  # set the parent password for the reports
bun run admin pair Living room tablet   # a code for one device, valid for ten minutes
bun run admin devices
bun run admin revoke 1                  # stop accepting a device, keeping what it sent
bun run admin children
bun run admin merge 3 1                 # child 3 is child 1 on a restored or second device
bun run admin delete-child 2 --yes      # delete a child and everything recorded about them
```

Before deleting a child, delete the profile on the device or revoke the device. Otherwise it sends the profile again.

## Reports

Set a parent password, then open the reports port in a browser. The page shows today for every child, and for one child the last 24 hours or the last 7, 14 or 30 days, the most used apps and what happened. The 24 hours go by when each app was used, and the page names any time it cannot place in an hour. Daily and weekly comparisons stay anchored to today. The daily allowance uses the current single-device profile and extra time when the date and report are reliable. Choose a bar or a date to see that day.

A day is never shown as low use when the server cannot know. The page says when a device has not reported since, when time was not measured and when the clock was changed. A child can use several devices, and their times are added up.

A login lasts 30 days. Setting a new password ends every login. The login cookie needs HTTPS, except on `localhost` in most browsers. Passwords are checked one at a time, with a pause after a wrong one.

## Device routes

| Route | Access | Purpose |
|---|---|---|
| `POST /v1/pair` | One-time code | Get a device token |
| `POST /v1/sync` | Device token | Store one batch |
| `GET /health` | Open | Whether the database answers. Also on the reports port |

## Report routes

These need the parent login. A device token opens none of them.

| Route | Purpose |
|---|---|
| `GET /` | The page. Takes `child`, `day`, `type` and `before` |
| `GET /v1/devices` | Devices, when they last reported and their problems |
| `GET /v1/children` | Children and their ids |
| `GET /v1/children/:id/days` | Daily totals. Takes `from` and `to`, at most 366 days |
| `GET /v1/children/:id/events` | Events, newest first. Takes `day`, `type`, `limit` and the `next` of the last answer as `before` |

## Batches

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
