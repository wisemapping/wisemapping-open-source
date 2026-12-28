# Concurrent editing: progress

What is done, how it works and what comes next, for the people who build WiseMapping. The frame-by-frame
protocol is in [the API documentation](api-documentation/README.md#live-room-of-a-map-stomp).

**Keep this file current.** When a step ships, or a decision changes, update it in the same change.

## Status

| Step | What a user gets | State |
| :--- | :--- | :--- |
| 1 | One person edits, the rest watch live and see each other's cursors | Released |
| 2 | Each change shows as it is done, with the topic the editor works on and the text as it is typed | Built. Not released |
| 3 | Several people edit the same map at once | Not started. See [Next](#next) |

## What works now

- **One editor at a time.** The first person to enter who may edit the map becomes its editor. The others view it.
- **Handover.** When the editor leaves and only one of the others may edit, that person becomes the editor and is
  told so. When several may, they see "Start editing", and the first click wins.
- **Live changes.** With two or more people on the map, a change appears on the other screens as soon as it is
  done, and is saved right after. It takes 0.18 s with 0.18 s of network round trip to the API; it was 0.78 s when it
  waited for the save. Alone, autosave works as before, after 15 s without changes and at most 30 s.
- **What the editor is doing.** The topic they have selected has a frame in their colour, and the text shows as it is
  typed, with their name. Escape brings the old text back.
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

### The three types of event

| Type | What it is | Saved? | If it is lost |
| :--- | :--- | :--- | :--- |
| Edition action | A finished change: a text, a new topic, a move, a colour | By the save that follows | The next save corrects it |
| Save action | "The map was saved, up to action N". The viewer downloads the map over REST and compares | Yes. It is the truth | The next save, or entering again |
| Visualization event | What the editor is doing: pointer, selected topics, text being typed | Never | The next one replaces it |

```
 editor's browser                       API                          viewer's browser
 ────────────────                       ───                          ────────────────
 select, type ── activity ───────────▶  checks seat ── activity ───▶ frame, text being typed
 finish ──────── action 7 ───────────▶  checks seat ── action 7 ───▶ applies it at once
       └──────── PUT (up to 7) ──────▶  saves ──────── saved (7) ──▶ downloads, compares, corrects
```

**An action tells the result, not the command.** It has the topics that changed as they are saved, in the XML of a
map, and where they hang from. It is read with the same loader and the same checks as a map. The viewer applies it to
its copy of the editor's map, and the canvas is updated as with a save.

**Actions are numbered** in each open copy of the editor. A viewer applies one only right after the one before it.
With one missing, it waits for a save that has it: each save says its last action and its version. When a save is
behind what a viewer shows, the later actions are added to it before drawing, so nothing goes back.

**Not sent, only saved:** undo and redo, notes (the API checks their HTML as it saves them), and anything over 12 KB,
such as a large paste. They show with the save, as before.

**Typing is not an action.** Each character is a visualization event: it is drawn on the canvas, and not on the
viewer's copy of the map. The action comes once, when the text is finished.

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
| Which actions a viewer has and needs | `webapp`, `ActionLog` in the same folder |
| Frame and text being typed | `editor`, `ActivityLayer` in the same folder; `Designer.showTyping` in `mindplot` |
| Describing and playing an action | `mindplot`, `src/components/remote/RemoteAction.ts` |
| Applying the differences | `mindplot`, `Designer.applyRemoteChanges` and `MindmapDiff` |

## Limits

- **One API instance.** Rooms live in memory. With two instances, two people could both be the editor of a map.
  More than one needs a message broker shared by all (RabbitMQ, for example).
- **Every change saves the whole map**, and every viewer downloads it whole. It is fine for a few people on a map.
  Large maps with many viewers are the first place where this will hurt.
- **Up to 10 saves a second for each account** (`mindmapUpdateLimiter` in `application.yml`). A shared map uses about
  one. The limit used to be 30 a second for everybody together.
- **Typing sends about 5 messages a second** to each viewer. Not measured with many of them.
- **Unfinished text is visible** to everybody on the map while it is typed.
- **An API client that sends no version is not checked** for overwriting. Our editor always sends it.
- **A reverse proxy must let WebSockets through** on `/api/ws`. See [the Docker notes](../distribution/app/README.md).
- **The API is released before the frontend.** The new frontend works with the old API, without the live room
  or without the live actions: the API tells in its answer to entering whether it has them. The old frontend works with the new API.

## Checks

Covered by automated tests: the seat rules, the permissions, a real STOMP client against the API, the comparison
of every sample map, a viewer that only gets the actions of random editing on every sample map, the cursors and the
frame through zoom and pan. Checked by hand with three accounts on a local
installation: entering, also while the editor types, cursors, live changes, reload, handover, cut connections, and a
viewer's save refused.

Still to check before a release:

- [ ] The Docker image, with nginx in front of the WebSocket
- [ ] A restart of the API while people are on a map
- [ ] That production runs a single API instance
- [ ] Load: a large map with ten or more viewers

## Next

To decide together, in the order that seems most useful:

1. **Several editors at once.** Needs a rule for two changes to the same topic. The simplest is that the last one
   wins per topic. Undo must then only undo your own changes.
2. **Show what each person has selected**, not only the editor, so two people do not work on the same topic by accident.
3. **Save less often.** With the actions, the whole map would not have to be saved and downloaded after each change.
4. **Send undo and redo** as actions too.
5. **Several API instances**, if the load asks for it.
