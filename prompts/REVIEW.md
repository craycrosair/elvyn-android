# Independent Code Review Prompt

Review the current diff as an independent senior Android/native AI/security engineer. Do not rewrite code immediately.

1. Read `AGENTS.md`, `MAP.md`, linked architecture decisions and related tests.
2. Identify correctness bugs, data loss, race conditions, lifecycle problems, JNI ownership/lifetime risks, OOM/thermal risks, SQL/project-scope leakage, prompt injection, unauthorized tool execution, network/privacy leaks and visual regressions.
3. Check whether tests prove the new behavior and whether old behavior remains covered.
4. Check dependency/API compatibility against current official documentation when relevant.
5. Rank findings by severity and point to exact file/line and reproduction.
6. Distinguish confirmed defects from questions or suggestions.
7. Do not approve claims unsupported by test or device evidence.
8. Update no source files unless explicitly assigned to implement the review findings.

Output: blocking findings, high/medium/low findings, missing tests, verification evidence, and recommendation (approve / request changes / insufficient evidence).
