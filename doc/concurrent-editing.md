# Concurrent editing: progress

What is done, how it works and what comes next, for the people who build WiseMapping. The frame-by-frame
protocol is in [the API documentation](api-documentation/README.md#live-room-of-a-map-stomp).

**Keep this file current.** When a step ships, or a decision changes, update it in the same change.

## Status

| Step | What a user gets | State |
| :--- | :--- | :--- |
| 1 | One person edits, the rest watch live and see each other's cursors | Released |
| 2 | Each change shows as it is done, with the topic the editor works on and the text as it is typed | Released |
| 3 | Several people edit the same map at once, and every map saves itself: there is no Save button | Built. Not released |

## What works now

- **Everybody edits at once.** Whoever has the editor role on a map edits it, at the same time as the others. Two
  tabs of the same person are two editors. A viewer never edits.
- **Live changes.** A change shows at once for who does it, and on the other screens as soon as the API accepts it.
- **Nobody writes over somebody else.** While a person writes a text, a note or a link, or drags a topic, the others
  see who it is and can not change that topic. Everything else on the map stays free.
- **The map saves itself.** There is no Save button, menu entry or shortcut. The top bar says "Saving…", "Saved" or
  "Not saved, retrying".
- **Versions by themselves.** The API keeps the previous version in the history when the last entry is over 10 minutes old
  or nobody had changed the map for 10 minutes,
  and always when an old version takes its place.
- **Presence and cursors.** The top bar shows an avatar per person and says who joins or leaves. Each pointer moves on
  the map in the colour of its avatar. A click on an avatar goes to it.

## Who saves the map

Every change is an **action**, whether one person or ten have the map open. Only who plays the actions on the map to
be saved differs:

| | One tab | Two or more |
| :--- | :--- | :--- |
| Who applies the actions and saves | The browser: action, then `Mindmap`, then XML | The API: action, then `LiveMindmap`, then XML |
| When | 3 s after the last change, at most every 10 s | 5 s after the last change, at most every 30 s |
| If it fails | The browser tries again until it works | The API tries again after 1, 2, 5, 10 and then every 30 s. The browsers keep their changes until the database has them, and send them again if needed |
| "Saved" means | It is in the database | It is in the database |
| Closing with something not saved | It is saved as the page closes. The browser asks first when it can not know that it will arrive | The same |

**What can still be lost:** the last changes of a browser that is offline and is closed in spite of the warning, or
that crashes before its next save.

## When a change is applied in the browser

```
 browser of Ana                          API                             browser of Luis
 ──────────────                          ───                             ───────────────
 change: shown at once, pending
      └────── action 7 of Ana ─────────▶ checks role, locks, content
                                         applies it: change 42 of the map
 change 42 is mine: not pending ◀─────── 42 ──────────────────────────▶ applies it
                                         saves, within 30 s
 up to 42 saved ◀─────────────────────── saved, up to 42 ─────────────▶ up to 42 saved
```

- The API puts the changes of everybody in **one order**, and every copy plays them in it. So all end the same.
- If the change of somebody else comes first, it is applied under the own pending ones, which go back on top.
- Every change gets an answer. If the API refuses one, it says why (`reason`): somebody works on it, no permission, too
  many, the map would be too large, or it is not valid. The change is undone on the screen of who did it, with a notice that says why.
- **Pending changes are never dropped.** After a cut, the browser says which was the last change it has and gets those
  it lacks. If they are too many, it downloads the map. Then it sends what was not accepted.
- **When a second person comes**, the API loads the map from the database, and the browser that was alone sends it
  what it had not saved. **When only one tab is left** for 15 s, the API saves everything and that browser saves again.

## Rules we agreed

| Rule | Detail |
| :--- | :--- |
| Permissions do not change | A person with the viewer role never edits. The API reads the role from the database, when it changes and every minute |
| Somebody loses the access, or their account | They leave the map at once, and their browser does not come back. Every connection of theirs subscribed to the map's topics is closed, also one that never joined the room or left it: a subscription gets what the topics send whether it joined or not |
| Somebody is writing in a topic | Nobody else changes that topic. Deleting or moving it, or a branch that has it, is refused with the name of the person |
| Somebody is dragging a topic | Nobody else moves or deletes it, nor deletes the topic it goes to |
| Two people start at the same time | The first to reach the API goes on. The editor of the other closes with a notice |
| How a lock ends | On finishing, Escape, or leaving. After 1 min without typing the text is kept and the lock ends |
| Changing the layout | Waits while somebody writes or drags |
| Collapsing a branch | It stays open for the person who works inside it |
| Two people change different things of a topic | Both stay |
| Two people change the same thing | The last one to reach the API stays |
| Undo | Only the own changes. It skips what somebody else has changed since |
| Restoring a version of the history | Everybody gets it, and goes on editing |
| Visitors of a public map stay out | Only collaborators enter the room. Names and cursors are never shown to visitors |
| No live connection, no blocking | If the WebSocket does not open in 3 s, the map opens as it always did |

**One editor at a time is still there** for two cases: a page opened before this version, and a server with
`app.collaboration.several-editors: false`. Then the first person who may edit does, and the others view: the seat
is theirs for 30 s after losing the connection, and they lose it after 30 min idle if somebody else wants it.

## The three types of event

| Type | What it is | Changes the map? | If it is lost |
| :--- | :--- | :--- | :--- |
| Edition action | A finished change: a text, a new topic, a move, a colour, an undo | Yes | It is sent again |
| Save | "The database has the map up to change 42" | No | The next save says it |
| Visualization event | What somebody is doing: pointer, selected topics, text being typed, locks | No | The next one replaces it |

**Typing is not an action.** Each character only draws the text on the other screens. The action comes once, when
the text is finished.

**An action tells the result, not the command**: the values that changed, by topic. So playing it does not depend on
what each screen shows, and the API does not need to know about the canvas.

## The two models are the same one

The API edits the map with a Java model (`LiveMindmap`) made one to one from the `Mindmap` of the frontend, with its
own reader and writer of the XML. **Both must give the same map for the same actions.** The frontend
changes first. The rules, and the steps to bring a change to Java, are in "The map model has a copy in Java", in the
`CLAUDE.md` of the frontend. The contract tests check them: the tests of the frontend write maps and actions with their
result, which are copied to `wise-api/src/test/resources/mindmap-contract/`, and `MindmapContractTest` plays them.

## Where it is

| Part | Where |
| :--- | :--- |
| Rooms, permissions, locks, STOMP | `wise-api`, package `com.wisemapping.collaboration` (`MapRooms`, `LiveMap`, `LiveMaps`) |
| The map and its actions in Java | `wise-api`, package `com.wisemapping.mindmap.live` |
| Automatic history | `wise-api`, `MindmapManagerImpl` |
| Describing and playing an action | `mindplot`, `src/components/remote/RemoteAction.ts` |
| Own pending changes on top of the rest | `mindplot`, `EditedMap` in the same folder |
| Saving from the browser | `editor`, `src/classes/model/editor` |
| Who works on what, notices, avatars, cursors | `editor`, `src/components/collaboration/`. It knows nothing about STOMP |
| Following the order of the API | `webapp`, `src/classes/collaboration/MapSync.ts` |
| Entering, leaving, edit or view | `webapp`, `MapSession.ts` in the same folder |

## Limits

- **One API instance.** Shared maps and rooms live in memory. With two instances, each would have its own order of the
  same map. More than one needs a shared broker and one owner for each map.
- **If the database does not answer,** the API closes the connections it can not attend, without an ERROR frame, and those
  browsers connect again. With an ERROR frame a browser does not come back.
- **If the API stops,** what it had accepted and not saved (up to 30 s) is in the browsers, which send it again when it
  is back.
- **An action has at most 500 KB,** such as a very large paste. A larger one is undone, with a notice.
- **Unfinished text is visible** to everybody on the map while it is typed.
- **A map has at most 4,000 topics and 500 levels.** A change that would go over is refused, as the map could not be saved.
- **A save based on an old version is refused,** also from another tab of the same account. The editor joins both and saves again.
- **An API client that sends no version is not checked** for overwriting. Our editor always sends it. While a map is
  shared, a `PUT` of the whole map is refused with a 409.
- **A reverse proxy must let WebSockets through** on `/api/ws`. See [the Docker notes](../distribution/app/README.md).
- **The API is released before the frontend.** Pages that were open before go on with one editor at a time.

## Checks

Covered by automated tests: the same actions in both models, on every sample map and with random editing; several
copies that edit at random with delays and end the same; locks, permissions and refusals with a real STOMP client;
saves that fail, cuts, lost and repeated messages, and leaving the page.

Checked in the real application with several accounts: 40 changes each at the same time, a third person entering,
two tabs of one person, a cut connection, a save that fails, restoring a version, and killing the API right after it
accepted a change. Nothing was lost and every screen ended with the map of the database.

Still to check before a release:

- [ ] The Docker image, with nginx in front of the WebSocket
- [ ] That production runs a single API instance
- [ ] Load: a large map with ten or more people

## Next

To decide together:

1. **Show what each person has selected** before they start to write.
2. **Several API instances**, if the load asks for it.
3. **Keep the changes of an offline browser** on the device, so that closing it loses nothing.
