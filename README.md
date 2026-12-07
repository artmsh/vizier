# vizier

Civ VI empire HUD and MCP tools. Run `bb -m hud` for the HUD at
http://127.0.0.1:4330/ (requires Civ's FireTuner connection).

The HUD includes owned Mines and Quarries with tile production and worked/pillaged
status, Great Person points and points per turn by class, and discovered strategic
resource deposits with ownership filters. Discovered deposits include owned plots;
unrevealed plots and resources the player cannot see are excluded. The dashboard
tool exposes these as `improvements`, `great_people`, and `strategic_resources`.

Validate the Lua snapshot and parser with `bb test/hud_test.clj` (requires `lua`).
For browser checks without a running game:

```sh
bb test/hud_test.clj /tmp/vizier-fixture.json
VIZIER_HUD_PORT=4331 bb test/serve_hud_fixture.clj /tmp/vizier-fixture.json
# In another terminal:
lightpanda fetch http://127.0.0.1:4331/ --with-frames \
  --wait-script-file test/hud_browser_test.js \
  --dump-selector '#hud-test-result' --dump html
```

## License

Apache-2.0, see [LICENSE](LICENSE).
