# Project Rockgel

## Versioning

Before opening each pull request, update the version in `app/build.gradle.kts`:

- `versionName`: add 0.0.1 for each commit in the pull request (for example,
  11 commits on top of 0.4.0 makes 0.4.11). Don't count the version commit itself.
- `versionCode`: add 1.

Commit the version change on its own, as the pull request's last commit.

## Requirements

`REQUIREMENTS.md` tracks every SRS requirement (R1–R16) and stretch requirement (S1–S11) as done, in
progress or not started for this repository. Keep it current in every pull request:

- Change the rows for each requirement the pull request builds, changes or removes (status and notes), and
  update the version on the "Status as of" line to the one the pull request sets.
- Run `python3 scripts/requirements.py` to rewrite the summary, and commit it with the rows.
- If no requirement is affected, put `Requirements: no change` on a line of its own in the pull request
  description instead.
- The Requirements workflow (`.github/workflows/requirements.yml`) checks both on every pull request.
- Mark a requirement done only when it is built and works as its SRS success measure describes. When the SRS
  is revised, update the rows and the source line.
