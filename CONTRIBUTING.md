# Contributing

The repository is public, but no licence has been chosen, so no reuse rights are granted yet. Read [AGENTS.md](AGENTS.md) for the rules and [CLAUDE.md](CLAUDE.md) for the technical guide.

1. Set up the build with [docs/BUILD_AND_RELEASE.md](docs/BUILD_AND_RELEASE.md).
2. Branch from `main`: `feature/<topic>` or `fix/<bug-id>-<topic>`.
3. For a bug, write the failing test first, then the smallest fix.
4. Run the checks in [docs/DEVELOPMENT_WORKFLOW.md](docs/DEVELOPMENT_WORKFLOW.md).
5. Open a pull request that says what changed, why, how it was tested, and what was not tested.

Never commit model weights, databases, exports, conversations, device captures, keys or `local.properties`. Never claim a device result without running it on a device.
