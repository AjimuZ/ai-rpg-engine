# ADR 0063: The owner can download local models in the application

- Status: Accepted (24 December 2026, owner request); read, not run. The download service is implemented in P21.3-F.9. The
  engine's routes (P21.3-F.10) and the page (P21.3-F.11) follow
- Amends: [ADR 0021](0021-inference-backends-and-model-selection.md), which knew only the launcher as a way to fetch weights

## Context

An owner who chooses local models had to leave the game, copy a model ID into a terminal and come back. The owner asked to
download them in the application. ADR 0021 forbids downloads that nobody asked for. It does not forbid a button, but the engine
has no route to the Internet and mounts no model directory, and both limits are worth keeping: the engine reads story packs and
model output, and the model directory is what the model server and the image worker load.

## Decision

1. **A service of its own downloads.** `models-download` runs the program of `./start.sh --models fetch` in the same pinned image.
   It alone has the network `downloads_egress` and the writable model directory. The engine reaches it over the internal network
   `downloads` and stays without a route out and without the directory. The browser reaches it only through the engine's
   owner-only routes.
2. **It runs with the local backends.** `--with-models` and `--with-images` start it, because only they use what it downloads. A
   plain start stays exactly what it was ([ADR 0060](0060-local-images-are-an-optional-start.md)).
3. **Only reviewed catalog entries.** A request holds a catalog ID and a license ID. There is no field for an address, a file name
   or a path. An owner's own file is still placed by hand.
4. **The license is confirmed per model.** The page shows its name, class, link and notes before the button works. The request
   repeats the license ID that was shown, and the service refuses another one, so a consent never covers a changed license.
5. **One download at a time, whole or nothing.** The rules for files are those of the command: HTTPS, exact size and SHA-256,
   nothing installed before every file of the model has passed, and no existing file replaced.
6. **Fixed codes only.** Progress is a number of bytes and a failure is a code. No address and no text of a server reaches the
   engine, the browser or a log.

## Alternatives

| Alternative | Why not |
| --- | --- |
| The engine downloads | It would need a route to the Internet and a writable model directory for the whole life of the game |
| The engine starts the one-off container | That needs the Docker socket, which is control over the whole computer |
| The browser downloads and uploads the file | Several GB through the page and the engine, and the size and digest would be checked last |
| The model server downloads by itself | Its download options take any address and check no digest of our catalog, and it would need egress |
| The service in every start | A plain start would run a container with a route out that nothing uses |

## Consequences

- With a local start, one more container with egress runs. It listens only on an internal network and does nothing until asked.
- A download cannot be resumed. After a failure, a cancel or a stop it starts from the beginning.
- It can take a minute until a cancel is noticed on a stalled connection.
- `--models fetch` during a download of the application makes that download fail, because each removes what an interrupted run
  left. Nothing is installed from the failed one.
- An owner who never started a local backend sees the list with the command that starts one, not a working button.
- Whoever can use the owner's session can fill the disk with catalog models, up to its free space. Removing a model stays a
  launcher command.
