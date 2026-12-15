# Vybra TV (base OpenTV)

Fork de [opentvproject/opentv](https://github.com/opentvproject/opentv)
(GPL-3.0) adaptado al pack VYBRA de Mathias:

- Puerta de activación con código de 8 dígitos del panel VYBRA
  (Supabase, `validar_codigo_app` p_app='iptv', revalidación 60 s).
- La fuente es automática: la lista del panel (`tvplay_config`),
  la misma de la app anterior. El cliente no tipea URLs.
- Canales de cine/series en vivo (`vybra-genero` en la lista)
  pueblan las pestañas Películas/Series.
- Categorías en el orden de la lista (países, Argentina primero).
- Cartelito de días restantes arriba a la derecha
  (RPC `estado_codigo_app`).
- Sin auto-actualización desde el upstream.
- Marca Vybra TV (violeta), español por defecto,
  applicationId `com.vybra.tv`, namespace `app.vybra.tv` (v38).
- Señales suplentes: un canal puede declarar
  `vybra-backup="url1|url2"` en su `#EXTINF` (o `vybra-backup-1`,
  `vybra-backup-2`, …). Si la principal falla al abrir o se corta, la app
  prueba las suplentes en orden, sola; el próximo zapping vuelve a la
  principal. Las suplentes son URLs peladas, sin headers estilo Kodi.

Licencia: GPL-3.0, igual que el proyecto original.

Primera compilación Vybra: 2026-12-10.

- Home filas temáticas estilo video + optimización anti-pausas (2026-12-13, v34).

- Botón "Actualizar" en barra lateral (2026-12-15, v39; v40 confirma "Actualizacion Completada"): re-baja la lista y limpia caché de logos.
