# M9a: security behaviour (error codes, route checks, log safety)

## What M9a delivers

- **One fallback for framework errors.** `CommonErrorHandler` in common-starter gives malformed JSON, unknown paths, wrong methods and media types, missing parts and unexpected errors a stable `code`. Before, an unexpected error returned Spring's default body with no `code`.
- **A conflict code in auth-service.** A duplicate-email race is now `409 CONFLICT`, not a 500.
- **A route list per service.** `routes.txt` names every endpoint and its roles. `RouteAccessIT` fails when the app and the list disagree, and checks that every protected route refuses an anonymous call.
- **Log tests.** `LogSafetyIT` records every log line during registration, login and a profile save, and fails if a password, email, national ID or phone appears.
- **A double-submit test.** Two parallel submits of one draft give one 200 and one 409, one announcement and one history row.
- **Documentation.** `docs/error-codes.md` lists every code. Each service has a test that fails if a code is missing from it. `docs/data-protection.md` (a draft for the owner), ADR-023, and a runbook section on the public API docs.
- **Smoke steps** for the new codes through the gateway.

## New concepts

**Which exception handler answers.** Spring keeps a list of `@ControllerAdvice` beans and asks each in order whether it has a handler for the exception. The first match answers. If two beans both match and neither has an order, the order between them is not defined, so a service's specific handler could lose to the shared fallback. Each service's handler now says `@Order(Ordered.HIGHEST_PRECEDENCE)`, and the shared one says `LOWEST_PRECEDENCE`. In Laravel the equivalent is one `Handler` class that maps exception types in one place; here the mapping is spread across several classes, so the order must be explicit.

**Catch-all handlers hide framework errors.** A handler for `Exception.class` catches everything, including the errors Spring would otherwise answer itself, such as 405 for a wrong method or 415 for a wrong content type. A catch-all with no other mapping would turn those into 500s. So the fallback maps each framework exception it cares about by name, and only then the generic one.

**Security exceptions must not become 500s.** Spring Security's own filters turn a missing or refused token into 401 or 403 before the controller runs. An `AccessDeniedException` thrown inside a controller goes through the same advice, so the fallback maps it to `FORBIDDEN` explicitly. Without that, a future `@PreAuthorize` would become a 500.

**Testing one advice without the whole app.** `MockMvcBuilders.standaloneSetup(...).setControllerAdvice(...)` builds a tiny MVC stack with one test controller and one advice. `CommonErrorHandlerTest` uses it to check each code, with no database and no Docker. It is the cheapest way to pin the fallback's behaviour.

**Two beans of the same type.** Spring Boot registers a second `RequestMappingHandlerMapping` for another feature, so `@Autowired` by type fails with "expected single matching bean but found 2". `@Qualifier("requestMappingHandlerMapping")` picks the one that holds the application's routes.

**Testing the route list.** `RequestMappingHandlerMapping.getHandlerMethods()` is the app's own list of routes. `RouteAccessIT` compares it with `routes.txt` in both directions: a route the app has but the file lacks fails, and a line in the file that the app no longer has fails too. A new endpoint therefore cannot ship without a line that says who may call it.

**The gateway answers before the security chain.** An unanswered route returns 404 before the token is checked, so `/internal/policies/1` is 404 whether or not a token is sent. That is a stronger guarantee than 401: the path cannot be reached at all. The first version of the test expected 401 and failed; the test was wrong, not the gateway.

**Capturing log events.** Logback's `ListAppender` attached to the root logger keeps every event. A structured log line carries its values as key-value pairs (`addKeyValue`), which are not in the message text, so the test reads those too. A test that checks "no secret in the logs" must first show that something was captured, otherwise it passes for the wrong reason. `LogSafetyIT` in auth-service does that. The policy-service profile save writes no log line at all, so its test cannot make that check and says so in a comment.

**A SpotBugs finding caught a real problem.** A text block contains real newlines, and passing it through `String.formatted` made SpotBugs report a format string that should use `%n`. The fix was to build the JSON by concatenation, not to suppress the finding.

**An advice that names a missing class breaks the whole service.** The shared fallback referred to Spring Security types. notification-service has no security on its classpath, so Spring could not introspect the advice at all and every test in that service failed to load its context. The fix was to move the security handlers into their own class, registered only when Spring Security is present (checked by class name, so the class is never loaded where it is absent). The same review also showed two advices at the same order tie, and the catch-all can take the security exception first, so the security advice is ordered one step ahead.

**A race test that cannot be flaky.** The double-submit test asserts exactly one 200 and one 409 in every round. A sequential second request also gets a 409, so the assertion holds whether or not the two requests actually collided. The race makes the test stronger, but the claim it checks does not depend on the race happening.

## Decisions to remember

- **Swagger stays public** in every environment, because a reviewer must be able to read the API by running it. Recorded in ADR-023, with the open switch for a real deployment.
- **Data-layer conflicts stay in the services.** common-starter does not depend on Spring's data packages, so the fallback cannot name those exceptions.
- **The fallback logs the stack trace, not the message to the caller.** Exception messages must therefore hold no personal data. That is a review rule, backed by the log tests for the flows that exist.

## Self-check (answer before M9b starts)

1. Two `@ControllerAdvice` beans both have a handler for `IllegalStateException`, and neither has an `@Order`. Which one answers, and why can the answer change between runs? Why did each service's handler get `HIGHEST_PRECEDENCE`?
2. Without explicit handlers for 405 and 415, what would a client see when it posts with the wrong method? Which of the two mappings would Spring use if the fallback caught `Exception.class` and nothing else?
3. A developer adds `GET /api/v1/claims/{claimId}/notes` and forgets `routes.txt`. Which test fails, what does it say, and why is that stronger than a unit test on the new controller method?
4. Why does `POST /internal/payments` without a token answer 404 at the gateway rather than 401? What does that tell you about where the `/internal` guarantee comes from, and why is it still worth a test?
5. The double-submit test asserts exactly one 200 and one 409 in every round. Why does that assertion still hold when the two requests do not collide in a given round?

### Owner's answers and verdicts

1. **Answer:** Neither is guaranteed. Spring asks each advice in order, and the first one with a matching handler wins.
   **Verdict:** Correct on the mechanism and on why the answer can change. Ordering beans without an explicit `@Order` leaves their relative order to registration, which Spring does not promise. The answer does not yet cover why each service's handler is `HIGHEST_PRECEDENCE`: the shared catch-all for `Exception.class` matches everything, so it must be ordered last, and the service handlers must come before it, or a service's specific code would be replaced by the generic `INTERNAL_ERROR`. The same reasoning put the security advice one step ahead of the catch-all. The second half of question 1 (why the service handlers are `HIGHEST_PRECEDENCE`) is answered below.
2. **Answer:** With no handler, the client sees Spring's default 405, which has no stable code. With a fallback that catches only `Exception.class`, Spring uses the catch-all, and the client gets a 500 with the code `INTERNAL_ERROR`.
   **Verdict:** Correct. The framework's `ExceptionHandlerExceptionResolver` runs before the default resolver that produces the bare 405, so a catch-all for `Exception.class` takes the exception first. The result is a client error reported as a server error, which is why `HttpRequestMethodNotSupportedException` has its own handler mapped to 405 `METHOD_NOT_ALLOWED`. `CommonErrorHandlerTest.aWrongHttpMethodIsA405` checks that. The same reasoning covers 415, which maps to `UNSUPPORTED_MEDIA_TYPE`.
3. **Answer:** The route-list test fails, because it reads the app's real route table and fails for any route that ships without a line saying who may call it, and also for a stale line in the file.
   **Verdict:** Correct. `everyMappedRouteIsListedAndEveryListedRouteIsMapped` compares the mapped routes with the listed ones in both directions (`containsExactlyInAnyOrderElementsOf`), so a new endpoint without a line fails it, and so does a line for a removed route. It is stronger than a unit test on the controller because a unit test can only prove that the method works, not that the endpoint is reachable with the intended roles. The message names the mismatch, which is what the developer needs to fix it.
4. **Answer:** `InternalPathBlockFilter` runs at `HIGHEST_PRECEDENCE`, before routing and security, so it returns 404 for `/internal` and anything under it. The gateway never runs `/internal`, so the path cannot be reached through it. This is the only thing that keeps `/internal` private from outside callers, so it is worth a test.
   **Verdict:** Correct on the mechanism and on the order. The filter is a `WebFilter` ordered before the security chain and before the route lookup, so a route or a valid token cannot get past it. Two points need tightening. First, "the only thing" is too strong: the filter is the gateway's guard, and the services are the second layer. Each service requires a `SERVICE` token on `/internal/**` (CLAUDE.md), so a caller on the internal network that skips the gateway still meets a check. Second, the test is worth having for a different reason than "the only guard": `GatewayIT` (`internalPathsAreNotRoutedForAnAnonymousCallerEither` and `internalPathsAreNotFoundEvenWithAValidToken`) fails if someone removes the filter, lowers its precedence, or adds a route under `/internal`. Each of those would turn a 404 into a 401, a 200 or a proxied call, and nothing else in the build would notice.

#### Corrected answer, question 4

`POST /internal/payments` answers 404 because `InternalPathBlockFilter`, the gateway's first `WebFilter` (`HIGHEST_PRECEDENCE`), rejects any path equal to `/internal` or starting with `/internal/` before the security chain and the route lookup run. The gateway has no route for that path, so it would not forward it anyway, and a token is never checked. The guarantee therefore comes from the gateway's own filter, with the services' `SERVICE` token check as the second layer for any caller that reaches a service directly. It is still worth a test because the guarantee depends on the filter order and on no route matching `/internal`. `GatewayIT` checks both with and without a valid token, so a change that breaks the order fails the build.

**Open check:** the filter compares `getPath().value()`, which is the raw, encoded path. Whether an encoded form such as `/%69nternal/...` can slip past the filter and match a broad route has not been tested. This should get a test before M9a is closed.

5. **Answer:** Both paths give exactly one winner, so the assertion does not depend on a collision happening. The six rounds raise the chance of a collision, and the race makes the test stronger.
   **Verdict:** Correct on the main point. The assertion holds in a round where the requests do not collide, and the rounds are there to make a real collision likely across the run, not to make each round's result depend on one. Two things are missing. First, name the two paths. If the second request arrives after the first has committed, the claim is already `SUBMITTED`, so the state machine refuses it with `INVALID_TRANSITION`. If they overlap, the loser is refused by the locking or conflict check and gets `CONFLICT`. The test accepts either code (`isIn("INVALID_TRANSITION", "CONFLICT")`). Second, the 200/409 count is not the real invariant. The test also checks one `ClaimSubmitted` outbox row and one `DRAFT` to `SUBMITTED` history row for the claim, in every round. Those rows are what would break if the state machine allowed two transitions. The latch makes overlap likely, not certain: both threads wait at the latch, then `go` releases them together, but the database decides the order.

#### Corrected answer, question 5

In every round, exactly one of the two submits returns 200 and the other returns 409. This holds whether or not the requests overlap. If they overlap, the database's locking or the conflict check refuses the loser (`CONFLICT`). If they do not overlap, the second request reads `SUBMITTED` and the state machine refuses it (`INVALID_TRANSITION`). Either way the claim moves to `SUBMITTED` once, so there is one `ClaimSubmitted` outbox row and one `DRAFT` to `SUBMITTED` history row. The six rounds make an overlap likely across the run, and the latch makes the overlap more likely within each round, but the per-round assertions do not depend on it.

#### Question 1, second half: why the service handlers come first

**Answer:** Each service's `ApiExceptionHandler` is `@Order(HIGHEST_PRECEDENCE)`, so Spring asks it before the shared fallback. A service's specific mapping (for example, `IllegalStateException` to 409 for a state-machine refusal) therefore wins over the fallback's generic mapping (`IllegalStateException`, if it is caught at all, to 500 `INTERNAL_ERROR`). The fallback, `CommonErrorHandler`, is `LOWEST_PRECEDENCE`, so it is asked last and only answers what nothing earlier handled.

**Verdict:** Correct on the reason, with one correction to the wording. The service handler is not "one step ahead" of the fallback. It is at the top of the order, and the fallback is at the bottom. The one-step gap belongs to `SecurityErrorHandler`, which is `LOWEST_PRECEDENCE - 1`, so it is asked before `CommonErrorHandler` but after every service handler. The reason for that step is the catch-all: `CommonErrorHandler` maps `Exception.class`, so a security exception thrown inside a controller (`AccessDeniedException`) would reach the catch-all first if the security mapping had the same order, and would become a 500 instead of `FORBIDDEN`. The service handlers are also not "always" the winner. A service handler only wins for an exception it has a method for. For anything else, Spring moves on to the next advice, so the fallback still answers framework errors the service does not map.

#### Corrected answer, question 1, second half

Each service's `ApiExceptionHandler` is `@Order(HIGHEST_PRECEDENCE)`. Spring asks the advice beans in order and the first matching handler answers, so a service's specific mapping beats the shared fallback for the exceptions it declares. The shared `CommonErrorHandler` is `LOWEST_PRECEDENCE` and so runs last. `SecurityErrorHandler` sits at `LOWEST_PRECEDENCE - 1`, one step ahead of the fallback and behind all the service handlers, so a security exception is mapped to `FORBIDDEN` rather than caught by the `Exception.class` mapping. The service handlers are at the top so that a specific mapping (for example a state-machine refusal) is not replaced by the generic 500.
