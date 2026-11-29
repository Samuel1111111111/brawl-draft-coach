# Draft Coach (Brawl Stars)

App de Android con una burbuja flotante que lee la pantalla de draft de competitivo
(modo, mapa, baneos y picks) y recomienda el mejor brawler según meta, mapa, counters,
turno de pick y lo que le falta a tu equipo.

- **Instalar:** descarga `DraftCoach.apk` desde la release "Última versión".
- **Actualizar el meta tras un parche:** edita `data/meta.json` (tiers, tags, mapas). La app lo descarga sola.
- **Cómo reconoce los brawlers:** aprende de tu pantalla. Cuando ve un retrato nuevo te pregunta quién es; luego lo reconoce solo.

`data/meta.json` → `brawlers[]`: `cls` (T tanque, A asesino, D daño, M tirador, R artillería, C control, S soporte),
`r` (1 corto, 2 medio, 3 largo), `tier` (S/A/B/C/D), `tags` (wb rompe muros, thr por encima de muros, heal, at anti-tanque,
cc control, mob movilidad, bush arbustos, safe daño a caja, poke, push control de zona, spawn invocaciones).
`maps[]`: `name` (como sale en el juego en español), `open` (0 abierto, 2 cerrado), `bush` (0–2).
