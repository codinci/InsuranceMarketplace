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
