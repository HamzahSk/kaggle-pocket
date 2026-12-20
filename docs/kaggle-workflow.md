# Manual Kaggle notebook scrape workflow

The `Scrape Kaggle notebook` GitHub Actions workflow fetches one notebook using Kaggle's `kernels/pull` API and uploads the `.ipynb` plus a structural JSON summary as a short-lived workflow artifact. The `Kaggle Chromium smoke test` workflow opens one notebook page in headless Chromium and reports only a pass/fail result. Neither workflow scrapes the whole Kaggle website, commits private notebook data, or runs notebook code.

## Setup

1. Revoke any Kaggle session cookie that has been posted or shared. Do not reuse it.
2. Create a fresh session cookie locally from a trusted Kaggle browser session.
3. In the GitHub repository, add a **Actions secret** named `KAGGLE_COOKIE`. Set its value to the cookie header value only (`name=value; name=value`), not request headers or a HAR file. Never put it in source files, workflow inputs, issue comments, or chat.
4. In **Actions → Scrape Kaggle notebook → Run workflow**, set `kernel_ref` to one notebook in `owner/slug` format.
5. Download the artifact from the completed run. It contains `<slug>.ipynb` and `structure.json`. Artifacts expire after one day; the repository's normal artifact access controls apply.

The workflows are manual-only and read-only (`contents: read`). To run the Chromium smoke test, select **Kaggle Chromium smoke test** and use the same `owner/slug` input; it opens the notebook URL in headless Chromium, does not save screenshots or traces, and prints only a pass/fail result. GitHub only exposes `workflow_dispatch` workflows after the workflow file has reached the repository's default branch.

Run them only in a private repository with trusted maintainers because repository administrators and authorized workflow operators can access configured secrets and artifacts. Rotate the secret after use if desired. The app does not automatically import scrape artifacts yet; native notebook parsing remains a separate app capability.
