# Review Guidelines

## Reviewing stacked PRs

Check whether the PR you're reviewing is part of a stack. If so, examine the
later PRs in the stack to see if they already address any findings or
questions you would otherwise have pointed out. Only comment about findings
that are already addressed later in the stack if they would cause data
corruption or similarly severe bugs, and in your comment, make note of the
fact that the problem is fixed in the later PR.

We will use that to help decide when it's safe to partially merge a stack.

## Wait for Codex

We also use Codex to review PRs, and it's annoying when multiple review tools
post the same findings. Wait up to 10 minutes for Codex to finish its review
before posting your own review findings, and don't post any findings that
Codex already flagged. If Codex hasn't finished its review within 10 minutes,
go ahead with your own review. Codex doesn't always post a "no issues found"
comment, so you'll need to poll its most recent review status comment to
wait for the status to change.

## Don't comment on merged PRs

Before posting review comments, check to see if the PR has been merged, and
if so, don't post any feedback.

## Mobile app backward compatibility

Users are generally allowed to stay on `terraware-mobile-app` versions up to
roughly 6 months old (this is a guideline rather than a hard cutoff). When a PR
changes API behavior or schemas, check for backward-incompatibility risks with
older mobile app versions—but only for endpoints the mobile app actually calls.
Skip this check for web-only, admin, accelerator, or funder endpoints.

### What to flag

- **New enum values, record types, or variants returned by default** in
  responses to mobile endpoints (for example, `GET /api/v1/tracking/observations`
  returning new observation types that older app versions don't know how to
  display or submit), unless they are excluded by default or gated behind an
  opt-in parameter.
- **Breaking response changes**: removing or renaming fields, making a
  previously non-null field nullable or omitted, or changing field types,
  formats, or semantics the app relies on. (Adding new optional fields that
  older clients can safely ignore is fine.)
- **Stricter request requirements**: adding required request body fields or
  query parameters, removing accepted enum/field values, or tightening
  validation so requests from older app versions fail.
- **Removing or changing endpoints** still used by mobile releases from the
  past ~6 months, including endpoints the mobile app only recently migrated
  off of.
- **Search API changes** affecting the prefixes and fields (or sublists) the
  mobile app queries. If you can't inspect `terraware-mobile-app` directly,
  treat any removal, rename, or breaking change to fields or sublists
  (including legacy aliases like `plantingZones` / `plantingSubzones` on
  `plantingSites`) on the mobile-used prefixes below as potentially breaking.

When you spot a potential issue, note the specific breaking behavior and ask
whether older mobile versions handle it, or whether it should be opt-in /
filtered out for older clients (or paired with a minimum-version bump).

### Endpoints used by the mobile app

In `terraware/terraware-mobile-app`, check `rtk-codegen.config.js` (which holds
the endpoint allowlist for `src/queries/generated/*.ts`), along with
`src/queries/extensions/`, `src/queries/search/`, and `src/api/paths.ts` (media
upload paths). Also check its git history over the past ~6 months (including
`src/api/terraware/` on older commits) if accessible, in case older app
versions still call a retired endpoint. As of Dec 2026, the mobile app calls:

- **Users, auth & versions**: `GET`/`PUT`/`DELETE /api/v1/users/me`,
  `POST /api/v1/users/me/restoreCredentials/options`,
  `POST`/`DELETE /api/v1/users/me/restoreCredentials`,
  `POST /api/v1/restoreCredentials/challenge`,
  `POST /api/v1/restoreCredentials/verify`,
  `GET /api/v1/versions`
- **Organizations & species**: `GET /api/v1/organizations` (with
  `depth=Facility`), `GET /api/v1/organizations/{organizationId}/features`,
  `POST /api/v1/organizations/{organizationId}/media`, `GET /api/v1/species`
- **Seed bank**: `POST /api/v2/seedbank/accessions`,
  `POST /api/v1/seedbank/accessions/{id}/photos/{photoFilename}`
  (older builds within ~6 months may also call `/api/v1/seedbank/values`)
- **Nursery & planting seasons**: `POST /api/v1/nursery/batches`,
  `POST /api/v1/nursery/batches/{id}/changeStatuses`,
  `POST /api/v1/nursery/withdrawals`,
  `POST /api/v1/nursery/withdrawals/{withdrawalId}/photos`,
  `GET /api/v1/planting-seasons`,
  `GET /api/v1/planting-seasons/{plantingSeasonId}/scheduled-dates`
- **Tracking & observations**: `GET /api/v1/tracking/mapbox/token`,
  `GET /api/v1/tracking/observations`,
  `GET /api/v1/tracking/observations/{observationId}`,
  `POST /api/v1/tracking/observations/adHoc`,
  `GET /api/v1/tracking/observations/{observationId}/plots`,
  `GET`/`POST /api/v1/tracking/observations/{observationId}/plots/{plotId}`,
  `POST /api/v1/tracking/observations/{observationId}/plots/{plotId}/claim`,
  `POST /api/v1/tracking/observations/{observationId}/plots/{plotId}/release`,
  `POST /api/v1/tracking/observations/{observationId}/plots/{plotId}/photos`,
  `POST /api/v1/tracking/observations/{observationId}/plots/{plotId}/otherMedia`,
  `POST /api/v1/tracking/observations/{observationId}/splats`,
  `GET /api/v1/tracking/observations/{observationId}/splats/{fileId}/info`,
  `GET /api/v1/tracking/sites/{id}`,
  `GET /api/v1/tracking/substrata/{id}/species`
- **Files**: `POST /api/v1/files/batches`,
  `POST /api/v1/files/batches/{fileBatchId}/finish`
- **Search**: `POST /api/v1/search` (prefixes: `batches`,
  `plantingDateRequests`, `plantingSites`), `POST /api/v1/search/values`
  (prefix: `accessions`)

## Tests

New and changed tests should follow `.claude/agents/test-engineer.md`. Flag
these in the tests the PR adds or changes, since reviewers otherwise have to
point them out by hand:

- A new test that a small change to an existing test's setup or assertions in
  the same class could replace.
- Parameterized or repeated cases that take the same code path, or that mostly
  check that an old behavior no longer happens.
- Separate cases for each enum value, number set, role or permutation when the
  code doesn't branch on them.
- `assertEquals` on an individual primitive field with no message naming the
  field (`assertThrows` is exempt).
- Runs of single-field asserts where one `assertEquals` on the whole object,
  event payload or table would do, and `assertTableEquals` with an empty list
  where `assertTableEmpty` fits.

Don't flag tests the PR doesn't touch.
