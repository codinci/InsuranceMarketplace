# ADR-026: temporary scan exception for DOMPurify in Swagger UI

- **Status:** Accepted (2026-12-26). Expires 2027-01-25.
- **Context:** The dependency scan (ADR-025) began to fail on CVE-2026-144292, published on 2026-12-03 with a CVSS score of 10.0. It affects DOMPurify before 3.5.0. `swagger-ui` 5.36.0, the newest release on Maven Central, bundles DOMPurify 3.4.17, so there is no version to upgrade to and every build fails.

## Why it does not apply

The flaw needs two things: a call to `sanitize()` with `SAFE_FOR_TEMPLATES`, and a template engine that compiles the sanitized output. The two bundles the scan reports, `swagger-ui-bundle.js` and `swagger-ui-es-bundle.js`, were checked:

- `sanitize()` is called once, in the Markdown component. The call does not set `SAFE_FOR_TEMPLATES`. The name appears only inside DOMPurify's own option handling.
- The call forbids `form` tags, and the attack relies on nested form elements.
- Swagger UI renders with React, which does not compile the sanitized HTML as a template.

## Decision

1. Suppress this one CVE for these two files of `swagger-ui` 5.36.0 in `config/owasp-suppressions.xml`. Any other CVE, file or version is still reported.
2. The entry ends on 2027-01-25. After that the scan fails again, and the question is looked at again.
3. When a Swagger UI release bundles DOMPurify 3.5.0 or later, raise the pin in the parent POM and delete the entry.

## Alternatives rejected

- **Remove Swagger UI until a fix ships.** It would take away the API documentation to avoid a flaw that cannot be reached.
- **Raise the CVSS limit, or suppress without an end date.** Both would hide future problems.
