# Benchmark visualizations

These Georgian-language charts present benchmark results from `benchmarks/results`.
They are documentation artifacts; they are not part of the storefront runtime.

From the repository root, serve the prebuilt browser dashboard with Node.js:

```powershell
node work/visualizations/serve-test-results.mjs
```

Open `http://127.0.0.1:8765/`. Set `TEST_RESULTS_PORT` to use another port.
Stop the server with Ctrl+C. Serving the prebuilt page requires no build tools;
its chart and UI dependencies are loaded from external CDNs.

Rebuild the chart data and extracted runtime module from the saved benchmark evidence:

```powershell
node work/visualizations/build-test-results.mjs
```

To refresh the standalone browser export, install the Codex visualize skill and
set `VISUALIZE_SKILL_PATH` to its directory containing `assets/` and `scripts/`:

```powershell
$env:VISUALIZE_SKILL_PATH = 'C:/path/to/visualize'
node work/visualizations/export-test-results.mjs
```

The export uses the skill's chart checker and standalone host assets. Follow that
skill's runtime requirements; its checker may require Python.

`test-results.html` and `completed-load-results.html` are fragments for the
visualization host. The latter summarizes the completed December 2 capacity suite
and individual service tests; it is separate from the generated dashboard.
`../hpa-pod-scaling.html` is an interactive HPA explanation for the same host.

Local server state, logs, and compiled profiling classes are excluded from Git.
