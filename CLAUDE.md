# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

This is an **Ignition Module** that enables REST API interaction through YAML configuration without scripting. It targets **Ignition 8.3+** and is built using the Ignition SDK (v8.3.0). The module is installed as a `.modl` file into an Ignition gateway.

The module was migrated from Ignition 8.1 (Maven, PersistentRecord/Wicket UI) to 8.3 (Gradle, ConfigurationManager, React UI). When in doubt about "the old way" vs "the new way," trust what's actually in the tree — some 8.1 assumptions (numeric API ids, DB-backed persistence, Wicket config pages) no longer apply anywhere.

## Build Commands

```bash
# Build the module (produces .modl file)
./gradlew zipModule

# Output location
build/api-client.signed.modl   (or .unsigned.modl — module signing is skipped by default, see build.gradle.kts)
```

There are no automated tests in this repository. Testing is done manually via the Ignition gateway UI or by installing the module.

## Module Architecture

This is a **Gradle multi-module project** (Kotlin DSL) with scope-separated components that align with Ignition's deployment model:

| Module | Ignition Scope | Purpose |
|--------|---------------|---------|
| `common` | CDG (Client/Designer/Gateway) | Shared scripting interface, exceptions, and RPC serialization glue |
| `gateway` | G (Gateway only) | Core implementation — HTTP execution, YAML parsing, tag management, ConfigurationManager resources |
| `client` | C (Vision Client) | RPC proxy for `system.api` scripting functions |
| `designer` | D (Designer) | RPC proxy for `system.api` in Designer scope |
| `web-ui` | G | React/TypeScript config UI, built via webpack and bundled as a `SystemJsModule` |

The root `build.gradle.kts` uses the `io.ia.sdk.modl` Gradle plugin (not `ignition-maven-plugin`) to assemble and package the `.modl`. Module id is `com.kyvislabs.api.client`.

## Gateway Module Deep Dive

The `gateway` module contains nearly all logic. Key subsystems:

**Lifecycle & Entry Point**
- `GatewayHook.java` — Module lifecycle (startup/shutdown), registers the `APIResource` type with `ConfigurationManager`, registers the React UI's navigation entry (`SystemJsModule`), registers the RPC implementation (`getRpcImplementation()`), and lists migration strategies (`getRecordMigrationStrategies()`)
- `managers/APIManager.java` — Singleton (initialization-on-demand holder, not a null-check-and-assign) managing all API instances. Owns a `NamedResourceHandler<APIResource>` that reacts to ConfigurationManager add/update/remove events, and registers the module's raw `HttpServlet`s (`OAuth2Servlet`, `WebhookServlet`, `StoreFileServlet`) via `gatewayContext.getWebResourceManager().addServlet(...)` in `startup()` — these are **not** wired up anywhere else, so don't assume a different registration path exists.

**`API.shutdown()` vs `API.pause()`:** `shutdown()` is full teardown — stops functions/webhooks *and* unregisters this instance's health check/metrics (`unregisterMetrics()`) — used when the instance is being replaced by a reload or permanently removed. `pause()` only stops functions/webhooks, leaving metrics registered; use this when the `API` object itself stays alive and current (e.g. `OAuth2.needsAuth()` losing authorization mid-run) so the status the React UI reads keeps working. Calling `shutdown()` from a context where the instance isn't actually being replaced leaves its health check permanently unregistered with nothing to ever re-register it.

**Scheduled task self-cancellation:** `Schedule.shutdown()` and the equivalent cancellation points in `FunctionAction`/`Webhook`/`WebhookKey` all call `cancel(false)`, not `cancel(true)`, on their own `ScheduledFuture`s. These `shutdown()`/`schedule()` calls can happen from *inside* that same future's own currently-executing task (e.g. an OAuth2 auth failure inside a scheduled `FunctionExecutor` triggering `needsAuth()` → `api.pause()` → `Schedule.shutdown()` for the very function that's running) — `cancel(true)` would interrupt the calling thread itself mid-execution. Keep new cancellation sites consistent with this.

**Concurrent authentication:** `AuthType.authenticate()` is synchronized on a per-instance lock and re-checks `isAuthenticated()` once the lock is held, so two functions detecting "not authenticated" at the same time can't both kick off a token/code exchange concurrently — for an authorization-code grant the code is single-use, so a losing concurrent attempt would fail and its `needsAuth()` cleanup could wipe out the winning attempt's just-obtained token. Any new code that bypasses this wrapper to call an `AuthTypeInterface` implementation's `authenticate()` directly loses this protection.

**API Execution Pipeline**
1. API config is stored as YAML inside `records/APIResource.java`, a record persisted as a ConfigurationManager resource (module id `com.kyvislabs.api.client`, type id `api` — see `records/ResourceTypes.java`). APIs are looked up **by name**, not by a numeric id.
2. `api/API.java` parses YAML and coordinates authentication, functions, headers, variables, and webhooks
3. `api/functions/Function.java` defines individual HTTP calls
4. `api/functions/FunctionExecutor.java` performs the actual HTTP request (using the bundled `net.dongliu.requests` library)
5. Post-execution `api/functions/actions/` classes process responses (write tags, run scripts, call other functions, etc.)

**Value String Templating**
`api/valuestring/ValueString.java` processes template strings like `{variable:name}`, `{response:jsonPath}`, `{tag:tagPath}`. The `command/` and `function/` sub-packages handle specific token types.

**Authentication**
`api/authentication/` contains strategy implementations: `NoAuth`, `BasicAuth`, `Bearer`, `TokenAuth`, `SessionAuth`, `OAuth2`. Each implements `AuthTypeInterface`.

**Actions (Post-Response Processing)**
`api/functions/actions/` implements a chain of actions executed after a function response:
- `TagAction` — writes values to Ignition tags
- `ScriptAction` — executes Python scripts
- `FunctionAction` — calls other API functions
- `VariableAction` — stores values in the *function-local* variable store (`Function.setVariable`) — this is separate from, and does not persist to, the API-level `Variables` store below
- `WebhookAction` — triggers outbound webhooks. `Webhook.init()` (called on every API startup/reload) only auto-`execute()`s keys for a `checkOnStart` webhook — that's the only case with no owning function to ever otherwise check/add it or re-arm its periodic TTL recheck (`WebhookKey.schedule()`, run at the end of a successful check). A `WebhookAction`-created key (`checkOnStart == false`) is restored into memory (so `getWebhookKeyOrCreate()` can find it) but deliberately **not** executed at startup — its owning function is what checks/re-verifies it, on that function's own schedule, whenever it next runs; the persisted key/id/ttl is available immediately, nothing acts on it until then. This is deliberate, not an oversight: auto-executing it here too would race that function's own invocation (both would try to check/add the same key at startup) for no benefit, since this generic pass has no way to supply whatever custom variables the function's `WebhookAction` would. Every automatic invocation (`execute()`'s no-arg form and `schedule()`'s recurring TTL recheck) uses the `WebhookKey` itself as the store, i.e. `{{var::webhook.xxx}}` — only a `WebhookAction`'s own direct invocation uses a `"handler"`-named store layering its `variables:` over the key's fixed fields (`{{var::handler.xxx}}`, e.g. Rachio's `check`/`add`), and that convention isn't preserved on a later automatic recheck of the same key
- `StoreFileAction` — saves response content to files under `<gatewayDataDir>/modules/com.kyvislabs.api.client/<apiName>/`; access is via a random token file (`<token>.token` containing the filename), not a DB row
- `RunIf` / `Switch` / `Case` — conditional logic

**Tag Management**
`managers/TagManager.java` and `managers/TagBuilder.java` create and manage a real-time tag provider named `"API"` in Ignition.

## Configuration Persistence (ConfigurationManager)

There is no PersistentRecord/DB table for API config anymore. API configuration lives in the `APIResource` record (`records/APIResource.java`), embedded as one JSON blob per named API resource:
- `enabled`, `configuration` (the YAML string)
- `variables` — `List<APIVariable>` of *configuration* variables (anything a user enters: client id/secret, usernames, passwords, YAML-declared variables); each is either encrypted (`value`, a `SecretConfig`) or plain text (`plainValue`, a `String`) depending on `sensitive` — never both (see below)
- `certificate` — optional mTLS client cert/key

**Runtime auth state lives in a separate resource type**, `APICredentials` (`records/APICredentials.java`, type id `api-credentials`, same resource name as the API): OAuth2 access/refresh tokens, token type, expiration, authorization code, PKCE verifier, 2FA flags, bearer access token, and TokenAuth's `auth-*` tokens/expiration. Which bucket a variable goes in is decided purely by its metadata — `Variables.isRuntimeState(required, hidden)` = hidden && !required, which is how every auth type declares its self-maintained state in `initializeVariables()`. It's in the same `core` resource collection as `APIResource`, so it **syncs to a redundant backup** (required: rotated refresh tokens must be on the backup at failover), but only `CredentialsResourceHandler` listens to it, so **a token refresh does not reload the API**. `CredentialsResourceHandler` applies incoming changes (e.g. the peer's sync) to the running instance's in-memory values via `Variables.applyRuntimeState(...)`, skipping keys with an unpersisted local change. The resource type has no route delegate on purpose — it isn't exposed through the generic resource REST routes. `APIManager` deletes/renames it alongside its API (off the resource-change callback thread).

Because runtime auth changes no longer reload the API as a side effect, user-driven auth steps that need a fresh start call `APIManager.reloadAPI(name)` explicitly: `OAuth2.setAuthorizationCode(...)` (callback servlet, pasted code, scraping flow) and the 2FA code/reset routes. `OAuth2.needsAuth()` still only `pause()`s; recovery is a new authorization (which reloads) or a configuration edit (which reloads).

`Variables`' constructor overlays the credentials resource on top of `APIResource.variables` (an entry there, even a cleared one, wins), and has a clearly marked `TEMPORARY MIGRATION (credentials split)`: runtime keys still found in `APIResource` (from older versions, or the 8.1 migration) are copied into the credentials resource if it lacks them and stripped from `APIResource` — one last reload per API.

**Important gotcha:** *configuration* variables and the certificate live inside the *same* resource as the YAML config, so persisting one goes through `API.persistResource(...)` → `APIManager.updateResource(...)` → `NamedResourceHandler.modify(...)`, which **triggers a full async reload of that API instance** (`APIResourceHandler.onResourceUpdated` tears down and reconstructs it), the same as if someone edited the YAML by hand. `Variables.setVariable(String, Object)`/`clearVariable(...)` (the runtime entry points) persist — to whichever resource the variable belongs in; the config-parse-time overloads used by `parse()`/`initializeVariables()` (which run on *every* startup/reload) deliberately do **not**, to avoid a reload loop. Keep that split when touching this code — routing a startup-time call through the persisting path is an easy way to create an infinite reload loop. And don't declare new auth-maintained state as anything other than hidden && !required, or every change to it will reload the API again.

**Webhook keys are persisted entirely outside ConfigurationManager**, via `api/webhooks/WebhookKeyStore.java`, so creating/updating one doesn't force a full API reload — the API is typically already running mid-execution when a webhook key changes, and reloading it is disruptive for no benefit (a webhook key isn't config, it's runtime state tracked against an external system). `WebhookKeyStore` reads/writes one JSON file per webhook (`<gatewayDataDir>/modules/com.kyvislabs.api.client/<apiName>/webhooks/<webhookName>.json`, via `GatewayHook.GSON`), the same pattern `StoreFileAction` uses for saved files. Both `Webhook.java` (the normal runtime path) and `APIMigrationStrategy.java` (which seeds this store directly for an 8.1→8.3 migration, grouping legacy `APIWebhook` rows by webhook name) go through this same shared class — there is no `APIResource.webhookKeys` field for either to fall back to; it was removed once the file-based store existed everywhere it needed to.

Because a persisted configuration-variable change reloads the whole API, more than one `Variables` instance for the same API can legitimately be alive and persisting around the same time (e.g. a background OAuth2 token refresh racing a user's edit in the Variables drawer UI). `Variables.persist()` handles this by tracking which keys actually changed (`dirtyKeys`) and merging just those into whatever's *currently* persisted, rather than overwriting the whole `variables` list from one instance's own (possibly stale) in-memory snapshot — a wholesale replace let one instance silently wipe out changes an unrelated instance had already made. When more than one variable needs to change together as a single logical step (e.g. OAuth2 setting a fresh auth code and clearing three stale token variables), use `Variables.batchUpdate(Runnable)` instead of several individual `setVariable`/`clearVariable` calls — it persists once at the end instead of once per call, closing a window where a reload triggered by an early call could race the remaining calls against a freshly-reloaded instance. `APIManager.updateResource(...)` also holds a per-API-name lock and retries (waiting on the actual push result, not just the synchronous call) on a signature conflict, since `NamedResourceHandler.modify(...)` is not safe to call concurrently for the same resource.

`Variables.parse()` only seeds a `default`/`uuid` value the *first* time a variable is declared (i.e. when it has no value yet) — since `parse()` reruns on every reload, unconditionally reapplying `default`/`uuid` there would clobber whatever the user had actually saved (via the Variables drawer, OAuth2, etc.) on every single reload. `uuid: true` therefore generates a stable identifier once, not a fresh one per load.

Secrets (`APIVariable.value`, `APICertificate.privateKey`) are `com.inductiveautomation.ignition.gateway.secrets.SecretConfig`, and are used **only** for variables declared `sensitive: true` — everything else is stored as plain text in `APIVariable.plainValue` so ordinary, non-secret config isn't opaque ciphertext. To read plaintext: `Secret.create(gatewayContext, secretConfig).getPlaintext()` (try-with-resources, it's `Closeable`). To write: `SecretConfig.embedded(gatewayContext.getSystemEncryptionService().encryptToJson(Plaintext.fromString(value)))`. Reading is gated on `sensitive`, matching the write side: sensitive variables always decrypt `value`; non-sensitive ones read `plainValue` (falling back to decrypting `value` for resources persisted before this split, which encrypted everything).

**Temporary migration (`Variables`'s constructor, clearly marked `TEMPORARY MIGRATION` — delete once every gateway has been upgraded past 2.0.5):** self-healing on next write alone leaves a non-sensitive variable encrypted forever if nobody ever edits it again after upgrading. The constructor detects any non-sensitive variable still using the old encrypted-only format and schedules a one-time `persist()` (via `executionManager.executeOnce(...)`, deliberately off the constructing thread — this constructor can run from inside the async resource-change callback that's reloading the API, and `persist()` → `updateResource()` blocks on that same notification machinery to confirm the push, which self-calling would risk) to migrate it to `plainValue`. Self-limiting: each API migrates at most once, since the next load finds nothing left to fix.

**Migration from 8.1**: `records/APIMigrationStrategy.java` is a custom `IdbMigrationStrategy` (not the SDK's generic `NamedRecordMigrationStrategy`, because this module has child tables — variables/certificate/webhooks — that the generic strategy can't join). `records/legacy/Legacy*Record.java` are read-only mirrors of the deleted 8.1 `PersistentRecord` schema (`API`, `APIVariable`, `APICertificate`, `APIWebhook` tables), kept only so the migration strategy can query them via SimpleORM. Don't wire these into anything else.

## Web UI (React)

The `web-ui` module (`web-ui/src/pages/APIs/`) is a small React/TypeScript app, built with webpack and mounted into the gateway page shell as a `SystemJsModule` (see `GatewayHook.JS_MODULE`). It talks to the gateway over the **generic ConfigurationManager REST routes**, not a custom API:

- List: `GET /data/api/v1/resources/list/{moduleId}/{typeId}?limit=&offset=` → `{ items, metadata }`
- Find one: `GET /data/api/v1/resources/find/{moduleId}/{typeId}/{name}`
- Create/Update: `POST`/`PUT /data/api/v1/resources/{moduleId}/{typeId}` with an **array**-wrapped body — `[{ name, config }]` (create) or `[{ name, signature, config }]` (update)
- Delete: `DELETE /data/api/v1/resources/{moduleId}/{typeId}/{name}/{signature}`

`{moduleId}/{typeId}` must match `ResourceTypes.java` exactly (`com.kyvislabs.api.client/api`). The JSON envelope wraps the typed `APIResource` fields under a `config` key alongside resource-level `name`/`description`/`signature` — it is **not** a flat object. Mutating requests need an `X-CSRF-Token` header, sourced via `react-redux`'s `useSelector((state) => state.userSession.csrfToken)` (the gateway page shell provides the Redux store; `react-redux` is a webpack external, not bundled). When editing, always round-trip the *full* `config` object — a `PUT` replaces the whole resource, so sending back only the edited fields silently wipes `variables`/`certificate`/`webhookKeys`.

**Configuration builder** (`web-ui/src/pages/APIs/builder/`): the CONFIGURATION card is `ConfigurationEditor`, tabs General/Variables/Authentication/Functions/Webhooks plus a raw YAML tab, all editing the single `config.configuration` form field. It deliberately does **not** keep a separate model: `yamlDoc.ts` wraps the `yaml` package's Document API (pinned `yaml@2.6.1`, bundled - not a webpack external) and every builder control reads/writes one path in the parsed document (`getValue`/`setValue`/`setRaw`/`renameKey`/list helpers), then re-serializes. That's what keeps comments, key order and any keys the builder doesn't model (UDTs, configured tags, rename, switch cases, runIf, authParameters...) intact - preserve that property when adding fields: write specific paths, never rebuild a whole section from builder state. `validate.ts` holds client-side structural checks mirroring what the gateway parsers reject. When adding a YAML option to the module, add it to the builder (or note it as YAML-tab-only) and to `validate.ts` if it's required.

If you're building a similar page and unsure of the contract, check a working reference implementation rather than guessing the URL scheme — a wrong guess here fails silently as a generic fetch error with no server-side clue.

## Scripting Interface

The module exposes `system.api` to Ignition scripting environments:

```python
system.api.invokeFunction("apiName", "functionName", {"param": value})
```

`system.api` exposes `invokeFunction` (fire-and-forget), `invokeFunctionSync` and `getLastResult` (both return a result dict: statusCode, contentType, body, json, timestamp, durationMs, success, error, truncated) and `updateTag`.

Two layers: `APIsInterface` (`common/.../scripting/interfaces/`) is the gateway-side operation set and the RPC contract — results cross it as **JSON strings** (`getLastResultJson`/`invokeFunctionSyncJson`) so no custom serializer is needed for them. `AbstractScriptFunctionsScriptModule` is the Jython-facing module (it does **not** implement `APIsInterface`); it converts the JSON into Python dicts in whichever scope is calling. Gateway scope registers `ScriptFunctionsScriptModulePyWrapper` around the gateway's `ScriptFunctionsScriptModule` (the `APIsInterface` implementation, no RPC); Client/Designer register `ClientAPIsScriptModule` around an RPC proxy from `GatewayConnection.getRpcInterface(...)`, served by `GatewayHook.getRpcImplementation()`. A new script function needs: an `APIsInterface` method (JSON/primitive types), a Jython method + abstract impl in `AbstractScriptFunctionsScriptModule`, both subclasses, the gateway implementation, and entries in `AbstractScriptFunctionsScriptModule.properties`.

Each `Function` keeps its most recent `LastResult` in memory (recorded by `FunctionExecutor`); `cacheResult: true` also persists it via `api/functions/ResultStore.java` to `<gatewayDataDir>/modules/com.kyvislabs.api.client/<apiName>/results/<function>.json` (atomic write). HTTP `timeouts`/`httpRetry` live in `api/functions/HttpSettings.java`, API-level with per-function override; retries happen inside `FunctionExecutor.sendWithRetry`.

**Gotcha:** `invokeFunction`'s `functionParameters` argument is a Jython `PyDictionary`, which `ProtoRpcSerializer.DEFAULT_INSTANCE` cannot serialize on its own. `ClientAPIsScriptModule.SERIALIZER` must build a `ProtoRpcSerializer` with `ScriptFunctionsPyDictionaryProtoAdapter` registered via `.addBinaryAdapter(PyDictionary.class, ...)`, or RPC calls from Vision Client/Designer scope fail. If you add another RPC-crossing method with a non-primitive Jython/Java type, check whether it needs a similar adapter before assuming the default serializer handles it.

## Bundled Library

The HTTP client library `net.dongliu.requests` is included as source in the gateway module (not a Gradle dependency) because Ignition modules must bundle all non-SDK dependencies.

## Key Dependencies

- **snakeyaml** — YAML parsing of API configurations
- **json-path** — JSONPath expressions in response handling
- **jsoup** — HTML/XML parsing
- The bundled requests library's JSON hook uses Gson (supplied by Ignition); the old optional jackson-databind/fastjson bundles were removed for known CVEs and were never used by the module

## Ignition SDK Notes

- All Ignition SDK dependencies use `compileOnly` scope — they are supplied by the Ignition runtime
- The `io.ia.sdk.modl` Gradle plugin handles `.modl` packaging (see root `build.gradle.kts`)
- The module is scoped using standard Ignition module scopes (C/D/G), declared in `ignitionModule.projectScopes` in the root `build.gradle.kts`
- `simple-orm` (SimpleORM) and the legacy `PersistentRecord` classes in `gateway/.../localdb/persistence` are still present in the 8.3 SDK jar specifically to support migration strategies (see `records/legacy/`) — they are not otherwise part of the active runtime path
