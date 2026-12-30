# DOSBox-X Upstream Source (Pinned Reference)

- **Repository:** https://github.com/joncampbell123/dosbox-x
- **Pinned Release Tag:** `dosbox-x-v2026.12.01`
- **License:** GNU General Public License v2.0 or later (GPL-2.0+)

This repository directory intentionally does not vendor the full upstream DOSBox-X source tree inside the AI Studio workspace. Run the reproducible fetch step below (or let `scripts/build_dosboxx_android.sh` / `.github/workflows/android.yml` check it out):

```bash
git clone --depth 1 --branch dosbox-x-v2026.12.01 https://github.com/joncampbell123/dosbox-x.git native/dosbox-x/src
```

Before building, inspect the live `README.md`, `LICENSE`, and `BUILD.md` inside `native/dosbox-x/src/` and verify GPLv2 obligations and any branch-specific legal notices.
