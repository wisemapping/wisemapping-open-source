# Concurrent editing: progress

What is done, how it works and what comes next, for the people who build WiseMapping. The frame-by-frame
protocol is in [the API documentation](api-documentation/README.md#live-room-of-a-map-stomp).

**Keep this file current.** When a step ships, or a decision changes, update it in the same change.

## Status

| Step | What a user gets | State |
| :--- | :--- | :--- |
| 1 | One person edits, the rest watch live and see each other's cursors | Built and merged to `develop` in both repositories. Not released |
| 2 | Several people edit the same map at once | Not started. See [Next](#next) |

## What works now

- **One editor at a time.** The first person to enter who may edit the map becomes its editor. The others view it.
- **Handover.** When the editor leaves and only one of the others may edit, that person becomes the editor and is
  told so. When several may, they see "Start editing", and the first click wins.
- **Live changes.** With two or more people on the map, a change is saved when it is done and appears on the
  other screens a moment later (about 0.8 s with 0.18 s of network round trip to the API). Alone, autosave works as before, after 15 s
  without changes and at most 30 s.
- **Presence.** The top bar shows an avatar per person, with a pencil on the editor, and says who joins or leaves.
- **Cursors.** Each person's pointer moves on the map in the colour of their avatar. A click on an avatar goes to it.
- **No lost work.** An editor who loses the connection and finds that somebody else changed the map keeps
  their unsaved copy on screen, and loads the latest version when they choose to.

## Rules we agreed

| Rule | Detail |
| :--- | :--- |
| Permissions do not change | A person with the viewer role never becomes the editor. The API reads the role from the database on entering, on taking over and on every save |
| The seat belongs to the account | A second tab of the same person edits too, and the last save wins |
| A reload keeps the seat | 30 s after the connection is lost |
| An idle editor gives it up | After 30 min without moving the pointer or saving, if somebody else wants it |
| An old copy never replaces a newer version | A save made from a version that somebody else has already changed is refused |
| A save without a live connection counts | It takes the seat for 2 min, so other API clients do not overwrite an editor |
| Visitors of a public map stay out | Only collaborators enter the room. Names and cursors are never shown to visitors |
| No live connection, no blocking | If the WebSocket does not open in 3 s, the map opens as it always did |

## How it works

```
 editor's browser                       API                          viewer's browser
 ────────────────                       ───                          ────────────────
 change ── PUT /maps/{id}/document ──▶  checks role and seat
                                        saves the map
                                        "saved" ─────── STOMP ─────▶ downloads the map
                                                                     updates only the topics that changed
 pointer ───────────── STOMP ────────▶  room of the map ── STOMP ──▶ draws the cursor
```

STOMP carries who is there, the cursors and the "saved" notice. The map itself still travels over REST, whole.

**Saves do not pile up.** The editor sends one save at a time, at most one a second. Changes made meanwhile are
not queued: a single save follows with the map as it is then. A viewer does the same with downloads. On a slow
connection people fall behind by one version, not by a growing queue.

**Nobody overwrites what they have not seen.** Each content of a map has a version (a hash of it). The API gives it
with the map and with each save, and the editor sends back the one it started from. If somebody else has saved
since, the save is refused with a 409 and the editor keeps the unsaved copy on screen. The version goes in a header:
in the address, a browser would ask an API on another origin for permission before every save, one more round trip. Between the tabs of one
person the last save wins.

**Viewers do not reload.** The new version is compared with the map on screen and only the differences are
applied, so the zoom, the position and the collapsed branches stay. On a map of 3,331 topics, applying a change
to one topic takes under 10 ms, against about 3 s to load the map (measured in the unit-test environment). The
download is compressed: 46 KB instead of 285 KB for that map.

| Part | Where |
| :--- | :--- |
| Rooms, seat, STOMP security | `wise-api`, package `com.wisemapping.collaboration` |
| Edit or view, refresh, leaving | `webapp`, `src/classes/collaboration/` (`MapSession` decides) |
| Avatars, cursors, notice | `editor`, `src/components/collaboration/`. It knows nothing about STOMP |
| Live saving | `editor`, `setLiveSaving` in `src/classes/model/editor` |
| Applying the differences | `mindplot`, `Designer.applyRemoteChanges` and `MindmapDiff` |

## Limits

- **One API instance.** Rooms live in memory. With two instances, two people could both be the editor of a map.
  More than one needs a message broker shared by all (RabbitMQ, for example).
- **Every change saves the whole map**, and every viewer downloads it whole. It is fine for a few people on a map.
  Large maps with many viewers are the first place where this will hurt.
- **Up to 10 saves a second for each account** (`mindmapUpdateLimiter` in `application.yml`). A shared map uses about
  one. The limit used to be 30 a second for everybody together.
- **An API client that sends no version is not checked** for overwriting. Our editor always sends it.
- **A reverse proxy must let WebSockets through** on `/api/ws`. See [the Docker notes](../distribution/app/README.md).
- **The API is released before the frontend.** The new frontend works with the old API, without the live room.
  The old frontend works with the new API.

## Checks

Covered by automated tests: the seat rules, the permissions, a real STOMP client against the API, the comparison
of every sample map, the cursors through zoom and pan. Checked by hand with three accounts on a local
installation: entering, cursors, live changes, reload, handover, and a viewer's save refused.

Still to check before a release:

- [ ] The Docker image, with nginx in front of the WebSocket
- [ ] A restart of the API while people are on a map
- [ ] That production runs a single API instance
- [ ] Load: a large map with ten or more viewers

## Next

To decide together, in the order that seems most useful:

1. **Send the change, not the map.** The editor sends each action (text changed, topic moved) over STOMP and the
   rest apply it. Faster, much lighter, and the base for step 2.
2. **Several editors at once.** Needs a rule for two changes to the same topic. The simplest is that the last one
   wins per topic. Undo must then only undo your own changes.
3. **Show what each person has selected**, so two people do not work on the same topic by accident.
4. **Several API instances**, if the load asks for it.
