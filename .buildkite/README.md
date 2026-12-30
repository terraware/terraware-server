# NOTES ABOUT PIPELINES

There are two pipelines here: `pipeline.yml` and `pipeline-post-release.yml`. The first is
the default one that's used for all builds including release builds. The second is triggered
at the end of a release build, after the release has successfully deployed to production.

## Uploading

The pipeline files here don't do anything in and of themselves; they need to be uploaded using
the Buildkite agent. On the Buildkite side, in the repo configuration's "Steps" setting, we
define the starting point of the pipeline. The step defined there is the thing that uploads
the appropriate pipeline file to Buildkite.

```yaml
env:
  BUILDKITE_PLUGIN_S3_CACHE_BUCKET: "terraformation-buildkite-cache"
  BUILDKITE_PLUGIN_S3_CACHE_ONLY_SHOW_ERRORS: "true"
  BUILDKITE_PLUGIN_S3_CACHE_PREFIX: "repo/terraware-server"

agents:
  queue: "x86-8core"

steps:
  - label: ":pipeline: Upload pipeline"
    plugins:
      - peakon/git-shallow-clone#v0.0.1:
          # Depth should be large enough that it will find the commit on the main branch
          # from which the current branch was forked, but small enough to keep the clone
          # operation reasonably fast.
          depth: 200
    command: ".buildkite/scripts/upload-pipeline.sh"
```

## YAML anchors

We define YAML anchors for elements that are used in several places in the pipeline. The "common"
keyword isn't interpreted by Buildkite; it's just used as a place to put the anchors. Anchors can
also be defined inline in steps, but to make the code easier to follow, only do that if you're
not reusing the anchor in other steps.

The Buildkite docs have a brief introduction to YAML anchors, if you're not familiar with them:
https://buildkite.com/docs/pipelines/integrations/plugins/using#using-yaml-anchors-with-plugins

## Scripts

Most of the steps in the build have a single "command" value that runs a shell script in the
.buildkite/scripts directory. The script then performs the actual actions (compiling, running
tests, etc.) While it's possible to pull that logic up into the pipeline, keeping the logic in
scripts lets us add whatever kinds of conditional logic we need. Shell scripts can also be linted
and IDEs can do syntax highlighting and refactoring.

You'll notice the scripts have a bunch of "echo" commands that output lines starting with "---".
Those lines mark the start of collapsible sections. More information here:
https://buildkite.com/docs/pipelines/configure/managing-log-output

## Caching and artifacts

We run Buildkite on ephemeral hosts that go away when they're idle, so we can't count on the
host already having our code's dependencies on its local filesystem.

To deal with this, we use Buildkite's caching feature.

Caches persist between jobs and are keyed by a checksum of a list of manifest files. We use caches
for downloaded dependencies. We use our own S3 bucket to store the caches.

Caches have a concept of a level hierarchy, documented here:
https://buildkite.com/resources/plugins/buildkite-plugins/cache-buildkite-plugin/#caching-levels
In this pipeline, all builds read dependencies from the pipeline level and write dependencies
to the file level. Then, after a successful build, if we're building on the "main" branch, we
"promote" the file-level cache to the pipeline level, such that next time the dependencies change,
the pipeline-level cache serves as a starting point and we only have to download the dependencies
that actually changed.

The Gradle home manifest includes the wrapper properties, so a wrapper upgrade gets a new
file-level cache without invalidating older branches' entries. After Compile, we remove other
Gradle releases' version-specific caches and wrapper distributions from the build checkout before
saving. The shared dependency cache stays available across upgrades.

Each promotion step is guarded by an `if_changed` directive so it only runs when the relevant
manifest files changed. Note that `if_changed` needs the `BUILDKITE_GIT_DIFF_BASE` override set
in the upload step (see above) to work correctly on main; without it, the diff on a main build
would compare main against itself and the promotion steps would never fire.

## Checkout directories

Steps that reuse the checkout share a copy dedicated to that build. This prevents another build's
pipeline upload job from replacing the checkout on the same agent between steps. A cleanup step
stops the build's Gradle daemons and deletes the copy's contents once all the steps that use it
have finished, leaving the directory itself in place because the agent's exit hooks run there.
Cleanup is best-effort; files that can't be deleted, for example because a process is still
writing them, are left behind rather than failing the build. The upload script then purges
directories that haven't been used for six hours.

## Skipping CI for passing trees

Passing non-main builds save their git tree hash to the branch-level cache. Each branch has one
cache entry, overwritten by each passing build, so only that branch's most recent passing tree
counts. The first step of a later build restores the record; if a push build's tree matches, such
as after squashing a PR's commits without changing its contents, it annotates the build and
replaces the rest of the pipeline with a cleanup-only step.

Main and tag builds, rebuilds, and manually started builds run in full. Rebasing onto a newer
main changes the tree hash, so CI runs normally.

## Build environment

As currently configured, our Buildkite builds run on EC2 instances in a dedicated VPC. The
instances are running Amazon Linux 2023, and the build steps run directly on the host, not in
Docker containers. That means you need to make sure you've installed the tools you need for a
given build step, and you should try to avoid creating files outside the repo directory since
they won't necessarily be cleaned up if another build step runs on the same host.

System setup is mostly encapsulated in .buildkite/scripts/install-deps.sh.

## Concurrency or the lack thereof

To minimize costs, we don't currently run any of the steps in this pipeline in parallel, meaning
we don't need to spin up multiple hosts to run a build. Linearity is enforced via "depends_on"
directives in the build steps.

With a linear pipeline like ours, Buildkite will make an effort to run each step on the same
host as the previous step, and we rely on that for performance, with each build step making use
of the output of previous steps. This greatly speeds up builds at the cost of potential build
failures if Buildkite decides to switch hosts in the middle of a build. In practice, that
basically never happens.
