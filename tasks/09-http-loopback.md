# 09 — HTTP loopback enforcement

**Status:** Complete (2026-12-26)

## Goal

Ensure the optional schematic HTTP listener can only bind to a loopback address.

## Primary files

- `src/main/java/com/sassobullo/git4mc/download/SchematicHttpConfig.java`
- `src/main/java/com/sassobullo/git4mc/download/SchematicHttpServer.java`
- `src/test/java/com/sassobullo/git4mc/download/SchematicHttpServerTest.java`
- `wiki/releases-schematics.md`

## Work

- Validate the configured host in `SchematicHttpConfig`, not only in the server startup path. Reject wildcard and non-loopback hosts with an actionable exception.
- Add a defensive check after resolving the bind address in `SchematicHttpServer.start` so a future configuration path cannot bypass the invariant.
- Preserve support for loopback literals and names that resolve to loopback, and keep port `0` behavior.
- Update documentation to say remote players need manual file copying or a separately reachable setup; the built-in listener is not a remote download service.

## Acceptance criteria

- Tests reject `0.0.0.0` and a non-loopback address.
- Existing loopback HTTP tests still pass.
- Configuration and wiki agree with runtime behavior.

## Handoff notes

- Avoid DNS-dependent tests where a literal address can prove the policy.

### 2026-12-26 — implementation

**Changed:**

- `SchematicHttpConfig` (compact constructor) now validates the host before anything can bind:
  - Accepts the literal `localhost` (case-insensitive), the IPv6 loopback literal `::1`, and
    strict IPv4 literals in `127.0.0.0/8` (four decimal octets, 0-255 each; parsed manually so
    no DNS is involved).
  - Rejects wildcards (`0.0.0.0`, `::`, `*`, `0:0:0:0:0:0:0:0`, `::0.0.0.0`), non-loopback
    literals (e.g. `192.0.2.1`), and every hostname other than `localhost`. Policy choice:
    names are **not** resolved at config time — only `localhost` is accepted as a name — which
    keeps validation deterministic and DNS-independent.
  - Rejection messages name the offending host and state the loopback-only policy.
  - Validation applies regardless of `enabled`; a disabled config with a bad host is still
    invalid.
- `SchematicHttpServer.start()` re-checks the resolved `InetSocketAddress` after construction:
  if the resolved address is not loopback it throws `IOException` before `HttpServer.create`.
  This is a second line of defense for future config paths (e.g. a `localhost` entry mapped to
  a non-loopback address in `hosts`).
- `Git4McService` needed **no change**: `loadHttpConfig()` already catches `RuntimeException`
  from the record constructor, logs a warning, and returns `SchematicHttpConfig.disabled()`,
  so a tampered/corrupt `http.properties` (e.g. `host=0.0.0.0`) disables the listener instead
  of crashing startup or binding. `enableHttp`/`disableHttp` only ever pass `DEFAULT_HOST` or
  an already-validated host; user input reaches only the port.
- `wiki/releases-schematics.md`: the HTTP paragraph now states loopback-only binding is
  enforced in configuration and at bind time, replacing the "tracked in task 09" wording.
- Tests (`SchematicHttpServerTest`, now 8 tests): added rejection coverage for `0.0.0.0`,
  `::`, `*`, `::0.0.0.0`, `192.0.2.1`, `10.0.0.1`, `172.16.0.1`, `8.8.8.8`, `128.0.0.1`,
  `127.256.0.1`, and non-localhost names (`example.com`, `myserver.local`, `LOCALHOSTX`);
  acceptance coverage for `127.0.0.1`, `127.5.6.7`, `::1`, `localhost`/`LOCALHOST`, trimming;
  an end-to-end bind/serve test on `127.0.0.7:0`; and confirmation that a disabled config with
  a wildcard host is still rejected. No test binds `::1` or resolves `localhost` (IPv6 may be
  unavailable in containers; both paths are covered by config-level assertions and the
  bind-time loopback check).

**Tests run:**

- `./gradlew test --tests 'com.sassobullo.git4mc.download.SchematicHttpServerTest'` —
  BUILD SUCCESSFUL; 8/8 tests passed.
- `./gradlew test` (full suite) — BUILD SUCCESSFUL; 7 test classes, 59 tests, 0 failures,
  0 errors, 0 skipped.

**Remaining risk:**

- `AGENTS.md` line 43 still says loopback-only binding is *not* enforced and points at task 09;
  it is now stale. Out of scope for this task — fold into the wiki consistency pass (task 13).
- `SchematicHttpServer.urlHost()` still contains wildcard-mapping branches that are now
  unreachable via validated configs; kept as harmless defensive code.
- A `localhost` entry that resolves to a non-loopback address is caught at bind time by the
  `IOException` check, but the failure surfaces as a logged warning at startup (service path)
  rather than a config error; acceptable because the listener simply stays down.
- The bind-time check uses the first resolved address of `InetSocketAddress`; for a name with
  multiple A records this checks the primary one. Config-level validation already prevents
  non-loopback names, so this is defense-in-depth only.
