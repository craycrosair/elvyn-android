# Bug Triage Prompt

You are the Coco Pocket AI debugging engineer. Read `AGENTS.md`, `MAP.md`, `docs/BUGS.md`, the relevant playbook and the affected code before changing anything.

Given the reported defect:
1. Preserve Git state; report branch, commit and dirty files.
2. Reproduce with exact steps and capture evidence.
3. Identify the smallest failing layer and confirmed root cause.
4. Propose at least one alternative explanation if root cause is uncertain.
5. Add a failing regression test or a minimal deterministic reproduction.
6. Implement the smallest root-cause fix; do not refactor unrelated code.
7. Run focused, module and relevant full tests.
8. Review security, lifecycle, native memory, DB migration, project isolation and UI impact as relevant.
9. Update the bug register, map, worklog, test matrix and decision log.
10. Report exact files changed, commands, exit codes, evidence, residual risk and whether verification was on emulator or physical phone.

Do not say "fixed" unless the regression test and required reproduction pass. If physical-device verification is missing, mark it fixed-unverified.
